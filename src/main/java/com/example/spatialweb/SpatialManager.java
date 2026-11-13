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

    // Client-side personal audio settings (independent per player, not synced over multiplayer network)
    private static final java.util.Map<UUID, Float> LOCAL_SCREEN_VOLUMES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<UUID, Float> LOCAL_SCREEN_DISTANCES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.io.File CLIENT_AUDIO_PREFS_FILE = new java.io.File(
        net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toFile(),
        "spatialweb/client_audio_prefs.json"
    );
    private static boolean audioPrefsLoaded = false;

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
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void setLocalScreenAudio(UUID id, float volume, float maxDist) {
        if (id == null) return;
        ensureAudioPrefsLoaded();
        LOCAL_SCREEN_VOLUMES.put(id, volume);
        LOCAL_SCREEN_DISTANCES.put(id, maxDist);
        try {
            CLIENT_AUDIO_PREFS_FILE.getParentFile().mkdirs();
            com.google.gson.JsonObject root = new com.google.gson.JsonObject();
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
            try (java.io.FileWriter writer = new java.io.FileWriter(CLIENT_AUDIO_PREFS_FILE)) {
                new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(root, writer);
            }
        } catch (Throwable ignored) {}
    }

    public static Float getLocalScreenVolume(UUID id) {
        if (id == null) return null;
        ensureAudioPrefsLoaded();
        return LOCAL_SCREEN_VOLUMES.get(id);
    }

    public static Float getLocalScreenDistance(UUID id) {
        if (id == null) return null;
        ensureAudioPrefsLoaded();
        return LOCAL_SCREEN_DISTANCES.get(id);
    }

    public static final long ROTATION_HOLD_DURATION_MS = 450L;
    private static long rightClickHoldStart = 0;
    private static boolean rightClickTriggeredCycle = false;
    private static long lastFrameNanos = 0L;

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
        for (SpatialScreen screen : SCREENS) {
            try {
                screen.close();
            } catch (Throwable ignored) {}
        }
        SCREENS.clear();
    }

    public static void tick(Minecraft client) {
        SpatialSessionManager.tick(client);

        if (!com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable() && client.player != null) {
            if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(com.example.spatialweb.network.SpatialC2SPayload.TYPE)) {
                com.example.spatialweb.network.SpatialClientNetworking.sendRequestSync();
            }
        }

        if (client.player == null || client.level == null) {
            unfocusKeyboard();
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
        if (client.player == null || client.level == null || SCREENS.isEmpty()) {
            currentHit = null;
            return;
        }

        long nowNanos = System.nanoTime();
        float frameDt = lastFrameNanos == 0L ? 0.016f : (float) ((nowNanos - lastFrameNanos) * 1e-9);
        lastFrameNanos = nowNanos;
        frameDt = Math.clamp(frameDt, 0.001f, 0.1f);

        double maxRenderDist = SpatialWorldRenderer.getMaxRenderDistance(client);
        String currentDim = (client.level != null) ? client.level.dimension().identifier().toString() : null;
        float partialTick = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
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
                screen.updateFollow(
                    targetPlayer.getPosition(partialTick),
                    targetPlayer.getEyePosition(partialTick),
                    targetPlayer.getViewYRot(partialTick),
                    targetPlayer.getViewXRot(partialTick),
                    frameDt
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
        for (SpatialScreen screen : SCREENS) {
            if (currentDim != null && screen.dimension != null && !currentDim.equals(screen.dimension)) continue;
            double maxDist = closest == null ? 8.0 : closest.distance();
            SpatialScreen.RayHit hit = screen.raycast(eye, look, maxDist);
            if (hit != null && (closest == null || hit.distance() < closest.distance()) && isUnobstructed(client, eye, hit)) {
                closest = hit;
            }
        }
        currentHit = closest;

        if (currentHit != null && currentHit.zone() == SpatialScreen.HitZone.WEB) {
            SpatialScreen s = currentHit.screen();
            if (!s.isStreamViewer && s.browser != null) {
                s.moveMouseIfChanged(s.toBrowserX(currentHit.u()), s.toBrowserY(currentHit.v()));
            }
        } else if (currentHit != null && client.player != null) {
            SpatialScreen s = currentHit.screen();
            if (currentHit.zone() == SpatialScreen.HitZone.LOCK_BUTTON) {
                boolean canLock = s.canLocalPlayerLock();
                String actionTip = canLock ? (s.isLocked ? " §7(Click to unlock)" : " §7(Click to lock)") : " §c(No permission)";
                client.player.sendOverlayMessage(
                    net.minecraft.network.chat.Component.literal(
                        s.isLocked
                            ? "§6[SpatialWeb] §f🔒 Locked by §e" + s.getOwnerName() + actionTip
                            : "§a[SpatialWeb] §f🔓 Unlocked §7(Spawned by §e" + s.getOwnerName() + "§7)" + actionTip
                    )
                );
            } else if (currentHit.zone() == SpatialScreen.HitZone.TOP_BAR) {
                client.player.sendOverlayMessage(
                    net.minecraft.network.chat.Component.literal(
                        "§b[SpatialWeb] §fScreen by §e" + s.getOwnerName() + "§f • " + (s.isLocked ? "§6🔒 Locked" : "§a🔓 Unlocked")
                    )
                );
            }
        }

        for (int i = SCREENS.size() - 1; i >= 0; i--) {
            SpatialScreen screen = SCREENS.get(i);
            if (currentDim != null && screen.dimension != null && !currentDim.equals(screen.dimension)) {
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
            } else if (hitOnScreen != null && hitOnScreen.distance() <= SpatialScreen.HANDLE_POPUP_DISTANCE) {
                activeZone = hitOnScreen.zone();
            } else {
                activeZone = SpatialScreen.HitZone.NONE;
            }
            screen.updateAnimations(hitOnScreen, activeZone, keyboardFocusedScreen == screen);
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
        }

        if (currentHit == null) {
            if (action == InputConstants.PRESS) unfocusKeyboard(true);
            return false;
        }

        SpatialScreen screen = currentHit.screen();
        SpatialScreen.HitZone zone = currentHit.zone();
        int bx = screen.toBrowserX(currentHit.u());
        int by = screen.toBrowserY(currentHit.v());

        Minecraft client = Minecraft.getInstance();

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
                            net.minecraft.network.chat.Component.literal("§b[SpatialWeb] §fForced Keyboard Mode: §7OFF")
                        );
                    }
                } else {
                    forcedKeyboardMode = true;
                    focusKeyboard(screen);
                    if (zone == SpatialScreen.HitZone.WEB) {
                        screen.moveMouseIfChanged(bx, by);
                    }
                    if (client.player != null) {
                        client.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.8f, 1.35f);
                        client.player.sendOverlayMessage(
                            net.minecraft.network.chat.Component.literal("§b[SpatialWeb] §fForced Keyboard Mode: §aON §7(ESC or Middle-Click to exit)")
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
            SpatialBrowserKeyBridge.forceCheckFocus(screen.browser);
            return true;
        }

        return true;
    }

    private static void handleWebClick(SpatialScreen screen, int bx, int by, MouseButtonInfo buttonInfo) {
        screen.lastWebClickAtMs = System.currentTimeMillis();
        boolean isTextCursor = screen.browser.getCursorType() == CursorTypes.IBEAM;
        if (isTextCursor || (forcedKeyboardMode && keyboardFocusedScreen == screen)) {
            focusKeyboard(screen);
        } else {
            if (keyboardFocusedScreen != null) {
                unfocusKeyboard(false);
            }
            screen.browser.setFocus(true);
        }
        screen.moveMouseIfChanged(bx, by);
        screen.browser.onMouseClicked(new MouseButtonEvent(bx, by, buttonInfo), false);
        SpatialBrowserKeyBridge.pollTextInputFocus(screen.browser);
    }

    public static void onBrowserTextInputFocus(Object cefBrowser, boolean focused) {
        if (cefBrowser == null) return;
        for (SpatialScreen screen : SCREENS) {
            if (screen.browser == cefBrowser) {
                long elapsedSinceClick = System.currentTimeMillis() - screen.lastWebClickAtMs;
                if (focused) {
                    if (keyboardFocusedScreen == screen) {
                        return;
                    }
                    if (elapsedSinceClick <= 600L) {
                        focusKeyboard(screen);
                    } else {
                        SpatialBrowserKeyBridge.blurActiveElement(screen.browser);
                        screen.browser.setFocus(false);
                    }
                } else {
                    if (!forcedKeyboardMode && keyboardFocusedScreen == screen && elapsedSinceClick > 80L) {
                        unfocusKeyboard(false);
                    }
                }
                return;
            }
        }
    }

    public static void onBrowserAddressChange(Object cefBrowser, String url) {
        if (cefBrowser == null || url == null || url.isBlank() || "about:blank".equalsIgnoreCase(url)) return;
        for (SpatialScreen screen : SCREENS) {
            if (screen.browser == cefBrowser) {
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
        for (SpatialScreen screen : SCREENS) {
            if (screen.browser == cefBrowser) {
                if (screen.isStreamBroadcasting) return;
                if (!screen.canLocalPlayerModify()) return;
                com.example.spatialweb.network.SpatialClientNetworking.sendMediaSync(screen.getId(), data);
                return;
            }
        }
    }

    public static void syncMediaFromServer(java.util.UUID id, String data) {
        for (SpatialScreen s : SCREENS) {
            if (s.id.equals(id) && s.browser != null && !s.isStreamViewer) {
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
        if (prev != null) {
            prev.flushPendingDebouncedUrl();
            prev.lastWebClickAtMs = 0L;
            if (prev.browser != null) {
                if (blurDom) {
                    SpatialBrowserKeyBridge.blurActiveElement(prev.browser);
                }
                prev.browser.setFocus(false);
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
