package me.marzipan.quickcommando;

import java.util.List;

/**
 * Immutable alias entry storing the display name, raw definition text, and parsed instructions.
 */
public record AliasDefinition(String displayName, String definitionText, List<CommandInstruction> instructions) {}
