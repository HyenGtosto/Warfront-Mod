package com.warfront.region;

import net.minecraft.network.chat.Component;

/**
 * Faction-agnostic hierarchical fortification tier for a strategic region.
 * Never holds faction-specific structural names; display labels for individual
 * factions belong exclusively to the map UI layer.
 */
public enum BaseTier {
    BASE_TIER_0(0, "base_tier_0"),
    BASE_TIER_1(1, "base_tier_1"),
    BASE_TIER_2(2, "base_tier_2"),
    BASE_TIER_3(3, "base_tier_3");

    private final int id;
    private final String tierName;

    BaseTier(int id, String tierName) {
        this.id = id;
        this.tierName = tierName;
    }

    public int id() {
        return id;
    }

    public String tierName() {
        return tierName;
    }

    public boolean isBase() {
        return this != BASE_TIER_0;
    }

    public static BaseTier byId(int id) {
        for (BaseTier tier : values()) {
            if (tier.id == id) {
                return tier;
            }
        }
        return BASE_TIER_0;
    }

    public static BaseTier byName(String name) {
        if (name == null) {
            return BASE_TIER_0;
        }
        for (BaseTier tier : values()) {
            if (tier.tierName.equalsIgnoreCase(name) || tier.name().equalsIgnoreCase(name)) {
                return tier;
            }
        }
        return BASE_TIER_0;
    }

    /**
     * Tier-neutral label for server logs, commands, and non-map diagnostics.
     */
    public Component neutralLabel() {
        return Component.translatable("base_tier.warfront." + tierName);
    }
}
