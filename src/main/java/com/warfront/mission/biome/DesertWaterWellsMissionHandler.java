package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.ai.goal.ScoutReconGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.entity.ai.goal.TowerCornerPatrolScoutGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.AridMissionStructures;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import com.warfront.spawn.TerrainSpawnDoctrine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.EventHooks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for DESERT_WATER_WELLS (Desert / Badlands Water Wells - Easy).
 * - Victory Trigger: Destroy 50% of the Water Well Pavilion structure blocks.
 * - Garrison (8 defenders):
 *   - 4 Pillager Warriors stationed in the 4 Water Well corner bastions.
 *   - 3 Pillager Marksmen stationed in front of the Camel Stables.
 *   - 1 Pillager Scout patrolling corner-to-corner on the Camel Stable Tower roof.
 * - Ambient: 2 Camels inside Stalls 1 & 3 (not tracked as combat targets).
 */
public final class DesertWaterWellsMissionHandler implements MissionObjectiveHandler {

    private static final DesertWaterWellsMissionHandler INSTANCE = new DesertWaterWellsMissionHandler();
    private static final double WELL_DESTRUCTION_THRESHOLD_RATIO = 0.50D;
    private static final String TAG_AMBIENT_CAMEL = "warfront_mission_ambient";

    private final ConcurrentHashMap<UUID, WaterWellsSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class WaterWellsSiteData {
        final BlockPos anchor;
        final List<BlockPos> rewardChestPositions;
        final List<BlockPos> allStructureBlocks;
        final List<BlockPos> towerRoofCorners;
        final BlockPos towerRoofCenter;
        final List<UUID> ambientCamelUuids;
        final Map<BlockPos, List<ItemStack>> cachedRewardLoot;
        final Set<BlockPos> droppedChestPositions = new LinkedHashSet<>();
        boolean victorious;

        WaterWellsSiteData(
                BlockPos anchor,
                List<BlockPos> rewardChestPositions,
                List<BlockPos> allStructureBlocks,
                List<BlockPos> towerRoofCorners,
                BlockPos towerRoofCenter,
                List<UUID> ambientCamelUuids,
                Map<BlockPos, List<ItemStack>> cachedRewardLoot
        ) {
            this.anchor = anchor;
            this.rewardChestPositions = rewardChestPositions;
            this.allStructureBlocks = allStructureBlocks;
            this.towerRoofCorners = towerRoofCorners;
            this.towerRoofCenter = towerRoofCenter;
            this.ambientCamelUuids = ambientCamelUuids;
            this.cachedRewardLoot = cachedRewardLoot;
        }
    }

    private DesertWaterWellsMissionHandler() {
    }

    public static DesertWaterWellsMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        siteMap.clear();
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
        WaterWellsSiteData siteData = siteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 34, 16,
                    TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
            );
            if (anchor == null) {
                return;
            }
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                        level, regionX, regionZ, subX, subZ, siteSeed, 34, 16,
                        TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
                );
                if (anchor == null) {
                    return;
                }
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                siteData = rehydrateSiteData(level, anchor, progress);
                siteMap.put(instanceId, siteData);
            }
            return;
        }

        if (level.getGameTime() % 10L != 0L) {
            return;
        }

        syncOrProtectRewardChest(level, siteData);

        if (!progress.trackedBlockPositions().isEmpty()) {
            List<BlockPos> destroyed = new ArrayList<>();
            for (BlockPos pos : progress.trackedBlockPositions()) {
                if (!level.hasChunkAt(pos)) {
                    continue;
                }
                BlockState bs = level.getBlockState(pos);
                if (bs.isAir() || bs.is(Blocks.FIRE) || bs.is(Blocks.SOUL_FIRE) || bs.is(Blocks.WATER)) {
                    destroyed.add(pos);
                }
            }
            if (!destroyed.isEmpty()) {
                progress.trackedBlockPositions().removeAll(destroyed);
                progress.addProgress(destroyed.size());

                RegionData regions = RegionData.get(level);
                if (regions != null) {
                    regions.setDirty();
                }

                if (!checkCompletion(level, regionX, regionZ, subX, subZ, progress)) {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
            }
        }
    }

    private long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 38271821L) ^ ((long) rz * 192837465L) ^ ((long) sx * 5281L) ^ ((long) sz * 619283L);
    }

    private void buildAndPopulateSite(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        progress.setMissionSiteAnchor(anchor);
        MissionSiteSnapshot snapshot = isRetryRepair
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        AridMissionStructures.WaterWellsResult res = AridMissionStructures.buildDesertWaterWellsDetailed(
                level, regionX, regionZ, subX, subZ, anchor, snapshot);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.wellDestructibleBlocks());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        int requiredDestruction = Math.max(1,
                (int) Math.ceil(res.wellDestructibleBlocks().size() * WELL_DESTRUCTION_THRESHOLD_RATIO));
        progress.setTargetProgress(requiredDestruction);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        List<UUID> ambientCamels = new ArrayList<>();
        spawnGarrisonAndCamels(level, instanceId, regionX, regionZ, subX, subZ, progress, res, ambientCamels);

        Map<BlockPos, List<ItemStack>> initialLoot = new LinkedHashMap<>();
        for (BlockPos chestPos : res.rewardChestPositions()) {
            initialLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }
        siteMap.put(instanceId, new WaterWellsSiteData(
                anchor,
                res.rewardChestPositions(),
                res.allStructureBlocks(),
                res.towerRoofScoutCorners(),
                res.towerRoofCenter(),
                ambientCamels,
                initialLoot
        ));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.water_wells_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnGarrisonAndCamels(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            AridMissionStructures.WaterWellsResult res,
            List<UUID> ambientCamels
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(7);

        // 1. Water Well Corner Warriors (4): 1 in each bastion corner
        float[] cornerYaws = new float[] { 135.0F, -135.0F, 45.0F, -45.0F };
        List<BlockPos> cornerSpots = res.wellCornerWarriorSpawns();
        for (int i = 0; i < cornerSpots.size(); i++) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        cornerSpots.get(i), 8.0D, cornerYaws[i % cornerYaws.length]);
            }
        }

        // 2. Camel Stables Front Marksmen (3) facing outward (South)
        for (BlockPos spot : res.stableFrontMarksmanSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress, spot, 10.0D, 0.0F);
            }
        }

        // 3. Camel Stable Tower Roof Scout (1): corner-to-corner quadrant scanner (same as Lookout Post)
        PillagerScoutEntity scout = ModEntities.PILLAGER_SCOUT.get().create(level);
        if (scout != null && !res.towerRoofScoutCorners().isEmpty()) {
            BlockPos startCorner = res.towerRoofScoutCorners().get(0);
            if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                    level, scout, instanceId, rx, rz, sx, sz, progress, startCorner)) {
                BiomeMissionSiteHelper.stripWanderGoals(scout);
                scout.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
                scout.goalSelector.addGoal(1, new TowerCornerPatrolScoutGoal(
                        scout,
                        res.towerRoofScoutCorners(),
                        res.towerRoofCenter(),
                        progress.trackedEntityUuids()
                ));
            }
        }

        // 4. 2 Ambient Camels inside Stalls 1 & 3 (excluded from trackedEntityUuids / combat)
        for (BlockPos camelPos : res.camelSpawns()) {
            Camel camel = EntityType.CAMEL.create(level);
            if (camel != null) {
                camel.moveTo(camelPos.getX() + 0.5D, camelPos.getY(), camelPos.getZ() + 0.5D, 0.0F, 0.0F);
                EventHooks.finalizeMobSpawn(camel, level, level.getCurrentDifficultyAt(camelPos), MobSpawnType.EVENT, null);
                camel.setPersistenceRequired();
                camel.addTag(TAG_AMBIENT_CAMEL);
                if (level.addFreshEntity(camel)) {
                    ambientCamels.add(camel.getUUID());
                }
            }
        }
    }

    private void spawnPostMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos spot,
            double leashRadius,
            float yaw
    ) {
        if (mob == null || spot == null) {
            return;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            mob.setYRot(yaw);
            mob.setYHeadRot(yaw);
            mob.yBodyRot = yaw;
            mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, leashRadius, 1.0D));
        }
    }

    private WaterWellsSiteData rehydrateSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int groundY = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockPos stableOrigin = new BlockPos(bx - 20, groundY, bz - 5);
        List<BlockPos> rewardChestPositions = List.of(
                stableOrigin.offset(18, 2, 2).immutable(),
                stableOrigin.offset(18, 2, 3).immutable()
        );
        BlockPos towerRoofCenter = stableOrigin.offset(16, 9, 4);
        List<BlockPos> towerRoofCorners = List.of(
                stableOrigin.offset(15, 9, 3),
                stableOrigin.offset(17, 9, 3),
                stableOrigin.offset(17, 9, 5),
                stableOrigin.offset(15, 9, 5)
        );

        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int dx = -21; dx <= 18; dx++) {
            for (int dz = -7; dz <= 8; dz++) {
                for (int dy = 0; dy <= 13; dy++) {
                    BlockPos p = new BlockPos(bx + dx, groundY + dy, bz + dz);
                    if (level.hasChunkAt(p) && !level.getBlockState(p).isAir()) {
                        mergedBlocks.add(p.immutable());
                    }
                }
            }
        }
        // Targeted sweep for the 5x5 underground water well shaft (wellOrigin = bx+5, groundY-3, bz-6; local x,z in 4..8, y in 0..2)
        for (int dx = 9; dx <= 13; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -3; dy <= -1; dy++) {
                    BlockPos p = new BlockPos(bx + dx, groundY + dy, bz + dz);
                    if (level.hasChunkAt(p) && !level.getBlockState(p).isAir()) {
                        mergedBlocks.add(p.immutable());
                    }
                }
            }
        }
        List<BlockPos> allBlocks = new ArrayList<>(mergedBlocks);
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(allBlocks);

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            if (mob instanceof PillagerScoutEntity scout) {
                scout.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
                boolean hasCornerGoal = scout.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof TowerCornerPatrolScoutGoal);
                if (!hasCornerGoal) {
                    scout.goalSelector.addGoal(1, new TowerCornerPatrolScoutGoal(
                            scout, towerRoofCorners, towerRoofCenter, progress.trackedEntityUuids()));
                }
            } else {
                boolean hasGuardGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGuardGoal) {
                    double leash = (mob.getType() == ModEntities.PILLAGER_MARKSMAN.get()) ? 10.0D : 8.0D;
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), leash, 1.0D));
                }
            }
        }

        Map<BlockPos, List<ItemStack>> chestLoot = new LinkedHashMap<>();
        for (BlockPos chestPos : rewardChestPositions) {
            chestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }
        return new WaterWellsSiteData(
                anchor,
                rewardChestPositions,
                allBlocks,
                towerRoofCorners,
                towerRoofCenter,
                new ArrayList<>(),
                chestLoot
        );
    }

    private static void syncOrProtectRewardChest(ServerLevel level, WaterWellsSiteData data) {
        for (BlockPos chestPos : data.rewardChestPositions) {
            if (chestPos == null || !level.hasChunkAt(chestPos)) {
                continue;
            }
            if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity) {
                data.cachedRewardLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
            } else if (data.droppedChestPositions.add(chestPos)) {
                List<ItemStack> cached = data.cachedRewardLoot.remove(chestPos);
                BiomeMissionSiteHelper.dropProtectedChestLoot(level, chestPos, cached);
            }
        }
    }

    private boolean checkCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        if (progress.currentProgress() < progress.targetProgress()
                && !progress.trackedBlockPositions().isEmpty()) {
            return false;
        }

        WaterWellsSiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null) {
            data.victorious = true;
            Set<BlockPos> merged = new LinkedHashSet<>(progress.trackedBlockPositions());
            merged.addAll(data.allStructureBlocks);
            for (BlockPos chestPos : data.rewardChestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos)
                        && level.getBlockState(chestPos).is(Blocks.CHEST)) {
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

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.water_wells_destroyed")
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
        if (progress == null || progress.isCompleted() || mob == null) {
            return false;
        }
        return progress.trackedEntityUuids().remove(mob.getUUID());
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
        if (progress == null || progress.isCompleted()) {
            return false;
        }

        WaterWellsSiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null && data.rewardChestPositions.contains(pos)) {
            if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && chest.getLootTable() != null) {
                chest.unpackLootTable(player);
            }
            if (data.droppedChestPositions.add(pos)) {
                List<ItemStack> items = BiomeMissionSiteHelper.snapshotChestItems(level, pos);
                BiomeMissionSiteHelper.dropProtectedChestLoot(level, pos, items);
                data.cachedRewardLoot.remove(pos);
            }
            return true;
        }

        if (progress.trackedBlockPositions().remove(pos)) {
            progress.incrementProgress();
            level.playSound(null, pos, SoundEvents.STONE_BREAK, SoundSource.BLOCKS, 0.9F, 0.9F);
            level.sendParticles(ParticleTypes.CRIT, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 4, 0.2D, 0.2D, 0.2D, 0.03D);

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (!checkCompletion(level, regionX, regionZ, subX, subZ, progress)) {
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
        WaterWellsSiteData data = siteMap.remove(progress.missionInstanceId());
        if (data != null && !data.victorious) {
            for (BlockPos chestPos : data.rewardChestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos)
                        && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
            for (UUID camelId : data.ambientCamelUuids) {
                Entity camel = level.getEntity(camelId);
                if (camel != null) {
                    camel.discard();
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
