package com.warfront.mission.biome;

import com.warfront.block.WarfrontBlocks;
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
 * Objective handler for Wetlands & Murk (Swamp & Jungle) biome missions:
 * - SWAMP_STRANDED_BARGE (Easy)
 * - SWAMP_FUEL_STILL (Easy)
 * - SWAMP_STILT_REDOUBT (Hard)
 * - SWAMP_IRONCLAD_HOLD (Hard)
 */
public final class SwampMissionsHandler extends AbstractStructureMissionHandler {

    private static final SwampMissionsHandler INSTANCE = new SwampMissionsHandler();

    private SwampMissionsHandler() {}

    public static SwampMissionsHandler getInstance() {
        return INSTANCE;
    }

    @Override
    protected long computeSiteSeed(long worldSeed, int regionX, int regionZ, int subX, int subZ) {
        return worldSeed ^ ((long) regionX * 58271827L) ^ ((long) regionZ * 918273618L) ^ ((long) subX * 6917L) ^ (subZ * 419281L);
    }

    @Override
    protected MissionTemplatePlacer.GenericStructureResult buildAndPopulateSite(
            ServerLevel level, int regionX, int regionZ, int subX, int subZ,
            ActiveSubRegionProgress progress, BlockPos anchor, MissionSiteSnapshot snapshot
    ) {
        MissionTemplatePlacer.GenericStructureResult result;
        MissionType type = progress.missionType();
        if (type == MissionType.SWAMP_STRANDED_BARGE) {
            result = BiomePlaceholderStructures.buildSwampStrandedBarge(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 2, 4, 0, 0, 0);
            progress.setTargetProgress(result.targetPositions().size());
        } else if (type == MissionType.SWAMP_FUEL_STILL) {
            result = BiomePlaceholderStructures.buildSwampFuelStill(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 2, 4, 0, 0, 0);
            progress.setTargetProgress(result.targetPositions().size());
        } else if (type == MissionType.SWAMP_STILT_REDOUBT) {
            result = BiomePlaceholderStructures.buildSwampStiltRedoubt(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 4, 0, 1, 0, 1);
            progress.setTargetProgress(1);
        } else { // SWAMP_IRONCLAD_HOLD
            result = BiomePlaceholderStructures.buildSwampIroncladHold(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 3, 0, 2, 0, 0);
            progress.setTargetProgress(result.targetPositions().size());
        }
        return result;
    }

    @Override
    protected boolean shouldCompleteOnEntityKilled(
            ServerLevel level, int regionX, int regionZ, int subX, int subZ,
            ActiveSubRegionProgress progress, Mob mob
    ) {
        return progress.missionType() == MissionType.SWAMP_IRONCLAD_HOLD
                && progress.trackedEntityUuids().isEmpty()
                && progress.trackedBlockPositions().isEmpty();
    }

    @Override
    protected void dropRewards(ServerLevel level, BlockPos anchor, MissionType type) {
        if (anchor == null) return;
        double x = anchor.getX() + 0.5D;
        double y = anchor.getY() + 1.2D;
        double z = anchor.getZ() + 0.5D;

        if (type == MissionType.SWAMP_STRANDED_BARGE) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.ALCHEMICAL_SULFUR_SLAG.get(), 4)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.IRON_INGOT, 6)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.EMERALD, 4)));
        } else if (type == MissionType.SWAMP_FUEL_STILL) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.ALCHEMICAL_SULFUR_SLAG.get(), 6)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.GUNPOWDER, 4)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.COAL, 8)));
        } else if (type == MissionType.SWAMP_STILT_REDOUBT) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.SMOKE_ARTILLERY_SHELL.get(), 4)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.REINFORCED_REDOUBT_PLATE.get())));
        } else if (type == MissionType.SWAMP_IRONCLAD_HOLD) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.ALCHEMICAL_SULFUR_SLAG.get(), 12)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.SMOKE_ARTILLERY_SHELL.get(), 6)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.REINFORCED_REDOUBT_PLATE.get())));
        }
    }
}
