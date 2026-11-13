package com.example.spatialweb.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public record SpatialS2CPayload(
    Action action,
    boolean isOp,
    String message,
    UUID targetScreenId,
    SpatialScreenData screenData,
    List<SpatialScreenData> allScreens
) implements CustomPacketPayload {

    public enum Action {
        SYNC_ALL,
        SCREEN_CREATED,
        UPDATE_TRANSFORM,
        UPDATE_LOCK,
        UPDATE_FOLLOW,
        UPDATE_MINIMIZE,
        NAVIGATE_URL,
        SCREEN_DELETED,
        ACTION_MESSAGE,
        SYNC_MEDIA,
        UPDATE_CUSTOMIZATION,
        VOICE_RELAY_OPUS
    }

    public static final Type<SpatialS2CPayload> TYPE = new Type<>(
        Identifier.fromNamespaceAndPath("spatialweb", "s2c_action")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SpatialS2CPayload> CODEC = CustomPacketPayload.codec(
        SpatialS2CPayload::write,
        SpatialS2CPayload::new
    );

    public SpatialS2CPayload(RegistryFriendlyByteBuf buf) {
        this(
            buf.readEnum(Action.class),
            buf.readBoolean(),
            buf.readUtf(),
            buf.readBoolean() ? buf.readUUID() : null,
            buf.readBoolean() ? SpatialScreenData.read(buf) : null,
            readScreensList(buf)
        );
    }

    private static List<SpatialScreenData> readScreensList(RegistryFriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<SpatialScreenData> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(SpatialScreenData.read(buf));
        }
        return list;
    }

    public void write(RegistryFriendlyByteBuf buf) {
        buf.writeEnum(action);
        buf.writeBoolean(isOp);
        buf.writeUtf(message != null ? message : "");
        buf.writeBoolean(targetScreenId != null);
        if (targetScreenId != null) {
            buf.writeUUID(targetScreenId);
        }
        buf.writeBoolean(screenData != null);
        if (screenData != null) {
            screenData.write(buf);
        }
        if (allScreens != null) {
            buf.writeVarInt(allScreens.size());
            for (SpatialScreenData s : allScreens) {
                s.write(buf);
            }
        } else {
            buf.writeVarInt(0);
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
