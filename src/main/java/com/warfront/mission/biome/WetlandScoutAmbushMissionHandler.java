package com.warfront.mission.biome;

import com.warfront.ai.goal.ScoutAmbushGoal;
import com.warfront.ai.goal.ScoutReconGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Objective handler for WETLAND_SCOUT_AMBUSH (Scout Ambush - Easy).
 * Zero structures: places 3 elusive Pillager Scouts across separated dry-land
 * pockets in Swamp & Jungle subregions with hit-and-run smoke-bomb evasion.
 * Primary objective: Eliminate all 3 ambush Scouts (0/3).
 */
public final class WetlandScoutAmbushMissionHandler implements MissionObjectiveHandler {

    private static final WetlandScoutAmbushMissionHandler INSTANCE = new WetlandScoutAmbushMissionHandler();
    private static final int TOTAL_AMBUSH_SCOUTS = 3;

    private WetlandScoutAmbushMissionHandler() {
    }

    public static WetlandScoutAmbushMissionHandler getInstance() {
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
        if (progress == null || progress.isCompleted()) {
            return;
        }

        UUID instanceId = progress.missionInstanceId();
        boolean isFirstInit = !progress.temporaryStructuresBuilt();
        boolean needsRetryReset = progress.temporaryStructuresBuilt() && progress.phaseIndex() == 0;

        if (!isFirstInit && !needsRetryReset) {
            rehydrateAmbushScouts(level, regionX, regionZ, subX, subZ, progress);
            return;
        }

        if (needsRetryReset) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        List<BlockPos> spawnAnchors = resolveScoutSpawnPositions(level, regionX, regionZ, subX, subZ);
        if (spawnAnchors.isEmpty()) {
            return;
        }

        progress.structureBlockPositions().clear();
        progress.trackedBlockPositions().clear();
        progress.setTemporaryStructuresBuilt(true);
        progress.setMissionSiteAnchor(spawnAnchors.get(0));

        spawnAmbushScouts(level, instanceId, regionX, regionZ, subX, subZ, progress, spawnAnchors);

        int targetCount = progress.trackedEntityUuids().isEmpty()
                ? TOTAL_AMBUSH_SCOUTS
                : progress.trackedEntityUuids().size();
        progress.setTargetProgress(targetCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);
        progress.setPhaseIndex(1);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private List<BlockPos> resolveScoutSpawnPositions(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ
    ) {
        long siteSeed = level.getSeed()
                ^ ((long) regionX * 61283917L)
                ^ ((long) regionZ * 31984723L)
                ^ ((long) subX * 7919L)
                ^ ((long) subZ * 3571L);

        List<BlockPos> anchors = new ArrayList<>(MissionSiteAnchorResolver.resolveMultipleDryLandAnchors(
                level, regionX, regionZ, subX, subZ, siteSeed, TOTAL_AMBUSH_SCOUTS, 3, 3, 18, 42,
                com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(com.warfront.mission.MissionType.WETLAND_SCOUT_AMBUSH)
        ));

        if (anchors.size() < TOTAL_AMBUSH_SCOUTS) {
            int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
            int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
            for (int lx = 8; lx <= SubRegionPos.SUBREGION_SIZE_BLOCKS - 8 && anchors.size() < TOTAL_AMBUSH_SCOUTS; lx += 8) {
                for (int lz = 8; lz <= SubRegionPos.SUBREGION_SIZE_BLOCKS - 8 && anchors.size() < TOTAL_AMBUSH_SCOUTS; lz += 8) {
                    int wx = subMinX + lx;
                    int wz = subMinZ + lz;
                    int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
                    if (y == Integer.MIN_VALUE) {
                        continue;
                    }
                    BlockPos candidate = new BlockPos(wx, y, wz);
                    boolean farEnough = true;
                    for (BlockPos existing : anchors) {
                        if (existing.distSqr(candidate) < 64.0D) {
                            farEnough = false;
                            break;
                        }
                    }
                    if (farEnough) {
                        anchors.add(candidate);
                    }
                }
            }
        }

        if (anchors.isEmpty()) {
            BlockPos single = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 3, 3,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(com.warfront.mission.MissionType.WETLAND_SCOUT_AMBUSH)
            );
            if (single != null) {
                anchors.add(single);
            }
        }

        while (!anchors.isEmpty() && anchors.size() < TOTAL_AMBUSH_SCOUTS) {
            anchors.add(anchors.get(anchors.size() - 1));
        }
        return anchors;
    }

    private void spawnAmbushScouts(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            List<BlockPos> spawnPositions
    ) {
        progress.trackedEntityUuids().clear();
        for (int i = 0; i < Math.min(TOTAL_AMBUSH_SCOUTS, spawnPositions.size()); i++) {
            BlockPos pos = spawnPositions.get(i);
            PillagerScoutEntity scout = ModEntities.PILLAGER_SCOUT.get().create(level);
            if (scout != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                    level, scout, instanceId, rx, rz, sx, sz, progress, pos)) {
                configureAmbushScout(scout, rx, rz, sx, sz);
            }
        }
    }

    private void configureAmbushScout(PillagerScoutEntity scout, int rx, int rz, int sx, int sz) {
        scout.addTag("warfront_ambush_scout");
        BiomeMissionSiteHelper.stripWanderGoals(scout);
        scout.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
        boolean hasAmbushGoal = scout.goalSelector.getAvailableGoals().stream()
                .anyMatch(w -> w.getGoal() instanceof ScoutAmbushGoal);
        if (!hasAmbushGoal) {
            scout.goalSelector.addGoal(1, new ScoutAmbushGoal(scout, rx, rz, sx, sz));
        }
    }

    private void rehydrateAmbushScouts(
            ServerLevel level,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress
    ) {
        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (entity instanceof PillagerScoutEntity scout && scout.isAlive()) {
                configureAmbushScout(scout, rx, rz, sx, sz);
            }
        }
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
        if (progress == null || progress.isCompleted() || mob == null) {
            return false;
        }

        if (progress.trackedEntityUuids().remove(mob.getUUID())) {
            progress.incrementProgress();
            level.playSound(null, mob.blockPosition(), SoundEvents.CROSSBOW_HIT, SoundSource.HOSTILE, 1.0F, 1.1F);
            level.sendParticles(ParticleTypes.CRIT, mob.getX(), mob.getY() + 1.0D, mob.getZ(), 10, 0.25D, 0.25D, 0.25D, 0.05D);

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty()) {
                ActiveCampaignMissionManager.notifyAttackingPlayers(
                        level, regionX, regionZ,
                        Component.translatable("chat.warfront.mission.scout_ambush_cleared")
                );
                ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
        }
        return false;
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
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
