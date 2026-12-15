package com.example.spatialweb.server;

import com.example.spatialweb.network.SpatialC2SPayload;
import com.example.spatialweb.network.SpatialCallC2SPayload;
import com.example.spatialweb.network.SpatialCallS2CPayload;
import com.example.spatialweb.network.SpatialS2CPayload;
import com.example.spatialweb.network.SpatialScreenData;
import com.example.spatialweb.network.SpatialStreamC2SPayload;
import com.example.spatialweb.network.SpatialStreamS2CPayload;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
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
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class SpatialServerManager {
    private static final Map<UUID, ServerSpatialScreen> SCREENS = new ConcurrentHashMap<>();
    private static final Map<UUID, List<int[]>> FORCED_CAM_CHUNKS = new ConcurrentHashMap<>();
    private static final Map<UUID, ServerCallRoom> CALL_ROOMS = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingServerCallRequest> PENDING_CALL_REQUESTS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_SVC_MIC_MS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_CALL_VIDEO_RELAY_MS = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> PLAYER_CALLING_ENABLED = new ConcurrentHashMap<>();
    private static final Set<UUID> SYNCED_PLAYERS = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Long> LAST_SYNC_SENT_MS = new ConcurrentHashMap<>();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long CALL_REQUEST_TIMEOUT_MS = 30_000L;
    private static final boolean SERVER_VOICECHAT_LOADED =
        net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("voicechat");
    private static MinecraftServer activeServer = null;
    private static volatile boolean anyVoiceMicActive = false;
    private static volatile boolean anyCallMicActive = false;
    private static int callHostTickCounter = 0;

    private static boolean isPlayerCallingEnabled(UUID playerUuid) {
        return playerUuid != null && Boolean.TRUE.equals(PLAYER_CALLING_ENABLED.get(playerUuid));
    }

    private record PendingServerCallRequest(
        UUID callerScreenId,
        String callerOwnerName,
        UUID targetScreenId,
        String targetOwnerName,
        UUID existingCallId,
        long expiresAtMs
    ) {}

    private static final class ServerCallRoom {
        final UUID callId;
        final Set<UUID> screenIds = Collections.synchronizedSet(new LinkedHashSet<>());

        ServerCallRoom(UUID callId) {
            this.callId = callId;
        }
    }

    private static void recomputeAnyVoiceMicActive() {
        boolean micActive = false;
        boolean callMicActive = false;
        for (ServerSpatialScreen s : SCREENS.values()) {
            if (s.voiceMicNearby && s.voiceSubscriberUuid != null) {
                micActive = true;
            }
            if (s.activeCallId != null && s.callMicEnabled) {
                callMicActive = true;
            }
            if (micActive && callMicActive) break;
        }
        anyVoiceMicActive = micActive;
        anyCallMicActive = callMicActive;
    }

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            activeServer = server;
            loadScreens(server);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            anyVoiceMicActive = false;
            anyCallMicActive = false;
            CALL_ROOMS.clear();
            PENDING_CALL_REQUESTS.clear();
            LAST_SVC_MIC_MS.clear();
            LAST_CALL_VIDEO_RELAY_MS.clear();
            clearAllForcedCamChunks(server);
            saveScreens(server);
            PLAYER_CALLING_ENABLED.clear();
            SCREENS.clear();
            SYNCED_PLAYERS.clear();
            LAST_SYNC_SENT_MS.clear();
            activeServer = null;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            server.execute(() -> syncPlayer(player, server, false));
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID dcUuid = handler.getPlayer().getUUID();
            SYNCED_PLAYERS.remove(dcUuid);
            LAST_SYNC_SENT_MS.remove(dcUuid);
            LAST_SVC_MIC_MS.remove(dcUuid);
            boolean hostChanged = false;
            for (ServerSpatialScreen s : SCREENS.values()) {
                if (dcUuid.equals(s.voiceSubscriberUuid)) {
                    s.voiceMicNearby = false;
                    s.voiceCamEnabled = false;
                    s.voiceSubscriberUuid = null;
                    syncScreenForcedChunks(server, s);
                }
                if (s.activeCallId != null && dcUuid.equals(s.cameraHostUuid)) {
                    s.cameraHostUuid = null;
                    hostChanged = true;
                }
            }
            if (hostChanged) {
                for (ServerCallRoom room : CALL_ROOMS.values()) {
                    electCameraHostsForRoom(server, room, dcUuid);
                }
                broadcastCallState(server);
            }
            recomputeAnyVoiceMicActive();
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (CALL_ROOMS.isEmpty() && PENDING_CALL_REQUESTS.isEmpty()) return;
            if (++callHostTickCounter < 20) return;
            callHostTickCounter = 0;

            boolean changed = false;
            if (!PENDING_CALL_REQUESTS.isEmpty()) {
                long now = System.currentTimeMillis();
                Iterator<Map.Entry<UUID, PendingServerCallRequest>> reqIt = PENDING_CALL_REQUESTS.entrySet().iterator();
                while (reqIt.hasNext()) {
                    PendingServerCallRequest req = reqIt.next().getValue();
                    ServerSpatialScreen caller = SCREENS.get(req.callerScreenId());
                    ServerSpatialScreen target = SCREENS.get(req.targetScreenId());
                    if (now >= req.expiresAtMs()
                        || caller == null
                        || target == null
                        || !isPlayerCallingEnabled(caller.ownerUuid)
                        || !isPlayerCallingEnabled(target.ownerUuid)) {
                        reqIt.remove();
                        changed = true;
                    }
                }
            }
            for (ServerCallRoom room : CALL_ROOMS.values()) {
                if (electCameraHostsForRoom(server, room, null)) {
                    changed = true;
                }
            }
            if (changed) {
                broadcastCallState(server);
            }
        });

        ClientboundPlayChannelEvents.REGISTER.register((handler, sender, server, channels) -> {
            if (channels.contains(SpatialS2CPayload.TYPE.id())) {
                server.execute(() -> syncPlayer(handler.getPlayer(), server, false));
            }
            if (channels.contains(SpatialCallS2CPayload.TYPE.id())) {
                ServerPlayer player = handler.getPlayer();
                server.execute(() -> {
                    if (!CALL_ROOMS.isEmpty()) {
                        boolean changed = false;
                        for (ServerCallRoom room : CALL_ROOMS.values()) {
                            if (electCameraHostsForRoom(server, room, null)) {
                                changed = true;
                            }
                        }
                        if (changed) {
                            broadcastCallState(server);
                            return;
                        }
                    }
                    sendCallStateToPlayer(player);
                });
            }
        });

        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> {
            MinecraftServer server = destination.getServer();
            syncPlayer(player, server, true);
            if (!CALL_ROOMS.isEmpty()) {
                boolean changed = false;
                for (ServerCallRoom room : CALL_ROOMS.values()) {
                    if (electCameraHostsForRoom(server, room, null)) {
                        changed = true;
                    }
                }
                if (changed) {
                    broadcastCallState(server);
                }
            }
        });

        ServerPlayNetworking.registerGlobalReceiver(SpatialC2SPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> handleC2S(payload, player, server));
        });

        ServerPlayNetworking.registerGlobalReceiver(SpatialCallC2SPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> handleCallC2S(payload, player, server));
        });

        ServerPlayNetworking.registerGlobalReceiver(SpatialStreamC2SPayload.TYPE, (payload, context) -> {
            ServerPlayer sender = context.player();
            MinecraftServer server = context.server();
            if (payload.screenId() == null || payload.data() == null || payload.data().length == 0) {
                return;
            }
            byte kindPre = payload.kind();
            if (kindPre == SpatialStreamC2SPayload.KIND_CALL_VIDEO_JPEG) {
                if (payload.data().length > 180 * 1024) {
                    return;
                }
                long nowMs = System.currentTimeMillis();
                Long prevMs = LAST_CALL_VIDEO_RELAY_MS.get(payload.screenId());
                if (prevMs != null && (nowMs - prevMs) < 28L) {
                    return;
                }
                LAST_CALL_VIDEO_RELAY_MS.put(payload.screenId(), nowMs);
            }
            server.execute(() -> {
                byte kind = payload.kind();
                if (kind == SpatialStreamC2SPayload.KIND_CALL_VIDEO_JPEG
                    || kind == SpatialStreamC2SPayload.KIND_CALL_AUDIO_PCM
                    || kind == SpatialStreamC2SPayload.KIND_CALL_AUDIO_OPUS) {
                    ServerSpatialScreen src = SCREENS.get(payload.screenId());
                    if (src == null || src.activeCallId == null) return;
                    boolean isAudio = (kind == SpatialStreamC2SPayload.KIND_CALL_AUDIO_PCM || kind == SpatialStreamC2SPayload.KIND_CALL_AUDIO_OPUS);
                    if (!isAudio && !src.callCamEnabled) return;
                    if (isAudio) {
                        if (!src.callMicEnabled) return;
                        if (SERVER_VOICECHAT_LOADED && (System.currentTimeMillis() - LAST_SVC_MIC_MS.getOrDefault(sender.getUUID(), 0L)) <= 500L) {
                            return; // Server SVC path is already delivering this speaker's voice
                        }
                    }
                    ServerCallRoom room = CALL_ROOMS.get(src.activeCallId);
                    if (room == null) return;

                    List<ServerSpatialScreen> otherScreens = new ArrayList<>();
                    List<ServerSpatialScreen> allRoomScreens = new ArrayList<>();
                    synchronized (room.screenIds) {
                        for (UUID sid : room.screenIds) {
                            ServerSpatialScreen s = SCREENS.get(sid);
                            if (s != null) {
                                allRoomScreens.add(s);
                                if (!sid.equals(src.id)) {
                                    otherScreens.add(s);
                                }
                            }
                        }
                    }
                    if (otherScreens.isEmpty()) return;

                    if (isAudio) {
                        double maxDist = Math.max(3.0, src.voiceAudioMaxDist);
                        double dist = Math.sqrt(sender.getEyePosition().distanceToSqr(src.x, src.y, src.z));
                        if (dist >= maxDist) return;
                        float refDist = Math.min(1.8f, (float) maxDist * 0.25f);
                        float srcGain;
                        if (dist <= refDist) {
                            srcGain = 1.0f;
                        } else {
                            float norm = (float) ((dist - refDist) / (maxDist - refDist));
                            float inv = 1.0f - norm;
                            float quad = inv * inv;
                            srcGain = quad * (float) Math.sqrt(quad);
                        }
                        if (srcGain <= 0.015f) return;

                        boolean soloSingleplayer = server.isSingleplayer() && server.getPlayerList().getPlayerCount() == 1;
                        UUID speakerId = sender.getUUID();
                        byte[] rawAudio = payload.data();
                        for (ServerSpatialScreen dst : otherScreens) {
                            float effectiveGain = soloSingleplayer ? (srcGain * 0.75f) : srcGain;
                            byte[] packed = ByteBuffer.allocate(36 + rawAudio.length)
                                .putLong(dst.id.getMostSignificantBits())
                                .putLong(dst.id.getLeastSignificantBits())
                                .putLong(speakerId.getMostSignificantBits())
                                .putLong(speakerId.getLeastSignificantBits())
                                .putFloat(effectiveGain)
                                .put(rawAudio)
                                .array();
                            SpatialStreamS2CPayload s2c = new SpatialStreamS2CPayload(src.id, kind, packed);
                            double listenRangeSq = Math.pow(Math.max(dst.voiceAudioMaxDist, 32.0f), 2);
                            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                                if (!soloSingleplayer && p == sender) continue;
                                if (!p.level().dimension().identifier().toString().equals(dst.dimension)) continue;
                                if (p.position().distanceToSqr(dst.x, dst.y, dst.z) <= listenRangeSq
                                    && ServerPlayNetworking.canSend(p, SpatialStreamS2CPayload.TYPE)) {
                                    ServerPlayNetworking.send(p, s2c);
                                }
                            }
                        }
                        return;
                    }

                    SpatialStreamS2CPayload s2c = new SpatialStreamS2CPayload(src.id, kind, payload.data());
                    for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                        if (p == sender) continue;
                        if (!ServerPlayNetworking.canSend(p, SpatialStreamS2CPayload.TYPE)) continue;
                        String pDim = p.level().dimension().identifier().toString();
                        boolean nearRoom = false;
                        for (ServerSpatialScreen roomScreen : allRoomScreens) {
                            if (pDim.equals(roomScreen.dimension) && p.position().distanceToSqr(roomScreen.x, roomScreen.y, roomScreen.z) <= 96.0 * 96.0) {
                                nearRoom = true;
                                break;
                            }
                        }
                        if (nearRoom) {
                            ServerPlayNetworking.send(p, s2c);
                        }
                    }
                    return;
                }

                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null || screen.url == null || !screen.url.startsWith("spatialstream://relay/")) {
                    return;
                }
                if (screen.isLocked && !isOwnerOrOp(sender, screen.ownerUuid)) {
                    return;
                }
                SpatialStreamS2CPayload s2c = new SpatialStreamS2CPayload(
                    payload.screenId(),
                    payload.kind(),
                    payload.data()
                );
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (p != sender && p.level() == sender.level()
                        && ServerPlayNetworking.canSend(p, SpatialStreamS2CPayload.TYPE)) {
                        ServerPlayNetworking.send(p, s2c);
                    }
                }
            });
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
        LAST_SYNC_SENT_MS.put(player.getUUID(), System.currentTimeMillis());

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
        sendCallStateToPlayer(player);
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
                broadcastCallState(server);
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
                if (screen == null || !screen.dimension.equals(dim)) return;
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

                removeScreenFromAnyCall(server, screen, false);
                clearPendingRequestsForScreen(screen.id);
                LAST_CALL_VIDEO_RELAY_MS.remove(screen.id);
                syncScreenForcedChunks(server, screen);
                SCREENS.remove(screen.id);
                recomputeAnyVoiceMicActive();
                SpatialS2CPayload s2c = new SpatialS2CPayload(
                    SpatialS2CPayload.Action.SCREEN_DELETED,
                    false,
                    "",
                    screen.id,
                    null,
                    null
                );
                broadcastToDimension(server, dim, s2c, null);
                broadcastCallState(server);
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
                    ServerSpatialScreen removed = SCREENS.remove(id);
                    if (removed != null) {
                        removeScreenFromAnyCall(server, removed, false);
                        clearPendingRequestsForScreen(removed.id);
                        LAST_CALL_VIDEO_RELAY_MS.remove(removed.id);
                        updateScreenCamChunks(server, removed, false);
                    }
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
                    recomputeAnyVoiceMicActive();
                    broadcastCallState(server);
                    saveScreensThrottled(server);
                }
            }
            case REQUEST_SYNC -> {
                Long lastMs = LAST_SYNC_SENT_MS.get(player.getUUID());
                if (lastMs != null && (System.currentTimeMillis() - lastMs) < 2000L) {
                    return;
                }
                syncPlayer(player, server);
            }
            case SYNC_MEDIA -> {
                if (payload.screenId() == null) return;
                ServerSpatialScreen screen = SCREENS.get(payload.screenId());
                if (screen == null || !screen.dimension.equals(dim)) return;
                if (screen.isLocked && !isOwnerOrOp(player, screen.ownerUuid)) {
                    return;
                }
                // Reject media sync from players far outside render distance of this screen
                double distSq = player.position().distanceToSqr(screen.x, screen.y, screen.z);
                if (distSq > 160.0 * 160.0) {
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
                    // If the screen owner is online and near the screen, only accept periodic ticks from the owner
                    if (screen.ownerUuid != null && !player.getUUID().equals(screen.ownerUuid)) {
                        ServerPlayer owner = server.getPlayerList().getPlayer(screen.ownerUuid);
                        if (owner != null
                            && owner.level().dimension().identifier().toString().equals(screen.dimension)
                            && owner.position().distanceToSqr(screen.x, screen.y, screen.z) <= 128.0 * 128.0) {
                            return;
                        }
                    }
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
                // Only send media sync to players in the same dimension who are within range of this screen
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (p != player
                        && p.level().dimension().identifier().toString().equals(dim)
                        && p.position().distanceToSqr(screen.x, screen.y, screen.z) <= 160.0 * 160.0
                        && ServerPlayNetworking.canSend(p, SpatialS2CPayload.TYPE)) {
                        ServerPlayNetworking.send(p, s2c);
                    }
                }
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
                if (screen.isLocked && !isOwnerOrOp(player, screen.ownerUuid)) return;
                screen.voiceMicNearby = payload.flag();
                screen.voiceAudioMaxDist = payload.width() > 1.0f ? payload.width() : 24.0f;
                screen.voiceCamEnabled = payload.height() > 0.5f;
                screen.voiceCamChunks = Math.clamp(Math.round(payload.yaw()), 2, 16);
                screen.voiceSubscriberUuid = (screen.voiceMicNearby || screen.voiceCamEnabled) ? player.getUUID() : null;
                recomputeAnyVoiceMicActive();
                syncScreenForcedChunks(server, screen);
            }
        }
    }

    private static void syncScreenForcedChunks(MinecraftServer server, ServerSpatialScreen screen) {
        if (server == null || screen == null) return;
        boolean needChunks = screen.voiceCamEnabled
            || (screen.activeCallId != null && screen.callCamEnabled);
        updateScreenCamChunks(server, screen, needChunks);
    }

    private static void clearPendingRequestsForScreen(UUID screenId) {
        if (screenId == null || PENDING_CALL_REQUESTS.isEmpty()) return;
        PENDING_CALL_REQUESTS.remove(screenId);
        PENDING_CALL_REQUESTS.entrySet().removeIf(e -> screenId.equals(e.getValue().callerScreenId()));
    }

    private static void handleCallC2S(SpatialCallC2SPayload payload, ServerPlayer player, MinecraftServer server) {
        switch (payload.action()) {
            case REQUEST_DIRECTORY -> sendCallStateToPlayer(player);
            case SET_FEATURE_ENABLED -> {
                UUID playerUuid = player.getUUID();
                boolean prev = isPlayerCallingEnabled(playerUuid);
                boolean next = payload.flag1();
                if (prev == next) {
                    sendCallStateToPlayer(player);
                    return;
                }
                PLAYER_CALLING_ENABLED.put(playerUuid, next);
                if (!next) {
                    PENDING_CALL_REQUESTS.entrySet().removeIf(e -> {
                        PendingServerCallRequest req = e.getValue();
                        ServerSpatialScreen c = SCREENS.get(req.callerScreenId());
                        ServerSpatialScreen t = SCREENS.get(req.targetScreenId());
                        return (c != null && playerUuid.equals(c.ownerUuid))
                            || (t != null && playerUuid.equals(t.ownerUuid));
                    });
                    for (ServerSpatialScreen s : SCREENS.values()) {
                        if (playerUuid.equals(s.ownerUuid) && s.activeCallId != null) {
                            removeScreenFromAnyCall(server, s, false);
                        }
                    }
                }
                recomputeAnyVoiceMicActive();
                saveScreensThrottled(server);
                broadcastCallState(server);
            }
            case START_OR_JOIN_CALL -> {
                if (payload.sourceScreenId() == null || payload.targetScreenId() == null
                    || payload.sourceScreenId().equals(payload.targetScreenId())) {
                    return;
                }
                if (!isPlayerCallingEnabled(player.getUUID())) {
                    sendActionMessage(player, "§e[SpatialWeb] Turn your Screen Calling ON at the top of the Call tab first.");
                    return;
                }
                ServerSpatialScreen source = SCREENS.get(payload.sourceScreenId());
                ServerSpatialScreen target = SCREENS.get(payload.targetScreenId());
                if (source == null || target == null) return;
                if (source.isLocked && !isOwnerOrOp(player, source.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + source.ownerName);
                    return;
                }
                if (!isPlayerCallingEnabled(source.ownerUuid)) {
                    sendActionMessage(player, "§e[SpatialWeb] " + source.ownerName + " has Screen Calling turned OFF.");
                    return;
                }
                if (!isPlayerCallingEnabled(target.ownerUuid)) {
                    sendActionMessage(player, "§e[SpatialWeb] " + target.ownerName + " has Screen Calling turned OFF.");
                    return;
                }

                UUID targetCallId = target.activeCallId;
                UUID sourceCallId = source.activeCallId;

                if (targetCallId != null && targetCallId.equals(sourceCallId)) {
                    return; // Already in same call
                }

                if (targetCallId != null && CALL_ROOMS.containsKey(targetCallId)) {
                    // Target is already in an active call -> immediate Join
                    if (sourceCallId != null) {
                        removeScreenFromAnyCall(server, source, false);
                    }
                    clearPendingRequestsForScreen(source.id);
                    ServerCallRoom room = CALL_ROOMS.get(targetCallId);
                    if (room != null) {
                        room.screenIds.add(source.id);
                        source.activeCallId = room.callId;
                        source.callCamEnabled = true;
                        source.callMicEnabled = true;
                        electCameraHostsForRoom(server, room, null);
                        syncScreenForcedChunks(server, source);
                        recomputeAnyVoiceMicActive();
                        broadcastCallState(server);
                    }
                    return;
                }

                // Target is idle -> send a Call Request popup to target screen
                PENDING_CALL_REQUESTS.entrySet().removeIf(e -> source.id.equals(e.getValue().callerScreenId()));
                long now = System.currentTimeMillis();
                PendingServerCallRequest existingReq = PENDING_CALL_REQUESTS.get(target.id);
                if (existingReq != null && now < existingReq.expiresAtMs() && !source.id.equals(existingReq.callerScreenId())) {
                    sendActionMessage(player, "§e[SpatialWeb] That screen already has an incoming call request.");
                    return;
                }

                PendingServerCallRequest req = new PendingServerCallRequest(
                    source.id,
                    source.ownerName,
                    target.id,
                    target.ownerName,
                    source.activeCallId,
                    now + CALL_REQUEST_TIMEOUT_MS
                );
                PENDING_CALL_REQUESTS.put(target.id, req);
                sendActionMessage(player, "§b[SpatialWeb] Calling §f" + target.ownerName + "'s Screen§7...");
                broadcastCallState(server);
            }
            case ACCEPT_CALL -> {
                if (payload.sourceScreenId() == null) return;
                ServerSpatialScreen target = SCREENS.get(payload.sourceScreenId());
                if (target == null) return;
                if (target.isLocked && !isOwnerOrOp(player, target.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + target.ownerName);
                    return;
                }
                if (!isPlayerCallingEnabled(player.getUUID()) || !isPlayerCallingEnabled(target.ownerUuid)) {
                    sendActionMessage(player, "§e[SpatialWeb] Turn your Screen Calling ON to accept calls.");
                    return;
                }
                PendingServerCallRequest req = PENDING_CALL_REQUESTS.remove(target.id);
                if (req == null || System.currentTimeMillis() >= req.expiresAtMs()) {
                    broadcastCallState(server);
                    return;
                }
                ServerSpatialScreen caller = SCREENS.get(req.callerScreenId());
                if (caller == null) {
                    broadcastCallState(server);
                    return;
                }
                if (!isPlayerCallingEnabled(caller.ownerUuid)) {
                    broadcastCallState(server);
                    sendActionMessage(player, "§e[SpatialWeb] " + caller.ownerName + " turned Screen Calling OFF.");
                    return;
                }
                if (target.activeCallId != null) {
                    removeScreenFromAnyCall(server, target, false);
                }

                ServerCallRoom room = null;
                if (caller.activeCallId != null) {
                    room = CALL_ROOMS.get(caller.activeCallId);
                }
                if (room == null) {
                    UUID callId = UUID.randomUUID();
                    room = new ServerCallRoom(callId);
                    room.screenIds.add(caller.id);
                    room.screenIds.add(target.id);
                    CALL_ROOMS.put(callId, room);
                    caller.activeCallId = callId;
                    caller.callCamEnabled = true;
                    caller.callMicEnabled = true;
                } else {
                    room.screenIds.add(target.id);
                }
                target.activeCallId = room.callId;
                target.callCamEnabled = true;
                target.callMicEnabled = true;
                clearPendingRequestsForScreen(target.id);
                electCameraHostsForRoom(server, room, null);
                syncScreenForcedChunks(server, caller);
                syncScreenForcedChunks(server, target);
                recomputeAnyVoiceMicActive();
                broadcastCallState(server);
            }
            case DECLINE_CALL -> {
                if (payload.sourceScreenId() == null) return;
                ServerSpatialScreen target = SCREENS.get(payload.sourceScreenId());
                if (target != null && target.isLocked && !isOwnerOrOp(player, target.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + target.ownerName);
                    return;
                }
                if (PENDING_CALL_REQUESTS.remove(payload.sourceScreenId()) != null) {
                    broadcastCallState(server);
                }
            }
            case CANCEL_CALL -> {
                if (payload.sourceScreenId() == null) return;
                ServerSpatialScreen caller = SCREENS.get(payload.sourceScreenId());
                if (caller != null && caller.isLocked && !isOwnerOrOp(player, caller.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + caller.ownerName);
                    return;
                }
                boolean removedAny = PENDING_CALL_REQUESTS.entrySet().removeIf(e -> payload.sourceScreenId().equals(e.getValue().callerScreenId()));
                if (removedAny) {
                    broadcastCallState(server);
                }
            }
            case LEAVE_CALL -> {
                if (payload.sourceScreenId() == null) return;
                ServerSpatialScreen source = SCREENS.get(payload.sourceScreenId());
                if (source == null) return;
                if (source.isLocked && !isOwnerOrOp(player, source.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + source.ownerName);
                    return;
                }
                if (removeScreenFromAnyCall(server, source, false)) {
                    clearPendingRequestsForScreen(source.id);
                    recomputeAnyVoiceMicActive();
                    broadcastCallState(server);
                }
            }
            case SET_CALL_MEDIA -> {
                if (payload.sourceScreenId() == null) return;
                ServerSpatialScreen source = SCREENS.get(payload.sourceScreenId());
                if (source == null || source.activeCallId == null) return;
                if (source.isLocked && !isOwnerOrOp(player, source.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + source.ownerName);
                    return;
                }
                source.callCamEnabled = payload.flag1();
                source.callMicEnabled = payload.flag2();
                ServerCallRoom room = CALL_ROOMS.get(source.activeCallId);
                if (room != null) {
                    electCameraHostsForRoom(server, room, null);
                }
                syncScreenForcedChunks(server, source);
                recomputeAnyVoiceMicActive();
                broadcastCallState(server);
            }
            case SET_CALL_QUALITY -> {
                if (payload.sourceScreenId() == null) return;
                ServerSpatialScreen source = SCREENS.get(payload.sourceScreenId());
                if (source == null) return;
                if (source.isLocked && !isOwnerOrOp(player, source.ownerUuid)) {
                    sendActionMessage(player, "§c[SpatialWeb] Screen is locked by " + source.ownerName);
                    return;
                }
                int resOrd = Math.clamp(payload.int1(), 0, 2);
                int fpsOrd = Math.clamp(payload.int2(), 0, 2);
                source.camResOrdinal = resOrd;
                source.camFpsOrdinal = fpsOrd;
                if (source.activeCallId != null) {
                    ServerCallRoom room = CALL_ROOMS.get(source.activeCallId);
                    if (room != null) {
                        synchronized (room.screenIds) {
                            for (UUID sid : room.screenIds) {
                                ServerSpatialScreen peer = SCREENS.get(sid);
                                if (peer != null) {
                                    peer.camResOrdinal = resOrd;
                                    peer.camFpsOrdinal = fpsOrd;
                                }
                            }
                        }
                    }
                }
                broadcastCallState(server);
                saveScreensThrottled(server);
            }
        }
    }

    private static boolean removeScreenFromAnyCall(MinecraftServer server, ServerSpatialScreen screen, boolean broadcast) {
        if (screen == null || screen.activeCallId == null) return false;
        UUID callId = screen.activeCallId;
        screen.activeCallId = null;
        screen.cameraHostUuid = null;
        syncScreenForcedChunks(server, screen);
        PENDING_CALL_REQUESTS.entrySet().removeIf(e ->
            screen.id.equals(e.getValue().callerScreenId()) && callId.equals(e.getValue().existingCallId())
        );
        ServerCallRoom room = CALL_ROOMS.get(callId);
        if (room != null) {
            List<UUID> remaining;
            synchronized (room.screenIds) {
                room.screenIds.remove(screen.id);
                remaining = new ArrayList<>(room.screenIds);
            }
            if (remaining.size() < 2) {
                for (UUID remId : remaining) {
                    ServerSpatialScreen rem = SCREENS.get(remId);
                    if (rem != null && callId.equals(rem.activeCallId)) {
                        rem.activeCallId = null;
                        rem.cameraHostUuid = null;
                        syncScreenForcedChunks(server, rem);
                    }
                }
                CALL_ROOMS.remove(callId);
            } else {
                electCameraHostsForRoom(server, room, null);
            }
        }
        if (broadcast) {
            recomputeAnyVoiceMicActive();
            broadcastCallState(server);
        }
        return true;
    }

    private static boolean electCameraHostsForRoom(MinecraftServer server, ServerCallRoom room, UUID disconnectedPlayer) {
        if (server == null || room == null) return false;
        boolean changed = false;
        double maxHostRange = Math.clamp(server.getPlayerList().getViewDistance() * 16.0 - 16.0, 64.0, 128.0);
        double maxHostDistSq = maxHostRange * maxHostRange;
        List<UUID> ids;
        synchronized (room.screenIds) {
            ids = new ArrayList<>(room.screenIds);
        }
        for (UUID sid : ids) {
            ServerSpatialScreen s = SCREENS.get(sid);
            if (s == null) continue;
            if (!s.callCamEnabled) {
                if (s.cameraHostUuid != null) {
                    s.cameraHostUuid = null;
                    changed = true;
                }
                continue;
            }
            UUID curHost = s.cameraHostUuid;
            boolean curValid = false;
            double curDistSq = Double.MAX_VALUE;
            if (curHost != null && !curHost.equals(disconnectedPlayer)) {
                ServerPlayer hostPlayer = server.getPlayerList().getPlayer(curHost);
                if (hostPlayer != null
                    && hostPlayer.level().dimension().identifier().toString().equals(s.dimension)
                    && ServerPlayNetworking.canSend(hostPlayer, SpatialStreamS2CPayload.TYPE)) {
                    double dSq = hostPlayer.position().distanceToSqr(s.x, s.y, s.z);
                    if (dSq <= maxHostDistSq) {
                        curValid = true;
                        curDistSq = dSq;
                    }
                }
            }

            ServerPlayer best = null;
            double bestDistSq = maxHostDistSq;
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (p.getUUID().equals(disconnectedPlayer)) continue;
                if (!p.level().dimension().identifier().toString().equals(s.dimension)) continue;
                if (!ServerPlayNetworking.canSend(p, SpatialStreamS2CPayload.TYPE)) continue;
                double dSq = p.position().distanceToSqr(s.x, s.y, s.z);
                if (dSq <= bestDistSq) {
                    bestDistSq = dSq;
                    best = p;
                }
            }

            boolean shouldSwitch = !curValid
                || (best != null && !best.getUUID().equals(curHost) && bestDistSq < curDistSq * 0.5 && curDistSq > 24.0 * 24.0);
            if (shouldSwitch) {
                UUID nextHost = best != null ? best.getUUID() : null;
                if (!Objects.equals(s.cameraHostUuid, nextHost)) {
                    s.cameraHostUuid = nextHost;
                    changed = true;
                    if (best != null) {
                        System.out.println("[SpatialWeb Server] Call camera host for " + s.id + " -> " + best.getName().getString());
                    }
                }
            }
        }
        return changed;
    }

    private static List<SpatialCallS2CPayload.CallScreenEntry> buildCallScreenEntries() {
        List<SpatialCallS2CPayload.CallScreenEntry> entries = new ArrayList<>(SCREENS.size());
        for (ServerSpatialScreen s : SCREENS.values()) {
            entries.add(new SpatialCallS2CPayload.CallScreenEntry(
                s.id,
                s.ownerName,
                s.dimension,
                s.x, s.y, s.z,
                s.isLocked,
                s.activeCallId,
                s.callCamEnabled,
                s.callMicEnabled,
                s.cameraHostUuid,
                (byte) s.camResOrdinal,
                (byte) s.camFpsOrdinal,
                isPlayerCallingEnabled(s.ownerUuid)
            ));
        }
        return entries;
    }

    private static List<SpatialCallS2CPayload.PendingCallRequest> buildPendingCallRequests() {
        long now = System.currentTimeMillis();
        List<SpatialCallS2CPayload.PendingCallRequest> pending = new ArrayList<>(PENDING_CALL_REQUESTS.size());
        for (PendingServerCallRequest req : PENDING_CALL_REQUESTS.values()) {
            if (now < req.expiresAtMs()) {
                pending.add(new SpatialCallS2CPayload.PendingCallRequest(
                    req.callerScreenId(),
                    req.callerOwnerName(),
                    req.targetScreenId(),
                    req.targetOwnerName(),
                    req.existingCallId(),
                    req.expiresAtMs()
                ));
            }
        }
        return pending;
    }

    private static void sendCallStateToPlayer(ServerPlayer player) {
        if (player == null || !ServerPlayNetworking.canSend(player, SpatialCallS2CPayload.TYPE)) return;
        ServerPlayNetworking.send(player, new SpatialCallS2CPayload(
            isPlayerCallingEnabled(player.getUUID()),
            SERVER_VOICECHAT_LOADED,
            buildCallScreenEntries(),
            buildPendingCallRequests()
        ));
    }

    private static void broadcastCallState(MinecraftServer server) {
        if (server == null) return;
        List<SpatialCallS2CPayload.CallScreenEntry> entries = buildCallScreenEntries();
        List<SpatialCallS2CPayload.PendingCallRequest> pending = buildPendingCallRequests();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (ServerPlayNetworking.canSend(p, SpatialCallS2CPayload.TYPE)) {
                ServerPlayNetworking.send(p, new SpatialCallS2CPayload(
                    isPlayerCallingEnabled(p.getUUID()),
                    SERVER_VOICECHAT_LOADED,
                    entries,
                    pending
                ));
            }
        }
    }

    public static void onServerVoicePacket(ServerPlayer speaker, byte[] opusData) {
        if (speaker == null || opusData == null || opusData.length == 0) return;
        UUID speakerId = speaker.getUUID();
        LAST_SVC_MIC_MS.put(speakerId, System.currentTimeMillis());
        if (!anyVoiceMicActive && !anyCallMicActive) return;
        MinecraftServer server = activeServer;
        if (server == null) return;
        String speakerDim = speaker.level().dimension().identifier().toString();
        Vec3 speakerEye = speaker.getEyePosition();
        String b64 = null;

        if (anyVoiceMicActive) {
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

        if (anyCallMicActive) {
            ServerSpatialScreen bestSrc = null;
            double bestDist = Double.MAX_VALUE;
            float bestGain = 0.0f;
            for (ServerSpatialScreen src : SCREENS.values()) {
                if (src.activeCallId == null || !src.callMicEnabled) continue;
                if (!speakerDim.equals(src.dimension)) continue;
                double dx = speakerEye.x - src.x;
                double dy = speakerEye.y - src.y;
                double dz = speakerEye.z - src.z;
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                float maxDist = Math.max(3.0f, src.voiceAudioMaxDist);
                if (dist >= maxDist || dist >= bestDist) continue;

                float refDist = Math.min(1.8f, maxDist * 0.25f);
                float srcGain;
                if (dist <= refDist) {
                    srcGain = 1.0f;
                } else {
                    float norm = (float) ((dist - refDist) / (maxDist - refDist));
                    float inv = 1.0f - norm;
                    float quad = inv * inv;
                    srcGain = quad * (float) Math.sqrt(quad);
                }
                if (srcGain > 0.015f) {
                    bestDist = dist;
                    bestSrc = src;
                    bestGain = srcGain;
                }
            }

            if (bestSrc != null) {
                ServerCallRoom room = CALL_ROOMS.get(bestSrc.activeCallId);
                if (room != null) {
                    List<UUID> peers;
                    synchronized (room.screenIds) {
                        peers = new ArrayList<>(room.screenIds);
                    }
                    boolean soloSingleplayer = server.isSingleplayer() && server.getPlayerList().getPlayerCount() == 1;
                    float finalSrcGain = soloSingleplayer ? (bestGain * 0.75f) : bestGain;
                    UUID srcId = bestSrc.id;
                    for (UUID dstId : peers) {
                        if (dstId.equals(srcId)) continue;
                        ServerSpatialScreen dst = SCREENS.get(dstId);
                        if (dst == null) continue;

                        byte[] packed = ByteBuffer.allocate(36 + opusData.length)
                            .putLong(dst.id.getMostSignificantBits())
                            .putLong(dst.id.getLeastSignificantBits())
                            .putLong(speakerId.getMostSignificantBits())
                            .putLong(speakerId.getLeastSignificantBits())
                            .putFloat(finalSrcGain)
                            .put(opusData)
                            .array();
                        SpatialStreamS2CPayload callAudio = new SpatialStreamS2CPayload(
                            srcId,
                            SpatialStreamC2SPayload.KIND_CALL_AUDIO_OPUS,
                            packed
                        );
                        double listenRangeSq = Math.pow(Math.max(dst.voiceAudioMaxDist, 32.0f), 2);
                        server.execute(() -> {
                            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                                if (!soloSingleplayer && p == speaker) continue;
                                if (!p.level().dimension().identifier().toString().equals(dst.dimension)) continue;
                                if (p.position().distanceToSqr(dst.x, dst.y, dst.z) <= listenRangeSq
                                    && ServerPlayNetworking.canSend(p, SpatialStreamS2CPayload.TYPE)) {
                                    ServerPlayNetworking.send(p, callAudio);
                                }
                            }
                        });
                    }
                }
            }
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
        int radius = Math.clamp(screen.voiceCamChunks / 6, 1, 2);
        int side = radius * 2 + 1;
        List<int[]> forced = new ArrayList<>(side * side);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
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

            Path prefsFile = saveDir.resolve("spatialweb_call_prefs.json");
            com.google.gson.JsonObject prefsObj = new com.google.gson.JsonObject();
            for (Map.Entry<UUID, Boolean> entry : PLAYER_CALLING_ENABLED.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    prefsObj.addProperty(entry.getKey().toString(), entry.getValue());
                }
            }
            try (Writer prefWriter = Files.newBufferedWriter(prefsFile)) {
                GSON.toJson(prefsObj, prefWriter);
            }
        } catch (Throwable t) {
            System.err.println("[SpatialWeb Server] Error saving screens: " + t.getMessage());
        }
    }

    public static void loadScreens(MinecraftServer server) {
        if (server == null) return;
        try {
            PLAYER_CALLING_ENABLED.clear();
            Path prefsFile = server.getWorldPath(LevelResource.ROOT).resolve("spatialweb_call_prefs.json");
            if (Files.exists(prefsFile)) {
                try (Reader prefReader = Files.newBufferedReader(prefsFile)) {
                    JsonElement parsedPrefs = JsonParser.parseReader(prefReader);
                    if (parsedPrefs != null && parsedPrefs.isJsonObject()) {
                        com.google.gson.JsonObject obj = parsedPrefs.getAsJsonObject();
                        for (String key : obj.keySet()) {
                            try {
                                UUID uuid = UUID.fromString(key);
                                PLAYER_CALLING_ENABLED.put(uuid, obj.get(key).getAsBoolean());
                            } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {}
            }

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
