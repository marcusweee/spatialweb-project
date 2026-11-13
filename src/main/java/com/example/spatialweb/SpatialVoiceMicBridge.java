package com.example.spatialweb;

import com.example.spatialweb.network.SpatialClientNetworking;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;

/**
 * Bridges Simple Voice Chat proximity & local mic audio directly into active
 * in-game browser pages (e.g. Google Meet) as Base64 48 kHz mono PCM chunks,
 * bypassing Chromium loopback/CORS/ServiceWorker restrictions completely.
 */
public final class SpatialVoiceMicBridge {

    private static final int FRAME_SAMPLES = 960; // 20ms at 48000 Hz
    private static final int MAX_SPEAKER_QUEUE_FRAMES = 8; // 160ms cap per speaker
    private static final UUID LOCAL_SPEAKER_ID = new UUID(0L, 0L);
    private static final Object THREAD_LOCK = new Object();

    private static final ConcurrentHashMap<UUID, ArrayDeque<float[]>> SPEAKER_QUEUES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, OpusDecoder> OPUS_DECODERS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Long> LAST_SERVER_RELAY_MS = new ConcurrentHashMap<>();
    private static final Set<UUID> LOGGED_REMOTE_SPEAKERS = ConcurrentHashMap.newKeySet();

    private static volatile boolean running = false;
    private static Thread mixerThread;

    private SpatialVoiceMicBridge() {}

    public static void setScreenVoiceMicMode(SpatialScreen screen, SpatialScreen.VoiceMicMode mode) {
        if (screen == null || mode == null) return;
        screen.voiceMicMode = mode;
        if (hasAnyEnabledScreen()) {
            ensureMixerStarted();
        } else {
            stopServer();
        }
        if (screen.browser != null) {
            SpatialBrowserKeyBridge.setVirtualMicState(screen.browser, mode != SpatialScreen.VoiceMicMode.OFF, 1);
        }
        SpatialClientNetworking.sendVoiceDeviceState(screen);
    }

    public static void onScreenClosed(SpatialScreen screen) {
        if (screen != null) {
            screen.voiceMicMode = SpatialScreen.VoiceMicMode.OFF;
            SpatialClientNetworking.sendVoiceDeviceState(screen);
        }
        if (!hasAnyEnabledScreen()) {
            stopServer();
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
                boolean enabled = s.voiceMicMode != SpatialScreen.VoiceMicMode.OFF;
                if (enabled) {
                    ensureMixerStarted();
                }
                SpatialBrowserKeyBridge.setVirtualMicState(s.browser, enabled, 1);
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
                boolean enabled = s.voiceMicMode != SpatialScreen.VoiceMicMode.OFF;
                if (enabled) {
                    ensureMixerStarted();
                }
                return "window.__spatialVoiceMicEnabled = " + enabled + ";";
            }
        }
        return "";
    }

    private static boolean hasAnyEnabledScreen() {
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (!s.isClosing && !s.isFullyClosed() && s.voiceMicMode != SpatialScreen.VoiceMicMode.OFF) {
                return true;
            }
        }
        return false;
    }

    private static void ensureMixerStarted() {
        synchronized (THREAD_LOCK) {
            if (running && mixerThread != null) return;
            running = true;
            mixerThread = new Thread(SpatialVoiceMicBridge::mixerLoop, "SpatialVoiceMic-Mixer");
            mixerThread.setDaemon(true);
            mixerThread.start();
            System.out.println("[SpatialWeb] Started Voice Chat Virtual Mic bridge (direct PCM push)");
        }
    }

    public static void stopServer() {
        synchronized (THREAD_LOCK) {
            running = false;
            if (mixerThread != null) {
                mixerThread.interrupt();
                mixerThread = null;
            }
            SPEAKER_QUEUES.clear();
            LAST_SERVER_RELAY_MS.clear();
            for (OpusDecoder dec : OPUS_DECODERS.values()) {
                try { dec.close(); } catch (Throwable ignored) {}
            }
            OPUS_DECODERS.clear();
        }
    }

    private static void mixerLoop() {
        float[] mixBuf = new float[FRAME_SAMPLES];
        byte[] pcmOut = new byte[FRAME_SAMPLES * 2];
        long nextTickNs = System.nanoTime();

        while (running) {
            boolean hasAny = false;
            for (int i = 0; i < FRAME_SAMPLES; i++) {
                mixBuf[i] = 0.0f;
            }

            Iterator<Map.Entry<UUID, ArrayDeque<float[]>>> it = SPEAKER_QUEUES.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, ArrayDeque<float[]>> entry = it.next();
                ArrayDeque<float[]> q = entry.getValue();
                float[] frame = null;
                synchronized (q) {
                    if (!q.isEmpty()) {
                        frame = q.pollFirst();
                    }
                    if (frame == null && q.isEmpty()) {
                        it.remove();
                    }
                }
                if (frame != null) {
                    hasAny = true;
                    int len = Math.min(frame.length, FRAME_SAMPLES);
                    for (int i = 0; i < len; i++) {
                        mixBuf[i] += frame[i];
                    }
                }
            }

            if (hasAny) {
                for (int i = 0; i < FRAME_SAMPLES; i++) {
                    float v = mixBuf[i];
                    if (v > 32767.0f) v = 32767.0f;
                    else if (v < -32768.0f) v = -32768.0f;
                    short s = (short) v;
                    pcmOut[i * 2] = (byte) (s & 0xFF);
                    pcmOut[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                }
                String b64 = Base64.getEncoder().encodeToString(pcmOut);
                for (SpatialScreen s : SpatialManager.SCREENS) {
                    if (!s.isClosing && !s.isFullyClosed()
                        && s.voiceMicMode != SpatialScreen.VoiceMicMode.OFF
                        && s.browser != null) {
                        SpatialBrowserKeyBridge.pushMicPcmBase64(s.browser, b64);
                    }
                }
            }

            nextTickNs += 20_000_000L;
            long now = System.nanoTime();
            if (now - nextTickNs > 100_000_000L) {
                nextTickNs = now + 20_000_000L;
            }
            long waitNs = nextTickNs - now;
            if (waitNs > 0L) {
                if (waitNs > 2_000_000L) {
                    LockSupport.parkNanos(waitNs - 1_500_000L);
                }
                while (running && System.nanoTime() < nextTickNs) {
                    Thread.onSpinWait();
                }
            }
        }
    }

    public static void onLocalPlayerAudio(short[] rawAudio) {
        if (!running || rawAudio == null || rawAudio.length == 0) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) return;

        Vec3 playerEyePos = mc.player.getEyePosition();
        float bestGain = 0.0f;
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (s.isClosing || s.isFullyClosed() || s.voiceMicMode == SpatialScreen.VoiceMicMode.OFF) continue;
            if (s.voiceMicMode == SpatialScreen.VoiceMicMode.OWNER_ONLY) {
                if (s.canLocalPlayerLock()) {
                    bestGain = 1.0f;
                    break;
                }
            } else if (s.voiceMicMode == SpatialScreen.VoiceMicMode.NEARBY) {
                float g = s.computeAudioDistanceGain(playerEyePos);
                g = g * (float) Math.sqrt(g); // Perceptual fade curve
                if (g > bestGain) bestGain = g;
            }
        }

        if (bestGain > 0.015f) {
            enqueueSamples(LOCAL_SPEAKER_ID, rawAudio, bestGain);
        }
    }

    public static void onServerRelayedOpus(UUID speakerId, byte[] opusData, float gain) {
        if (!running || speakerId == null || opusData == null || opusData.length == 0 || gain <= 0.015f) return;
        VoicechatApi api = VoicechatVirtualMicPlugin.getApi();
        if (api == null) return;
        LAST_SERVER_RELAY_MS.put(speakerId, System.currentTimeMillis());
        try {
            OpusDecoder decoder = OPUS_DECODERS.computeIfAbsent(speakerId, k -> api.createDecoder());
            if (decoder == null || decoder.isClosed()) return;
            short[] pcm = decoder.decode(opusData);
            if (pcm != null && pcm.length > 0) {
                enqueueSamples(speakerId, pcm, gain);
            }
        } catch (Throwable ignored) {}
    }

    public static void onRemotePlayerAudio(UUID entityId, short[] rawAudio) {
        if (!running || entityId == null || rawAudio == null || rawAudio.length == 0) return;
        Long lastRelay = LAST_SERVER_RELAY_MS.get(entityId);
        if (lastRelay != null && System.currentTimeMillis() - lastRelay < 250L) {
            return; // Already receiving this speaker via server-side screen-anchored relay
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        ClientLevel level = mc.level;
        if (level == null) return;

        Player speaker = level.getPlayerByUUID(entityId);
        if (LOGGED_REMOTE_SPEAKERS.add(entityId)) {
            System.out.println("[SpatialWeb] Remote voice packet from " + entityId + " (playerFound=" + (speaker != null) + ")");
        }
        if (speaker == null) return;
        Vec3 speakerEyePos = speaker.getEyePosition();

        float bestGain = 0.0f;
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (s.isClosing || s.isFullyClosed() || s.voiceMicMode != SpatialScreen.VoiceMicMode.NEARBY) continue;
            float g = s.computeAudioDistanceGain(speakerEyePos);
            g = g * (float) Math.sqrt(g); // Perceptual fade curve
            if (g > bestGain) bestGain = g;
        }

        if (bestGain > 0.015f) {
            enqueueSamples(entityId, rawAudio, bestGain);
        }
    }

    private static void enqueueSamples(UUID speakerId, short[] rawAudio, float gain) {
        int len = Math.min(rawAudio.length, FRAME_SAMPLES);
        float[] frame = new float[FRAME_SAMPLES];
        for (int i = 0; i < len; i++) {
            frame[i] = rawAudio[i] * gain;
        }
        ArrayDeque<float[]> q = SPEAKER_QUEUES.computeIfAbsent(speakerId, k -> new ArrayDeque<>());
        synchronized (q) {
            while (q.size() >= MAX_SPEAKER_QUEUE_FRAMES) {
                q.pollFirst();
            }
            q.addLast(frame);
        }
    }
}
