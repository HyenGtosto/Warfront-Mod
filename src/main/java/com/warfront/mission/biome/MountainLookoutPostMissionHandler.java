package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.ai.goal.ScoutReconGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerLegionnaireEntity;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.entity.PillagerWarriorEntity;
import com.warfront.entity.ai.goal.TowerCornerPatrolScoutGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.MountainMissionStructures;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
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
 * Objective handler for MOUNTAIN_LOOKOUT_POST (Easy).
 */
public final class MountainLookoutPostMissionHandler implements MissionObjectiveHandler {

    private static final MountainLookoutPostMissionHandler INSTANCE = new MountainLookoutPostMissionHandler();
    private final ConcurrentHashMap<UUID, LookoutPostSiteData> lookoutSiteMap = new ConcurrentHashMap<>();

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

    private MountainLookoutPostMissionHandler() {}

    public static MountainLookoutPostMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        lookoutSiteMap.clear();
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
        LookoutPostSiteData siteData = lookoutSiteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 14, 14,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            if (anchor == null) return;

            buildAndPopulateLookoutPost(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 14, 14,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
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
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        MountainMissionStructures.MountainLookoutPostResult res =
                MountainMissionStructures.buildMountainLookoutPostDetailed(level, anchor, snapshot);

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

        List<ItemStack> initialLoot = BiomeMissionSiteHelper.snapshotChestItems(level, res.rewardChestPos());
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
            ActiveSubRegionProgress progress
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
            BiomeMissionSiteHelper.stripWanderGoals(mob);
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
                    boolean isFighter = mob instanceof PillagerWarriorEntity
                            || mob instanceof PillagerLegionnaireEntity;
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, isFighter ? doorGuardPost : cabinCenter, 18.0D, 1.0D));
                }
            }
        }

        return new LookoutPostSiteData(
                anchor,
                rewardChestPos,
                allBlocks,
                balconyCorners,
                BiomeMissionSiteHelper.snapshotChestItems(level, rewardChestPos)
        );
    }

    private void spawnLookoutPostGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            MountainMissionStructures.MountainLookoutPostResult res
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
                if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                    BiomeMissionSiteHelper.stripWanderGoals(mob);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 18.0D, 1.0D));
                }
            }
        }

        // 1 Pillager Scout patrolling the exterior railing walkway corner-to-corner
        PillagerScoutEntity scout = ModEntities.PILLAGER_SCOUT.get().create(level);
        if (scout != null && !res.balconyCornerPositions().isEmpty()) {
            BlockPos startCorner = res.balconyCornerPositions().get(0);
            if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, scout, instanceId, rx, rz, sx, sz, progress, startCorner)) {
                BiomeMissionSiteHelper.stripWanderGoals(scout);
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

    private static void syncOrProtectLookoutRewardChest(ServerLevel level, LookoutPostSiteData data) {
        BlockPos chestPos = data.rewardChestPos;
        if (chestPos == null || !level.hasChunkAt(chestPos)) {
            return;
        }
        if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity) {
            data.cachedRewardLoot = BiomeMissionSiteHelper.snapshotChestItems(level, chestPos);
        } else if (!data.chestLootDropped) {
            data.chestLootDropped = true;
            BiomeMissionSiteHelper.dropProtectedChestLoot(level, chestPos, data.cachedRewardLoot);
            data.cachedRewardLoot.clear();
        }
    }

    private boolean checkLookoutPostCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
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
                Component.translatable("chat.warfront.mission.lookout_post_neutralized")
        );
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

        LookoutPostSiteData data = lookoutSiteMap.get(progress.missionInstanceId());
        if (data != null && pos.equals(data.rewardChestPos)) {
            if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && !chest.isEmpty()) {
                List<ItemStack> items = BiomeMissionSiteHelper.snapshotChestItems(level, pos);
                chest.clearContent();
                data.cachedRewardLoot.clear();
                data.chestLootDropped = true;
                BiomeMissionSiteHelper.dropProtectedChestLoot(level, pos, items);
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

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        LookoutPostSiteData data = lookoutSiteMap.remove(progress.missionInstanceId());
        if (data != null && !data.victorious && data.rewardChestPos != null && level.hasChunkAt(data.rewardChestPos)) {
            if (level.getBlockEntity(data.rewardChestPos) instanceof ChestBlockEntity chest) {
                chest.clearContent();
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
