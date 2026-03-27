package me.marzipan.quickcommando;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Maintains alias definitions in memory and coordinates file persistence.
 */
final class AliasService {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Pattern ALIAS_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,32}$");

    private final AliasConfigManager configManager;
    private final LinkedHashMap<String, AliasDefinition> orderedAliases = new LinkedHashMap<>();
    private final Map<String, AliasDefinition> aliasByKey = new HashMap<>();

    AliasService(AliasConfigManager configManager) {
        this.configManager = configManager;
    }

    synchronized int reloadFromDisk() {
        LinkedHashMap<String, String> raw = configManager.loadAliasMap();
        orderedAliases.clear();
        aliasByKey.clear();

        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String aliasName = entry.getKey();
            String command = entry.getValue();
            if (aliasName == null) {
                continue;
            }

            String trimmedName = aliasName.trim();
            if (!ALIAS_PATTERN.matcher(trimmedName).matches()) {
                LOGGER.warn("Skipping invalid alias key '{}'.", aliasName);
                continue;
            }

            String sanitizedCommand = sanitizeCommand(command);
            if (sanitizedCommand.isEmpty()) {
                LOGGER.warn("Skipping alias '{}' because its command is empty.", aliasName);
                continue;
            }

            putInternal(trimmedName, sanitizedCommand);
        }

        return orderedAliases.size();
    }

    synchronized AliasUpdateResult createOrUpdate(String aliasName, String rawCommand) {
        String trimmedName = aliasName.trim();
        if (!ALIAS_PATTERN.matcher(trimmedName).matches()) {
            throw new IllegalArgumentException("エイリアス名は英数字/ハイフン/アンダースコアで1〜32文字にしてください。");
        }

        String sanitizedCommand = sanitizeCommand(rawCommand);
        if (sanitizedCommand.isEmpty()) {
            throw new IllegalArgumentException("コマンド部分が空です。");
        }

        boolean replaced = aliasByKey.containsKey(trimmedName.toLowerCase(Locale.ROOT));
        putInternal(trimmedName, sanitizedCommand);
        persist();
        return new AliasUpdateResult(aliasByKey.get(trimmedName.toLowerCase(Locale.ROOT)), replaced);
    }

    synchronized AliasDefinition resolve(String input) {
        if (input == null) {
            return null;
        }

        return aliasByKey.get(input.trim().toLowerCase(Locale.ROOT));
    }

    synchronized List<String> aliasNames() {
        return new ArrayList<>(orderedAliases.keySet());
    }

    synchronized List<AliasDefinition> aliasDefinitions() {
        return new ArrayList<>(orderedAliases.values());
    }

    synchronized boolean delete(String aliasName) {
        if (aliasName == null) {
            return false;
        }

        String trimmed = aliasName.trim();
        if (trimmed.isEmpty()) {
            return false;
        }

        String normalized = trimmed.toLowerCase(Locale.ROOT);
        AliasDefinition removed = aliasByKey.remove(normalized);
        if (removed == null) {
            return false;
        }

        orderedAliases.remove(removed.displayName());
        persist();
        return true;
    }

    List<String> buildExecutionPlan(AliasDefinition definition, String additionalArgs) {
        List<String> plan = new ArrayList<>();
        if (definition == null) {
            return plan;
        }

        String trimmedArgs = additionalArgs == null ? "" : additionalArgs.trim();
        List<CommandInstruction> instructions = definition.instructions();
        if (instructions.isEmpty()) {
            String base = definition.definitionText();
            if (base != null && !base.isBlank()) {
                instructions = List.of(new CommandInstruction(base.trim(), 1));
            }
        }

        for (int i = 0; i < instructions.size(); i++) {
            CommandInstruction instruction = instructions.get(i);
            String baseCommand = instruction.command();
            if (baseCommand == null || baseCommand.isBlank()) {
                continue;
            }

            String finalCommand = baseCommand;
            if (i == 0 && !trimmedArgs.isEmpty()) {
                finalCommand = baseCommand + " " + trimmedArgs;
            }

            int repeat = Math.max(1, instruction.repeat());
            for (int r = 0; r < repeat; r++) {
                plan.add(finalCommand);
            }
        }
        return plan;
    }

    private void putInternal(String aliasName, String command) {
        String normalized = aliasName.toLowerCase(Locale.ROOT);
        List<CommandInstruction> instructions = parseInstructions(command);
        AliasDefinition definition = new AliasDefinition(aliasName, command, instructions);

        AliasDefinition previous = aliasByKey.put(normalized, definition);
        if (previous != null) {
            orderedAliases.remove(previous.displayName());
        }

        orderedAliases.put(aliasName, definition);
    }

    private void persist() {
        LinkedHashMap<String, String> toSave = new LinkedHashMap<>();
        for (AliasDefinition definition : orderedAliases.values()) {
            toSave.put(definition.displayName(), definition.definitionText());
        }
        configManager.saveAliasMap(toSave);
    }

    private static String sanitizeCommand(String raw) {
        if (raw == null) {
            return "";
        }

        return raw.trim();
    }

    private List<CommandInstruction> parseInstructions(String definition) {
        List<CommandInstruction> instructions = new ArrayList<>();
        if (definition == null || definition.isBlank()) {
            return instructions;
        }

        String[] parts = definition.split("&&");
        for (String rawPart : parts) {
            String part = rawPart.trim();
            if (part.isEmpty()) {
                continue;
            }

            int repeat = 1;
            if (part.startsWith("[") && part.contains("]")) {
                int closing = part.indexOf(']');
                if (closing > 1) {
                    String number = part.substring(1, closing).trim();
                    try {
                        repeat = Math.max(1, Integer.parseInt(number));
                        part = part.substring(closing + 1).trim();
                    } catch (NumberFormatException ignored) {
                        // ignore malformed repeat indicator
                    }
                }
            }

            if (!part.isEmpty()) {
                instructions.add(new CommandInstruction(part, repeat));
            }
        }

        if (instructions.isEmpty()) {
            instructions.add(new CommandInstruction(definition.trim(), 1));
        }
        return instructions;
    }

    record AliasUpdateResult(AliasDefinition definition, boolean replaced) {}
}
