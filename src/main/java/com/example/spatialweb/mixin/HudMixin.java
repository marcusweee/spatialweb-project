package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialManager;
import com.example.spatialweb.SpatialVoiceCamBridge;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
public class HudMixin {

    @Inject(method = "extractCrosshair", at = @At("HEAD"), cancellable = true)
    private void spatialweb$hideCrosshairWhenMouseLocked(GuiGraphicsExtractor graphics, CallbackInfo ci) {
        if (SpatialManager.isMouseTurnLocked() || SpatialVoiceCamBridge.isCapturingCam) {
            ci.cancel();
        }
    }
}
