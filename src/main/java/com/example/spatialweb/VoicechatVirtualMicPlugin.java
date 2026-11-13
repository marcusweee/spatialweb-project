package com.example.spatialweb;

import com.example.spatialweb.server.SpatialServerManager;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.ClientSoundEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import net.minecraft.server.level.ServerPlayer;

/**
 * Optional Simple Voice Chat plugin entrypoint.
 * Only loaded when Simple Voice Chat is installed at runtime.
 */
public class VoicechatVirtualMicPlugin implements VoicechatPlugin {

    private static volatile boolean available = false;
    private static volatile VoicechatApi voicechatApi = null;

    public static boolean isAvailable() {
        return available;
    }

    public static VoicechatApi getApi() {
        return voicechatApi;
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
        registration.registerEvent(ClientSoundEvent.class, event -> {
            SpatialVoiceMicBridge.onLocalPlayerAudio(event.getRawAudio());
        });
        registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, event -> {
            SpatialVoiceMicBridge.onRemotePlayerAudio(event.getId(), event.getRawAudio());
        });
        registration.registerEvent(ClientReceiveSoundEvent.StaticSound.class, event -> {
            SpatialVoiceMicBridge.onRemotePlayerAudio(event.getId(), event.getRawAudio());
        });
        if (voicechatApi instanceof VoicechatServerApi) {
            registration.registerEvent(MicrophonePacketEvent.class, event -> {
                if (event.getSenderConnection() == null || event.getSenderConnection().getPlayer() == null) return;
                Object rawPlayer = event.getSenderConnection().getPlayer().getPlayer();
                if (rawPlayer instanceof ServerPlayer sp) {
                    byte[] opus = event.getPacket().getOpusEncodedData();
                    if (opus != null && opus.length > 0) {
                        SpatialServerManager.onServerVoicePacket(sp, opus);
                    }
                }
            });
        }
    }
}
