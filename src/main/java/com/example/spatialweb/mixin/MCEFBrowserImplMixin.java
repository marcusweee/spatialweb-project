package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialStreamManager;
import net.dimaskama.mcef.api.MCEFBrowser;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;

@Mixin(targets = "net.dimaskama.mcef.impl.MCEFBrowserImpl", remap = false)
public class MCEFBrowserImplMixin {

    @Inject(method = "onPaintInternal", at = @At("HEAD"), remap = false)
    private void spatialweb$captureFrame(ByteBuffer buffer, int width, int height, CallbackInfo ci) {
        try {
            if ((Object) this instanceof MCEFBrowser browser) {
                SpatialStreamManager.onBrowserFrame(browser, buffer, width, height);
            }
        } catch (Throwable t) {
            System.err.println("[SpatialStream] Mixin capture error: " + t.getMessage());
        }
    }
}
