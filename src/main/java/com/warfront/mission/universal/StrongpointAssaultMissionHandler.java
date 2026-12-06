package com.warfront.mission.universal;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.biome.BiomeMissionSiteHelper;
import com.warfront.mission.site.HardMissionStructures;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hard-tier mission handler for {@link com.warfront.mission.MissionType#STRONGPOINT_ASSAULT}.
 *
 * Places a biome-elevated 29x29 WW2 Pillbox site:
 * - Circular organic biome-matched mound with varied skirt elevation, depth, and block mix
 * - Rotated 15x7x15 native NBT WW2 pillbox (`universal/pillager_strongpoint_pillbox`)
 * - Circular 1.5-deep fixed-Y trench (mixed plank/cobblestone slabs, dug only where solid ground exists)
 * - Outer circular barbed wire perimeter (`warfront:barbed_wire`) hugging natural ground with 2 entrance breaks
 * - 11-mob garrison (3 slab-raised Rapidbows at embrasures, 3 trench Marksmen/Riflemen,
 *   1 Commander, 1 Armored Elite, 3 Warriors/Legionnaires)
 * - Dynamic interior munitions targets (Ammo Racks + TNT) + 2 reward chests
 */
public final class StrongpointAssaultMissionHandler implements MissionObjectiveHandler {

    private static final StrongpointAssaultMissionHandler INSTANCE = new StrongpointAssaultMissionHandler();
    private static final int GARRISON_SIZE = 11;

    private final ConcurrentHashMap<UUID, StrongpointSiteData> siteDataMap = new ConcurrentHashMap<>();

    private static final class StrongpointSiteData {
        final BlockPos anchor;
        final Rotation rotation;
        final List<BlockPos> remainingMunitions;
        final int totalMunitions;
        final List<BlockPos> allStructureBlocks;

        StrongpointSiteData(
                BlockPos anchor,
                Rotation rotation,
                List<BlockPos> remainingMunitions,
                int totalMunitions,
                List<BlockPos> allStructureBlocks
        ) {
            this.anchor = anchor;
            this.rotation = rotation;
            this.remainingMunitions = new ArrayList<>(remainingMunitions);
            this.totalMunitions = Math.max(1, totalMunitions);
            this.allStructureBlocks = new ArrayList<>(allStructureBlocks);
        }
    }

    private StrongpointAssaultMissionHandler() {
    }

    public static StrongpointAssaultMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        siteDataMap.clear();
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
        StrongpointSiteData data = siteDataMap.get(instanceId);

        if (data == null) {
            if (progress.temporaryStructuresBuilt() && progress.missionSiteAnchor() != null) {
                if (MissionSiteSnapshotManager.get(instanceId) == null) {
                    data = rehydrateStrongpointData(level, progress.missionSiteAnchor(), progress);
                    siteDataMap.put(instanceId, data);
                    checkMunitionsIntegrity(level, regionX, regionZ, subX, subZ, progress, data, player);
                    return;
                }
                Rotation rot = readRotation(progress.siteLayoutData(), regionX, regionZ, subX, subZ, level);
                RegionData regions = RegionData.get(level);
                long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : 0L;
                long siteSeed = missionSeed ^ (subX * 104729L) ^ (subZ * 224737L);
                buildAndPopulateStrongpoint(level, regionX, regionZ, subX, subZ, progress, progress.missionSiteAnchor(), rot, siteSeed, true);
                if (player != null) {
                    player.displayClientMessage(Component.translatable("chat.warfront.mission.strongpoint_repaired"), true);
                }
                return;
            }

            RegionData regions = RegionData.get(level);
            long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : 0L;
            long siteSeed = missionSeed ^ (subX * 104729L) ^ (subZ * 224737L);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, missionSeed, 29, 29);
            Rotation rotation = Rotation.values()[(int) Math.floorMod(siteSeed ^ 0x57A091L, 4)];
            saveSiteLayout(progress, anchor, rotation);
            buildAndPopulateStrongpoint(level, regionX, regionZ, subX, subZ, progress, anchor, rotation, siteSeed, false);
            return;
        }

        // Periodic integrity scan catches TNT/explosion-triggered munitions destruction
        if (level.getGameTime() % 20L == 0L) {
            checkMunitionsIntegrity(level, regionX, regionZ, subX, subZ, progress, data, player);
        }
    }

    private void buildAndPopulateStrongpoint(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            Rotation rotation,
            long siteSeed,
            boolean isRetryRebuild
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = isRetryRebuild
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        HardMissionStructures.StrongpointResult res =
                HardMissionStructures.buildStrongpointPillbox(level, anchor, rotation, siteSeed, snapshot);

        int munitionsCount = Math.max(1, res.munitionsTargets().size());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.munitionsTargets());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.structureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.trackedEntityUuids().clear();
        spawnStrongpointGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);
        int garrisonCount = Math.max(1, progress.trackedEntityUuids().size());
        progress.setTargetProgress(garrisonCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(munitionsCount);
        progress.setSecondaryCurrentProgress(0);

        siteDataMap.put(instanceId, new StrongpointSiteData(
                anchor,
                rotation,
                res.munitionsTargets(),
                munitionsCount,
                res.structureBlocks()
        ));

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnStrongpointGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            HardMissionStructures.StrongpointResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.calculateEffectiveResistance(rx, rz) : 50.0F;
        SquadUpgradeTracker upgradeTracker = SquadUpgradeTracker.forSquadSize(GARRISON_SIZE);

        // 1. 3 Rapidbows positioned directly at the 3 slab-raised embrasure openings (bottom slab at Y=1 -> +0.5Y)
        for (int i = 0; i < res.rapidbowSpawns().size(); i++) {
            BlockPos pos = res.rapidbowSpawns().get(i);
            float yaw = (i < res.rapidbowYaws().size()) ? res.rapidbowYaws().get(i) : 0.0F;
            Mob rapidbow = ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            if (rapidbow != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, rapidbow, instanceId, rx, rz, sx, sz, progress, pos, 0.5D)) {
                rapidbow.setYRot(yaw);
                rapidbow.setYHeadRot(yaw);
                rapidbow.yBodyRot = yaw;
                BiomeMissionSiteHelper.stripWanderGoals(rapidbow);
                rapidbow.goalSelector.addGoal(1, new MissionPostGuardGoal(rapidbow, pos, 3.0D, 1.0D));
            }
        }

        // 2. 3 Trench Ranged defenders (Marksmen / Riflemen) on bottom-slab trench floors (+0.5Y) or fallback ground (+0.0Y)
        for (BlockPos pos : res.trenchRangedSpawns()) {
            if (EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker) instanceof Mob ranged) {
                double yOffset = (level.getBlockState(pos).getBlock() instanceof SlabBlock) ? 0.5D : 0.0D;
                spawnPostMob(level, ranged, instanceId, rx, rz, sx, sz, progress, pos, yOffset, 12.0D);
            }
        }

        // 3. 1 Commander + 1 Armored Elite inside the central pillbox chamber
        spawnPostMob(level, ModEntities.PILLAGER_COMMANDER.get().create(level), instanceId, rx, rz, sx, sz, progress, res.commanderSpawn(), 0.0D, 10.0D);
        spawnPostMob(level, ModEntities.PILLAGER_ELITE.get().create(level), instanceId, rx, rz, sx, sz, progress, res.eliteSpawn(), 0.0D, 12.0D);

        // 4. 3 Infantry (Warriors / Legionnaires) guarding doorway baffle and interior
        for (BlockPos pos : res.infantrySpawns()) {
            if (EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker) instanceof Mob fighter) {
                spawnPostMob(level, fighter, instanceId, rx, rz, sx, sz, progress, pos, 0.0D, 10.0D);
            }
        }
    }

    private void spawnPostMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos pos,
            double yOffset,
            double guardRadius
    ) {
        if (mob == null || pos == null) {
            return;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, pos, yOffset)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, pos, guardRadius, 1.05D));
        }
    }

    private StrongpointSiteData rehydrateStrongpointData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        Rotation rot = Rotation.NONE;
        CompoundTag layout = progress.siteLayoutData();
        if (layout != null && layout.contains("rot")) {
            rot = Rotation.values()[Math.floorMod(layout.getInt("rot"), Rotation.values().length)];
        }

        List<BlockPos> remaining = new ArrayList<>();
        for (BlockPos tp : progress.trackedBlockPositions()) {
            if (!level.hasChunkAt(tp) || isMunitionsBlock(level.getBlockState(tp))) {
                remaining.add(tp.immutable());
            }
        }

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                double radius = mob.getType() == ModEntities.PILLAGER_RAPIDBOW.get() ? 3.0D : 10.0D;
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), radius, 1.05D));
            }
        }

        int totalMunitions = Math.max(1, progress.secondaryTargetProgress() > 0
                ? progress.secondaryTargetProgress()
                : remaining.size());
        return new StrongpointSiteData(
                anchor,
                rot,
                remaining,
                totalMunitions,
                new ArrayList<>(progress.structureBlockPositions())
        );
    }

    private static void saveSiteLayout(ActiveSubRegionProgress progress, BlockPos anchor, Rotation rotation) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("ax", anchor.getX());
        tag.putInt("ay", anchor.getY());
        tag.putInt("az", anchor.getZ());
        tag.putInt("rot", rotation.ordinal());
        progress.setSiteLayoutData(tag);
    }

    private static Rotation readRotation(
            CompoundTag layout,
            int rx, int rz,
            int sx, int sz,
            ServerLevel level
    ) {
        if (layout != null && layout.contains("rot")) {
            return Rotation.values()[Math.floorMod(layout.getInt("rot"), Rotation.values().length)];
        }
        RegionData regions = RegionData.get(level);
        long missionSeed = (regions != null) ? regions.calculateMissionSeed(rx, rz) : 0L;
        long siteSeed = missionSeed ^ (sx * 104729L) ^ (sz * 224737L);
        return Rotation.values()[(int) Math.floorMod(siteSeed ^ 0x57A091L, 4)];
    }

    private static boolean isMunitionsBlock(BlockState state) {
        return state.is(WarfrontBlocks.AMMO_RACK.get()) || state.is(Blocks.TNT);
    }

    private void checkMunitionsIntegrity(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            StrongpointSiteData data,
            ServerPlayer player
    ) {
        boolean changed = false;
        Iterator<BlockPos> it = data.remainingMunitions.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (level.hasChunkAt(pos) && !isMunitionsBlock(level.getBlockState(pos))) {
                it.remove();
                progress.trackedBlockPositions().remove(pos);
                changed = true;
            }
        }

        if (changed) {
            progress.setSecondaryCurrentProgress(
                    Math.min(progress.secondaryTargetProgress(), data.totalMunitions - data.remainingMunitions.size()));
            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }
            if (!checkStrongpointCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private boolean checkStrongpointCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        StrongpointSiteData data = siteDataMap.get(progress.missionInstanceId());
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress()
                || progress.trackedEntityUuids().isEmpty();
        boolean munitionsDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress()
                || (data != null && data.remainingMunitions.isEmpty());

        if (!garrisonDone || !munitionsDone) {
            return false;
        }

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.strongpoint_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.strongpoint_neutralized")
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
        if (progress == null || progress.isCompleted() || mob == null) {
            return false;
        }

        if (!progress.trackedEntityUuids().remove(mob.getUUID())) {
            return false;
        }

        if (progress.currentProgress() < progress.targetProgress()) {
            progress.incrementProgress();
        }
        level.playSound(null, mob.blockPosition(), SoundEvents.CROSSBOW_HIT, SoundSource.HOSTILE, 0.9F, 0.95F);
        level.sendParticles(ParticleTypes.CRIT, mob.getX(), mob.getY() + 1.0D, mob.getZ(), 10, 0.25D, 0.25D, 0.25D, 0.05D);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }

        if (!checkStrongpointCompletion(level, regionX, regionZ, subX, subZ, progress, null)) {
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
        return true;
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

        StrongpointSiteData data = siteDataMap.get(progress.missionInstanceId());
        boolean removedFromData = data != null && data.remainingMunitions.remove(pos);
        boolean removedFromTracked = progress.trackedBlockPositions().remove(pos);

        if (removedFromData || removedFromTracked) {
            level.playSound(null, pos, SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR, SoundSource.BLOCKS, 0.9F, 0.95F);
            level.sendParticles(ParticleTypes.SMOKE, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 8, 0.25D, 0.25D, 0.25D, 0.03D);

            if (data != null) {
                progress.setSecondaryCurrentProgress(
                        Math.min(progress.secondaryTargetProgress(), data.totalMunitions - data.remainingMunitions.size()));
            } else if (progress.secondaryCurrentProgress() < progress.secondaryTargetProgress()) {
                progress.incrementSecondaryProgress();
            }

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (!checkStrongpointCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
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
        siteDataMap.remove(progress.missionInstanceId());
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
