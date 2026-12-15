package com.example.spatialweb.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.UUID;

public record SpatialCallC2SPayload(
    Action action,
    UUID sourceScreenId,
    UUID targetScreenId,
    boolean flag1,
    boolean flag2,
    int int1,
    int int2
) implements CustomPacketPayload {

    public enum Action {
        SET_FEATURE_ENABLED,
        START_OR_JOIN_CALL,
        ACCEPT_CALL,
        DECLINE_CALL,
        CANCEL_CALL,
        LEAVE_CALL,
        SET_CALL_MEDIA,
        REQUEST_DIRECTORY,
        SET_CALL_QUALITY
    }

    public SpatialCallC2SPayload(
        Action action,
        UUID sourceScreenId,
        UUID targetScreenId,
        boolean flag1,
        boolean flag2
    ) {
        this(action, sourceScreenId, targetScreenId, flag1, flag2, 0, 0);
    }

    public static final Type<SpatialCallC2SPayload> TYPE = new Type<>(
        Identifier.fromNamespaceAndPath("spatialweb", "c2s_call")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SpatialCallC2SPayload> CODEC = CustomPacketPayload.codec(
        SpatialCallC2SPayload::write,
        SpatialCallC2SPayload::new
    );

    public SpatialCallC2SPayload(RegistryFriendlyByteBuf buf) {
        this(
            buf.readEnum(Action.class),
            buf.readBoolean() ? buf.readUUID() : null,
            buf.readBoolean() ? buf.readUUID() : null,
            buf.readBoolean(),
            buf.readBoolean(),
            buf.readVarInt(),
            buf.readVarInt()
        );
    }

    public void write(RegistryFriendlyByteBuf buf) {
        buf.writeEnum(action);
        buf.writeBoolean(sourceScreenId != null);
        if (sourceScreenId != null) {
            buf.writeUUID(sourceScreenId);
        }
        buf.writeBoolean(targetScreenId != null);
        if (targetScreenId != null) {
            buf.writeUUID(targetScreenId);
        }
        buf.writeBoolean(flag1);
        buf.writeBoolean(flag2);
        buf.writeVarInt(int1);
        buf.writeVarInt(int2);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
