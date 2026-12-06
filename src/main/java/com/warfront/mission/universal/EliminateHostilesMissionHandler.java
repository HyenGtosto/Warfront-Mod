package com.warfront.mission.universal;

import com.warfront.Warfront;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.MissionType;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Self-contained war mission handler for {@link MissionType#ELIMINATE_HOSTILES_EASY}
 * and {@link MissionType#ELIMINATE_HOSTILES_HARD}.
 *
 * Handles kill quota tracking and victory resolution upon satisfying the mission target count.
 */
public final class EliminateHostilesMissionHandler implements MissionObjectiveHandler {

    private static final EliminateHostilesMissionHandler INSTANCE = new EliminateHostilesMissionHandler();

    private EliminateHostilesMissionHandler() {
    }

    public static EliminateHostilesMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void onPlayerInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        // Enemies are provided by SubregionPatrolManager (3 squads, 30s easy / 20s hard cooldown).
    }

    @Override
    public boolean onEntityKilled(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            Faction mobFaction,
            String mobRoleName,
            Mob mob
    ) {
        if (progress == null || progress.isCompleted()) {
            return false;
        }

        if (mobFaction != progress.targetFaction()) {
            return false;
        }

        // Force the killed target to be physically inside this subregion
        if (mob != null) {
            int blockX = mob.getBlockX();
            int blockZ = mob.getBlockZ();
            int mobRegX = Math.floorDiv(blockX, RegionData.REGION_SIZE_BLOCKS);
            int mobRegZ = Math.floorDiv(blockZ, RegionData.REGION_SIZE_BLOCKS);
            int mobSubX = Math.floorMod(Math.floorDiv(blockX, SubRegionPos.SUBREGION_SIZE_BLOCKS), 2);
            int mobSubZ = Math.floorMod(Math.floorDiv(blockZ, SubRegionPos.SUBREGION_SIZE_BLOCKS), 2);

            if (mobRegX != regionX || mobRegZ != regionZ || mobSubX != subX || mobSubZ != subZ) {
                return false;
            }
        }

        progress.incrementKills();
        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        Warfront.LOGGER.debug("Eliminate Hostiles progress for Region ({}, {}) Sub ({}, {}): {}/{}",
                regionX, regionZ, subX, subZ, progress.currentKills(), progress.requiredKills());

        if (progress.currentKills() >= progress.requiredKills()) {
            ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        } else {
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }

        return true;
    }

    @Override
    public boolean onBlockBroken(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos pos,
            BlockState state,
            ServerPlayer player
    ) {
        return false;
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
    }
}
