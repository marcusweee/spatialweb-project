package com.example.spatialweb;

import com.example.spatialweb.network.SpatialClientNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;

/**
 * Bridges Simple Voice Chat proximity & local mic audio directly into active
 * in-game browser pages (e.g. Google Meet, Discord) as Base64 48 kHz mono PCM chunks,
 * with pooled buffers, silence gating, soft-limiter, and live level telemetry.
 */
public final class SpatialVoiceMicBridge {

    private static final int FRAME_SAMPLES = 960; // 20ms at 48000 Hz
    private static final int MAX_SPEAKER_QUEUE_FRAMES = 8; // 160ms cap per speaker
    private static final int MAX_POOL_FRAMES = 32;
    private static final long DECODER_IDLE_EVICT_MS = 30_000L;
    private static final UUID LOCAL_SPEAKER_ID = new UUID(0L, 0L);
    private static final Object THREAD_LOCK = new Object();

    private static final ConcurrentHashMap<UUID, ArrayDeque<float[]>> SPEAKER_QUEUES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Long> LAST_SERVER_RELAY_MS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Long> LAST_SPEAKER_ACTIVITY_MS = new ConcurrentHashMap<>();
    private static final ArrayDeque<float[]> FRAME_POOL = new ArrayDeque<>(MAX_POOL_FRAMES);
    private static final Set<UUID> LOGGED_REMOTE_SPEAKERS = ConcurrentHashMap.newKeySet();

    private static final boolean VOICECHAT_MOD_LOADED =
        net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("voicechat");

    private static volatile boolean running = false;
    private static volatile boolean loggedLocalAudio = false;
    private static volatile boolean loggedPcmPush = false;
    private static volatile float liveMicLevel = 0.0f;
    private static Thread mixerThread;

    private SpatialVoiceMicBridge() {}

    public static boolean isVoicechatAvailable() {
        if (!VOICECHAT_MOD_LOADED) return false;
        try {
            return VoicechatVirtualMicPlugin.isAvailable();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static float getLiveMicLevel() {
        return liveMicLevel;
    }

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

    private static boolean matchesCefBrowser(SpatialScreen s, Object cefBrowser) {
        if (s == null || s.browser == null || cefBrowser == null) return false;
        return s.browser == cefBrowser || SpatialBrowserKeyBridge.getCefBrowser(s.browser) == cefBrowser;
    }

    public static void syncForCefBrowser(Object cefBrowser) {
        if (cefBrowser == null) return;
        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (matchesCefBrowser(s, cefBrowser)) {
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
            if (matchesCefBrowser(s, cefBrowser)) {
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
            liveMicLevel = 0.0f;
            if (mixerThread != null) {
                mixerThread.interrupt();
                mixerThread = null;
            }
            for (ArrayDeque<float[]> q : SPEAKER_QUEUES.values()) {
                synchronized (q) {
                    q.clear();
                }
            }
            SPEAKER_QUEUES.clear();
            LAST_SERVER_RELAY_MS.clear();
            LAST_SPEAKER_ACTIVITY_MS.clear();
            synchronized (FRAME_POOL) {
                FRAME_POOL.clear();
            }
            if (VOICECHAT_MOD_LOADED && !SpatialCallManager.hasAnyActiveCall()) {
                try {
                    VoicechatVirtualMicPlugin.closeAllDecoders();
                } catch (Throwable ignored) {}
            }
        }
    }

    public static void decayLiveMicLevel() {
        if (running) return;
        float lvl = liveMicLevel;
        if (lvl > 0.0f) {
            float nextLvl = lvl * 0.72f;
            liveMicLevel = nextLvl < 0.005f ? 0.0f : nextLvl;
        }
    }

    private static float[] acquireFrame() {
        synchronized (FRAME_POOL) {
            float[] reused = FRAME_POOL.pollFirst();
            if (reused != null && reused.length == FRAME_SAMPLES) {
                return reused;
            }
        }
        return new float[FRAME_SAMPLES];
    }

    private static void releaseFrame(float[] frame) {
        if (frame == null || frame.length != FRAME_SAMPLES) return;
        synchronized (FRAME_POOL) {
            if (FRAME_POOL.size() < MAX_POOL_FRAMES) {
                FRAME_POOL.addFirst(frame);
            }
        }
    }

    private static void pruneIdleDecoders(long nowMs) {
        if (VOICECHAT_MOD_LOADED) {
            try {
                VoicechatVirtualMicPlugin.pruneIdleDecoders(
                    LAST_SPEAKER_ACTIVITY_MS,
                    LAST_SERVER_RELAY_MS,
                    nowMs,
                    DECODER_IDLE_EVICT_MS
                );
            } catch (Throwable ignored) {}
        }
    }

    private static void mixerLoop() {
        float[] mixBuf = new float[FRAME_SAMPLES];
        byte[] pcmOut = new byte[FRAME_SAMPLES * 2];
        long nextTickNs = System.nanoTime();
        int silentHangFrames = 0;
        int tickCounter = 0;

        while (running) {
            boolean hasAny = false;
            Arrays.fill(mixBuf, 0.0f);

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
                    for (int i = 0; i < FRAME_SAMPLES; i++) {
                        mixBuf[i] += frame[i];
                    }
                    releaseFrame(frame);
                }
            }

            if (hasAny) {
                double sumSq = 0.0;
                for (int i = 0; i < FRAME_SAMPLES; i++) {
                    double s = mixBuf[i];
                    sumSq += s * s;
                }
                double rms = Math.sqrt(sumSq / FRAME_SAMPLES) / 32768.0;
                if (rms >= 0.0004) {
                    silentHangFrames = 10; // 200ms hang time before gating
                    float scaled = Math.clamp((float) (rms * 4.5), 0.0f, 1.0f);
                    liveMicLevel = Math.max(scaled, liveMicLevel * 0.78f);
                } else {
                    float nextLvl = liveMicLevel * 0.75f;
                    liveMicLevel = nextLvl < 0.005f ? 0.0f : nextLvl;
                }
            } else {
                float nextLvl = liveMicLevel * 0.75f;
                liveMicLevel = nextLvl < 0.005f ? 0.0f : nextLvl;
            }

            boolean shouldTransmit = hasAny && silentHangFrames > 0;
            if (!shouldTransmit && silentHangFrames > 0) {
                silentHangFrames--;
                shouldTransmit = true;
            } else if (hasAny && silentHangFrames > 0) {
                silentHangFrames--;
            }

            if (shouldTransmit) {
                float cachedGain = -1.0f;
                String cachedB64 = null;

                for (SpatialScreen s : SpatialManager.SCREENS) {
                    if (!s.isClosing && !s.isFullyClosed()
                        && s.voiceMicMode != SpatialScreen.VoiceMicMode.OFF
                        && s.browser != null) {
                        float micGain = Math.clamp(s.voiceMicGain, 0.25f, 2.0f);
                        if (cachedB64 == null || Math.abs(micGain - cachedGain) > 0.002f) {
                            for (int i = 0; i < FRAME_SAMPLES; i++) {
                                float norm = (mixBuf[i] * micGain) / 32768.0f;
                                if (norm > 0.85f || norm < -0.85f) {
                                    norm = (float) Math.tanh(norm);
                                }
                                short sample = (short) Math.clamp(Math.round(norm * 32767.0f), -32768, 32767);
                                pcmOut[i * 2] = (byte) (sample & 0xFF);
                                pcmOut[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
                            }
                            cachedB64 = Base64.getEncoder().encodeToString(pcmOut);
                            cachedGain = micGain;
                        }
                        if (!loggedPcmPush) {
                            loggedPcmPush = true;
                            System.out.println("[SpatialWeb] Virtual Mic pushing PCM to browser");
                        }
                        SpatialBrowserKeyBridge.pushMicPcmBase64(s.browser, cachedB64);
                    }
                }
            }

            if (++tickCounter >= 250) {
                tickCounter = 0;
                if (VOICECHAT_MOD_LOADED) {
                    pruneIdleDecoders(System.currentTimeMillis());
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
        if (rawAudio == null || rawAudio.length == 0) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) return;

        if (SpatialCallManager.hasLocalActiveCallMic()) {
            if (!running) {
                double sumSq = 0.0;
                for (int i = 0; i < rawAudio.length; i++) {
                    double s = rawAudio[i];
                    sumSq += s * s;
                }
                double rms = Math.sqrt(sumSq / rawAudio.length) / 32768.0;
                if (rms >= 0.0004) {
                    float scaled = Math.clamp((float) (rms * 4.5), 0.0f, 1.0f);
                    liveMicLevel = Math.max(scaled, liveMicLevel * 0.78f);
                } else {
                    float nextLvl = liveMicLevel * 0.75f;
                    liveMicLevel = nextLvl < 0.005f ? 0.0f : nextLvl;
                }
            }
            SpatialCallManager.onLocalClientVoiceAudio(rawAudio);
        }

        if (!running) return;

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
            if (!loggedLocalAudio) {
                loggedLocalAudio = true;
                System.out.println("[SpatialWeb] Virtual Mic receiving local voice audio (gain=" + bestGain + ")");
            }
            enqueueSamples(LOCAL_SPEAKER_ID, rawAudio, bestGain);
        }
    }

    public static byte[] encodeOpusSafe(short[] pcm) {
        if (!VOICECHAT_MOD_LOADED || pcm == null || pcm.length == 0) return null;
        try {
            return VoicechatVirtualMicPlugin.encodeOpus(pcm);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static short[] decodeOpusSafe(UUID speakerId, byte[] opusData) {
        if (!VOICECHAT_MOD_LOADED || speakerId == null || opusData == null || opusData.length == 0) return null;
        try {
            return VoicechatVirtualMicPlugin.decodeOpus(speakerId, opusData);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void onServerRelayedOpus(UUID speakerId, byte[] opusData, float gain) {
        if (!running || !VOICECHAT_MOD_LOADED || speakerId == null || opusData == null || opusData.length == 0 || gain <= 0.015f) return;
        long now = System.currentTimeMillis();
        LAST_SERVER_RELAY_MS.put(speakerId, now);
        LAST_SPEAKER_ACTIVITY_MS.put(speakerId, now);
        try {
            short[] pcm = VoicechatVirtualMicPlugin.decodeOpus(speakerId, opusData);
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
        float[] frame = acquireFrame();
        for (int i = 0; i < len; i++) {
            frame[i] = rawAudio[i] * gain;
        }
        if (len < FRAME_SAMPLES) {
            Arrays.fill(frame, len, FRAME_SAMPLES, 0.0f);
        }
        ArrayDeque<float[]> q = SPEAKER_QUEUES.computeIfAbsent(speakerId, k -> new ArrayDeque<>());
        synchronized (q) {
            while (q.size() >= MAX_SPEAKER_QUEUE_FRAMES) {
                releaseFrame(q.pollFirst());
            }
            q.addLast(frame);
        }
    }
}
