package com.warfront.client.map;

import com.warfront.region.BaseTier;
import com.warfront.region.Faction;
import net.minecraft.network.chat.Component;

/**
 * Resolves faction-flavored display names for base tiers strictly for the map information screen.
 */
public final class MapBaseDisplayNames {

    private MapBaseDisplayNames() {
    }

    public static Component getDisplayName(Faction faction, BaseTier tier) {
        if (tier == null || tier == BaseTier.BASE_TIER_0) {
            return Component.translatable("base_tier.warfront.base_tier_0");
        }
        if (faction == null) {
            return tier.neutralLabel();
        }

        return switch (faction) {
            case PILLAGER_CONQUERORS -> switch (tier) {
                case BASE_TIER_1 -> Component.translatable("screen.warfront.map.base.pillager.base_tier_1");
                case BASE_TIER_2 -> Component.translatable("screen.warfront.map.base.pillager.base_tier_2");
                case BASE_TIER_3 -> Component.translatable("screen.warfront.map.base.pillager.base_tier_3");
                default -> tier.neutralLabel();
            };
            case UNDEAD_HORDE -> switch (tier) {
                case BASE_TIER_1 -> Component.translatable("screen.warfront.map.base.zombie.base_tier_1");
                case BASE_TIER_2 -> Component.translatable("screen.warfront.map.base.zombie.base_tier_2");
                case BASE_TIER_3 -> Component.translatable("screen.warfront.map.base.zombie.base_tier_3");
                default -> tier.neutralLabel();
            };
            default -> switch (tier) {
                case BASE_TIER_1 -> Component.translatable("screen.warfront.map.base.humanity.base_tier_1");
                case BASE_TIER_2 -> Component.translatable("screen.warfront.map.base.humanity.base_tier_2");
                case BASE_TIER_3 -> Component.translatable("screen.warfront.map.base.humanity.base_tier_3");
                default -> tier.neutralLabel();
            };
        };
    }
}
