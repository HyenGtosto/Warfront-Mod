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
 * Objective handler for Arid Wastes & Canyons (Desert & Badlands) biome missions:
 * - DESERT_ROAD_CHECKPOINT (Easy)
 * - DESERT_CISTERN_DEPOT (Easy)
 * - BADLANDS_MESA_BATTERY (Hard)
 * - DESERT_CANYON_STRONGPOINT (Hard)
 */
public final class DesertMissionsHandler extends AbstractStructureMissionHandler {

    private static final DesertMissionsHandler INSTANCE = new DesertMissionsHandler();

    private DesertMissionsHandler() {}

    public static DesertMissionsHandler getInstance() {
        return INSTANCE;
    }

    @Override
    protected long computeSiteSeed(long worldSeed, int regionX, int regionZ, int subX, int subZ) {
        return worldSeed ^ ((long) regionX * 38271821L) ^ ((long) regionZ * 192837465L) ^ ((long) subX * 5281L) ^ (subZ * 619283L);
    }

    @Override
    protected MissionTemplatePlacer.GenericStructureResult buildAndPopulateSite(
            ServerLevel level, int regionX, int regionZ, int subX, int subZ,
            ActiveSubRegionProgress progress, BlockPos anchor, MissionSiteSnapshot snapshot
    ) {
        MissionTemplatePlacer.GenericStructureResult result;
        MissionType type = progress.missionType();
        if (type == MissionType.DESERT_ROAD_CHECKPOINT) {
            result = BiomePlaceholderStructures.buildDesertRoadCheckpoint(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 2, 4, 0, 0, 0);
            progress.setTargetProgress(1);
        } else if (type == MissionType.DESERT_CISTERN_DEPOT) {
            result = BiomePlaceholderStructures.buildDesertCisternDepot(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 3, 3, 0, 0, 0);
            progress.setTargetProgress(result.targetPositions().size());
        } else if (type == MissionType.BADLANDS_MESA_BATTERY) {
            result = BiomePlaceholderStructures.buildBadlandsMesaBattery(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 3, 0, 1, 0, 1);
            spawnObjectiveMob(level, ModEntities.PILLAGER_RAPIDBOW.get().create(level), regionX, regionZ, subX, subZ, progress, anchor.offset(-2, 1, 0));
            spawnObjectiveMob(level, ModEntities.PILLAGER_RAPIDBOW.get().create(level), regionX, regionZ, subX, subZ, progress, anchor.offset(2, 1, 0));
            progress.setTargetProgress(result.targetPositions().size());
        } else { // DESERT_CANYON_STRONGPOINT
            result = BiomePlaceholderStructures.buildDesertCanyonStrongpoint(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 3, 0, 1, 1, 0);
            spawnObjectiveMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level), regionX, regionZ, subX, subZ, progress, anchor.above());
            progress.setTargetProgress(1);
        }
        return result;
    }

    @Override
    protected boolean shouldCompleteOnEntityKilled(
            ServerLevel level, int regionX, int regionZ, int subX, int subZ,
            ActiveSubRegionProgress progress, Mob mob
    ) {
        return progress.missionType() == MissionType.DESERT_CANYON_STRONGPOINT
                && (mob.getType() == ModEntities.PILLAGER_COMMANDER.get() || progress.trackedEntityUuids().isEmpty());
    }

    @Override
    protected void dropRewards(ServerLevel level, BlockPos anchor, MissionType type) {
        if (anchor == null) return;
        double x = anchor.getX() + 0.5D;
        double y = anchor.getY() + 1.2D;
        double z = anchor.getZ() + 0.5D;

        if (type == MissionType.DESERT_ROAD_CHECKPOINT) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.REINFORCED_REDOUBT_PLATE.get())));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.EMERALD, 4)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.IRON_INGOT, 6)));
        } else if (type == MissionType.DESERT_CISTERN_DEPOT) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.COPPER_INGOT, 8)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.IRON_INGOT, 6)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.EMERALD, 4)));
        } else if (type == MissionType.BADLANDS_MESA_BATTERY) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.HEAVY_PIVOT_BEARING.get())));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.BALLISTA_BOLT_ITEM.get(), 8)));
        } else if (type == MissionType.DESERT_CANYON_STRONGPOINT) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.COMMANDER_BATTLE_STANDARD.get())));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.HEAVY_PIVOT_BEARING.get())));
        }
    }
}
