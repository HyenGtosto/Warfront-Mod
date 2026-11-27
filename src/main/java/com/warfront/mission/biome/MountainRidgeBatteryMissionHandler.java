package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.block.SalvageMachineryBlock;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.MountainMissionStructures;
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
 */
public final class MountainRidgeBatteryMissionHandler implements MissionObjectiveHandler {

    private static final MountainRidgeBatteryMissionHandler INSTANCE = new MountainRidgeBatteryMissionHandler();
    private final ConcurrentHashMap<UUID, RidgeBatterySiteData> ridgeBatterySiteMap = new ConcurrentHashMap<>();

    private static final class RidgeBatterySiteData {
        final BlockPos anchor;
        final List<BlockPos> remainingMortars;
        final int totalMortars;

        RidgeBatterySiteData(BlockPos anchor, List<BlockPos> mortarPositions) {
            this.anchor = anchor;
            this.remainingMortars = new ArrayList<>(mortarPositions);
            this.totalMortars = mortarPositions.size();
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
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 15, 15,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                if (anchor == null) return;
                buildAndPopulateRidgeBattery(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
                return;
            }

            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 15, 15,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                if (anchor == null) return;
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateRidgeBattery(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                data = rehydrateRidgeBatterySiteData(level, anchor, progress);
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
                } else if (level.hasChunkAt(data.anchor)) {
                    guardIt.remove();
                }
            }

            if (!hasLivingGuard) {
                spawnRidgeBatteryRespawnGuards(level, data.anchor, instanceId, regionX, regionZ, subX, subZ, progress);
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
                progress.setCurrentProgress(data.totalMortars - data.remainingMortars.size());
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
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        MountainMissionStructures.MountainRidgeBatteryResult res =
                MountainMissionStructures.buildMountainRidgeBatteryDetailed(level, anchor, snapshot);

        for (BlockPos m : res.mortarPositions()) {
            SalvageMachineryBlock.rearm(level, m);
        }

        RidgeBatterySiteData data = new RidgeBatterySiteData(anchor, res.mortarPositions());
        ridgeBatterySiteMap.put(instanceId, data);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.mortarPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.setTargetProgress(data.totalMortars);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        spawnRidgeBatteryGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.battery_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private RidgeBatterySiteData rehydrateRidgeBatterySiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        List<BlockPos> remainingMortars = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int x = -7; x <= 7; x++) {
            for (int z = -7; z <= 7; z++) {
                for (int y = -2; y <= 3; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            mergedBlocks.add(imm);
                            if (bs.is(WarfrontBlocks.MORTAR.get())) {
                                remainingMortars.add(imm);
                            }
                        }
                    }
                }
            }
        }
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) continue;
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), 16.0D, 1.05D));
            }
        }

        int total = Math.max(4, progress.targetProgress());
        return new RidgeBatterySiteData(anchor, remainingMortars.isEmpty() && progress.currentProgress() < total
                ? List.of(
                        new BlockPos(bx - 3, by + 1, bz - 3),
                        new BlockPos(bx + 3, by + 1, bz - 3),
                        new BlockPos(bx - 3, by + 1, bz + 3),
                        new BlockPos(bx + 3, by + 1, bz + 3))
                : remainingMortars);
    }

    private void spawnRidgeBatteryGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            MountainMissionStructures.MountainRidgeBatteryResult res
    ) {
        // 2 Pillager Cannoneers (North & South sides)
        for (BlockPos spot : res.cannoneerSpawnPositions()) {
            Mob cannoneer = ModEntities.PILLAGER_CANNONEER.get().create(level);
            if (cannoneer != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, cannoneer, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(cannoneer);
                cannoneer.goalSelector.addGoal(1, new MissionPostGuardGoal(cannoneer, spot, 16.0D, 1.05D));
            }
        }
        // 2 Pillager Rapidbows (West & East sides)
        for (BlockPos spot : res.rapidbowSpawnPositions()) {
            Mob rapidbow = ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            if (rapidbow != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, rapidbow, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(rapidbow);
                rapidbow.goalSelector.addGoal(1, new MissionPostGuardGoal(rapidbow, spot, 18.0D, 1.0D));
            }
        }
        // 2 Pillager Ironclads (Battery / entrance protection)
        for (BlockPos spot : res.ironcladSpawnPositions()) {
            Mob ironclad = ModEntities.PILLAGER_IRONCLAD.get().create(level);
            if (ironclad != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, ironclad, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(ironclad);
                ironclad.goalSelector.addGoal(1, new MissionPostGuardGoal(ironclad, spot, 16.0D, 1.05D));
            }
        }
    }

    private void spawnRidgeBatteryRespawnGuards(
            ServerLevel level,
            BlockPos anchor,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();
        List<BlockPos> cannoneerSpots = List.of(new BlockPos(bx, by, bz - 5), new BlockPos(bx, by, bz + 5));
        List<BlockPos> rapidbowSpots = List.of(new BlockPos(bx - 5, by + 1, bz), new BlockPos(bx + 5, by + 1, bz));
        List<BlockPos> ironcladSpots = List.of(new BlockPos(bx - 1, by, bz + 7), new BlockPos(bx + 1, by, bz + 7));
        spawnRidgeBatteryGarrison(level, instanceId, rx, rz, sx, sz, progress,
                new MountainMissionStructures.MountainRidgeBatteryResult(
                        List.of(), List.of(), cannoneerSpots, rapidbowSpots, ironcladSpots));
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
        if (mob != null && progress.trackedEntityUuids().remove(mob.getUUID())) {
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();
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
        RidgeBatterySiteData rData = ridgeBatterySiteMap.get(progress.missionInstanceId());
        if (rData != null && (rData.remainingMortars.remove(pos) || (state.is(WarfrontBlocks.MORTAR.get()) && rData.remainingMortars.remove(pos)))) {
            progress.trackedBlockPositions().remove(pos);
            progress.setCurrentProgress(rData.totalMortars - rData.remainingMortars.size());
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (rData.remainingMortars.isEmpty() || progress.currentProgress() >= progress.targetProgress()) {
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
        progress.setPhaseIndex(0);
    }
}
