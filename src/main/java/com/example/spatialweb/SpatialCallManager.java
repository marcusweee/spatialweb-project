package com.example.spatialweb;

import com.example.spatialweb.network.SpatialCallS2CPayload;
import com.example.spatialweb.network.SpatialClientNetworking;
import com.example.spatialweb.network.SpatialStreamC2SPayload;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundEvents;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manages client-side state, remote video feeds, spatial call audio playback,
 * and UV hit/button bounds for the Screen-to-Screen Calling system.
 */
public final class SpatialCallManager {

    // Normalized UV coordinates (u: 0 left .. 1 right, v: 0 top .. 1 bottom) for the 3D overlay bottom pill bar
    public static final float CTRL_BAR_V_MIN = 0.835f;
    public static final float CTRL_BAR_V_MAX = 0.955f;
    public static final float CAM_BTN_U_MIN = 0.365f;
    public static final float CAM_BTN_U_MAX = 0.445f;
    public static final float MIC_BTN_U_MIN = 0.460f;
    public static final float MIC_BTN_U_MAX = 0.540f;
    public static final float END_BTN_U_MIN = 0.555f;
    public static final float END_BTN_U_MAX = 0.635f;

    public record RemoteTile(UUID screenId, String ownerName, boolean camEnabled, GpuTextureView textureView) {}
    private record AudioParams(float gain, float pan, float cutoff) {}

    private static final ExecutorService CALL_DECODE_POOL = createDecodePool();

    private static ExecutorService createDecodePool() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
            2,
            2,
            15L,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            r -> {
                Thread t = new Thread(r, "SpatialCall-Decoder");
                t.setDaemon(true);
                return t;
            }
        );
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static volatile boolean featureEnabled = false;
    private static volatile boolean serverVoicechatAvailable = true;
    private static volatile List<SpatialCallS2CPayload.CallScreenEntry> directory = List.of();
    private static final Map<UUID, SpatialCallS2CPayload.CallScreenEntry> ENTRY_BY_ID = new ConcurrentHashMap<>();
    private static final Map<UUID, SpatialCallS2CPayload.PendingCallRequest> PENDING_INCOMING_BY_TARGET = new ConcurrentHashMap<>();
    private static final Map<UUID, SpatialCallS2CPayload.PendingCallRequest> PENDING_OUTGOING_BY_CALLER = new ConcurrentHashMap<>();
    private static final Map<UUID, RemoteVideoFeed> VIDEO_FEEDS = new ConcurrentHashMap<>();
    private static final Map<UUID, CallAudioPlayer> AUDIO_PLAYERS = new ConcurrentHashMap<>();
    private static final Map<UUID, AudioParams> LAST_AUDIO_PARAMS = new ConcurrentHashMap<>();
    private static final Map<UUID, PopupTextureCache> POPUP_CARDS = new ConcurrentHashMap<>();
    private static final Map<String, PopupTextureCache> SIDE_BUTTON_CARDS = new ConcurrentHashMap<>();
    private static volatile boolean loggedAudioLineError = false;
    private static volatile boolean loggedReceivingAudio = false;
    private static volatile long lastLocalVoiceMs = 0L;
    private static volatile long lastRingChimeMs = 0L;

    private static final class JpegDecoderState {
        ImageReader reader;
        boolean readerChecked = false;
        int[] rgbScratch = null;

        int[] abgrScratch = null;

        BufferedImage decode(byte[] data) throws IOException {
            if (!this.readerChecked) {
                this.readerChecked = true;
                Iterator<ImageReader> iter = ImageIO.getImageReadersByFormatName("jpeg");
                if (iter.hasNext()) {
                    this.reader = iter.next();
                }
            }
            if (this.reader != null) {
                try (MemoryCacheImageInputStream iis = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
                    this.reader.setInput(iis, true, true);
                    return this.reader.read(0);
                } catch (Throwable t) {
                    try { this.reader.dispose(); } catch (Throwable ignored) {}
                    this.reader = null;
                    this.readerChecked = false;
                } finally {
                    if (this.reader != null) {
                        try { this.reader.setInput(null); } catch (Throwable ignored) {}
                    }
                }
            }
            return ImageIO.read(new ByteArrayInputStream(data));
        }

        int[] ensureScratch(int len) {
            if (this.rgbScratch == null || this.rgbScratch.length < len) {
                this.rgbScratch = new int[len];
            }
            return this.rgbScratch;
        }

        int[] ensureAbgrScratch(int len) {
            if (this.abgrScratch == null || this.abgrScratch.length < len) {
                this.abgrScratch = new int[len];
            }
            return this.abgrScratch;
        }
    }

    private static final ThreadLocal<JpegDecoderState> JPEG_DECODER = ThreadLocal.withInitial(JpegDecoderState::new);

    private static final class FrameBuffer {
        final int width;
        final int height;
        final ByteBuffer rgba;

        FrameBuffer(int width, int height) {
            this.width = width;
            this.height = height;
            this.rgba = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        }
    }

    private static final class RemoteVideoFeed {
        GpuTexture texture;
        GpuTextureView textureView;
        final AtomicReference<FrameBuffer> pendingFrame = new AtomicReference<>(null);
        final AtomicReference<FrameBuffer> recycleFrame = new AtomicReference<>(null);
        final AtomicBoolean uploadQueued = new AtomicBoolean(false);
        final AtomicBoolean decodeInFlight = new AtomicBoolean(false);
        volatile long lastFrameMs = 0L;

        void closeOnRenderThread() {
            pendingFrame.set(null);
            recycleFrame.set(null);
            uploadQueued.set(false);
            if (textureView != null) {
                try { textureView.close(); } catch (Throwable ignored) {}
                textureView = null;
            }
            if (texture != null) {
                try { texture.close(); } catch (Throwable ignored) {}
                texture = null;
            }
        }
    }

    private static final class PopupTextureCache {
        GpuTexture texture;
        GpuTextureView textureView;
        String key = "";
        int hoverState = -1;
        NativeImage pendingImage;
        String pendingKey = "";
        String pendingDebugName = "SpatialCallPopup";
        int pendingHoverState = -1;
        volatile boolean uploadQueued = false;

        void closeGpu() {
            if (textureView != null) {
                try { textureView.close(); } catch (Throwable ignored) {}
                textureView = null;
            }
            if (texture != null) {
                try { texture.close(); } catch (Throwable ignored) {}
                texture = null;
            }
            key = "";
            hoverState = -1;
        }

        void close() {
            synchronized (this) {
                if (pendingImage != null) {
                    try { pendingImage.close(); } catch (Throwable ignored) {}
                    pendingImage = null;
                }
                pendingKey = "";
            }
            closeGpu();
        }
    }

    private static final class CallAudioPlayer {
        private static final int SAMPLE_RATE = 48000;
        private volatile boolean running = true;
        private volatile float gain;
        private volatile float pan;
        private volatile float cutoff;
        private final ArrayBlockingQueue<short[]> queue = new ArrayBlockingQueue<>(32);
        private final Thread thread;

        CallAudioPlayer(UUID targetScreenId) {
            AudioParams initParams = LAST_AUDIO_PARAMS.getOrDefault(targetScreenId, new AudioParams(0.85f, 0.0f, 20000.0f));
            this.gain = initParams.gain();
            this.pan = initParams.pan();
            this.cutoff = initParams.cutoff();
            this.thread = new Thread(this::loop, "SpatialCall-Audio-" + targetScreenId);
            this.thread.setDaemon(true);
            this.thread.start();
        }

        void updateParams(float gain, float pan, float cutoff) {
            this.gain = Math.clamp(gain, 0.0f, 1.0f);
            this.pan = Math.clamp(pan, -1.0f, 1.0f);
            this.cutoff = Math.clamp(cutoff, 300.0f, 22000.0f);
        }

        void offerPcm(short[] pcm, float srcGain) {
            if (!running || pcm == null || pcm.length == 0) return;
            short[] scaled = new short[pcm.length];
            for (int i = 0; i < pcm.length; i++) {
                scaled[i] = (short) Math.clamp(Math.round(pcm[i] * srcGain), -32768, 32767);
            }
            while (!queue.offer(scaled)) {
                queue.poll();
            }
        }

        void stop() {
            running = false;
            thread.interrupt();
            queue.clear();
        }

        private void loop() {
            AudioFormat fmt = new AudioFormat(SAMPLE_RATE, 16, 2, true, false);
            SourceDataLine line = null;
            byte[] outBuf = new byte[4096];
            double lpState = 0.0;
            long lastAudioAtMs = System.currentTimeMillis();

            try {
                while (running) {
                    short[] pcm = queue.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS);
                    long now = System.currentTimeMillis();
                    if (pcm == null) {
                        if (line != null && (now - lastAudioAtMs) >= 1500L) {
                            try { line.stop(); line.close(); } catch (Throwable ignored) {}
                            line = null;
                        }
                        continue;
                    }
                    lastAudioAtMs = now;
                    float g = this.gain;
                    if (g <= 0.002f) {
                        continue;
                    }
                    if (line == null) {
                        DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
                        if (AudioSystem.isLineSupported(info)) {
                            line = (SourceDataLine) AudioSystem.getLine(info);
                            line.open(fmt, 15360);
                            line.start();
                        } else if (!loggedAudioLineError) {
                            loggedAudioLineError = true;
                            System.err.println("[SpatialWeb] CallAudioPlayer: SourceDataLine not supported for 48kHz stereo PCM.");
                        }
                    }
                    if (line == null) continue;

                    int needed = pcm.length * 4;
                    if (outBuf.length < needed) {
                        outBuf = new byte[needed];
                    }
                    float p = this.pan;
                    float c = this.cutoff;
                    float leftGain = g * Math.min(1.0f, 1.0f - p);
                    float rightGain = g * Math.min(1.0f, 1.0f + p);
                    double rc = 1.0 / (2.0 * Math.PI * c);
                    double dt = 1.0 / SAMPLE_RATE;
                    double alpha = (c >= 19000.0f) ? 1.0 : (dt / (rc + dt));

                    for (int i = 0; i < pcm.length; i++) {
                        lpState = lpState + alpha * (pcm[i] - lpState);
                        int lVal = Math.clamp((int) Math.round(lpState * leftGain), -32768, 32767);
                        int rVal = Math.clamp((int) Math.round(lpState * rightGain), -32768, 32767);
                        int o = i * 4;
                        outBuf[o] = (byte) (lVal & 0xFF);
                        outBuf[o + 1] = (byte) ((lVal >> 8) & 0xFF);
                        outBuf[o + 2] = (byte) (rVal & 0xFF);
                        outBuf[o + 3] = (byte) ((rVal >> 8) & 0xFF);
                    }
                    line.write(outBuf, 0, needed);
                }
            } catch (InterruptedException ignored) {
            } catch (Throwable t) {
                if (!loggedAudioLineError) {
                    loggedAudioLineError = true;
                    System.err.println("[SpatialWeb] CallAudioPlayer audio error: " + t.getMessage());
                }
            } finally {
                if (line != null) {
                    try { line.stop(); line.close(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    private SpatialCallManager() {}

    public static boolean isCallTabAvailable() {
        if (SpatialClientNetworking.isServerAvailable()) return true;
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.hasSingleplayerServer();
    }

    public static boolean isFeatureEnabled() {
        return featureEnabled;
    }

    public static boolean isServerVoicechatAvailable() {
        return serverVoicechatAvailable;
    }

    public static SpatialCallS2CPayload.PendingCallRequest getIncomingRequest(UUID screenId) {
        if (screenId == null) return null;
        SpatialCallS2CPayload.PendingCallRequest req = PENDING_INCOMING_BY_TARGET.get(screenId);
        return (req != null && System.currentTimeMillis() < req.expiresAtMs()) ? req : null;
    }

    public static SpatialCallS2CPayload.PendingCallRequest getOutgoingRequest(UUID screenId) {
        if (screenId == null) return null;
        SpatialCallS2CPayload.PendingCallRequest req = PENDING_OUTGOING_BY_CALLER.get(screenId);
        return (req != null && System.currentTimeMillis() < req.expiresAtMs()) ? req : null;
    }

    public static boolean hasLocalActiveCallMic() {
        if (!SpatialVoiceMicBridge.isVoicechatAvailable()) return false;
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (s.isClosing || s.isFullyClosed()) continue;
            SpatialCallS2CPayload.CallScreenEntry entry = ENTRY_BY_ID.get(s.getId());
            if (entry != null && entry.activeCallId() != null && entry.callMicEnabled()) {
                return true;
            }
        }
        return false;
    }

    public static void onLocalClientVoiceAudio(short[] rawAudio) {
        if (rawAudio == null || rawAudio.length == 0) return;
        lastLocalVoiceMs = System.currentTimeMillis();
        if (serverVoicechatAvailable) {
            return; // Server receives SVC MicrophonePacketEvent directly
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return;
        String curDim = mc.level.dimension().identifier().toString();
        var eye = mc.player.getEyePosition();

        SpatialScreen bestSrc = null;
        double bestDistSq = Double.MAX_VALUE;
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (s.isClosing || s.isFullyClosed()) continue;
            if (s.dimension != null && !curDim.equals(s.dimension)) continue;
            SpatialCallS2CPayload.CallScreenEntry entry = ENTRY_BY_ID.get(s.getId());
            if (entry == null || entry.activeCallId() == null || !entry.callMicEnabled()) continue;
            double dSq = eye.distanceToSqr(s.position);
            double maxDist = Math.max(3.0, s.audioMaxDistance);
            if (dSq < maxDist * maxDist && dSq < bestDistSq) {
                bestDistSq = dSq;
                bestSrc = s;
            }
        }
        if (bestSrc == null) return;

        byte[] encoded = SpatialVoiceMicBridge.encodeOpusSafe(rawAudio);
        if (encoded != null && encoded.length > 0) {
            SpatialClientNetworking.sendStreamRelay(bestSrc.getId(), SpatialStreamC2SPayload.KIND_CALL_AUDIO_OPUS, encoded);
        } else {
            byte[] pcmBytes = new byte[rawAudio.length * 2];
            for (int i = 0; i < rawAudio.length; i++) {
                short v = rawAudio[i];
                pcmBytes[i * 2] = (byte) (v & 0xFF);
                pcmBytes[i * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
            }
            SpatialClientNetworking.sendStreamRelay(bestSrc.getId(), SpatialStreamC2SPayload.KIND_CALL_AUDIO_PCM, pcmBytes);
        }
    }

    public static void tickClient() {
        long now = System.currentTimeMillis();
        if (now - lastLocalVoiceMs > 180L) {
            SpatialVoiceMicBridge.decayLiveMicLevel();
        }
        if (PENDING_INCOMING_BY_TARGET.isEmpty()) return;
        if (now - lastRingChimeMs < 2800L) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return;
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (s.isClosing || s.isFullyClosed()) continue;
            if (getIncomingRequest(s.getId()) != null && s.position.distanceToSqr(mc.player.position()) <= 28.0 * 28.0) {
                lastRingChimeMs = now;
                mc.player.playSound(SoundEvents.NOTE_BLOCK_BELL.value(), 0.55f, 1.35f);
                break;
            }
        }
    }

    public static List<SpatialCallS2CPayload.CallScreenEntry> getDirectory() {
        return directory;
    }

    public static SpatialCallS2CPayload.CallScreenEntry getEntry(UUID screenId) {
        return screenId == null ? null : ENTRY_BY_ID.get(screenId);
    }

    public static boolean isOwnerCallsEnabled(UUID screenId) {
        SpatialCallS2CPayload.CallScreenEntry entry = getEntry(screenId);
        return entry != null && entry.ownerCallsEnabled();
    }

    public static boolean isScreenInCall(UUID screenId) {
        if (screenId == null) return false;
        SpatialCallS2CPayload.CallScreenEntry entry = ENTRY_BY_ID.get(screenId);
        return entry != null && entry.activeCallId() != null;
    }

    public static boolean hasAnyActiveCall() {
        for (SpatialCallS2CPayload.CallScreenEntry entry : directory) {
            if (entry.activeCallId() != null) return true;
        }
        return false;
    }

    public static int getCallParticipantCount(UUID callId) {
        if (callId == null) return 0;
        int count = 0;
        for (SpatialCallS2CPayload.CallScreenEntry entry : directory) {
            if (callId.equals(entry.activeCallId())) count++;
        }
        return count;
    }

    public static boolean isCallCamEnabled(UUID screenId) {
        SpatialCallS2CPayload.CallScreenEntry entry = getEntry(screenId);
        return entry != null && entry.callCamEnabled();
    }

    public static boolean isCallMicEnabled(UUID screenId) {
        SpatialCallS2CPayload.CallScreenEntry entry = getEntry(screenId);
        return entry != null && entry.callMicEnabled();
    }

    public static boolean shouldCaptureCameraForScreen(SpatialScreen screen) {
        if (screen == null || screen.isClosing || screen.isFullyClosed()) return false;
        SpatialCallS2CPayload.CallScreenEntry entry = ENTRY_BY_ID.get(screen.getId());
        if (entry == null || entry.activeCallId() == null || !entry.callCamEnabled()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return false;
        String curDim = mc.level.dimension().identifier().toString();
        if (screen.dimension != null && !curDim.equals(screen.dimension)) return false;
        if (entry.cameraHostUuid() != null) {
            return mc.player.getUUID().equals(entry.cameraHostUuid());
        }
        // Only fall back when playing solo singleplayer (no remote players) AND within loaded client chunks
        if (mc.hasSingleplayerServer() && !hasRemotePlayers()) {
            double maxDist = Math.max(48.0, mc.options.getEffectiveRenderDistance() * 16.0 - 16.0);
            return mc.player.position().distanceToSqr(screen.position) <= maxDist * maxDist;
        }
        return false;
    }

    public static boolean hasRemotePlayers() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return false;
        if (mc.hasSingleplayerServer() && mc.getSingleplayerServer() != null) {
            return mc.getSingleplayerServer().getPlayerList().getPlayerCount() > 1;
        }
        if (mc.getConnection() != null) {
            return mc.getConnection().getOnlinePlayers().size() > 1;
        }
        return false;
    }

    public static void onLocalCallCameraAbgr(UUID sourceScreenId, int[] abgrPixels, int w, int h) {
        if (sourceScreenId == null || abgrPixels == null || w <= 0 || h <= 0) return;
        if (abgrPixels.length < w * h || !isScreenInCall(sourceScreenId)) return;
        RemoteVideoFeed feed = VIDEO_FEEDS.computeIfAbsent(sourceScreenId, k -> new RemoteVideoFeed());
        FrameBuffer fb = acquireFrameBuffer(feed, w, h);
        fb.rgba.clear();
        fb.rgba.asIntBuffer().put(abgrPixels, 0, w * h);
        fb.rgba.position(0).limit(w * h * 4);
        publishFrame(feed, fb);
    }

    public static void onLocalCallCameraFrame(UUID sourceScreenId, byte[] jpegBytes) {
        if (sourceScreenId == null || jpegBytes == null || jpegBytes.length == 0) return;
        if (!isScreenInCall(sourceScreenId)) return;
        if (jpegBytes.length <= 180 * 1024) {
            SpatialClientNetworking.sendStreamRelay(sourceScreenId, SpatialStreamC2SPayload.KIND_CALL_VIDEO_JPEG, jpegBytes);
        }
    }

    public static void onCallStreamPacket(UUID sourceScreenId, byte kind, byte[] data) {
        if (sourceScreenId == null || data == null || data.length == 0) return;
        if (kind == SpatialStreamC2SPayload.KIND_CALL_VIDEO_JPEG) {
            if (isScreenInCall(sourceScreenId)) {
                decodeIntoFeed(sourceScreenId, data);
            }
        } else if (kind == SpatialStreamC2SPayload.KIND_CALL_AUDIO_OPUS || kind == SpatialStreamC2SPayload.KIND_CALL_AUDIO_PCM) {
            if (data.length <= 36) return;
            ByteBuffer bb = ByteBuffer.wrap(data);
            UUID targetScreenId = new UUID(bb.getLong(), bb.getLong());
            UUID speakerId = new UUID(bb.getLong(), bb.getLong());
            float srcGain = bb.getFloat();
            if (!isScreenInCall(targetScreenId)) return;
            byte[] payload = new byte[data.length - 36];
            bb.get(payload);
            short[] pcm;
            if (kind == SpatialStreamC2SPayload.KIND_CALL_AUDIO_OPUS) {
                pcm = SpatialVoiceMicBridge.decodeOpusSafe(speakerId, payload);
            } else {
                int samples = payload.length / 2;
                pcm = new short[samples];
                for (int i = 0; i < samples; i++) {
                    int lo = payload[i * 2] & 0xFF;
                    int hi = payload[i * 2 + 1];
                    pcm[i] = (short) ((hi << 8) | lo);
                }
            }
            if (pcm != null && pcm.length > 0) {
                if (!loggedReceivingAudio) {
                    loggedReceivingAudio = true;
                    System.out.println("[SpatialWeb] CallAudio receiving voice stream for screen " + targetScreenId);
                }
                CallAudioPlayer player = AUDIO_PLAYERS.computeIfAbsent(targetScreenId, CallAudioPlayer::new);
                player.offerPcm(pcm, srcGain);
            }
        }
    }

    private static FrameBuffer acquireFrameBuffer(RemoteVideoFeed feed, int w, int h) {
        FrameBuffer recycled = feed.recycleFrame.getAndSet(null);
        if (recycled != null && recycled.width == w && recycled.height == h) {
            return recycled;
        }
        return new FrameBuffer(w, h);
    }

    private static void publishFrame(RemoteVideoFeed feed, FrameBuffer fb) {
        FrameBuffer prev = feed.pendingFrame.getAndSet(fb);
        if (prev != null && prev.width == fb.width && prev.height == fb.height) {
            feed.recycleFrame.compareAndSet(null, prev);
        }
        feed.lastFrameMs = System.currentTimeMillis();
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && feed.uploadQueued.compareAndSet(false, true)) {
            mc.execute(() -> uploadPendingFrame(feed));
        }
    }

    private static void decodeIntoFeed(UUID screenId, byte[] jpegData) {
        RemoteVideoFeed feed = VIDEO_FEEDS.computeIfAbsent(screenId, k -> new RemoteVideoFeed());
        if (!feed.decodeInFlight.compareAndSet(false, true)) {
            return;
        }
        CALL_DECODE_POOL.submit(() -> {
            try {
                JpegDecoderState dec = JPEG_DECODER.get();
                BufferedImage bi = dec.decode(jpegData);
                if (bi != null) {
                    int w = bi.getWidth();
                    int h = bi.getHeight();
                    int count = w * h;
                    int[] abgrOut = dec.ensureAbgrScratch(count);
                    if (bi.getType() == BufferedImage.TYPE_3BYTE_BGR
                        && bi.getRaster().getDataBuffer() instanceof DataBufferByte dbb) {
                        byte[] bgr = dbb.getData();
                        if (bgr.length >= count * 3) {
                            int idx = 0;
                            for (int i = 0; i < count; i++) {
                                int b = bgr[idx] & 0xFF;
                                int g = bgr[idx + 1] & 0xFF;
                                int r = bgr[idx + 2] & 0xFF;
                                abgrOut[i] = 0xFF000000 | (b << 16) | (g << 8) | r;
                                idx += 3;
                            }
                        }
                    } else {
                        int[] argb = dec.ensureScratch(count);
                        bi.getRGB(0, 0, w, h, argb, 0, w);
                        for (int i = 0; i < count; i++) {
                            int px = argb[i];
                            int r = (px >>> 16) & 0xFF;
                            int g = (px >>> 8) & 0xFF;
                            int b = px & 0xFF;
                            abgrOut[i] = 0xFF000000 | (b << 16) | (g << 8) | r;
                        }
                    }
                    FrameBuffer fb = acquireFrameBuffer(feed, w, h);
                    fb.rgba.clear();
                    fb.rgba.asIntBuffer().put(abgrOut, 0, count);
                    fb.rgba.position(0).limit(count * 4);
                    publishFrame(feed, fb);
                }
            } catch (Throwable ignored) {
            } finally {
                feed.decodeInFlight.set(false);
            }
        });
    }

    private static void uploadPendingFrame(RemoteVideoFeed feed) {
        feed.uploadQueued.set(false);
        FrameBuffer fb = feed.pendingFrame.getAndSet(null);
        if (fb == null) return;
        try {
            int w = fb.width;
            int h = fb.height;
            if (feed.texture == null || feed.texture.getWidth(0) != w || feed.texture.getHeight(0) != h) {
                if (feed.textureView != null) feed.textureView.close();
                if (feed.texture != null) feed.texture.close();

                feed.texture = RenderSystem.getDevice().createTexture(
                    "SpatialCallFeed",
                    GpuTexture.USAGE_COPY_DST
                        | GpuTexture.USAGE_COPY_SRC
                        | GpuTexture.USAGE_TEXTURE_BINDING
                        | GpuTexture.USAGE_RENDER_ATTACHMENT,
                    GpuFormat.RGBA8_UNORM,
                    w,
                    h,
                    1,
                    1
                );
                feed.textureView = RenderSystem.getDevice().createTextureView(feed.texture);
            }
            fb.rgba.position(0).limit(w * h * 4);
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(feed.texture, fb.rgba, 0, 0, 0, 0, w, h);
            feed.recycleFrame.set(fb);
        } catch (Throwable ignored) {
        }
    }

    public static void onServerCallState(
        boolean enabled,
        boolean serverVcAvail,
        List<SpatialCallS2CPayload.CallScreenEntry> screens,
        List<SpatialCallS2CPayload.PendingCallRequest> pendingRequests
    ) {
        Map<UUID, UUID> prevCalls = new HashMap<>();
        for (SpatialCallS2CPayload.CallScreenEntry e : ENTRY_BY_ID.values()) {
            if (e.activeCallId() != null) {
                prevCalls.put(e.screenId(), e.activeCallId());
            }
        }
        Set<UUID> prevIncomingTargets = new HashSet<>(PENDING_INCOMING_BY_TARGET.keySet());

        featureEnabled = enabled;
        serverVoicechatAvailable = serverVcAvail;
        List<SpatialCallS2CPayload.CallScreenEntry> list = (screens != null) ? List.copyOf(screens) : List.of();
        directory = list;
        ENTRY_BY_ID.clear();
        Set<UUID> activeCallScreenIds = new HashSet<>();
        for (SpatialCallS2CPayload.CallScreenEntry entry : list) {
            ENTRY_BY_ID.put(entry.screenId(), entry);
            if (entry.activeCallId() != null) {
                activeCallScreenIds.add(entry.screenId());
            }
        }

        PENDING_INCOMING_BY_TARGET.clear();
        PENDING_OUTGOING_BY_CALLER.clear();
        if (pendingRequests != null) {
            long now = System.currentTimeMillis();
            for (SpatialCallS2CPayload.PendingCallRequest req : pendingRequests) {
                if (now < req.expiresAtMs()) {
                    PENDING_INCOMING_BY_TARGET.put(req.targetScreenId(), req);
                    PENDING_OUTGOING_BY_CALLER.put(req.callerScreenId(), req);
                }
            }
        }

        boolean anyEntered = false;
        boolean anyNewRing = false;
        Minecraft mc = Minecraft.getInstance();
        for (SpatialScreen s : SpatialManager.SCREENS) {
            SpatialCallS2CPayload.CallScreenEntry entry = ENTRY_BY_ID.get(s.getId());
            if (entry != null) {
                s.camResolution = SpatialScreen.CamResolution.fromOrdinal(entry.camResOrdinal());
                s.camFps = SpatialScreen.CamFps.fromOrdinal(entry.camFpsOrdinal());
                SpatialVoiceCamBridge.updateScreenCamFps(s);
            }
            UUID prevCall = prevCalls.get(s.getId());
            boolean nowInCall = activeCallScreenIds.contains(s.getId());
            if ((prevCall != null) != nowInCall) {
                s.forceSpatialAudioSync();
                if (nowInCall) {
                    anyEntered = true;
                }
            }
            if (!prevIncomingTargets.contains(s.getId()) && PENDING_INCOMING_BY_TARGET.containsKey(s.getId())) {
                if (mc != null && mc.player != null && s.position.distanceToSqr(mc.player.position()) <= 28.0 * 28.0) {
                    anyNewRing = true;
                }
            }
        }

        if (anyEntered && mc != null && mc.player != null) {
            mc.player.playSound(SoundEvents.NOTE_BLOCK_CHIME.value(), 0.55f, 1.35f);
        } else if (anyNewRing && mc != null && mc.player != null) {
            lastRingChimeMs = System.currentTimeMillis();
            mc.player.playSound(SoundEvents.NOTE_BLOCK_BELL.value(), 0.65f, 1.35f);
        }

        Iterator<Map.Entry<UUID, PopupTextureCache>> popupIt = POPUP_CARDS.entrySet().iterator();
        while (popupIt.hasNext()) {
            Map.Entry<UUID, PopupTextureCache> e = popupIt.next();
            UUID sid = e.getKey();
            if (!PENDING_INCOMING_BY_TARGET.containsKey(sid) && !PENDING_OUTGOING_BY_CALLER.containsKey(sid)) {
                e.getValue().close();
                popupIt.remove();
            }
        }

        if (!PENDING_INCOMING_BY_TARGET.isEmpty() || !PENDING_OUTGOING_BY_CALLER.isEmpty()) {
            boolean needSideTextures = false;
            for (SpatialScreen s : SpatialManager.SCREENS) {
                if (getIncomingRequest(s.getId()) != null || getOutgoingRequest(s.getId()) != null) {
                    getOrCreateCallBannerInfoTexture(s, true);
                    needSideTextures = true;
                }
            }
            if (needSideTextures) {
                getOrCreateSideActionTexture("ACCEPT", false, true);
                getOrCreateSideActionTexture("ACCEPT", true, true);
                getOrCreateSideActionTexture("DECLINE", false, true);
                getOrCreateSideActionTexture("DECLINE", true, true);
                getOrCreateSideActionTexture("CANCEL", false, true);
                getOrCreateSideActionTexture("CANCEL", true, true);
            }
        }

        // Stop audio players & release video feeds for screens no longer in an active call
        Iterator<Map.Entry<UUID, CallAudioPlayer>> audioIt = AUDIO_PLAYERS.entrySet().iterator();
        while (audioIt.hasNext()) {
            Map.Entry<UUID, CallAudioPlayer> e = audioIt.next();
            if (!activeCallScreenIds.contains(e.getKey())) {
                e.getValue().stop();
                audioIt.remove();
            }
        }
        Iterator<Map.Entry<UUID, RemoteVideoFeed>> vidIt = VIDEO_FEEDS.entrySet().iterator();
        while (vidIt.hasNext()) {
            Map.Entry<UUID, RemoteVideoFeed> e = vidIt.next();
            SpatialCallS2CPayload.CallScreenEntry cur = ENTRY_BY_ID.get(e.getKey());
            if (!activeCallScreenIds.contains(e.getKey()) || cur == null || !cur.callCamEnabled()) {
                e.getValue().closeOnRenderThread();
                SodiumCamIsolation.cleanupScreen(e.getKey());
                if (!activeCallScreenIds.contains(e.getKey())) {
                    vidIt.remove();
                }
            }
        }

        if (mc != null && mc.gui != null && mc.gui.screen() instanceof SpatialScreenSettingsScreen settingsScreen) {
            settingsScreen.onCallDirectoryUpdated();
        }
    }

    public static List<RemoteTile> getRemoteTilesForScreen(UUID viewerScreenId) {
        if (viewerScreenId == null) return List.of();
        List<RemoteTile> tiles = new ArrayList<>();
        fillRemoteTilesForScreen(viewerScreenId, tiles);
        return tiles;
    }

    public static void fillRemoteTilesForScreen(UUID viewerScreenId, List<RemoteTile> out) {
        if (out == null) return;
        out.clear();
        if (viewerScreenId == null) return;
        SpatialCallS2CPayload.CallScreenEntry viewer = ENTRY_BY_ID.get(viewerScreenId);
        if (viewer == null || viewer.activeCallId() == null) return;
        UUID callId = viewer.activeCallId();

        long now = System.currentTimeMillis();
        for (SpatialCallS2CPayload.CallScreenEntry e : directory) {
            if (callId.equals(e.activeCallId()) && !viewerScreenId.equals(e.screenId())) {
                RemoteVideoFeed feed = VIDEO_FEEDS.get(e.screenId());
                GpuTextureView tv = (e.callCamEnabled() && feed != null && feed.textureView != null && (now - feed.lastFrameMs) <= 4000L)
                    ? feed.textureView
                    : null;
                out.add(new RemoteTile(e.screenId(), e.ownerName(), e.callCamEnabled(), tv));
            }
        }
    }

    public static GpuTextureView getLocalPreviewTextureView(UUID screenId) {
        if (screenId == null) return null;
        SpatialCallS2CPayload.CallScreenEntry e = ENTRY_BY_ID.get(screenId);
        if (e == null || e.activeCallId() == null || !e.callCamEnabled()) return null;
        RemoteVideoFeed feed = VIDEO_FEEDS.get(screenId);
        if (feed != null && feed.textureView != null && (System.currentTimeMillis() - feed.lastFrameMs) <= 4000L) {
            return feed.textureView;
        }
        return null;
    }

    public static String formatCallSourceLocation(UUID otherScreenId, SpatialScreen localScreen) {
        SpatialCallS2CPayload.CallScreenEntry entry = getEntry(otherScreenId);
        if (entry == null) return "";
        String dim = entry.dimension() != null ? entry.dimension() : "";
        String shortDim;
        if (dim.endsWith("overworld")) shortDim = "Overworld";
        else if (dim.endsWith("the_nether")) shortDim = "Nether";
        else if (dim.endsWith("the_end")) shortDim = "End";
        else {
            int colon = dim.indexOf(':');
            shortDim = (colon >= 0 && colon + 1 < dim.length()) ? dim.substring(colon + 1) : (dim.isEmpty() ? "World" : dim);
        }
        String base = shortDim + " • " + Math.round(entry.x()) + ", " + Math.round(entry.y()) + ", " + Math.round(entry.z());
        if (localScreen != null && localScreen.dimension != null && localScreen.dimension.equals(entry.dimension())) {
            double dist = Math.sqrt(localScreen.position.distanceToSqr(entry.x(), entry.y(), entry.z()));
            return base + " • " + Math.round(dist) + "m";
        }
        return base;
    }

    public static GpuTextureView getOrCreateCallBannerInfoTexture(SpatialScreen screen) {
        return getOrCreateCallBannerInfoTexture(screen, false);
    }

    private static GpuTextureView getOrCreateCallBannerInfoTexture(SpatialScreen screen, boolean immediateOutsidePass) {
        if (screen == null) return null;
        UUID screenId = screen.getId();
        SpatialCallS2CPayload.PendingCallRequest incoming = getIncomingRequest(screenId);
        SpatialCallS2CPayload.PendingCallRequest outgoing = (incoming == null) ? getOutgoingRequest(screenId) : null;
        if (incoming == null && outgoing == null) return null;

        UUID otherId = incoming != null ? incoming.callerScreenId() : outgoing.targetScreenId();
        String whereStr = formatCallSourceLocation(otherId, screen);
        String whoStr = incoming != null
            ? (incoming.callerOwnerName() != null ? incoming.callerOwnerName() : "Player")
            : (outgoing.targetOwnerName() != null ? outgoing.targetOwnerName() : "Player");
        boolean isInvite = incoming != null && incoming.existingCallId() != null;

        String cacheKey = (incoming != null ? "IN|" : "OUT|") + isInvite + "|" + whoStr + "|" + whereStr;
        PopupTextureCache cache = POPUP_CARDS.computeIfAbsent(screenId, k -> new PopupTextureCache());
        if (cache.textureView != null && Objects.equals(cache.key, cacheKey)) {
            return cache.textureView;
        }
        if (!immediateOutsidePass && Objects.equals(cache.pendingKey, cacheKey)) {
            return cache.textureView;
        }

        int texW = 640;
        int texH = 112;
        BufferedImage img = new BufferedImage(texW, texH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setComposite(AlphaComposite.Clear);
            g.fillRect(0, 0, texW, texH);
            g.setComposite(AlphaComposite.SrcOver);

            int pad = 4;
            int w = texW - pad * 2;
            int h = texH - pad * 2;
            RoundRectangle2D.Float pillShape = new RoundRectangle2D.Float(pad, pad, w, h, h, h);
            g.setPaint(new GradientPaint(0, pad, new Color(13, 21, 36, 240), 0, pad + h, new Color(7, 12, 22, 245)));
            g.fill(pillShape);

            Color accent = incoming != null ? new Color(56, 189, 248) : new Color(52, 211, 153);
            g.setStroke(new BasicStroke(2.2f));
            g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 210));
            g.draw(pillShape);

            // Live indicator dot
            int dotR = 11;
            int dotX = pad + 28;
            int dotY = pad + (h - dotR) / 2;
            g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 80));
            g.fillOval(dotX - 4, dotY - 4, dotR + 8, dotR + 8);
            g.setColor(accent);
            g.fillOval(dotX, dotY, dotR, dotR);

            int textX = dotX + dotR + 18;
            int maxTextW = w - (textX - pad) - 28;

            String headline = incoming != null
                ? ((isInvite ? "INVITE  •  " : "INCOMING  •  ") + whoStr)
                : ("CALLING  •  " + whoStr);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
            FontMetrics fmTop = g.getFontMetrics();
            while (fmTop.stringWidth(headline) > maxTextW && headline.length() > 14) {
                headline = headline.substring(0, headline.length() - 4) + "...";
            }
            g.setColor(new Color(241, 245, 249, 255));
            g.drawString(headline, textX, pad + 44);

            String sub = whereStr.isEmpty() ? "SpatialWeb Screen" : whereStr;
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 20));
            FontMetrics fmSub = g.getFontMetrics();
            while (fmSub.stringWidth(sub) > maxTextW && sub.length() > 14) {
                sub = sub.substring(0, sub.length() - 4) + "...";
            }
            g.setColor(incoming != null ? new Color(125, 211, 252, 240) : new Color(167, 243, 208, 240));
            g.drawString(sub, textX, pad + 78);
        } finally {
            g.dispose();
        }
        return schedulePopupUpload(cache, img, "SpatialCallBannerInfo", cacheKey, 0, immediateOutsidePass);
    }

    public static GpuTextureView getOrCreateSideActionTexture(String kind, boolean hovered) {
        return getOrCreateSideActionTexture(kind, hovered, false);
    }

    private static GpuTextureView getOrCreateSideActionTexture(String kind, boolean hovered, boolean immediateOutsidePass) {
        if (kind == null) return null;
        String mapKey = kind + "|" + hovered;
        PopupTextureCache cache = SIDE_BUTTON_CARDS.computeIfAbsent(mapKey, k -> new PopupTextureCache());
        if (cache.textureView != null && Objects.equals(cache.key, mapKey)) {
            return cache.textureView;
        }
        if (!immediateOutsidePass && Objects.equals(cache.pendingKey, mapKey)) {
            return cache.textureView;
        }

        int texW = 196;
        int texH = 92;
        BufferedImage img = new BufferedImage(texW, texH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setComposite(AlphaComposite.Clear);
            g.fillRect(0, 0, texW, texH);
            g.setComposite(AlphaComposite.SrcOver);

            boolean isAccept = "ACCEPT".equals(kind);
            Color base = isAccept ? new Color(16, 185, 129) : new Color(239, 68, 68);
            String label = isAccept ? "Accept" : ("DECLINE".equals(kind) ? "Decline" : "Cancel");

            int pad = 4;
            int w = texW - pad * 2;
            int h = texH - pad * 2;
            RoundRectangle2D.Float pillShape = new RoundRectangle2D.Float(pad, pad, w, h, h, h);
            Color topCol = hovered
                ? new Color(Math.min(255, base.getRed() + 26), Math.min(255, base.getGreen() + 26), Math.min(255, base.getBlue() + 26), 250)
                : new Color(base.getRed(), base.getGreen(), base.getBlue(), 230);
            Color botCol = hovered
                ? new Color(base.getRed(), base.getGreen(), base.getBlue(), 250)
                : new Color(Math.max(0, base.getRed() - 28), Math.max(0, base.getGreen() - 28), Math.max(0, base.getBlue() - 28), 238);
            g.setPaint(new GradientPaint(0, pad, topCol, 0, pad + h, botCol));
            g.fill(pillShape);

            g.setStroke(new BasicStroke(hovered ? 2.6f : 1.8f));
            g.setColor(new Color(255, 255, 255, hovered ? 240 : 155));
            g.draw(pillShape);

            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
            FontMetrics fm = g.getFontMetrics();
            int iconW = 20;
            int gap = 10;
            int totalW = iconW + gap + fm.stringWidth(label);
            int startX = (texW - totalW) / 2;
            int cy = texH / 2;

            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(3.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            if (isAccept) {
                g.drawLine(startX + 1, cy + 1, startX + 7, cy + 8);
                g.drawLine(startX + 7, cy + 8, startX + 18, cy - 7);
            } else {
                g.drawLine(startX + 3, cy - 7, startX + 17, cy + 7);
                g.drawLine(startX + 17, cy - 7, startX + 3, cy + 7);
            }

            int ty = (texH - fm.getHeight()) / 2 + fm.getAscent();
            g.drawString(label, startX + iconW + gap, ty);
        } finally {
            g.dispose();
        }
        return schedulePopupUpload(cache, img, "SpatialCallSideBtn", mapKey, hovered ? 1 : 0, immediateOutsidePass);
    }

    private static GpuTextureView schedulePopupUpload(
        PopupTextureCache cache,
        BufferedImage img,
        String debugName,
        String cacheKey,
        int hoverState,
        boolean immediateOutsidePass
    ) {
        int texW = img.getWidth();
        int texH = img.getHeight();
        NativeImage ni = new NativeImage(texW, texH, false);
        for (int y = 0; y < texH; y++) {
            for (int x = 0; x < texW; x++) {
                ni.setPixel(x, y, img.getRGB(x, y));
            }
        }
        synchronized (cache) {
            if (cache.pendingImage != null) {
                try { cache.pendingImage.close(); } catch (Throwable ignored) {}
            }
            cache.pendingImage = ni;
            cache.pendingKey = cacheKey;
            cache.pendingDebugName = debugName;
            cache.pendingHoverState = hoverState;
        }
        if (immediateOutsidePass) {
            uploadPopupCacheNow(cache);
        } else if (!cache.uploadQueued) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                cache.uploadQueued = true;
                mc.execute(() -> {
                    cache.uploadQueued = false;
                    uploadPopupCacheNow(cache);
                });
            }
        }
        return cache.textureView;
    }

    private static void uploadPopupCacheNow(PopupTextureCache cache) {
        NativeImage ni;
        String cacheKey;
        String debugName;
        int hoverState;
        synchronized (cache) {
            ni = cache.pendingImage;
            cache.pendingImage = null;
            cacheKey = cache.pendingKey;
            debugName = cache.pendingDebugName;
            hoverState = cache.pendingHoverState;
        }
        if (ni == null) return;
        try {
            int texW = ni.getWidth();
            int texH = ni.getHeight();
            if (cache.texture == null || cache.texture.getWidth(0) != texW || cache.texture.getHeight(0) != texH) {
                cache.closeGpu();
                cache.texture = RenderSystem.getDevice().createTexture(
                    debugName != null ? debugName : "SpatialCallPopup",
                    GpuTexture.USAGE_COPY_DST
                        | GpuTexture.USAGE_COPY_SRC
                        | GpuTexture.USAGE_TEXTURE_BINDING
                        | GpuTexture.USAGE_RENDER_ATTACHMENT,
                    GpuFormat.RGBA8_UNORM,
                    texW,
                    texH,
                    1,
                    1
                );
                cache.textureView = RenderSystem.getDevice().createTextureView(cache.texture);
            }
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(cache.texture, ni.getPixelBytes(), 0, 0, 0, 0, texW, texH);
            cache.key = cacheKey;
            cache.hoverState = hoverState;
        } catch (Throwable t) {
            if (!loggedAudioLineError) {
                System.err.println("[SpatialWeb] Call banner texture upload failed: " + t.getMessage());
            }
        } finally {
            try { ni.close(); } catch (Throwable ignored) {}
        }
    }

    public static void updateScreenSpatialAudio(UUID targetScreenId, float gain, float pan, float cutoff) {
        if (targetScreenId == null) return;
        LAST_AUDIO_PARAMS.put(targetScreenId, new AudioParams(gain, pan, cutoff));
        CallAudioPlayer player = AUDIO_PLAYERS.get(targetScreenId);
        if (player != null) {
            player.updateParams(gain, pan, cutoff);
        }
    }

    public static void setFeatureEnabled(boolean enabled) {
        SpatialClientNetworking.sendSetCallFeatureEnabled(enabled);
    }

    public static void startOrJoinCall(SpatialScreen sourceScreen, UUID targetScreenId) {
        if (sourceScreen == null || targetScreenId == null) return;
        SpatialClientNetworking.sendStartOrJoinCall(sourceScreen.getId(), targetScreenId);
    }

    public static void acceptCall(SpatialScreen targetScreen) {
        if (targetScreen == null) return;
        SpatialClientNetworking.sendAcceptCall(targetScreen.getId());
    }

    public static void declineCall(SpatialScreen targetScreen) {
        if (targetScreen == null) return;
        SpatialClientNetworking.sendDeclineCall(targetScreen.getId());
    }

    public static void cancelCall(SpatialScreen callerScreen) {
        if (callerScreen == null) return;
        SpatialClientNetworking.sendCancelCall(callerScreen.getId());
    }

    public static void leaveCall(SpatialScreen sourceScreen) {
        if (sourceScreen == null) return;
        SpatialClientNetworking.sendLeaveCall(sourceScreen.getId());
    }

    public static void toggleCallCam(SpatialScreen sourceScreen) {
        if (sourceScreen == null) return;
        SpatialCallS2CPayload.CallScreenEntry entry = getEntry(sourceScreen.getId());
        if (entry == null || entry.activeCallId() == null) return;
        SpatialClientNetworking.sendSetCallMedia(sourceScreen.getId(), !entry.callCamEnabled(), entry.callMicEnabled());
    }

    public static void toggleCallMic(SpatialScreen sourceScreen) {
        if (sourceScreen == null) return;
        SpatialCallS2CPayload.CallScreenEntry entry = getEntry(sourceScreen.getId());
        if (entry == null || entry.activeCallId() == null) return;
        SpatialClientNetworking.sendSetCallMedia(sourceScreen.getId(), entry.callCamEnabled(), !entry.callMicEnabled());
    }

    public static void setCallQuality(SpatialScreen sourceScreen, SpatialScreen.CamResolution res, SpatialScreen.CamFps fps) {
        if (sourceScreen == null) return;
        SpatialScreen.CamResolution safeRes = res != null ? res : SpatialScreen.CamResolution.P720;
        SpatialScreen.CamFps safeFps = fps != null ? fps : SpatialScreen.CamFps.FPS_30;
        sourceScreen.camResolution = safeRes;
        sourceScreen.camFps = safeFps;
        SpatialVoiceCamBridge.updateScreenCamFps(sourceScreen);

        SpatialCallS2CPayload.CallScreenEntry selfEntry = getEntry(sourceScreen.getId());
        if (selfEntry != null && selfEntry.activeCallId() != null) {
            UUID activeCall = selfEntry.activeCallId();
            for (SpatialScreen other : SpatialManager.SCREENS) {
                SpatialCallS2CPayload.CallScreenEntry e = getEntry(other.getId());
                if (e != null && activeCall.equals(e.activeCallId())) {
                    other.camResolution = safeRes;
                    other.camFps = safeFps;
                    SpatialVoiceCamBridge.updateScreenCamFps(other);
                }
            }
        }

        if (SpatialClientNetworking.isServerAvailable()) {
            SpatialClientNetworking.sendSetCallQuality(sourceScreen.getId(), safeRes.ordinal(), safeFps.ordinal());
        }
        SpatialSessionManager.markDirty();
    }

    public static void cleanupAll() {
        featureEnabled = false;
        serverVoicechatAvailable = true;
        directory = List.of();
        ENTRY_BY_ID.clear();
        PENDING_INCOMING_BY_TARGET.clear();
        PENDING_OUTGOING_BY_CALLER.clear();
        LAST_AUDIO_PARAMS.clear();
        for (CallAudioPlayer player : AUDIO_PLAYERS.values()) {
            player.stop();
        }
        AUDIO_PLAYERS.clear();
        for (RemoteVideoFeed feed : VIDEO_FEEDS.values()) {
            feed.closeOnRenderThread();
        }
        VIDEO_FEEDS.clear();
        for (PopupTextureCache popup : POPUP_CARDS.values()) {
            popup.close();
        }
        POPUP_CARDS.clear();
        for (PopupTextureCache btn : SIDE_BUTTON_CARDS.values()) {
            btn.close();
        }
        SIDE_BUTTON_CARDS.clear();
    }
}
