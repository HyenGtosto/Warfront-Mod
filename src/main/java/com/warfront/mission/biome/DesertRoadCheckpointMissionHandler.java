package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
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
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for DESERT_ROAD_CHECKPOINT (Sand / Badlands Road Checkpoint - Easy).
 * MULTI_PHASE (2 sequential phases):
 * - Phase 1: Eliminate all 9 initial garrison defenders (rooftops, 2nd-floor hut windows, and road path).
 * - Phase Transition: Alarm horn sounds and matching 9-unit reinforcement squads deploy from both road passages.
 * - Phase 2 / Victory Trigger: Eliminate all spawned reinforcement units.
 */
public final class DesertRoadCheckpointMissionHandler implements MissionObjectiveHandler {

    private static final DesertRoadCheckpointMissionHandler INSTANCE = new DesertRoadCheckpointMissionHandler();
    private static final int INITIAL_GARRISON_COUNT = 9;

    private final ConcurrentHashMap<UUID, CheckpointSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class CheckpointSiteData {
        final BlockPos anchor;
        final List<BlockPos> chestPositions;
        final List<BlockPos> allStructureBlocks;
        final BlockPos westApproachPos;
        final BlockPos eastApproachPos;
        boolean victorious;

        CheckpointSiteData(
                BlockPos anchor,
                List<BlockPos> chestPositions,
                List<BlockPos> allStructureBlocks,
                BlockPos westApproachPos,
                BlockPos eastApproachPos
        ) {
            this.anchor = anchor;
            this.chestPositions = chestPositions;
            this.allStructureBlocks = allStructureBlocks;
            this.westApproachPos = westApproachPos;
            this.eastApproachPos = eastApproachPos;
        }
    }

    private DesertRoadCheckpointMissionHandler() {
    }

    public static DesertRoadCheckpointMissionHandler getInstance() {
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
        CheckpointSiteData siteData = siteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 21, 27,
                    TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
            );
            if (anchor == null) {
                return;
            }
            buildAndPopulateCheckpoint(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                        level, regionX, regionZ, subX, subZ, siteSeed, 21, 27,
                        TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
                );
                if (anchor == null) {
                    return;
                }
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateCheckpoint(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                siteData = rehydrateSiteData(level, anchor, progress);
                siteMap.put(instanceId, siteData);
            }
            return;
        }

        // Periodic fallback sweep every 20 ticks to catch environmental deaths or despawned tracked mobs
        if (level.getGameTime() % 20L != 0L) {
            return;
        }

        boolean removedAny = false;
        Iterator<UUID> it = progress.trackedEntityUuids().iterator();
        while (it.hasNext()) {
            Entity e = level.getEntity(it.next());
            if (e != null && !e.isAlive()) {
                it.remove();
                if (progress.currentProgress() < progress.targetProgress()) {
                    progress.incrementProgress();
                }
                removedAny = true;
            }
        }

        if (removedAny || progress.trackedEntityUuids().isEmpty()) {
            if (progress.phaseIndex() <= 1 && (progress.trackedEntityUuids().isEmpty()
                    || progress.currentProgress() >= progress.targetProgress())) {
                triggerPhase2Reinforcements(level, regionX, regionZ, subX, subZ, progress, siteData);
            } else if (progress.phaseIndex() >= 2 && (progress.trackedEntityUuids().isEmpty()
                    || progress.currentProgress() >= progress.targetProgress())) {
                completeCheckpointMission(level, regionX, regionZ, subX, subZ, progress, siteData);
            } else if (removedAny) {
                RegionData regions = RegionData.get(level);
                if (regions != null) {
                    regions.setDirty();
                }
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 38271821L) ^ ((long) rz * 192837465L) ^ ((long) sx * 5281L) ^ ((long) sz * 619283L);
    }

    private void buildAndPopulateCheckpoint(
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

        AridMissionStructures.RoadCheckpointResult res = AridMissionStructures.buildDesertRoadCheckpointDetailed(
                level, regionX, regionZ, subX, subZ, anchor, snapshot);

        progress.trackedBlockPositions().clear();
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.trackedEntityUuids().clear();
        spawnInitialGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);
        int garrisonTarget = progress.trackedEntityUuids().isEmpty()
                ? INITIAL_GARRISON_COUNT
                : progress.trackedEntityUuids().size();

        progress.setTargetProgress(garrisonTarget);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        siteMap.put(instanceId, new CheckpointSiteData(
                anchor,
                res.chestPositions(),
                res.allStructureBlocks(),
                res.westApproachPos(),
                res.eastApproachPos()
        ));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.road_checkpoint_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnInitialGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            AridMissionStructures.RoadCheckpointResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(INITIAL_GARRISON_COUNT);
        float[] facingRoadYaws = new float[] { 0.0F, 180.0F };

        // 1. Rooftop Ranged Sentries (2): 1 atop each hut roof facing across the road
        List<BlockPos> roofSpots = res.roofMarksmanSpawns();
        for (int i = 0; i < roofSpots.size(); i++) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        roofSpots.get(i), 2.5D, facingRoadYaws[i % facingRoadYaws.length]);
            }
        }

        // 2. Inside-Hut 2nd-Floor Window Ranged Sentries (2): 1 inside each hut upper story
        List<BlockPos> windowSpots = res.hutWindowMarksmanSpawns();
        for (int i = 0; i < windowSpots.size(); i++) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        windowSpots.get(i), 2.5D, facingRoadYaws[i % facingRoadYaws.length]);
            }
        }

        // 3. Road-Path Ranged Sentries (2) covering both open wall passages
        float[] pathYaws = new float[] { 90.0F, -90.0F };
        List<BlockPos> pathSpots = res.pathMarksmanSpawns();
        for (int i = 0; i < pathSpots.size(); i++) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        pathSpots.get(i), 9.0D, pathYaws[i % pathYaws.length]);
            }
        }

        // 4. Road-Path Warriors (3) holding the central corridor
        for (BlockPos spot : res.groundWarriorSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        spot, 12.0D, level.random.nextFloat() * 360.0F);
            }
        }
    }

    private void triggerPhase2Reinforcements(
            ServerLevel level,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            CheckpointSiteData data
    ) {
        if (progress.phaseIndex() >= 2) {
            return;
        }
        progress.setPhaseIndex(2);
        progress.setCurrentProgress(0);
        progress.trackedEntityUuids().clear();

        BlockPos anchor = data.anchor;
        level.playSound(null, anchor.above(6), SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(2).value(), SoundSource.HOSTILE, 16.0F, 1.0F);
        level.playSound(null, anchor.above(6), SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 16.0F, 0.9F);

        ActiveCampaignMissionManager.notifyAttackingPlayersActionbar(
                level, rx, rz, Component.translatable("chat.warfront.mission.road_checkpoint_reinforcements"));

        UUID instanceId = progress.missionInstanceId();
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(INITIAL_GARRISON_COUNT);

        // Two reinforcement squads (5 West + 4 East = 9 total matching Phase 1 garrison: 3 Fighters + 6 Ranged)
        spawnReinforcementSquad(level, instanceId, rx, rz, sx, sz, progress,
                data.westApproachPos, anchor, -90.0F, resistance, upgradeTracker,
                new PillagerEnemyRole[] {
                        PillagerEnemyRole.FIGHTER,
                        PillagerEnemyRole.FIGHTER,
                        PillagerEnemyRole.RANGED,
                        PillagerEnemyRole.RANGED,
                        PillagerEnemyRole.RANGED
                });
        spawnReinforcementSquad(level, instanceId, rx, rz, sx, sz, progress,
                data.eastApproachPos, anchor, 90.0F, resistance, upgradeTracker,
                new PillagerEnemyRole[] {
                        PillagerEnemyRole.FIGHTER,
                        PillagerEnemyRole.RANGED,
                        PillagerEnemyRole.RANGED,
                        PillagerEnemyRole.RANGED
                });

        int reinforcementCount = progress.trackedEntityUuids().isEmpty()
                ? INITIAL_GARRISON_COUNT
                : progress.trackedEntityUuids().size();
        progress.setTargetProgress(reinforcementCount);

        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, rx, rz, sx, sz, progress);
    }

    private void spawnReinforcementSquad(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos approachCenter,
            BlockPos rallyAnchor,
            float initialYaw,
            float resistance,
            SquadUpgradeTracker upgradeTracker,
            PillagerEnemyRole[] roles
    ) {
        int[][] offsets = new int[][] { {0, 0}, {0, -2}, {0, 2}, {-2, -1}, {-2, 1} };

        Player nearestPlayer = level.getNearestPlayer(
                rallyAnchor.getX() + 0.5D, rallyAnchor.getY(), rallyAnchor.getZ() + 0.5D, 56.0D, false);

        for (int i = 0; i < roles.length; i++) {
            int[] off = offsets[i % offsets.length];
            int wx = approachCenter.getX() + off[0];
            int wz = approachCenter.getZ() + off[1];
            int surfaceY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
            int spawnY = (surfaceY != Integer.MIN_VALUE) ? surfaceY : rallyAnchor.getY();
            BlockPos spawnPos = new BlockPos(wx, spawnY, wz);

            Entity created = EnemyEntityResolver.resolvePillagerRole(roles[i], level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                if (spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos, 14.0D, initialYaw, rallyAnchor, 1.15D)) {
                    if (nearestPlayer != null && !nearestPlayer.isCreative() && !nearestPlayer.isSpectator()) {
                        mob.setTarget(nearestPlayer);
                    }
                }
            }
        }
    }

    private boolean spawnPostMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos spot,
            double leashRadius,
            float yaw
    ) {
        return spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress, spot, leashRadius, yaw, spot, 1.0D);
    }

    private boolean spawnPostMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos spawnPos,
            double leashRadius,
            float yaw,
            BlockPos guardAnchor,
            double returnSpeed
    ) {
        if (mob == null || spawnPos == null) {
            return false;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            mob.setYRot(yaw);
            mob.setYHeadRot(yaw);
            mob.yBodyRot = yaw;
            mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, guardAnchor, leashRadius, returnSpeed));
            return true;
        }
        return false;
    }

    private CheckpointSiteData rehydrateSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int groundY = anchor.getY() - 1;
        int bz = anchor.getZ();

        List<BlockPos> chestPositions = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int dx = -14; dx <= 14; dx++) {
            for (int dz = -14; dz <= 14; dz++) {
                for (int dy = -3; dy <= 10; dy++) {
                    BlockPos p = new BlockPos(bx + dx, groundY + dy, bz + dz);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState bs = level.getBlockState(p);
                    if (!bs.isAir()) {
                        mergedBlocks.add(p.immutable());
                        if (bs.is(Blocks.CHEST)) {
                            chestPositions.add(p.immutable());
                        }
                    }
                }
            }
        }
        List<BlockPos> allBlocks = new ArrayList<>(mergedBlocks);
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(allBlocks);

        boolean inPhase2 = progress.phaseIndex() >= 2;
        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGuardGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGuardGoal) {
                BlockPos guardAnchor = inPhase2 ? anchor : mob.blockPosition();
                double leash = inPhase2 ? 14.0D : (mob.getY() >= groundY + 4 ? 2.5D : 12.0D);
                double speed = inPhase2 ? 1.15D : 1.0D;
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, guardAnchor, leash, speed));
            }
        }

        return new CheckpointSiteData(
                anchor,
                chestPositions,
                allBlocks,
                new BlockPos(bx - 18, groundY + 1, bz),
                new BlockPos(bx + 18, groundY + 1, bz)
        );
    }

    private boolean completeCheckpointMission(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            CheckpointSiteData data
    ) {
        if (data != null) {
            data.victorious = true;
            Set<BlockPos> merged = new LinkedHashSet<>(data.allStructureBlocks);
            for (BlockPos chestPos : data.chestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos) && level.getBlockState(chestPos).is(Blocks.CHEST)) {
                    merged.add(chestPos.immutable());
                }
            }
            progress.trackedBlockPositions().clear();
            progress.trackedBlockPositions().addAll(merged);
            progress.structureBlockPositions().clear();
            progress.structureBlockPositions().addAll(merged);
        }

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.road_checkpoint_cleared")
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
        if (progress.trackedEntityUuids().remove(mob.getUUID())) {
            if (progress.currentProgress() < progress.targetProgress()) {
                progress.incrementProgress();
            }

            CheckpointSiteData data = siteMap.get(progress.missionInstanceId());
            if (data == null && progress.missionSiteAnchor() != null) {
                data = rehydrateSiteData(level, progress.missionSiteAnchor(), progress);
                siteMap.put(progress.missionInstanceId(), data);
            }

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            boolean waveCleared = progress.currentProgress() >= progress.targetProgress()
                    || progress.trackedEntityUuids().isEmpty();
            if (waveCleared) {
                if (progress.phaseIndex() <= 1 && data != null) {
                    triggerPhase2Reinforcements(level, regionX, regionZ, subX, subZ, progress, data);
                } else {
                    completeCheckpointMission(level, regionX, regionZ, subX, subZ, progress, data);
                }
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
        if (progress == null || progress.isCompleted()) {
            return false;
        }

        CheckpointSiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null && data.chestPositions.contains(pos)) {
            if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && chest.getLootTable() != null) {
                chest.unpackLootTable(player);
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
        CheckpointSiteData data = siteMap.remove(progress.missionInstanceId());
        if (data != null && !data.victorious) {
            for (BlockPos chestPos : data.chestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
