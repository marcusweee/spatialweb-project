package com.example.spatialweb;

import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.ClientSoundEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;

/**
 * Client-only Simple Voice Chat event hooks, kept isolated so dedicated servers
 * never load client classes (e.g. Minecraft, SpatialVoiceMicBridge).
 */
@Environment(EnvType.CLIENT)
public final class VoicechatClientEvents {
    private static volatile boolean loggedLocalMic = false;

    private VoicechatClientEvents() {}

    public static void register(EventRegistration registration) {
        registration.registerEvent(ClientSoundEvent.class, event -> {
            if (!loggedLocalMic) {
                loggedLocalMic = true;
                System.out.println("[SpatialWeb] VoiceChat: receiving ClientSoundEvent");
            }
            SpatialVoiceMicBridge.onLocalPlayerAudio(event.getRawAudio());
        });
        registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, event -> {
            SpatialVoiceMicBridge.onRemotePlayerAudio(event.getId(), event.getRawAudio());
        });
        registration.registerEvent(ClientReceiveSoundEvent.StaticSound.class, event -> {
            SpatialVoiceMicBridge.onRemotePlayerAudio(event.getId(), event.getRawAudio());
        });
        registration.registerEvent(ClientReceiveSoundEvent.LocationalSound.class, event -> {
            SpatialVoiceMicBridge.onRemotePlayerAudio(event.getId(), event.getRawAudio());
        });
    }
}
