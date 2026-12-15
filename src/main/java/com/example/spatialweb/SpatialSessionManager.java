package com.example.spatialweb;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class SpatialSessionManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final File SESSIONS_DIR = new File(
        FabricLoader.getInstance().getConfigDir().toFile(),
        "spatialweb/worlds"
    );

    private static String activeSessionKey = null;
    private static boolean sessionLoaded = false;
    private static int pendingLoadTicks = -1;
    private static boolean isDirty = false;
    private static int autoSaveTickCounter = 0;

    public static class SavedScreenData {
        public double x;
        public double y;
        public double z;
        public float yaw;
        public float pitch;
        public float roll;
        public float width;
        public float height;
        public String url;
        public String dimension;
        public boolean isMinimized;
        public boolean isFollowingPlayer;
        public double followOffsetX;
        public double followOffsetY;
        public double followOffsetZ;
        public boolean gridSnapEnabled;
        public float gridSubdivisions;
        public boolean borderEnabled;
        public int borderColor;
        public float borderOpacity;
        public float borderThickness;
        public int highlightColor;
        public int chromeColor;
        public float screenVolume;
        public float audioMaxDistance;
        public String browserResMode;
        public Boolean autoResolutionEnabled;
        public int customBrowserWidth;
        public int customBrowserHeight;
        public int camResOrdinal = -1;
        public int camFpsOrdinal = -1;
    }

    public static class WorldSessionData {
        public String sessionKey;
        public long lastSavedEpochMs;
        public List<SavedScreenData> screens = new ArrayList<>();
    }

    private SpatialSessionManager() {}

    public static void markDirty() {
        isDirty = true;
    }

    public static void onJoin(Minecraft client) {
        pendingLoadTicks = 8;
        sessionLoaded = false;
    }

    public static void onDisconnect(Minecraft client) {
        saveSession(client);
        SpatialManager.closeAllInstantly();
        activeSessionKey = null;
        sessionLoaded = false;
        pendingLoadTicks = -1;
        isDirty = false;
    }

    public static void onClientStopping(Minecraft client) {
        saveSession(client);
        SpatialManager.closeAllInstantly();
    }

    public static void tick(Minecraft client) {
        if (client.level == null || client.player == null) {
            return;
        }

        if (pendingLoadTicks > 0) {
            pendingLoadTicks--;
            if (pendingLoadTicks == 0) {
                pendingLoadTicks = -1;
                loadSession(client);
            }
            return;
        }

        // Fallback: If in a level but no session is active yet
        if (!sessionLoaded && activeSessionKey == null) {
            pendingLoadTicks = 4;
            return;
        }

        // Periodic auto-save every 100 ticks (5 seconds) if dirty
        autoSaveTickCounter++;
        if (autoSaveTickCounter >= 100) {
            autoSaveTickCounter = 0;
            if (isDirty) {
                saveSession(client);
            }
        }
    }

    public static String getWorldOrServerKey(Minecraft client) {
        if (client == null) return "unknown";
        try {
            if (client.hasSingleplayerServer() && client.getSingleplayerServer() != null) {
                var integrated = client.getSingleplayerServer();
                String levelId = null;
                try {
                    var rootPath = integrated.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
                    if (rootPath != null && rootPath.getFileName() != null) {
                        levelId = rootPath.getFileName().toString();
                    }
                } catch (Throwable ignored) {}
                if (levelId == null || levelId.isBlank()) {
                    try {
                        levelId = integrated.getWorldData().getLevelName();
                    } catch (Throwable ignored) {}
                }
                if (levelId != null && !levelId.isBlank()) {
                    return "sp_" + sanitizeKey(levelId);
                }
                return "sp_singleplayer";
            }

            var serverData = client.getCurrentServer();
            if (serverData == null && client.getConnection() != null) {
                serverData = client.getConnection().getServerData();
            }
            if (serverData != null) {
                if (serverData.ip != null && !serverData.ip.isBlank()) {
                    return "mp_" + sanitizeKey(serverData.ip);
                }
                if (serverData.name != null && !serverData.name.isBlank()) {
                    return "mp_" + sanitizeKey(serverData.name);
                }
            }

            if (client.getConnection() != null && client.getConnection().getConnection() != null) {
                var addr = client.getConnection().getConnection().getRemoteAddress();
                if (addr != null) {
                    return "lan_" + sanitizeKey(addr.toString());
                }
            }
        } catch (Throwable t) {
            System.err.println("[SpatialWeb] Error resolving world/server key: " + t.getMessage());
        }
        return "default";
    }

    private static String sanitizeKey(String raw) {
        if (raw == null) return "world";
        String s = raw.replaceAll("[^a-zA-Z0-9._-]", "_").toLowerCase(Locale.ROOT);
        return s.isEmpty() ? "world" : s;
    }

    public static synchronized void loadSession(Minecraft client) {
        String key = getWorldOrServerKey(client);
        if ("unknown".equals(key)) return;

        if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
            activeSessionKey = key;
            sessionLoaded = true;
            isDirty = false;
            return;
        }

        // If switching worlds, close previous screens cleanly
        if (activeSessionKey != null && !activeSessionKey.equals(key)) {
            saveSession(client);
            SpatialManager.closeAllInstantly();
        }

        activeSessionKey = key;
        sessionLoaded = true;
        isDirty = false;

        if (!SESSIONS_DIR.exists()) {
            SESSIONS_DIR.mkdirs();
            return;
        }

        File file = new File(SESSIONS_DIR, key + ".json");
        if (!file.exists() || file.length() == 0) {
            System.out.println("[SpatialWeb] No saved session found for: " + key);
            return;
        }

        try (FileReader reader = new FileReader(file)) {
            WorldSessionData session = GSON.fromJson(reader, WorldSessionData.class);
            if (session == null || session.screens == null || session.screens.isEmpty()) {
                return;
            }

            SpatialManager.closeAllInstantly();

            int restoredCount = 0;
            for (SavedScreenData d : session.screens) {
                if (d.url == null || d.url.isBlank()) continue;

                SpatialScreen screen = new SpatialScreen(
                    new Vec3(d.x, d.y, d.z),
                    d.yaw,
                    d.pitch,
                    d.roll,
                    d.width,
                    d.height,
                    d.url,
                    d.dimension
                );

                screen.isMinimized = d.isMinimized;
                if (d.isMinimized) {
                    screen.minimizeProgress = 1.0f;
                    screen.minimizeBarPopupProgress = 1.0f;
                }

                screen.isFollowingPlayer = d.isFollowingPlayer;
                if (d.isFollowingPlayer) {
                    screen.followOffset = new Vec3(d.followOffsetX, d.followOffsetY, d.followOffsetZ);
                }

                screen.gridSnapEnabled = d.gridSnapEnabled;
                screen.gridSubdivisions = d.gridSubdivisions > 0 ? d.gridSubdivisions : 1.0f;
                screen.borderEnabled = d.borderEnabled;
                screen.borderColor = d.borderColor != 0 ? d.borderColor : 0xFFFFFF;
                screen.borderOpacity = d.borderOpacity > 0 ? d.borderOpacity : 0.92f;
                screen.borderThickness = d.borderThickness > 0 ? d.borderThickness : 0.015f;
                screen.highlightColor = d.highlightColor != 0 ? d.highlightColor : 0xFFFFFF;
                screen.chromeColor = d.chromeColor != 0 ? d.chromeColor : 0xFFFFFF;
                if (d.screenVolume > 0.0f) screen.screenVolume = d.screenVolume;
                if (d.audioMaxDistance > 0.0f) screen.audioMaxDistance = d.audioMaxDistance;
                if (d.browserResMode != null && !d.browserResMode.isBlank()) {
                    screen.browserResMode = SpatialScreen.BrowserResolutionMode.fromName(d.browserResMode);
                    screen.autoResolutionEnabled = d.autoResolutionEnabled != null
                        ? (d.autoResolutionEnabled && screen.browserResMode != SpatialScreen.BrowserResolutionMode.CUSTOM)
                        : (screen.browserResMode != SpatialScreen.BrowserResolutionMode.CUSTOM);
                    if (d.customBrowserWidth > 0) {
                        screen.customBrowserWidth = Math.clamp(d.customBrowserWidth, SpatialScreen.MIN_BROWSER_WIDTH, SpatialScreen.MAX_BROWSER_WIDTH);
                    }
                    if (d.customBrowserHeight > 0) {
                        screen.customBrowserHeight = Math.clamp(d.customBrowserHeight, SpatialScreen.MIN_BROWSER_HEIGHT, SpatialScreen.MAX_BROWSER_HEIGHT);
                    }
                    screen.syncBrowserSizeThrottled(true);
                } else if (d.autoResolutionEnabled != null) {
                    screen.autoResolutionEnabled = d.autoResolutionEnabled && screen.browserResMode != SpatialScreen.BrowserResolutionMode.CUSTOM;
                }
                if (d.camResOrdinal >= 0) {
                    screen.camResolution = SpatialScreen.CamResolution.fromOrdinal(d.camResOrdinal);
                }
                if (d.camFpsOrdinal >= 0) {
                    screen.camFps = SpatialScreen.CamFps.fromOrdinal(d.camFpsOrdinal);
                }

                SpatialManager.SCREENS.add(screen);
                restoredCount++;
            }

            System.out.println("[SpatialWeb] Successfully restored " + restoredCount + " tabs for " + key);
            if (client.player != null && restoredCount > 0) {
                client.player.sendOverlayMessage(
                    Component.literal("§9[SpatialWeb] §fRestored §e" + restoredCount + " §fsaved tab" + (restoredCount > 1 ? "s" : ""))
                );
            }
        } catch (Throwable t) {
            System.err.println("[SpatialWeb] Failed to load session for " + key + ": " + t.getMessage());
            t.printStackTrace();
        }
    }

    public static synchronized void saveSession(Minecraft client) {
        if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
            isDirty = false;
            return;
        }

        String key = activeSessionKey;
        if (key == null || "unknown".equals(key)) {
            key = getWorldOrServerKey(client);
        }
        if (key == null || "unknown".equals(key)) return;

        if (!SESSIONS_DIR.exists()) {
            SESSIONS_DIR.mkdirs();
        }

        File file = new File(SESSIONS_DIR, key + ".json");

        WorldSessionData session = new WorldSessionData();
        session.sessionKey = key;
        session.lastSavedEpochMs = System.currentTimeMillis();

        for (SpatialScreen s : SpatialManager.SCREENS) {
            if (s.isClosing || s.isFullyClosed()) continue;

            SavedScreenData d = new SavedScreenData();
            d.x = s.position.x;
            d.y = s.position.y;
            d.z = s.position.z;
            d.yaw = s.yawDeg;
            d.pitch = s.pitchDeg;
            d.roll = s.rollDeg;
            d.width = s.width;
            d.height = s.height;
            d.url = s.getCurrentUrl();
            d.dimension = s.dimension;
            d.isMinimized = s.isMinimized;
            d.isFollowingPlayer = s.isFollowingPlayer;
            if (s.followOffset != null) {
                d.followOffsetX = s.followOffset.x;
                d.followOffsetY = s.followOffset.y;
                d.followOffsetZ = s.followOffset.z;
            } else if (client != null && client.player != null && s.isFollowingPlayer) {
                Vec3 off = s.position.subtract(client.player.position());
                d.followOffsetX = off.x;
                d.followOffsetY = off.y;
                d.followOffsetZ = off.z;
            }
            d.gridSnapEnabled = s.gridSnapEnabled;
            d.gridSubdivisions = s.gridSubdivisions;
            d.borderEnabled = s.borderEnabled;
            d.borderColor = s.borderColor;
            d.borderOpacity = s.borderOpacity;
            d.borderThickness = s.borderThickness;
            d.highlightColor = s.highlightColor;
            d.chromeColor = s.chromeColor;
            d.screenVolume = s.screenVolume;
            d.audioMaxDistance = s.audioMaxDistance;
            d.browserResMode = s.browserResMode != null ? s.browserResMode.name() : SpatialScreen.BrowserResolutionMode.MEDIUM.name();
            d.autoResolutionEnabled = s.autoResolutionEnabled;
            d.customBrowserWidth = s.customBrowserWidth;
            d.customBrowserHeight = s.customBrowserHeight;
            d.camResOrdinal = s.camResolution != null ? s.camResolution.ordinal() : 1;
            d.camFpsOrdinal = s.camFps != null ? s.camFps.ordinal() : 1;

            session.screens.add(d);
        }

        try (FileWriter writer = new FileWriter(file)) {
            GSON.toJson(session, writer);
            isDirty = false;
        } catch (Throwable t) {
            System.err.println("[SpatialWeb] Failed to save session for " + key + ": " + t.getMessage());
            t.printStackTrace();
        }
    }
}
