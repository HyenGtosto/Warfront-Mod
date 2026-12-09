package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.MissionType;
import com.warfront.mission.site.BeaconMorseSignalHelper;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.MountainMissionStructures;
import com.warfront.network.SyncBeaconSignalsPayload;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for MOUNTAIN_BEACON_BASTION (Hard).
 * Requires clearing the bastion garrison AND destroying both summit redstone flood-light cores.
 */
public final class MountainBeaconBastionMissionHandler implements MissionObjectiveHandler {

    private static final MountainBeaconBastionMissionHandler INSTANCE = new MountainBeaconBastionMissionHandler();
    private final ConcurrentHashMap<UUID, BeaconSiteData> beaconSiteMap = new ConcurrentHashMap<>();

    private static final class BeaconSiteData {
        final BlockPos anchor;
        final BlockPos beaconMechanismCenter;
        final List<BlockPos> beaconCorePositions;
        final int totalCores;
        final long startGameTime;
        long lastPulseTick = -1L;
        boolean beaconDestroyed;

        BeaconSiteData(
                BlockPos anchor,
                BlockPos beaconMechanismCenter,
                List<BlockPos> beaconCorePositions,
                int totalCores,
                long startGameTime,
                boolean beaconDestroyed
        ) {
            this.anchor = anchor;
            this.beaconMechanismCenter = beaconMechanismCenter;
            this.beaconCorePositions = beaconCorePositions;
            this.totalCores = Math.max(1, totalCores);
            this.startGameTime = startGameTime;
            this.beaconDestroyed = beaconDestroyed;
        }
    }

    private MountainBeaconBastionMissionHandler() {}

    public static MountainBeaconBastionMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        beaconSiteMap.clear();
    }

    public static boolean isTrackedBeaconCore(
            ServerLevel level, int rx, int rz, int sx, int sz, BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        ActiveSubRegionProgress progress = ActiveCampaignMissionManager.getActiveProgress(rx, rz, sx, sz);
        if (progress == null || progress.isCompleted()
                || progress.missionType() != MissionType.MOUNTAIN_BEACON_BASTION) {
            return false;
        }
        if (progress.trackedBlockPositions().contains(pos)) {
            return true;
        }
        BeaconSiteData data = INSTANCE.beaconSiteMap.get(progress.missionInstanceId());
        return data != null && data.beaconCorePositions.contains(pos);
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
        BeaconSiteData siteData = beaconSiteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
            BlockPos anchor = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 19, 17,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            if (anchor == null) return;

            buildAndPopulateBeaconBastion(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 341873128712L) ^ ((long) regionZ * 132897987541L) ^ ((long) subX * 7919L) ^ (subZ * 492871L);
                anchor = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 19, 17,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                if (anchor == null) return;
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateBeaconBastion(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                siteData = rehydrateBeaconSiteData(level, anchor, progress);
                beaconSiteMap.put(instanceId, siteData);
                syncBeaconSignalsToNearbyPlayers(level);
            }
            return;
        }

        int targetCores = Math.max(1, progress.secondaryTargetProgress());
        if (!siteData.beaconDestroyed && progress.secondaryCurrentProgress() < targetCores) {
            // Verify remaining redstone core blocks remain intact (catches indirect destruction)
            for (BlockPos corePos : new ArrayList<>(siteData.beaconCorePositions)) {
                if (level.hasChunkAt(corePos) && !level.getBlockState(corePos).is(Blocks.REDSTONE_BLOCK)) {
                    handleBeaconFloodLightDestroyed(level, regionX, regionZ, subX, subZ, progress, corePos, null);
                    if (progress.isCompleted() || siteData.beaconDestroyed) {
                        return;
                    }
                }
            }

            if (!siteData.beaconDestroyed) {
                long now = level.getGameTime();
                BeaconMorseSignalHelper.SignalState signalState = BeaconMorseSignalHelper.evaluate(now - siteData.startGameTime);
                if (signalState.pulseEdge() && siteData.lastPulseTick != now) {
                    siteData.lastPulseTick = now;
                    Direction dir = signalState.direction();
                    BlockPos mechCenter = siteData.beaconMechanismCenter;
                    double px = mechCenter.getX() + 0.5D + dir.getStepX() * 1.55D;
                    double py = mechCenter.getY() + 1.0D;
                    double pz = mechCenter.getZ() + 0.5D + dir.getStepZ() * 1.55D;
                    level.sendParticles(ParticleTypes.END_ROD, px, py, pz, 5, 0.15D, 0.15D, 0.15D, 0.04D);
                    level.playSound(null, mechCenter, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS,
                            1.2F, signalState.isDash() ? 0.9F : 1.35F);
                }

                if (now % 40 == 0) {
                    syncBeaconSignalsToNearbyPlayers(level);
                }
            }
        }
    }

    private void buildAndPopulateBeaconBastion(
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

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(
                level, instanceId, regionX, regionZ, subX, subZ);
        MountainMissionStructures.BeaconBastionResult res =
                MountainMissionStructures.buildSummitBeaconBastionDetailed(level, anchor, snapshot);
        MissionSiteSnapshotManager.persist(level, snapshot);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.beaconCorePositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        int totalCores = Math.max(1, res.beaconCorePositions().size());
        progress.setTargetProgress(8);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(totalCores);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        spawnBeaconBastionGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);

        beaconSiteMap.put(instanceId, new BeaconSiteData(
                anchor,
                res.beaconMechanismCenter(),
                new ArrayList<>(res.beaconCorePositions()),
                totalCores,
                level.getGameTime(),
                false
        ));
        syncBeaconSignalsToNearbyPlayers(level);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.beacon_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private BeaconSiteData rehydrateBeaconSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        List<BlockPos> cores = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int x = -8; x <= 8; x++) {
            for (int z = -7; z <= 7; z++) {
                for (int y = 0; y <= 26; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            mergedBlocks.add(imm);
                            if (bs.is(Blocks.REDSTONE_BLOCK)) {
                                cores.add(imm);
                            }
                        }
                    }
                }
            }
        }
        cores.sort(Comparator.comparingInt(BlockPos::getY));
        BlockPos mechCenter = new BlockPos(bx + 3, by + 21, bz - 2).immutable();

        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(cores);

        int totalCores = Math.max(2, progress.secondaryTargetProgress());
        boolean alreadyDestroyed = cores.isEmpty()
                || (progress.secondaryTargetProgress() > 0
                && progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress());
        progress.setSecondaryTargetProgress(totalCores);
        progress.setSecondaryCurrentProgress(
                alreadyDestroyed ? totalCores : Math.max(0, totalCores - cores.size()));

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                BlockPos guardPost = mob.getType() == ModEntities.PILLAGER_COMMANDER.get()
                        ? new BlockPos(bx - 4, by + 1, bz - 2)
                        : mob.blockPosition();
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, guardPost, 18.0D, 1.05D));
            }
        }

        return new BeaconSiteData(anchor, mechCenter, cores, totalCores, level.getGameTime(), alreadyDestroyed);
    }

    private void spawnBeaconBastionGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            MountainMissionStructures.BeaconBastionResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(8);

        // 1 Pillager Commander inside the separate West Intelligence Annex
        Mob commander = ModEntities.PILLAGER_COMMANDER.get().create(level);
        if (commander != null) {
            BlockPos cmdSpot = res.commanderSpawnPos();
            if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, commander, instanceId, rx, rz, sx, sz, progress, cmdSpot)) {
                BiomeMissionSiteHelper.stripWanderGoals(commander);
                commander.goalSelector.addGoal(1, new MissionPostGuardGoal(commander, cmdSpot, 16.0D, 1.05D));
            }
        }

        // 2 Pillager Ironclads guarding the front gatehouse entrance
        for (BlockPos spot : res.ironcladSpawnPositions()) {
            Mob ironclad = ModEntities.PILLAGER_IRONCLAD.get().create(level);
            if (ironclad != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, ironclad, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(ironclad);
                ironclad.goalSelector.addGoal(1, new MissionPostGuardGoal(ironclad, spot, 16.0D, 1.05D));
            }
        }

        // 2 Pillager Rapidbows on upper watch deck
        for (BlockPos spot : res.rapidbowSpawnPositions()) {
            Mob rapidbow = ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            if (rapidbow != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, rapidbow, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(rapidbow);
                rapidbow.goalSelector.addGoal(1, new MissionPostGuardGoal(rapidbow, spot, 18.0D, 1.0D));
            }
        }

        // 3 Pillager Marksmen on gatehouse parapet and mid-level balcony (subject to resistance upgrades)
        for (BlockPos spot : res.marksmanSpawnPositions()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 18.0D, 1.0D));
            }
        }
    }

    private void handleBeaconFloodLightDestroyed(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos pos,
            ServerPlayer player
    ) {
        BeaconSiteData data = beaconSiteMap.get(progress.missionInstanceId());
        if (data == null && progress.missionSiteAnchor() != null) {
            data = rehydrateBeaconSiteData(level, progress.missionSiteAnchor(), progress);
            beaconSiteMap.put(progress.missionInstanceId(), data);
        }

        boolean removedFromTracked = progress.trackedBlockPositions().remove(pos);
        boolean removedFromData = (data != null && data.beaconCorePositions.remove(pos));
        if (!removedFromTracked && !removedFromData) {
            return;
        }

        int totalCores = (data != null) ? data.totalCores : Math.max(2, progress.secondaryTargetProgress());
        int remaining = (data != null)
                ? data.beaconCorePositions.size()
                : progress.trackedBlockPositions().size();
        int destroyed = Math.min(totalCores, Math.max(progress.secondaryCurrentProgress() + 1, totalCores - remaining));

        progress.setSecondaryTargetProgress(totalCores);
        progress.setSecondaryCurrentProgress(destroyed);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 18, 0.4D, 0.4D, 0.4D, 0.1D);

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();

        if (remaining <= 0 || destroyed >= totalCores) {
            if (data != null) {
                data.beaconDestroyed = true;
            }
            progress.trackedBlockPositions().clear();
            syncBeaconSignalsToNearbyPlayers(level);

            level.playSound(null, pos, SoundEvents.BEACON_DEACTIVATE, SoundSource.BLOCKS, 1.5F, 0.9F);
            level.sendParticles(ParticleTypes.EXPLOSION, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 4, 0.3D, 0.3D, 0.3D, 0.05D);

            if (!checkBeaconBastionCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                if (player != null) {
                    player.displayClientMessage(Component.translatable("chat.warfront.mission.beacon_severed_remaining"), true);
                } else {
                    ActiveCampaignMissionManager.notifyAttackingPlayersActionbar(
                            level, regionX, regionZ,
                            Component.translatable("chat.warfront.mission.beacon_severed_remaining")
                    );
                }
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        } else {
            level.playSound(null, pos, SoundEvents.STONE_BREAK, SoundSource.BLOCKS, 1.2F, 0.7F);
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
    }

    private boolean checkBeaconBastionCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress()
                || progress.trackedEntityUuids().isEmpty();
        boolean beaconDone = progress.secondaryCurrentProgress() >= Math.max(1, progress.secondaryTargetProgress());

        if (!garrisonDone || !beaconDone) {
            return false;
        }

        beaconSiteMap.remove(progress.missionInstanceId());
        syncBeaconSignalsToNearbyPlayers(level);

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.beacon_destroyed"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.beacon_destroyed")
            );
        }

        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
    }

    private void syncBeaconSignalsToNearbyPlayers(ServerLevel level) {
        if (level == null) return;
        for (ServerPlayer player : level.players()) {
            List<SyncBeaconSignalsPayload.BeaconEntry> nearby = new ArrayList<>();
            for (BeaconSiteData data : beaconSiteMap.values()) {
                if (data.beaconDestroyed) continue;
                BlockPos c = data.beaconMechanismCenter;
                if (player.distanceToSqr(c.getX() + 0.5D, c.getY() + 1.0D, c.getZ() + 0.5D) <= 256.0D * 256.0D) {
                    nearby.add(new SyncBeaconSignalsPayload.BeaconEntry(c, data.startGameTime));
                }
            }
            PacketDistributor.sendToPlayer(player, new SyncBeaconSignalsPayload(nearby));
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
        if (progress == null || progress.isCompleted()) return false;
        if (mob != null && progress.trackedEntityUuids().remove(mob.getUUID())) {
            if (progress.currentProgress() < progress.targetProgress()) {
                progress.incrementProgress();
            }
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (!checkBeaconBastionCompletion(level, regionX, regionZ, subX, subZ, progress, null)) {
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
        if (progress.trackedBlockPositions().contains(pos) || state.is(Blocks.REDSTONE_BLOCK)) {
            BeaconSiteData bData = beaconSiteMap.get(progress.missionInstanceId());
            if (bData == null && progress.missionSiteAnchor() != null) {
                bData = rehydrateBeaconSiteData(level, progress.missionSiteAnchor(), progress);
                beaconSiteMap.put(progress.missionInstanceId(), bData);
            }
            if (progress.trackedBlockPositions().contains(pos)
                    || (bData != null && bData.beaconCorePositions.contains(pos))) {
                handleBeaconFloodLightDestroyed(level, regionX, regionZ, subX, subZ, progress, pos, player);
                return true;
            }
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
        BeaconSiteData removedBeacon = beaconSiteMap.remove(progress.missionInstanceId());
        if (removedBeacon != null) {
            syncBeaconSignalsToNearbyPlayers(level);
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        if (!progress.isCompleted()) {
            progress.setPhaseIndex(0);
        }
    }
}
