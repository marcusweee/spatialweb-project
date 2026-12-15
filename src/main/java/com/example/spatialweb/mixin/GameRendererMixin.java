package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialManager;
import com.example.spatialweb.SpatialVoiceCamBridge;
import com.example.spatialweb.SpatialWorldRenderer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.OptionsRenderState;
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

    @Inject(method = "mainRenderTarget", at = @At("HEAD"), cancellable = true)
    private void spatialweb$redirectMainRenderTargetForVirtualCam(CallbackInfoReturnable<RenderTarget> cir) {
        if (SpatialVoiceCamBridge.isCapturingCam && SpatialVoiceCamBridge.activeCamRenderTarget != null) {
            cir.setReturnValue(SpatialVoiceCamBridge.activeCamRenderTarget);
        }
    }

    @Inject(method = "render3dHud", at = @At("HEAD"), cancellable = true)
    private void spatialweb$skipRender3dHudDuringVirtualCam(
        CameraRenderState cameraRenderState,
        PlayerRenderState playerRenderState,
        OptionsRenderState optionsRenderState,
        boolean hasPostEffect,
        CallbackInfo ci
    ) {
        if (SpatialVoiceCamBridge.isCapturingCam) {
            ci.cancel();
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

    @Inject(method = "bobHurt", at = @At("HEAD"), cancellable = true)
    private void spatialweb$skipBobHurtDuringVirtualCam(CameraRenderState cameraRenderState, PoseStack poseStack, CallbackInfo ci) {
        if (SpatialVoiceCamBridge.isCapturingCam) {
            ci.cancel();
        }
    }

    @Inject(method = "bobView", at = @At("HEAD"), cancellable = true)
    private void spatialweb$skipBobViewDuringVirtualCam(CameraRenderState cameraRenderState, PoseStack poseStack, CallbackInfo ci) {
        if (SpatialVoiceCamBridge.isCapturingCam) {
            ci.cancel();
        }
    }

    @Inject(method = "shouldRenderBlockOutline", at = @At("HEAD"), cancellable = true)
    private void spatialweb$skipBlockOutlineDuringVirtualCam(CallbackInfoReturnable<Boolean> cir) {
        if (SpatialVoiceCamBridge.isCapturingCam || SpatialManager.isMouseTurnLocked()) {
            cir.setReturnValue(false);
        }
    }
}
