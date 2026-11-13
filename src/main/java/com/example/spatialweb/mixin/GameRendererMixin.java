package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialVoiceCamBridge;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
public class GameRendererMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "extract", at = @At("HEAD"))
    private void spatialweb$captureVirtualCamBeforeMainExtract(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        if (renderLevel && !SpatialVoiceCamBridge.isCapturingCam) {
            SpatialVoiceCamBridge.captureIfNeeded(this.minecraft);
        }
    }

    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void spatialweb$skipHandDuringVirtualCam(
        CameraRenderState cameraRenderState,
        PlayerRenderState playerRenderState,
        GpuTextureView colorTarget,
        CallbackInfo ci
    ) {
        if (SpatialVoiceCamBridge.isCapturingCam) {
            ci.cancel();
        }
    }

    @Inject(method = "shouldRenderBlockOutline", at = @At("HEAD"), cancellable = true)
    private void spatialweb$skipBlockOutlineDuringVirtualCam(CallbackInfoReturnable<Boolean> cir) {
        if (SpatialVoiceCamBridge.isCapturingCam) {
            cir.setReturnValue(false);
        }
    }
}
