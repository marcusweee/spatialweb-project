package com.example.spatialweb.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.UUID;

public record SpatialC2SPayload(
    Action action,
    UUID screenId,
    String strData,
    double x, double y, double z,
    float yaw, float pitch, float roll,
    float width, float height,
    boolean flag,
    double ox, double oy, double oz
) implements CustomPacketPayload {

    public enum Action {
        CREATE,
        UPDATE_TRANSFORM,
        TOGGLE_LOCK,
        TOGGLE_FOLLOW,
        TOGGLE_MINIMIZE,
        NAVIGATE_URL,
        DELETE,
        DELETE_ALL,
        REQUEST_SYNC,
        SYNC_MEDIA,
        UPDATE_CUSTOMIZATION,
        VOICE_DEVICE_STATE
    }

    public static final Type<SpatialC2SPayload> TYPE = new Type<>(
        Identifier.fromNamespaceAndPath("spatialweb", "c2s_action")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SpatialC2SPayload> CODEC = CustomPacketPayload.codec(
        SpatialC2SPayload::write,
        SpatialC2SPayload::new
    );

    public SpatialC2SPayload(RegistryFriendlyByteBuf buf) {
        this(
            buf.readEnum(Action.class),
            buf.readBoolean() ? buf.readUUID() : null,
            buf.readUtf(),
            buf.readDouble(), buf.readDouble(), buf.readDouble(),
            buf.readFloat(), buf.readFloat(), buf.readFloat(),
            buf.readFloat(), buf.readFloat(),
            buf.readBoolean(),
            buf.readDouble(), buf.readDouble(), buf.readDouble()
        );
    }

    public void write(RegistryFriendlyByteBuf buf) {
        buf.writeEnum(action);
        buf.writeBoolean(screenId != null);
        if (screenId != null) {
            buf.writeUUID(screenId);
        }
        buf.writeUtf(strData != null ? strData : "");
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        buf.writeFloat(yaw);
        buf.writeFloat(pitch);
        buf.writeFloat(roll);
        buf.writeFloat(width);
        buf.writeFloat(height);
        buf.writeBoolean(flag);
        buf.writeDouble(ox);
        buf.writeDouble(oy);
        buf.writeDouble(oz);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
