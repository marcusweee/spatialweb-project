package com.example.spatialweb.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

public class SpatialNetworking {
    public static void initCommon() {
        PayloadTypeRegistry.serverboundPlay().register(SpatialC2SPayload.TYPE, SpatialC2SPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SpatialS2CPayload.TYPE, SpatialS2CPayload.CODEC);
    }
}
