package com.warfront.mission.biome;

import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.ForestMissionStructures;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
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
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;
import java.util.UUID;

/**
 * Objective handler for FOREST_CANOPY_BLINDS (Forest Sniping Blinds - Hard).
 * Places 3 independent tall wooden sniping towers (7x22x7) across the subregion
 * and stations 3 Pillager Riflemen atop each tower platform (9 Riflemen total).
 * Primary objective: Eliminate all 9 Pillager Riflemen (0/9).
 */
public final class ForestCanopyBlindsMissionHandler implements MissionObjectiveHandler {

    private static final ForestCanopyBlindsMissionHandler INSTANCE = new ForestCanopyBlindsMissionHandler();
    private static final int TOTAL_TOWER_RIFLEMEN = 9;
    private static final double TOWER_SNIPER_FOLLOW_RANGE = 64.0D;

    private ForestCanopyBlindsMissionHandler() {}

    public static ForestCanopyBlindsMissionHandler getInstance() {
        return INSTANCE;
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
        boolean isFirstBuild = !progress.temporaryStructuresBuilt();
        boolean needsRetryRebuild = progress.temporaryStructuresBuilt() && progress.phaseIndex() == 0;

        if (!isFirstBuild && !needsRetryRebuild) {
            rehydrateTowerSnipers(level, progress);
            return;
        }

        if (isFirstBuild) {
            long siteSeed = level.getSeed()
                    ^ ((long) regionX * 187236128L)
                    ^ ((long) regionZ * 492817231L)
                    ^ ((long) subX * 8191L)
                    ^ (subZ * 381721L);
            List<BlockPos> towerSpots = MissionSiteAnchorResolver.resolveMultipleDryLandAnchors(
                    level, regionX, regionZ, subX, subZ, siteSeed, 3, 7, 7, 16, 36,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
            );
            if (towerSpots == null || towerSpots.isEmpty()) return;

            MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
            ForestMissionStructures.ForestCanopyBlindsResult res = ForestMissionStructures.buildForestCanopyBlindsDetailed(level, towerSpots, snapshot);
            progress.setMissionSiteAnchor(res.anchor());

            progress.structureBlockPositions().clear();
            progress.structureBlockPositions().addAll(res.allStructureBlocks());
            progress.trackedBlockPositions().clear();
            progress.setTemporaryStructuresBuilt(true);

            spawnTowerRiflemen(level, instanceId, regionX, regionZ, subX, subZ, progress, res.riflemanSpawnPositions());
        } else {
            // Player retreated and re-entered: rebuild any damaged tower blocks and reset full 9-Rifleman garrison
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            long siteSeed = level.getSeed()
                    ^ ((long) regionX * 187236128L)
                    ^ ((long) regionZ * 492817231L)
                    ^ ((long) subX * 8191L)
                    ^ (subZ * 381721L);
            List<BlockPos> towerSpots = MissionSiteAnchorResolver.resolveMultipleDryLandAnchors(
                    level, regionX, regionZ, subX, subZ, siteSeed, 3, 7, 7, 16, 36,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
            );
            if (towerSpots != null && !towerSpots.isEmpty()) {
                ForestMissionStructures.ForestCanopyBlindsResult res = ForestMissionStructures.buildForestCanopyBlindsDetailed(level, towerSpots, null);
                progress.setMissionSiteAnchor(res.anchor());
                progress.structureBlockPositions().clear();
                progress.structureBlockPositions().addAll(res.allStructureBlocks());
                spawnTowerRiflemen(level, instanceId, regionX, regionZ, subX, subZ, progress, res.riflemanSpawnPositions());
            }
        }

        int targetCount = progress.trackedEntityUuids().isEmpty() ? TOTAL_TOWER_RIFLEMEN : progress.trackedEntityUuids().size();
        progress.setTargetProgress(targetCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);
        progress.setPhaseIndex(1);

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnTowerRiflemen(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            List<BlockPos> spawnPositions
    ) {
        progress.trackedEntityUuids().clear();
        for (BlockPos pos : spawnPositions) {
            Mob rifleman = ModEntities.PILLAGER_RIFLEMAN.get().create(level);
            if (rifleman != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                    level, rifleman, instanceId, rx, rz, sx, sz, progress, pos)) {
                configureTowerSniper(rifleman);
            }
        }
    }

    private void configureTowerSniper(Mob rifleman) {
        rifleman.addTag("warfront_tower_sniper");
        rifleman.getPersistentData().putBoolean("warfront_stationary_sniper", true);
        BiomeMissionSiteHelper.stripWanderGoals(rifleman);
        AttributeInstance followAttr = rifleman.getAttribute(Attributes.FOLLOW_RANGE);
        if (followAttr != null && followAttr.getBaseValue() < TOWER_SNIPER_FOLLOW_RANGE) {
            followAttr.setBaseValue(TOWER_SNIPER_FOLLOW_RANGE);
        }
    }

    private void rehydrateTowerSnipers(ServerLevel level, ActiveSubRegionProgress progress) {
        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (entity instanceof Mob mob && mob.isAlive()) {
                configureTowerSniper(mob);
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
        if (progress == null || progress.isCompleted() || mob == null) return false;

        if (progress.trackedEntityUuids().remove(mob.getUUID())) {
            progress.incrementProgress();
            level.playSound(null, mob.blockPosition(), SoundEvents.CROSSBOW_HIT, SoundSource.HOSTILE, 1.0F, 0.9F);
            level.sendParticles(ParticleTypes.CRIT, mob.getX(), mob.getY() + 1.0D, mob.getZ(), 10, 0.25D, 0.25D, 0.25D, 0.05D);

            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty()) {
                ActiveCampaignMissionManager.notifyAttackingPlayers(
                        level, regionX, regionZ,
                        Component.translatable("chat.warfront.mission.canopy_blinds_neutralized")
                );
                ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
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
        return false;
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
