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

@Environment(EnvType.CLIENT)
public class SpatialManager {
    public static final List<SpatialScreen> SCREENS = new ArrayList<>();
    public static SpatialScreen.RayHit currentHit = null;
    public static SpatialScreen activeManipulatedScreen = null;
    public static SpatialScreen keyboardFocusedScreen = null;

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
        SpatialSessionManager.markDirty();
        System.out.println("[SpatialWeb] Spawned screen #" + SCREENS.size() + " at " + spawnPos);
    }

    public static void deleteLookedAtScreen() {
        if (currentHit != null) {
            SpatialScreen target = currentHit.screen();
            if (keyboardFocusedScreen == target) unfocusKeyboard();
            if (activeManipulatedScreen == target) {
                target.endManipulation();
                activeManipulatedScreen = null;
            }
            target.beginClose();
            currentHit = null;
            SpatialSessionManager.markDirty();
        }
    }

    public static void deleteAllScreens(Minecraft client) {
        if (SCREENS.isEmpty()) return;
        unfocusKeyboard();
        if (activeManipulatedScreen != null) {
            activeManipulatedScreen.endManipulation();
            activeManipulatedScreen = null;
        }
        int count = 0;
        for (SpatialScreen screen : SCREENS) {
            if (!screen.isClosing) {
                screen.beginClose();
                count++;
            }
        }
        currentHit = null;
        SpatialSessionManager.markDirty();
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

        if (client.player == null || client.level == null) {
            unfocusKeyboard();
            return;
        }

        if (client.gui.screen() != null && keyboardFocusedScreen != null) {
            unfocusKeyboard();
        }

        if (keyboardFocusedScreen != null) {
            keyboardFocusedScreen.updateTextInputFocus();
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

        for (SpatialScreen screen : SCREENS) {
            if (screen.isFollowingPlayer && screen != activeManipulatedScreen) {
                if (currentDim != null) {
                    screen.dimension = currentDim;
                }
                screen.updateFollow(client.player.position(), frameDt);
            }
        }

        if (activeManipulatedScreen != null) {
            activeManipulatedScreen.updateDragAndResize(eye, look);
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
            s.moveMouseIfChanged(s.toBrowserX(currentHit.u()), s.toBrowserY(currentHit.v()));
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

        if (action == InputConstants.PRESS) {
            if (button == InputConstants.MOUSE_BUTTON_LEFT) {
                if (zone == SpatialScreen.HitZone.MINIMIZE_BAR) {
                    unfocusKeyboard(true);
                    screen.toggleMinimized();
                    return true;
                } else if (zone == SpatialScreen.HitZone.FOLLOW_BUTTON) {
                    unfocusKeyboard(true);
                    screen.toggleFollowMode();
                    Minecraft client = Minecraft.getInstance();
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
                    return true;
                } else if (zone == SpatialScreen.HitZone.TOP_BAR) {
                    unfocusKeyboard(true);
                    screen.dragDistance = currentHit.distance();
                    screen.beginMove(
                        clientEyePosition().add(clientViewVector().scale(screen.dragDistance))
                    );
                    activeManipulatedScreen = screen;
                    return true;
                } else if (zone.name().startsWith("CORNER_")) {
                    unfocusKeyboard(true);
                    Vec3 hitPoint = clientEyePosition().add(clientViewVector().scale(currentHit.distance()));
                    screen.beginResize(zone, hitPoint);
                    activeManipulatedScreen = screen;
                    return true;
                } else if (zone == SpatialScreen.HitZone.WEB && screen.browser != null) {
                    handleWebClick(screen, bx, by, buttonInfo);
                    return true;
                }
            } else if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
                Minecraft client = Minecraft.getInstance();
                boolean shiftHeld = (buttonInfo.modifiers() & InputConstants.MOD_SHIFT) != 0
                    || (client.player != null && client.player.isShiftKeyDown());
                if (shiftHeld) {
                    unfocusKeyboard(true);
                    rightClickHoldStart = 0;
                    client.gui.setScreen(new SpatialScreenSettingsScreen(screen));
                    return true;
                }
                if (zone == SpatialScreen.HitZone.FOLLOW_BUTTON) {
                    unfocusKeyboard(true);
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
                    return true;
                }
                if (zone == SpatialScreen.HitZone.TOP_BAR) {
                    unfocusKeyboard(true);
                    if (screen.currentRotAxis != SpatialScreen.RotAxis.NONE) {
                        screen.cycleRotationAxis();
                        rightClickTriggeredCycle = true;
                    } else {
                        rightClickHoldStart = System.currentTimeMillis();
                        rightClickTriggeredCycle = false;
                    }
                    return true;
                } else if (zone == SpatialScreen.HitZone.WEB && screen.browser != null) {
                    handleWebClick(screen, bx, by, buttonInfo);
                    return true;
                }
            }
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
        if (isTextCursor) {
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
                    if (keyboardFocusedScreen == screen && elapsedSinceClick > 80L) {
                        unfocusKeyboard(false);
                    }
                }
                return;
            }
        }
    }

    public static void onBrowserAddressChange(Object cefBrowser, String url) {
        if (cefBrowser == null || url == null || url.isBlank()) return;
        for (SpatialScreen screen : SCREENS) {
            if (screen.browser == cefBrowser) {
                screen.currentUrl = url;
                screen.forceSpatialAudioSync();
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
            return true;
        }

        if (currentHit.zone() == SpatialScreen.HitZone.WEB && screen.browser != null) {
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
        if (prev != null) {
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

    private static Vec3 clientViewVector() {
        return Minecraft.getInstance().player.getViewVector(1.0f);
    }
}
