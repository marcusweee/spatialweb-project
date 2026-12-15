package com.example.spatialweb.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

public class SpatialNetworking {
    public static void initCommon() {
        PayloadTypeRegistry.serverboundPlay().register(SpatialC2SPayload.TYPE, SpatialC2SPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SpatialS2CPayload.TYPE, SpatialS2CPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(SpatialStreamC2SPayload.TYPE, SpatialStreamC2SPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SpatialStreamS2CPayload.TYPE, SpatialStreamS2CPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(SpatialCallC2SPayload.TYPE, SpatialCallC2SPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SpatialCallS2CPayload.TYPE, SpatialCallS2CPayload.CODEC);
    }
}
