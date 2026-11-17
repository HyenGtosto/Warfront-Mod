package com.warfront.region.base.garrison;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;

import javax.annotation.Nullable;

/**
 * Contract for tier-specific base garrison compositions.
 * Defines slot counts, target roles, spawn positions, and mob creation logic.
 */
public interface BaseGarrisonDefinition {

    /**
     * Total number of tracked slots in this garrison configuration.
     */
    int getSlotCount();

    /**
     * Human-readable unique role ID for this slot.
     */
    String getSlotRoleId(int slotIndex);

    /**
     * Default spawn / guard location for this slot relative to the base anchor.
     */
    BlockPos getSlotSpawnPos(BlockPos anchor, int slotIndex);

    /**
     * Level-aware spawn / guard location for structures whose wing layout depends on world seed.
     */
    default BlockPos getSlotSpawnPos(ServerLevel level, BlockPos anchor, int slotIndex) {
        return getSlotSpawnPos(anchor, slotIndex);
    }

    /**
     * Whether this slot is active for the specific placed structure instance (e.g. an HQ without a Keep wing).
     */
    default boolean isSlotApplicable(ServerLevel level, BlockPos anchor, int slotIndex) {
        return true;
    }

    /**
     * Re-attaches persistent AI guard/patrol goals after a chunk unload/reload cycle.
     */
    default void rehydrateGoals(ServerLevel level, Mob mob, BlockPos anchor, int slotIndex) {
    }

    /**
     * Instantiates and prepares the entity for this slot (without adding to level).
     */
    @Nullable
    Mob spawnSlot(ServerLevel level, BlockPos anchor, int slotIndex);
}
