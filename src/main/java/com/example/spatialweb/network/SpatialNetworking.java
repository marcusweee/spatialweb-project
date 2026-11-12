package com.example.spatialweb.network;

import com.example.spatialweb.SpatialManager;
import com.example.spatialweb.SpatialScreen;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.UUID;

public class SpatialNetworking {
    private static boolean serverAvailable = false;
    private static boolean clientOp = false;
    private static long lastThrottledSendMs = 0L;

    public static void initCommon() {
        PayloadTypeRegistry.serverboundPlay().register(SpatialC2SPayload.TYPE, SpatialC2SPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SpatialS2CPayload.TYPE, SpatialS2CPayload.CODEC);
    }

    public static void initClient() {
        ClientPlayNetworking.registerGlobalReceiver(SpatialS2CPayload.TYPE, (payload, context) -> {
            Minecraft client = context.client();
            client.execute(() -> handleS2C(payload, client));
        });
    }

    public static boolean isServerAvailable() {
        return serverAvailable;
    }

    public static void setServerAvailable(boolean available) {
        serverAvailable = available;
    }

    public static boolean isClientOp() {
        return clientOp;
    }

    public static void setClientOp(boolean op) {
        clientOp = op;
    }

    public static void resetClientState() {
        serverAvailable = false;
        clientOp = false;
    }

    private static void handleS2C(SpatialS2CPayload payload, Minecraft client) {
        serverAvailable = true;
        switch (payload.action()) {
            case SYNC_ALL -> {
                clientOp = payload.isOp();
                SpatialManager.syncAllFromServer(payload.allScreens());
            }
            case SCREEN_CREATED -> {
                if (payload.screenData() != null) {
                    SpatialManager.addScreenFromServer(payload.screenData());
                }
            }
            case UPDATE_TRANSFORM -> {
                if (payload.screenData() != null) {
                    SpatialManager.updateScreenTransformFromServer(payload.screenData());
                }
            }
            case UPDATE_LOCK -> {
                if (payload.targetScreenId() != null && payload.screenData() != null) {
                    SpatialManager.updateScreenLockFromServer(payload.targetScreenId(), payload.screenData().isLocked());
                }
            }
            case UPDATE_FOLLOW -> {
                if (payload.screenData() != null) {
                    SpatialManager.updateScreenFollowFromServer(payload.screenData());
                }
            }
            case UPDATE_MINIMIZE -> {
                if (payload.targetScreenId() != null && payload.screenData() != null) {
                    SpatialManager.updateScreenMinimizeFromServer(payload.targetScreenId(), payload.screenData().isMinimized());
                }
            }
            case NAVIGATE_URL -> {
                if (payload.targetScreenId() != null && payload.message() != null) {
                    SpatialManager.navigateUrlFromServer(payload.targetScreenId(), payload.message());
                }
            }
            case SCREEN_DELETED -> {
                if (payload.targetScreenId() != null) {
                    SpatialManager.deleteScreenFromServer(payload.targetScreenId());
                }
            }
            case ACTION_MESSAGE -> {
                if (client.player != null && payload.message() != null && !payload.message().isBlank()) {
                    client.player.playSound(net.minecraft.sounds.SoundEvents.CHEST_LOCKED, 1.0f, 1.0f);
                    client.player.sendOverlayMessage(Component.literal(payload.message()));
                }
            }
        }
    }

    public static void sendCreateScreen(SpatialScreen screen) {
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) {
            serverAvailable = false;
            return;
        }
        serverAvailable = true;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.CREATE,
            screen.id,
            screen.currentUrl,
            screen.position.x, screen.position.y, screen.position.z,
            screen.yawDeg, screen.pitchDeg, screen.rollDeg,
            screen.width, screen.height,
            screen.isLocked,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendUpdateTransform(SpatialScreen screen) {
        if (!serverAvailable || !ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.UPDATE_TRANSFORM,
            screen.id,
            "",
            screen.position.x, screen.position.y, screen.position.z,
            screen.yawDeg, screen.pitchDeg, screen.rollDeg,
            screen.width, screen.height,
            false,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendThrottledUpdateTransform(SpatialScreen screen) {
        long now = System.currentTimeMillis();
        if (now - lastThrottledSendMs >= 40) {
            lastThrottledSendMs = now;
            sendUpdateTransform(screen);
        }
    }

    public static void sendToggleLock(UUID screenId, boolean locked) {
        if (!serverAvailable || !ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.TOGGLE_LOCK,
            screenId,
            "",
            0, 0, 0,
            0, 0, 0,
            0, 0,
            locked,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendToggleFollow(UUID screenId, boolean following, double ox, double oy, double oz) {
        if (!serverAvailable || !ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.TOGGLE_FOLLOW,
            screenId,
            "",
            0, 0, 0,
            0, 0, 0,
            0, 0,
            following,
            ox, oy, oz
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendToggleMinimize(UUID screenId, boolean minimized) {
        if (!serverAvailable || !ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.TOGGLE_MINIMIZE,
            screenId,
            "",
            0, 0, 0,
            0, 0, 0,
            0, 0,
            minimized,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendNavigateUrl(UUID screenId, String url) {
        if (!serverAvailable || !ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.NAVIGATE_URL,
            screenId,
            url,
            0, 0, 0,
            0, 0, 0,
            0, 0,
            false,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendDeleteScreen(UUID screenId) {
        if (!serverAvailable || !ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.DELETE,
            screenId,
            "",
            0, 0, 0,
            0, 0, 0,
            0, 0,
            false,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendDeleteAllScreens() {
        if (!serverAvailable || !ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.DELETE_ALL,
            null,
            "",
            0, 0, 0,
            0, 0, 0,
            0, 0,
            false,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendRequestSync() {
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) {
            serverAvailable = false;
            return;
        }
        serverAvailable = true;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.REQUEST_SYNC,
            null,
            "",
            0, 0, 0,
            0, 0, 0,
            0, 0,
            false,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }
}
