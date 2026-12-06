package com.warfront.mission.defense;

import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.spawn.EnemyEncounterSpawner;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for {@link com.warfront.mission.MissionType#HOLD_THE_CHOKEPOINT} ("Hold the Ground").
 *
 * Defenders hold an 18-block perimeter across 5 resistance-scaled border waves with a 15-second
 * grace period between waves. Integrity decays by 0.5%/s per enemy inside the perimeter (capped
 * at 5%/s) and recovers passively at 0.5%/s when clear with a defender within 24 blocks.
 *
 * STRICT INVARIANT: ZERO STRUCTURE GENERATION. No blocks placed or templates pasted.
 */
public final class HoldTheChokepointMissionHandler implements MissionObjectiveHandler {

    private static final HoldTheChokepointMissionHandler INSTANCE = new HoldTheChokepointMissionHandler();

    private static final int TOTAL_WAVES = 5;
    private static final long GRACE_TICKS = 300L; // 15 seconds
    private static final double PERIMETER_RADIUS_SQ = 18.0D * 18.0D;
    private static final double PLAYER_RECOVERY_RADIUS_SQ = 24.0D * 24.0D;
    private static final float DECAY_PER_ENEMY_PER_SEC = 0.5F;
    private static final float MAX_DECAY_PER_SEC = 5.0F;
    private static final float PASSIVE_RECOVERY_PER_SEC = 0.5F;
    private static final double ADVANCE_SPEED = 1.15D;

    public static class HoldGroundData {
        final BlockPos perimeterCenter;
        float defenseIntegrity = 100.0F;
        int currentWave = 0;
        boolean inGrace = false;
        long graceEndTick = 0L;
        int waveInitialSize = 0;
        final Set<UUID> activeWaveMobs = new HashSet<>();
        long lastDecayTick = 0L;

        HoldGroundData(BlockPos perimeterCenter) {
            this.perimeterCenter = perimeterCenter;
        }
    }

    private final ConcurrentHashMap<UUID, HoldGroundData> dataMap = new ConcurrentHashMap<>();

    private HoldTheChokepointMissionHandler() {
    }

    public static HoldTheChokepointMissionHandler getInstance() {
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
        if (progress == null || progress.isCompleted()) {
            return;
        }

        UUID instanceId = progress.missionInstanceId();
        long now = level.getGameTime();

        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxX = subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        int centerX = (subMinX + subMaxX) / 2;
        int centerZ = (subMinZ + subMaxZ) / 2;

        HoldGroundData data = dataMap.computeIfAbsent(instanceId, id -> {
            int surfaceY = EnemyEncounterSpawner.findDryLandSurfaceY(level, centerX, centerZ);
            if (surfaceY == Integer.MIN_VALUE) {
                surfaceY = player.getBlockY();
            }
            BlockPos centerPos = new BlockPos(centerX, surfaceY, centerZ);
            HoldGroundData hg = new HoldGroundData(centerPos);
            boolean hasSavedProgress = (progress.currentProgress() > 0 || progress.phaseIndex() > 0);
            hg.defenseIntegrity = hasSavedProgress ? Math.max(1.0F, Math.min(100.0F, progress.currentProgress())) : 100.0F;
            if (progress.phaseIndex() > 10) {
                hg.inGrace = true;
                hg.currentWave = Math.max(1, Math.min(TOTAL_WAVES - 1, progress.phaseIndex() - 11));
                int secsLeft = Math.max(1, Math.min(15, progress.secondaryCurrentProgress()));
                hg.graceEndTick = now + secsLeft * 20L;
            } else if (progress.phaseIndex() >= 1) {
                hg.currentWave = Math.min(TOTAL_WAVES, progress.phaseIndex());
                hg.activeWaveMobs.addAll(progress.trackedEntityUuids());
                hg.waveInitialSize = Math.max(hg.activeWaveMobs.size(), progress.secondaryTargetProgress());
            }
            progress.setTargetProgress(100);
            progress.setCurrentProgress(Math.round(hg.defenseIntegrity));
            progress.setMissionSiteAnchor(centerPos);
            return hg;
        });

        // Purge dead wave mobs (and exclude standby Wall-Breakers from blocking wave completion)
        data.activeWaveMobs.removeIf(uuid -> {
            Entity e = level.getEntity(uuid);
            if (e instanceof com.warfront.entity.PillagerCannoneerEntity c && c.isWallBreaker()) {
                return true;
            }
            boolean dead = (e == null || !e.isAlive());
            if (dead) {
                progress.trackedEntityUuids().remove(uuid);
            }
            return dead;
        });

        // 1. Wave & Grace Period Lifecycle
        if (data.currentWave == 0 && !data.inGrace) {
            spawnNextWave(level, regionX, regionZ, subX, subZ, progress, data, player, centerX, centerZ);
        } else if (!data.inGrace && data.activeWaveMobs.isEmpty()) {
            if (handleWaveCleared(level, regionX, regionZ, subX, subZ, progress, data, now)) {
                return;
            }
        } else if (data.inGrace && now >= data.graceEndTick) {
            data.inGrace = false;
            spawnNextWave(level, regionX, regionZ, subX, subZ, progress, data, player, centerX, centerZ);
        }

        // 2. Integrity Decay / Passive Recovery Evaluation (every 20 ticks = 1s)
        if (now - data.lastDecayTick >= 20L) {
            data.lastDecayTick = now;

            int invadersInsidePerimeter = 0;
            for (UUID mobUuid : data.activeWaveMobs) {
                Entity e = level.getEntity(mobUuid);
                if (e != null && e.isAlive()) {
                    double dx = e.getX() - (data.perimeterCenter.getX() + 0.5D);
                    double dz = e.getZ() - (data.perimeterCenter.getZ() + 0.5D);
                    if (dx * dx + dz * dz <= PERIMETER_RADIUS_SQ) {
                        invadersInsidePerimeter++;
                    }
                }
            }

            boolean playerNearPerimeter = false;
            for (ServerPlayer sp : level.players()) {
                if (sp.isAlive() && !sp.isSpectator()) {
                    double dx = sp.getX() - (data.perimeterCenter.getX() + 0.5D);
                    double dz = sp.getZ() - (data.perimeterCenter.getZ() + 0.5D);
                    if (dx * dx + dz * dz <= PLAYER_RECOVERY_RADIUS_SQ) {
                        playerNearPerimeter = true;
                        break;
                    }
                }
            }

            if (invadersInsidePerimeter > 0) {
                float decay = Math.min(MAX_DECAY_PER_SEC, invadersInsidePerimeter * DECAY_PER_ENEMY_PER_SEC);
                data.defenseIntegrity = Math.max(0.0F, data.defenseIntegrity - decay);
            } else if (playerNearPerimeter && data.defenseIntegrity < 100.0F) {
                data.defenseIntegrity = Math.min(100.0F, data.defenseIntegrity + PASSIVE_RECOVERY_PER_SEC);
            }

            syncHudProgress(progress, data, now);

            if (data.defenseIntegrity <= 0.0F) {
                ActiveCampaignMissionManager.failMission(level, regionX, regionZ, subX, subZ, progress,
                        Component.translatable("log.warfront.mission.chokepoint_overrun_reason"));
                dataMap.remove(instanceId);
                return;
            }

            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
    }

    private void spawnNextWave(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            HoldGroundData data,
            ServerPlayer player,
            int centerX, int centerZ) {
        data.currentWave++;

        RegionData regions = RegionData.get(level);
        RegionData.SiegeCampaign siege = (regions != null) ? regions.getSiege(regionX, regionZ) : null;
        int[] borderAnchor = DefeatInvadingForcesMissionHandler.resolveBorderSpawnAnchor(
                level, siege, regionX, regionZ, subX, subZ);
        float attackerRes = DefeatInvadingForcesMissionHandler.resolveAttackerResistance(level, regionX, regionZ);

        List<Mob> spawned = EnemyEncounterSpawner.spawnDefenseMissionSquad(
                level,
                regionX, regionZ,
                subX, subZ,
                attackerRes,
                borderAnchor[0], borderAnchor[1],
                centerX, centerZ,
                progress.missionInstanceId(),
                ADVANCE_SPEED
        );

        for (Mob mob : spawned) {
            progress.trackedEntityUuids().add(mob.getUUID());
            data.activeWaveMobs.add(mob.getUUID());
        }
        data.waveInitialSize = Math.max(1, spawned.size());

        syncHudProgress(progress, data, level.getGameTime());
        if (regions != null) {
            regions.setDirty();
        }
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 1.4F, 1.0F);
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private boolean handleWaveCleared(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            HoldGroundData data,
            long now) {
        if (data.currentWave >= TOTAL_WAVES) {
            if (data.defenseIntegrity > 0.0F) {
                ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
                dataMap.remove(progress.missionInstanceId());
                return true;
            }
            return false;
        }
        data.inGrace = true;
        data.graceEndTick = now + GRACE_TICKS;
        syncHudProgress(progress, data, now);
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        return false;
    }

    private static void syncHudProgress(ActiveSubRegionProgress progress, HoldGroundData data, long now) {
        progress.setTargetProgress(100);
        int integrityDisplay = (data.defenseIntegrity <= 0.0F) ? 0 : Math.max(1, Math.round(data.defenseIntegrity));
        progress.setCurrentProgress(integrityDisplay);

        if (data.inGrace) {
            int nextWave = Math.min(TOTAL_WAVES, data.currentWave + 1);
            int secsLeft = (int) Math.max(0L, (data.graceEndTick - now + 19L) / 20L);
            progress.setPhaseIndex(10 + nextWave);
            progress.setSecondaryCurrentProgress(secsLeft);
            progress.setSecondaryTargetProgress(15);
        } else {
            int wave = Math.max(1, Math.min(TOTAL_WAVES, data.currentWave));
            int total = Math.max(1, data.waveInitialSize);
            int defeated = Math.max(0, Math.min(total, total - data.activeWaveMobs.size()));
            progress.setPhaseIndex(wave);
            progress.setSecondaryCurrentProgress(defeated);
            progress.setSecondaryTargetProgress(total);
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

        UUID mobUuid = (mob != null) ? mob.getUUID() : null;
        UUID instanceId = progress.missionInstanceId();
        HoldGroundData data = dataMap.get(instanceId);

        if (mobUuid != null && data != null && data.activeWaveMobs.remove(mobUuid)) {
            progress.trackedEntityUuids().remove(mobUuid);
            long now = level.getGameTime();
            syncHudProgress(progress, data, now);

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (data.activeWaveMobs.isEmpty()) {
                handleWaveCleared(level, regionX, regionZ, subX, subZ, progress, data, now);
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
        if (progress != null) {
            dataMap.remove(progress.missionInstanceId());
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }
    }
}
