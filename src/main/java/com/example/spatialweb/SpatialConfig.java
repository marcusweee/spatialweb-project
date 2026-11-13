package com.example.spatialweb;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;

public class SpatialConfig {
    private static final File CONFIG_FILE = new File(FabricLoader.getInstance().getConfigDir().toFile(), "spatialweb.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public int spawnKey = 46; // '.' (GLFW_KEY_PERIOD)
    public int deleteKey = 44; // ',' (GLFW_KEY_COMMA)
    public int deleteAllKey = 39; // '\'' (GLFW_KEY_APOSTROPHE)
    public int pauseFollowKey = 342; // Left Alt (GLFW_KEY_LEFT_ALT)

    public static SpatialConfig INSTANCE = new SpatialConfig();

    public static void load() {
        if (CONFIG_FILE.exists()) {
            try (FileReader reader = new FileReader(CONFIG_FILE)) {
                SpatialConfig loaded = GSON.fromJson(reader, SpatialConfig.class);
                if (loaded != null) {
                    INSTANCE = loaded;
                    if (INSTANCE.spawnKey == 0 || INSTANCE.spawnKey == 73) {
                        INSTANCE.spawnKey = 46;
                    }
                    if (INSTANCE.deleteKey == 0 || INSTANCE.deleteKey == 85) {
                        INSTANCE.deleteKey = 44;
                    }
                    if (INSTANCE.deleteAllKey == 0 || INSTANCE.deleteAllKey == 52) {
                        INSTANCE.deleteAllKey = 39;
                    }
                    if (INSTANCE.pauseFollowKey == 0) {
                        INSTANCE.pauseFollowKey = 342;
                    }
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        save();
    }

    public static void save() {
        try (FileWriter writer = new FileWriter(CONFIG_FILE)) {
            GSON.toJson(INSTANCE, writer);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
