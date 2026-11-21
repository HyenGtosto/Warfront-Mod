package com.warfront.mission.biome;

import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.mission.AbstractStructureMissionHandler;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionType;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.BiomePlaceholderStructures;
import com.warfront.mission.site.MissionTemplatePlacer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Objective handler for Glacial Arctic (Tundra) biome missions:
 * - TUNDRA_SUPPLY_CACHE (Easy)
 * - TUNDRA_FROZEN_WATCHPOST (Easy)
 * - TUNDRA_MORTAR_PIT (Hard)
 * - TUNDRA_GARRISON_REDOUBT (Hard)
 */
public final class TundraMissionsHandler extends AbstractStructureMissionHandler {

    private static final TundraMissionsHandler INSTANCE = new TundraMissionsHandler();

    private TundraMissionsHandler() {}

    public static TundraMissionsHandler getInstance() {
        return INSTANCE;
    }

    @Override
    protected long computeSiteSeed(long worldSeed, int regionX, int regionZ, int subX, int subZ) {
        return worldSeed ^ ((long) regionX * 19283741L) ^ ((long) regionZ * 582910293L) ^ ((long) subX * 7331L) ^ (subZ * 819273L);
    }

    @Override
    protected MissionTemplatePlacer.GenericStructureResult buildAndPopulateSite(
            ServerLevel level, int regionX, int regionZ, int subX, int subZ,
            ActiveSubRegionProgress progress, BlockPos anchor, MissionSiteSnapshot snapshot
    ) {
        MissionTemplatePlacer.GenericStructureResult result;
        MissionType type = progress.missionType();
        if (type == MissionType.TUNDRA_SUPPLY_CACHE) {
            result = BiomePlaceholderStructures.buildTundraSupplyCache(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 2, 4, 0, 0, 0);
            progress.setTargetProgress(result.targetPositions().size());
        } else if (type == MissionType.TUNDRA_FROZEN_WATCHPOST) {
            result = BiomePlaceholderStructures.buildTundraFrozenWatchpost(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 3, 3, 0, 0, 0);
            progress.setTargetProgress(1);
        } else if (type == MissionType.TUNDRA_MORTAR_PIT) {
            result = BiomePlaceholderStructures.buildTundraMortarPit(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 3, 0, 1, 0, 1);
            spawnObjectiveMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level), regionX, regionZ, subX, subZ, progress, anchor.above());
            progress.setTargetProgress(result.targetPositions().size());
        } else { // TUNDRA_GARRISON_REDOUBT
            result = BiomePlaceholderStructures.buildTundraGarrisonRedoubt(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 4, 0, 1, 1, 2);
            progress.setTargetProgress(1);
        }
        return result;
    }

    @Override
    protected boolean shouldCompleteOnEntityKilled(
            ServerLevel level, int regionX, int regionZ, int subX, int subZ,
            ActiveSubRegionProgress progress, Mob mob
    ) {
        return progress.missionType() == MissionType.TUNDRA_GARRISON_REDOUBT
                && (mob.getType() == ModEntities.PILLAGER_COMMANDER.get() || progress.trackedEntityUuids().isEmpty());
    }

    @Override
    protected void dropRewards(ServerLevel level, BlockPos anchor, MissionType type) {
        if (anchor == null) return;
        double x = anchor.getX() + 0.5D;
        double y = anchor.getY() + 1.2D;
        double z = anchor.getZ() + 0.5D;

        if (type == MissionType.TUNDRA_SUPPLY_CACHE) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.FROST_TEMPERED_HEATSINK.get())));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.IRON_INGOT, 6)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.EMERALD, 4)));
        } else if (type == MissionType.TUNDRA_FROZEN_WATCHPOST) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.CRYO_ARTILLERY_SHELL.get(), 2)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.CROSSBOW)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.ARROW, 16)));
        } else if (type == MissionType.TUNDRA_MORTAR_PIT) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.SALVAGED_MORTAR_CORE.get())));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.CRYO_ARTILLERY_SHELL.get(), 4)));
        } else if (type == MissionType.TUNDRA_GARRISON_REDOUBT) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.COMMANDER_BATTLE_STANDARD.get())));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.FROST_TEMPERED_HEATSINK.get())));
        }
    }
}
