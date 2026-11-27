package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.entity.ModEntities;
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
 * Objective handler for STILT_REDOUBT (Stilt Redoubt - Hard).
 * Dual concurrent objectives (both required for victory):
 * 1. Eliminate all 10 interior & roof garrison defenders (0 outside).
 * 2. Destroy at least 35% of the elevated circular redoubt structure blocks.
 */
public final class StiltRedoubtMissionHandler implements MissionObjectiveHandler {

    private static final StiltRedoubtMissionHandler INSTANCE = new StiltRedoubtMissionHandler();
    public static final double DESTRUCTION_THRESHOLD_RATIO = 0.35D;
    private static final int TOTAL_GARRISON = 10;

    private final ConcurrentHashMap<UUID, RedoubtSiteData> redoubtSiteMap = new ConcurrentHashMap<>();

    private static final class RedoubtSiteData {
        final BlockPos anchor;
        final BlockPos foodChestPos;
        final BlockPos weaponsChestPos;
        final List<BlockPos> allStructureBlocks;
        boolean victorious;

        RedoubtSiteData(
                BlockPos anchor,
                BlockPos foodChestPos,
                BlockPos weaponsChestPos,
                List<BlockPos> allStructureBlocks
        ) {
            this.anchor = anchor;
            this.foodChestPos = foodChestPos;
            this.weaponsChestPos = weaponsChestPos;
            this.allStructureBlocks = allStructureBlocks;
        }
    }

    private StiltRedoubtMissionHandler() {
    }

    public static StiltRedoubtMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        redoubtSiteMap.clear();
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
        RedoubtSiteData siteData = redoubtSiteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 18, 22,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
            );
            if (anchor == null) {
                return;
            }
            buildAndPopulateRedoubt(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                        level, regionX, regionZ, subX, subZ, siteSeed, 18, 22,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
                );
                if (anchor == null) {
                    return;
                }
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateRedoubt(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                siteData = rehydrateSiteData(level, anchor, progress);
                redoubtSiteMap.put(instanceId, siteData);
            }
            return;
        }

        // Sweep every 10 ticks for explosion / fire / environmental block destruction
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
                if (bs.isAir() || bs.is(Blocks.FIRE) || bs.is(Blocks.SOUL_FIRE) || bs.is(Blocks.WATER)) {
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
        return worldSeed ^ ((long) rx * 71928317L) ^ ((long) rz * 491827361L) ^ ((long) sx * 6917L) ^ ((long) sz * 419281L);
    }

    private void buildAndPopulateRedoubt(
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

        WetlandMissionStructures.StiltRedoubtResult res =
                WetlandMissionStructures.buildStiltRedoubtDetailed(level, anchor, snapshot);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.destructibleBuildingBlocks());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.trackedEntityUuids().clear();
        spawnRedoubtGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);
        int garrisonTarget = progress.trackedEntityUuids().isEmpty()
                ? TOTAL_GARRISON
                : progress.trackedEntityUuids().size();

        int requiredDestruction = Math.max(1,
                (int) Math.ceil(res.destructibleBuildingBlocks().size() * DESTRUCTION_THRESHOLD_RATIO));
        progress.setTargetProgress(garrisonTarget);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(requiredDestruction);
        progress.setSecondaryCurrentProgress(0);

        redoubtSiteMap.put(instanceId, new RedoubtSiteData(
                anchor,
                res.foodChestPos(),
                res.weaponsChestPos(),
                res.allStructureBlocks()
        ));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.stilt_redoubt_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnRedoubtGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            WetlandMissionStructures.StiltRedoubtResult res
    ) {
        // 1. Entrance Champion: 1 Armored Elite
        spawnPostMob(level, ModEntities.PILLAGER_ELITE.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.eliteSpawn(), 10.0D, 0.0F);

        // 2. Firing Windows: 4 Pillager Rapidbows facing outward (W, E, NW, NE)
        float[] rapidbowYaws = new float[] { 90.0F, -90.0F, 135.0F, -135.0F };
        List<BlockPos> rapidbowSpots = res.rapidbowSpawns();
        for (int i = 0; i < rapidbowSpots.size(); i++) {
            float yaw = rapidbowYaws[i % rapidbowYaws.length];
            spawnPostMob(level, ModEntities.PILLAGER_RAPIDBOW.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, rapidbowSpots.get(i), 3.5D, yaw);
        }

        // 3. Interior Defenders: 3 Pillager Warriors
        for (BlockPos spot : res.warriorSpawns()) {
            spawnPostMob(level, ModEntities.PILLAGER_WARRIOR.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, spot, 12.0D, level.random.nextFloat() * 360.0F);
        }

        // 4. Roof Artillery: 2 Pillager Cannoneers
        for (BlockPos spot : res.cannoneerSpawns()) {
            spawnPostMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, spot, 4.5D, level.random.nextFloat() * 360.0F);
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

    private RedoubtSiteData rehydrateSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int pondWaterY = anchor.getY() - 1;
        int bz = anchor.getZ();
        BlockPos origin = new BlockPos(bx - 7, pondWaterY, bz - 7);

        BlockPos foodChestPos = origin.offset(5, 3, 2);
        BlockPos weaponsChestPos = origin.offset(9, 3, 2);
        BlockPos interiorCenter = origin.offset(7, 3, 7);
        BlockPos roofCenter = origin.offset(7, 8, 7);

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGuardGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGuardGoal) {
                BlockPos guardAnchor = mob.blockPosition();
                double leash = 10.0D;
                if (mob.getType() == ModEntities.PILLAGER_RAPIDBOW.get()) {
                    leash = 3.5D;
                } else if (mob.getType() == ModEntities.PILLAGER_CANNONEER.get()) {
                    guardAnchor = mob.getY() >= roofCenter.getY() - 1 ? guardAnchor : roofCenter;
                    leash = 4.5D;
                } else if (mob.getType() == ModEntities.PILLAGER_WARRIOR.get()) {
                    guardAnchor = interiorCenter;
                    leash = 12.0D;
                }
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, guardAnchor, leash, 1.0D));
            }
        }

        return new RedoubtSiteData(
                anchor,
                foodChestPos,
                weaponsChestPos,
                new ArrayList<>(progress.structureBlockPositions())
        );
    }

    private boolean checkCompletion(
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

        RedoubtSiteData data = redoubtSiteMap.get(progress.missionInstanceId());
        if (data != null) {
            data.victorious = true;
            Set<BlockPos> merged = new LinkedHashSet<>(progress.trackedBlockPositions());
            merged.addAll(data.allStructureBlocks);
            addIntactChest(level, data.foodChestPos, merged);
            addIntactChest(level, data.weaponsChestPos, merged);
            progress.trackedBlockPositions().clear();
            progress.trackedBlockPositions().addAll(merged);

            Set<BlockPos> fullMerged = new LinkedHashSet<>(progress.structureBlockPositions());
            fullMerged.addAll(merged);
            progress.structureBlockPositions().clear();
            progress.structureBlockPositions().addAll(fullMerged);
        }

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.stilt_redoubt_neutralized")
        );
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
    }

    private void addIntactChest(ServerLevel level, BlockPos pos, Set<BlockPos> set) {
        if (pos != null && level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.CHEST)) {
            set.add(pos.immutable());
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
        if (progress.trackedEntityUuids().remove(mob.getUUID())) {
            if (progress.currentProgress() < progress.targetProgress()) {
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

        RedoubtSiteData data = redoubtSiteMap.get(progress.missionInstanceId());
        if (data != null && (pos.equals(data.foodChestPos) || pos.equals(data.weaponsChestPos))) {
            if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && chest.getLootTable() != null) {
                chest.unpackLootTable(player);
            }
            return true;
        }

        if (progress.trackedBlockPositions().remove(pos)) {
            progress.incrementSecondaryProgress();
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
        RedoubtSiteData data = redoubtSiteMap.remove(progress.missionInstanceId());
        if (data != null && !data.victorious) {
            clearIncompleteChest(level, data.foodChestPos);
            clearIncompleteChest(level, data.weaponsChestPos);
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }

    private void clearIncompleteChest(ServerLevel level, BlockPos pos) {
        if (pos != null && level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof ChestBlockEntity chest) {
            chest.setLootTable(null, 0L);
            chest.clearContent();
        }
    }
}
