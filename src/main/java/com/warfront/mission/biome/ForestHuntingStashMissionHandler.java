package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.ai.goal.CampPerimeterPatrolGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.ForestMissionStructures;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for FOREST_HUNTING_STASH (Easy).
 */
public final class ForestHuntingStashMissionHandler implements MissionObjectiveHandler {

    private static final ForestHuntingStashMissionHandler INSTANCE = new ForestHuntingStashMissionHandler();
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

    private ForestHuntingStashMissionHandler() {}

    public static ForestHuntingStashMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        huntingStashSiteMap.clear();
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
        HuntingStashSiteData data = huntingStashSiteMap.get(instanceId);

        if (data == null) {
            if (!progress.temporaryStructuresBuilt()) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                List<BlockPos> shackSpots = MissionSiteAnchorResolver.resolveMultipleDryLandAnchors(
                        level, regionX, regionZ, subX, subZ, siteSeed, 3, 8, 8, 14, 34,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                if (shackSpots.isEmpty()) return;
                buildAndPopulateHuntingStash(level, regionX, regionZ, subX, subZ, progress, shackSpots, false, player);
                return;
            }

            BlockPos anchor = progress.missionSiteAnchor();
            if (progress.phaseIndex() == 0) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                List<BlockPos> shackSpots = MissionSiteAnchorResolver.resolveMultipleDryLandAnchors(
                        level, regionX, regionZ, subX, subZ, siteSeed, 3, 8, 8, 14, 34,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                if (shackSpots.isEmpty()) {
                    if (anchor == null) return;
                    shackSpots = List.of(anchor);
                }
                buildAndPopulateHuntingStash(level, regionX, regionZ, subX, subZ, progress, shackSpots, true, player);
            } else {
                if (anchor == null) {
                    long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                    anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 8, 8,
                            com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                    if (anchor == null) return;
                    progress.setMissionSiteAnchor(anchor);
                }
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
            ActiveSubRegionProgress progress,
            List<BlockPos> shackSpots,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        ForestMissionStructures.ForestHuntingStashResult res =
                ForestMissionStructures.buildForestHuntingStashDetailed(level, shackSpots, snapshot);
        BlockPos centroid = res.anchor();
        progress.setMissionSiteAnchor(centroid);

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
        spawnHuntingStashGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, centroid, res);

        huntingStashSiteMap.put(instanceId, new HuntingStashSiteData(
                centroid,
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
            ActiveSubRegionProgress progress
    ) {
        List<BlockPos> remainingChests = new ArrayList<>();
        for (BlockPos cp : progress.trackedBlockPositions()) {
            if (!level.hasChunkAt(cp) || level.getBlockState(cp).is(Blocks.CHEST)) {
                remainingChests.add(cp.immutable());
            }
        }

        List<BlockPos> structureBlocks = new ArrayList<>(progress.structureBlockPositions());
        List<UUID> garrisonUuids = new ArrayList<>(progress.trackedEntityUuids());
        for (UUID uuid : garrisonUuids) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) continue;
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            if (mob.getTags().contains("hunting_stash_west_patrol") || mob.getTags().contains("hunting_stash_east_patrol")) {
                boolean hasPatrolGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof CampPerimeterPatrolGoal);
                if (!hasPatrolGoal) {
                    int startIdx = mob.getTags().contains("hunting_stash_west_patrol") ? 6 : 2;
                    mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                            mob, anchor, 16.0D, 32.0D, startIdx, garrisonUuids));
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
        return new HuntingStashSiteData(anchor, remainingChests, totalChests, structureBlocks);
    }

    private void spawnHuntingStashGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            ForestMissionStructures.ForestHuntingStashResult res
    ) {
        List<Mob> spawnedWestPatrol = new ArrayList<>();
        List<Mob> spawnedEastPatrol = new ArrayList<>();

        // 1. Six Door Guards (2 Warriors flanking each shack entrance)
        for (BlockPos spot : res.doorGuardSpawnPositions()) {
            Mob warrior = ModEntities.PILLAGER_WARRIOR.get().create(level);
            if (warrior != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, warrior, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(warrior);
                warrior.goalSelector.addGoal(1, new MissionPostGuardGoal(warrior, spot, 14.0D, 1.05D));
            }
        }

        // 2. Two Opposing Perimeter Patrol Groups (3 Marksmen each = 6 patrollers)
        List<BlockPos> westSpots = res.westPatrolSpawnPositions();
        for (BlockPos spot : westSpots) {
            Mob mob = ModEntities.PILLAGER_MARKSMAN.get().create(level);
            if (mob != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                mob.addTag("hunting_stash_west_patrol");
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                spawnedWestPatrol.add(mob);
            }
        }

        List<BlockPos> eastSpots = res.eastPatrolSpawnPositions();
        for (BlockPos spot : eastSpots) {
            Mob mob = ModEntities.PILLAGER_MARKSMAN.get().create(level);
            if (mob != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                mob.addTag("hunting_stash_east_patrol");
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                spawnedEastPatrol.add(mob);
            }
        }

        List<UUID> allGarrisonUuids = new ArrayList<>(progress.trackedEntityUuids());
        int[][] formationOffsets = new int[][] { {0, 0}, {-1, 1}, {1, -1}, {-1, -1}, {1, 1} };
        double patrolRadius = res.perimeterRadius();
        double maxLeash = Math.max(28.0D, patrolRadius + 14.0D);
        for (int i = 0; i < spawnedWestPatrol.size(); i++) {
            int[] off = formationOffsets[i % formationOffsets.length];
            Mob mob = spawnedWestPatrol.get(i);
            mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                    mob, anchor.offset(off[0], 0, off[1]), patrolRadius, maxLeash, 6, allGarrisonUuids));
        }
        for (int i = 0; i < spawnedEastPatrol.size(); i++) {
            int[] off = formationOffsets[i % formationOffsets.length];
            Mob mob = spawnedEastPatrol.get(i);
            mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                    mob, anchor.offset(off[0], 0, off[1]), patrolRadius, maxLeash, 2, allGarrisonUuids));
        }
    }

    private boolean checkHuntingStashCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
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
                    Component.translatable("chat.warfront.mission.hunting_stash_neutralized")
            );
        }
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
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

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        HuntingStashSiteData stashData = huntingStashSiteMap.remove(progress.missionInstanceId());
        if (stashData != null && !stashData.victorious) {
            for (BlockPos chestPos : stashData.remainingChests) {
                if (level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
