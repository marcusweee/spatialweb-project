package com.example.spatialweb;

import com.example.spatialweb.network.SpatialNetworking;
import com.example.spatialweb.server.SpatialServerManager;
import net.fabricmc.api.ModInitializer;

public class SpatialWebCommon implements ModInitializer {
    @Override
    public void onInitialize() {
        SpatialNetworking.initCommon();
        SpatialServerManager.init();
        System.out.println("[SpatialWeb] Initialized Common / Server module.");
    }
}
