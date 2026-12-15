package com.example.spatialweb;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Environment(EnvType.CLIENT)
public class SpatialManager {
    public static final List<SpatialScreen> SCREENS = new java.util.concurrent.CopyOnWriteArrayList<>();
    public static SpatialScreen.RayHit currentHit = null;
    public static SpatialScreen activeManipulatedScreen = null;
    public static SpatialScreen keyboardFocusedScreen = null;
    public static boolean forcedKeyboardMode = false;
    private static boolean wasPauseFollowHeld = false;
    private static SpatialScreen activeWebPressedScreen = null;
    private static MouseButtonInfo activeWebPressedButtonInfo = null;
    private static int activeWebPressedX = 0;
    private static int activeWebPressedY = 0;
    private static long activeWebPressedAtMs = 0L;
    private static double pendingDeltaX = 0.0;
    private static double pendingDeltaY = 0.0;
    private static long lastPointerWarpNs = 0L;

    public record LocalResolutionPref(SpatialScreen.BrowserResolutionMode mode, int customWidth, int customHeight, boolean autoEnabled) {}

    // Client-side personal audio & resolution settings (independent per player, not synced over multiplayer network)
    private static final java.util.Map<UUID, Float> LOCAL_SCREEN_VOLUMES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<UUID, Float> LOCAL_SCREEN_DISTANCES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<UUID, LocalResolutionPref> LOCAL_SCREEN_RESOLUTIONS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.io.File CLIENT_AUDIO_PREFS_FILE = new java.io.File(
        net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toFile(),
        "spatialweb/client_audio_prefs.json"
    );
    private static final com.google.gson.Gson AUDIO_PREFS_GSON = new com.google.gson.GsonBuilder().setPrettyPrinting().create();
    private static final java.util.concurrent.ScheduledExecutorService AUDIO_PREFS_EXECUTOR =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "SpatialWeb-AudioPrefs");
            t.setDaemon(true);
            return t;
        });
    private static final Object AUDIO_PREFS_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicBoolean audioPrefsDirty = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static java.util.concurrent.ScheduledFuture<?> pendingAudioPrefsSave = null;
    private static boolean audioPrefsLoaded = false;

    private static Object cachedDimLevel = null;
    private static String cachedDimId = null;
    private static SpatialScreen hoveredOverlayScreen = null;
    private static SpatialScreen.HitZone hoveredOverlayZone = SpatialScreen.HitZone.NONE;
    private static boolean hoveredOverlayLocked = false;
    private static long lastHoverOverlayMs = 0L;

    private static synchronized void ensureAudioPrefsLoaded() {
        if (audioPrefsLoaded) return;
        audioPrefsLoaded = true;
        try {
            if (CLIENT_AUDIO_PREFS_FILE.isFile()) {
                com.google.gson.JsonObject root = com.google.gson.JsonParser.parseReader(new java.io.FileReader(CLIENT_AUDIO_PREFS_FILE)).getAsJsonObject();
                if (root.has("volumes")) {
                    com.google.gson.JsonObject vols = root.getAsJsonObject("volumes");
                    for (String key : vols.keySet()) {
                        LOCAL_SCREEN_VOLUMES.put(UUID.fromString(key), vols.get(key).getAsFloat());
                    }
                }
                if (root.has("distances")) {
                    com.google.gson.JsonObject dists = root.getAsJsonObject("distances");
                    for (String key : dists.keySet()) {
                        LOCAL_SCREEN_DISTANCES.put(UUID.fromString(key), dists.get(key).getAsFloat());
                    }
                }
                if (root.has("resolutions")) {
                    com.google.gson.JsonObject ress = root.getAsJsonObject("resolutions");
                    for (String key : ress.keySet()) {
                        try {
                            UUID id = UUID.fromString(key);
                            com.google.gson.JsonObject obj = ress.getAsJsonObject(key);
                            if (obj != null) {
                                SpatialScreen.BrowserResolutionMode mode = obj.has("mode")
                                    ? SpatialScreen.BrowserResolutionMode.fromName(obj.get("mode").getAsString())
                                    : SpatialScreen.BrowserResolutionMode.MEDIUM;
                                int w = obj.has("w")
                                    ? Math.clamp(obj.get("w").getAsInt(), SpatialScreen.MIN_BROWSER_WIDTH, SpatialScreen.MAX_BROWSER_WIDTH)
                                    : 1280;
                                int h = obj.has("h")
                                    ? Math.clamp(obj.get("h").getAsInt(), SpatialScreen.MIN_BROWSER_HEIGHT, SpatialScreen.MAX_BROWSER_HEIGHT)
                                    : 720;
                                boolean autoEnabled = obj.has("auto")
                                    ? obj.get("auto").getAsBoolean()
                                    : (mode != SpatialScreen.BrowserResolutionMode.CUSTOM);
                                LOCAL_SCREEN_RESOLUTIONS.put(id, new LocalResolutionPref(mode, w, h, autoEnabled));
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void setLocalScreenResolution(UUID id, SpatialScreen.BrowserResolutionMode mode, int customW, int customH) {
        setLocalScreenResolution(id, mode, customW, customH, mode != SpatialScreen.BrowserResolutionMode.CUSTOM);
    }

    public static void setLocalScreenResolution(UUID id, SpatialScreen.BrowserResolutionMode mode, int customW, int customH, boolean autoEnabled) {
        if (id == null) return;
        SpatialScreen.BrowserResolutionMode safeMode = mode != null ? mode : SpatialScreen.BrowserResolutionMode.MEDIUM;
        int safeW = Math.clamp(customW, SpatialScreen.MIN_BROWSER_WIDTH, SpatialScreen.MAX_BROWSER_WIDTH);
        int safeH = Math.clamp(customH, SpatialScreen.MIN_BROWSER_HEIGHT, SpatialScreen.MAX_BROWSER_HEIGHT);
        synchronized (AUDIO_PREFS_LOCK) {
            ensureAudioPrefsLoaded();
            LOCAL_SCREEN_RESOLUTIONS.put(id, new LocalResolutionPref(safeMode, safeW, safeH, autoEnabled));
            audioPrefsDirty.set(true);
            if (pendingAudioPrefsSave != null) {
                pendingAudioPrefsSave.cancel(false);
            }
            pendingAudioPrefsSave = AUDIO_PREFS_EXECUTOR.schedule(
                SpatialManager::writeAudioPrefsToDisk,
                350L,
                java.util.concurrent.TimeUnit.MILLISECONDS
            );
        }
    }

    public static void applyLocalScreenResolution(SpatialScreen screen) {
        if (screen == null || screen.id == null) return;
        LocalResolutionPref pref;
        synchronized (AUDIO_PREFS_LOCK) {
            ensureAudioPrefsLoaded();
            pref = LOCAL_SCREEN_RESOLUTIONS.get(screen.id);
        }
        if (pref != null) {
            screen.browserResMode = pref.mode() != null ? pref.mode() : SpatialScreen.BrowserResolutionMode.MEDIUM;
            screen.autoResolutionEnabled = pref.autoEnabled() && screen.browserResMode != SpatialScreen.BrowserResolutionMode.CUSTOM;
            screen.customBrowserWidth = Math.clamp(pref.customWidth(), SpatialScreen.MIN_BROWSER_WIDTH, SpatialScreen.MAX_BROWSER_WIDTH);
            screen.customBrowserHeight = Math.clamp(pref.customHeight(), SpatialScreen.MIN_BROWSER_HEIGHT, SpatialScreen.MAX_BROWSER_HEIGHT);
            screen.syncBrowserSizeThrottled(true);
        }
    }

    public static void setLocalScreenAudio(UUID id, float volume, float maxDist) {
        if (id == null) return;
        synchronized (AUDIO_PREFS_LOCK) {
            ensureAudioPrefsLoaded();
            LOCAL_SCREEN_VOLUMES.put(id, volume);
            LOCAL_SCREEN_DISTANCES.put(id, maxDist);
            audioPrefsDirty.set(true);
            if (pendingAudioPrefsSave != null) {
                pendingAudioPrefsSave.cancel(false);
            }
            pendingAudioPrefsSave = AUDIO_PREFS_EXECUTOR.schedule(
                SpatialManager::writeAudioPrefsToDisk,
                350L,
                java.util.concurrent.TimeUnit.MILLISECONDS
            );
        }
    }

    public static void flushAudioPrefsIfDirty() {
        synchronized (AUDIO_PREFS_LOCK) {
            if (pendingAudioPrefsSave != null) {
                pendingAudioPrefsSave.cancel(false);
                pendingAudioPrefsSave = null;
            }
        }
        if (audioPrefsDirty.get()) {
            writeAudioPrefsToDisk();
        }
    }

    private static void writeAudioPrefsToDisk() {
        if (!audioPrefsDirty.compareAndSet(true, false)) return;
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        synchronized (AUDIO_PREFS_LOCK) {
            com.google.gson.JsonObject vols = new com.google.gson.JsonObject();
            for (var entry : LOCAL_SCREEN_VOLUMES.entrySet()) {
                vols.addProperty(entry.getKey().toString(), entry.getValue());
            }
            root.add("volumes", vols);
            com.google.gson.JsonObject dists = new com.google.gson.JsonObject();
            for (var entry : LOCAL_SCREEN_DISTANCES.entrySet()) {
                dists.addProperty(entry.getKey().toString(), entry.getValue());
            }
            root.add("distances", dists);
            com.google.gson.JsonObject ress = new com.google.gson.JsonObject();
            for (var entry : LOCAL_SCREEN_RESOLUTIONS.entrySet()) {
                LocalResolutionPref pref = entry.getValue();
                if (pref != null) {
                    com.google.gson.JsonObject obj = new com.google.gson.JsonObject();
                    obj.addProperty("mode", (pref.mode() != null ? pref.mode() : SpatialScreen.BrowserResolutionMode.MEDIUM).name());
                    obj.addProperty("w", pref.customWidth());
                    obj.addProperty("h", pref.customHeight());
                    obj.addProperty("auto", pref.autoEnabled());
                    ress.add(entry.getKey().toString(), obj);
                }
            }
            root.add("resolutions", ress);
        }
        try {
            CLIENT_AUDIO_PREFS_FILE.getParentFile().mkdirs();
            try (java.io.FileWriter writer = new java.io.FileWriter(CLIENT_AUDIO_PREFS_FILE)) {
                AUDIO_PREFS_GSON.toJson(root, writer);
            }
        } catch (Throwable ignored) {}
    }

    public static Float getLocalScreenVolume(UUID id) {
        if (id == null) return null;
        synchronized (AUDIO_PREFS_LOCK) {
            ensureAudioPrefsLoaded();
            return LOCAL_SCREEN_VOLUMES.get(id);
        }
    }

    public static Float getLocalScreenDistance(UUID id) {
        if (id == null) return null;
        synchronized (AUDIO_PREFS_LOCK) {
            ensureAudioPrefsLoaded();
            return LOCAL_SCREEN_DISTANCES.get(id);
        }
    }

    public static final long ROTATION_HOLD_DURATION_MS = 450L;
    private static long rightClickHoldStart = 0;
    private static boolean rightClickTriggeredCycle = false;
    private static long lastFrameNanos = 0L;
    private static volatile double emaFrameMs = 16.0;

    public static double getEmaFrameMs() {
        return emaFrameMs;
    }

    public static boolean shouldSkipBrowserPaint(net.dimaskama.mcef.api.MCEFBrowser browser) {
        if (browser == null || SCREENS.isEmpty()) return false;
        Minecraft mc = Minecraft.getInstance();
        boolean iconified = mc != null && mc.getWindow() != null && mc.getWindow().isIconified();
        for (SpatialScreen screen : SCREENS) {
            if (screen.browser == browser) {
                return screen.isClosing || screen.paintSkipActive || (iconified && !screen.isStreamBroadcasting);
            }
        }
        return false;
    }

    public static float getRotationHoldProgress(SpatialScreen screen) {
        if (rightClickHoldStart <= 0 || rightClickTriggeredCycle) return 0.0f;
        if (currentHit == null || currentHit.screen() != screen
            || currentHit.zone() != SpatialScreen.HitZone.TOP_BAR
            || screen.currentRotAxis != SpatialScreen.RotAxis.NONE) {
            return 0.0f;
        }
        long elapsed = System.currentTimeMillis() - rightClickHoldStart;
        return Math.clamp((float) elapsed / ROTATION_HOLD_DURATION_MS, 0.0f, 1.0f);
    }

    public static void spawnScreenInFrontOfPlayer(Minecraft client) {
        if (client.player == null) return;
        Vec3 eyePos = client.player.getEyePosition(1.0f);
        Vec3 lookVec = client.player.getViewVector(1.0f);
        Vec3 spawnPos = eyePos.add(lookVec.scale(3.5));
        if (client.level != null) {
            HitResult hit = client.level.clip(new ClipContext(
                eyePos,
                eyePos.add(lookVec.scale(8.0)),
                ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE,
                client.player
            ));
            if (hit instanceof BlockHitResult blockHit) {
                var block = blockHit.getBlockPos();
                spawnPos = new Vec3(
                    blockHit.getLocation().x,
                    block.getY() + 1.0 + 0.675,
                    blockHit.getLocation().z
                );
            }
        }

        SpatialScreen screen = new SpatialScreen(
            spawnPos,
            client.player.getEyePosition(1.0f).add(0.0, -0.35, 0.0),
            "https://www.google.com"
        );
        SCREENS.add(screen);
        com.example.spatialweb.network.SpatialClientNetworking.sendCreateScreen(screen);
        if (!com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
            SpatialSessionManager.markDirty();
        }
        System.out.println("[SpatialWeb] Spawned screen #" + SCREENS.size() + " at " + spawnPos + " (id=" + screen.id + ")");
    }

    public static void deleteLookedAtScreen() {
        if (currentHit != null) {
            SpatialScreen target = currentHit.screen();
            Minecraft client = Minecraft.getInstance();
            if (!target.canLocalPlayerDelete()) {
                if (client != null && client.player != null) {
                    client.player.playSound(net.minecraft.sounds.SoundEvents.CHEST_LOCKED, 1.0f, 1.0f);
                    client.player.sendOverlayMessage(
                        net.minecraft.network.chat.Component.literal("§c[SpatialWeb] §fOnly §e" + target.getOwnerName() + "§f or an OP can delete this screen!")
                    );
                }
                return;
            }

            if (keyboardFocusedScreen == target) unfocusKeyboard();
            if (activeManipulatedScreen == target) {
                target.endManipulation();
                activeManipulatedScreen = null;
            }
            com.example.spatialweb.network.SpatialClientNetworking.sendDeleteScreen(target.getId());
            target.beginClose();
            currentHit = null;
            if (!com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                SpatialSessionManager.markDirty();
            }
        }
    }

    public static void deleteAllScreens(Minecraft client) {
        if (SCREENS.isEmpty()) return;
        unfocusKeyboard();
        if (activeManipulatedScreen != null) {
            activeManipulatedScreen.endManipulation();
            activeManipulatedScreen = null;
        }

        com.example.spatialweb.network.SpatialClientNetworking.sendDeleteAllScreens();

        int count = 0;
        for (SpatialScreen screen : SCREENS) {
            if (!screen.isClosing && screen.canLocalPlayerDelete()) {
                screen.beginClose();
                count++;
            }
        }
        currentHit = null;
        if (!com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
            SpatialSessionManager.markDirty();
        }
        if (client != null && client.player != null && count > 0) {
            client.player.playSound(
                net.minecraft.sounds.SoundEvents.ITEM_BREAK.value(),
                0.8f,
                1.1f
            );
            client.player.sendOverlayMessage(
                net.minecraft.network.chat.Component.literal(
                    "§c[SpatialWeb] §fDeleted §e" + count + " §fscreens"
                )
            );
        }
    }

    public static void closeAllInstantly() {
        unfocusKeyboard();
        if (activeManipulatedScreen != null) {
            activeManipulatedScreen.endManipulation();
            activeManipulatedScreen = null;
        }
        currentHit = null;
        hoveredOverlayScreen = null;
        hoveredOverlayZone = SpatialScreen.HitZone.NONE;
        for (SpatialScreen screen : SCREENS) {
            try {
                screen.close();
            } catch (Throwable ignored) {}
        }
        SCREENS.clear();
        SpatialVoiceMicBridge.stopServer();
        SpatialVoiceCamBridge.cleanupGpuResources();
        SpatialWorldRenderer.cleanupGpuResources();
        SpatialCallManager.cleanupAll();
    }

    public static void tick(Minecraft client) {
        SpatialSessionManager.tick(client);
        SpatialCallManager.tickClient();

        if (!com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable() && client.player != null) {
            if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(com.example.spatialweb.network.SpatialC2SPayload.TYPE)) {
                com.example.spatialweb.network.SpatialClientNetworking.sendRequestSync();
            }
        }

        if (client.player == null || client.level == null) {
            if (!SCREENS.isEmpty()) {
                closeAllInstantly();
            } else {
                unfocusKeyboard();
            }
            return;
        }

        if (client.gui.screen() != null && keyboardFocusedScreen != null) {
            unfocusKeyboard();
        }

        if (keyboardFocusedScreen != null) {
            if (!forcedKeyboardMode) {
                keyboardFocusedScreen.updateTextInputFocus();
            }
        } else if (currentHit != null && currentHit.zone() == SpatialScreen.HitZone.WEB) {
            currentHit.screen().updateTextInputFocus();
        }
    }

    public static void updateFrame(Minecraft client, Vec3 eye, Vec3 look) {
        updateFrame(client, null, eye, look);
    }

    public static void updateFrame(Minecraft client, net.minecraft.client.renderer.state.level.CameraRenderState camera) {
        updateFrame(client, camera, camera != null ? camera.pos : null, null);
    }

    private static void updateFrame(
        Minecraft client,
        net.minecraft.client.renderer.state.level.CameraRenderState camera,
        Vec3 fallbackEye,
        Vec3 fallbackLook
    ) {
        if (client.player == null || client.level == null || SCREENS.isEmpty()) {
            currentHit = null;
            return;
        }

        boolean windowActive = client.isWindowActive();
        boolean windowIconified = client.getWindow() != null && client.getWindow().isIconified();

        long nowNanos = System.nanoTime();
        float frameDt = lastFrameNanos == 0L ? 0.016f : (float) ((nowNanos - lastFrameNanos) * 1e-9);
        lastFrameNanos = nowNanos;
        frameDt = Math.clamp(frameDt, 0.001f, 0.1f);
        if (windowActive && !windowIconified) {
            emaFrameMs = emaFrameMs * 0.88 + (frameDt * 1000.0) * 0.12;
        }

        double maxRenderDist = SpatialWorldRenderer.getMaxRenderDistance(client);
        if (cachedDimLevel != client.level || cachedDimId == null) {
            cachedDimLevel = client.level;
            cachedDimId = client.level.dimension().identifier().toString();
        }
        String currentDim = cachedDimId;
        float partialTick = camera != null
            ? camera.cameraEntityPartialTicks
            : client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        Vec3 eye = camera != null ? camera.pos : (fallbackEye != null ? fallbackEye : client.player.getEyePosition(partialTick));
        Vec3 look = fallbackLook != null ? fallbackLook : client.player.getViewVector(partialTick);

        boolean pauseFollowHeld = SpatialWebClient.pauseFollowKey != null && SpatialWebClient.pauseFollowKey.isDown();
        if (wasPauseFollowHeld && !pauseFollowHeld) {
            for (SpatialScreen screen : SCREENS) {
                if (screen.isFollowingPlayer) {
                    screen.refreshFollowAnchorFromPlayer();
                }
            }
        }
        wasPauseFollowHeld = pauseFollowHeld;

        for (SpatialScreen screen : SCREENS) {
            if (screen.isFollowingPlayer && screen != activeManipulatedScreen && !pauseFollowHeld) {
                if (currentDim != null) {
                    screen.dimension = currentDim;
                }
                net.minecraft.world.entity.player.Player targetPlayer = null;
                if (screen.followingPlayerUuid != null && client.level != null) {
                    targetPlayer = client.level.getPlayerByUUID(screen.followingPlayerUuid);
                }
                if (targetPlayer == null) {
                    targetPlayer = client.player;
                }
                boolean isLocalTarget = (targetPlayer == client.player);
                Vec3 targetBodyPos = targetPlayer.getPosition(partialTick);
                Vec3 targetEyePos = (isLocalTarget && camera != null && camera.isFirstPerson)
                    ? camera.pos
                    : targetPlayer.getEyePosition(partialTick);
                float targetYaw = (isLocalTarget && camera != null && camera.isFirstPerson)
                    ? camera.yRot
                    : targetPlayer.getViewYRot(partialTick);
                float targetPitch = (isLocalTarget && camera != null && camera.isFirstPerson)
                    ? camera.xRot
                    : targetPlayer.getViewXRot(partialTick);
                screen.updateFollow(
                    targetBodyPos,
                    targetEyePos,
                    targetYaw,
                    targetPitch,
                    frameDt,
                    isLocalTarget
                );
                if (screen.isFollowingFacing && (screen.followingPlayerUuid == null || screen.followingPlayerUuid.equals(client.player.getUUID()))) {
                    com.example.spatialweb.network.SpatialClientNetworking.sendThrottledUpdateTransform(screen);
                }
            }
        }

        if (activeManipulatedScreen != null) {
            activeManipulatedScreen.updateDragAndResize(eye, look);
            com.example.spatialweb.network.SpatialClientNetworking.sendThrottledUpdateTransform(activeManipulatedScreen);
        }

        SpatialScreen.RayHit closest = null;
        int activeSameDimScreens = 0;
        for (SpatialScreen screen : SCREENS) {
            if (currentDim != null && screen.dimension != null && !currentDim.equals(screen.dimension)) continue;
            if (!screen.isClosing && !screen.isMinimized) {
                activeSameDimScreens++;
            }
            double maxDist = closest == null ? 8.0 : closest.distance();
            double maxReach = maxDist + Math.hypot(screen.width, screen.height) * 0.6 + 0.6;
            if (screen.position.distanceToSqr(eye) > maxReach * maxReach) continue;
            SpatialScreen.RayHit hit = screen.raycast(eye, look, maxDist);
            if (hit != null && (closest == null || hit.distance() < closest.distance()) && isUnobstructed(client, eye, hit)) {
                closest = hit;
            }
        }
        currentHit = closest;

        if (isCameraLockedToScreen(keyboardFocusedScreen)) {
            // Virtual mouse and pointer-locked screens are driven by MouseHandlerMixin.turnPlayer
        } else if (currentHit != null && currentHit.zone() == SpatialScreen.HitZone.WEB) {
            SpatialScreen s = currentHit.screen();
            if (!s.isStreamViewer && s.browser != null) {
                int bx = s.toBrowserX(currentHit.u());
                int by = s.toBrowserY(currentHit.v());
                if (activeWebPressedScreen == s
                    && (System.currentTimeMillis() - activeWebPressedAtMs) <= 180L
                    && Math.hypot(bx - activeWebPressedX, by - activeWebPressedY) <= 12.0) {
                    bx = activeWebPressedX;
                    by = activeWebPressedY;
                }
                s.moveMouseIfChanged(bx, by);
            }
        } else if (currentHit != null && client.player != null) {
            SpatialScreen s = currentHit.screen();
            SpatialScreen.HitZone zone = currentHit.zone();
            if (zone == SpatialScreen.HitZone.LOCK_BUTTON
                || zone == SpatialScreen.HitZone.TOP_BAR
                || zone == SpatialScreen.HitZone.CALL_CAM_BTN
                || zone == SpatialScreen.HitZone.CALL_MIC_BTN
                || zone == SpatialScreen.HitZone.CALL_END_BTN) {
                long nowMs = System.currentTimeMillis();
                boolean curFlag = (zone == SpatialScreen.HitZone.CALL_CAM_BTN)
                    ? SpatialCallManager.isCallCamEnabled(s.id)
                    : (zone == SpatialScreen.HitZone.CALL_MIC_BTN ? SpatialCallManager.isCallMicEnabled(s.id) : s.isLocked);
                if (hoveredOverlayScreen != s || hoveredOverlayZone != zone || hoveredOverlayLocked != curFlag || (nowMs - lastHoverOverlayMs) >= 200L) {
                    hoveredOverlayScreen = s;
                    hoveredOverlayZone = zone;
                    hoveredOverlayLocked = curFlag;
                    lastHoverOverlayMs = nowMs;
                    if (zone == SpatialScreen.HitZone.LOCK_BUTTON) {
                        boolean canLock = s.canLocalPlayerLock();
                        String actionTip = canLock ? (s.isLocked ? " §7(Click to unlock)" : " §7(Click to lock)") : " §c(No permission)";
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal(
                                s.isLocked
                                    ? "§6[SpatialWeb] §f🔒 Locked by §e" + s.getOwnerName() + actionTip
                                    : "§a[SpatialWeb] §f🔓 Unlocked §7(Spawned by §e" + s.getOwnerName() + "§7)" + actionTip
                            )
                        );
                    } else if (zone == SpatialScreen.HitZone.TOP_BAR) {
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal(
                                "§b[SpatialWeb] §fScreen by §e" + s.getOwnerName() + "§f • " + (s.isLocked ? "§6🔒 Locked" : "§a🔓 Unlocked")
                            )
                        );
                    } else if (zone == SpatialScreen.HitZone.CALL_CAM_BTN) {
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal(
                                curFlag ? "§a[Call] §fCamera: §aON §7(Click to mute)" : "§7[Call] §fCamera: §cOFF §7(Click to enable)"
                            )
                        );
                    } else if (zone == SpatialScreen.HitZone.CALL_MIC_BTN) {
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal(
                                !SpatialVoiceMicBridge.isVoicechatAvailable()
                                    ? "§7[Call] §fMic: §8No Simple Voice Chat"
                                    : (curFlag ? "§b[Call] §fMic: §aON §7(Click to mute)" : "§7[Call] §fMic: §cOFF §7(Click to unmute)")
                            )
                        );
                    } else if (zone == SpatialScreen.HitZone.CALL_END_BTN) {
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§c[Call] §fLeave Call §7(Restores underlying tab)")
                        );
                    } else if (zone == SpatialScreen.HitZone.CALL_REQ_ACCEPT_BTN) {
                        var req = SpatialCallManager.getIncomingRequest(s.getId());
                        String who = (req != null && req.callerOwnerName() != null) ? req.callerOwnerName() : "Player";
                        String where = req != null ? SpatialCallManager.formatCallSourceLocation(req.callerScreenId(), s) : "";
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§a[Call] §fAccept call from §e" + who + (where.isEmpty() ? "" : " §7(" + where + ")"))
                        );
                    } else if (zone == SpatialScreen.HitZone.CALL_REQ_DECLINE_BTN) {
                        var req = SpatialCallManager.getIncomingRequest(s.getId());
                        String who = (req != null && req.callerOwnerName() != null) ? req.callerOwnerName() : "Player";
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§c[Call] §fDecline call from §e" + who)
                        );
                    } else if (zone == SpatialScreen.HitZone.CALL_REQ_CANCEL_BTN) {
                        var req = SpatialCallManager.getOutgoingRequest(s.getId());
                        String who = (req != null && req.targetOwnerName() != null) ? req.targetOwnerName() : "Player";
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§c[Call] §fCancel outgoing call to §e" + who)
                        );
                    } else if (zone == SpatialScreen.HitZone.CALL_REQ_POPUP) {
                        var inReq = SpatialCallManager.getIncomingRequest(s.getId());
                        var outReq = (inReq == null) ? SpatialCallManager.getOutgoingRequest(s.getId()) : null;
                        if (inReq != null) {
                            String who = inReq.callerOwnerName() != null ? inReq.callerOwnerName() : "Player";
                            String where = SpatialCallManager.formatCallSourceLocation(inReq.callerScreenId(), s);
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§b[Incoming Call] §fFrom §e" + who + (where.isEmpty() ? "" : " §7(" + where + ")"))
                            );
                        } else if (outReq != null) {
                            String who = outReq.targetOwnerName() != null ? outReq.targetOwnerName() : "Player";
                            String where = SpatialCallManager.formatCallSourceLocation(outReq.targetScreenId(), s);
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§a[Calling] §fRinging §e" + who + (where.isEmpty() ? "" : " §7(" + where + ")"))
                            );
                        }
                    }
                }
            }
        } else {
            hoveredOverlayScreen = null;
            hoveredOverlayZone = SpatialScreen.HitZone.NONE;
        }

        for (int i = SCREENS.size() - 1; i >= 0; i--) {
            SpatialScreen screen = SCREENS.get(i);
            if (currentDim != null && screen.dimension != null && !currentDim.equals(screen.dimension)) {
                screen.updateAdaptivePerformance(eye, look, currentDim, maxRenderDist, false, false, emaFrameMs, activeSameDimScreens, windowActive, windowIconified);
                screen.updateSpatialAudio(eye, look, 0.0f, 0.0);
                continue;
            }
            SpatialScreen.RayHit hitOnScreen = (currentHit != null && currentHit.screen() == screen)
                ? currentHit
                : null;
            SpatialScreen.HitZone activeZone;
            if (screen.isDraggingMove) {
                activeZone = SpatialScreen.HitZone.TOP_BAR;
            } else if (screen.activeResizeCorner != SpatialScreen.HitZone.NONE) {
                activeZone = screen.activeResizeCorner;
            } else if (hitOnScreen != null && (hitOnScreen.distance() <= SpatialScreen.HANDLE_POPUP_DISTANCE
                || hitOnScreen.zone() == SpatialScreen.HitZone.CALL_REQ_POPUP
                || hitOnScreen.zone() == SpatialScreen.HitZone.CALL_REQ_ACCEPT_BTN
                || hitOnScreen.zone() == SpatialScreen.HitZone.CALL_REQ_DECLINE_BTN
                || hitOnScreen.zone() == SpatialScreen.HitZone.CALL_REQ_CANCEL_BTN
                || hitOnScreen.zone() == SpatialScreen.HitZone.CALL_CAM_BTN
                || hitOnScreen.zone() == SpatialScreen.HitZone.CALL_MIC_BTN
                || hitOnScreen.zone() == SpatialScreen.HitZone.CALL_END_BTN)) {
                activeZone = hitOnScreen.zone();
            } else {
                activeZone = SpatialScreen.HitZone.NONE;
            }
            screen.updateAnimations(hitOnScreen, activeZone, keyboardFocusedScreen == screen);
            screen.updateAdaptivePerformance(
                eye,
                look,
                currentDim,
                maxRenderDist,
                hitOnScreen != null,
                keyboardFocusedScreen == screen,
                emaFrameMs,
                activeSameDimScreens,
                windowActive,
                windowIconified
            );
            screen.updateSpatialAudio(eye, look, 1.0f, maxRenderDist);
            if (screen.isFullyClosed()) {
                screen.close();
                SCREENS.remove(i);
                SpatialSessionManager.markDirty();
            }
        }

        if (rightClickHoldStart > 0 && !rightClickTriggeredCycle) {
            if (currentHit == null || currentHit.zone() != SpatialScreen.HitZone.TOP_BAR) {
                rightClickHoldStart = 0;
            } else if (System.currentTimeMillis() - rightClickHoldStart >= ROTATION_HOLD_DURATION_MS) {
                if (currentHit.screen().currentRotAxis == SpatialScreen.RotAxis.NONE) {
                    currentHit.screen().cycleRotationAxis();
                    rightClickTriggeredCycle = true;
                }
            }
        }
    }

    private static boolean isUnobstructed(
        Minecraft client,
        Vec3 rayOrigin,
        SpatialScreen.RayHit screenHit
    ) {
        HitResult minecraftHit = client.hitResult;
        if (minecraftHit == null || minecraftHit.getType() == HitResult.Type.MISS) {
            return true;
        }

        double minecraftDistanceSqr = minecraftHit.getLocation().distanceToSqr(rayOrigin);
        double maxDist = screenHit.distance() + 1.0e-4;
        return minecraftDistanceSqr >= maxDist * maxDist;
    }

    public static boolean handleMouseClick(MouseButtonInfo buttonInfo, int action) {
        int button = buttonInfo.button();
        if (action == InputConstants.RELEASE) {
            if (button == InputConstants.MOUSE_BUTTON_LEFT && activeManipulatedScreen != null) {
                if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                    com.example.spatialweb.network.SpatialClientNetworking.sendUpdateTransform(activeManipulatedScreen);
                }
                activeManipulatedScreen.endManipulation();
                activeManipulatedScreen = null;
                return true;
            }
            if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
                rightClickHoldStart = 0;
            }
            if ((button == InputConstants.MOUSE_BUTTON_LEFT || button == InputConstants.MOUSE_BUTTON_RIGHT)
                && (activeWebPressedScreen != null || isCameraLockedToScreen(keyboardFocusedScreen))) {
                SpatialScreen targetScreen = activeWebPressedScreen != null ? activeWebPressedScreen : keyboardFocusedScreen;
                boolean matchesTracked = activeWebPressedScreen == targetScreen
                    && activeWebPressedButtonInfo != null
                    && activeWebPressedButtonInfo.button() == button;
                int rx;
                int ry;
                if (isCameraLockedToScreen(targetScreen)) {
                    rx = getLockedCursorX(targetScreen);
                    ry = getLockedCursorY(targetScreen);
                } else if (currentHit != null && currentHit.screen() == targetScreen) {
                    rx = targetScreen.toBrowserX(currentHit.u());
                    ry = targetScreen.toBrowserY(currentHit.v());
                    if (matchesTracked
                        && (System.currentTimeMillis() - activeWebPressedAtMs) <= 180L
                        && Math.hypot(rx - activeWebPressedX, ry - activeWebPressedY) <= 12.0) {
                        rx = activeWebPressedX;
                        ry = activeWebPressedY;
                    }
                } else {
                    rx = activeWebPressedX;
                    ry = activeWebPressedY;
                }
                if (matchesTracked || activeWebPressedScreen == null) {
                    activeWebPressedScreen = null;
                    activeWebPressedButtonInfo = null;
                }
                if (targetScreen != null && targetScreen.browser != null) {
                    targetScreen.moveMouseIfChanged(rx, ry);
                    targetScreen.browser.onMouseReleased(new MouseButtonEvent(rx, ry, buttonInfo));
                    if (!targetScreen.isPointerLocked) {
                        SpatialBrowserKeyBridge.forceCheckFocus(targetScreen.browser);
                    }
                }
                return true;
            }
        }

        Minecraft client = Minecraft.getInstance();
        if (isCameraLockedToScreen(keyboardFocusedScreen)) {
            SpatialScreen locked = keyboardFocusedScreen;
            if (action == InputConstants.PRESS) {
                if (button == InputConstants.MOUSE_BUTTON_MIDDLE) {
                    unfocusKeyboard(true);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 0.85f);
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§b[SpatialWeb] §fKeyboard & Mouse Mode: §7OFF")
                        );
                    }
                    return true;
                }
                if (button == InputConstants.MOUSE_BUTTON_LEFT || button == InputConstants.MOUSE_BUTTON_RIGHT) {
                    if (!locked.canLocalPlayerInteract()) {
                        unfocusKeyboard(true);
                        notifyLocked(client, locked);
                        return true;
                    }
                    int lx = getLockedCursorX(locked);
                    int ly = getLockedCursorY(locked);
                    handleWebClick(locked, lx, ly, buttonInfo);
                    return true;
                }
            } else if (action == InputConstants.RELEASE && button == InputConstants.MOUSE_BUTTON_MIDDLE) {
                return true;
            }
        }

        if (currentHit == null) {
            if (action == InputConstants.PRESS) unfocusKeyboard(true);
            return false;
        }

        SpatialScreen screen = currentHit.screen();
        SpatialScreen.HitZone zone = currentHit.zone();
        int bx = screen.toBrowserX(currentHit.u());
        int by = screen.toBrowserY(currentHit.v());

        if (action == InputConstants.PRESS) {
            if (button == InputConstants.MOUSE_BUTTON_MIDDLE) {
                if (screen.isStreamViewer || screen.browser == null) {
                    return true;
                }
                if (!screen.canLocalPlayerInteract()) {
                    notifyLocked(client, screen);
                    return true;
                }
                if (keyboardFocusedScreen == screen && forcedKeyboardMode) {
                    unfocusKeyboard(true);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 0.85f);
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§b[SpatialWeb] §fVirtual Mouse & Keyboard: §7OFF")
                        );
                    }
                } else {
                    forcedKeyboardMode = true;
                    focusKeyboard(screen);
                    if (zone == SpatialScreen.HitZone.WEB) {
                        screen.moveMouseIfChanged(bx, by);
                    }
                    initVirtualCursor(screen);
                    SpatialBrowserKeyBridge.syncPointerLockState(screen.browser);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 1.35f);
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§b[SpatialWeb] §fVirtual Mouse & Keyboard: §aON §7(Middle-Click to exit)")
                        );
                    }
                }
                return true;
            }
            if (button == InputConstants.MOUSE_BUTTON_LEFT) {
                if (zone == SpatialScreen.HitZone.LOCK_BUTTON) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerLock()) {
                        if (client.player != null) {
                            client.player.playSound(net.minecraft.sounds.SoundEvents.CHEST_LOCKED, 1.0f, 1.0f);
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§c[SpatialWeb] §fOnly §e" + screen.getOwnerName() + "§f or an OP can lock/unlock this screen!")
                            );
                        }
                        return true;
                    }
                    screen.toggleLock();
                    if (client.player != null) {
                        client.player.playSound(
                            screen.isLocked ? net.minecraft.sounds.SoundEvents.CHEST_LOCKED : net.minecraft.sounds.SoundEvents.IRON_TRAPDOOR_OPEN,
                            1.0f,
                            screen.isLocked ? 1.2f : 1.5f
                        );
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal(
                                screen.isLocked
                                    ? "§6[SpatialWeb] §fScreen Locked by §e" + screen.getOwnerName()
                                    : "§a[SpatialWeb] §fScreen Unlocked"
                            )
                        );
                    }
                    if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                        com.example.spatialweb.network.SpatialClientNetworking.sendToggleLock(screen.getId(), screen.isLocked);
                    } else {
                        SpatialSessionManager.markDirty();
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.MINIMIZE_BAR) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerModify()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    screen.toggleMinimized();
                    if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                        com.example.spatialweb.network.SpatialClientNetworking.sendToggleMinimize(screen.getId(), screen.isMinimized);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.FOLLOW_BUTTON) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerModify()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    screen.toggleFollowMode();
                    if (client.player != null) {
                        client.player.playSound(
                            net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(),
                            1.0f,
                            screen.isFollowingPlayer ? 1.35f : 0.85f
                        );
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal(
                                screen.isFollowingPlayer
                                    ? "§b[SpatialWeb] §fFollow Mode: §aON"
                                    : "§b[SpatialWeb] §fFollow Mode: §7OFF"
                            )
                        );
                    }
                    if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                        Vec3 off = screen.followOffset != null ? screen.followOffset : Vec3.ZERO;
                        com.example.spatialweb.network.SpatialClientNetworking.sendToggleFollow(screen.getId(), screen.isFollowingPlayer, off.x, off.y, off.z);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.TOP_BAR) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerModify()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    screen.dragDistance = currentHit.distance();
                    screen.beginMove(
                        clientEyePosition().add(clientViewVector().scale(screen.dragDistance))
                    );
                    activeManipulatedScreen = screen;
                    return true;
                } else if (zone.name().startsWith("CORNER_")) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerModify()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    Vec3 hitPoint = clientEyePosition().add(clientViewVector().scale(currentHit.distance()));
                    screen.beginResize(zone, hitPoint);
                    activeManipulatedScreen = screen;
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_CAM_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.toggleCallCam(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 1.2f);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_MIC_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    if (!SpatialVoiceMicBridge.isVoicechatAvailable()) {
                        if (client.player != null) {
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§e[Call] §fInstall Simple Voice Chat for voice calls.")
                            );
                        }
                    } else {
                        SpatialCallManager.toggleCallMic(screen);
                        if (client.player != null) {
                            client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 1.2f);
                        }
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_END_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.leaveCall(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 0.85f);
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§c[SpatialWeb] §fCall Ended §7(Browser restored)")
                        );
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_REQ_ACCEPT_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.acceptCall(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.9f, 1.3f);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_REQ_DECLINE_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.declineCall(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 0.85f);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_REQ_CANCEL_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.cancelCall(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 0.85f);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_REQ_POPUP) {
                    unfocusKeyboard(true);
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_OVERLAY) {
                    unfocusKeyboard(true);
                    return true;
                } else if (zone == SpatialScreen.HitZone.WEB) {
                    if (screen.isStreamViewer) {
                        if (client.player != null) {
                            client.player.playSound(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BASS.value(), 0.8f, 1.2f);
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§e[SpatialWeb] §fLive Stream View-Only §7(Broadcast by " + screen.getOwnerName() + ")")
                            );
                        }
                        return true;
                    }
                    if (screen.browser != null) {
                        if (!screen.canLocalPlayerInteract()) {
                            notifyLocked(client, screen);
                            return true;
                        }
                        handleWebClick(screen, bx, by, buttonInfo);
                        return true;
                    }
                }
            } else if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
                boolean shiftHeld = (buttonInfo.modifiers() & InputConstants.MOD_SHIFT) != 0
                    || (client.player != null && client.player.isShiftKeyDown());
                if (shiftHeld) {
                    unfocusKeyboard(true);
                    rightClickHoldStart = 0;
                    client.gui.setScreen(new SpatialScreenSettingsScreen(screen));
                    return true;
                }
                if (zone == SpatialScreen.HitZone.LOCK_BUTTON) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerLock()) {
                        if (client.player != null) {
                            client.player.playSound(net.minecraft.sounds.SoundEvents.CHEST_LOCKED, 1.0f, 1.0f);
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§c[SpatialWeb] §fOnly §e" + screen.getOwnerName() + "§f or an OP can lock/unlock this screen!")
                            );
                        }
                        return true;
                    }
                    screen.toggleLock();
                    if (client.player != null) {
                        client.player.playSound(
                            screen.isLocked ? net.minecraft.sounds.SoundEvents.CHEST_LOCKED : net.minecraft.sounds.SoundEvents.IRON_TRAPDOOR_OPEN,
                            1.0f,
                            screen.isLocked ? 1.2f : 1.5f
                        );
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal(
                                screen.isLocked
                                    ? "§6[SpatialWeb] §fScreen Locked by §e" + screen.getOwnerName()
                                    : "§a[SpatialWeb] §fScreen Unlocked"
                            )
                        );
                    }
                    if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                        com.example.spatialweb.network.SpatialClientNetworking.sendToggleLock(screen.getId(), screen.isLocked);
                    } else {
                        SpatialSessionManager.markDirty();
                    }
                    return true;
                }
                if (zone == SpatialScreen.HitZone.FOLLOW_BUTTON) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerModify()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    screen.toggleFollowFacingMode();
                    if (client.player != null) {
                        client.player.playSound(
                            net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(),
                            1.0f,
                            screen.isFollowingPlayer ? 1.45f : 0.85f
                        );
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal(
                                screen.isFollowingPlayer
                                    ? "§b[SpatialWeb] §fFollow + Facing: §aON"
                                    : "§b[SpatialWeb] §fFollow Mode: §7OFF"
                            )
                        );
                    }
                    if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                        Vec3 off = screen.followOffset != null ? screen.followOffset : Vec3.ZERO;
                        com.example.spatialweb.network.SpatialClientNetworking.sendToggleFollow(screen.getId(), screen.isFollowingPlayer, off.x, off.y, off.z);
                    }
                    return true;
                }
                if (zone == SpatialScreen.HitZone.TOP_BAR) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerModify()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    if (screen.currentRotAxis != SpatialScreen.RotAxis.NONE) {
                        screen.cycleRotationAxis();
                        rightClickTriggeredCycle = true;
                    } else {
                        rightClickHoldStart = System.currentTimeMillis();
                        rightClickTriggeredCycle = false;
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_CAM_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.toggleCallCam(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 1.2f);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_MIC_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    if (!SpatialVoiceMicBridge.isVoicechatAvailable()) {
                        if (client.player != null) {
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§e[Call] §fInstall Simple Voice Chat for voice calls.")
                            );
                        }
                    } else {
                        SpatialCallManager.toggleCallMic(screen);
                        if (client.player != null) {
                            client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 1.2f);
                        }
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_END_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.leaveCall(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 0.85f);
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§c[SpatialWeb] §fCall Ended §7(Browser restored)")
                        );
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_REQ_ACCEPT_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.acceptCall(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.9f, 1.3f);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_REQ_DECLINE_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.declineCall(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 0.85f);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_REQ_CANCEL_BTN) {
                    unfocusKeyboard(true);
                    if (!screen.canLocalPlayerInteract()) {
                        notifyLocked(client, screen);
                        return true;
                    }
                    SpatialCallManager.cancelCall(screen);
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 0.85f);
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_REQ_POPUP) {
                    unfocusKeyboard(true);
                    return true;
                } else if (zone == SpatialScreen.HitZone.CALL_OVERLAY) {
                    unfocusKeyboard(true);
                    return true;
                } else if (zone == SpatialScreen.HitZone.WEB) {
                    if (screen.isStreamViewer) {
                        if (client.player != null) {
                            client.player.playSound(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BASS.value(), 0.8f, 1.2f);
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§e[SpatialWeb] §fLive Stream View-Only §7(Broadcast by " + screen.getOwnerName() + ")")
                            );
                        }
                        return true;
                    }
                    if (screen.browser != null) {
                        if (!screen.canLocalPlayerInteract()) {
                            notifyLocked(client, screen);
                            return true;
                        }
                        handleWebClick(screen, bx, by, buttonInfo);
                        return true;
                    }
                }
            }
        } else if (action == InputConstants.RELEASE && button == InputConstants.MOUSE_BUTTON_MIDDLE) {
            return true;
        } else if (action == InputConstants.RELEASE && zone == SpatialScreen.HitZone.WEB && screen.browser != null) {
            screen.moveMouseIfChanged(bx, by);
            screen.browser.onMouseReleased(new MouseButtonEvent(bx, by, buttonInfo));
            if (!screen.isPointerLocked) {
                SpatialBrowserKeyBridge.forceCheckFocus(screen.browser);
            }
            return true;
        }

        return true;
    }

    private static boolean isCameraLockedToScreen(SpatialScreen screen) {
        return screen != null && screen.browser != null && (forcedKeyboardMode || screen.isPointerLocked);
    }

    public static boolean isMouseTurnLocked() {
        return isCameraLockedToScreen(keyboardFocusedScreen);
    }

    private static void initVirtualCursor(SpatialScreen screen) {
        if (screen == null) return;
        int bw = Math.max(1, screen.getBrowserWidth());
        int bh = Math.max(1, screen.getBrowserHeight());
        if (screen.lastMouseX >= 0 && screen.lastMouseX < bw
            && screen.lastMouseY >= 0 && screen.lastMouseY < bh) {
            screen.lockedCursorX = screen.lastMouseX;
            screen.lockedCursorY = screen.lastMouseY;
        } else if (currentHit != null && currentHit.screen() == screen) {
            screen.lockedCursorX = Math.clamp(screen.toBrowserX(currentHit.u()), 0, bw - 1);
            screen.lockedCursorY = Math.clamp(screen.toBrowserY(currentHit.v()), 0, bh - 1);
        } else {
            screen.lockedCursorX = bw * 0.5;
            screen.lockedCursorY = bh * 0.5;
        }
    }

    private static int getLockedCursorX(SpatialScreen screen) {
        int max = Math.max(0, screen.getBrowserWidth() - 1);
        double x = screen.lockedCursorX >= 0 ? screen.lockedCursorX : screen.getBrowserWidth() * 0.5;
        return (int) Math.clamp(Math.round(x), 0, max);
    }

    private static int getLockedCursorY(SpatialScreen screen) {
        int max = Math.max(0, screen.getBrowserHeight() - 1);
        double y = screen.lockedCursorY >= 0 ? screen.lockedCursorY : screen.getBrowserHeight() * 0.5;
        return (int) Math.clamp(Math.round(y), 0, max);
    }

    private static void handleWebClick(SpatialScreen screen, int bx, int by, MouseButtonInfo buttonInfo) {
        activeWebPressedScreen = screen;
        activeWebPressedButtonInfo = buttonInfo;
        activeWebPressedX = bx;
        activeWebPressedY = by;

        boolean isTextCursor = screen.browser.getCursorType() == CursorTypes.IBEAM;
        if (isTextCursor || ((forcedKeyboardMode || screen.isPointerLocked) && keyboardFocusedScreen == screen)) {
            if (keyboardFocusedScreen != screen) {
                focusKeyboard(screen);
            } else {
                screen.browser.setFocus(true);
            }
        } else {
            if (keyboardFocusedScreen != null && keyboardFocusedScreen != screen) {
                unfocusKeyboard(false);
            } else if (keyboardFocusedScreen == screen && !forcedKeyboardMode && !screen.isPointerLocked) {
                unfocusKeyboard(false);
            }
            screen.browser.setFocus(true);
        }
        screen.lastWebClickAtMs = System.currentTimeMillis();
        activeWebPressedAtMs = screen.lastWebClickAtMs;
        screen.moveMouseIfChanged(bx, by);
        screen.browser.onMouseClicked(new MouseButtonEvent(bx, by, buttonInfo), false);
        if (!screen.isPointerLocked) {
            SpatialBrowserKeyBridge.pollTextInputFocus(screen.browser);
        }
    }

    public static void onBrowserPointerLock(Object cefBrowser, boolean locked) {
        if (cefBrowser == null) return;
        for (SpatialScreen screen : SCREENS) {
            if (SpatialBrowserKeyBridge.matchesCefBrowser(screen.browser, cefBrowser)) {
                if (locked) {
                    if (!screen.canLocalPlayerInteract() || screen.isStreamViewer) return;
                    if (screen.isPointerLocked && keyboardFocusedScreen == screen && forcedKeyboardMode) {
                        return;
                    }
                    long elapsed = System.currentTimeMillis() - screen.lastWebClickAtMs;
                    boolean hoveringScreen = currentHit != null && currentHit.screen() == screen;
                    if (elapsed > 5000L && keyboardFocusedScreen != screen && !forcedKeyboardMode && !hoveringScreen) {
                        return;
                    }
                    forcedKeyboardMode = true;
                    if (keyboardFocusedScreen != screen) {
                        focusKeyboard(screen);
                    } else if (screen.browser != null) {
                        screen.browser.setFocus(true);
                    }
                    screen.isPointerLocked = true;
                    System.out.println("[SpatialWeb] Pointer lock ON for " + screen.id);
                    pendingDeltaX = 0.0;
                    pendingDeltaY = 0.0;
                    int centerX = Math.max(1, screen.getBrowserWidth() / 2);
                    int centerY = Math.max(1, screen.getBrowserHeight() / 2);
                    screen.lockedCursorX = centerX;
                    screen.lockedCursorY = centerY;
                    screen.lastMouseX = centerX;
                    screen.lastMouseY = centerY;
                    if (screen.browser != null) {
                        screen.browser.onMouseMoved(centerX, centerY);
                    }
                    Minecraft client = Minecraft.getInstance();
                    if (client != null && client.player != null) {
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§b[SpatialWeb] §fGame Mouse Locked §7(Middle-Click to exit)")
                        );
                    }
                } else {
                    if (!screen.isPointerLocked) {
                        return;
                    }
                    screen.isPointerLocked = false;
                    pendingDeltaX = 0.0;
                    pendingDeltaY = 0.0;
                    if (keyboardFocusedScreen == screen && forcedKeyboardMode) {
                        initVirtualCursor(screen);
                        Minecraft client = Minecraft.getInstance();
                        if (client != null && client.player != null) {
                            client.player.sendOverlayMessage(
                                net.minecraft.network.chat.Component.literal("§b[SpatialWeb] §fVirtual Mouse Mode §7(Middle-Click to exit)")
                            );
                        }
                    }
                }
                return;
            }
        }
    }

    public static void onBrowserCanvasClick(Object cefBrowser) {
        if (cefBrowser == null) return;
        for (SpatialScreen screen : SCREENS) {
            if (SpatialBrowserKeyBridge.matchesCefBrowser(screen.browser, cefBrowser)) {
                if (!screen.canLocalPlayerInteract() || screen.isStreamViewer) return;
                if (screen.browser != null) {
                    screen.browser.setFocus(true);
                }
                return;
            }
        }
    }

    public static void onBrowserCursorHidden(Object cefBrowser, boolean hidden) {
        if (cefBrowser == null) return;
        for (SpatialScreen screen : SCREENS) {
            if (SpatialBrowserKeyBridge.matchesCefBrowser(screen.browser, cefBrowser)) {
                screen.isCursorHidden = hidden;
                return;
            }
        }
    }

    public static boolean handleMouseTurn(double dx, double dy) {
        SpatialScreen s = keyboardFocusedScreen;
        if (!isCameraLockedToScreen(s)) {
            return false;
        }
        if (s.isPointerLocked) {
            if (s.lockedCursorX < 0 || s.lockedCursorY < 0) {
                initVirtualCursor(s);
            }
            pendingDeltaX += dx * 1.45;
            pendingDeltaY += dy * 1.45;
            long nowNs = System.nanoTime();
            if (lastPointerWarpNs != 0L && (nowNs - lastPointerWarpNs) < 10_000_000L) {
                return true;
            }
            int bw = Math.max(200, s.getBrowserWidth());
            int bh = Math.max(200, s.getBrowserHeight());
            int marginX = Math.max(36, bw / 24);
            int marginY = Math.max(24, bh / 20);
            int maxStepX = Math.min(110, Math.max(24, (bw / 2 - marginX) - 24));
            int maxStepY = Math.min(85, Math.max(20, (bh / 2 - marginY) - 20));
            int idx = Math.clamp((int) Math.round(pendingDeltaX), -maxStepX, maxStepX);
            int idy = Math.clamp((int) Math.round(pendingDeltaY), -maxStepY, maxStepY);
            pendingDeltaX -= idx;
            pendingDeltaY -= idy;
            if (idx != 0 || idy != 0) {
                int curX = getLockedCursorX(s);
                int curY = getLockedCursorY(s);
                int nextX = curX + idx;
                int nextY = curY + idy;
                if (nextX < marginX || nextX >= bw - marginX || nextY < marginY || nextY >= bh - marginY) {
                    int centerX = bw / 2;
                    int centerY = bh / 2;
                    s.lockedCursorX = centerX;
                    s.lockedCursorY = centerY;
                    s.lastMouseX = centerX;
                    s.lastMouseY = centerY;
                    pendingDeltaX += idx;
                    pendingDeltaY += idy;
                    lastPointerWarpNs = nowNs;
                    s.browser.onMouseMoved(centerX, centerY);
                    return true;
                }
                s.lockedCursorX = nextX;
                s.lockedCursorY = nextY;
                s.lastMouseX = nextX;
                s.lastMouseY = nextY;
                s.browser.onMouseMoved(nextX, nextY);
            }
        } else {
            if (s.lockedCursorX < 0 || s.lockedCursorY < 0) {
                initVirtualCursor(s);
            }
            if (dx != 0.0 || dy != 0.0) {
                int maxW = Math.max(0, s.getBrowserWidth() - 1);
                int maxH = Math.max(0, s.getBrowserHeight() - 1);
                s.lockedCursorX = Math.clamp(s.lockedCursorX + dx * 1.45, 0.0, maxW);
                s.lockedCursorY = Math.clamp(s.lockedCursorY + dy * 1.45, 0.0, maxH);
                s.moveMouseIfChanged((int) Math.round(s.lockedCursorX), (int) Math.round(s.lockedCursorY));
            }
        }
        return true;
    }

    public static void onBrowserTextInputFocus(Object cefBrowser, boolean focused) {
        if (cefBrowser == null) return;
        for (SpatialScreen screen : SCREENS) {
            if (SpatialBrowserKeyBridge.matchesCefBrowser(screen.browser, cefBrowser)) {
                long elapsedSinceClick = System.currentTimeMillis() - screen.lastWebClickAtMs;
                if (focused) {
                    if (keyboardFocusedScreen == screen) {
                        return;
                    }
                    if (elapsedSinceClick <= 600L) {
                        focusKeyboard(screen);
                    } else {
                        SpatialBrowserKeyBridge.blurActiveElement(screen.browser);
                    }
                } else {
                    if (!forcedKeyboardMode && !screen.isPointerLocked && keyboardFocusedScreen == screen && elapsedSinceClick > 80L) {
                        unfocusKeyboard(false);
                    }
                }
                return;
            }
        }
    }

    private static boolean isScreenWithinRenderRange(SpatialScreen screen) {
        if (screen == null || screen.isClosing || screen.isFullyClosed()) return false;
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.level == null || client.player == null) return false;
        String currentDim = client.level.dimension().identifier().toString();
        if (screen.dimension != null && !currentDim.equals(screen.dimension)) return false;
        double maxRenderDist = SpatialWorldRenderer.getMaxRenderDistance(client);
        return SpatialWorldRenderer.computeRenderDistanceAlpha(screen, client.player.getEyePosition(), maxRenderDist) > 0.002f;
    }

    private static boolean isLocalPlayerInteractingWith(SpatialScreen screen, long windowMs) {
        if (screen == null) return false;
        if (keyboardFocusedScreen == screen) return true;
        if (currentHit != null && currentHit.screen() == screen) return true;
        return screen.lastWebClickAtMs > 0L && (System.currentTimeMillis() - screen.lastWebClickAtMs) <= windowMs;
    }

    public static void onBrowserAddressChange(Object cefBrowser, String url) {
        if (cefBrowser == null || url == null || url.isBlank() || "about:blank".equalsIgnoreCase(url)) return;
        for (SpatialScreen screen : SCREENS) {
            if (SpatialBrowserKeyBridge.matchesCefBrowser(screen.browser, cefBrowser)) {
                if (screen.isStreamBroadcasting) {
                    screen.originalWebUrl = url;
                    return;
                }

                // If this URL matches what the remote server just ordered us to load, consume and do NOT echo back!
                if (SpatialScreen.isSamePageOrVideo(screen.lastRemoteNavigatedUrl, url)) {
                    screen.currentUrl = url;
                    screen.lastRemoteNavigatedUrl = null;
                    screen.lastSyncedUrl = url;
                    screen.forceSpatialAudioSync();
                    return;
                }

                // If already on this page or video, or already synced, do nothing
                if (SpatialScreen.isSamePageOrVideo(screen.lastSyncedUrl, url)) {
                    screen.currentUrl = url;
                    screen.forceSpatialAudioSync();
                    return;
                }

                screen.currentUrl = url;
                screen.forceSpatialAudioSync();

                if (!com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable() || !screen.canLocalPlayerModify()) {
                    return;
                }
                // Never sync URL navigations from screens outside local render distance or untouched screens owned by someone else
                if (!isScreenWithinRenderRange(screen)) {
                    return;
                }
                if (!screen.isLocalPlayerOwner() && !isLocalPlayerInteractingWith(screen, 15_000L)) {
                    return;
                }

                // If the player is actively typing in a text field on this screen:
                // Check if this is an auto-suggest search query on the same host (e.g. google.com/search?q=...)
                boolean isTyping = (keyboardFocusedScreen == screen);
                boolean sameHost = SpatialScreen.isSameHost(screen.lastSyncedUrl, url);
                boolean isVideo = url.contains("/watch");
                if (isTyping && sameHost && !isVideo) {
                    // Debounce so we do not trigger hard reloads across clients on every single keystroke
                    screen.pendingDebouncedUrl = url;
                    screen.pendingDebounceDeadlineMs = System.currentTimeMillis() + 800L;
                    return;
                }

                // Genuine navigation: domain changed, video opened, link clicked, or not typing!
                screen.lastSyncedUrl = url;
                screen.pendingDebouncedUrl = null;
                com.example.spatialweb.network.SpatialClientNetworking.sendNavigateUrl(screen.id, url);
                return;
            }
        }
    }

    public static void onBrowserMediaState(Object cefBrowser, String data) {
        if (cefBrowser == null || data == null) return;
        boolean isTick = data.startsWith("tick:");
        for (SpatialScreen screen : SCREENS) {
            if (SpatialBrowserKeyBridge.matchesCefBrowser(screen.browser, cefBrowser)) {
                if (screen.isStreamBroadcasting || screen.isStreamViewer) return;
                if (!screen.canLocalPlayerModify()) return;
                // Only sync media from screens actually within our render distance
                if (!isScreenWithinRenderRange(screen)) return;
                // Prevent background viewers from fighting the owner or syncing untouched screens
                if (isTick) {
                    if (!screen.isLocalPlayerOwner() && !isLocalPlayerInteractingWith(screen, 60_000L)) {
                        return;
                    }
                } else {
                    if (!screen.isLocalPlayerOwner() && !isLocalPlayerInteractingWith(screen, 15_000L)) {
                        return;
                    }
                }
                com.example.spatialweb.network.SpatialClientNetworking.sendMediaSync(screen.getId(), data);
                return;
            }
        }
    }

    public static void syncMediaFromServer(java.util.UUID id, String data) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(id) && s.browser != null && !s.isStreamViewer && !s.isStreamBroadcasting) {
                if (!isScreenWithinRenderRange(s)) {
                    return;
                }
                try {
                    String[] parts = data.split(":");
                    if (parts.length >= 3) {
                        String action = parts[0];
                        boolean paused = "1".equals(parts[1]);
                        double time = Double.parseDouble(parts[2]);
                        SpatialBrowserKeyBridge.applyRemoteMediaState(s.browser, action, paused, time);
                    }
                } catch (Throwable t) {
                    t.printStackTrace();
                }
                return;
            }
        }
    }

    public static boolean handleMouseScroll(double verticalAmount) {
        if (activeManipulatedScreen != null && activeManipulatedScreen.isDraggingMove) {
            activeManipulatedScreen.adjustDragDistance(verticalAmount * 0.35);
            return true;
        }

        if (isCameraLockedToScreen(keyboardFocusedScreen) && !keyboardFocusedScreen.isStreamViewer) {
            keyboardFocusedScreen.browser.onMouseScrolled(
                getLockedCursorX(keyboardFocusedScreen),
                getLockedCursorY(keyboardFocusedScreen),
                verticalAmount
            );
            return true;
        }

        if (currentHit == null) return false;
        SpatialScreen screen = currentHit.screen();

        if (screen.currentRotAxis != SpatialScreen.RotAxis.NONE) {
            screen.rotateOnActiveAxis((float) (verticalAmount * 7.5));
            return true;
        }

        if (currentHit.zone() == SpatialScreen.HitZone.TOP_BAR
            || currentHit.zone() == SpatialScreen.HitZone.MINIMIZE_BAR
            || currentHit.zone() == SpatialScreen.HitZone.FOLLOW_BUTTON) {
            screen.adjustDistanceAlongLook(verticalAmount * 0.35);
            com.example.spatialweb.network.SpatialClientNetworking.sendUpdateTransform(screen);
            return true;
        }

        if (currentHit.zone() == SpatialScreen.HitZone.WEB && screen.browser != null && !screen.isStreamViewer) {
            int bx = screen.toBrowserX(currentHit.u());
            int by = screen.toBrowserY(currentHit.v());
            screen.browser.onMouseScrolled(bx, by, verticalAmount);
            return true;
        }
        return true;
    }

    public static void focusKeyboard(SpatialScreen screen) {
        if (keyboardFocusedScreen != null && keyboardFocusedScreen != screen) {
            unfocusKeyboard(true);
        }
        keyboardFocusedScreen = screen;
        KeyMapping.releaseAll();
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.textInputManager() != null) {
            client.textInputManager().startTextInput(screen);
        }
        if (screen.browser != null) {
            screen.browser.setFocus(true);
        }
    }

    public static void unfocusKeyboard() {
        unfocusKeyboard(true);
    }

    public static void unfocusKeyboard(boolean blurDom) {
        SpatialScreen prev = keyboardFocusedScreen;
        keyboardFocusedScreen = null;
        forcedKeyboardMode = false;
        pendingDeltaX = 0.0;
        pendingDeltaY = 0.0;
        if (prev != null) {
            boolean wasPointerLocked = prev.isPointerLocked;
            prev.isPointerLocked = false;
            prev.flushPendingDebouncedUrl();
            prev.lastWebClickAtMs = 0L;
            if (prev.browser != null) {
                if (wasPointerLocked) {
                    SpatialBrowserKeyBridge.exitBrowserPointerLock(prev.browser);
                }
                if (blurDom) {
                    SpatialBrowserKeyBridge.blurActiveElement(prev.browser);
                    boolean stillHovering = currentHit != null && currentHit.screen() == prev && currentHit.zone() == SpatialScreen.HitZone.WEB;
                    if (!stillHovering) {
                        prev.browser.setFocus(false);
                    }
                }
            }
            Minecraft client = Minecraft.getInstance();
            if (client != null && client.textInputManager() != null) {
                client.textInputManager().stopTextInput(prev);
            }
        }
    }

    public static boolean isTextInputFocused() {
        return keyboardFocusedScreen != null && keyboardFocusedScreen.browser != null;
    }

    private static Vec3 clientEyePosition() {
        return Minecraft.getInstance().player.getEyePosition(1.0f);
    }

    private static void notifyLocked(Minecraft client, SpatialScreen screen) {
        if (client != null && client.player != null) {
            client.player.playSound(net.minecraft.sounds.SoundEvents.CHEST_LOCKED, 0.8f, 1.2f);
            client.player.sendOverlayMessage(
                net.minecraft.network.chat.Component.literal("§c[SpatialWeb] §fThis screen is locked by §e" + screen.getOwnerName() + "§f.")
            );
        }
    }

    public static void syncAllFromServer(List<com.example.spatialweb.network.SpatialScreenData> serverScreens) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || serverScreens == null) return;

        java.util.Set<java.util.UUID> incomingIds = new java.util.HashSet<>();
        for (var data : serverScreens) {
            incomingIds.add(data.id());
        }

        // 1. Remove local screens that are no longer on the server
        for (int i = SCREENS.size() - 1; i >= 0; i--) {
            SpatialScreen s = SCREENS.get(i);
            if (!incomingIds.contains(s.id)) {
                if (keyboardFocusedScreen == s) unfocusKeyboard();
                if (activeManipulatedScreen == s) {
                    s.endManipulation();
                    activeManipulatedScreen = null;
                }
                try {
                    s.close();
                } catch (Throwable ignored) {}
                SCREENS.remove(i);
            }
        }

        // 2. Reconcile existing screens or instantiate new ones
        for (var data : serverScreens) {
            SpatialScreen existing = null;
            for (SpatialScreen s : SCREENS) {
                if (s.id.equals(data.id())) {
                    existing = s;
                    break;
                }
            }

            if (existing != null) {
                existing.ownerUuid = data.ownerUuid();
                existing.ownerName = data.ownerName();
                existing.isLocked = data.isLocked();
                existing.borderEnabled = data.borderEnabled();
                existing.borderColor = data.borderColor();
                existing.borderOpacity = data.borderOpacity();
                existing.borderThickness = data.borderThickness();
                existing.highlightColor = data.highlightColor();
                existing.chromeColor = data.chromeColor();
                if (existing != activeManipulatedScreen) {
                    existing.position = new Vec3(data.x(), data.y(), data.z());
                    existing.yawDeg = data.yaw();
                    existing.pitchDeg = data.pitch();
                    existing.rollDeg = data.roll();
                    existing.updateRotationFromAngles();
                    boolean sizeChanged = Math.abs(existing.width - data.width()) > 0.05f || Math.abs(existing.height - data.height()) > 0.05f;
                    if (sizeChanged) {
                        existing.width = data.width();
                        existing.height = data.height();
                        existing.syncBrowserSizeThrottled(false);
                    }
                }
                if (data.dimension() != null) {
                    existing.dimension = data.dimension();
                }
                existing.isFollowingPlayer = data.isFollowing();
                existing.followingPlayerUuid = data.followingPlayerUuid();
                existing.followOffset = new Vec3(data.followOffsetX(), data.followOffsetY(), data.followOffsetZ());
                existing.isMinimized = data.isMinimized();
                if (data.url() != null && !data.url().isBlank() && !SpatialScreen.isSamePageOrVideo(existing.currentUrl, data.url())) {
                    existing.loadUrl(data.url(), false);
                }
            } else {
                String dim = data.dimension() != null ? data.dimension() : (client.level != null ? client.level.dimension().identifier().toString() : "minecraft:overworld");
                SpatialScreen s = new SpatialScreen(
                    data.id(),
                    data.ownerUuid(),
                    data.ownerName(),
                    data.isLocked(),
                    new Vec3(data.x(), data.y(), data.z()),
                    data.yaw(), data.pitch(), data.roll(),
                    data.width(), data.height(),
                    data.url(),
                    dim
                );
                s.isFollowingPlayer = data.isFollowing();
                s.followingPlayerUuid = data.followingPlayerUuid();
                s.followOffset = new Vec3(data.followOffsetX(), data.followOffsetY(), data.followOffsetZ());
                s.isMinimized = data.isMinimized();
                s.borderEnabled = data.borderEnabled();
                s.borderColor = data.borderColor();
                s.borderOpacity = data.borderOpacity();
                s.borderThickness = data.borderThickness();
                s.highlightColor = data.highlightColor();
                s.chromeColor = data.chromeColor();

                Float customVol = getLocalScreenVolume(s.id);
                if (customVol != null) s.screenVolume = customVol;
                Float customDist = getLocalScreenDistance(s.id);
                if (customDist != null) s.audioMaxDistance = customDist;
                applyLocalScreenResolution(s);

                SCREENS.add(s);
            }
        }
        System.out.println("[SpatialWeb] Reconciled " + SCREENS.size() + " screens from server.");
    }

    public static void addScreenFromServer(com.example.spatialweb.network.SpatialScreenData data) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(data.id())) return;
        }

        Minecraft client = Minecraft.getInstance();
        String dim = data.dimension() != null ? data.dimension() : (client.level != null ? client.level.dimension().identifier().toString() : "minecraft:overworld");
        SpatialScreen s = new SpatialScreen(
            data.id(),
            data.ownerUuid(),
            data.ownerName(),
            data.isLocked(),
            new Vec3(data.x(), data.y(), data.z()),
            data.yaw(), data.pitch(), data.roll(),
            data.width(), data.height(),
            data.url(),
            dim
        );
        s.isFollowingPlayer = data.isFollowing();
        s.followingPlayerUuid = data.followingPlayerUuid();
        s.followOffset = new Vec3(data.followOffsetX(), data.followOffsetY(), data.followOffsetZ());
        s.isMinimized = data.isMinimized();
        s.borderEnabled = data.borderEnabled();
        s.borderColor = data.borderColor();
        s.borderOpacity = data.borderOpacity();
        s.borderThickness = data.borderThickness();
        s.highlightColor = data.highlightColor();
        s.chromeColor = data.chromeColor();

        Float customVol = getLocalScreenVolume(s.id);
        if (customVol != null) s.screenVolume = customVol;
        Float customDist = getLocalScreenDistance(s.id);
        if (customDist != null) s.audioMaxDistance = customDist;
        applyLocalScreenResolution(s);

        SCREENS.add(s);
        System.out.println("[SpatialWeb] Added screen " + s.id + " spawned by " + s.getOwnerName() + " (dim=" + dim + ")");
    }

    public static void updateScreenCustomizationFromServer(com.example.spatialweb.network.SpatialScreenData data) {
        if (data == null) return;
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(data.id())) {
                s.borderEnabled = data.borderEnabled();
                s.borderColor = data.borderColor();
                s.borderOpacity = data.borderOpacity();
                s.borderThickness = data.borderThickness();
                s.highlightColor = data.highlightColor();
                s.chromeColor = data.chromeColor();
                return;
            }
        }
    }

    public static void updateScreenTransformFromServer(com.example.spatialweb.network.SpatialScreenData data) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(data.id())) {
                if (activeManipulatedScreen == s) return;
                s.position = new Vec3(data.x(), data.y(), data.z());
                s.yawDeg = data.yaw();
                s.pitchDeg = data.pitch();
                s.rollDeg = data.roll();
                s.updateRotationFromAngles();
                boolean sizeChanged = Math.abs(s.width - data.width()) > 0.05f || Math.abs(s.height - data.height()) > 0.05f;
                if (sizeChanged) {
                    s.width = data.width();
                    s.height = data.height();
                    s.syncBrowserSizeThrottled(false);
                }
                return;
            }
        }
        // If not found locally yet, auto-add
        addScreenFromServer(data);
    }

    public static void updateScreenLockFromServer(java.util.UUID id, boolean locked) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(id)) {
                s.isLocked = locked;
                return;
            }
        }
    }

    public static void updateScreenFollowFromServer(com.example.spatialweb.network.SpatialScreenData data) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(data.id())) {
                s.isFollowingPlayer = data.isFollowing();
                s.followingPlayerUuid = data.followingPlayerUuid();
                s.followOffset = new Vec3(data.followOffsetX(), data.followOffsetY(), data.followOffsetZ());
                return;
            }
        }
    }

    public static void updateScreenMinimizeFromServer(java.util.UUID id, boolean minimized) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(id)) {
                s.isMinimized = minimized;
                return;
            }
        }
    }

    public static void navigateUrlFromServer(java.util.UUID id, String url) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(id)) {
                if (!s.isStreamViewer && SpatialScreen.isSamePageOrVideo(s.currentUrl, url)) {
                    s.currentUrl = url;
                    s.lastSyncedUrl = url;
                    return;
                }
                s.lastRemoteNavigatedUrl = url;
                s.lastSyncedUrl = url;
                s.loadUrl(url, false);
                return;
            }
        }
    }

    public static void deleteScreenFromServer(java.util.UUID id) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(id)) {
                if (keyboardFocusedScreen == s) unfocusKeyboard();
                if (activeManipulatedScreen == s) {
                    s.endManipulation();
                    activeManipulatedScreen = null;
                }
                s.beginClose();
                return;
            }
        }
    }

    private static Vec3 clientViewVector() {
        return Minecraft.getInstance().player.getViewVector(1.0f);
    }
}
