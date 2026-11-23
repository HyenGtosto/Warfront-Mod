package com.warfront.region;

import java.util.Locale;
import java.util.Optional;
import net.minecraft.network.chat.Component;

/**
 * Independent Warfront strategic difficulty levels, decoupled from Minecraft's vanilla difficulty.
 * Each level supplies an integer modifier ({@code -1}, {@code 0}, {@code +1}) consumed by
 * {@link WarfrontDifficultyHelper} to scale war timers, AI siege limits/cooldowns, and squad sizes.
 */
public enum WarfrontDifficulty {
    RELAXED(0, "relaxed", -1),
    NORMAL(1, "normal", 0),
    AGGRESSIVE(2, "aggressive", 1);

    private final int id;
    private final String commandName;
    private final int modifier;

    WarfrontDifficulty(int id, String commandName, int modifier) {
        this.id = id;
        this.commandName = commandName;
        this.modifier = modifier;
    }

    public int id() {
        return id;
    }

    public String commandName() {
        return commandName;
    }

    public int modifier() {
        return modifier;
    }

    public Component displayName() {
        return Component.translatable("difficulty.warfront." + commandName);
    }

    public static WarfrontDifficulty byId(int id) {
        for (WarfrontDifficulty difficulty : values()) {
            if (difficulty.id == id) {
                return difficulty;
            }
        }
        return NORMAL;
    }

    public static Optional<WarfrontDifficulty> byCommandName(String commandName) {
        if (commandName == null) {
            return Optional.empty();
        }
        String normalized = commandName.toLowerCase(Locale.ROOT);
        for (WarfrontDifficulty difficulty : values()) {
            if (difficulty.commandName.equals(normalized)) {
                return Optional.of(difficulty);
            }
        }
        return Optional.empty();
    }
}
