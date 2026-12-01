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
import com.warfront.mission.site.MissionTemplatePlacer;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import com.warfront.spawn.TerrainSpawnDoctrine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
        long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);

        if (!progress.temporaryStructuresBuilt()) {
            MissionSiteAnchorResolver.CrossSitePlacement placement =
                    resolveWellsPlacement(level, regionX, regionZ, subX, subZ, progress, siteSeed);
            if (placement == null) {
                return;
            }
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, placement, progress, false, player);
            return;
        }

        if (siteData == null) {
            MissionSiteAnchorResolver.CrossSitePlacement placement =
                    MissionSiteAnchorResolver.CrossSitePlacement.fromCompoundTag(progress.siteLayoutData());
            if (placement == null) {
                placement = resolveWellsPlacement(level, regionX, regionZ, subX, subZ, progress, siteSeed);
                if (placement == null) {
                    return;
                }
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, placement, progress, true, player);
            } else {
                siteData = rehydrateSiteData(level, placement, progress);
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

    private MissionSiteAnchorResolver.CrossSitePlacement resolveWellsPlacement(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            long siteSeed
    ) {
        var preferred = TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType());
        return MissionSiteAnchorResolver.resolveCrossSitePlacement(
                level, regionX, regionZ, subX, subZ, siteSeed,
                AridMissionStructures.WELLS_HUB_HALF,
                AridMissionStructures.WELLS_STABLE_SIZE, Direction.SOUTH, true,
                AridMissionStructures.WELLS_PAVILION_SIZE, Direction.SOUTH, false,
                preferred
        );
    }

    private long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 38271821L) ^ ((long) rz * 192837465L) ^ ((long) sx * 5281L) ^ ((long) sz * 619283L);
    }

    private void buildAndPopulateSite(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            MissionSiteAnchorResolver.CrossSitePlacement placement,
            ActiveSubRegionProgress progress,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        BlockPos anchor = placement.centerGround().above();
        progress.setMissionSiteAnchor(anchor);
        progress.setSiteLayoutData(placement.toCompoundTag());
        MissionSiteSnapshot snapshot = isRetryRepair
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        AridMissionStructures.WaterWellsResult res = AridMissionStructures.buildDesertWaterWellsDetailed(
                level, regionX, regionZ, subX, subZ, placement, snapshot);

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

        // 2. Camel Stables Front Marksmen (3) facing outward toward center plaza
        for (BlockPos spot : res.stableFrontMarksmanSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress, spot, 10.0D, res.stableFacingYaw());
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
                camel.moveTo(camelPos.getX() + 0.5D, camelPos.getY(), camelPos.getZ() + 0.5D, res.stableFacingYaw(), 0.0F);
                EventHooks.finalizeMobSpawn(camel, level, level.getCurrentDifficultyAt(camelPos), MobSpawnType.EVENT, null);
                camel.setYRot(res.stableFacingYaw());
                camel.setYHeadRot(res.stableFacingYaw());
                camel.yBodyRot = res.stableFacingYaw();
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
            MissionSiteAnchorResolver.CrossSitePlacement placement,
            ActiveSubRegionProgress progress
    ) {
        BlockPos anchor = placement.centerGround().above();
        AridMissionStructures.WaterWellsLayout layout = AridMissionStructures.computeWaterWellsLayout(placement);
        BlockPos stableOrigin = layout.stablePlaceOrigin();
        var stableRot = layout.stableRotation();
        BlockPos wellOrigin = layout.wellOrigin();

        Set<BlockPos> chestSet = new LinkedHashSet<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());

        // Scan rotated Camel Stable volume
        int sRotW = layout.stableRotatedSize().getX();
        int sRotD = layout.stableRotatedSize().getZ();
        for (int dx = 0; dx < sRotW; dx++) {
            for (int dz = 0; dz < sRotD; dz++) {
                for (int dy = 0; dy < AridMissionStructures.WELLS_STABLE_SIZE.getY(); dy++) {
                    BlockPos p = layout.stableMinCorner().offset(dx, dy, dz);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            mergedBlocks.add(imm);
                            if (bs.is(Blocks.CHEST)) {
                                chestSet.add(imm);
                            }
                        }
                    }
                }
            }
        }

        // Scan symmetrical Water Well Pavilion (skipping untouched exterior subsurface cells below groundY)
        for (int lx = 0; lx < AridMissionStructures.WELLS_PAVILION_SIZE.getX(); lx++) {
            for (int lz = 0; lz < AridMissionStructures.WELLS_PAVILION_SIZE.getZ(); lz++) {
                boolean inShaft = (lx >= 4 && lx <= 8 && lz >= 4 && lz <= 8);
                for (int ly = 0; ly < AridMissionStructures.WELLS_PAVILION_SIZE.getY(); ly++) {
                    if (ly < 3 && !inShaft) continue;
                    BlockPos p = wellOrigin.offset(lx, ly, lz);
                    if (level.hasChunkAt(p) && !level.getBlockState(p).isAir()) {
                        mergedBlocks.add(p.immutable());
                    }
                }
            }
        }

        List<BlockPos> rewardChestPositions = new ArrayList<>(chestSet);
        BlockPos towerRoofCenter = MissionTemplatePlacer.transformLocalPos(stableOrigin, 16, 9, 4, stableRot);
        List<BlockPos> towerRoofCorners = List.of(
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 15, 9, 3, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 17, 9, 3, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 17, 9, 5, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 15, 9, 5, stableRot)
        );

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
