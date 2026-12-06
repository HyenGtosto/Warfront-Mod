package com.warfront.mission.defense;

import com.warfront.ai.goal.AdvanceToLocationGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.CampaignPresenceTracker;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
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
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for {@link com.warfront.mission.MissionType#DEFEAT_INVADING_FORCES}.
 *
 * Spawns uncapped resistance-scaled Pillager border squads that march toward the closest
 * defending player (updating march targets at most every 20 ticks). Fails if living mission
 * invaders reach or exceed 3x expected squad size continuously for 10 seconds.
 *
 * STRICT INVARIANT: ZERO STRUCTURE GENERATION. No blocks placed or templates pasted.
 */
public final class DefeatInvadingForcesMissionHandler implements MissionObjectiveHandler {

    private static final DefeatInvadingForcesMissionHandler INSTANCE = new DefeatInvadingForcesMissionHandler();

    private static final long TARGET_UPDATE_INTERVAL_TICKS = 20L;
    private static final long OVERRUN_EVAL_INTERVAL_TICKS = 20L;
    private static final long SQUAD_REINFORCE_INTERVAL_TICKS = 400L; // 20s cadence (no max squad cap)
    private static final long SQUAD_FAST_REFILL_TICKS = 100L;        // 5s when field nearly empty
    private static final int OVERRUN_TIMEOUT_SECONDS = 10;
    private static final double ADVANCE_SPEED = 1.15D;

    public static class InvasionState {
        final Set<UUID> activeInvaders = new HashSet<>();
        long nextSpawnTick = 0L;
        long lastTargetUpdateTick = 0L;
        long lastOverrunCheckTick = 0L;
        int overrunSeconds = 0;
        int cachedOverrunCap = 12;
    }

    private final ConcurrentHashMap<UUID, InvasionState> states = new ConcurrentHashMap<>();

    private DefeatInvadingForcesMissionHandler() {
    }

    public static DefeatInvadingForcesMissionHandler getInstance() {
        return INSTANCE;
    }

    /**
     * Resolves an attacking cardinal spawn direction {@code {dirX, dirZ}} for a defense mission subregion,
     * considering both external attacking borders touching {@code (subX, subZ)} and adjacent lost subregions.
     */
    public static int[] resolveWaveSpawnDirection(
            RegionData.SiegeCampaign siege,
            int regionX, int regionZ,
            int subX, int subZ,
            RandomSource random) {
        if (siege != null) {
            List<int[]> edges = new ArrayList<>();
            int lostMask = siege.lostSubRegionsMask() & 0xF;
            if (subX == 1 && (lostMask & (1 << (subZ * 2))) != 0) edges.add(new int[]{-1, 0});
            if (subX == 0 && (lostMask & (1 << (subZ * 2 + 1))) != 0) edges.add(new int[]{1, 0});
            if (subZ == 1 && (lostMask & (1 << subX)) != 0) edges.add(new int[]{0, -1});
            if (subZ == 0 && (lostMask & (1 << (2 + subX))) != 0) edges.add(new int[]{0, 1});

            if (siege.sources() != null) {
                for (RegionData.SourcePos src : siege.sources()) {
                    int dx = src.x() - regionX;
                    int dz = src.z() - regionZ;
                    if (dx < 0 && subX == 0) edges.add(new int[]{-1, 0});
                    if (dx > 0 && subX == 1) edges.add(new int[]{1, 0});
                    if (dz < 0 && subZ == 0) edges.add(new int[]{0, -1});
                    if (dz > 0 && subZ == 1) edges.add(new int[]{0, 1});
                }
            }

            if (!edges.isEmpty()) {
                return edges.get(random.nextInt(edges.size()));
            }
            if (siege.sources() != null && !siege.sources().isEmpty()) {
                RegionData.SourcePos src = siege.sources().get(0);
                int dx = src.x() - regionX;
                int dz = src.z() - regionZ;
                return (Math.abs(dx) >= Math.abs(dz))
                        ? new int[]{dx < 0 ? -1 : 1, 0}
                        : new int[]{0, dz < 0 ? -1 : 1};
            }
        }
        return new int[]{(subX == 0) ? -1 : 1, 0};
    }

    /**
     * Picks an enemy-facing border spawn anchor {@code {borderX, borderZ}} inside {@code (subX, subZ)}.
     */
    public static int[] resolveBorderSpawnAnchor(
            ServerLevel level,
            RegionData.SiegeCampaign siege,
            int regionX, int regionZ,
            int subX, int subZ) {
        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxX = subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;

        int[] spawnDir = resolveWaveSpawnDirection(siege, regionX, regionZ, subX, subZ, level.getRandom());
        int dirX = spawnDir[0];
        int dirZ = spawnDir[1];

        int borderX;
        int borderZ;
        int span = Math.max(1, SubRegionPos.SUBREGION_SIZE_BLOCKS - 20);
        if (dirX != 0) {
            borderX = (dirX < 0) ? subMinX + 4 : subMaxX - 4;
            borderZ = subMinZ + 10 + level.getRandom().nextInt(span);
        } else {
            borderZ = (dirZ < 0) ? subMinZ + 4 : subMaxZ - 4;
            borderX = subMinX + 10 + level.getRandom().nextInt(span);
        }
        return new int[]{borderX, borderZ};
    }

    /**
     * Resolves the attacking resistance used to scale defense squads (max across siege sources, fallback 35.0F).
     */
    public static float resolveAttackerResistance(ServerLevel level, int regionX, int regionZ) {
        if (level == null) {
            return 35.0F;
        }
        RegionData regions = RegionData.get(level);
        if (regions == null) {
            return 35.0F;
        }
        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        float maxRes = 0.0F;
        if (siege != null && siege.sources() != null) {
            for (RegionData.SourcePos src : siege.sources()) {
                maxRes = Math.max(maxRes, regions.calculateEffectiveResistance(src.x(), src.z()));
            }
        }
        return maxRes > 0.0F ? maxRes : 35.0F;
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
        InvasionState state = states.computeIfAbsent(instanceId, id -> {
            InvasionState s = new InvasionState();
            if (!progress.trackedEntityUuids().isEmpty()) {
                s.activeInvaders.addAll(progress.trackedEntityUuids());
            }
            s.overrunSeconds = Math.max(0, Math.min(OVERRUN_TIMEOUT_SECONDS, progress.phaseIndex()));
            return s;
        });

        if (progress.currentProgress() >= progress.targetProgress()) {
            ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
            states.remove(instanceId);
            return;
        }

        long now = level.getGameTime();
        float attackerRes = resolveAttackerResistance(level, regionX, regionZ);
        int expectedSquadSize = EnemyEncounterSpawner.getExpectedDefenseSquadSize(level, attackerRes);
        int overrunCap = Math.max(3, 3 * expectedSquadSize);
        state.cachedOverrunCap = overrunCap;
        progress.setSecondaryTargetProgress(overrunCap);

        // 1. Prune dead invaders and evaluate overrun condition (every 20 ticks = 1s)
        if (now - state.lastOverrunCheckTick >= OVERRUN_EVAL_INTERVAL_TICKS) {
            state.lastOverrunCheckTick = now;

            pruneDeadInvaders(level, state, progress);

            int livingCount = state.activeInvaders.size();
            progress.setSecondaryCurrentProgress(livingCount);

            if (livingCount >= overrunCap) {
                state.overrunSeconds++;
                progress.setPhaseIndex(Math.min(OVERRUN_TIMEOUT_SECONDS, state.overrunSeconds));
                if (state.overrunSeconds >= OVERRUN_TIMEOUT_SECONDS) {
                    ActiveCampaignMissionManager.failMission(level, regionX, regionZ, subX, subZ, progress,
                            Component.translatable("log.warfront.mission.invaders_overrun_reason"));
                    states.remove(instanceId);
                    return;
                }
            } else {
                state.overrunSeconds = 0;
                progress.setPhaseIndex(0);
            }

            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }

        // 2. Update march target toward the closest active defender (max once per 20 ticks)
        ServerPlayer targetDefender = findClosestDefendingPlayer(level, regionX, regionZ, subX, subZ, player);
        if (now - state.lastTargetUpdateTick >= TARGET_UPDATE_INTERVAL_TICKS) {
            state.lastTargetUpdateTick = now;
            if (targetDefender != null) {
                updateMarchTargets(level, state,
                        targetDefender.getBlockX(), targetDefender.getBlockY(), targetDefender.getBlockZ());
            }
        }

        // 3. Uncapped border squad spawning
        if (state.activeInvaders.size() <= 2 && state.nextSpawnTick > now + SQUAD_FAST_REFILL_TICKS) {
            state.nextSpawnTick = now + SQUAD_FAST_REFILL_TICKS;
        }

        if (now >= state.nextSpawnTick) {
            RegionData regions = RegionData.get(level);
            RegionData.SiegeCampaign siege = (regions != null) ? regions.getSiege(regionX, regionZ) : null;
            int[] borderAnchor = resolveBorderSpawnAnchor(level, siege, regionX, regionZ, subX, subZ);

            int subCenterX = regionX * RegionData.REGION_SIZE_BLOCKS
                    + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS
                    + SubRegionPos.SUBREGION_SIZE_BLOCKS / 2;
            int subCenterZ = regionZ * RegionData.REGION_SIZE_BLOCKS
                    + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS
                    + SubRegionPos.SUBREGION_SIZE_BLOCKS / 2;

            int marchX = (targetDefender != null) ? targetDefender.getBlockX() : subCenterX;
            int marchZ = (targetDefender != null) ? targetDefender.getBlockZ() : subCenterZ;

            List<Mob> spawned = EnemyEncounterSpawner.spawnDefenseMissionSquad(
                    level,
                    regionX, regionZ,
                    subX, subZ,
                    attackerRes,
                    borderAnchor[0], borderAnchor[1],
                    marchX, marchZ,
                    instanceId,
                    ADVANCE_SPEED
            );

            for (Mob mob : spawned) {
                progress.trackedEntityUuids().add(mob.getUUID());
                state.activeInvaders.add(mob.getUUID());
            }

            state.nextSpawnTick = now + SQUAD_REINFORCE_INTERVAL_TICKS;
            if (!spawned.isEmpty()) {
                progress.setSecondaryCurrentProgress(state.activeInvaders.size());
                if (regions != null) {
                    regions.setDirty();
                }
                level.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 1.2F, 1.0F);
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private static void pruneDeadInvaders(ServerLevel level, InvasionState state, ActiveSubRegionProgress progress) {
        state.activeInvaders.removeIf(uuid -> {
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
    }

    private static void updateMarchTargets(ServerLevel level, InvasionState state, int px, int py, int pz) {
        for (UUID uuid : state.activeInvaders) {
            Entity e = level.getEntity(uuid);
            if (!(e instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            for (WrappedGoal wg : mob.goalSelector.getAvailableGoals()) {
                if (wg.getGoal() instanceof AdvanceToLocationGoal advance) {
                    advance.setTargetLocation(px, py, pz);
                    break;
                }
            }
        }
    }

    private static ServerPlayer findClosestDefendingPlayer(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ServerPlayer triggerPlayer) {
        int subCenterX = regionX * RegionData.REGION_SIZE_BLOCKS
                + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS
                + SubRegionPos.SUBREGION_SIZE_BLOCKS / 2;
        int subCenterZ = regionZ * RegionData.REGION_SIZE_BLOCKS
                + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS
                + SubRegionPos.SUBREGION_SIZE_BLOCKS / 2;

        RegionData regions = RegionData.get(level);
        RegionData.SiegeCampaign siege = (regions != null) ? regions.getSiege(regionX, regionZ) : null;
        UUID defenderFactionId = (siege != null) ? siege.defenderPlayerFactionId() : null;
        PlayerFactionData factionData = PlayerFactionData.get(level);

        ServerPlayer best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ServerPlayer sp : level.players()) {
            if (!sp.isAlive() || sp.isSpectator()) {
                continue;
            }
            if (!CampaignPresenceTracker.isPlayerIn3x3SubRegionRange(sp, regionX, regionZ, subX, subZ)) {
                int spRegX = Math.floorDiv(sp.getBlockX(), RegionData.REGION_SIZE_BLOCKS);
                int spRegZ = Math.floorDiv(sp.getBlockZ(), RegionData.REGION_SIZE_BLOCKS);
                if (spRegX != regionX || spRegZ != regionZ) {
                    continue;
                }
            }
            if (defenderFactionId != null && factionData != null) {
                PlayerFaction pf = factionData.getFactionByPlayer(sp.getUUID());
                if (pf == null || !defenderFactionId.equals(pf.getId())) {
                    continue;
                }
            }
            double dx = sp.getX() - subCenterX;
            double dz = sp.getZ() - subCenterZ;
            double distSq = dx * dx + dz * dz;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = sp;
            }
        }

        if (best == null && triggerPlayer != null && triggerPlayer.isAlive() && !triggerPlayer.isSpectator()) {
            return triggerPlayer;
        }
        return best;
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
        InvasionState state = states.get(instanceId);

        boolean tracked = false;
        if (mobUuid != null) {
            if (progress.trackedEntityUuids().remove(mobUuid)) {
                tracked = true;
            }
            if (state != null && state.activeInvaders.remove(mobUuid)) {
                tracked = true;
            }
        }

        // Also credit kills of pre-existing Attack Roamers belonging to the invading faction inside this subregion
        boolean roamerInSubregion = false;
        if (!tracked && mob != null && mobFaction == progress.targetFaction()) {
            int mobRegX = Math.floorDiv(mob.getBlockX(), RegionData.REGION_SIZE_BLOCKS);
            int mobRegZ = Math.floorDiv(mob.getBlockZ(), RegionData.REGION_SIZE_BLOCKS);
            int mobSubX = Math.floorMod(Math.floorDiv(mob.getBlockX(), SubRegionPos.SUBREGION_SIZE_BLOCKS), 2);
            int mobSubZ = Math.floorMod(Math.floorDiv(mob.getBlockZ(), SubRegionPos.SUBREGION_SIZE_BLOCKS), 2);
            roamerInSubregion = (mobRegX == regionX && mobRegZ == regionZ && mobSubX == subX && mobSubZ == subZ);
        }

        if (tracked || roamerInSubregion) {
            progress.incrementProgress();
            if (state != null) {
                progress.setSecondaryCurrentProgress(state.activeInvaders.size());
                if (state.activeInvaders.size() < state.cachedOverrunCap && state.overrunSeconds > 0) {
                    state.overrunSeconds = 0;
                    progress.setPhaseIndex(0);
                }
            }

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (progress.currentProgress() >= progress.targetProgress()) {
                ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
                states.remove(instanceId);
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
            states.remove(progress.missionInstanceId());
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }
    }
}
