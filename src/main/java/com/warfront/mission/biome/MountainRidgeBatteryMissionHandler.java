package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerCannoneerEntity;
import com.warfront.entity.PillagerRapidbowEntity;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.MountainRidgeBatteryBuilder;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for MOUNTAIN_RIDGE_BATTERY (Hard).
 * Spawns 3 mortar towers in a terrain-respecting straight line connected by 3-wide
 * stone/deepslate-brick walls with varied elevation and flank access stairways.
 */
public final class MountainRidgeBatteryMissionHandler implements MissionObjectiveHandler {

    private static final MountainRidgeBatteryMissionHandler INSTANCE = new MountainRidgeBatteryMissionHandler();
    private final ConcurrentHashMap<UUID, RidgeBatterySiteData> ridgeBatterySiteMap = new ConcurrentHashMap<>();

    private static final class RidgeBatterySiteData {
        final BlockPos anchor;
        final MountainRidgeBatteryBuilder.RidgeWallLayout layout;
        final List<BlockPos> remainingMortars;
        final List<BlockPos> rapidbowSpawns;
        final List<BlockPos> ironcladSpawns;
        final int totalMortars;

        RidgeBatterySiteData(
                BlockPos anchor,
                MountainRidgeBatteryBuilder.RidgeWallLayout layout,
                List<BlockPos> mortarPositions,
                List<BlockPos> rapidbowSpawns,
                List<BlockPos> ironcladSpawns,
                int totalMortars
        ) {
            this.anchor = anchor;
            this.layout = layout;
            this.remainingMortars = new ArrayList<>(mortarPositions);
            this.rapidbowSpawns = new ArrayList<>(rapidbowSpawns);
            this.ironcladSpawns = new ArrayList<>(ironcladSpawns);
            this.totalMortars = Math.max(1, totalMortars);
        }
    }

    private MountainRidgeBatteryMissionHandler() {}

    public static MountainRidgeBatteryMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        ridgeBatterySiteMap.clear();
    }

    private static long computeSiteSeed(ServerLevel level, int rx, int rz, int sx, int sz) {
        return level.getSeed() ^ ((long) rx * 341873128712L) ^ ((long) rz * 132897987541L) ^ ((long) sx * 7919L) ^ (sz * 492871L);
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
        RidgeBatterySiteData data = ridgeBatterySiteMap.get(instanceId);

        if (data == null) {
            if (!progress.temporaryStructuresBuilt()) {
                long siteSeed = computeSiteSeed(level, regionX, regionZ, subX, subZ);
                MountainRidgeBatteryBuilder.RidgeWallLayout layout = MountainRidgeBatteryBuilder.resolveRidgeWallLayout(
                        level, regionX, regionZ, subX, subZ, siteSeed,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                buildAndPopulateRidgeBattery(level, regionX, regionZ, subX, subZ, progress, layout, false, player);
                return;
            }

            MountainRidgeBatteryBuilder.RidgeWallLayout layout =
                    MountainRidgeBatteryBuilder.RidgeWallLayout.fromCompoundTag(progress.siteLayoutData());
            if (layout == null) {
                BlockPos fallbackAnchor = progress.missionSiteAnchor();
                if (fallbackAnchor != null) {
                    layout = MountainRidgeBatteryBuilder.resolveLayoutAtExactAnchor(level, fallbackAnchor, false);
                } else {
                    long siteSeed = computeSiteSeed(level, regionX, regionZ, subX, subZ);
                    layout = MountainRidgeBatteryBuilder.resolveRidgeWallLayout(
                            level, regionX, regionZ, subX, subZ, siteSeed,
                            com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                }
                progress.setSiteLayoutData(layout.toCompoundTag());
                progress.setMissionSiteAnchor(layout.anchor());
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateRidgeBattery(level, regionX, regionZ, subX, subZ, progress, layout, true, player);
            } else {
                data = rehydrateRidgeBatterySiteData(level, layout, progress);
                ridgeBatterySiteMap.put(instanceId, data);
            }
            return;
        }

        // Periodic defender assurance & mortar destruction integrity sweep (20 ticks)
        if (level.getGameTime() % 20 == 0 && !data.remainingMortars.isEmpty()) {
            boolean hasLivingGuard = false;
            var guardIt = progress.trackedEntityUuids().iterator();
            while (guardIt.hasNext()) {
                UUID gUuid = guardIt.next();
                Entity ent = level.getEntity(gUuid);
                if (ent != null && ent.isAlive()) {
                    hasLivingGuard = true;
                } else if (ent != null || level.hasChunkAt(data.anchor)) {
                    guardIt.remove();
                }
            }

            if (!hasLivingGuard) {
                spawnRidgeBatteryRespawnGuards(level, data, instanceId, regionX, regionZ, subX, subZ, progress);
                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();
            }
        }

        boolean changed = false;
        var mIt = data.remainingMortars.iterator();
        while (mIt.hasNext()) {
            BlockPos mPos = mIt.next();
            if (level.hasChunkAt(mPos) && !level.getBlockState(mPos).is(WarfrontBlocks.MORTAR.get())) {
                mIt.remove();
                progress.trackedBlockPositions().remove(mPos);
                progress.setCurrentProgress(Math.min(data.totalMortars, data.totalMortars - data.remainingMortars.size()));
                changed = true;
            }
        }

        if (data.remainingMortars.isEmpty() || progress.currentProgress() >= progress.targetProgress()) {
            triggerRidgeBatteryVictory(level, regionX, regionZ, subX, subZ, progress, player);
        } else if (changed) {
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
    }

    private void buildAndPopulateRidgeBattery(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            MountainRidgeBatteryBuilder.RidgeWallLayout layout,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        progress.setMissionSiteAnchor(layout.anchor());
        progress.setSiteLayoutData(layout.toCompoundTag());

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(
                level, instanceId, regionX, regionZ, subX, subZ);
        MountainRidgeBatteryBuilder.RidgeBatteryBuildResult res =
                MountainRidgeBatteryBuilder.buildRidgeBattery(level, layout, snapshot);
        MissionSiteSnapshotManager.persist(level, snapshot);

        int totalMortars = Math.max(1, res.mortarPositions().size());
        RidgeBatterySiteData data = new RidgeBatterySiteData(
                layout.anchor(),
                layout,
                res.mortarPositions(),
                res.rapidbowSpawns(),
                res.ironcladSpawns(),
                totalMortars
        );
        ridgeBatterySiteMap.put(instanceId, data);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.mortarPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.setTargetProgress(totalMortars);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        spawnRidgeBatteryGarrison(
                level, instanceId, regionX, regionZ, subX, subZ, progress,
                res.cannoneerSpawns(), res.rapidbowSpawns(), res.ironcladSpawns());

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.battery_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private RidgeBatterySiteData rehydrateRidgeBatterySiteData(
            ServerLevel level,
            MountainRidgeBatteryBuilder.RidgeWallLayout layout,
            ActiveSubRegionProgress progress
    ) {
        List<BlockPos> remainingMortars = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());

        for (BlockPos mPos : layout.expectedMortarPositions()) {
            if (!level.hasChunkAt(mPos) || level.getBlockState(mPos).is(WarfrontBlocks.MORTAR.get())) {
                remainingMortars.add(mPos.immutable());
            }
        }
        for (int i = 0; i < 3; i++) {
            BlockPos tc = layout.towerCenter(i);
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    for (int dy = -2; dy <= 5; dy++) {
                        BlockPos p = new BlockPos(tc.getX() + dx, tc.getY() + dy, tc.getZ() + dz);
                        if (level.hasChunkAt(p) && !level.getBlockState(p).isAir()) {
                            mergedBlocks.add(p.immutable());
                        }
                    }
                }
            }
        }

        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(remainingMortars);

        int total = Math.max(3, progress.targetProgress());
        progress.setTargetProgress(total);
        progress.setCurrentProgress(Math.max(0, total - remainingMortars.size()));

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) continue;
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                double radius = (mob instanceof PillagerCannoneerEntity) ? 10.0D
                        : ((mob instanceof PillagerRapidbowEntity) ? 12.0D : 16.0D);
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), radius, 1.05D));
            }
        }

        List<BlockPos> rapidbowDefaults = List.of(
                layout.anchor().offset(layout.axisStepX() * -9, 0, layout.axisStepZ() * -9),
                layout.anchor().offset(layout.axisStepX() * 8, 0, layout.axisStepZ() * 8)
        );
        List<BlockPos> ironcladDefaults = List.of(
                layout.anchor().offset(layout.axisStepX() * -9 + layout.perpStepX() * 5, -2, layout.axisStepZ() * -9 + layout.perpStepZ() * 5),
                layout.anchor().offset(layout.axisStepX() * 8 - layout.perpStepX() * 5, -2, layout.axisStepZ() * 8 - layout.perpStepZ() * 5)
        );

        return new RidgeBatterySiteData(
                layout.anchor(),
                layout,
                remainingMortars,
                rapidbowDefaults,
                ironcladDefaults,
                total
        );
    }

    private void spawnRidgeBatteryGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            List<BlockPos> cannoneerSpawns,
            List<BlockPos> rapidbowSpawns,
            List<BlockPos> ironcladSpawns
    ) {
        // 3 Pillager Cannoneers (1 inside each hollow 7x7 mortar tower)
        for (BlockPos spot : cannoneerSpawns) {
            Mob cannoneer = ModEntities.PILLAGER_CANNONEER.get().create(level);
            if (cannoneer != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, cannoneer, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(cannoneer);
                cannoneer.goalSelector.addGoal(1, new MissionPostGuardGoal(cannoneer, spot, 10.0D, 1.05D));
            }
        }
        // 2 Pillager Rapidbows (1 on each 3-wide connecting wall span)
        for (BlockPos spot : rapidbowSpawns) {
            Mob rapidbow = ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            if (rapidbow != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, rapidbow, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(rapidbow);
                rapidbow.goalSelector.addGoal(1, new MissionPostGuardGoal(rapidbow, spot, 12.0D, 1.0D));
            }
        }
        // 2 Pillager Ironclads (at the open ground bottom landings of the 2 flank stairways)
        for (BlockPos spot : ironcladSpawns) {
            Mob ironclad = ModEntities.PILLAGER_IRONCLAD.get().create(level);
            if (ironclad != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, ironclad, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(ironclad);
                ironclad.goalSelector.addGoal(1, new MissionPostGuardGoal(ironclad, spot, 16.0D, 1.05D));
            }
        }
    }

    private void spawnRidgeBatteryRespawnGuards(
            ServerLevel level,
            RidgeBatterySiteData data,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress
    ) {
        List<BlockPos> cannoneerSpots = data.layout.expectedCannoneerSpawns();
        spawnRidgeBatteryGarrison(
                level, instanceId, rx, rz, sx, sz, progress,
                cannoneerSpots, data.rapidbowSpawns, data.ironcladSpawns);
    }

    private void triggerRidgeBatteryVictory(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.battery_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.battery_neutralized")
            );
        }
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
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
        if (mob != null) {
            progress.trackedEntityUuids().remove(mob.getUUID());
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
        RidgeBatterySiteData data = ridgeBatterySiteMap.get(progress.missionInstanceId());
        if (data == null && progress.missionSiteAnchor() != null) {
            MountainRidgeBatteryBuilder.RidgeWallLayout layout =
                    MountainRidgeBatteryBuilder.RidgeWallLayout.fromCompoundTag(progress.siteLayoutData());
            if (layout == null) {
                layout = MountainRidgeBatteryBuilder.resolveLayoutAtExactAnchor(level, progress.missionSiteAnchor(), false);
            }
            data = rehydrateRidgeBatterySiteData(level, layout, progress);
            ridgeBatterySiteMap.put(progress.missionInstanceId(), data);
        }
        if (data == null) return false;

        if (data.remainingMortars.remove(pos)) {
            progress.trackedBlockPositions().remove(pos);
            progress.setCurrentProgress(Math.min(data.totalMortars, data.totalMortars - data.remainingMortars.size()));
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (data.remainingMortars.isEmpty() || progress.currentProgress() >= progress.targetProgress()) {
                triggerRidgeBatteryVictory(level, regionX, regionZ, subX, subZ, progress, player);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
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
        ridgeBatterySiteMap.remove(progress.missionInstanceId());
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        if (!progress.isCompleted()) {
            progress.setPhaseIndex(0);
        }
    }
}
