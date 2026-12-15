package com.example.spatialweb;

import com.example.spatialweb.network.SpatialClientNetworking;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.plugins.jpeg.JPEGImageWriteParam;
import javax.imageio.stream.ImageOutputStreamImpl;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Captures real Minecraft GPU frames from the front of a SpatialScreen
 * using pipelined multi-slot GPU readback + off-thread bilinear downsampling,
 * and feeds local calls directly while streaming JPEGs to remote viewers.
 */
public final class SpatialVoiceCamBridge {

    public static volatile boolean isCapturingCam = false;
    public static volatile Vec3 captureCamPos = null;
    public static volatile float captureCamYaw = 0.0f;
    public static volatile float captureCamPitch = 0.0f;
    public static volatile int captureCamViewChunks = 8;
    public static volatile float captureCamFov = 72.0f;
    public static volatile RenderTarget activeCamRenderTarget = null;
    public static volatile int captureTargetWidth = 0;
    public static volatile int captureTargetHeight = 0;

    private static final VarHandle INT_LE_HANDLE =
        MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

    private static TextureTarget camRenderTarget = null;

    private record DownsamplePlan(
        int srcW,
        int srcH,
        int outW,
        int outH,
        int cropW,
        int cropH,
        int cropY,
        int[] x0ByteOff,
        int[] x1ByteOff,
        int[] xFrac
    ) {}

    private static volatile DownsamplePlan cachedPlan = null;

    private static final int READBACK_POOL_SIZE = 4;
    private static final ReadbackSlot[] READBACK_POOL = new ReadbackSlot[READBACK_POOL_SIZE];
    static {
        for (int i = 0; i < READBACK_POOL_SIZE; i++) {
            READBACK_POOL[i] = new ReadbackSlot();
        }
    }

    private static int roundRobinIndex = 0;
    private static long lastMainFrameNs = 0L;
    private static long lastActiveCamNs = 0L;
    private static long lastIdleCheckMs = 0L;
    private static double emaFrameMs = 16.0;
    private static double emaCamRenderMs = 2.0;

    private static final Map<UUID, CamState> CAM_STATES = new ConcurrentHashMap<>();
    private static final ExecutorService CAM_WORKERS = createCamWorkers();

    private static ExecutorService createCamWorkers() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
            2,
            2,
            15L,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            r -> {
                Thread t = new Thread(r, "SpatialVoiceCam-Worker");
                t.setDaemon(true);
                return t;
            }
        );
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static final class ReadbackSlot {
        GpuBuffer gpuBuf = null;
        long gpuBufSize = 0L;
        byte[] rawBytes = null;
        int[] abgrBuf = null;
        final AtomicBoolean inFlight = new AtomicBoolean(false);
        volatile boolean retired = false;

        GpuBuffer ensureGpuBuffer(long requiredBytes) {
            if (this.gpuBuf == null || this.gpuBufSize != requiredBytes) {
                closeGpuNow();
                this.gpuBuf = RenderSystem.getDevice().createBuffer(
                    () -> "SpatialVoiceCam Readback",
                    GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST,
                    requiredBytes
                );
                this.gpuBufSize = requiredBytes;
            }
            this.retired = false;
            return this.gpuBuf;
        }

        byte[] ensureRawBytes(int requiredBytes) {
            if (this.rawBytes == null || this.rawBytes.length < requiredBytes) {
                this.rawBytes = new byte[requiredBytes];
            }
            return this.rawBytes;
        }

        int[] ensureAbgrBuf(int len) {
            if (this.abgrBuf == null || this.abgrBuf.length < len) {
                this.abgrBuf = new int[len];
            }
            return this.abgrBuf;
        }

        void closeGpuNow() {
            if (this.gpuBuf != null) {
                try {
                    this.gpuBuf.close();
                } catch (Throwable ignored) {}
                this.gpuBuf = null;
                this.gpuBufSize = 0L;
            }
            this.retired = false;
        }

        void releaseAll() {
            closeGpuNow();
            this.rawBytes = null;
            this.abgrBuf = null;
        }
    }

    private static final class CamState {
        long lastCaptureNs = 0L;
        long lastNetSendNs = 0L;
        long lastMeetSendNs = 0L;
        boolean lastSentBlack = false;
        volatile float adaptiveCallQuality = -1.0f;
        volatile int lastNetOutW = -1;
        volatile float adaptiveMeetQuality = -1.0f;
        volatile int lastMeetOutW = -1;
        volatile long meetEncStartNs = 0L;
        volatile double emaMeetEncMs = 0.0;
        volatile int lastMeetCapResW = -1;
        final AtomicInteger pendingJobs = new AtomicInteger(0);
        final AtomicBoolean netEncoding = new AtomicBoolean(false);
        final AtomicBoolean meetEncoding = new AtomicBoolean(false);
    }

    private static final class ReusableByteArrayImageOutputStream extends ImageOutputStreamImpl {
        private byte[] buf = new byte[131072];
        private int count = 0;

        void clear() {
            this.count = 0;
            this.streamPos = 0L;
            this.bitOffset = 0;
            this.flushedPos = 0L;
        }

        private void ensureCapacity(int minCapacity) {
            if (minCapacity > this.buf.length) {
                this.buf = Arrays.copyOf(this.buf, Math.max(minCapacity, this.buf.length * 2));
            }
        }

        @Override
        public void write(int b) throws java.io.IOException {
            flushBits();
            int pos = (int) this.streamPos;
            ensureCapacity(pos + 1);
            this.buf[pos] = (byte) b;
            this.streamPos = pos + 1;
            if (this.streamPos > this.count) {
                this.count = (int) this.streamPos;
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws java.io.IOException {
            flushBits();
            if (len <= 0) return;
            int pos = (int) this.streamPos;
            ensureCapacity(pos + len);
            System.arraycopy(b, off, this.buf, pos, len);
            this.streamPos = pos + len;
            if (this.streamPos > this.count) {
                this.count = (int) this.streamPos;
            }
        }

        @Override
        public int read() throws java.io.IOException {
            checkClosed();
            this.bitOffset = 0;
            int pos = (int) this.streamPos;
            if (pos >= this.count) return -1;
            this.streamPos = pos + 1;
            return this.buf[pos] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws java.io.IOException {
            checkClosed();
            this.bitOffset = 0;
            int pos = (int) this.streamPos;
            if (pos >= this.count) return -1;
            int n = Math.min(len, this.count - pos);
            System.arraycopy(this.buf, pos, b, off, n);
            this.streamPos = pos + n;
            return n;
        }

        @Override
        public long length() {
            return this.count;
        }

        byte[] toByteArray() {
            return Arrays.copyOf(this.buf, this.count);
        }
    }

    private static final class JpegEncoderState {
        BufferedImage img;
        byte[] imgBytes;
        int imgW;
        int imgH;
        final ReusableByteArrayImageOutputStream ios = new ReusableByteArrayImageOutputStream();
        ImageWriter writer;
        ImageWriteParam param;
        float lastQuality = -1.0f;
        boolean writerChecked = false;
    }

    private static final ThreadLocal<JpegEncoderState> JPEG_ENCODER_STATE = ThreadLocal.withInitial(JpegEncoderState::new);

    private SpatialVoiceCamBridge() {}

    public static void setScreenVoiceCamEnabled(SpatialScreen screen, boolean enabled) {
        if (screen == null) return;
        screen.voiceCamEnabled = enabled;
        CamState state = CAM_STATES.computeIfAbsent(screen.getId(), k -> new CamState());
        state.lastSentBlack = !enabled;
        if (screen.browser != null) {
            SpatialBrowserKeyBridge.setVirtualCamState(screen.browser, enabled, screen.camFps.fps);
        }
        SpatialClientNetworking.sendVoiceDeviceState(screen);
    }

    public static void updateScreenCamFps(SpatialScreen screen) {
        if (screen != null && screen.browser != null) {
            SpatialBrowserKeyBridge.setVirtualCamState(screen.browser, screen.voiceCamEnabled, screen.camFps.fps);
        }
    }

    public static void onScreenClosed(SpatialScreen screen) {
        if (screen != null) {
            screen.voiceCamEnabled = false;
            CAM_STATES.remove(screen.getId());
            SodiumCamIsolation.cleanupScreen(screen.getId());
            SpatialClientNetworking.sendVoiceDeviceState(screen);
        }
    }

    public static void cleanupGpuResources() {
        SodiumCamIsolation.clearAll();
        cachedPlan = null;
        lastActiveCamNs = 0L;
        releaseCamRenderTarget();
        for (ReadbackSlot slot : READBACK_POOL) {
            if (!slot.inFlight.get()) {
                slot.releaseAll();
            } else {
                slot.retired = true;
            }
        }
        CAM_STATES.clear();
    }

    private static RenderTarget ensureCamRenderTarget(int w, int h) {
        if (w <= 0 || h <= 0) return null;
        try {
            if (camRenderTarget == null) {
                camRenderTarget = new TextureTarget("SpatialWeb Cam", w, h, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
            } else if (camRenderTarget.width != w || camRenderTarget.height != h) {
                camRenderTarget.resize(w, h);
            }
            if (camRenderTarget.getColorTexture() != null && camRenderTarget.getColorTextureView() != null) {
                return camRenderTarget;
            }
        } catch (Throwable ignored) {
            releaseCamRenderTarget();
        }
        return null;
    }

    private static void releaseCamRenderTarget() {
        activeCamRenderTarget = null;
        captureTargetWidth = 0;
        captureTargetHeight = 0;
        if (camRenderTarget != null) {
            try {
                camRenderTarget.destroyBuffers();
            } catch (Throwable ignored) {}
            camRenderTarget = null;
        }
    }

    private static ReadbackSlot acquireFreeSlot() {
        for (ReadbackSlot slot : READBACK_POOL) {
            if (!slot.retired && slot.inFlight.compareAndSet(false, true)) {
                return slot;
            }
        }
        return null;
    }

    private static boolean matchesCefBrowser(SpatialScreen s, Object cefBrowser) {
        if (s == null || s.browser == null || cefBrowser == null) return false;
        return s.browser == cefBrowser || SpatialBrowserKeyBridge.getCefBrowser(s.browser) == cefBrowser;
    }

    public static void syncForCefBrowser(Object cefBrowser) {
        if (cefBrowser == null) return;
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (matchesCefBrowser(s, cefBrowser)) {
                SpatialBrowserKeyBridge.setVirtualCamState(s.browser, s.voiceCamEnabled, s.camFps.fps);
                return;
            }
        }
    }

    public static String getEarlyStateJs(Object cefBrowser) {
        if (cefBrowser == null) return "";
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (matchesCefBrowser(s, cefBrowser)) {
                return "window.__spatialVoiceCamEnabled = " + s.voiceCamEnabled + ";window.__spatialVoiceCamFps = " + s.camFps.fps + ";";
            }
        }
        return "";
    }

    public static void tick(Minecraft mc) {
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastIdleCheckMs >= 1000L) {
            lastIdleCheckMs = nowMs;
            SodiumCamIsolation.evictStaleCaches(2000L);
            if (lastActiveCamNs != 0L && (System.nanoTime() - lastActiveCamNs) >= 3_000_000_000L) {
                cachedPlan = null;
                SodiumCamIsolation.clearAll();
                lastActiveCamNs = 0L;
                releaseCamRenderTarget();
                for (ReadbackSlot slot : READBACK_POOL) {
                    if (!slot.inFlight.get()) {
                        slot.releaseAll();
                    }
                }
            }
        }
    }

    public static void captureIfNeeded(Minecraft mc) {
        if (isCapturingCam
            || mc == null
            || mc.level == null
            || mc.gameRenderer == null
            || mc.getWindow() == null
            || mc.getWindow().getWidth() <= 0
            || mc.getWindow().getHeight() <= 0
            || mc.getWindow().isIconified()
            || SpatialManager.SCREENS.isEmpty()) {
            return;
        }

        long nowNs = System.nanoTime();
        boolean windowActive = mc.isWindowActive();
        if (windowActive && lastMainFrameNs != 0L) {
            double dtMs = Math.clamp((nowNs - lastMainFrameNs) * 1e-6, 1.0, 200.0);
            emaFrameMs = emaFrameMs * 0.85 + dtMs * 0.15;
        }
        lastMainFrameNs = nowNs;

        int maxAffordableFps = emaFrameMs > 33.0 ? 8 : (emaFrameMs > 22.0 ? 12 : (emaFrameMs > 16.0 ? 18 : (emaFrameMs > 10.0 ? 24 : (emaFrameMs < 8.0 ? 45 : 30))));
        int camBudgetFps = (int) Math.clamp(Math.round(220.0 / Math.max(1.5, emaCamRenderMs)), 6, 60);
        maxAffordableFps = Math.min(maxAffordableFps, camBudgetFps);
        boolean hasRemote = SpatialCallManager.hasRemotePlayers();
        double maxRenderDistPlus = SpatialWorldRenderer.getMaxRenderDistance(mc) + 4.0;
        double maxRenderDistSqr = maxRenderDistPlus * maxRenderDistPlus;
        ClientLevel level = mc.level;
        int count = SpatialManager.SCREENS.size();
        int startIdx = Math.floorMod(roundRobinIndex, count);

        for (int offset = 0; offset < count; offset++) {
            int idx = (startIdx + offset) % count;
            SpatialScreen s = SpatialManager.SCREENS.get(idx);
            if (s.isClosing || s.isFullyClosed()) continue;

            boolean wantMeetCam = s.voiceCamEnabled && s.browser != null;
            boolean wantCallCam = SpatialCallManager.shouldCaptureCameraForScreen(s);
            if (!wantMeetCam && !wantCallCam) continue;
            lastActiveCamNs = nowNs;

            if (!wantMeetCam && !hasRemote && mc.player != null) {
                boolean anyVisibleCallScreen = false;
                for (SpatialScreen vs : SpatialManager.SCREENS) {
                    if (vs.isClosing || vs.isFullyClosed() || vs.isMinimized) continue;
                    if (SpatialCallManager.isScreenInCall(vs.id) && mc.player.position().distanceToSqr(vs.position) <= maxRenderDistSqr) {
                        anyVisibleCallScreen = true;
                        break;
                    }
                }
                if (!anyVisibleCallScreen) {
                    continue;
                }
            }

            CamState state = CAM_STATES.computeIfAbsent(s.getId(), k -> new CamState());
            SpatialScreen.CamResolution camRes = s.camResolution != null ? s.camResolution : SpatialScreen.CamResolution.P720;
            int requestedFps = Math.max(1, s.camFps != null ? s.camFps.fps : 30);
            int effectiveFps = Math.max(1, Math.min(requestedFps, maxAffordableFps));
            if (!windowActive) {
                effectiveFps = Math.min(effectiveFps, (wantCallCam && hasRemote) ? 15 : 4);
            } else if (wantMeetCam) {
                if (camRes == SpatialScreen.CamResolution.P1080) {
                    effectiveFps = Math.min(effectiveFps, (emaFrameMs < 9.5 && emaCamRenderMs < 4.5) ? 30 : 20);
                } else if (camRes == SpatialScreen.CamResolution.P720) {
                    effectiveFps = Math.min(effectiveFps, (emaFrameMs < 8.5 && emaCamRenderMs < 3.5) ? 40 : 30);
                }
            }
            long intervalNs = Math.max(10_000_000L, (1_000_000_000L / Math.max(1, effectiveFps)) - 2_500_000L);
            if (state.lastCaptureNs != 0L && (nowNs - state.lastCaptureNs) < intervalNs) continue;

            if (state.lastMeetCapResW != camRes.width) {
                state.lastMeetCapResW = camRes.width;
                state.emaMeetEncMs = 0.0;
            }
            if (wantMeetCam && !wantCallCam && state.meetEncoding.get()) {
                double encMs = state.emaMeetEncMs;
                if (encMs > 14.0) {
                    double leadMs = Math.clamp(emaCamRenderMs + 2.5, 5.0, 11.0);
                    long waitUntilNs = (long) (Math.max(0.0, encMs - leadMs) * 1_000_000.0);
                    if ((nowNs - state.meetEncStartNs) < waitUntilNs) {
                        continue;
                    }
                }
            }

            boolean hasNearbyPlayer = s.camAlwaysOn || wantCallCam;
            Vector3f n = s.getNormal();
            if (!hasNearbyPlayer) {
                double detectDist = Math.max(s.audioMaxDistance, 24.0f);
                double detectDistSqr = detectDist * detectDist;
                for (Player p : level.players()) {
                    Vec3 eye = p.getEyePosition();
                    if (eye.distanceToSqr(s.position) <= detectDistSqr) {
                        double dot = (eye.x - s.position.x) * n.x
                            + (eye.y - s.position.y) * n.y
                            + (eye.z - s.position.z) * n.z;
                        if (dot > -0.75) {
                            hasNearbyPlayer = true;
                            break;
                        }
                    }
                }
            }

            if (!hasNearbyPlayer) {
                state.lastCaptureNs = nowNs;
                if (wantMeetCam && !state.lastSentBlack) {
                    SpatialBrowserKeyBridge.pushCamBlack(s.browser);
                    state.lastSentBlack = true;
                }
                continue;
            }

            if (state.pendingJobs.get() >= 2) {
                continue;
            }

            ReadbackSlot slot = acquireFreeSlot();
            if (slot == null) {
                break;
            }

            roundRobinIndex = (idx + 1) % count;
            state.lastCaptureNs = nowNs;
            state.lastSentBlack = false;
            state.pendingJobs.incrementAndGet();
            final int capturedEffectiveFps = effectiveFps;
            final long frameNowNs = nowNs;

            Vector3f fwd = new Vector3f(n).normalize();
            double stepDist = 0.30;
            Vec3 candidate = new Vec3(
                s.position.x + fwd.x * stepDist,
                s.position.y + fwd.y * stepDist,
                s.position.z + fwd.z * stepDist
            );
            while (stepDist < 0.75 && level.getBlockState(net.minecraft.core.BlockPos.containing(candidate)).isSolidRender()) {
                stepDist += 0.15;
                candidate = new Vec3(
                    s.position.x + fwd.x * stepDist,
                    s.position.y + fwd.y * stepDist,
                    s.position.z + fwd.z * stepDist
                );
            }
            captureCamPos = candidate;
            captureCamYaw = (float) Math.toDegrees(Math.atan2(-fwd.x, fwd.z));
            captureCamPitch = (float) Math.toDegrees(Math.asin(Math.clamp(-fwd.y, -1.0f, 1.0f)));
            captureCamViewChunks = Math.clamp(s.camViewChunks, 2, 16);
            captureCamFov = Math.clamp(s.camFov, 50.0f, 100.0f);

            final boolean sendMeet = wantMeetCam;
            final boolean sendCall = wantCallCam;
            int targetW = camRes.width;
            int targetH = camRes.height;
            if (sendCall && !sendMeet && hasRemote) {
                if (camRes == SpatialScreen.CamResolution.P1080) {
                    targetW = 1280;
                    targetH = 720;
                } else if (camRes == SpatialScreen.CamResolution.P720) {
                    targetW = 960;
                    targetH = 540;
                }
            }
            final int outW = targetW;
            final int outH = targetH;
            DeltaTracker dt = mc.getDeltaTracker();

            boolean useOffscreenTarget = !SodiumCamIsolation.isIrisShaderPackInUse();
            RenderTarget offscreen = useOffscreenTarget ? ensureCamRenderTarget(outW, outH) : null;
            if (offscreen != null) {
                activeCamRenderTarget = offscreen;
                captureTargetWidth = offscreen.width;
                captureTargetHeight = offscreen.height;
            } else {
                activeCamRenderTarget = null;
                captureTargetWidth = 0;
                captureTargetHeight = 0;
            }

            long camStartNs = System.nanoTime();
            isCapturingCam = true;
            SodiumCamIsolation.Snapshot isoSnap = SodiumCamIsolation.beginCamCapture(mc, s.getId(), captureCamPos, captureCamYaw, captureCamPitch);
            try {
                mc.gameRenderer.mainCamera().update(dt);
                mc.gameRenderer.extract(dt, true);
                mc.gameRenderer.renderLevel();

                RenderTarget rt = (activeCamRenderTarget != null) ? activeCamRenderTarget : mc.gameRenderer.mainRenderTarget();
                GpuTexture colorTex = (rt != null) ? rt.getColorTexture() : null;
                if (colorTex == null || rt.width <= 0 || rt.height <= 0 || colorTex.getFormat().blockSize() != 4) {
                    slot.inFlight.set(false);
                    state.pendingJobs.decrementAndGet();
                    break;
                }

                final int srcW = rt.width;
                final int srcH = rt.height;
                final long requiredBytes = (long) srcW * (long) srcH * 4L;
                if (requiredBytes > Integer.MAX_VALUE) {
                    slot.inFlight.set(false);
                    state.pendingJobs.decrementAndGet();
                    break;
                }
                final int totalBytes = (int) requiredBytes;
                final GpuBuffer capturedBuf = slot.ensureGpuBuffer(requiredBytes);
                RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(colorTex, capturedBuf, 0L, 0);

                RenderSystem.queueFencedTask(() -> {
                    boolean copied = false;
                    if (!slot.retired) {
                        try (var view = capturedBuf.map(true, false)) {
                            ByteBuffer dup = view.data().duplicate();
                            dup.position(0);
                            if (dup.remaining() >= totalBytes) {
                                byte[] raw = slot.ensureRawBytes(totalBytes);
                                dup.get(raw, 0, totalBytes);
                                copied = true;
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (slot.retired) {
                        slot.releaseAll();
                    }
                    if (!copied) {
                        slot.inFlight.set(false);
                        state.pendingJobs.decrementAndGet();
                        return;
                    }

                    final byte[] rawData = slot.rawBytes;
                    try {
                        CAM_WORKERS.execute(() -> {
                            try {
                                boolean activeCall = sendCall && SpatialCallManager.isScreenInCall(s.getId());
                                boolean activeMeet = sendMeet && s.voiceCamEnabled && s.browser != null;
                                if (!s.isClosing && !s.isFullyClosed() && !activeCall && activeMeet && srcW == outW && srcH == outH) {
                                    long meetIntervalNs = Math.max(10_000_000L, (1_000_000_000L / Math.max(1, capturedEffectiveFps)) - 2_000_000L);
                                    if (state.lastMeetSendNs == 0L || (frameNowNs - state.lastMeetSendNs) >= meetIntervalNs) {
                                        if (state.meetEncoding.compareAndSet(false, true)) {
                                            try {
                                                long encStartNs = System.nanoTime();
                                                state.meetEncStartNs = encStartNs;
                                                state.lastMeetSendNs = frameNowNs;
                                                if (state.lastMeetOutW != outW || state.adaptiveMeetQuality <= 0.0f) {
                                                    state.lastMeetOutW = outW;
                                                    state.adaptiveMeetQuality = outW <= 640 ? 0.72f : (outW <= 1280 ? 0.62f : 0.52f);
                                                }
                                                int targetMaxBytes = (outW <= 640 ? 42 : (outW <= 1280 ? 78 : 115)) * 1024;
                                                float maxQ = outW <= 640 ? 0.78f : (outW <= 1280 ? 0.70f : 0.62f);
                                                float q = state.adaptiveMeetQuality;
                                                byte[] meetJpeg = encodeRawRgba1to1JpegBytes(rawData, outW, outH, q);
                                                if (meetJpeg != null) {
                                                    if (meetJpeg.length > (int) (targetMaxBytes * 1.15)) {
                                                        state.adaptiveMeetQuality = Math.max(0.34f, q - 0.06f);
                                                    } else if (meetJpeg.length < (int) (targetMaxBytes * 0.72)) {
                                                        state.adaptiveMeetQuality = Math.min(maxQ, q + 0.025f);
                                                    }
                                                }
                                                long encNs = System.nanoTime() - encStartNs;
                                                double encMs = Math.clamp(encNs * 1e-6, 1.0, 250.0);
                                                state.emaMeetEncMs = (state.emaMeetEncMs <= 0.0) ? encMs : (state.emaMeetEncMs * 0.80 + encMs * 0.20);
                                                if (meetJpeg != null && !s.isClosing && !s.isFullyClosed() && s.voiceCamEnabled && s.browser != null) {
                                                    String b64 = Base64.getEncoder().encodeToString(meetJpeg);
                                                    SpatialBrowserKeyBridge.pushCamFrameBase64(s.browser, b64);
                                                }
                                            } finally {
                                                state.meetEncoding.set(false);
                                            }
                                        }
                                    }
                                    return;
                                }

                                int[] abgr = downsampleBytesBilinear(rawData, srcW, srcH, slot.ensureAbgrBuf(outW * outH), outW, outH);
                                if (abgr != null && !s.isClosing && !s.isFullyClosed()) {
                                    activeCall = sendCall && SpatialCallManager.isScreenInCall(s.getId());
                                    if (activeCall) {
                                        SpatialCallManager.onLocalCallCameraAbgr(s.getId(), abgr, outW, outH);
                                    }
                                    boolean wantNetCall = activeCall && SpatialCallManager.hasRemotePlayers();
                                    if (wantNetCall) {
                                        long netMaxFps = outW >= 1280 ? 20L : (outW >= 960 ? 25L : 30L);
                                        long netIntervalNs = Math.max(10_000_000L, (1_000_000_000L / Math.min(capturedEffectiveFps, netMaxFps)) - 2_000_000L);
                                        if (state.lastNetSendNs == 0L || (frameNowNs - state.lastNetSendNs) >= netIntervalNs) {
                                            if (state.netEncoding.compareAndSet(false, true)) {
                                                try {
                                                    state.lastNetSendNs = frameNowNs;
                                                    if (state.lastNetOutW != outW || state.adaptiveCallQuality <= 0.0f) {
                                                        state.lastNetOutW = outW;
                                                        state.adaptiveCallQuality = outW <= 640 ? 0.62f : (outW <= 960 ? 0.54f : 0.48f);
                                                    }
                                                    int targetMaxBytes = (outW <= 640 ? 30 : (outW <= 960 ? 48 : 74)) * 1024;
                                                    float maxQ = outW <= 640 ? 0.72f : (outW <= 960 ? 0.62f : 0.56f);
                                                    float q = state.adaptiveCallQuality;
                                                    byte[] callJpeg = encodeAbgrJpegBytes(abgr, outW, outH, q);
                                                    if (callJpeg != null) {
                                                        if (callJpeg.length > (int) (targetMaxBytes * 1.15)) {
                                                            state.adaptiveCallQuality = Math.max(0.24f, q - 0.06f);
                                                        } else if (callJpeg.length < (int) (targetMaxBytes * 0.72)) {
                                                            state.adaptiveCallQuality = Math.min(maxQ, q + 0.025f);
                                                        }
                                                        if (callJpeg.length > 160 * 1024) {
                                                            byte[] smaller = encodeAbgrJpegBytes(abgr, outW, outH, 0.26f);
                                                            if (smaller != null) {
                                                                callJpeg = smaller;
                                                            }
                                                        }
                                                    }
                                                    if (callJpeg != null && !s.isClosing && !s.isFullyClosed() && SpatialCallManager.isScreenInCall(s.getId())) {
                                                        SpatialCallManager.onLocalCallCameraFrame(s.getId(), callJpeg);
                                                    }
                                                } finally {
                                                    state.netEncoding.set(false);
                                                }
                                            }
                                        }
                                    }
                                    if (sendMeet && s.voiceCamEnabled && s.browser != null) {
                                        long meetIntervalNs = Math.max(10_000_000L, (1_000_000_000L / Math.max(1, capturedEffectiveFps)) - 2_000_000L);
                                        if (state.lastMeetSendNs == 0L || (frameNowNs - state.lastMeetSendNs) >= meetIntervalNs) {
                                            if (state.meetEncoding.compareAndSet(false, true)) {
                                                try {
                                                    long encStartNs = System.nanoTime();
                                                    state.meetEncStartNs = encStartNs;
                                                    state.lastMeetSendNs = frameNowNs;
                                                    if (state.lastMeetOutW != outW || state.adaptiveMeetQuality <= 0.0f) {
                                                        state.lastMeetOutW = outW;
                                                        state.adaptiveMeetQuality = outW <= 640 ? 0.72f : (outW <= 1280 ? 0.62f : 0.52f);
                                                    }
                                                    int targetMaxBytes = (outW <= 640 ? 42 : (outW <= 1280 ? 78 : 115)) * 1024;
                                                    float maxQ = outW <= 640 ? 0.78f : (outW <= 1280 ? 0.70f : 0.62f);
                                                    float q = state.adaptiveMeetQuality;
                                                    byte[] meetJpeg = encodeAbgrJpegBytes(abgr, outW, outH, q);
                                                    if (meetJpeg != null) {
                                                        if (meetJpeg.length > (int) (targetMaxBytes * 1.15)) {
                                                            state.adaptiveMeetQuality = Math.max(0.34f, q - 0.06f);
                                                        } else if (meetJpeg.length < (int) (targetMaxBytes * 0.72)) {
                                                            state.adaptiveMeetQuality = Math.min(maxQ, q + 0.025f);
                                                        }
                                                    }
                                                    long encNs = System.nanoTime() - encStartNs;
                                                    double encMs = Math.clamp(encNs * 1e-6, 1.0, 250.0);
                                                    state.emaMeetEncMs = (state.emaMeetEncMs <= 0.0) ? encMs : (state.emaMeetEncMs * 0.80 + encMs * 0.20);
                                                    if (meetJpeg != null && !s.isClosing && !s.isFullyClosed() && s.voiceCamEnabled && s.browser != null) {
                                                        String b64 = Base64.getEncoder().encodeToString(meetJpeg);
                                                        SpatialBrowserKeyBridge.pushCamFrameBase64(s.browser, b64);
                                                    }
                                                } finally {
                                                    state.meetEncoding.set(false);
                                                }
                                            }
                                        }
                                    }
                                }
                            } finally {
                                slot.inFlight.set(false);
                                state.pendingJobs.decrementAndGet();
                            }
                        });
                    } catch (Throwable submitErr) {
                        slot.inFlight.set(false);
                        state.pendingJobs.decrementAndGet();
                    }
                });
            } catch (Throwable t) {
                slot.inFlight.set(false);
                state.pendingJobs.decrementAndGet();
            } finally {
                isCapturingCam = false;
                captureCamPos = null;
                activeCamRenderTarget = null;
                captureTargetWidth = 0;
                captureTargetHeight = 0;
                SodiumCamIsolation.endCamCapture(mc, isoSnap);
                try {
                    mc.gameRenderer.mainCamera().update(dt);
                } catch (Throwable ignored) {}
                long totalCamNs = System.nanoTime() - camStartNs;
                double camMs = Math.clamp(totalCamNs * 1e-6, 0.2, 60.0);
                emaCamRenderMs = emaCamRenderMs * 0.85 + camMs * 0.15;
            }
            break; // Max 1 offscreen camera render per client frame
        }
    }

    private static DownsamplePlan getOrCreatePlan(int srcW, int srcH, int outW, int outH) {
        DownsamplePlan plan = cachedPlan;
        if (plan != null && plan.srcW() == srcW && plan.srcH() == srcH && plan.outW() == outW && plan.outH() == outH) {
            return plan;
        }
        double targetAspect = (double) outW / (double) outH;
        double srcAspect = (double) srcW / (double) srcH;
        int cropW, cropH, cropX, cropY;
        if (srcAspect > targetAspect) {
            cropH = srcH;
            cropW = Math.max(1, Math.min(srcW, (int) Math.round(srcH * targetAspect)));
            cropX = (srcW - cropW) / 2;
            cropY = 0;
        } else {
            cropW = srcW;
            cropH = Math.max(1, Math.min(srcH, (int) Math.round(srcW / targetAspect)));
            cropX = 0;
            cropY = (srcH - cropH) / 2;
        }
        int[] x0ByteOff = new int[outW];
        int[] x1ByteOff = new int[outW];
        int[] xFrac = new int[outW];
        double scaleX = (double) cropW / (double) outW;
        for (int x = 0; x < outW; x++) {
            double fx = Math.clamp(cropX + (x + 0.5) * scaleX - 0.5, 0.0, Math.max(0, srcW - 1));
            int x0 = (int) Math.floor(fx);
            int x1 = Math.min(srcW - 1, x0 + 1);
            x0ByteOff[x] = x0 * 4;
            x1ByteOff[x] = x1 * 4;
            xFrac[x] = (int) Math.round((fx - x0) * 256.0);
        }
        plan = new DownsamplePlan(srcW, srcH, outW, outH, cropW, cropH, cropY, x0ByteOff, x1ByteOff, xFrac);
        cachedPlan = plan;
        return plan;
    }

    /**
     * Aspect-ratio center-crop + Y-flip + 2x2 box / fixed-point bilinear downsample from raw RGBA bytes to packed little-endian ABGR ints.
     */
    private static int[] downsampleBytesBilinear(byte[] rawBytes, int srcW, int srcH, int[] out, int outW, int outH) {
        if (rawBytes == null || srcW <= 0 || srcH <= 0 || out == null || outW <= 0 || outH <= 0) return null;
        if (rawBytes.length < srcW * srcH * 4 || out.length < outW * outH) return null;

        final int rowStride = srcW * 4;
        if (srcW == outW && srcH == outH) {
            for (int y = 0; y < outH; y++) {
                int rowBase = (srcH - 1 - y) * rowStride;
                int outRow = y * outW;
                for (int x = 0; x < outW; x++) {
                    out[outRow + x] = ((int) INT_LE_HANDLE.get(rawBytes, rowBase + (x << 2))) | 0xFF000000;
                }
            }
            return out;
        }

        DownsamplePlan plan = getOrCreatePlan(srcW, srcH, outW, outH);
        final int cropW = plan.cropW();
        final int cropH = plan.cropH();
        final int cropY = plan.cropY();
        final int[] x0Off = plan.x0ByteOff();
        final int[] x1Off = plan.x1ByteOff();
        final int[] xFrac = plan.xFrac();
        final double scaleY = (double) cropH / (double) outH;

        if (cropW >= outW * 2 && cropH >= outH * 2) {
            for (int y = 0; y < outH; y++) {
                int srcY = cropY + (int) ((y + 0.25) * scaleY);
                int y0 = Math.clamp(srcY, 0, srcH - 1);
                int y1 = Math.min(srcH - 1, y0 + 1);
                int glY0 = Math.clamp(srcH - 1 - y0, 0, srcH - 1);
                int glY1 = Math.clamp(srcH - 1 - y1, 0, srcH - 1);
                int row0Base = glY0 * rowStride;
                int row1Base = glY1 * rowStride;
                int outRow = y * outW;
                for (int x = 0; x < outW; x++) {
                    int ox0 = x0Off[x];
                    int ox1 = x1Off[x];
                    int i00 = row0Base + ox0;
                    int i10 = row0Base + ox1;
                    int i01 = row1Base + ox0;
                    int i11 = row1Base + ox1;

                    int r = ((rawBytes[i00] & 0xFF) + (rawBytes[i10] & 0xFF)
                        + (rawBytes[i01] & 0xFF) + (rawBytes[i11] & 0xFF)) >>> 2;
                    int g = ((rawBytes[i00 + 1] & 0xFF) + (rawBytes[i10 + 1] & 0xFF)
                        + (rawBytes[i01 + 1] & 0xFF) + (rawBytes[i11 + 1] & 0xFF)) >>> 2;
                    int b = ((rawBytes[i00 + 2] & 0xFF) + (rawBytes[i10 + 2] & 0xFF)
                        + (rawBytes[i01 + 2] & 0xFF) + (rawBytes[i11 + 2] & 0xFF)) >>> 2;

                    out[outRow + x] = 0xFF000000 | (b << 16) | (g << 8) | r;
                }
            }
            return out;
        }

        for (int y = 0; y < outH; y++) {
            double fy = Math.clamp(cropY + (y + 0.5) * scaleY - 0.5, 0.0, Math.max(0, srcH - 1));
            int y0 = (int) Math.floor(fy);
            int y1 = Math.min(srcH - 1, y0 + 1);
            int yf = (int) Math.round((fy - y0) * 256.0);
            int invYf = 256 - yf;

            // GL/Vulkan framebuffer origin is bottom-left; top-down row 0 maps to srcH - 1
            int glY0 = Math.clamp(srcH - 1 - y0, 0, srcH - 1);
            int glY1 = Math.clamp(srcH - 1 - y1, 0, srcH - 1);
            int row0Base = glY0 * rowStride;
            int row1Base = glY1 * rowStride;
            int outRow = y * outW;

            for (int x = 0; x < outW; x++) {
                int xf = xFrac[x];
                int invXf = 256 - xf;
                int w00 = invXf * invYf;
                int w10 = xf * invYf;
                int w01 = invXf * yf;
                int w11 = xf * yf;

                int ox0 = x0Off[x];
                int ox1 = x1Off[x];
                int i00 = row0Base + ox0;
                int i10 = row0Base + ox1;
                int i01 = row1Base + ox0;
                int i11 = row1Base + ox1;

                int r = ((rawBytes[i00] & 0xFF) * w00 + (rawBytes[i10] & 0xFF) * w10
                    + (rawBytes[i01] & 0xFF) * w01 + (rawBytes[i11] & 0xFF) * w11) >>> 16;
                int g = ((rawBytes[i00 + 1] & 0xFF) * w00 + (rawBytes[i10 + 1] & 0xFF) * w10
                    + (rawBytes[i01 + 1] & 0xFF) * w01 + (rawBytes[i11 + 1] & 0xFF) * w11) >>> 16;
                int b = ((rawBytes[i00 + 2] & 0xFF) * w00 + (rawBytes[i10 + 2] & 0xFF) * w10
                    + (rawBytes[i01 + 2] & 0xFF) * w01 + (rawBytes[i11 + 2] & 0xFF) * w11) >>> 16;

                out[outRow + x] = 0xFF000000 | (b << 16) | (g << 8) | r;
            }
        }
        return out;
    }

    private static byte[] ensureEncoderImageBytes(JpegEncoderState enc, int outW, int outH) {
        if (enc.img == null || enc.imgW != outW || enc.imgH != outH) {
            enc.img = new BufferedImage(outW, outH, BufferedImage.TYPE_3BYTE_BGR);
            enc.imgBytes = ((DataBufferByte) enc.img.getRaster().getDataBuffer()).getData();
            enc.imgW = outW;
            enc.imgH = outH;
        }
        return enc.imgBytes;
    }

    private static byte[] writePreparedJpeg(JpegEncoderState enc, float quality) {
        try {
            enc.ios.clear();
            if (!enc.writerChecked) {
                enc.writerChecked = true;
                Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
                if (writers.hasNext()) {
                    enc.writer = writers.next();
                    enc.param = enc.writer.getDefaultWriteParam();
                    if (enc.param.canWriteCompressed()) {
                        enc.param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                        enc.param.setCompressionQuality(quality);
                        enc.lastQuality = quality;
                    }
                    if (enc.param instanceof JPEGImageWriteParam jpegParam) {
                        jpegParam.setOptimizeHuffmanTables(false);
                    }
                }
            } else if (enc.param != null && enc.param.canWriteCompressed() && Math.abs(enc.lastQuality - quality) > 0.01f) {
                enc.param.setCompressionQuality(quality);
                enc.lastQuality = quality;
            }

            if (enc.writer != null) {
                try {
                    enc.writer.setOutput(enc.ios);
                    enc.writer.write(null, new IIOImage(enc.img, null, null), enc.param);
                } finally {
                    try {
                        enc.writer.setOutput(null);
                    } catch (Throwable ignored) {}
                }
            } else {
                ImageIO.write(enc.img, "jpg", enc.ios);
            }
            return enc.ios.toByteArray();
        } catch (Throwable ignored) {
            if (enc.writer != null) {
                try {
                    enc.writer.dispose();
                } catch (Throwable ignored2) {}
                enc.writer = null;
                enc.writerChecked = false;
            }
            return null;
        }
    }

    private static byte[] encodeRawRgba1to1JpegBytes(byte[] rawBytes, int outW, int outH, float quality) {
        if (rawBytes == null || outW <= 0 || outH <= 0 || rawBytes.length < outW * outH * 4) return null;
        JpegEncoderState enc = JPEG_ENCODER_STATE.get();
        try {
            byte[] dst = ensureEncoderImageBytes(enc, outW, outH);
            final int srcRowStride = outW * 4;
            final int dstRowStride = outW * 3;
            for (int y = 0; y < outH; y++) {
                int srcOff = (outH - 1 - y) * srcRowStride;
                int dstOff = y * dstRowStride;
                int dstEnd = dstOff + dstRowStride;
                while (dstOff < dstEnd) {
                    dst[dstOff] = rawBytes[srcOff + 2];     // B
                    dst[dstOff + 1] = rawBytes[srcOff + 1]; // G
                    dst[dstOff + 2] = rawBytes[srcOff];     // R
                    srcOff += 4;
                    dstOff += 3;
                }
            }
            return writePreparedJpeg(enc, quality);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] encodeAbgrJpegBytes(int[] abgrPixels, int outW, int outH, float quality) {
        JpegEncoderState enc = JPEG_ENCODER_STATE.get();
        try {
            byte[] dst = ensureEncoderImageBytes(enc, outW, outH);
            int pixelCount = Math.min(abgrPixels.length, outW * outH);
            int dstMax = dst.length;
            for (int i = 0, j = 0; i < pixelCount && j + 2 < dstMax; i++, j += 3) {
                int p = abgrPixels[i];
                dst[j] = (byte) ((p >>> 16) & 0xFF);
                dst[j + 1] = (byte) ((p >>> 8) & 0xFF);
                dst[j + 2] = (byte) (p & 0xFF);
            }
            return writePreparedJpeg(enc, quality);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
