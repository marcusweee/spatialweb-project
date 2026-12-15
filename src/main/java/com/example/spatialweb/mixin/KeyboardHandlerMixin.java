package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialBrowserKeyBridge;
import com.example.spatialweb.SpatialManager;
import com.example.spatialweb.SpatialScreen;
import com.example.spatialweb.SpatialWebClient;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
public class KeyboardHandlerMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void onKeyPress(long handle, int action, KeyEvent event, CallbackInfo ci) {
        if (this.minecraft.gui.screen() != null) {
            return;
        }

        SpatialScreen focused = SpatialManager.keyboardFocusedScreen;
        if (focused != null && focused.browser != null) {
            if (!focused.canLocalPlayerInteract()) {
                SpatialManager.unfocusKeyboard();
                return;
            }
            int key = event.key();
            if (key == InputConstants.KEY_ESCAPE && !SpatialManager.forcedKeyboardMode) {
                if (action == InputConstants.PRESS) {
                    SpatialManager.unfocusKeyboard();
                }
                ci.cancel();
                return;
            }
            if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
                if (action == InputConstants.PRESS) {
                    focused.flushPendingDebouncedUrl();
                }
            }

            if (action == InputConstants.PRESS) {
                SpatialBrowserKeyBridge.handleKeyPress(focused.browser, event);
            } else if (action == InputConstants.REPEAT) {
                if (!focused.isPointerLocked) {
                    SpatialBrowserKeyBridge.handleKeyPress(focused.browser, event);
                }
            } else {
                SpatialBrowserKeyBridge.handleKeyRelease(focused.browser, event);
            }
            ci.cancel();
            return;
        }

        if (action == InputConstants.PRESS && SpatialWebClient.spawnKey != null
            && SpatialWebClient.spawnKey.matches(event)) {
            SpatialManager.spawnScreenInFrontOfPlayer(this.minecraft);
            ci.cancel();
            return;
        }

        if (action == InputConstants.PRESS && SpatialWebClient.deleteKey != null
            && SpatialWebClient.deleteKey.matches(event)) {
            SpatialManager.deleteLookedAtScreen();
            ci.cancel();
            return;
        }
    }

    @Inject(method = "charTyped", at = @At("HEAD"), cancellable = true)
    private void onCharTyped(long handle, CharacterEvent event, CallbackInfo ci) {
        if (this.minecraft.gui.screen() != null) {
            return;
        }

        SpatialScreen focused = SpatialManager.keyboardFocusedScreen;
        if (focused != null && focused.browser != null) {
            if (!focused.canLocalPlayerInteract()) {
                SpatialManager.unfocusKeyboard();
                return;
            }
            SpatialBrowserKeyBridge.handleCharTyped(focused.browser, event);
            ci.cancel();
        }
    }
}
