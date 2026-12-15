package com.example.spatialweb.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.UUID;

public record SpatialStreamS2CPayload(
    UUID screenId,
    byte kind,
    byte[] data
) implements CustomPacketPayload {

    public static final Type<SpatialStreamS2CPayload> TYPE = new Type<>(
        Identifier.fromNamespaceAndPath("spatialweb", "s2c_stream_relay")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SpatialStreamS2CPayload> CODEC = CustomPacketPayload.codec(
        SpatialStreamS2CPayload::write,
        SpatialStreamS2CPayload::new
    );

    public SpatialStreamS2CPayload(RegistryFriendlyByteBuf buf) {
        this(
            buf.readUUID(),
            buf.readByte(),
            buf.readByteArray(SpatialStreamC2SPayload.MAX_DATA_BYTES)
        );
    }

    public void write(RegistryFriendlyByteBuf buf) {
        buf.writeUUID(screenId);
        buf.writeByte(kind);
        buf.writeByteArray(data != null ? data : new byte[0]);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
