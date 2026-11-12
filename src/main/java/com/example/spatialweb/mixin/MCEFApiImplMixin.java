package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialBrowserKeyBridge;
import net.dimaskama.mcef.impl.MCEFModern;
import org.cef.CefSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.io.File;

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
            File profileDir = MCEFModern.CACHE_PATH.resolve("profile").toFile();
            profileDir.mkdirs();
            settings.cache_path = profileDir.getAbsolutePath();
            settings.root_cache_path = MCEFModern.CACHE_PATH.toAbsolutePath().toString();
            settings.persist_session_cookies = true;
            settings.user_agent = SpatialBrowserKeyBridge.CHROME_USER_AGENT;
            settings.user_agent_product = "";
            System.out.println("[SpatialWeb Mixin] Patched CefSettings: cache_path=" + settings.cache_path + ", user_agent=" + settings.user_agent);
        }
        return settings;
    }
}
