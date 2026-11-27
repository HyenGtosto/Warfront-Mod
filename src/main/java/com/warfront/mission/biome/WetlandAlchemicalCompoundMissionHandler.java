package com.warfront.mission.biome;

import com.warfront.ai.goal.AlchemistCompoundSupportGoal;
import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerAlchemistEntity;
import com.warfront.entity.PillagerIroncladEntity;
import com.warfront.entity.PillagerWarriorEntity;
import com.warfront.entity.ai.goal.CampPerimeterPatrolGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.WetlandMissionStructures;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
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
 * Objective handler for WETLAND_ALCHEMICAL_COMPOUND (Alchemical Brewing Compound - Hard).
 * Dual concurrent objectives (both required for victory):
 * 1. Eliminate both interior Pillager Alchemists (0 / 2).
 * 2. Destroy all tracked alchemy gear blocks inside the compound (cauldrons & brewing stands).
 */
public final class WetlandAlchemicalCompoundMissionHandler implements MissionObjectiveHandler {

    private static final WetlandAlchemicalCompoundMissionHandler INSTANCE = new WetlandAlchemicalCompoundMissionHandler();
    private static final int TOTAL_ALCHEMISTS = 2;
    private static final String TAG_ALCHEMIST_INDOOR = "warfront_alchemist_indoor";
    private static final String TAG_ALCHEMIST_RESPONDER = "warfront_alchemist_responder";
    private static final String TAG_LOFT_MARKSMAN = "warfront_alchemical_loft_marksman";
    private static final String TAG_COMPOUND_PATROL = "warfront_alchemical_patrol";

    private final ConcurrentHashMap<UUID, CompoundSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class CompoundSiteData {
        final BlockPos anchor;
        final List<BlockPos> chestPositions;
        final List<BlockPos> allStructureBlocks;
        final BlockPos indoorMin;
        final BlockPos indoorMax;
        final BlockPos alchemist1Home;
        final BlockPos alchemist2Home;
        final BlockPos doorOutsidePos;
        final BlockPos marksmanLoftHome;
        final Set<UUID> remainingAlchemists;
        final List<UUID> patrolUuids;
        boolean victorious;

        CompoundSiteData(
                BlockPos anchor,
                List<BlockPos> chestPositions,
                List<BlockPos> allStructureBlocks,
                BlockPos indoorMin,
                BlockPos indoorMax,
                BlockPos alchemist1Home,
                BlockPos alchemist2Home,
                BlockPos doorOutsidePos,
                BlockPos marksmanLoftHome,
                Set<UUID> remainingAlchemists,
                List<UUID> patrolUuids
        ) {
            this.anchor = anchor;
            this.chestPositions = chestPositions;
            this.allStructureBlocks = allStructureBlocks;
            this.indoorMin = indoorMin;
            this.indoorMax = indoorMax;
            this.alchemist1Home = alchemist1Home;
            this.alchemist2Home = alchemist2Home;
            this.doorOutsidePos = doorOutsidePos;
            this.marksmanLoftHome = marksmanLoftHome;
            this.remainingAlchemists = remainingAlchemists;
            this.patrolUuids = patrolUuids;
        }
    }

    private WetlandAlchemicalCompoundMissionHandler() {
    }

    public static WetlandAlchemicalCompoundMissionHandler getInstance() {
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
        CompoundSiteData siteData = siteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 17, 14,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
            );
            if (anchor == null) {
                return;
            }
            buildAndPopulateCompound(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                        level, regionX, regionZ, subX, subZ, siteSeed, 17, 14,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
                );
                if (anchor == null) {
                    return;
                }
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateCompound(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                siteData = rehydrateSiteData(level, anchor, progress);
                siteMap.put(instanceId, siteData);
            }
            return;
        }

        // Sweep every 10 ticks for explosion / fire destruction of cauldrons & brewing stands
        if (level.getGameTime() % 10L != 0L) {
            return;
        }

        if (!progress.trackedBlockPositions().isEmpty()) {
            List<BlockPos> destroyed = new ArrayList<>();
            for (BlockPos pos : progress.trackedBlockPositions()) {
                if (!level.hasChunkAt(pos)) {
                    continue;
                }
                BlockState bs = level.getBlockState(pos);
                if (!bs.is(Blocks.WATER_CAULDRON) && !bs.is(Blocks.CAULDRON) && !bs.is(Blocks.BREWING_STAND)) {
                    destroyed.add(pos);
                }
            }
            if (!destroyed.isEmpty()) {
                progress.trackedBlockPositions().removeAll(destroyed);
                progress.addSecondaryProgress(destroyed.size());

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
        return worldSeed ^ ((long) rx * 83192817L) ^ ((long) rz * 318274919L) ^ ((long) sx * 6917L) ^ ((long) sz * 419281L);
    }

    private void buildAndPopulateCompound(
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

        WetlandMissionStructures.AlchemicalCompoundResult res =
                WetlandMissionStructures.buildAlchemicalCompoundDetailed(level, anchor, snapshot);

        int gearCount = Math.max(1, res.alchemyGearPositions().size());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.alchemyGearPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.trackedEntityUuids().clear();
        Set<UUID> alchemistIds = ConcurrentHashMap.newKeySet();
        List<UUID> patrolUuids = new ArrayList<>();
        spawnCompoundGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res, alchemistIds, patrolUuids);

        int alchemistTarget = alchemistIds.isEmpty() ? TOTAL_ALCHEMISTS : alchemistIds.size();
        progress.setTargetProgress(alchemistTarget);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(gearCount);
        progress.setSecondaryCurrentProgress(0);

        siteMap.put(instanceId, new CompoundSiteData(
                anchor,
                res.chestPositions(),
                res.allStructureBlocks(),
                res.indoorMin(),
                res.indoorMax(),
                res.alchemist1Spawn(),
                res.alchemist2Spawn(),
                res.doorOutsidePos(),
                res.marksmanLoftSpawn(),
                alchemistIds,
                patrolUuids
        ));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.alchemical_compound_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnCompoundGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            WetlandMissionStructures.AlchemicalCompoundResult res,
            Set<UUID> alchemistIds,
            List<UUID> allPatrolUuids
    ) {
        // 1. Two independent exterior patrol squads (3 Warriors + 1 Ironclad each)
        List<UUID> squad1Uuids = new ArrayList<>();
        List<UUID> squad2Uuids = new ArrayList<>();
        spawnExteriorPatrolSquad(level, instanceId, rx, rz, sx, sz, progress, res.anchor(), 0, squad1Uuids);
        spawnExteriorPatrolSquad(level, instanceId, rx, rz, sx, sz, progress, res.anchor(), 4, squad2Uuids);
        allPatrolUuids.addAll(squad1Uuids);
        allPatrolUuids.addAll(squad2Uuids);

        // 2. Interior Alchemist #1: stays inside the lab at all times
        PillagerAlchemistEntity alchemist1 = ModEntities.PILLAGER_ALCHEMIST.get().create(level);
        if (alchemist1 != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                level, alchemist1, instanceId, rx, rz, sx, sz, progress, res.alchemist1Spawn())) {
            BiomeMissionSiteHelper.stripWanderGoals(alchemist1);
            alchemist1.addTag(TAG_ALCHEMIST_INDOOR);
            alchemist1.setIndoorBounds(res.indoorMin(), res.indoorMax(), res.alchemist1Spawn(), true);
            alchemistIds.add(alchemist1.getUUID());
        }

        // 3. Interior Alchemist #2: rushes outside to support engaged patrol squads, returns inside when clear
        PillagerAlchemistEntity alchemist2 = ModEntities.PILLAGER_ALCHEMIST.get().create(level);
        if (alchemist2 != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                level, alchemist2, instanceId, rx, rz, sx, sz, progress, res.alchemist2Spawn())) {
            BiomeMissionSiteHelper.stripWanderGoals(alchemist2);
            alchemist2.addTag(TAG_ALCHEMIST_RESPONDER);
            alchemist2.setIndoorBounds(res.indoorMin(), res.indoorMax(), res.alchemist2Spawn(), true);
            alchemist2.goalSelector.addGoal(1, new AlchemistCompoundSupportGoal(
                    alchemist2, allPatrolUuids, res.alchemist2Spawn(), res.doorOutsidePos()
            ));
            alchemistIds.add(alchemist2.getUUID());
        }

        // 4. Second Half-Floor Loft Gallery: 1 Pillager Marksman overlooking entrance & West hall
        Mob loftMarksman = ModEntities.PILLAGER_MARKSMAN.get().create(level);
        if (loftMarksman != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                level, loftMarksman, instanceId, rx, rz, sx, sz, progress, res.marksmanLoftSpawn())) {
            BiomeMissionSiteHelper.stripWanderGoals(loftMarksman);
            loftMarksman.addTag(TAG_LOFT_MARKSMAN);
            loftMarksman.setYRot(90.0F);
            loftMarksman.setYHeadRot(90.0F);
            loftMarksman.yBodyRot = 90.0F;
            loftMarksman.goalSelector.addGoal(1, new MissionPostGuardGoal(loftMarksman, res.marksmanLoftSpawn(), 3.5D, 1.0D));
        }
    }

    private void spawnExteriorPatrolSquad(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            int startWaypointIndex,
            List<UUID> squadUuids
    ) {
        double angle = (startWaypointIndex * Math.PI) / 4.0D;
        int ringX = anchor.getX() + (int) Math.round(Math.sin(angle) * 12.0D);
        int ringZ = anchor.getZ() - (int) Math.round(Math.cos(angle) * 12.0D);
        int[][] offsets = new int[][] { {0, 0}, {-2, 1}, {2, -1}, {1, 2} };

        for (int i = 0; i < 4; i++) {
            int wx = ringX + offsets[i][0];
            int wz = ringZ + offsets[i][1];
            int groundY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
            BlockPos spawnPos = new BlockPos(wx, groundY != Integer.MIN_VALUE ? groundY : anchor.getY(), wz);

            Mob mob = (i == 0)
                    ? ModEntities.PILLAGER_IRONCLAD.get().create(level)
                    : ModEntities.PILLAGER_WARRIOR.get().create(level);
            if (mob != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                    level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos)) {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                mob.addTag(TAG_COMPOUND_PATROL);
                squadUuids.add(mob.getUUID());
            }
        }

        for (UUID uuid : squadUuids) {
            Entity e = level.getEntity(uuid);
            if (e instanceof Mob mob) {
                mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                        mob, anchor, 12.5D, 24.0D, startWaypointIndex, squadUuids
                ));
            }
        }
    }

    private CompoundSiteData rehydrateSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY() - 1;
        int bz = anchor.getZ();
        BlockPos origin = new BlockPos(bx - 8, by, bz - 7);

        BlockPos indoorMin = origin.offset(2, 1, 2);
        BlockPos indoorMax = origin.offset(14, 1, 10);
        BlockPos alchemist1Home = origin.offset(10, 1, 5);
        BlockPos alchemist2Home = origin.offset(5, 1, 10);
        BlockPos doorOutsidePos = origin.offset(4, 1, 13);
        BlockPos marksmanLoftHome = origin.offset(8, 6, 6);
        List<BlockPos> chestPositions = List.of(
                origin.offset(9, 1, 2),
                origin.offset(10, 1, 2),
                origin.offset(12, 6, 9),
                origin.offset(12, 6, 10)
        );

        Set<UUID> remainingAlchemists = ConcurrentHashMap.newKeySet();
        List<UUID> patrolUuids = new ArrayList<>();
        List<PillagerAlchemistEntity> loadedAlchemists = new ArrayList<>();
        List<Mob> loadedPatrolMobs = new ArrayList<>();

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity e = level.getEntity(uuid);
            if (!(e instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            if (mob instanceof PillagerAlchemistEntity alchemist) {
                remainingAlchemists.add(alchemist.getUUID());
                loadedAlchemists.add(alchemist);
            } else if (mob.getTags().contains(TAG_COMPOUND_PATROL)
                    || mob instanceof PillagerWarriorEntity
                    || mob instanceof PillagerIroncladEntity) {
                patrolUuids.add(mob.getUUID());
                loadedPatrolMobs.add(mob);
            } else if (mob.getTags().contains(TAG_LOFT_MARKSMAN)
                    || mob.getType() == ModEntities.PILLAGER_MARKSMAN.get()) {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                boolean hasGuard = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGuard) {
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, marksmanLoftHome, 3.5D, 1.0D));
                }
            }
        }

        for (PillagerAlchemistEntity alchemist : loadedAlchemists) {
            BiomeMissionSiteHelper.stripWanderGoals(alchemist);
            boolean isResponder = alchemist.getTags().contains(TAG_ALCHEMIST_RESPONDER);
            BlockPos home = isResponder ? alchemist2Home : alchemist1Home;
            alchemist.setIndoorBounds(indoorMin, indoorMax, home, true);
            if (isResponder) {
                boolean hasSupport = alchemist.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof AlchemistCompoundSupportGoal);
                if (!hasSupport) {
                    alchemist.goalSelector.addGoal(1, new AlchemistCompoundSupportGoal(
                            alchemist, patrolUuids, alchemist2Home, doorOutsidePos
                    ));
                }
            }
        }

        int pIdx = 0;
        for (Mob mob : loadedPatrolMobs) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasPatrol = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof CampPerimeterPatrolGoal);
            if (!hasPatrol) {
                int wp = (pIdx++ < 4) ? 0 : 4;
                mob.goalSelector.addGoal(1, new CampPerimeterPatrolGoal(
                        mob, anchor, 12.5D, 24.0D, wp, patrolUuids
                ));
            }
        }

        return new CompoundSiteData(
                anchor,
                chestPositions,
                new ArrayList<>(progress.structureBlockPositions()),
                indoorMin,
                indoorMax,
                alchemist1Home,
                alchemist2Home,
                doorOutsidePos,
                marksmanLoftHome,
                remainingAlchemists,
                patrolUuids
        );
    }

    private boolean checkCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        CompoundSiteData data = siteMap.get(progress.missionInstanceId());
        boolean alchemistsDone = progress.currentProgress() >= progress.targetProgress()
                || (data != null && data.remainingAlchemists.isEmpty());
        boolean gearDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress()
                || progress.trackedBlockPositions().isEmpty();

        if (!alchemistsDone || !gearDone) {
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

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.alchemical_compound_neutralized")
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
            CompoundSiteData data = siteMap.get(progress.missionInstanceId());
            boolean wasAlchemist = mob instanceof PillagerAlchemistEntity
                    || (data != null && data.remainingAlchemists.remove(mob.getUUID()));
            if (wasAlchemist && data != null) {
                data.remainingAlchemists.remove(mob.getUUID());
            }
            if (wasAlchemist && progress.currentProgress() < progress.targetProgress()) {
                progress.incrementProgress();
            }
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

        CompoundSiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null && data.chestPositions.contains(pos)) {
            if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && chest.getLootTable() != null) {
                chest.unpackLootTable(player);
            }
            return true;
        }

        if (progress.trackedBlockPositions().remove(pos)) {
            progress.incrementSecondaryProgress();
            level.playSound(null, pos, SoundEvents.GLASS_BREAK, SoundSource.BLOCKS, 1.0F, 1.0F);
            level.sendParticles(ParticleTypes.WITCH, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 8, 0.25D, 0.25D, 0.25D, 0.04D);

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
        CompoundSiteData data = siteMap.remove(progress.missionInstanceId());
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
