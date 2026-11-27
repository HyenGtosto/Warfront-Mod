package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.ai.goal.ScoutReconGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.entity.ai.goal.CampPerimeterPatrolGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.MountainMissionStructures;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEncounterSpawner;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for MOUNTAIN_RIDGE_CAMP (Easy).
 */
public final class MountainRidgeCampMissionHandler implements MissionObjectiveHandler {

    private static final MountainRidgeCampMissionHandler INSTANCE = new MountainRidgeCampMissionHandler();
    private final ConcurrentHashMap<UUID, RidgeCampSiteData> ridgeCampSiteMap = new ConcurrentHashMap<>();

    private static final class RidgeCampSiteData {
        final BlockPos anchor;
        final List<BlockPos> chestPositions;
        final List<BlockPos> allStructureBlocks;
        boolean victorious;

        RidgeCampSiteData(BlockPos anchor, List<BlockPos> chestPositions, List<BlockPos> allStructureBlocks) {
            this.anchor = anchor;
            this.chestPositions = chestPositions;
            this.allStructureBlocks = allStructureBlocks;
        }
    }

    private MountainRidgeCampMissionHandler() {}

    public static MountainRidgeCampMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        ridgeCampSiteMap.clear();
    }

    @Override
    public void onPlayerInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) return;

        UUID instanceId = progress.missionInstanceId();
        RidgeCampSiteData siteData = ridgeCampSiteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
            BlockPos anchor = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 17, 17,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            if (anchor == null) return;

            buildAndPopulateRidgeCamp(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                anchor = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 17, 17,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                if (anchor == null) return;
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateRidgeCamp(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                ridgeCampSiteMap.put(instanceId, rehydrateRidgeCampSiteData(level, anchor, progress));
            }
        }
    }

    private void buildAndPopulateRidgeCamp(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        MountainMissionStructures.MountainRidgeCampResult res =
                MountainMissionStructures.buildMountainRidgeCampDetailed(level, anchor, snapshot);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.allStructureBlocks());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.setTargetProgress(8);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        spawnRidgeCampGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, anchor, res);

        ridgeCampSiteMap.put(instanceId, new RidgeCampSiteData(anchor, res.chestPositions(), res.allStructureBlocks()));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.ridge_camp_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private RidgeCampSiteData rehydrateRidgeCampSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        List<BlockPos> chestPositions = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = -1; y <= 7; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            mergedBlocks.add(imm);
                            if (bs.is(Blocks.CHEST)) {
                                chestPositions.add(imm);
                            }
                        }
                    }
                }
            }
        }
        if (chestPositions.isEmpty()) {
            chestPositions.add(new BlockPos(bx + 6, by, bz - 1));
            chestPositions.add(new BlockPos(bx - 2, by, bz + 6));
        }
        List<BlockPos> allBlocks = new ArrayList<>(mergedBlocks);
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(allBlocks);

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            if (mob instanceof PillagerScoutEntity scout) {
                scout.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
                boolean hasGoal = scout.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof CampPerimeterPatrolGoal);
                if (!hasGoal) {
                    int startIdx = mob.getPersistentData().getInt("perimeterStartIdx");
                    scout.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                            scout, anchor, 8.5D, 26.0D, startIdx, progress.trackedEntityUuids()));
                }
            } else if (mob.getPersistentData().getBoolean("isCampPerimeterSentry")) {
                boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof CampPerimeterPatrolGoal);
                if (!hasGoal) {
                    int startIdx = mob.getPersistentData().getInt("perimeterStartIdx");
                    mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                            mob, anchor, 8.5D, 26.0D, startIdx, progress.trackedEntityUuids()));
                }
            } else {
                boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGoal) {
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, anchor, 20.0D, 1.05D));
                }
            }
        }

        return new RidgeCampSiteData(anchor, chestPositions, allBlocks);
    }

    private void spawnRidgeCampGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            MountainMissionStructures.MountainRidgeCampResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(8);

        // 3 Stationed Pillager Marksmen (subject to resistance upgrades)
        for (BlockPos spot : res.stationedMarksmanPositions()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                    BiomeMissionSiteHelper.stripWanderGoals(mob);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 20.0D, 1.05D));
                }
            }
        }

        // 2 Stationed Pillager Warriors (subject to resistance upgrades)
        for (BlockPos spot : res.stationedWarriorPositions()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                    BiomeMissionSiteHelper.stripWanderGoals(mob);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 20.0D, 1.05D));
                }
            }
        }

        // 2 Outer Perimeter Warriors + 1 Outer Perimeter Scout
        List<BlockPos> perimSpots = res.perimeterSpawnPositions();
        int[] startWaypoints = {6, 2, 0};
        List<Mob> perimeterSentries = new ArrayList<>(3);

        for (int i = 0; i < 3 && i < perimSpots.size(); i++) {
            BlockPos rawSpot = perimSpots.get(i);
            int surfaceY = EnemyEncounterSpawner.findDryLandSurfaceY(level, rawSpot.getX(), rawSpot.getZ());
            int spawnY = (surfaceY != Integer.MIN_VALUE && Math.abs(surfaceY - rawSpot.getY()) <= 6) ? surfaceY : rawSpot.getY();
            BlockPos spawnPos = new BlockPos(rawSpot.getX(), spawnY, rawSpot.getZ());

            Mob mob;
            if (i < 2) {
                Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
                mob = (created instanceof Mob m) ? m : null;
            } else {
                mob = ModEntities.PILLAGER_SCOUT.get().create(level);
            }

            if (mob != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos)) {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                if (mob instanceof PillagerScoutEntity) {
                    mob.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
                }
                mob.getPersistentData().putBoolean("isCampPerimeterSentry", true);
                mob.getPersistentData().putInt("perimeterStartIdx", startWaypoints[i]);
                perimeterSentries.add(mob);
            }
        }

        for (Mob sentry : perimeterSentries) {
            int startIdx = sentry.getPersistentData().getInt("perimeterStartIdx");
            sentry.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                    sentry, anchor, 8.5D, 26.0D, startIdx, progress.trackedEntityUuids()));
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
        if (progress == null || progress.isCompleted()) return false;
        if (mob != null && progress.trackedEntityUuids().remove(mob.getUUID())) {
            if (progress.currentProgress() < progress.targetProgress()) {
                progress.incrementProgress();
            }
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty()) {
                RidgeCampSiteData data = ridgeCampSiteMap.get(progress.missionInstanceId());
                if (data != null) {
                    data.victorious = true;
                }
                ActiveCampaignMissionManager.notifyAttackingPlayers(
                        level, regionX, regionZ,
                        Component.translatable("chat.warfront.mission.ridge_camp_neutralized")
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
        if (progress == null || progress.isCompleted()) return false;
        if (!state.is(Blocks.CHEST)) {
            progress.trackedBlockPositions().remove(pos);
        }
        return false;
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        RidgeCampSiteData campData = ridgeCampSiteMap.remove(progress.missionInstanceId());
        if (campData != null && !campData.victorious) {
            for (BlockPos chestPos : campData.chestPositions) {
                if (level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.clearContent();
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
