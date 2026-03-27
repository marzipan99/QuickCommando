package me.marzipan.quickcommando;

/**
 * Represents a single command step with an optional repeat count.
 */
public record CommandInstruction(String command, int repeat) {}
