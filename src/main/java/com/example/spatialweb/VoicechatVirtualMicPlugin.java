package com.example.spatialweb;

import com.example.spatialweb.server.SpatialServerManager;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional Simple Voice Chat plugin entrypoint.
 * Only loaded when Simple Voice Chat is installed at runtime.
 */
public class VoicechatVirtualMicPlugin implements VoicechatPlugin {

    private static volatile boolean available = false;
    private static volatile VoicechatApi voicechatApi = null;
    private static final ConcurrentHashMap<UUID, OpusDecoder> OPUS_DECODERS = new ConcurrentHashMap<>();
    private static final Object ENCODER_LOCK = new Object();
    private static volatile OpusEncoder sharedEncoder = null;
    private static volatile boolean loggedServerMic = false;
    private static volatile boolean loggedDecodeError = false;

    public static boolean isAvailable() {
        return available;
    }

    public static VoicechatApi getApi() {
        return voicechatApi;
    }

    public static short[] decodeOpus(UUID speakerId, byte[] opusData) {
        VoicechatApi api = voicechatApi;
        if (api == null || speakerId == null || opusData == null || opusData.length == 0) {
            return null;
        }
        try {
            OpusDecoder decoder = OPUS_DECODERS.compute(speakerId, (k, existing) ->
                (existing != null && !existing.isClosed()) ? existing : api.createDecoder()
            );
            if (decoder == null || decoder.isClosed()) {
                return null;
            }
            synchronized (decoder) {
                return decoder.decode(opusData);
            }
        } catch (Throwable t) {
            if (!loggedDecodeError) {
                loggedDecodeError = true;
                System.err.println("[SpatialWeb] VoiceChat decodeOpus error: " + t.getMessage());
            }
            return null;
        }
    }

    public static byte[] encodeOpus(short[] pcm) {
        VoicechatApi api = voicechatApi;
        if (api == null || pcm == null || pcm.length == 0) {
            return null;
        }
        synchronized (ENCODER_LOCK) {
            try {
                if (sharedEncoder == null || sharedEncoder.isClosed()) {
                    sharedEncoder = api.createEncoder();
                }
                if (sharedEncoder == null || sharedEncoder.isClosed()) {
                    return null;
                }
                return sharedEncoder.encode(pcm);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    public static void pruneIdleDecoders(
        Map<UUID, Long> lastActivityMs,
        Map<UUID, Long> lastRelayMs,
        long nowMs,
        long maxIdleMs
    ) {
        Iterator<Map.Entry<UUID, OpusDecoder>> it = OPUS_DECODERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, OpusDecoder> entry = it.next();
            Long lastAct = lastActivityMs.get(entry.getKey());
            if (lastAct == null || (nowMs - lastAct) > maxIdleMs) {
                it.remove();
                lastActivityMs.remove(entry.getKey());
                lastRelayMs.remove(entry.getKey());
                OpusDecoder dec = entry.getValue();
                if (dec != null) {
                    try { dec.close(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    public static void closeAllDecoders() {
        for (OpusDecoder dec : OPUS_DECODERS.values()) {
            if (dec != null) {
                try { dec.close(); } catch (Throwable ignored) {}
            }
        }
        OPUS_DECODERS.clear();
        synchronized (ENCODER_LOCK) {
            if (sharedEncoder != null) {
                try { sharedEncoder.close(); } catch (Throwable ignored) {}
                sharedEncoder = null;
            }
        }
    }

    @Override
    public String getPluginId() {
        return "spatialweb_virtual_mic";
    }

    @Override
    public void initialize(VoicechatApi api) {
        available = true;
        voicechatApi = api;
        System.out.println("[SpatialWeb] Simple Voice Chat API detected - Virtual Meet Mic enabled!");
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) {
            VoicechatClientEvents.register(registration);
        }
        registration.registerEvent(MicrophonePacketEvent.class, event -> {
            if (event.getSenderConnection() == null || event.getSenderConnection().getPlayer() == null) return;
            Object rawPlayer = event.getSenderConnection().getPlayer().getPlayer();
            if (rawPlayer instanceof ServerPlayer sp) {
                byte[] opus = event.getPacket().getOpusEncodedData();
                if (opus != null && opus.length > 0) {
                    if (!loggedServerMic) {
                        loggedServerMic = true;
                        System.out.println("[SpatialWeb] VoiceChat: receiving server MicrophonePacketEvent");
                    }
                    SpatialServerManager.onServerVoicePacket(sp, opus);
                }
            }
        });
    }
}
