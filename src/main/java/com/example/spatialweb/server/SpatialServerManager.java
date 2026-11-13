package com.example.spatialweb.server;

import com.example.spatialweb.network.SpatialC2SPayload;
import com.example.spatialweb.network.SpatialS2CPayload;
import com.example.spatialweb.network.SpatialScreenData;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ClientboundPlayChannelEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class SpatialServerManager {
    private static final Map<UUID, ServerSpatialScreen> SCREENS = new ConcurrentHashMap<>();
    private static final Map<UUID, List<int[]>> FORCED_CAM_CHUNKS = new ConcurrentHashMap<>();
    private static final Set<UUID> SYNCED_PLAYERS = ConcurrentHashMap.newKeySet();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static MinecraftServer activeServer = null;

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            activeServer = server;
            loadScreens(server);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            clearAllForcedCamChunks(server);
            saveScreens(server);
            SCREENS.clear();
            SYNCED_PLAYERS.clear();
            activeServer = null;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            server.execute(() -> syncPlayer(player, server, false));
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID dcUuid = handler.getPlayer().getUUID();
            SYNCED_PLAYERS.remove(dcUuid);
            for (ServerSpatialScreen s : SCREENS.values()) {
                if (dcUuid.equals(s.voiceSubscriberUuid)) {
                    s.voiceMicNearby = false;
                    s.voiceCamEnabled = false;
                    s.voiceSubscriberUuid = null;
                    updateScreenCamChunks(server, s, false);
                }
            }
        });

        ClientboundPlayChannelEvents.REGISTER.register((handler, sender, server, channels) -> {
            if (channels.contains(SpatialS2CPayload.TYPE.id())) {
                server.execute(() -> syncPlayer(handler.getPlayer(), server, false));
            }
        });

        ServerPlayNetworking.registerGlobalReceiver(SpatialC2SPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> handleC2S(payload, player, server));
        });
    }

    public static boolean isOwnerOrOp(ServerPlayer player, UUID ownerUuid) {
        if (player.getUUID().equals(ownerUuid)) return true;
        return isOp(player);
    }

    public static boolean isOp(ServerPlayer player) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return false;
        NameAndId nameAndId = new NameAndId(player.getGameProfile());
        if (server.isSingleplayerOwner(nameAndId)) return true;
        return server.getPlayerList().isOp(nameAndId);
    }

    public static void syncPlayer(ServerPlayer player, MinecraftServer server) {
        syncPlayer(player, server, true);
    }

    public static void syncPlayer(ServerPlayer player, MinecraftServer server, boolean force) {
        if (!ServerPlayNetworking.canSend(player, SpatialS2CPayload.TYPE)) {
            return; // Vanilla client, ignore
        }

        if (!force && !SYNCED_PLAYERS.add(player.getUUID())) {
            return; // Already synced once this session
        }
        SYNCED_PLAYERS.add(player.getUUID());

        String dim = player.level().dimension().identifier().toString();
        List<SpatialScreenData> list = new ArrayList<>();
        for (ServerSpatialScreen screen : SCREENS.values()) {
            if (screen.dimension.equals(dim)) {
                list.add(screen.toData());
            }
        }

        boolean playerIsOp = isOp(player);
        SpatialS2CPayload payload = new SpatialS2CPayload(
            SpatialS2CPayload.Action.SYNC_ALL,
            playerIsOp,
            "Syncing " + list.size() + " screens",
            null,
            null,
            list
        );

        ServerPlayNetworking.send(player, payload);
        System.out.println("[SpatialWeb Server] Synced " + list.size() + " screens to " + player.getName().getString() + " (dim=" + dim + ")");

        // Also sync active media state for any screens in this dimension
        for (ServerSpatialScreen screen : SCREENS.values()) {
            if (screen.dimension.equals(dim) && (screen.lastMediaTime > 0.0 || screen.isMediaPaused)) {
                String mediaData = (screen.isMediaPaused ? "pause:1:" : "tick:0:") + String.format(java.util.Locale.ROOT, "%.2f", screen.lastMediaTime);
                SpatialS2CPayload mediaPayload = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.SYNC_MEDIA,
                    false,
                    mediaData,
                    screen.id,
                    null,
                    null
                );
                ServerPlayNetworking.send(player, mediaPayload);
            }
        }
    }

    private static void handleC2S(SpatialC2SPayload payload, ServerPlayer player, MinecraftServer server) {
        String dim = player.level().dimension().identifier().toString();
        switch (payload.action()) {
            case CREATE -> {
                UUID screenId = payload.screenId() != null ? payload.screenId() : UUID.randomUUID();
                String rawData = payload.strData() != null ? payload.strData() : "";
                String url = rawData;
                boolean borderEnabled = false;
                int borderColor = 0xFFFFFF;
                float borderOpacity = 0.92f;
                float borderThickness = 0.015f;
                int highlightColor = 0xFFFFFF;
                int chromeColor = 0xFFFFFF;

                if (rawData.contains("|CUSTOM:")) {
                    int idx = rawData.indexOf("|CUSTOM:");
                    url = rawData.substring(0, idx);
                    String customStr = rawData.substring(idx + 8);
                    String[] parts = customStr.split(";");
                    if (parts.length >= 6) {
                        try {
                            borderEnabled = Boolean.parseBoolean(parts[0]);
                            borderColor = Integer.parseInt(parts[1]);
                            borderOpacity = Float.parseFloat(parts[2]);
                            borderThickness = Float.parseFloat(parts[3]);
                            highlightColor = Integer.parseInt(parts[4]);
                            chromeColor = Integer.parseInt(parts[5]);
                        } catch (Throwable ignored) {}
                    }
                }

                ServerSpatialScreen screen = new ServerSpatialScreen(
                    screenId,
                    dim,
                    player.getUUID(),
                    player.getName().getString(),
                    url,
                    payload.x(), payload.y(), payload.z(),
                    payload.yaw(), payload.pitch(), payload.roll(),
                    payload.width(), payload.height(),
                    payload.flag()
                );
                screen.borderEnabled = borderEnabled;
                screen.borderColor = borderColor;
                screen.borderOpacity = borderOpacity;
                screen.borderThickness = borderThickness;
                screen.highlightColor = highlightColor;
                screen.chromeColor = chromeColor;

                SCREENS.put(screen.id, screen);
                saveScreensThrottled(server);

                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.SCREEN_CREATED,
                    false,
                    "",
                    screen.id,
                    screen.toData(),
                    null
                );
                broadcastToDimension(server, dim, s2c, null);
                System.out.println("[SpatialWeb Server] Screen created: " + screen.id + " by " + player.getName().getString() + " at (" + screen.x + "," + screen.y + "," + screen.z + ") in " + dim);
            }
            case UPDATE_TRANSFORM -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (screen.isLocked && !isOwnerOrOp(player, screen.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + screen.ownerName);
                    return;
                }

                screen.x = payload.x();
                screen.y = payload.y();
                screen.z = payload.z();
                screen.yaw = payload.yaw();
                screen.pitch = payload.pitch();
                screen.roll = payload.roll();
                screen.width = payload.width();
                screen.height = payload.height();

                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.UPDATE_TRANSFORM,
                    false,
                    "",
                    screen.id,
                    screen.toData(),
                    null
                );
                broadcastToDimension(server, dim, s2c, player);
                saveScreensThrottled(server);
            }
            case TOGGLE_LOCK -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (!isOwnerOrOp(player, screen.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Only " + screen.ownerName + " or an OP can lock/unlock this screen!");
                    return;
                }

                screen.isLocked = payload.flag();
                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.UPDATE_LOCK,
                    false,
                    "",
                    screen.id,
                    screen.toData(),
                    null
                );
                broadcastToDimension(server, dim, s2c, null);
                saveScreensThrottled(server);
            }
            case TOGGLE_FOLLOW -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (screen.isLocked && !isOwnerOrOp(player, screen.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + screen.ownerName);
                    return;
                }

                screen.isFollowing = payload.flag();
                screen.followingPlayerUuid = screen.isFollowing ? player.getUUID() : null;
                screen.followOffsetX = payload.ox();
                screen.followOffsetY = payload.oy();
                screen.followOffsetZ = payload.oz();

                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.UPDATE_FOLLOW,
                    false,
                    "",
                    screen.id,
                    screen.toData(),
                    null
                );
                broadcastToDimension(server, dim, s2c, null);
                saveScreensThrottled(server);
            }
            case TOGGLE_MINIMIZE -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (screen.isLocked && !isOwnerOrOp(player, screen.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + screen.ownerName);
                    return;
                }

                screen.isMinimized = payload.flag();
                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.UPDATE_MINIMIZE,
                    false,
                    "",
                    screen.id,
                    screen.toData(),
                    null
                );
                broadcastToDimension(server, dim, s2c, null);
                saveScreensThrottled(server);
            }
            case NAVIGATE_URL -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (screen.isLocked && !isOwnerOrOp(player, screen.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + screen.ownerName);
                    return;
                }

                screen.url = payload.strData();
                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.NAVIGATE_URL,
                    false,
                    screen.url,
                    screen.id,
                    screen.toData(),
                    null
                );
                broadcastToDimension(server, dim, s2c, player);
                saveScreensThrottled(server);
            }
            case DELETE -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (!isOwnerOrOp(player, screen.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Only " + screen.ownerName + " or an OP can delete this screen!");
                    return;
                }

                SCREENS.remove(screen.id);
                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.SCREEN_DELETED,
                    false,
                    "",
                    screen.id,
                    null,
                    null
                );
                broadcastToDimension(server, dim, s2c, null);
                saveScreensThrottled(server);
            }
            case DELETE_ALL -> {
                boolean playerIsOp = isOp(player);
                List<UUID> toDelete = new ArrayList<>();
                for (ServerSpatialScreen screen : SCREENS.values()) {
                    if (screen.dimension.equals(dim)) {
                        if (playerIsOp || screen.ownerUuid.equals(player.getUUID())) {
                            toDelete.add(screen.id);
                        }
                    }
                }
                for (UUID id : toDelete) {
                    SCREENS.remove(id);
                    SpatialS2CPayload s2c = new SpatialS2CPayload(
                        SpatialS2CPayload.Action.SCREEN_DELETED,
                        false,
                        "",
                        id,
                        null,
                        null
                    );
                    broadcastToDimension(server, dim, s2c, null);
                }
                if (!toDelete.isEmpty()) {
                    saveScreensThrottled(server);
                }
            }
            case REQUEST_SYNC -> {
                syncPlayer(player, server);
            }
            case SYNC_MEDIA -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (screen.isLocked && !isOwnerOrOp(player, screen.ownerUuid)) {
                    return;
                }
                String data = payload.strData();
                if (data == null || data.isBlank()) return;
                String[] parts = data.split(":");
                if (parts.length < 3) return;
                String action = parts[0];
                boolean paused = "1".equals(parts[1]);
                double time = 0.0;
                try {
                    time = Double.parseDouble(parts[2]);
                } catch (NumberFormatException ignored) {}

                long now = System.currentTimeMillis();

                if ("pause".equals(action)) {
                    screen.isMediaPaused = true;
                    screen.lastMediaTime = time;
                    screen.lastMediaActionMs = now;
                } else if ("play".equals(action)) {
                    screen.isMediaPaused = false;
                    screen.lastMediaTime = time;
                    screen.lastMediaActionMs = now;
                } else if ("seek".equals(action)) {
                    screen.isMediaPaused = paused;
                    screen.lastMediaTime = time;
                    screen.lastMediaActionMs = now;
                } else if ("tick".equals(action)) {
                    // Stale packet filter: if the screen is currently paused on server,
                    // or was paused within the last 3000ms, DO NOT BROADCAST AN UNPAUSE TICK!
                    if (screen.isMediaPaused || (now - screen.lastMediaActionMs < 3000L && screen.isMediaPaused)) {
                        return; // Discard stale tick from a client that hasn't paused yet!
                    }
                    screen.lastMediaTime = time;
                }

                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.SYNC_MEDIA,
                    false,
                    payload.strData(),
                    screen.id,
                    null,
                    null
                );
                broadcastToDimension(server, dim, s2c, player);
            }
            case UPDATE_CUSTOMIZATION -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (screen.isLocked && !isOwnerOrOp(player, screen.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + screen.ownerName);
                    return;
                }

                String customStr = payload.strData() != null ? payload.strData() : "";
                String[] parts = customStr.split(";");
                if (parts.length >= 6) {
                    try {
                        screen.borderEnabled = Boolean.parseBoolean(parts[0]);
                        screen.borderColor = Integer.parseInt(parts[1]);
                        screen.borderOpacity = Float.parseFloat(parts[2]);
                        screen.borderThickness = Float.parseFloat(parts[3]);
                        screen.highlightColor = Integer.parseInt(parts[4]);
                        screen.chromeColor = Integer.parseInt(parts[5]);
                    } catch (Throwable ignored) {}
                }

                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.UPDATE_CUSTOMIZATION,
                    false,
                    "",
                    screen.id,
                    screen.toData(),
                    null
                );
                broadcastToDimension(server, dim, s2c, player);
                saveScreensThrottled(server);
            }
            case VOICE_DEVICE_STATE -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null) return;
                if (!isOwnerOrOp(player, screen.ownerUuid)) return;
                screen.voiceMicNearby = payload.flag();
                screen.voiceAudioMaxDist = payload.width() > 1.0f ? payload.width() : 24.0f;
                screen.voiceCamEnabled = payload.height() > 0.5f;
                screen.voiceSubscriberUuid = (screen.voiceMicNearby || screen.voiceCamEnabled) ? player.getUUID() : null;
                updateScreenCamChunks(server, screen, screen.voiceCamEnabled);
            }
        }
    }

    public static void onServerVoicePacket(ServerPlayer speaker, byte[] opusData) {
        MinecraftServer server = activeServer;
        if (server == null || speaker == null || opusData == null || opusData.length == 0) return;
        String speakerDim = speaker.level().dimension().identifier().toString();
        Vec3 speakerEye = speaker.getEyePosition();
        UUID speakerId = speaker.getUUID();
        String b64 = null;

        for (ServerSpatialScreen s : SCREENS.values()) {
            if (!s.voiceMicNearby || s.voiceSubscriberUuid == null) continue;
            if (!speakerDim.equals(s.dimension)) continue;
            if (speakerId.equals(s.voiceSubscriberUuid)) continue;

            double dx = speakerEye.x - s.x;
            double dy = speakerEye.y - s.y;
            double dz = speakerEye.z - s.z;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

            float maxDist = Math.max(3.0f, s.voiceAudioMaxDist);
            float refDist = Math.min(1.8f, maxDist * 0.25f);
            if (dist >= maxDist) continue;

            float gain;
            if (dist <= refDist) {
                gain = 1.0f;
            } else {
                float norm = (float) ((dist - refDist) / (maxDist - refDist));
                float inv = 1.0f - norm;
                float quad = inv * inv;
                gain = quad * (float) Math.sqrt(quad);
            }
            if (gain <= 0.015f) continue;

            ServerPlayer subscriber = server.getPlayerList().getPlayer(s.voiceSubscriberUuid);
            if (subscriber == null || !ServerPlayNetworking.canSend(subscriber, SpatialS2CPayload.TYPE)) continue;

            if (b64 == null) {
                b64 = Base64.getEncoder().encodeToString(opusData);
            }
            SpatialS2CPayload relay = new SpatialS2CPayload(
                SpatialS2CPayload.Action.VOICE_RELAY_OPUS,
                false,
                b64 + "|" + gain,
                speakerId,
                null,
                null
            );
            server.execute(() -> {
                if (ServerPlayNetworking.canSend(subscriber, SpatialS2CPayload.TYPE)) {
                    ServerPlayNetworking.send(subscriber, relay);
                }
            });
        }
    }

    private static void updateScreenCamChunks(MinecraftServer server, ServerSpatialScreen screen, boolean enable) {
        if (server == null || screen == null) return;
        ServerLevel targetLevel = null;
        for (ServerLevel lvl : server.getAllLevels()) {
            if (lvl.dimension().identifier().toString().equals(screen.dimension)) {
                targetLevel = lvl;
                break;
            }
        }
        if (targetLevel == null) return;

        List<int[]> prev = FORCED_CAM_CHUNKS.remove(screen.id);
        if (prev != null) {
            for (int[] c : prev) {
                targetLevel.setChunkForced(c[0], c[1], false);
            }
        }
        if (!enable) return;

        int centerCx = (int) Math.floor(screen.x) >> 4;
        int centerCz = (int) Math.floor(screen.z) >> 4;
        List<int[]> forced = new ArrayList<>(9);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int cx = centerCx + dx;
                int cz = centerCz + dz;
                targetLevel.setChunkForced(cx, cz, true);
                forced.add(new int[]{cx, cz});
            }
        }
        FORCED_CAM_CHUNKS.put(screen.id, forced);
    }

    private static void clearAllForcedCamChunks(MinecraftServer server) {
        if (server == null || FORCED_CAM_CHUNKS.isEmpty()) return;
        for (Map.Entry<UUID, List<int[]>> entry : FORCED_CAM_CHUNKS.entrySet()) {
            ServerSpatialScreen screen = SCREENS.get(entry.getKey());
            if (screen == null) continue;
            for (ServerLevel lvl : server.getAllLevels()) {
                if (lvl.dimension().identifier().toString().equals(screen.dimension)) {
                    for (int[] c : entry.getValue()) {
                        lvl.setChunkForced(c[0], c[1], false);
                    }
                    break;
                }
            }
        }
        FORCED_CAM_CHUNKS.clear();
    }

    public static void broadcastToDimension(
        MinecraftServer server,
        String dimension,
        SpatialS2CPayload payload,
        ServerPlayer exclude
    ) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player == exclude) continue;
            if (player.level().dimension().identifier().toString().equals(dimension)) {
                if (ServerPlayNetworking.canSend(player, SpatialS2CPayload.TYPE)) {
                    ServerPlayNetworking.send(player, payload);
                }
            }
        }
    }

    public static void sendActionMessage(ServerPlayer player, String message) {
        if (ServerPlayNetworking.canSend(player, SpatialS2CPayload.TYPE)) {
            SpatialS2CPayload s2c = new SpatialS2CPayload(
                SpatialS2CPayload.Action.ACTION_MESSAGE,
                false,
                message,
                null,
                null,
                null
            );
            ServerPlayNetworking.send(player, s2c);
        } else {
            player.sendSystemMessage(net.minecraft.network.chat.Component.literal(message));
        }
    }

    private static long lastSaveMs = 0L;
    private static void saveScreensThrottled(MinecraftServer server) {
        long now = System.currentTimeMillis();
        if (now - lastSaveMs > 3000) {
            lastSaveMs = now;
            saveScreens(server);
        }
    }

    public static void saveScreens(MinecraftServer server) {
        if (server == null) return;
        try {
            Path saveDir = server.getWorldPath(LevelResource.ROOT);
            Files.createDirectories(saveDir);
            Path saveFile = saveDir.resolve("spatialweb_screens.json");

            JsonArray array = new JsonArray();
            for (ServerSpatialScreen screen : SCREENS.values()) {
                array.add(screen.toJson());
            }

            try (Writer writer = Files.newBufferedWriter(saveFile)) {
                GSON.toJson(array, writer);
            }
        } catch (Throwable t) {
            System.err.println("[SpatialWeb Server] Error saving screens: " + t.getMessage());
        }
    }

    public static void loadScreens(MinecraftServer server) {
        if (server == null) return;
        try {
            Path saveFile = server.getWorldPath(LevelResource.ROOT).resolve("spatialweb_screens.json");
            if (!Files.exists(saveFile)) return;

            SCREENS.clear();
            try (Reader reader = Files.newBufferedReader(saveFile)) {
                JsonElement parsed = JsonParser.parseReader(reader);
                if (parsed != null && parsed.isJsonArray()) {
                    for (JsonElement elem : parsed.getAsJsonArray()) {
                        if (elem.isJsonObject()) {
                            ServerSpatialScreen s = ServerSpatialScreen.fromJson(elem.getAsJsonObject());
                            if (s != null) {
                                if (s.url != null && s.url.startsWith("spatialstream://")) {
                                    s.url = "https://www.google.com";
                                }
                                SCREENS.put(s.id, s);
                            }
                        }
                    }
                }
            }
            System.out.println("[SpatialWeb Server] Loaded " + SCREENS.size() + " screens from " + saveFile);
        } catch (Throwable t) {
            System.err.println("[SpatialWeb Server] Error loading screens: " + t.getMessage());
        }
    }
}
