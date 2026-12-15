package com.example.spatialweb.server;

import com.example.spatialweb.network.SpatialScreenData;
import com.google.gson.JsonObject;

import java.util.UUID;

public class ServerSpatialScreen {
    public final UUID id;
    public String dimension;
    public UUID ownerUuid;
    public String ownerName;
    public String url;
    public double x, y, z;
    public float yaw, pitch, roll;
    public float width, height;
    public boolean isLocked;
    public boolean isFollowing;
    public UUID followingPlayerUuid;
    public double followOffsetX, followOffsetY, followOffsetZ;
    public boolean isMinimized;
    public boolean isMediaPaused = false;
    public double lastMediaTime = 0.0;
    public long lastMediaActionMs = 0L;
    public boolean borderEnabled = false;
    public int borderColor = 0xFFFFFF;
    public float borderOpacity = 0.92f;
    public float borderThickness = 0.015f;
    public int highlightColor = 0xFFFFFF;
    public int chromeColor = 0xFFFFFF;
    public volatile int camResOrdinal = 1;
    public volatile int camFpsOrdinal = 1;

    public transient volatile boolean voiceMicNearby = false;
    public transient volatile float voiceAudioMaxDist = 24.0f;
    public transient volatile boolean voiceCamEnabled = false;
    public transient volatile int voiceCamChunks = 6;
    public transient volatile UUID voiceSubscriberUuid = null;

    public transient volatile UUID activeCallId = null;
    public transient volatile boolean callCamEnabled = true;
    public transient volatile boolean callMicEnabled = true;
    public transient volatile UUID cameraHostUuid = null;

    public ServerSpatialScreen(
        UUID id,
        String dimension,
        UUID ownerUuid,
        String ownerName,
        String url,
        double x, double y, double z,
        float yaw, float pitch, float roll,
        float width, float height,
        boolean isLocked
    ) {
        this.id = id;
        this.dimension = dimension;
        this.ownerUuid = ownerUuid;
        this.ownerName = ownerName;
        this.url = url;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        this.roll = roll;
        this.width = width;
        this.height = height;
        this.isLocked = isLocked;
        this.isFollowing = false;
        this.followingPlayerUuid = null;
        this.followOffsetX = 0.0;
        this.followOffsetY = 0.0;
        this.followOffsetZ = 0.0;
        this.isMinimized = false;
    }

    public SpatialScreenData toData() {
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

    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("id", id.toString());
        json.addProperty("dimension", dimension);
        json.addProperty("ownerUuid", ownerUuid.toString());
        json.addProperty("ownerName", ownerName);
        json.addProperty("url", url);
        json.addProperty("x", x);
        json.addProperty("y", y);
        json.addProperty("z", z);
        json.addProperty("yaw", yaw);
        json.addProperty("pitch", pitch);
        json.addProperty("roll", roll);
        json.addProperty("width", width);
        json.addProperty("height", height);
        json.addProperty("isLocked", isLocked);
        json.addProperty("isFollowing", isFollowing);
        if (followingPlayerUuid != null) {
            json.addProperty("followingPlayerUuid", followingPlayerUuid.toString());
        }
        json.addProperty("followOffsetX", followOffsetX);
        json.addProperty("followOffsetY", followOffsetY);
        json.addProperty("followOffsetZ", followOffsetZ);
        json.addProperty("isMinimized", isMinimized);
        json.addProperty("isMediaPaused", isMediaPaused);
        json.addProperty("lastMediaTime", lastMediaTime);
        json.addProperty("borderEnabled", borderEnabled);
        json.addProperty("borderColor", borderColor);
        json.addProperty("borderOpacity", borderOpacity);
        json.addProperty("borderThickness", borderThickness);
        json.addProperty("highlightColor", highlightColor);
        json.addProperty("chromeColor", chromeColor);
        json.addProperty("camResOrdinal", camResOrdinal);
        json.addProperty("camFpsOrdinal", camFpsOrdinal);
        return json;
    }

    public static ServerSpatialScreen fromJson(JsonObject json) {
        try {
            UUID id = UUID.fromString(json.get("id").getAsString());
            String dim = json.has("dimension") ? json.get("dimension").getAsString() : "minecraft:overworld";
            UUID ownerUuid = UUID.fromString(json.get("ownerUuid").getAsString());
            String ownerName = json.has("ownerName") ? json.get("ownerName").getAsString() : "Player";
            String url = json.has("url") ? json.get("url").getAsString() : "https://www.google.com";
            double x = json.get("x").getAsDouble();
            double y = json.get("y").getAsDouble();
            double z = json.get("z").getAsDouble();
            float yaw = json.has("yaw") ? json.get("yaw").getAsFloat() : 0.0f;
            float pitch = json.has("pitch") ? json.get("pitch").getAsFloat() : 0.0f;
            float roll = json.has("roll") ? json.get("roll").getAsFloat() : 0.0f;
            float width = json.has("width") ? json.get("width").getAsFloat() : 2.4f;
            float height = json.has("height") ? json.get("height").getAsFloat() : 1.35f;
            boolean isLocked = json.has("isLocked") && json.get("isLocked").getAsBoolean();

            ServerSpatialScreen screen = new ServerSpatialScreen(
                id, dim, ownerUuid, ownerName, url,
                x, y, z, yaw, pitch, roll, width, height, isLocked
            );

            if (json.has("isFollowing")) {
                screen.isFollowing = json.get("isFollowing").getAsBoolean();
            }
            if (json.has("followingPlayerUuid")) {
                screen.followingPlayerUuid = UUID.fromString(json.get("followingPlayerUuid").getAsString());
            }
            if (json.has("followOffsetX")) screen.followOffsetX = json.get("followOffsetX").getAsDouble();
            if (json.has("followOffsetY")) screen.followOffsetY = json.get("followOffsetY").getAsDouble();
            if (json.has("followOffsetZ")) screen.followOffsetZ = json.get("followOffsetZ").getAsDouble();
            if (json.has("isMinimized")) screen.isMinimized = json.get("isMinimized").getAsBoolean();
            if (json.has("isMediaPaused")) screen.isMediaPaused = json.get("isMediaPaused").getAsBoolean();
            if (json.has("lastMediaTime")) screen.lastMediaTime = json.get("lastMediaTime").getAsDouble();
            if (json.has("borderEnabled")) screen.borderEnabled = json.get("borderEnabled").getAsBoolean();
            if (json.has("borderColor")) screen.borderColor = json.get("borderColor").getAsInt();
            if (json.has("borderOpacity")) screen.borderOpacity = json.get("borderOpacity").getAsFloat();
            if (json.has("borderThickness")) screen.borderThickness = json.get("borderThickness").getAsFloat();
            if (json.has("highlightColor")) screen.highlightColor = json.get("highlightColor").getAsInt();
            if (json.has("chromeColor")) screen.chromeColor = json.get("chromeColor").getAsInt();
            if (json.has("camResOrdinal")) screen.camResOrdinal = Math.clamp(json.get("camResOrdinal").getAsInt(), 0, 2);
            if (json.has("camFpsOrdinal")) screen.camFpsOrdinal = Math.clamp(json.get("camFpsOrdinal").getAsInt(), 0, 2);

            return screen;
        } catch (Throwable t) {
            t.printStackTrace();
            return null;
        }
    }
}
