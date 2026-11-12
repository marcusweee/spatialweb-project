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

    public int spawnKey = 73; // 'I'
    public int deleteKey = 85; // 'U'
    public int deleteAllKey = 52; // '\'' (apostrophe)

    public static SpatialConfig INSTANCE = new SpatialConfig();

    public static void load() {
        if (CONFIG_FILE.exists()) {
            try (FileReader reader = new FileReader(CONFIG_FILE)) {
                SpatialConfig loaded = GSON.fromJson(reader, SpatialConfig.class);
                if (loaded != null) {
                    INSTANCE = loaded;
                    if (INSTANCE.deleteAllKey == 0) {
                        INSTANCE.deleteAllKey = 52;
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
