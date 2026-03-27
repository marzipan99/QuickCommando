package me.marzipan.quickcommando;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Handles reading and writing the JSON configuration that stores alias definitions.
 */
final class AliasConfigManager {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String CONFIG_NAME = "quickcommando_aliases.json";

    private final Path configPath;

    AliasConfigManager() {
        this.configPath = FabricLoader.getInstance().getConfigDir().resolve(CONFIG_NAME);
    }

    LinkedHashMap<String, String> loadAliasMap() {
        ensureConfigExists();
        try (BufferedReader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            AliasFile data = GSON.fromJson(reader, AliasFile.class);
            LinkedHashMap<String, String> map = new LinkedHashMap<>();
            if (data != null && data.aliases != null) {
                map.putAll(data.aliases);
            }
            return map;
        } catch (IOException ex) {
            LOGGER.error("Failed to read alias config at {}", configPath, ex);
            return new LinkedHashMap<>();
        }
    }

    void saveAliasMap(Map<String, String> aliases) {
        AliasFile file = new AliasFile();
        file.aliases.putAll(aliases);
        writeConfig(file);
    }

    private void ensureConfigExists() {
        if (Files.exists(configPath)) {
            return;
        }

        try {
            Files.createDirectories(configPath.getParent());
        } catch (IOException ex) {
            LOGGER.error("Failed to create config directory {}", configPath.getParent(), ex);
            return;
        }

        AliasFile defaults = new AliasFile();
        defaults.aliases.put("day", "time set 6000");
        defaults.aliases.put("night", "time set 18000");
        writeConfig(defaults);
    }

    private void writeConfig(AliasFile data) {
        try (BufferedWriter writer = Files.newBufferedWriter(configPath, StandardCharsets.UTF_8)) {
            GSON.toJson(data, writer);
        } catch (IOException ex) {
            LOGGER.error("Failed to write alias config to {}", configPath, ex);
        }
    }

    private static final class AliasFile {
        private final LinkedHashMap<String, String> aliases = new LinkedHashMap<>();
    }
}
