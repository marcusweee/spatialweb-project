package com.example.spatialweb;

import com.example.spatialweb.network.SpatialClientNetworking;
import com.mojang.blaze3d.platform.InputConstants;
import net.dimaskama.mcef.api.MCEFApi;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

public class SpatialWebClient implements ClientModInitializer {
    public static final MCEFApi.Initialization MCEF_INITIALIZATION = initMcef();
    public static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
        Identifier.fromNamespaceAndPath("spatialweb", "general")
    );
    public static KeyMapping spawnKey;
    public static KeyMapping deleteKey;
    public static KeyMapping deleteAllKey;
    public static KeyMapping pauseFollowKey;

    private static MCEFApi.Initialization initMcef() {
        SpatialBrowserKeyBridge.configureCefBeforeInit();
        return MCEFApi.initialize();
    }

    @Override
    public void onInitializeClient() {
        MCEF_INITIALIZATION.getFuture().exceptionally(error -> {
            error.printStackTrace();
            return null;
        });
        SpatialConfig.load();

        spawnKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.spatialweb.spawn", InputConstants.Type.KEYBOARD, SpatialConfig.INSTANCE.spawnKey, CATEGORY
        ));
        deleteKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.spatialweb.delete", InputConstants.Type.KEYBOARD, SpatialConfig.INSTANCE.deleteKey, CATEGORY
        ));
        deleteAllKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.spatialweb.delete_all", InputConstants.Type.KEYBOARD, SpatialConfig.INSTANCE.deleteAllKey, CATEGORY
        ));
        pauseFollowKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.spatialweb.pause_follow", InputConstants.Type.KEYBOARD, SpatialConfig.INSTANCE.pauseFollowKey, CATEGORY
        ));
        SpatialWorldRenderer.register();
        SpatialClientNetworking.initClient();

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            SpatialClientNetworking.sendRequestSync();
            SpatialSessionManager.onJoin(client);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            SpatialManager.flushAudioPrefsIfDirty();
            SpatialClientNetworking.resetClientState();
            SpatialSessionManager.onDisconnect(client);
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            SpatialManager.flushAudioPrefsIfDirty();
            SpatialSessionManager.onClientStopping(client);
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            SpatialManager.tick(client);
            SpatialVoiceCamBridge.tick(client);
            if (!SpatialManager.isTextInputFocused()) {
                while (spawnKey.consumeClick()) {
                    SpatialManager.spawnScreenInFrontOfPlayer(client);
                }
                while (deleteKey.consumeClick()) {
                    SpatialManager.deleteLookedAtScreen();
                }
                while (deleteAllKey.consumeClick()) {
                    SpatialManager.deleteAllScreens(client);
                }
            }
        });
    }
}
