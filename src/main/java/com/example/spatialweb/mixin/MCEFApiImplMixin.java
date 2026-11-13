package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialBrowserKeyBridge;
import org.cef.CefSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(targets = "net.dimaskama.mcef.impl.MCEFApiImpl", remap = false)
public class MCEFApiImplMixin {

    @ModifyArg(
        method = "<init>",
        at = @At(value = "INVOKE", target = "Lorg/cef/CefApp;setSettings(Lorg/cef/CefSettings;)V"),
        index = 0,
        remap = false
    )
    private CefSettings spatialweb$patchCefSettings(CefSettings settings) {
        if (settings != null) {
            settings.persist_session_cookies = true;
            settings.user_agent = SpatialBrowserKeyBridge.CHROME_USER_AGENT;
            settings.user_agent_product = "";
        }
        return settings;
    }
}
