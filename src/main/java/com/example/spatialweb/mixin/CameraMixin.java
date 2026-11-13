package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialVoiceCamBridge;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraMixin {

    @Shadow
    private boolean detached;

    @Shadow
    private float depthFar;

    @Shadow
    protected abstract void setPosition(Vec3 pos);

    @Shadow
    protected abstract void setRotation(float yRot, float xRot);

    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void spatialweb$overrideCamForVirtualCapture(float partialTick, CallbackInfo ci) {
        if (SpatialVoiceCamBridge.isCapturingCam && SpatialVoiceCamBridge.captureCamPos != null) {
            this.detached = true;
            this.depthFar = Math.max(128.0f, SpatialVoiceCamBridge.captureCamViewChunks * 16.0f * 4.0f);
            this.setPosition(SpatialVoiceCamBridge.captureCamPos);
            this.setRotation(SpatialVoiceCamBridge.captureCamYaw, SpatialVoiceCamBridge.captureCamPitch);
        }
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void spatialweb$overrideCamOnExtract(CameraRenderState state, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (SpatialVoiceCamBridge.isCapturingCam && SpatialVoiceCamBridge.captureCamPos != null) {
            this.detached = true;
            this.depthFar = Math.max(128.0f, SpatialVoiceCamBridge.captureCamViewChunks * 16.0f * 4.0f);
            this.setPosition(SpatialVoiceCamBridge.captureCamPos);
            this.setRotation(SpatialVoiceCamBridge.captureCamYaw, SpatialVoiceCamBridge.captureCamPitch);
        }
    }
}
