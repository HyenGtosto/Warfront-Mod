package com.warfront.mission.biome;

import com.warfront.ai.goal.AdvanceToLocationGoal;
import com.warfront.ai.goal.TrenchGarrisonLeashGoal;
import com.warfront.block.SalvageMachineryBlock;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.PlainsTrenchRedoubtBuilder;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEncounterSpawner;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import com.warfront.spawn.SubregionPatrolManager;
import com.warfront.spawn.TerrainSpawnDoctrine;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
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
 * Objective handler for PLAINS_TRENCH_REDOUBT (Trenched Field Redoubt - Hard).
 * 3-stage multi-phase operation:
 * - Phase 1 (phaseIndex == 1): Dual concurrent objective:
 *   1) Eliminate all 17 strictly-contained defenders (Bunker Commander + Elite, 2 Mortar Pit Cannoneers,
 *      3 MG Pit Rapidbows, 2 Trench Rapidbows, 8 upgradeable Trench Marksmen).
 *   2) Destroy both Pillager Heavy Mortars (2 / 2).
 * - Phase 2 (phaseIndex == 2): 20-second fortification grace period to trap & barricade the trenches.
 * - Phase 3 (phaseIndex == 3): 90-second Hold Ground with abstract Defense Integrity (100% -> 0%),
 *   draining -1%/s per attacker physically inside any trench cell, pit, or central bunker, and disarming
 *   both Mortar Mounts for SALVAGED_MORTAR_CORE salvage upon victory.
 */
public final class PlainsTrenchRedoubtMissionHandler implements MissionObjectiveHandler {

    private static final PlainsTrenchRedoubtMissionHandler INSTANCE = new PlainsTrenchRedoubtMissionHandler();
    private static final int TOTAL_PHASE1_GARRISON = 17;
    private static final int TOTAL_MORTARS = 2;
    private static final int GRACE_SECONDS = 20;
    private static final int HOLDOUT_SECONDS = 90;
    private static final double PLAYER_CONTEST_RADIUS_SQ = 26.0D * 26.0D;

    private final ConcurrentHashMap<UUID, TrenchSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class TrenchSiteData {
        final BlockPos anchor;
        final List<BlockPos> remainingMortars;
        final List<BlockPos> mortarMountPositions;
        final List<BlockPos> rewardChestPositions;
        final List<BoundingBox> perimeterBoxes;
        final PlainsTrenchRedoubtBuilder.TrenchInteriorBounds interiorBounds;
        final List<BlockPos> assaultTargetPoints;
        final List<BlockPos> allStructureBlocks;
        final Set<UUID> phase1GarrisonUuids = ConcurrentHashMap.newKeySet();
        final Set<UUID> activeAssaultMobs = ConcurrentHashMap.newKeySet();
        final Map<BlockPos, List<ItemStack>> cachedChestLoot = new LinkedHashMap<>();
        final Set<BlockPos> droppedChestPositions = new LinkedHashSet<>();

        int defenseIntegrity = 100;
        int graceRemainingSeconds = GRACE_SECONDS;
        int holdoutRemainingSeconds = HOLDOUT_SECONDS;
        long lastHoldTickTime = Long.MIN_VALUE;
        long lastWaveSpawnTick = Long.MIN_VALUE;
        int assaultWaveCount = 0;
        boolean victorious = false;

        TrenchSiteData(
                BlockPos anchor,
                List<BlockPos> remainingMortars,
                List<BlockPos> mortarMountPositions,
                List<BlockPos> rewardChestPositions,
                List<BoundingBox> perimeterBoxes,
                PlainsTrenchRedoubtBuilder.TrenchInteriorBounds interiorBounds,
                List<BlockPos> assaultTargetPoints,
                List<BlockPos> allStructureBlocks
        ) {
            this.anchor = anchor;
            this.remainingMortars = new ArrayList<>(remainingMortars);
            this.mortarMountPositions = new ArrayList<>(mortarMountPositions);
            this.rewardChestPositions = new ArrayList<>(rewardChestPositions);
            this.perimeterBoxes = new ArrayList<>(perimeterBoxes);
            this.interiorBounds = interiorBounds;
            this.assaultTargetPoints = new ArrayList<>(assaultTargetPoints);
            this.allStructureBlocks = new ArrayList<>(allStructureBlocks);
        }
    }

    private PlainsTrenchRedoubtMissionHandler() {
    }

    public static PlainsTrenchRedoubtMissionHandler getInstance() {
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
        TrenchSiteData data = siteMap.get(instanceId);
        long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);

        if (!progress.temporaryStructuresBuilt()) {
            PlainsTrenchRedoubtBuilder.TrenchGraphLayout layout = PlainsTrenchRedoubtBuilder.generateGraph(
                    level, regionX, regionZ, subX, subZ, siteSeed,
                    TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, layout, progress, false, player);
            return;
        }

        if (data == null) {
            PlainsTrenchRedoubtBuilder.TrenchGraphLayout layout =
                    PlainsTrenchRedoubtBuilder.TrenchGraphLayout.fromCompoundTag(progress.siteLayoutData());
            if (layout == null) {
                layout = PlainsTrenchRedoubtBuilder.generateGraph(
                        level, regionX, regionZ, subX, subZ, siteSeed,
                        TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            }
            if (progress.phaseIndex() == 0) {
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, layout, progress, true, player);
            } else {
                data = rehydrateSiteData(level, layout, progress);
                siteMap.put(instanceId, data);
            }
            return;
        }

        long now = level.getGameTime();
        if (now % 10L == 0L) {
            syncOrProtectRewardChests(level, data);
        }

        // Phase 1: Dual objective (clear 17 defenders + destroy 2 mortars)
        if (progress.phaseIndex() <= 1) {
            if (now % 10L != 0L) {
                return;
            }
            data.phase1GarrisonUuids.removeIf(uuid -> {
                Entity e = level.getEntity(uuid);
                return e == null || !e.isAlive();
            });
            int garrisonKilled = Math.max(0, progress.targetProgress() - data.phase1GarrisonUuids.size());
            boolean changed = (garrisonKilled != progress.currentProgress());
            progress.setCurrentProgress(garrisonKilled);

            var mIt = data.remainingMortars.iterator();
            while (mIt.hasNext()) {
                BlockPos mPos = mIt.next();
                if (level.hasChunkAt(mPos) && !level.getBlockState(mPos).is(WarfrontBlocks.MORTAR.get())) {
                    mIt.remove();
                    progress.trackedBlockPositions().remove(mPos);
                    changed = true;
                    int destroyedCount = progress.secondaryTargetProgress() - data.remainingMortars.size();
                    progress.setSecondaryCurrentProgress(destroyedCount);
                    ActiveCampaignMissionManager.notifyAttackingPlayers(
                            level, regionX, regionZ,
                            Component.translatable("chat.warfront.mission.trench_mortar_destroyed",
                                    destroyedCount, progress.secondaryTargetProgress()));
                }
            }

            if (data.phase1GarrisonUuids.isEmpty() && data.remainingMortars.isEmpty()) {
                beginGracePeriod(level, regionX, regionZ, subX, subZ, progress, data, now);
            } else if (changed) {
                RegionData regions = RegionData.get(level);
                if (regions != null) regions.setDirty();
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return;
        }

        // 1 Hz update for Phase 2 Grace and Phase 3 Hold Ground
        if (data.lastHoldTickTime != Long.MIN_VALUE && (now - data.lastHoldTickTime) < 20L) {
            return;
        }
        data.lastHoldTickTime = now;

        if (progress.phaseIndex() == 2) {
            data.graceRemainingSeconds = Math.max(0, data.graceRemainingSeconds - 1);
            progress.setCurrentProgress(data.graceRemainingSeconds);
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (data.graceRemainingSeconds <= 0) {
                beginHoldoutPhase(level, regionX, regionZ, subX, subZ, progress, data, now);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return;
        }

        // Phase 3: 90s Hold Ground over exact Trench-Network Perimeter
        data.activeAssaultMobs.removeIf(uuid -> {
            Entity e = level.getEntity(uuid);
            return e == null || !e.isAlive();
        });

        boolean shouldSpawnWave = (now - data.lastWaveSpawnTick >= 500L)
                || (data.activeAssaultMobs.size() <= 1 && (now - data.lastWaveSpawnTick >= 120L));
        if (shouldSpawnWave) {
            spawnAllAroundAssaultWave(level, regionX, regionZ, subX, subZ, progress, data, now);
        }

        int invadersInside = 0;
        for (UUID mobUuid : data.activeAssaultMobs) {
            Entity e = level.getEntity(mobUuid);
            if (e != null && e.isAlive() && isInsideTrenchNetworkPerimeter(data.perimeterBoxes, e.blockPosition())) {
                invadersInside++;
            }
        }

        boolean playerContesting = false;
        for (ServerPlayer sp : level.players()) {
            if (sp.isAlive() && !sp.isSpectator()
                    && sp.distanceToSqr(data.anchor.getX(), data.anchor.getY(), data.anchor.getZ()) <= PLAYER_CONTEST_RADIUS_SQ) {
                playerContesting = true;
                break;
            }
        }

        if (invadersInside > 0) {
            data.defenseIntegrity = Math.max(0, data.defenseIntegrity - invadersInside);
        } else if (playerContesting && data.defenseIntegrity < 100) {
            data.defenseIntegrity = Math.min(100, data.defenseIntegrity + 1);
        }
        progress.setCurrentProgress(data.defenseIntegrity);

        if (data.defenseIntegrity <= 0) {
            ActiveCampaignMissionManager.failMission(
                    level, regionX, regionZ, subX, subZ, progress,
                    Component.translatable("log.warfront.mission.trench_overrun_reason"));
            siteMap.remove(instanceId);
            return;
        }

        if (data.defenseIntegrity <= 35 && player != null) {
            player.displayClientMessage(
                    Component.translatable("chat.warfront.mission.defense_integrity_critical", data.defenseIntegrity),
                    true);
        }

        data.holdoutRemainingSeconds = Math.max(0, data.holdoutRemainingSeconds - 1);
        progress.setSecondaryCurrentProgress(data.holdoutRemainingSeconds);

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();

        if (data.holdoutRemainingSeconds <= 0 && data.defenseIntegrity > 0) {
            completeTrenchVictory(level, regionX, regionZ, subX, subZ, progress, data);
        } else {
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
    }

    private static boolean isInsideTrenchNetworkPerimeter(List<BoundingBox> boxes, BlockPos pos) {
        if (pos == null) return false;
        for (BoundingBox box : boxes) {
            if (box.isInside(pos)) {
                return true;
            }
        }
        return false;
    }

    private long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 48192736L) ^ ((long) rz * 381927361L) ^ ((long) sx * 9187L) ^ ((long) sz * 582711L);
    }

    private void buildAndPopulateSite(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            PlainsTrenchRedoubtBuilder.TrenchGraphLayout layout,
            ActiveSubRegionProgress progress,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        MissionSiteSnapshot snapshot = isRetryRepair
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        PlainsTrenchRedoubtBuilder.TrenchRedoubtResult res =
                PlainsTrenchRedoubtBuilder.buildTrenchRedoubtDetailed(level, layout, snapshot);

        progress.setMissionSiteAnchor(res.anchor());
        progress.setSiteLayoutData(layout.toCompoundTag());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.mortarPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);
        progress.trackedEntityUuids().clear();

        TrenchSiteData data = new TrenchSiteData(
                res.anchor(),
                res.mortarPositions(),
                res.mortarMountPositions(),
                res.rewardChestPositions(),
                res.perimeterBoxes(),
                res.bounds(),
                res.assaultTargetPoints(),
                res.allStructureBlocks()
        );
        spawnPhase1Garrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res, data);

        for (BlockPos chestPos : res.rewardChestPositions()) {
            data.cachedChestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }
        siteMap.put(instanceId, data);

        int garrisonCount = Math.max(1, data.phase1GarrisonUuids.size());
        int mortarCount = Math.max(1, res.mortarPositions().size());
        progress.setTargetProgress(garrisonCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(mortarCount);
        progress.setSecondaryCurrentProgress(0);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.trench_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnPhase1Garrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            PlainsTrenchRedoubtBuilder.TrenchRedoubtResult res,
            TrenchSiteData data
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 60.0F;
        SquadUpgradeTracker marksmanUpgrades = new SquadUpgradeTracker(Math.max(1, res.trenchMarksmanSpawns().size()));
        PlainsTrenchRedoubtBuilder.TrenchInteriorBounds bounds = res.bounds();

        // 1. Central Bunker: 1 Commander + 1 Armored Elite
        spawnPhase1PostMob(level, ModEntities.PILLAGER_COMMANDER.get().create(level),
                instanceId, rx, rz, sx, sz, progress, data, res.commanderSpawn(),
                7.0D, "bunker", bounds.bunkerAndAdjBoxes());
        spawnPhase1PostMob(level, ModEntities.PILLAGER_ELITE.get().create(level),
                instanceId, rx, rz, sx, sz, progress, data, res.eliteSpawn(),
                7.0D, "bunker", bounds.bunkerAndAdjBoxes());

        // 2. Two Compact Mortar Pits: 1 Cannoneer per pit (2 total)
        for (int i = 0; i < res.cannoneerSpawns().size(); i++) {
            BlockPos cPos = res.cannoneerSpawns().get(i);
            List<BoundingBox> pitBounds = (i < res.cannoneerPitBoxes().size())
                    ? List.of(res.cannoneerPitBoxes().get(i))
                    : bounds.allInteriorBoxes();
            spawnPhase1PostMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, data, cPos, 4.0D, "pit", pitBounds);
        }

        // 3. MG Pit (3rd pit): 3 Pillager Rapidbows
        List<BoundingBox> mgBounds = (res.mgPitBox() != null)
                ? List.of(res.mgPitBox())
                : bounds.allInteriorBoxes();
        for (BlockPos rPos : res.mgPitRapidbowSpawns()) {
            spawnPhase1PostMob(level, ModEntities.PILLAGER_RAPIDBOW.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, data, rPos, 4.0D, "pit", mgBounds);
        }

        // 4. Trench Lines: 2 Pillager Rapidbows + 8 upgradeable Marksmen/Riflemen strictly inside corridors
        for (BlockPos rPos : res.trenchRapidbowSpawns()) {
            spawnPhase1PostMob(level, ModEntities.PILLAGER_RAPIDBOW.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, data, rPos,
                    7.0D, "trench_rapidbow", bounds.trenchAndBunkerBoxes());
        }
        for (BlockPos mPos : res.trenchMarksmanSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(
                    PillagerEnemyRole.RANGED, level, resistance, marksmanUpgrades);
            Mob mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            spawnPhase1PostMob(level, mob, instanceId, rx, rz, sx, sz, progress, data, mPos,
                    10.0D, "trench_marksman", bounds.allInteriorBoxes());
        }
    }

    private void spawnPhase1PostMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            TrenchSiteData data,
            BlockPos spot,
            double leashRadius,
            String trenchScope,
            List<BoundingBox> allowedBoxes
    ) {
        if (mob == null || spot == null) {
            return;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            var tag = mob.getPersistentData();
            tag.putInt("trenchPostX", spot.getX());
            tag.putInt("trenchPostY", spot.getY());
            tag.putInt("trenchPostZ", spot.getZ());
            tag.putDouble("trenchLeashRadius", leashRadius);
            tag.putString("trenchScope", trenchScope);
            TrenchGarrisonLeashGoal.attach(mob, spot, leashRadius, allowedBoxes, 1.10D);
            data.phase1GarrisonUuids.add(mob.getUUID());
        }
    }

    private void beginGracePeriod(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            TrenchSiteData data,
            long now
    ) {
        progress.setPhaseIndex(2);
        data.graceRemainingSeconds = GRACE_SECONDS;
        data.lastHoldTickTime = now;

        progress.setTargetProgress(GRACE_SECONDS);
        progress.setCurrentProgress(GRACE_SECONDS);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        level.playSound(null, data.anchor, SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 1.5F, 1.0F);
        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.trench_grace_start", GRACE_SECONDS));

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void beginHoldoutPhase(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            TrenchSiteData data,
            long now
    ) {
        progress.setPhaseIndex(3);
        data.defenseIntegrity = 100;
        data.holdoutRemainingSeconds = HOLDOUT_SECONDS;
        data.lastHoldTickTime = now;
        data.lastWaveSpawnTick = Long.MIN_VALUE;

        progress.setTargetProgress(100);
        progress.setCurrentProgress(100);
        progress.setSecondaryTargetProgress(HOLDOUT_SECONDS);
        progress.setSecondaryCurrentProgress(HOLDOUT_SECONDS);

        level.playSound(null, data.anchor, SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 2.0F, 0.85F);
        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.trench_assault_start", HOLDOUT_SECONDS));

        spawnAllAroundAssaultWave(level, regionX, regionZ, subX, subZ, progress, data, now);
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnAllAroundAssaultWave(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            TrenchSiteData data,
            long now
    ) {
        data.lastWaveSpawnTick = now;
        data.assaultWaveCount++;

        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(regionX, regionZ).resistance() : 60.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(6);

        int[][] dirs = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        int waveSize = 5 + (data.assaultWaveCount % 2); // 5 or 6 attackers per wave

        for (int i = 0; i < waveSize; i++) {
            int[] d = dirs[(i + data.assaultWaveCount) % dirs.length];
            int dist = 26 + level.random.nextInt(6);
            int spread = level.random.nextInt(15) - 7;
            int spawnX = data.anchor.getX() + d[0] * dist + (d[0] == 0 ? spread : 0);
            int spawnZ = data.anchor.getZ() + d[1] * dist + (d[1] == 0 ? spread : 0);

            int spawnY = EnemyEncounterSpawner.findDryLandSurfaceY(level, spawnX, spawnZ);
            if (spawnY == Integer.MIN_VALUE) {
                spawnY = data.anchor.getY();
            }

            Mob mob;
            if (i == waveSize - 1) {
                mob = ModEntities.PILLAGER_ELITE.get().create(level);
            } else if (i % 2 == 1) {
                Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
                mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            } else {
                Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
                mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_WARRIOR.get().create(level);
            }

            if (mob == null) continue;

            BlockPos spawnPos = new BlockPos(spawnX, spawnY, spawnZ);
            mob.moveTo(spawnX + 0.5D, spawnY, spawnZ + 0.5D, level.random.nextFloat() * 360.0F, 0.0F);
            EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(spawnPos), MobSpawnType.EVENT, null);
            mob.setPersistenceRequired();
            mob.getPersistentData().putBoolean("preventActiveDespawn", true);

            if (level.addFreshEntity(mob)) {
                mob.addTag("warfront_mission");
                mob.addTag("warfront_defense_invader");
                mob.getPersistentData().putBoolean("isMissionMob", true);
                mob.getPersistentData().putUUID("missionInstanceId", progress.missionInstanceId());
                mob.getPersistentData().putInt("originRegionX", regionX);
                mob.getPersistentData().putInt("originRegionZ", regionZ);
                mob.getPersistentData().putInt("originSubX", subX);
                mob.getPersistentData().putInt("originSubZ", subZ);
                mob.getPersistentData().putInt("faction", progress.targetFaction().id());

                BlockPos moveGoalTarget = data.anchor;
                if (!data.assaultTargetPoints.isEmpty()) {
                    moveGoalTarget = data.assaultTargetPoints.get(i % data.assaultTargetPoints.size());
                }
                mob.goalSelector.addGoal(1, new AdvanceToLocationGoal(mob, moveGoalTarget.getX(), moveGoalTarget.getZ(), 1.15D));

                progress.trackedEntityUuids().add(mob.getUUID());
                data.activeAssaultMobs.add(mob.getUUID());
            }
        }
    }

    private void completeTrenchVictory(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            TrenchSiteData data
    ) {
        data.victorious = true;

        for (BlockPos mountPos : data.mortarMountPositions) {
            SalvageMachineryBlock.disarm(level, mountPos);
        }

        Set<BlockPos> salvageTargets = new LinkedHashSet<>();
        for (BlockPos mountPos : data.mortarMountPositions) {
            if (mountPos != null && level.hasChunkAt(mountPos)
                    && level.getBlockState(mountPos).is(WarfrontBlocks.MORTAR_CANNON_MOUNT.get())) {
                salvageTargets.add(mountPos.immutable());
            }
        }
        for (BlockPos chestPos : data.rewardChestPositions) {
            if (chestPos != null && level.hasChunkAt(chestPos)
                    && level.getBlockState(chestPos).is(Blocks.CHEST)) {
                salvageTargets.add(chestPos.immutable());
            }
        }

        Set<BlockPos> fullStructure = new LinkedHashSet<>(progress.structureBlockPositions());
        fullStructure.addAll(data.allStructureBlocks);
        fullStructure.addAll(salvageTargets);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(salvageTargets);
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(fullStructure);

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.trench_secured"));
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
    }

    private TrenchSiteData rehydrateSiteData(
            ServerLevel level,
            PlainsTrenchRedoubtBuilder.TrenchGraphLayout layout,
            ActiveSubRegionProgress progress
    ) {
        List<BlockPos> remainingMortars = new ArrayList<>();
        List<BlockPos> mountPositions = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();
        List<BlockPos> targetPoints = new ArrayList<>();

        int cx = layout.cx();
        int cz = layout.cz();
        BlockPos anchor = progress.missionSiteAnchor();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        PlainsTrenchRedoubtBuilder.TrenchInteriorBounds bounds = PlainsTrenchRedoubtBuilder.computeBounds(layout);
        List<BoundingBox> perimeterBoxes = bounds.perimeterBoxes();

        for (PlainsTrenchRedoubtBuilder.TrenchNode node : layout.nodes()) {
            if (node.type() == PlainsTrenchRedoubtBuilder.NodeType.BUNKER) {
                if (anchor == null) {
                    anchor = new BlockPos(cx, node.groundY() + 1, cz).immutable();
                }
                targetPoints.add(anchor);
            }
        }
        for (BoundingBox cellBox : perimeterBoxes) {
            for (int x = cellBox.minX(); x <= cellBox.maxX(); x++) {
                for (int y = cellBox.minY(); y <= cellBox.maxY(); y++) {
                    for (int z = cellBox.minZ(); z <= cellBox.maxZ(); z++) {
                        BlockPos p = new BlockPos(x, y, z);
                        if (!level.hasChunkAt(p)) continue;
                        BlockState bs = level.getBlockState(p);
                        if (bs.isAir()) continue;
                        BlockPos imm = p.immutable();
                        mergedBlocks.add(imm);
                        if (bs.is(WarfrontBlocks.MORTAR.get())) {
                            remainingMortars.add(imm);
                        } else if (bs.is(WarfrontBlocks.MORTAR_CANNON_MOUNT.get())) {
                            mountPositions.add(imm);
                        } else if (bs.is(Blocks.CHEST)) {
                            chestPositions.add(imm);
                        }
                    }
                }
            }
        }
        if (anchor == null) {
            anchor = new BlockPos(cx, level.getMinBuildHeight() + 64, cz);
        }

        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);

        TrenchSiteData data = new TrenchSiteData(
                anchor,
                remainingMortars,
                mountPositions,
                chestPositions,
                perimeterBoxes,
                bounds,
                targetPoints,
                new ArrayList<>(mergedBlocks)
        );
        for (BlockPos chestPos : chestPositions) {
            data.cachedChestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) continue;
            if (mob.getTags().contains("warfront_defense_invader")) {
                data.activeAssaultMobs.add(uuid);
            } else {
                data.phase1GarrisonUuids.add(uuid);
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                var tag = mob.getPersistentData();
                BlockPos postPos = tag.contains("trenchPostX")
                        ? new BlockPos(tag.getInt("trenchPostX"), tag.getInt("trenchPostY"), tag.getInt("trenchPostZ"))
                        : mob.blockPosition();
                double radius = tag.contains("trenchLeashRadius") ? tag.getDouble("trenchLeashRadius") : 8.0D;
                String scope = tag.getString("trenchScope");
                List<BoundingBox> allowed = resolveAllowedBoxesForScope(scope, postPos, bounds);
                TrenchGarrisonLeashGoal.attach(mob, postPos, radius, allowed, 1.10D);
            }
        }

        if (progress.phaseIndex() == 2) {
            data.graceRemainingSeconds = Math.clamp(progress.currentProgress(), 1, GRACE_SECONDS);
        } else if (progress.phaseIndex() >= 3) {
            data.defenseIntegrity = Math.clamp(progress.currentProgress(), 1, 100);
            data.holdoutRemainingSeconds = Math.clamp(progress.secondaryCurrentProgress(), 1, HOLDOUT_SECONDS);
        }
        return data;
    }

    private static List<BoundingBox> resolveAllowedBoxesForScope(
            String scope,
            BlockPos postPos,
            PlainsTrenchRedoubtBuilder.TrenchInteriorBounds bounds
    ) {
        if ("bunker".equals(scope)) {
            return bounds.bunkerAndAdjBoxes();
        }
        if ("trench_rapidbow".equals(scope)) {
            return bounds.trenchAndBunkerBoxes();
        }
        if ("pit".equals(scope)) {
            for (BoundingBox box : bounds.pitBoxByCellKey().values()) {
                if (box.isInside(postPos)) {
                    return List.of(box);
                }
            }
            BoundingBox nearest = null;
            double bestDistSq = Double.MAX_VALUE;
            for (BoundingBox box : bounds.pitBoxByCellKey().values()) {
                double cx = (box.minX() + box.maxX()) * 0.5D;
                double cy = (box.minY() + box.maxY()) * 0.5D;
                double cz = (box.minZ() + box.maxZ()) * 0.5D;
                double dSq = postPos.distToCenterSqr(cx, cy, cz);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    nearest = box;
                }
            }
            if (nearest != null) {
                return List.of(nearest);
            }
        }
        return bounds.allInteriorBoxes();
    }

    private static void syncOrProtectRewardChests(ServerLevel level, TrenchSiteData data) {
        for (BlockPos chestPos : data.rewardChestPositions) {
            if (chestPos == null || !level.hasChunkAt(chestPos)) {
                continue;
            }
            if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity) {
                data.cachedChestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
            } else if (data.droppedChestPositions.add(chestPos)) {
                List<ItemStack> cached = data.cachedChestLoot.remove(chestPos);
                BiomeMissionSiteHelper.dropProtectedChestLoot(level, chestPos, cached);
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
        TrenchSiteData data = siteMap.get(progress.missionInstanceId());
        if (data == null) {
            return false;
        }
        UUID id = mob.getUUID();
        progress.trackedEntityUuids().remove(id);

        if (progress.phaseIndex() <= 1 && data.phase1GarrisonUuids.remove(id)) {
            int killed = Math.max(0, progress.targetProgress() - data.phase1GarrisonUuids.size());
            progress.setCurrentProgress(killed);

            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (data.phase1GarrisonUuids.isEmpty() && data.remainingMortars.isEmpty()) {
                beginGracePeriod(level, regionX, regionZ, subX, subZ, progress, data, level.getGameTime());
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
        }

        if (progress.phaseIndex() >= 3 && data.activeAssaultMobs.remove(id)) {
            if (data.defenseIntegrity < 100) {
                data.defenseIntegrity = Math.min(100, data.defenseIntegrity + 3);
                progress.setCurrentProgress(data.defenseIntegrity);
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
        if (progress == null || progress.isCompleted()) {
            return false;
        }
        TrenchSiteData data = siteMap.get(progress.missionInstanceId());
        if (data == null) {
            return false;
        }

        if (data.rewardChestPositions.contains(pos)) {
            if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && chest.getLootTable() != null) {
                chest.unpackLootTable(player);
            }
            if (data.droppedChestPositions.add(pos)) {
                List<ItemStack> items = BiomeMissionSiteHelper.snapshotChestItems(level, pos);
                BiomeMissionSiteHelper.dropProtectedChestLoot(level, pos, items);
                data.cachedChestLoot.remove(pos);
            }
            return true;
        }

        if (progress.phaseIndex() <= 1 && data.remainingMortars.remove(pos)) {
            progress.trackedBlockPositions().remove(pos);
            level.sendParticles(ParticleTypes.EXPLOSION, pos.getX() + 0.5D, pos.getY() + 1.0D, pos.getZ() + 0.5D, 4, 0.3D, 0.3D, 0.3D, 0.05D);
            int destroyed = progress.secondaryTargetProgress() - data.remainingMortars.size();
            progress.setSecondaryCurrentProgress(destroyed);

            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.trench_mortar_destroyed",
                            destroyed, progress.secondaryTargetProgress()));

            if (data.phase1GarrisonUuids.isEmpty() && data.remainingMortars.isEmpty()) {
                beginGracePeriod(level, regionX, regionZ, subX, subZ, progress, data, level.getGameTime());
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
        TrenchSiteData data = siteMap.remove(progress.missionInstanceId());
        if (data != null) {
            for (UUID attackerId : data.activeAssaultMobs) {
                progress.trackedEntityUuids().add(attackerId);
            }
            if (!data.victorious) {
                for (BlockPos chestPos : data.rewardChestPositions) {
                    if (chestPos != null && level.hasChunkAt(chestPos)
                            && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                        chest.setLootTable(null, 0L);
                        chest.clearContent();
                    }
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
