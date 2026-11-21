package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.ai.goal.ScoutReconGoal;
import com.warfront.block.SalvageMachineryBlock;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.entity.ai.goal.CampPerimeterPatrolGoal;
import com.warfront.entity.ai.goal.TowerCornerPatrolScoutGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.MissionType;
import com.warfront.mission.site.BeaconMorseSignalHelper;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.TemporaryStructureBuilder;
import com.warfront.network.SyncBeaconSignalsPayload;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEncounterSpawner;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.MissionEntityTracker;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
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
 * Objective handler for Highlands & Peaks biome missions:
 * - MOUNTAIN_LOOKOUT_POST (Easy)
 * - MOUNTAIN_RIDGE_CAMP (Easy)
 * - MOUNTAIN_BEACON_BASTION (Hard)
 * - MOUNTAIN_RIDGE_BATTERY (Hard)
 */
public final class MountainMissionsHandler implements MissionObjectiveHandler {

    private static final MountainMissionsHandler INSTANCE = new MountainMissionsHandler();
    private final ConcurrentHashMap<UUID, BeaconSiteData> beaconSiteMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, LookoutPostSiteData> lookoutSiteMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, RidgeCampSiteData> ridgeCampSiteMap = new ConcurrentHashMap<>();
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

    private static final class BeaconSiteData {
        final BlockPos anchor;
        final BlockPos beaconMechanismCenter;
        final List<BlockPos> beaconCorePositions;
        final long startGameTime;
        long lastPulseTick = -1L;
        boolean beaconDestroyed;

        BeaconSiteData(
                BlockPos anchor,
                BlockPos beaconMechanismCenter,
                List<BlockPos> beaconCorePositions,
                long startGameTime,
                boolean beaconDestroyed
        ) {
            this.anchor = anchor;
            this.beaconMechanismCenter = beaconMechanismCenter;
            this.beaconCorePositions = beaconCorePositions;
            this.startGameTime = startGameTime;
            this.beaconDestroyed = beaconDestroyed;
        }
    }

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

    private static final class LookoutPostSiteData {
        final BlockPos anchor;
        final BlockPos rewardChestPos;
        final List<BlockPos> allStructureBlocks;
        final List<BlockPos> balconyCorners;
        List<ItemStack> cachedRewardLoot;
        boolean chestLootDropped;
        boolean victorious;

        LookoutPostSiteData(
                BlockPos anchor,
                BlockPos rewardChestPos,
                List<BlockPos> allStructureBlocks,
                List<BlockPos> balconyCorners,
                List<ItemStack> cachedRewardLoot
        ) {
            this.anchor = anchor;
            this.rewardChestPos = rewardChestPos;
            this.allStructureBlocks = allStructureBlocks;
            this.balconyCorners = balconyCorners;
            this.cachedRewardLoot = cachedRewardLoot;
        }
    }

    private MountainMissionsHandler() {}

    public static MountainMissionsHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void onPlayerInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) return;

        MissionType type = progress.missionType();
        if (type == MissionType.MOUNTAIN_LOOKOUT_POST) {
            handleLookoutPostInSubregion(level, regionX, regionZ, subX, subZ, progress, player);
            return;
        }
        if (type == MissionType.MOUNTAIN_RIDGE_CAMP) {
            handleRidgeCampInSubregion(level, regionX, regionZ, subX, subZ, progress, player);
            return;
        }
        if (type == MissionType.MOUNTAIN_BEACON_BASTION) {
            handleBeaconBastionInSubregion(level, regionX, regionZ, subX, subZ, progress, player);
            return;
        }
        if (type == MissionType.MOUNTAIN_RIDGE_BATTERY) {
            handleRidgeBatteryInSubregion(level, regionX, regionZ, subX, subZ, progress, player);
        }
    }

    private void handleRidgeBatteryInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        RidgeBatterySiteData data = ridgeBatterySiteMap.get(instanceId);

        if (data == null) {
            if (!progress.temporaryStructuresBuilt()) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 15, 15);
                if (anchor == null) return;
                buildAndPopulateRidgeBattery(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
                return;
            }

            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 15, 15);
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
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        TemporaryStructureBuilder.MountainRidgeBatteryResult res =
                TemporaryStructureBuilder.buildMountainRidgeBatteryDetailed(level, anchor, snapshot);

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
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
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
            stripWanderGoals(mob);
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
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            TemporaryStructureBuilder.MountainRidgeBatteryResult res
    ) {
        // 2 Pillager Cannoneers (North & South sides)
        for (BlockPos spot : res.cannoneerSpawnPositions()) {
            Mob cannoneer = ModEntities.PILLAGER_CANNONEER.get().create(level);
            if (cannoneer != null && placeMissionMobAtExactPos(level, cannoneer, instanceId, rx, rz, sx, sz, progress, spot)) {
                stripWanderGoals(cannoneer);
                cannoneer.goalSelector.addGoal(1, new MissionPostGuardGoal(cannoneer, spot, 16.0D, 1.05D));
            }
        }
        // 2 Pillager Rapidbows (West & East sides)
        for (BlockPos spot : res.rapidbowSpawnPositions()) {
            Mob rapidbow = ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            if (rapidbow != null && placeMissionMobAtExactPos(level, rapidbow, instanceId, rx, rz, sx, sz, progress, spot)) {
                stripWanderGoals(rapidbow);
                rapidbow.goalSelector.addGoal(1, new MissionPostGuardGoal(rapidbow, spot, 18.0D, 1.0D));
            }
        }
        // 2 Pillager Ironclads (Battery / entrance protection)
        for (BlockPos spot : res.ironcladSpawnPositions()) {
            Mob ironclad = ModEntities.PILLAGER_IRONCLAD.get().create(level);
            if (ironclad != null && placeMissionMobAtExactPos(level, ironclad, instanceId, rx, rz, sx, sz, progress, spot)) {
                stripWanderGoals(ironclad);
                ironclad.goalSelector.addGoal(1, new MissionPostGuardGoal(ironclad, spot, 16.0D, 1.05D));
            }
        }
    }

    private void spawnRidgeBatteryRespawnGuards(
            ServerLevel level,
            BlockPos anchor,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();
        List<BlockPos> cannoneerSpots = List.of(new BlockPos(bx, by, bz - 5), new BlockPos(bx, by, bz + 5));
        List<BlockPos> rapidbowSpots = List.of(new BlockPos(bx - 5, by + 1, bz), new BlockPos(bx + 5, by + 1, bz));
        List<BlockPos> ironcladSpots = List.of(new BlockPos(bx - 1, by, bz + 7), new BlockPos(bx + 1, by, bz + 7));
        spawnRidgeBatteryGarrison(level, instanceId, rx, rz, sx, sz, progress,
                new TemporaryStructureBuilder.MountainRidgeBatteryResult(
                        List.of(), List.of(), cannoneerSpots, rapidbowSpots, ironcladSpots));
    }

    private void triggerRidgeBatteryVictory(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.battery_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.battery_neutralized").getString()
            );
        }
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
    }

    private void handleBeaconBastionInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        BeaconSiteData siteData = beaconSiteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
            BlockPos anchor = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 19, 17);
            if (anchor == null) return;

            buildAndPopulateBeaconBastion(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                anchor = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 19, 17);
                if (anchor == null) return;
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateBeaconBastion(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                siteData = rehydrateBeaconSiteData(level, anchor, progress);
                beaconSiteMap.put(instanceId, siteData);
                syncBeaconSignalsToNearbyPlayers(level);
            }
            return;
        }

        if (!siteData.beaconDestroyed && progress.secondaryCurrentProgress() < 1) {
            // Verify both redstone core blocks remain intact (catches explosions / indirect destruction)
            for (BlockPos corePos : siteData.beaconCorePositions) {
                if (level.hasChunkAt(corePos) && !level.getBlockState(corePos).is(Blocks.REDSTONE_BLOCK)) {
                    handleBeaconFloodLightDestroyed(level, regionX, regionZ, subX, subZ, progress, corePos, null);
                    return;
                }
            }

            long now = level.getGameTime();
            BeaconMorseSignalHelper.SignalState signalState = BeaconMorseSignalHelper.evaluate(now - siteData.startGameTime);
            if (signalState.pulseEdge() && siteData.lastPulseTick != now) {
                siteData.lastPulseTick = now;
                net.minecraft.core.Direction dir = signalState.direction();
                BlockPos mechCenter = siteData.beaconMechanismCenter;
                double px = mechCenter.getX() + 0.5D + dir.getStepX() * 1.55D;
                double py = mechCenter.getY() + 1.0D;
                double pz = mechCenter.getZ() + 0.5D + dir.getStepZ() * 1.55D;
                level.sendParticles(ParticleTypes.END_ROD, px, py, pz, 5, 0.15D, 0.15D, 0.15D, 0.04D);
                level.playSound(null, mechCenter, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS,
                        1.2F, signalState.isDash() ? 0.9F : 1.35F);
            }

            if (now % 40 == 0) {
                syncBeaconSignalsToNearbyPlayers(level);
            }
        }
    }

    private void buildAndPopulateBeaconBastion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        TemporaryStructureBuilder.BeaconBastionResult res =
                TemporaryStructureBuilder.buildSummitBeaconBastionDetailed(level, anchor, snapshot);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.beaconCorePositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.setTargetProgress(8);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(1);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        spawnBeaconBastionGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, anchor, res);

        beaconSiteMap.put(instanceId, new BeaconSiteData(
                anchor,
                res.beaconMechanismCenter(),
                new ArrayList<>(res.beaconCorePositions()),
                level.getGameTime(),
                false
        ));
        syncBeaconSignalsToNearbyPlayers(level);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.beacon_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private BeaconSiteData rehydrateBeaconSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        List<BlockPos> cores = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int x = -8; x <= 8; x++) {
            for (int z = -7; z <= 7; z++) {
                for (int y = 0; y <= 26; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            mergedBlocks.add(imm);
                            if (bs.is(Blocks.REDSTONE_BLOCK)) {
                                cores.add(imm);
                            }
                        }
                    }
                }
            }
        }
        cores.sort(java.util.Comparator.comparingInt(BlockPos::getY));
        BlockPos mechCenter = cores.isEmpty() ? new BlockPos(bx + 3, by + 21, bz - 2).immutable() : cores.get(0);
        if (cores.isEmpty()) {
            cores.add(mechCenter);
            cores.add(mechCenter.above().immutable());
        }
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);

        if (progress.trackedBlockPositions().isEmpty()) {
            progress.trackedBlockPositions().addAll(cores);
        }

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            stripWanderGoals(mob);
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                BlockPos guardPost = mob.getType() == ModEntities.PILLAGER_COMMANDER.get()
                        ? new BlockPos(bx - 4, by + 1, bz - 2)
                        : mob.blockPosition();
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, guardPost, 18.0D, 1.05D));
            }
        }

        boolean alreadyDestroyed = progress.secondaryCurrentProgress() >= 1 || cores.size() < 2;
        return new BeaconSiteData(anchor, mechCenter, cores, level.getGameTime(), alreadyDestroyed);
    }

    private void spawnBeaconBastionGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos anchor,
            TemporaryStructureBuilder.BeaconBastionResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(8);

        // 1 Pillager Commander inside the separate West Intelligence Annex
        Mob commander = ModEntities.PILLAGER_COMMANDER.get().create(level);
        if (commander != null) {
            BlockPos cmdSpot = res.commanderSpawnPos();
            if (placeMissionMobAtExactPos(level, commander, instanceId, rx, rz, sx, sz, progress, cmdSpot)) {
                stripWanderGoals(commander);
                commander.goalSelector.addGoal(1, new MissionPostGuardGoal(commander, cmdSpot, 16.0D, 1.05D));
            }
        }

        // 2 Pillager Ironclads guarding the front gatehouse entrance
        for (BlockPos spot : res.ironcladSpawnPositions()) {
            Mob ironclad = ModEntities.PILLAGER_IRONCLAD.get().create(level);
            if (ironclad != null && placeMissionMobAtExactPos(level, ironclad, instanceId, rx, rz, sx, sz, progress, spot)) {
                stripWanderGoals(ironclad);
                ironclad.goalSelector.addGoal(1, new MissionPostGuardGoal(ironclad, spot, 16.0D, 1.05D));
            }
        }

        // 2 Pillager Rapidbows on upper watch deck
        for (BlockPos spot : res.rapidbowSpawnPositions()) {
            Mob rapidbow = ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            if (rapidbow != null && placeMissionMobAtExactPos(level, rapidbow, instanceId, rx, rz, sx, sz, progress, spot)) {
                stripWanderGoals(rapidbow);
                rapidbow.goalSelector.addGoal(1, new MissionPostGuardGoal(rapidbow, spot, 18.0D, 1.0D));
            }
        }

        // 3 Pillager Marksmen on gatehouse parapet and mid-level balcony (subject to resistance upgrades)
        for (BlockPos spot : res.marksmanSpawnPositions()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob && placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                stripWanderGoals(mob);
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 18.0D, 1.0D));
            }
        }
    }

    private void handleBeaconFloodLightDestroyed(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos pos,
            ServerPlayer player
    ) {
        if (progress.secondaryCurrentProgress() >= 1) {
            return;
        }
        BeaconSiteData data = beaconSiteMap.get(progress.missionInstanceId());
        if (data != null) {
            data.beaconDestroyed = true;
        }
        syncBeaconSignalsToNearbyPlayers(level);

        level.playSound(null, pos, SoundEvents.BEACON_DEACTIVATE, SoundSource.BLOCKS, 1.5F, 0.9F);
        level.sendParticles(ParticleTypes.EXPLOSION, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 4, 0.3D, 0.3D, 0.3D, 0.05D);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 18, 0.4D, 0.4D, 0.4D, 0.1D);

        progress.setSecondaryCurrentProgress(1);
        progress.trackedBlockPositions().clear();
        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();

        if (!checkBeaconBastionCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
            if (player != null) {
                player.displayClientMessage(Component.translatable("chat.warfront.mission.beacon_severed_remaining"), true);
            } else {
                ActiveCampaignMissionManager.notifyAttackingPlayersActionbar(
                        level, regionX, regionZ,
                        Component.translatable("chat.warfront.mission.beacon_severed_remaining").getString()
                );
            }
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
    }

    private boolean checkBeaconBastionCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress()
                || progress.trackedEntityUuids().isEmpty();
        boolean beaconDone = progress.secondaryCurrentProgress() >= Math.max(1, progress.secondaryTargetProgress());

        if (!garrisonDone || !beaconDone) {
            return false;
        }

        beaconSiteMap.remove(progress.missionInstanceId());
        syncBeaconSignalsToNearbyPlayers(level);

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.beacon_destroyed"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.beacon_destroyed").getString()
            );
        }

        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
    }

    private void syncBeaconSignalsToNearbyPlayers(ServerLevel level) {
        if (level == null) return;
        for (ServerPlayer player : level.players()) {
            List<SyncBeaconSignalsPayload.BeaconEntry> nearby = new ArrayList<>();
            for (BeaconSiteData data : beaconSiteMap.values()) {
                if (data.beaconDestroyed) continue;
                BlockPos c = data.beaconMechanismCenter;
                if (player.distanceToSqr(c.getX() + 0.5D, c.getY() + 1.0D, c.getZ() + 0.5D) <= 256.0D * 256.0D) {
                    nearby.add(new SyncBeaconSignalsPayload.BeaconEntry(c, data.startGameTime));
                }
            }
            net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, new SyncBeaconSignalsPayload(nearby));
        }
    }

    private void handleRidgeCampInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        RidgeCampSiteData siteData = ridgeCampSiteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
            BlockPos anchor = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 17, 17);
            if (anchor == null) return;

            buildAndPopulateRidgeCamp(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                anchor = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 17, 17);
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
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        TemporaryStructureBuilder.MountainRidgeCampResult res =
                TemporaryStructureBuilder.buildMountainRidgeCampDetailed(level, anchor, snapshot);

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
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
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
            stripWanderGoals(mob);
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
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos anchor,
            TemporaryStructureBuilder.MountainRidgeCampResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(8);

        // 3 Stationed Pillager Marksmen (subject to resistance upgrades)
        for (BlockPos spot : res.stationedMarksmanPositions()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                if (placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                    stripWanderGoals(mob);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 20.0D, 1.05D));
                }
            }
        }

        // 2 Stationed Pillager Warriors (subject to resistance upgrades)
        for (BlockPos spot : res.stationedWarriorPositions()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                if (placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                    stripWanderGoals(mob);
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

            if (mob != null && placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos)) {
                stripWanderGoals(mob);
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

    private void handleLookoutPostInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        LookoutPostSiteData siteData = lookoutSiteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 14, 14);
            if (anchor == null) return;

            buildAndPopulateLookoutPost(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 14, 14);
                if (anchor == null) return;
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                // Retrying after a prior mission fail/abandon: repair tower and respawn garrison
                buildAndPopulateLookoutPost(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                // Server restarted while mission was actively underway: rehydrate site metadata & entity goals
                siteData = rehydrateLookoutSiteData(level, anchor, progress);
                lookoutSiteMap.put(instanceId, siteData);
            }
            return;
        }

        // Fire & environmental destruction sweep (runs every 10 ticks while players are nearby)
        if (level.getGameTime() % 10 != 0) {
            return;
        }

        syncOrProtectLookoutRewardChest(level, siteData);

        if (!progress.trackedBlockPositions().isEmpty()) {
            List<BlockPos> destroyedPositions = new ArrayList<>();
            for (BlockPos pos : progress.trackedBlockPositions()) {
                if (!level.hasChunkAt(pos)) {
                    continue;
                }
                BlockState bs = level.getBlockState(pos);
                if (bs.isAir() || bs.is(Blocks.FIRE) || bs.is(Blocks.SOUL_FIRE)) {
                    destroyedPositions.add(pos);
                }
            }

            if (!destroyedPositions.isEmpty()) {
                progress.trackedBlockPositions().removeAll(destroyedPositions);
                progress.addSecondaryProgress(destroyedPositions.size());

                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();

                if (!checkLookoutPostCompletion(level, regionX, regionZ, subX, subZ, progress)) {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
            }
        }
    }

    private void buildAndPopulateLookoutPost(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        TemporaryStructureBuilder.MountainLookoutPostResult res =
                TemporaryStructureBuilder.buildMountainLookoutPostDetailed(level, anchor, snapshot);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.upperHousingBlocks());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        int requiredDestruction = Math.max(1, (int) Math.ceil(res.upperHousingBlocks().size() * 0.50D));
        progress.setTargetProgress(5);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(requiredDestruction);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        spawnLookoutPostGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);

        List<ItemStack> initialLoot = snapshotChestItems(level, res.rewardChestPos());
        LookoutPostSiteData siteData = new LookoutPostSiteData(
                anchor,
                res.rewardChestPos(),
                res.allStructureBlocks(),
                res.balconyCornerPositions(),
                initialLoot
        );
        lookoutSiteMap.put(instanceId, siteData);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.lookout_post_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private LookoutPostSiteData rehydrateLookoutSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockPos rewardChestPos = new BlockPos(bx - 2, by + 17, bz + 2);
        List<BlockPos> balconyCorners = List.of(
                new BlockPos(bx - 5, by + 17, bz - 5),
                new BlockPos(bx + 5, by + 17, bz - 5),
                new BlockPos(bx + 5, by + 17, bz + 5),
                new BlockPos(bx - 5, by + 17, bz + 5)
        );
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int x = -6; x <= 6; x++) {
            for (int z = -6; z <= 6; z++) {
                for (int y = 0; y <= 23; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (level.hasChunkAt(p) && !level.getBlockState(p).isAir()) {
                        mergedBlocks.add(p.immutable());
                    }
                }
            }
        }
        List<BlockPos> allBlocks = new ArrayList<>(mergedBlocks);
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(allBlocks);

        BlockPos cabinCenter = new BlockPos(bx, by + 17, bz);
        BlockPos doorGuardPost = new BlockPos(bx, by + 17, bz + 4);
        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            stripWanderGoals(mob);
            if (mob instanceof PillagerScoutEntity scout) {
                scout.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
                boolean hasCornerGoal = scout.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof TowerCornerPatrolScoutGoal);
                if (!hasCornerGoal) {
                    scout.goalSelector.addGoal(1, new TowerCornerPatrolScoutGoal(scout, balconyCorners, anchor, progress.trackedEntityUuids()));
                }
            } else {
                boolean hasGuardGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGuardGoal) {
                    boolean isFighter = mob instanceof com.warfront.entity.PillagerWarriorEntity
                            || mob instanceof com.warfront.entity.PillagerLegionnaireEntity;
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, isFighter ? doorGuardPost : cabinCenter, 18.0D, 1.0D));
                }
            }
        }

        return new LookoutPostSiteData(
                anchor,
                rewardChestPos,
                allBlocks,
                balconyCorners,
                snapshotChestItems(level, rewardChestPos)
        );
    }

    private void spawnLookoutPostGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            TemporaryStructureBuilder.MountainLookoutPostResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(4);

        List<BlockPos> interiorSpots = res.interiorSpawnPositions();
        // 3 Pillager Marksmen inside the cabin + 1 Pillager Warrior outside the door on the inner walkway (subject to resistance upgrades)
        for (int i = 0; i < 4; i++) {
            PillagerEnemyRole role = (i < 3) ? PillagerEnemyRole.RANGED : PillagerEnemyRole.FIGHTER;
            Entity created = EnemyEntityResolver.resolvePillagerRole(role, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                BlockPos spot = interiorSpots.get(i % interiorSpots.size());
                if (placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                    stripWanderGoals(mob);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 18.0D, 1.0D));
                }
            }
        }

        // 1 Pillager Scout patrolling the exterior railing walkway corner-to-corner
        PillagerScoutEntity scout = ModEntities.PILLAGER_SCOUT.get().create(level);
        if (scout != null && !res.balconyCornerPositions().isEmpty()) {
            BlockPos startCorner = res.balconyCornerPositions().get(0);
            if (placeMissionMobAtExactPos(level, scout, instanceId, rx, rz, sx, sz, progress, startCorner)) {
                stripWanderGoals(scout);
                scout.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
                scout.goalSelector.addGoal(1, new TowerCornerPatrolScoutGoal(
                        scout,
                        res.balconyCornerPositions(),
                        progress.missionSiteAnchor(),
                        progress.trackedEntityUuids()
                ));
            }
        }
    }

    private boolean placeMissionMobAtExactPos(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos pos
    ) {
        mob.moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, level.random.nextFloat() * 360.0F, 0.0F);
        net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
        if (level.addFreshEntity(mob)) {
            mob.addTag("warfront_mission");
            mob.getPersistentData().putBoolean("isMissionMob", true);
            mob.getPersistentData().putBoolean("preventActiveDespawn", true);
            mob.getPersistentData().putUUID("missionInstanceId", instanceId);
            mob.getPersistentData().putInt("originRegionX", rx);
            mob.getPersistentData().putInt("originRegionZ", rz);
            mob.getPersistentData().putInt("originSubX", sx);
            mob.getPersistentData().putInt("originSubZ", sz);
            mob.getPersistentData().putInt("faction", progress.targetFaction().id());
            mob.setPersistenceRequired();
            MissionEntityTracker.registerMissionMob(mob, instanceId, rx, rz, sx, sz, progress.targetFaction());
            progress.trackedEntityUuids().add(mob.getUUID());
            return true;
        }
        return false;
    }

    private static void stripWanderGoals(Mob mob) {
        mob.goalSelector.getAvailableGoals().removeIf(w ->
                w.getGoal() instanceof WaterAvoidingRandomStrollGoal
                        || w.getGoal() instanceof RandomStrollGoal
                        || w.getGoal() instanceof RandomLookAroundGoal);
    }

    private static List<ItemStack> snapshotChestItems(ServerLevel level, BlockPos chestPos) {
        List<ItemStack> items = new ArrayList<>();
        if (chestPos != null && level.hasChunkAt(chestPos)
                && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
            for (int i = 0; i < chest.getContainerSize(); i++) {
                ItemStack stack = chest.getItem(i);
                if (!stack.isEmpty()) {
                    items.add(stack.copy());
                }
            }
        }
        return items;
    }

    private static void dropProtectedChestLoot(ServerLevel level, BlockPos pos, List<ItemStack> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (ItemStack stack : items) {
            if (!stack.isEmpty()) {
                ItemEntity entity = new ItemEntity(level, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, stack.copy());
                entity.setInvulnerable(true);
                entity.setRemainingFireTicks(0);
                entity.setDefaultPickUpDelay();
                level.addFreshEntity(entity);
            }
        }
    }

    private static void syncOrProtectLookoutRewardChest(ServerLevel level, LookoutPostSiteData data) {
        BlockPos chestPos = data.rewardChestPos;
        if (chestPos == null || !level.hasChunkAt(chestPos)) {
            return;
        }
        if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
            data.cachedRewardLoot = snapshotChestItems(level, chestPos);
        } else if (!data.chestLootDropped) {
            data.chestLootDropped = true;
            dropProtectedChestLoot(level, chestPos, data.cachedRewardLoot);
            data.cachedRewardLoot.clear();
        }
    }

    private boolean checkLookoutPostCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
    ) {
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress()
                || progress.trackedEntityUuids().isEmpty();
        boolean structureDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress()
                || progress.trackedBlockPositions().isEmpty();

        if (!garrisonDone || !structureDone) {
            return false;
        }

        LookoutPostSiteData data = lookoutSiteMap.get(progress.missionInstanceId());
        if (data != null) {
            data.victorious = true;
            // Register all remaining tower blocks & intact reward chest for clean post-war PendingSalvageManager lifecycle
            Set<BlockPos> merged = new LinkedHashSet<>(progress.trackedBlockPositions());
            merged.addAll(data.allStructureBlocks);
            if (data.rewardChestPos != null && level.hasChunkAt(data.rewardChestPos)
                    && level.getBlockState(data.rewardChestPos).is(Blocks.CHEST)) {
                merged.add(data.rewardChestPos.immutable());
            }
            progress.trackedBlockPositions().clear();
            progress.trackedBlockPositions().addAll(merged);
            Set<BlockPos> fullMerged = new LinkedHashSet<>(progress.structureBlockPositions());
            fullMerged.addAll(merged);
            progress.structureBlockPositions().clear();
            progress.structureBlockPositions().addAll(fullMerged);
        }

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.lookout_post_neutralized").getString()
        );
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
    }

    @Override
    public boolean onEntityKilled(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            Faction mobFaction,
            String mobRoleName,
            Mob mob
    ) {
        if (progress == null || progress.isCompleted()) return false;
        if (mob != null && progress.trackedEntityUuids().remove(mob.getUUID())) {
            if (progress.missionType() == MissionType.MOUNTAIN_LOOKOUT_POST) {
                if (progress.currentProgress() < progress.targetProgress()) {
                    progress.incrementProgress();
                }
                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();

                if (!checkLookoutPostCompletion(level, regionX, regionZ, subX, subZ, progress)) {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
                return true;
            }
            if (progress.missionType() == MissionType.MOUNTAIN_RIDGE_CAMP) {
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
                            Component.translatable("chat.warfront.mission.ridge_camp_neutralized").getString()
                    );
                    ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
                } else {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
                return true;
            }
            if (progress.missionType() == MissionType.MOUNTAIN_BEACON_BASTION) {
                if (progress.currentProgress() < progress.targetProgress()) {
                    progress.incrementProgress();
                }
                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();

                if (!checkBeaconBastionCompletion(level, regionX, regionZ, subX, subZ, progress, null)) {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
                return true;
            }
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
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos pos,
            BlockState state,
            ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) return false;

        if (progress.missionType() == MissionType.MOUNTAIN_LOOKOUT_POST) {
            LookoutPostSiteData data = lookoutSiteMap.get(progress.missionInstanceId());
            if (data != null && pos.equals(data.rewardChestPos)) {
                if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && !chest.isEmpty()) {
                    List<ItemStack> items = snapshotChestItems(level, pos);
                    chest.clearContent();
                    data.cachedRewardLoot.clear();
                    data.chestLootDropped = true;
                    dropProtectedChestLoot(level, pos, items);
                }
                return true;
            }

            if (progress.trackedBlockPositions().remove(pos)) {
                progress.incrementSecondaryProgress();
                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();

                if (!checkLookoutPostCompletion(level, regionX, regionZ, subX, subZ, progress)) {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
                return true;
            }
            return false;
        }

        if (progress.missionType() == MissionType.MOUNTAIN_RIDGE_CAMP) {
            if (!state.is(Blocks.CHEST)) {
                progress.trackedBlockPositions().remove(pos);
            }
            return false;
        }

        if (progress.missionType() == MissionType.MOUNTAIN_BEACON_BASTION) {
            if (progress.trackedBlockPositions().contains(pos) || state.is(Blocks.REDSTONE_BLOCK)) {
                BeaconSiteData bData = beaconSiteMap.get(progress.missionInstanceId());
                if (progress.trackedBlockPositions().contains(pos)
                        || (bData != null && bData.beaconCorePositions.contains(pos))) {
                    handleBeaconFloodLightDestroyed(level, regionX, regionZ, subX, subZ, progress, pos, player);
                    return true;
                }
            }
            return false;
        }

        if (progress.missionType() == MissionType.MOUNTAIN_RIDGE_BATTERY) {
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
        return false;
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
    ) {
        LookoutPostSiteData data = lookoutSiteMap.remove(progress.missionInstanceId());
        RidgeCampSiteData campData = ridgeCampSiteMap.remove(progress.missionInstanceId());
        BeaconSiteData removedBeacon = beaconSiteMap.remove(progress.missionInstanceId());
        ridgeBatterySiteMap.remove(progress.missionInstanceId());
        if (removedBeacon != null) {
            syncBeaconSignalsToNearbyPlayers(level);
        }
        if (progress.missionType() == MissionType.MOUNTAIN_LOOKOUT_POST) {
            if (data != null && !data.victorious && data.rewardChestPos != null && level.hasChunkAt(data.rewardChestPos)) {
                if (level.getBlockEntity(data.rewardChestPos) instanceof ChestBlockEntity chest) {
                    chest.clearContent();
                }
            }
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            progress.setPhaseIndex(0);
            return;
        }
        if (progress.missionType() == MissionType.MOUNTAIN_RIDGE_CAMP) {
            if (campData != null && !campData.victorious) {
                for (BlockPos chestPos : campData.chestPositions) {
                    if (level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                        chest.clearContent();
                    }
                }
            }
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            progress.setPhaseIndex(0);
            return;
        }
        if (progress.missionType() == MissionType.MOUNTAIN_BEACON_BASTION) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            progress.setPhaseIndex(0);
            return;
        }

        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
