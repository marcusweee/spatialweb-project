package com.example.spatialweb;

import com.example.spatialweb.network.SpatialClientNetworking;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Captures real Minecraft GPU frames from the front of a SpatialScreen
 * (Immersive-Portals-style camera override + offscreen render pass) when
 * nearby players are present, and streams them as a virtual webcam into
 * in-game browsers (e.g. Google Meet). Shows a black screen when no players are nearby.
 */
public final class SpatialVoiceCamBridge {

    public static volatile boolean isCapturingCam = false;
    public static volatile Vec3 captureCamPos = null;
    public static volatile float captureCamYaw = 0.0f;
    public static volatile float captureCamPitch = 0.0f;
    public static volatile int captureCamViewChunks = 6;

    private static final Map<UUID, CamState> CAM_STATES = new ConcurrentHashMap<>();
    private static final ExecutorService CAM_ENCODER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SpatialVoiceCam-Encoder");
        t.setDaemon(true);
        return t;
    });

    private static final class CamState {
        long lastCaptureMs = 0L;
        boolean lastSentBlack = false;
        volatile boolean inFlight = false;
    }

    private SpatialVoiceCamBridge() {}

    public static void setScreenVoiceCamEnabled(SpatialScreen screen, boolean enabled) {
        if (screen == null) return;
        screen.voiceCamEnabled = enabled;
        CamState state = CAM_STATES.computeIfAbsent(screen.getId(), k -> new CamState());
        state.lastSentBlack = !enabled;
        state.inFlight = false;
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
            SpatialClientNetworking.sendVoiceDeviceState(screen);
        }
    }

    public static void syncForCefBrowser(Object cefBrowser) {
        if (cefBrowser == null) return;
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (s.browser == null) continue;
            boolean match = (s.browser == cefBrowser);
            if (!match) {
                try {
                    java.lang.reflect.Method m = s.browser.getClass().getMethod("getCefBrowser");
                    m.setAccessible(true);
                    match = (m.invoke(s.browser) == cefBrowser);
                } catch (Throwable ignored) {}
            }
            if (match) {
                SpatialBrowserKeyBridge.setVirtualCamState(s.browser, s.voiceCamEnabled, s.camFps.fps);
                return;
            }
        }
    }

    public static String getEarlyStateJs(Object cefBrowser) {
        if (cefBrowser == null) return "";
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (s.browser == null) continue;
            boolean match = (s.browser == cefBrowser);
            if (!match) {
                try {
                    java.lang.reflect.Method m = s.browser.getClass().getMethod("getCefBrowser");
                    m.setAccessible(true);
                    match = (m.invoke(s.browser) == cefBrowser);
                } catch (Throwable ignored) {}
            }
            if (match) {
                return "window.__spatialVoiceCamEnabled = " + s.voiceCamEnabled + ";window.__spatialVoiceCamFps = " + s.camFps.fps + ";";
            }
        }
        return "";
    }

    public static void tick(Minecraft mc) {
        // Capture is driven directly before the main frame in MinecraftMixin.runTick
    }

    public static void captureIfNeeded(Minecraft mc) {
        if (isCapturingCam || mc == null || mc.level == null || mc.gameRenderer == null || SpatialManager.SCREENS.isEmpty()) {
            return;
        }
        ClientLevel level = mc.level;
        long now = System.currentTimeMillis();
        boolean capturedThisFrame = false;

        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (!s.voiceCamEnabled || s.isClosing || s.isFullyClosed() || s.browser == null) continue;

            CamState state = CAM_STATES.computeIfAbsent(s.getId(), k -> new CamState());
            long intervalMs = Math.max(16L, 1000L / Math.max(1, s.camFps.fps));
            if (now - state.lastCaptureMs < intervalMs) continue;

            boolean hasNearbyPlayer = false;
            Vector3f n = s.getNormal();
            for (Player p : level.players()) {
                Vec3 eye = p.getEyePosition();
                if (s.computeAudioDistanceGain(eye) > 0.001f) {
                    double dot = (eye.x - s.position.x) * n.x
                        + (eye.y - s.position.y) * n.y
                        + (eye.z - s.position.z) * n.z;
                    if (dot > -0.5) {
                        hasNearbyPlayer = true;
                        break;
                    }
                }
            }

            if (!hasNearbyPlayer) {
                state.lastCaptureMs = now;
                if (!state.lastSentBlack) {
                    SpatialBrowserKeyBridge.pushCamBlack(s.browser);
                    state.lastSentBlack = true;
                }
                continue;
            }

            if (capturedThisFrame || state.inFlight) continue;

            capturedThisFrame = true;
            state.lastCaptureMs = now;
            state.lastSentBlack = false;
            state.inFlight = true;

            Vector3f fwd = new Vector3f(n).normalize();
            captureCamPos = new Vec3(
                s.position.x + fwd.x * 0.25,
                s.position.y + fwd.y * 0.25,
                s.position.z + fwd.z * 0.25
            );
            captureCamYaw = (float) Math.toDegrees(Math.atan2(-fwd.x, fwd.z));
            captureCamPitch = (float) Math.toDegrees(Math.asin(Math.clamp(-fwd.y, -1.0f, 1.0f)));
            captureCamViewChunks = Math.clamp(s.camViewChunks, 2, 16);

            final int outW = s.camResolution.width;
            final int outH = s.camResolution.height;

            isCapturingCam = true;
            try {
                mc.gameRenderer.mainCamera().update(DeltaTracker.ONE);
                mc.gameRenderer.extract(DeltaTracker.ONE, true);
                mc.gameRenderer.renderLevel();
                Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), img -> {
                    try {
                        int[] downsampled = downsampleNativeImage(img, outW, outH);
                        CAM_ENCODER.execute(() -> {
                            try {
                                String b64 = encodeRgbJpegBase64(downsampled, outW, outH);
                                if (b64 != null && s.voiceCamEnabled && !s.isClosing && !s.isFullyClosed() && s.browser != null) {
                                    SpatialBrowserKeyBridge.pushCamFrameBase64(s.browser, b64);
                                }
                            } finally {
                                state.inFlight = false;
                            }
                        });
                    } catch (Throwable t) {
                        state.inFlight = false;
                    } finally {
                        img.close();
                    }
                });
            } catch (Throwable t) {
                state.inFlight = false;
            } finally {
                isCapturingCam = false;
                captureCamPos = null;
                try {
                    mc.gameRenderer.mainCamera().update(mc.getDeltaTracker());
                } catch (Throwable ignored) {}
            }
        }
    }

    private static int[] downsampleNativeImage(NativeImage img, int outW, int outH) {
        int srcW = img.getWidth();
        int srcH = img.getHeight();
        int[] out = new int[outW * outH];
        if (srcW <= 0 || srcH <= 0) return out;

        for (int y = 0; y < outH; y++) {
            int sy = (y * srcH) / outH;
            int row = y * outW;
            for (int x = 0; x < outW; x++) {
                int sx = (x * srcW) / outW;
                out[row + x] = img.getPixel(sx, sy);
            }
        }
        return out;
    }

    private static String encodeRgbJpegBase64(int[] pixels, int outW, int outH) {
        try {
            BufferedImage img = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
            img.setRGB(0, 0, outW, outH, pixels, 0, outW);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(16384);
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (writers.hasNext()) {
                ImageWriter writer = writers.next();
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(0.72f);
                }
                try (MemoryCacheImageOutputStream mcios = new MemoryCacheImageOutputStream(baos)) {
                    writer.setOutput(mcios);
                    writer.write(null, new IIOImage(img, null, null), param);
                } finally {
                    writer.dispose();
                }
            } else {
                ImageIO.write(img, "jpg", baos);
            }
            return Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (Throwable ignored) {
            return null;
        }
    }
}
