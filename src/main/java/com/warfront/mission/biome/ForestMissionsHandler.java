package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.entity.ai.goal.CampPerimeterPatrolGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.MissionType;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.TemporaryStructureBuilder;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.MissionEntityTracker;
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
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for Dense Woodlands (Forest & Taiga) biome missions:
 * - FOREST_LOGGING_DEPOT (Easy)
 * - FOREST_HUNTING_STASH (Easy)
 * - FOREST_CANOPY_BLINDS (Hard)
 */
public final class ForestMissionsHandler implements MissionObjectiveHandler {

    private static final ForestMissionsHandler INSTANCE = new ForestMissionsHandler();

    private final Map<UUID, LoggingDepotSiteData> loggingDepotSiteMap = new ConcurrentHashMap<>();
    private final Map<UUID, HuntingStashSiteData> huntingStashSiteMap = new ConcurrentHashMap<>();

    private static final class HuntingStashSiteData {
        final BlockPos anchor;
        final List<BlockPos> remainingChests;
        final int totalChests;
        final List<BlockPos> allStructureBlocks;
        boolean victorious;

        HuntingStashSiteData(
                BlockPos anchor,
                List<BlockPos> remainingChests,
                int totalChests,
                List<BlockPos> allStructureBlocks
        ) {
            this.anchor = anchor;
            this.remainingChests = new ArrayList<>(remainingChests);
            this.totalChests = Math.max(1, totalChests);
            this.allStructureBlocks = new ArrayList<>(allStructureBlocks);
        }
    }

    private static final class LoggingDepotSiteData {
        final BlockPos anchor;
        final List<BlockPos> remainingMachinery;
        final int totalMachinery;
        final List<BlockPos> chestPositions;
        final List<BlockPos> allStructureBlocks;
        final Map<BlockPos, List<ItemStack>> cachedChestLoot = new HashMap<>();
        final Set<BlockPos> droppedChests = new LinkedHashSet<>();
        boolean victorious;

        LoggingDepotSiteData(
                BlockPos anchor,
                List<BlockPos> remainingMachinery,
                int totalMachinery,
                List<BlockPos> chestPositions,
                List<BlockPos> allStructureBlocks
        ) {
            this.anchor = anchor;
            this.remainingMachinery = new ArrayList<>(remainingMachinery);
            this.totalMachinery = Math.max(1, totalMachinery);
            this.chestPositions = new ArrayList<>(chestPositions);
            this.allStructureBlocks = new ArrayList<>(allStructureBlocks);
        }
    }

    private ForestMissionsHandler() {}

    public static ForestMissionsHandler getInstance() {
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
        if (type == MissionType.FOREST_LOGGING_DEPOT) {
            handleLoggingDepotInSubregion(level, regionX, regionZ, subX, subZ, progress, player);
            return;
        }
        if (type == MissionType.FOREST_HUNTING_STASH) {
            handleHuntingStashInSubregion(level, regionX, regionZ, subX, subZ, progress, player);
            return;
        }

        UUID instanceId = progress.missionInstanceId();
        if (progress.temporaryStructuresBuilt()) return;

        long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
        BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed);
        if (anchor == null) return;

        progress.setMissionSiteAnchor(anchor);
        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        TemporaryStructureBuilder.GenericStructureResult result;

        // FOREST_CANOPY_BLINDS
        result = TemporaryStructureBuilder.buildForestCanopyBlinds(level, anchor, snapshot);
        spawnSquad(level, instanceId, regionX, regionZ, subX, subZ, progress, anchor, 3, 3, 0, 0, 1);
        progress.setTargetProgress(1);

        progress.trackedBlockPositions().addAll(result.targetPositions());
        progress.setTemporaryStructuresBuilt(true);
        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void handleHuntingStashInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        HuntingStashSiteData data = huntingStashSiteMap.get(instanceId);

        if (data == null) {
            if (!progress.temporaryStructuresBuilt()) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 28, 28);
                if (anchor == null) return;
                buildAndPopulateHuntingStash(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
                return;
            }

            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 28, 28);
                if (anchor == null) return;
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateHuntingStash(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                data = rehydrateHuntingStashSiteData(level, anchor, progress);
                huntingStashSiteMap.put(instanceId, data);
            }
            return;
        }

        // Verify tracked stash chests remain intact (catches explosions / indirect destruction)
        boolean changed = false;
        var it = data.remainingChests.iterator();
        while (it.hasNext()) {
            BlockPos chestPos = it.next();
            if (level.hasChunkAt(chestPos) && !level.getBlockState(chestPos).is(Blocks.CHEST)) {
                it.remove();
                progress.trackedBlockPositions().remove(chestPos);
                changed = true;
            }
        }
        if (changed) {
            progress.setCurrentProgress(Math.min(progress.targetProgress(), data.totalChests - data.remainingChests.size()));
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (!checkHuntingStashCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private void buildAndPopulateHuntingStash(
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
        TemporaryStructureBuilder.ForestHuntingStashResult res =
                TemporaryStructureBuilder.buildForestHuntingStashDetailed(level, anchor, snapshot);

        int chestCount = Math.max(1, res.chestPositions().size());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.chestPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.setTargetProgress(chestCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        spawnHuntingStashGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, anchor, res);

        huntingStashSiteMap.put(instanceId, new HuntingStashSiteData(
                anchor,
                res.chestPositions(),
                chestCount,
                res.allStructureBlocks()
        ));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.hunting_stash_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private HuntingStashSiteData rehydrateHuntingStashSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
    ) {
        List<BlockPos> remainingChests = new ArrayList<>();
        for (BlockPos cp : progress.trackedBlockPositions()) {
            if (!level.hasChunkAt(cp) || level.getBlockState(cp).is(Blocks.CHEST)) {
                remainingChests.add(cp.immutable());
            }
        }

        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();
        for (int x = -15; x <= 15; x++) {
            for (int z = -15; z <= 10; z++) {
                for (int y = -2; y <= 8; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (level.hasChunkAt(p) && !level.getBlockState(p).isAir()) {
                        mergedBlocks.add(p.immutable());
                    }
                }
            }
        }
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);

        List<UUID> garrisonUuids = new ArrayList<>(progress.trackedEntityUuids());
        for (UUID uuid : garrisonUuids) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) continue;
            stripWanderGoals(mob);
            if (mob.getTags().contains("hunting_stash_west_patrol") || mob.getTags().contains("hunting_stash_east_patrol")) {
                boolean hasPatrolGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof CampPerimeterPatrolGoal);
                if (!hasPatrolGoal) {
                    int startIdx = mob.getTags().contains("hunting_stash_west_patrol") ? 6 : 2;
                    mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                            mob, anchor, 14.0D, 28.0D, startIdx, garrisonUuids));
                }
            } else {
                boolean hasGuardGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGuardGoal) {
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), 14.0D, 1.05D));
                }
            }
        }

        int totalChests = Math.max(24, progress.targetProgress());
        return new HuntingStashSiteData(anchor, remainingChests, totalChests, new ArrayList<>(mergedBlocks));
    }

    private void spawnHuntingStashGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            BlockPos anchor,
            TemporaryStructureBuilder.ForestHuntingStashResult res
    ) {
        List<Mob> spawnedWestPatrol = new ArrayList<>();
        List<Mob> spawnedEastPatrol = new ArrayList<>();

        // 1. Six Door Guards (2 Warriors flanking each shack entrance)
        for (BlockPos spot : res.doorGuardSpawnPositions()) {
            Mob warrior = ModEntities.PILLAGER_WARRIOR.get().create(level);
            if (warrior != null && placeMissionMobAtExactPos(level, warrior, instanceId, rx, rz, sx, sz, progress, spot)) {
                stripWanderGoals(warrior);
                warrior.goalSelector.addGoal(1, new MissionPostGuardGoal(warrior, spot, 14.0D, 1.05D));
            }
        }

        // 2. Two Opposing Perimeter Patrol Groups (3 Marksmen each = 6 patrollers)
        List<BlockPos> westSpots = res.westPatrolSpawnPositions();
        for (BlockPos spot : westSpots) {
            Mob mob = ModEntities.PILLAGER_MARKSMAN.get().create(level);
            if (mob != null && placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                mob.addTag("hunting_stash_west_patrol");
                stripWanderGoals(mob);
                spawnedWestPatrol.add(mob);
            }
        }

        List<BlockPos> eastSpots = res.eastPatrolSpawnPositions();
        for (BlockPos spot : eastSpots) {
            Mob mob = ModEntities.PILLAGER_MARKSMAN.get().create(level);
            if (mob != null && placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                mob.addTag("hunting_stash_east_patrol");
                stripWanderGoals(mob);
                spawnedEastPatrol.add(mob);
            }
        }

        List<UUID> allGarrisonUuids = new ArrayList<>(progress.trackedEntityUuids());
        int[][] formationOffsets = new int[][] { {0, 0}, {-1, 1}, {1, -1}, {-1, -1}, {1, 1} };
        for (int i = 0; i < spawnedWestPatrol.size(); i++) {
            int[] off = formationOffsets[i % formationOffsets.length];
            Mob mob = spawnedWestPatrol.get(i);
            mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                    mob, anchor.offset(off[0], 0, off[1]), 14.0D, 28.0D, 6, allGarrisonUuids));
        }
        for (int i = 0; i < spawnedEastPatrol.size(); i++) {
            int[] off = formationOffsets[i % formationOffsets.length];
            Mob mob = spawnedEastPatrol.get(i);
            mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                    mob, anchor.offset(off[0], 0, off[1]), 14.0D, 28.0D, 2, allGarrisonUuids));
        }
    }

    private boolean checkHuntingStashCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        HuntingStashSiteData data = huntingStashSiteMap.get(progress.missionInstanceId());
        boolean chestsDone = progress.currentProgress() >= progress.targetProgress()
                || (data != null && data.remainingChests.isEmpty());
        if (!chestsDone) {
            return false;
        }
        if (data != null) {
            data.victorious = true;
            Set<BlockPos> fullMerged = new LinkedHashSet<>(progress.structureBlockPositions());
            fullMerged.addAll(data.allStructureBlocks);
            progress.structureBlockPositions().clear();
            progress.structureBlockPositions().addAll(fullMerged);
        }

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.hunting_stash_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.hunting_stash_neutralized").getString()
            );
        }
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
    }

    private void handleLoggingDepotInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        LoggingDepotSiteData data = loggingDepotSiteMap.get(instanceId);

        if (data == null) {
            if (!progress.temporaryStructuresBuilt()) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 23, 21);
                if (anchor == null) return;
                buildAndPopulateLoggingDepot(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
                return;
            }

            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 23, 21);
                if (anchor == null) return;
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateLoggingDepot(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                data = rehydrateLoggingDepotSiteData(level, anchor, progress);
                loggingDepotSiteMap.put(instanceId, data);
            }
            return;
        }

        // Sync or drop protected reward chest contents if broken/burned during combat
        syncOrProtectLoggingDepotChests(level, data);

        // Verify tracked wood-processing machinery blocks remain intact (catches explosions / indirect destruction)
        boolean changed = false;
        var it = data.remainingMachinery.iterator();
        while (it.hasNext()) {
            BlockPos mPos = it.next();
            if (level.hasChunkAt(mPos) && !isWoodProcessingMachinery(level.getBlockState(mPos))) {
                it.remove();
                progress.trackedBlockPositions().remove(mPos);
                changed = true;
            }
        }
        if (changed) {
            progress.setCurrentProgress(Math.min(progress.targetProgress(), data.totalMachinery - data.remainingMachinery.size()));
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (!checkLoggingDepotCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private void buildAndPopulateLoggingDepot(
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
        TemporaryStructureBuilder.ForestLoggingDepotResult res =
                TemporaryStructureBuilder.buildForestLoggingDepotDetailed(level, anchor, snapshot);

        int machineryCount = Math.max(1, res.woodProcessingPositions().size());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.woodProcessingPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        // Primary Objective: Destroy Wood Processing Blocks (0 / 6)
        progress.setTargetProgress(machineryCount);
        progress.setCurrentProgress(0);

        // Secondary Objective: Eliminate Woodworker Warriors (0 / 7)
        progress.trackedEntityUuids().clear();
        spawnLoggingDepotWoodworkers(level, instanceId, regionX, regionZ, subX, subZ, progress, res.woodworkerSpawnPositions());
        int woodworkerCount = Math.max(1, progress.trackedEntityUuids().size());
        progress.setSecondaryTargetProgress(woodworkerCount);
        progress.setSecondaryCurrentProgress(0);

        LoggingDepotSiteData siteData = new LoggingDepotSiteData(
                anchor,
                res.woodProcessingPositions(),
                machineryCount,
                res.chestPositions(),
                res.allStructureBlocks()
        );
        for (BlockPos chestPos : res.chestPositions()) {
            siteData.cachedChestLoot.put(chestPos, snapshotChestItems(level, chestPos));
        }
        loggingDepotSiteMap.put(instanceId, siteData);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.logging_depot_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private LoggingDepotSiteData rehydrateLoggingDepotSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY() - 1;
        int bz = anchor.getZ();

        List<BlockPos> expectedMachinery = List.of(
                new BlockPos(bx - 3, by + 1, bz + 1),
                new BlockPos(bx - 2, by + 1, bz),
                new BlockPos(bx - 3, by + 1, bz - 2),
                new BlockPos(bx - 1, by + 1, bz - 3),
                new BlockPos(bx + 2, by + 1, bz - 3),
                new BlockPos(bx + 3, by + 1, bz - 2)
        );
        List<BlockPos> remainingMachinery = new ArrayList<>();
        for (BlockPos mp : expectedMachinery) {
            if (!level.hasChunkAt(mp) || isWoodProcessingMachinery(level.getBlockState(mp))) {
                remainingMachinery.add(mp.immutable());
            }
        }

        List<BlockPos> chestPositions = List.of(
                new BlockPos(bx + 2, by + 1, bz + 1),
                new BlockPos(bx + 2, by + 1, bz + 2)
        );

        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int x = -11; x <= 11; x++) {
            for (int z = -7; z <= 11; z++) {
                for (int y = 0; y <= 9; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (level.hasChunkAt(p) && !level.getBlockState(p).isAir()) {
                        mergedBlocks.add(p.immutable());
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

        int totalMachinery = Math.max(6, progress.targetProgress());
        LoggingDepotSiteData siteData = new LoggingDepotSiteData(
                anchor,
                remainingMachinery,
                totalMachinery,
                chestPositions,
                new ArrayList<>(mergedBlocks)
        );
        for (BlockPos chestPos : chestPositions) {
            siteData.cachedChestLoot.put(chestPos, snapshotChestItems(level, chestPos));
        }
        return siteData;
    }

    private void spawnLoggingDepotWoodworkers(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            List<BlockPos> spawnSpots
    ) {
        for (BlockPos spot : spawnSpots) {
            Mob warrior = ModEntities.PILLAGER_WARRIOR.get().create(level);
            if (warrior != null && placeMissionMobAtExactPos(level, warrior, instanceId, rx, rz, sx, sz, progress, spot)) {
                stripWanderGoals(warrior);
                warrior.goalSelector.addGoal(1, new MissionPostGuardGoal(warrior, spot, 16.0D, 1.05D));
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
        net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(
                mob, level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
        mob.setPersistenceRequired();
        mob.getPersistentData().putBoolean("preventActiveDespawn", true);
        if (level.addFreshEntity(mob)) {
            mob.addTag("warfront_mission");
            mob.getPersistentData().putBoolean("isMissionMob", true);
            mob.getPersistentData().putUUID("missionInstanceId", instanceId);
            MissionEntityTracker.registerMissionMob(mob, instanceId, rx, rz, sx, sz, progress.targetFaction());
            progress.trackedEntityUuids().add(mob.getUUID());
            return true;
        }
        return false;
    }

    private static boolean isWoodProcessingMachinery(BlockState state) {
        return state.is(Blocks.STONECUTTER)
                || state.is(Blocks.BLAST_FURNACE)
                || state.is(Blocks.CRAFTING_TABLE);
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
        if (items == null || items.isEmpty()) return;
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

    private static void syncOrProtectLoggingDepotChests(ServerLevel level, LoggingDepotSiteData data) {
        for (BlockPos chestPos : data.chestPositions) {
            if (chestPos == null || !level.hasChunkAt(chestPos)) continue;
            if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity) {
                data.cachedChestLoot.put(chestPos, snapshotChestItems(level, chestPos));
            } else if (data.droppedChests.add(chestPos)) {
                List<ItemStack> cached = data.cachedChestLoot.remove(chestPos);
                dropProtectedChestLoot(level, chestPos, cached);
            }
        }
    }

    private boolean checkLoggingDepotCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        LoggingDepotSiteData data = loggingDepotSiteMap.get(progress.missionInstanceId());
        boolean machineryDone = progress.currentProgress() >= progress.targetProgress()
                || (data != null && data.remainingMachinery.isEmpty());
        boolean woodworkersDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress()
                || progress.trackedEntityUuids().isEmpty();

        if (!machineryDone || !woodworkersDone) {
            return false;
        }

        if (data != null) {
            data.victorious = true;
            Set<BlockPos> merged = new LinkedHashSet<>(progress.trackedBlockPositions());
            merged.addAll(data.allStructureBlocks);
            for (BlockPos chestPos : data.chestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos) && level.getBlockState(chestPos).is(Blocks.CHEST)) {
                    merged.add(chestPos.immutable());
                }
            }
            progress.trackedBlockPositions().clear();
            progress.trackedBlockPositions().addAll(merged);
            Set<BlockPos> fullMerged = new LinkedHashSet<>(progress.structureBlockPositions());
            fullMerged.addAll(merged);
            progress.structureBlockPositions().clear();
            progress.structureBlockPositions().addAll(fullMerged);
        }

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.logging_depot_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.logging_depot_neutralized").getString()
            );
        }
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
    }

    private void spawnSquad(ServerLevel level, UUID instanceId, int rx, int rz, int sx, int sz,
                            ActiveCampaignMissionManager.ActiveSubRegionProgress progress, BlockPos anchor,
                            int marksmen, int warriors, int ironclads, int commanders, int elites) {
        for (int i = 0; i < marksmen; i++) spawnMob(level, ModEntities.PILLAGER_MARKSMAN.get().create(level), instanceId, rx, rz, sx, sz, progress, anchor);
        for (int i = 0; i < warriors; i++) spawnMob(level, ModEntities.PILLAGER_WARRIOR.get().create(level), instanceId, rx, rz, sx, sz, progress, anchor);
        for (int i = 0; i < ironclads; i++) spawnMob(level, ModEntities.PILLAGER_IRONCLAD.get().create(level), instanceId, rx, rz, sx, sz, progress, anchor);
        for (int i = 0; i < commanders; i++) spawnMob(level, ModEntities.PILLAGER_COMMANDER.get().create(level), instanceId, rx, rz, sx, sz, progress, anchor);
        for (int i = 0; i < elites; i++) spawnMob(level, ModEntities.PILLAGER_ELITE.get().create(level), instanceId, rx, rz, sx, sz, progress, anchor);
    }

    private void spawnMob(ServerLevel level, Mob mob, UUID instanceId, int rx, int rz, int sx, int sz,
                          ActiveCampaignMissionManager.ActiveSubRegionProgress progress, BlockPos anchor) {
        if (mob == null) return;
        mob.moveTo(anchor.getX() + 0.5D + (level.random.nextDouble() - 0.5D) * 4.0D,
                anchor.getY() + 1.0D,
                anchor.getZ() + 0.5D + (level.random.nextDouble() - 0.5D) * 4.0D,
                level.random.nextFloat() * 360.0F, 0.0F);
        net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(anchor), MobSpawnType.EVENT, null);
        if (level.addFreshEntity(mob)) {
            mob.addTag("warfront_mission");
            mob.getPersistentData().putBoolean("isMissionMob", true);
            mob.getPersistentData().putUUID("missionInstanceId", instanceId);
            MissionEntityTracker.registerMissionMob(mob, instanceId, rx, rz, sx, sz, progress.targetFaction());
            progress.trackedEntityUuids().add(mob.getUUID());
        }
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
            if (progress.missionType() == MissionType.FOREST_LOGGING_DEPOT) {
                if (progress.secondaryCurrentProgress() < progress.secondaryTargetProgress()) {
                    progress.incrementSecondaryProgress();
                }
                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();

                if (!checkLoggingDepotCompletion(level, regionX, regionZ, subX, subZ, progress, null)) {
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

        if (progress.missionType() == MissionType.FOREST_LOGGING_DEPOT) {
            LoggingDepotSiteData data = loggingDepotSiteMap.get(progress.missionInstanceId());
            if (data != null && data.chestPositions.contains(pos)) {
                if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && !chest.isEmpty()) {
                    List<ItemStack> items = snapshotChestItems(level, pos);
                    chest.clearContent();
                    data.cachedChestLoot.remove(pos);
                    data.droppedChests.add(pos);
                    dropProtectedChestLoot(level, pos, items);
                }
                return true;
            }

            boolean removedFromData = data != null && data.remainingMachinery.remove(pos);
            boolean removedFromTracked = progress.trackedBlockPositions().remove(pos);
            if (removedFromData || removedFromTracked) {
                level.playSound(null, pos, SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR, SoundSource.BLOCKS, 0.9F, 1.1F);
                level.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 6, 0.2D, 0.2D, 0.2D, 0.02D);

                if (data != null) {
                    progress.setCurrentProgress(Math.min(progress.targetProgress(), data.totalMachinery - data.remainingMachinery.size()));
                } else if (progress.currentProgress() < progress.targetProgress()) {
                    progress.incrementProgress();
                }

                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();

                if (!checkLoggingDepotCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
                return true;
            }
            return false;
        }

        if (progress.missionType() == MissionType.FOREST_HUNTING_STASH) {
            HuntingStashSiteData data = huntingStashSiteMap.get(progress.missionInstanceId());
            boolean removedFromData = data != null && data.remainingChests.remove(pos);
            boolean removedFromTracked = progress.trackedBlockPositions().remove(pos);
            if (removedFromData || removedFromTracked) {
                level.playSound(null, pos, SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR, SoundSource.BLOCKS, 0.9F, 1.0F);
                level.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 5, 0.2D, 0.2D, 0.2D, 0.02D);

                if (data != null) {
                    progress.setCurrentProgress(Math.min(progress.targetProgress(), data.totalChests - data.remainingChests.size()));
                } else if (progress.currentProgress() < progress.targetProgress()) {
                    progress.incrementProgress();
                }

                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();

                if (!checkHuntingStashCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
                return true;
            }
            return false;
        }

        if (progress.trackedBlockPositions().remove(pos)) {
            level.playSound(null, pos, SoundEvents.ANVIL_DESTROY, SoundSource.BLOCKS, 1.2F, 1.1F);
            level.sendParticles(ParticleTypes.EXPLOSION, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 3, 0.2D, 0.2D, 0.2D, 0.05D);

            progress.incrementProgress();
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (progress.currentProgress() >= progress.targetProgress() || progress.trackedBlockPositions().isEmpty()) {
                dropRewards(level, progress.missionSiteAnchor(), progress.missionType());
                ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
        }
        return false;
    }

    private void dropRewards(ServerLevel level, BlockPos anchor, MissionType type) {
        if (anchor == null) return;
        double x = anchor.getX() + 0.5D;
        double y = anchor.getY() + 1.2D;
        double z = anchor.getZ() + 0.5D;

        if (type == MissionType.FOREST_CANOPY_BLINDS) {
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.CURED_SIEGE_TIMBER.get(), 8)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.GIANT_BOLT_BUNDLE.get(), 4)));
            level.addFreshEntity(new ItemEntity(level, x, y, z, new ItemStack(WarfrontBlocks.REINFORCED_REDOUBT_PLATE.get())));
        }
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveCampaignMissionManager.ActiveSubRegionProgress progress
    ) {
        LoggingDepotSiteData depotData = loggingDepotSiteMap.remove(progress.missionInstanceId());
        HuntingStashSiteData stashData = huntingStashSiteMap.remove(progress.missionInstanceId());
        if (progress.missionType() == MissionType.FOREST_LOGGING_DEPOT) {
            if (depotData != null && !depotData.victorious) {
                for (BlockPos chestPos : depotData.chestPositions) {
                    if (level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                        chest.clearContent();
                    }
                }
            }
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            progress.setPhaseIndex(0);
            return;
        }
        if (progress.missionType() == MissionType.FOREST_HUNTING_STASH) {
            if (stashData != null && !stashData.victorious) {
                for (BlockPos chestPos : stashData.remainingChests) {
                    if (level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                        chest.clearContent();
                    }
                }
            }
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            progress.setPhaseIndex(0);
            return;
        }

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity ent = level.getEntity(uuid);
            if (ent != null && ent.isAlive()) ent.discard();
            MissionEntityTracker.unregisterMissionMob(uuid);
        }
        progress.trackedEntityUuids().clear();
    }
}
