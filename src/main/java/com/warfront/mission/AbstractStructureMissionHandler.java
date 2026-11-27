package com.warfront.mission;

import com.warfront.entity.ModEntities;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.MissionTemplatePlacer;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.MissionEntityTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.EventHooks;

import java.util.UUID;

/**
 * Shared base handler for structure-based biome missions (Desert, Swamp, Tundra, Plains).
 * Centralizes dry-land site anchor resolution, snapshot initialization, Pitfall #3
 * despawn-protected objective mob spawning, tracked block destruction, and terminal cleanup dispersal.
 */
public abstract class AbstractStructureMissionHandler implements MissionObjectiveHandler {

    protected abstract long computeSiteSeed(long worldSeed, int regionX, int regionZ, int subX, int subZ);

    protected abstract MissionTemplatePlacer.GenericStructureResult buildAndPopulateSite(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            MissionSiteSnapshot snapshot
    );

    protected boolean shouldCompleteOnEntityKilled(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            Mob mob
    ) {
        return false;
    }

    protected abstract void dropRewards(ServerLevel level, BlockPos anchor, MissionType type);

    @Override
    public void onPlayerInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted() || progress.temporaryStructuresBuilt()) {
            return;
        }

        UUID instanceId = progress.missionInstanceId();
        long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
        BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                level, regionX, regionZ, subX, subZ, siteSeed, 10, 10,
                com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
        if (anchor == null) {
            return;
        }

        progress.setMissionSiteAnchor(anchor);
        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        MissionTemplatePlacer.GenericStructureResult result =
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, progress, anchor, snapshot);
        if (result == null) {
            return;
        }

        progress.trackedBlockPositions().addAll(result.targetPositions());
        progress.setTemporaryStructuresBuilt(true);
        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    protected void spawnSquad(
            ServerLevel level,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            int marksmen, int warriors, int ironclads, int commanders, int elites
    ) {
        for (int i = 0; i < marksmen; i++) spawnObjectiveMob(level, ModEntities.PILLAGER_MARKSMAN.get().create(level), rx, rz, sx, sz, progress, anchor);
        for (int i = 0; i < warriors; i++) spawnObjectiveMob(level, ModEntities.PILLAGER_WARRIOR.get().create(level), rx, rz, sx, sz, progress, anchor);
        for (int i = 0; i < ironclads; i++) spawnObjectiveMob(level, ModEntities.PILLAGER_IRONCLAD.get().create(level), rx, rz, sx, sz, progress, anchor);
        for (int i = 0; i < commanders; i++) spawnObjectiveMob(level, ModEntities.PILLAGER_COMMANDER.get().create(level), rx, rz, sx, sz, progress, anchor);
        for (int i = 0; i < elites; i++) spawnObjectiveMob(level, ModEntities.PILLAGER_ELITE.get().create(level), rx, rz, sx, sz, progress, anchor);
    }

    protected void spawnObjectiveMob(
            ServerLevel level,
            Mob mob,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos pos
    ) {
        if (mob == null) {
            return;
        }
        UUID instanceId = progress.missionInstanceId();
        mob.moveTo(
                pos.getX() + 0.5D + (level.random.nextDouble() - 0.5D) * 4.0D,
                pos.getY() + 1.0D,
                pos.getZ() + 0.5D + (level.random.nextDouble() - 0.5D) * 4.0D,
                level.random.nextFloat() * 360.0F,
                0.0F);
        EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
        mob.setPersistenceRequired();
        if (level.addFreshEntity(mob)) {
            mob.addTag("warfront_mission");
            mob.getPersistentData().putBoolean("isMissionMob", true);
            mob.getPersistentData().putBoolean("preventActiveDespawn", true);
            mob.getPersistentData().putUUID("missionInstanceId", instanceId);
            MissionEntityTracker.registerMissionMob(mob, instanceId, rx, rz, sx, sz, progress.targetFaction());
            progress.trackedEntityUuids().add(mob.getUUID());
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
        if (progress == null || progress.isCompleted()) {
            return false;
        }
        if (mob != null && progress.trackedEntityUuids().remove(mob.getUUID())) {
            if (shouldCompleteOnEntityKilled(level, regionX, regionZ, subX, subZ, progress, mob)) {
                dropRewards(level, progress.missionSiteAnchor(), progress.missionType());
                ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
                return true;
            }
            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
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
        if (progress.trackedBlockPositions().remove(pos)) {
            level.playSound(null, pos, SoundEvents.ANVIL_DESTROY, SoundSource.BLOCKS, 1.2F, 1.1F);
            level.sendParticles(ParticleTypes.EXPLOSION, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 3, 0.2D, 0.2D, 0.2D, 0.05D);

            progress.incrementProgress();
            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (progress.currentProgress() >= progress.targetProgress() || progress.trackedBlockPositions().isEmpty()) {
                dropRewards(level, progress.missionSiteAnchor(), progress.missionType());
                ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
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
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
    }
}
