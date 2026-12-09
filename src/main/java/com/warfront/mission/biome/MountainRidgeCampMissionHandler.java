package com.warfront.mission.biome;

import com.warfront.ai.goal.CampPerimeterPatrolGoal;
import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.ai.goal.ScoutReconGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.MountainMissionStructures;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEncounterSpawner;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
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
 * Objective handler for MOUNTAIN_RIDGE_CAMP (Easy).
 * Generates twin 17x17 high-elevation ridge camps and tracks the combined garrison of both camps.
 */
public final class MountainRidgeCampMissionHandler implements MissionObjectiveHandler {

    private static final MountainRidgeCampMissionHandler INSTANCE = new MountainRidgeCampMissionHandler();
    private final ConcurrentHashMap<UUID, RidgeCampSiteData> ridgeCampSiteMap = new ConcurrentHashMap<>();

    private static final class RidgeCampSiteData {
        final List<BlockPos> campAnchors;
        final List<BlockPos> chestPositions;
        final List<BlockPos> allStructureBlocks;
        boolean victorious;

        RidgeCampSiteData(
                List<BlockPos> campAnchors,
                List<BlockPos> chestPositions,
                List<BlockPos> allStructureBlocks
        ) {
            this.campAnchors = new ArrayList<>(campAnchors);
            this.chestPositions = new ArrayList<>(chestPositions);
            this.allStructureBlocks = new ArrayList<>(allStructureBlocks);
        }
    }

    private MountainRidgeCampMissionHandler() {}

    public static MountainRidgeCampMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        ridgeCampSiteMap.clear();
    }

    private static long computeSiteSeed(ServerLevel level, int rx, int rz, int sx, int sz) {
        return level.getSeed() ^ ((long) rx * 341873128712L) ^ ((long) rz * 132897987541L) ^ ((long) sx * 7919L) ^ (sz * 492871L);
    }

    private static List<BlockPos> resolveTwinCampAnchors(
            ServerLevel level, int rx, int rz, int sx, int sz, ActiveSubRegionProgress progress) {
        long siteSeed = computeSiteSeed(level, rx, rz, sx, sz);
        return MissionSiteAnchorResolver.resolveMultipleHighElevationDryLandAnchors(
                level, rx, rz, sx, sz, siteSeed,
                2, 17, 17, 22, 42,
                com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
    }

    private static void saveCampAnchors(ActiveSubRegionProgress progress, List<BlockPos> anchors) {
        CompoundTag tag = (progress.siteLayoutData() != null) ? progress.siteLayoutData().copy() : new CompoundTag();
        tag.putInt("campCount", anchors.size());
        for (int i = 0; i < anchors.size(); i++) {
            BlockPos a = anchors.get(i);
            tag.putInt("cx" + i, a.getX());
            tag.putInt("cy" + i, a.getY());
            tag.putInt("cz" + i, a.getZ());
        }
        progress.setSiteLayoutData(tag);
    }

    private static List<BlockPos> loadCampAnchors(ActiveSubRegionProgress progress) {
        List<BlockPos> anchors = new ArrayList<>();
        CompoundTag tag = progress.siteLayoutData();
        if (tag != null && tag.contains("campCount")) {
            int count = Math.max(0, Math.min(4, tag.getInt("campCount")));
            for (int i = 0; i < count; i++) {
                if (tag.contains("cx" + i) && tag.contains("cy" + i) && tag.contains("cz" + i)) {
                    anchors.add(new BlockPos(tag.getInt("cx" + i), tag.getInt("cy" + i), tag.getInt("cz" + i)));
                }
            }
        }
        if (anchors.isEmpty() && progress.missionSiteAnchor() != null) {
            anchors.add(progress.missionSiteAnchor());
        }
        return anchors;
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
        RidgeCampSiteData siteData = ridgeCampSiteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            List<BlockPos> anchors = resolveTwinCampAnchors(level, regionX, regionZ, subX, subZ, progress);
            if (anchors.isEmpty()) return;

            buildAndPopulateRidgeCamps(level, regionX, regionZ, subX, subZ, progress, anchors, false, player);
            return;
        }

        if (siteData == null) {
            List<BlockPos> anchors = loadCampAnchors(progress);
            if (anchors.isEmpty()) {
                anchors = resolveTwinCampAnchors(level, regionX, regionZ, subX, subZ, progress);
                if (anchors.isEmpty()) return;
            }
            if (progress.missionSiteAnchor() == null) {
                progress.setMissionSiteAnchor(anchors.get(0));
            }
            saveCampAnchors(progress, anchors);

            if (progress.phaseIndex() == 0) {
                buildAndPopulateRidgeCamps(level, regionX, regionZ, subX, subZ, progress, anchors, true, player);
            } else {
                ridgeCampSiteMap.put(instanceId, rehydrateRidgeCampSiteData(level, anchors, progress));
            }
            return;
        }

        // Periodic environmental death sweep (every 20 ticks) so cliff-fall deaths never softlock completion
        if (level.getGameTime() % 20L != 0L) {
            return;
        }

        boolean sweptAny = false;
        Iterator<UUID> it = progress.trackedEntityUuids().iterator();
        while (it.hasNext()) {
            Entity ent = level.getEntity(it.next());
            if (ent != null && !ent.isAlive()) {
                it.remove();
                if (progress.currentProgress() < progress.targetProgress()) {
                    progress.incrementProgress();
                }
                sweptAny = true;
            }
        }

        if (sweptAny) {
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();
            if (progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty()) {
                triggerVictory(level, regionX, regionZ, subX, subZ, progress, siteData);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private void buildAndPopulateRidgeCamps(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            List<BlockPos> anchors,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        progress.setMissionSiteAnchor(anchors.get(0));
        saveCampAnchors(progress, anchors);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(
                level, instanceId, regionX, regionZ, subX, subZ);

        Set<BlockPos> allBlocks = new LinkedHashSet<>();
        List<BlockPos> allChests = new ArrayList<>();
        List<MountainMissionStructures.MountainRidgeCampResult> campResults = new ArrayList<>(anchors.size());

        for (BlockPos anchor : anchors) {
            MountainMissionStructures.MountainRidgeCampResult res =
                    MountainMissionStructures.buildMountainRidgeCampDetailed(level, anchor, snapshot);
            campResults.add(res);
            allBlocks.addAll(res.allStructureBlocks());
            allChests.addAll(res.chestPositions());
        }
        MissionSiteSnapshotManager.persist(level, snapshot);

        List<BlockPos> mergedBlocks = new ArrayList<>(allBlocks);
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(mergedBlocks);
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.trackedEntityUuids().clear();
        for (int campIdx = 0; campIdx < anchors.size(); campIdx++) {
            spawnRidgeCampGarrison(
                    level, instanceId, regionX, regionZ, subX, subZ, progress,
                    campIdx, anchors.get(campIdx), campResults.get(campIdx));
        }

        int targetCount = Math.max(1, progress.trackedEntityUuids().size());
        progress.setTargetProgress(targetCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        ridgeCampSiteMap.put(instanceId, new RidgeCampSiteData(anchors, allChests, mergedBlocks));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.ridge_camp_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private RidgeCampSiteData rehydrateRidgeCampSiteData(
            ServerLevel level,
            List<BlockPos> anchors,
            ActiveSubRegionProgress progress
    ) {
        List<BlockPos> chestPositions = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());

        for (BlockPos anchor : anchors) {
            int bx = anchor.getX();
            int by = anchor.getY();
            int bz = anchor.getZ();
            int chestsBefore = chestPositions.size();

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
            if (chestPositions.size() == chestsBefore) {
                chestPositions.add(new BlockPos(bx + 6, by, bz - 1));
                chestPositions.add(new BlockPos(bx - 2, by, bz + 6));
            }
        }

        List<BlockPos> allBlocks = new ArrayList<>(mergedBlocks);
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(allBlocks);

        // Group live garrison UUIDs by camp index so each camp's sentries keep a matching 8-mob garrison list
        List<List<UUID>> perCampUuids = new ArrayList<>(anchors.size());
        for (int i = 0; i < anchors.size(); i++) {
            perCampUuids.add(new ArrayList<>());
        }
        List<Mob> liveMobs = new ArrayList<>();
        List<Integer> liveCampIndices = new ArrayList<>();

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            int campIdx = resolveMobCampIndex(mob, anchors);
            perCampUuids.get(campIdx).add(uuid);
            liveMobs.add(mob);
            liveCampIndices.add(campIdx);
        }

        for (int i = 0; i < liveMobs.size(); i++) {
            Mob mob = liveMobs.get(i);
            int campIdx = liveCampIndices.get(i);
            BlockPos campAnchor = resolveMobCampAnchor(mob, anchors, campIdx);
            List<UUID> campGarrison = perCampUuids.get(campIdx);

            BiomeMissionSiteHelper.stripWanderGoals(mob);
            if (mob instanceof PillagerScoutEntity scout) {
                scout.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
                boolean hasGoal = scout.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof CampPerimeterPatrolGoal);
                if (!hasGoal) {
                    int startIdx = mob.getPersistentData().getInt("perimeterStartIdx");
                    scout.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                            scout, campAnchor, 8.5D, 26.0D, startIdx, campGarrison));
                }
            } else if (mob.getPersistentData().getBoolean("isCampPerimeterSentry")) {
                boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof CampPerimeterPatrolGoal);
                if (!hasGoal) {
                    int startIdx = mob.getPersistentData().getInt("perimeterStartIdx");
                    mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                            mob, campAnchor, 8.5D, 26.0D, startIdx, campGarrison));
                }
            } else {
                boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGoal) {
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, campAnchor, 20.0D, 1.05D));
                }
            }
        }

        return new RidgeCampSiteData(anchors, chestPositions, allBlocks);
    }

    private static int resolveMobCampIndex(Mob mob, List<BlockPos> anchors) {
        if (mob.getPersistentData().contains("campIdx")) {
            int idx = mob.getPersistentData().getInt("campIdx");
            if (idx >= 0 && idx < anchors.size()) {
                return idx;
            }
        }
        int bestIdx = 0;
        double bestDistSq = Double.MAX_VALUE;
        for (int i = 0; i < anchors.size(); i++) {
            double d = mob.distanceToSqr(anchors.get(i).getX() + 0.5D, mob.getY(), anchors.get(i).getZ() + 0.5D);
            if (d < bestDistSq) {
                bestDistSq = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static BlockPos resolveMobCampAnchor(Mob mob, List<BlockPos> anchors, int fallbackIdx) {
        CompoundTag nbt = mob.getPersistentData();
        if (nbt.contains("campAnchorX") && nbt.contains("campAnchorY") && nbt.contains("campAnchorZ")) {
            return new BlockPos(nbt.getInt("campAnchorX"), nbt.getInt("campAnchorY"), nbt.getInt("campAnchorZ"));
        }
        return anchors.get(fallbackIdx);
    }

    private static void tagMobCampAnchor(Mob mob, int campIdx, BlockPos anchor) {
        CompoundTag nbt = mob.getPersistentData();
        nbt.putInt("campIdx", campIdx);
        nbt.putInt("campAnchorX", anchor.getX());
        nbt.putInt("campAnchorY", anchor.getY());
        nbt.putInt("campAnchorZ", anchor.getZ());
    }

    private void spawnRidgeCampGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            int campIdx,
            BlockPos anchor,
            MountainMissionStructures.MountainRidgeCampResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(8);
        List<UUID> campGarrisonUuids = new ArrayList<>(8);

        // 3 Stationed Pillager Marksmen (subject to resistance upgrades)
        for (BlockPos spot : res.stationedMarksmanPositions()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                    tagMobCampAnchor(mob, campIdx, anchor);
                    BiomeMissionSiteHelper.stripWanderGoals(mob);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 20.0D, 1.05D));
                    campGarrisonUuids.add(mob.getUUID());
                }
            }
        }

        // 2 Stationed Pillager Warriors (subject to resistance upgrades)
        for (BlockPos spot : res.stationedWarriorPositions()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                    tagMobCampAnchor(mob, campIdx, anchor);
                    BiomeMissionSiteHelper.stripWanderGoals(mob);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 20.0D, 1.05D));
                    campGarrisonUuids.add(mob.getUUID());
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

            if (mob != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos)) {
                tagMobCampAnchor(mob, campIdx, anchor);
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                if (mob instanceof PillagerScoutEntity) {
                    mob.goalSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof ScoutReconGoal);
                }
                mob.getPersistentData().putBoolean("isCampPerimeterSentry", true);
                mob.getPersistentData().putInt("perimeterStartIdx", startWaypoints[i]);
                campGarrisonUuids.add(mob.getUUID());
                perimeterSentries.add(mob);
            }
        }

        for (Mob sentry : perimeterSentries) {
            int startIdx = sentry.getPersistentData().getInt("perimeterStartIdx");
            sentry.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                    sentry, anchor, 8.5D, 26.0D, startIdx, campGarrisonUuids));
        }
    }

    private void triggerVictory(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            RidgeCampSiteData data
    ) {
        if (data != null) {
            data.victorious = true;
        }
        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.ridge_camp_neutralized")
        );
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
            if (progress.currentProgress() < progress.targetProgress()) {
                progress.incrementProgress();
            }
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty()) {
                RidgeCampSiteData data = ridgeCampSiteMap.get(progress.missionInstanceId());
                triggerVictory(level, regionX, regionZ, subX, subZ, progress, data);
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
        if (progress == null || progress.isCompleted()) return false;
        if (!state.is(Blocks.CHEST)) {
            progress.trackedBlockPositions().remove(pos);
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
        RidgeCampSiteData campData = ridgeCampSiteMap.remove(progress.missionInstanceId());
        if (campData != null && !campData.victorious) {
            for (BlockPos chestPos : campData.chestPositions) {
                if (level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        if (!progress.isCompleted()) {
            progress.setPhaseIndex(0);
        }
    }
}
