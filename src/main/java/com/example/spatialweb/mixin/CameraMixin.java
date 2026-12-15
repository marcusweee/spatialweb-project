package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialVoiceCamBridge;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
public abstract class CameraMixin {

    @Shadow
    private boolean detached;

    @Shadow
    @Final
    private Projection projection;

    @Shadow
    protected abstract void setPosition(Vec3 pos);

    @Shadow
    protected abstract void setRotation(float yRot, float xRot);

    @Inject(method = "calculateFov", at = @At("HEAD"), cancellable = true)
    private void spatialweb$overrideCamFov(float partialTick, CallbackInfoReturnable<Float> cir) {
        if (SpatialVoiceCamBridge.isCapturingCam) {
            cir.setReturnValue(Math.clamp(SpatialVoiceCamBridge.captureCamFov, 45.0f, 110.0f));
        }
    }

    @Inject(method = "setupPerspective", at = @At("HEAD"), cancellable = true)
    private void spatialweb$overrideCamPerspectiveSize(
        float near,
        float far,
        float fov,
        float width,
        float height,
        CallbackInfo ci
    ) {
        if (SpatialVoiceCamBridge.isCapturingCam
            && SpatialVoiceCamBridge.captureTargetWidth > 0
            && SpatialVoiceCamBridge.captureTargetHeight > 0) {
            this.projection.setupPerspective(
                near,
                far,
                fov,
                (float) SpatialVoiceCamBridge.captureTargetWidth,
                (float) SpatialVoiceCamBridge.captureTargetHeight
            );
            ci.cancel();
        }
    }

    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void spatialweb$overrideCamForVirtualCapture(float partialTick, CallbackInfo ci) {
        if (SpatialVoiceCamBridge.isCapturingCam && SpatialVoiceCamBridge.captureCamPos != null) {
            this.detached = true;
            this.setPosition(SpatialVoiceCamBridge.captureCamPos);
            this.setRotation(SpatialVoiceCamBridge.captureCamYaw, SpatialVoiceCamBridge.captureCamPitch);
        }
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void spatialweb$overrideCamOnExtract(CameraRenderState state, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (SpatialVoiceCamBridge.isCapturingCam && SpatialVoiceCamBridge.captureCamPos != null) {
            this.detached = true;
            this.setPosition(SpatialVoiceCamBridge.captureCamPos);
            this.setRotation(SpatialVoiceCamBridge.captureCamYaw, SpatialVoiceCamBridge.captureCamPitch);
        }
    }
}
