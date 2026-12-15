package com.example.spatialweb.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.UUID;

public record SpatialStreamC2SPayload(
    UUID screenId,
    byte kind,
    byte[] data
) implements CustomPacketPayload {

    public static final byte KIND_VIDEO_JPEG = 0;
    public static final byte KIND_AUDIO_PCM = 1;
    public static final byte KIND_CALL_VIDEO_JPEG = 2;
    public static final byte KIND_CALL_AUDIO_PCM = 3;
    public static final byte KIND_CALL_AUDIO_OPUS = 4;
    public static final int MAX_DATA_BYTES = 512 * 1024;

    public static final Type<SpatialStreamC2SPayload> TYPE = new Type<>(
        Identifier.fromNamespaceAndPath("spatialweb", "c2s_stream_relay")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SpatialStreamC2SPayload> CODEC = CustomPacketPayload.codec(
        SpatialStreamC2SPayload::write,
        SpatialStreamC2SPayload::new
    );

    public SpatialStreamC2SPayload(RegistryFriendlyByteBuf buf) {
        this(
            buf.readUUID(),
            buf.readByte(),
            buf.readByteArray(MAX_DATA_BYTES)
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
