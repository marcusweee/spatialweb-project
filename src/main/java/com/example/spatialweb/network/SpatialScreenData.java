package com.example.spatialweb.network;

import net.minecraft.network.FriendlyByteBuf;
import java.util.UUID;

public record SpatialScreenData(
    UUID id,
    String dimension,
    UUID ownerUuid,
    String ownerName,
    String url,
    double x, double y, double z,
    float yaw, float pitch, float roll,
    float width, float height,
    boolean isLocked,
    boolean isFollowing,
    UUID followingPlayerUuid,
    double followOffsetX, double followOffsetY, double followOffsetZ,
    boolean isMinimized,
    boolean borderEnabled,
    int borderColor,
    float borderOpacity,
    float borderThickness,
    int highlightColor,
    int chromeColor
) {
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(id);
        buf.writeUtf(dimension != null ? dimension : "minecraft:overworld");
        buf.writeUUID(ownerUuid);
        buf.writeUtf(ownerName != null ? ownerName : "Player");
        buf.writeUtf(url != null ? url : "https://www.google.com");
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        buf.writeFloat(yaw);
        buf.writeFloat(pitch);
        buf.writeFloat(roll);
        buf.writeFloat(width);
        buf.writeFloat(height);
        buf.writeBoolean(isLocked);
        buf.writeBoolean(isFollowing);
        buf.writeBoolean(followingPlayerUuid != null);
        if (followingPlayerUuid != null) {
            buf.writeUUID(followingPlayerUuid);
        }
        buf.writeDouble(followOffsetX);
        buf.writeDouble(followOffsetY);
        buf.writeDouble(followOffsetZ);
        buf.writeBoolean(isMinimized);
        buf.writeBoolean(borderEnabled);
        buf.writeInt(borderColor);
        buf.writeFloat(borderOpacity);
        buf.writeFloat(borderThickness);
        buf.writeInt(highlightColor);
        buf.writeInt(chromeColor);
    }

    public static SpatialScreenData read(FriendlyByteBuf buf) {
        UUID id = buf.readUUID();
        String dimension = buf.readUtf();
        UUID ownerUuid = buf.readUUID();
        String ownerName = buf.readUtf();
        String url = buf.readUtf();
        double x = buf.readDouble();
        double y = buf.readDouble();
        double z = buf.readDouble();
        float yaw = buf.readFloat();
        float pitch = buf.readFloat();
        float roll = buf.readFloat();
        float width = buf.readFloat();
        float height = buf.readFloat();
        boolean isLocked = buf.readBoolean();
        boolean isFollowing = buf.readBoolean();
        UUID followingPlayerUuid = buf.readBoolean() ? buf.readUUID() : null;
        double followOffsetX = buf.readDouble();
        double followOffsetY = buf.readDouble();
        double followOffsetZ = buf.readDouble();
        boolean isMinimized = buf.readBoolean();
        boolean borderEnabled = buf.readBoolean();
        int borderColor = buf.readInt();
        float borderOpacity = buf.readFloat();
        float borderThickness = buf.readFloat();
        int highlightColor = buf.readInt();
        int chromeColor = buf.readInt();

        return new SpatialScreenData(
            id, dimension, ownerUuid, ownerName, url,
            x, y, z, yaw, pitch, roll, width, height,
            isLocked, isFollowing, followingPlayerUuid,
            followOffsetX, followOffsetY, followOffsetZ,
            isMinimized,
            borderEnabled, borderColor, borderOpacity, borderThickness,
            highlightColor, chromeColor
        );
    }
}
