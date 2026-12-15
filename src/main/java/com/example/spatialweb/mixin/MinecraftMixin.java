package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialManager;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void cancelAttackOnScreen(CallbackInfoReturnable<Boolean> cir) {
        if (SpatialManager.currentHit != null || SpatialManager.isMouseTurnLocked()) cir.setReturnValue(false);
    }

    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void cancelUseOnScreen(CallbackInfo ci) {
        if (SpatialManager.currentHit != null || SpatialManager.isMouseTurnLocked()) ci.cancel();
    }

    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void cancelMiningOnScreen(CallbackInfo ci) {
        if (SpatialManager.currentHit != null || SpatialManager.isMouseTurnLocked()) ci.cancel();
    }
}
