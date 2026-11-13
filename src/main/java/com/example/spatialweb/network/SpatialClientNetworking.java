package com.example.spatialweb.network;

import com.example.spatialweb.SpatialManager;
import com.example.spatialweb.SpatialScreen;
import com.example.spatialweb.SpatialVoiceMicBridge;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.UUID;

@Environment(EnvType.CLIENT)
public class SpatialClientNetworking {
    private static volatile boolean serverAvailable = false;
    private static volatile boolean clientOp = false;
    private static long lastThrottledSendMs = 0L;

    public static void initClient() {
        ClientPlayNetworking.registerGlobalReceiver(SpatialS2CPayload.TYPE, (payload, context) -> {
            Minecraft client = context.client();
            client.execute(() -> handleS2C(payload, client));
        });

        ServerboundPlayChannelEvents.REGISTER.register((handler, sender, client, channels) -> {
            if (channels.contains(SpatialC2SPayload.TYPE.id())) {
                serverAvailable = true;
                client.execute(SpatialClientNetworking::sendRequestSync);
                System.out.println("[SpatialWeb Client] Detected SpatialWeb server support! Sent initial sync request.");
            }
        });
    }

    public static boolean isServerAvailable() {
        if (!serverAvailable && ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) {
            serverAvailable = true;
        }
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
                System.out.println("[SpatialWeb Client] Received SYNC_ALL with " + (payload.allScreens() != null ? payload.allScreens().size() : 0) + " screens (isOp=" + clientOp + ")");
            }
            case SCREEN_CREATED -> {
                if (payload.screenData() != null) {
                    SpatialManager.addScreenFromServer(payload.screenData());
                    System.out.println("[SpatialWeb Client] Received SCREEN_CREATED: " + payload.screenData().id() + " at (" + payload.screenData().x() + "," + payload.screenData().y() + "," + payload.screenData().z() + ")");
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
                    System.out.println("[SpatialWeb Client] Received SCREEN_DELETED: " + payload.targetScreenId());
                }
            }
            case ACTION_MESSAGE -> {
                if (client.player != null && payload.message() != null && !payload.message().isBlank()) {
                    client.player.playSound(net.minecraft.sounds.SoundEvents.CHEST_LOCKED, 1.0f, 1.0f);
                    client.player.sendOverlayMessage(Component.literal(payload.message()));
                }
            }
            case SYNC_MEDIA -> {
                if (payload.targetScreenId() != null && payload.message() != null) {
                    SpatialManager.syncMediaFromServer(payload.targetScreenId(), payload.message());
                }
            }
            case UPDATE_CUSTOMIZATION -> {
                if (payload.screenData() != null) {
                    SpatialManager.updateScreenCustomizationFromServer(payload.screenData());
                }
            }
            case VOICE_RELAY_OPUS -> {
                if (payload.targetScreenId() != null && payload.message() != null) {
                    int sep = payload.message().indexOf('|');
                    if (sep > 0) {
                        try {
                            byte[] opus = java.util.Base64.getDecoder().decode(payload.message().substring(0, sep));
                            float gain = Float.parseFloat(payload.message().substring(sep + 1));
                            SpatialVoiceMicBridge.onServerRelayedOpus(payload.targetScreenId(), opus, gain);
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
    }

    public static void sendVoiceDeviceState(SpatialScreen screen) {
        if (screen == null || !ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) {
            return;
        }
        boolean micNearby = !screen.isClosing && !screen.isFullyClosed()
            && screen.voiceMicMode == SpatialScreen.VoiceMicMode.NEARBY;
        boolean camOn = !screen.isClosing && !screen.isFullyClosed() && screen.voiceCamEnabled;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.VOICE_DEVICE_STATE,
            screen.id,
            "",
            0, 0, 0,
            (float) screen.camViewChunks, 0, 0,
            screen.audioMaxDistance, camOn ? 1.0f : 0.0f,
            micNearby,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendCreateScreen(SpatialScreen screen) {
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) {
            return;
        }
        serverAvailable = true;
        String createData = screen.currentUrl + "|CUSTOM:"
            + screen.borderEnabled + ";"
            + screen.borderColor + ";"
            + screen.borderOpacity + ";"
            + screen.borderThickness + ";"
            + screen.highlightColor + ";"
            + screen.chromeColor;

        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.CREATE,
            screen.id,
            createData,
            screen.position.x, screen.position.y, screen.position.z,
            screen.yawDeg, screen.pitchDeg, screen.rollDeg,
            screen.width, screen.height,
            screen.isLocked,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
        System.out.println("[SpatialWeb Client] Sent CREATE screen packet: " + screen.id);
    }

    public static void sendUpdateCustomization(SpatialScreen screen) {
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
        String customData = screen.borderEnabled + ";"
            + screen.borderColor + ";"
            + screen.borderOpacity + ";"
            + screen.borderThickness + ";"
            + screen.highlightColor + ";"
            + screen.chromeColor;

        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.UPDATE_CUSTOMIZATION,
            screen.id,
            customData,
            0, 0, 0,
            0, 0, 0,
            0, 0,
            false,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }

    public static void sendUpdateTransform(SpatialScreen screen) {
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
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
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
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
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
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
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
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
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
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
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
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
        System.out.println("[SpatialWeb Client] Sent DELETE screen packet: " + screenId);
    }

    public static void sendDeleteAllScreens() {
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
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
        System.out.println("[SpatialWeb Client] Sent REQUEST_SYNC packet to server");
    }

    public static void sendMediaSync(UUID screenId, String mediaData) {
        if (!ClientPlayNetworking.canSend(SpatialC2SPayload.TYPE)) return;
        serverAvailable = true;
        SpatialC2SPayload payload = new SpatialC2SPayload(
            SpatialC2SPayload.Action.SYNC_MEDIA,
            screenId,
            mediaData,
            0, 0, 0,
            0, 0, 0,
            0, 0,
            false,
            0, 0, 0
        );
        ClientPlayNetworking.send(payload);
    }
}
