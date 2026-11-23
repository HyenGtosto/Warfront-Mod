package com.warfront.region.base.garrison;

import com.warfront.region.BaseTier;
import com.warfront.region.Faction;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/**
 * Registry mapping (Faction, BaseTier) pairs to their modular BaseGarrisonDefinition.
 * Highly extensible for future Headquarters and Mega Base garrisons.
 */
public final class BaseGarrisonRegistry {

    private static final Map<Key, BaseGarrisonDefinition> DEFINITIONS = new HashMap<>();

    static {
        register(Faction.PILLAGER_CONQUERORS, BaseTier.BASE_TIER_1, OutpostGarrisonDefinition.INSTANCE);
        register(Faction.UNDEAD_HORDE, BaseTier.BASE_TIER_1, UndeadOutpostGarrisonDefinition.INSTANCE);
        register(Faction.PILLAGER_CONQUERORS, BaseTier.BASE_TIER_2, PillagerHQGarrisonDefinition.INSTANCE);
    }

    private BaseGarrisonRegistry() {
    }

    public static void register(Faction faction, BaseTier baseTier, BaseGarrisonDefinition definition) {
        DEFINITIONS.put(new Key(faction, baseTier), definition);
    }

    @Nullable
    public static BaseGarrisonDefinition getDefinition(Faction faction, BaseTier baseTier) {
        return DEFINITIONS.get(new Key(faction, baseTier));
    }

    private record Key(Faction faction, BaseTier baseTier) {
    }
}
