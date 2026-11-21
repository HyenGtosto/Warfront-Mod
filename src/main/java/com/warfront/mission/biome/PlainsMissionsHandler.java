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
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Objective handler for Open Grasslands (Plains & Savanna) biome missions:
 * - PLAINS_SCOUT_PADDOCK (Easy)
 * - PLAINS_TRENCH_REDOUBT (Hard)
 */
public final class PlainsMissionsHandler extends AbstractStructureMissionHandler {

    private static final PlainsMissionsHandler INSTANCE = new PlainsMissionsHandler();

    private PlainsMissionsHandler() {}

    public static PlainsMissionsHandler getInstance() {
        return INSTANCE;
    }

    @Override
    protected long computeSiteSeed(long worldSeed, int regionX, int regionZ, int subX, int subZ) {
        return worldSeed ^ ((long) regionX * 48192736L) ^ ((long) regionZ * 381927361L) ^ ((long) subX * 9187L) ^ (subZ * 582711L);
    }

    @Override
    protected MissionTemplatePlacer.GenericStructureResult buildAndPopulateSite(
            ServerLevel level, int regionX, int regionZ, int subX, int subZ,
            ActiveSubRegionProgress progress, BlockPos anchor, MissionSiteSnapshot snapshot
    ) {
        MissionTemplatePlacer.GenericStructureResult result;
        MissionType type = progress.missionType();
        if (type == MissionType.PLAINS_SCOUT_PADDOCK) {
            result = BiomePlaceholderStructures.buildPlainsScoutPaddock(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 2, 4, 0, 0, 0);
            spawnObjectiveMob(level, ModEntities.PILLAGER_SCOUT.get().create(level), regionX, regionZ, subX, subZ, progress, anchor);
            progress.setTargetProgress(result.targetPositions().size());
        } else { // PLAINS_TRENCH_REDOUBT
            result = BiomePlaceholderStructures.buildPlainsTrenchRedoubt(level, anchor, snapshot);
            spawnSquad(level, regionX, regionZ, subX, subZ, progress, anchor, 4, 0, 1, 0, 1);
            spawnObjectiveMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level), regionX, regionZ, subX, subZ, progress, anchor.above());
            progress.setTargetProgress(1);
        }
        return result;
    }

    @Override
    protected void dropRewards(ServerLevel level, BlockPos anchor, MissionType type) {
        if (anchor == null) return;
        double x = anchor.getX() + 0.5D;
        double y = anchor.getY() + 1.2D;
        double z = anchor.getZ() + 0.5D;

        if (type == MissionType.PLAINS_SCOUT_PADDOCK) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.SCRAP_METAL_DEBRIS.get(), 4)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.GUNPOWDER, 6)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.IRON_INGOT, 8)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.LEATHER, 4)));
        } else if (type == MissionType.PLAINS_TRENCH_REDOUBT) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.SALVAGED_MORTAR_CORE.get())));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.REINFORCED_REDOUBT_PLATE.get())));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(Items.GUNPOWDER, 8)));
        }
    }
}
