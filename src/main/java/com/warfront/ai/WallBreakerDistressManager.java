package com.warfront.ai;

import com.warfront.Warfront;
import com.warfront.ai.goal.AdvanceToLocationGoal;
import com.warfront.entity.AbstractWarfrontPillager;
import com.warfront.entity.CannonBombEntity;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerCannoneerEntity;
import com.warfront.entity.PillagerRapidbowEntity;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.CampaignPresenceTracker;
import com.warfront.mission.MissionType;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.spawn.EnemyEncounterSpawner;
import com.warfront.spawn.MissionEntityTracker;
import com.warfront.spawn.SubregionPatrolManager;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates path-blocked distress signals across active attack and defense missions.
 *
 * Strictly separates squads into three behavioral categories:
 *   1. Coordinate-Goal mission squads (marching to a designated AdvanceToLocationGoal coordinate
 *      even without player aggro, e.g. counter-assaults or Hold the Ground perimeters).
 *   2. Player-Homing mission squads (Defeat Invading Forces, Eliminate Hostiles hunt squads, or
 *      recently player-aggroed mission units, evaluated regardless of transient LOS drops).
 *   3. Ambient/Roamer squads (Attack Roamers, HQ Patrols, passive Scouts, non-hunting patrols)
 *      which are strictly excluded and never call Wall-Breakers.
 */
public final class WallBreakerDistressManager {

    public record BlastZone(BlockPos center, double radiusSq, long expiryTick, UUID shooterUuid) {
    }

    private record DistressDestination(BlockPos blockPos, Vec3 chestVec, Vec3 eyeVec) {
    }

    private record DistressedCaller(AbstractWarfrontPillager mob, BlockPos breachPos) {
    }

    private static final long EVAL_INTERVAL_TICKS = 20L;
    private static final int MULTI_BLOCKED_SECONDS_THRESHOLD = 3;
    private static final int SOLO_BLOCKED_SECONDS_THRESHOLD = 4;
    private static final long POST_SHOT_COOLDOWN_TICKS = 100L;   // 5s before re-assigning existing Wall-Breaker
    private static final long RESPAWN_COOLDOWN_TICKS = 600L;     // 30s if mission Wall-Breaker is killed
    private static final long RECENT_AGGRO_MEMORY_TICKS = 200L;  // 10s memory bridging vanilla 3s unseen reset
    private static final double CLOSING_PROGRESS_THRESHOLD = 0.5D;

    private static final Map<UUID, BlastZone> ACTIVE_BLAST_ZONES = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> BLOCKED_SECONDS_BY_MOB = new ConcurrentHashMap<>();
    private static final Map<UUID, Double> LAST_DIST_BY_MOB = new ConcurrentHashMap<>();
    private static final Map<UUID, UUID> MISSION_WALL_BREAKER = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> MISSION_RESPAWN_COOLDOWN = new ConcurrentHashMap<>();

    private static long lastEvalTick = 0L;

    private WallBreakerDistressManager() {
    }

    public static void clearSessionState() {
        ACTIVE_BLAST_ZONES.clear();
        BLOCKED_SECONDS_BY_MOB.clear();
        LAST_DIST_BY_MOB.clear();
        MISSION_WALL_BREAKER.clear();
        MISSION_RESPAWN_COOLDOWN.clear();
        lastEvalTick = 0L;
    }

    public static void registerBlastZone(UUID shooterUuid, BlockPos center, double radius, long expiryTick) {
        if (shooterUuid == null || center == null) {
            return;
        }
        ACTIVE_BLAST_ZONES.put(shooterUuid, new BlastZone(center.immutable(), radius * radius, expiryTick, shooterUuid));
    }

    public static void clearBlastZone(UUID shooterUuid) {
        if (shooterUuid != null) {
            ACTIVE_BLAST_ZONES.remove(shooterUuid);
        }
    }

    @Nullable
    public static BlastZone findActiveBlastZoneContaining(Level level, Vec3 pos) {
        if (level == null || pos == null || ACTIVE_BLAST_ZONES.isEmpty()) {
            return null;
        }
        long now = level.getGameTime();
        for (BlastZone zone : ACTIVE_BLAST_ZONES.values()) {
            if (zone.expiryTick() <= now) {
                continue;
            }
            double dx = pos.x - (zone.center().getX() + 0.5D);
            double dz = pos.z - (zone.center().getZ() + 0.5D);
            if ((dx * dx + dz * dz) <= zone.radiusSq()
                    && Math.abs(pos.y - (zone.center().getY() + 0.5D)) <= 10.0D) {
                return zone;
            }
        }
        return null;
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        ServerLevel level = event.getServer().overworld();
        if (level == null) {
            return;
        }
        long now = level.getGameTime();
        if (now - lastEvalTick < EVAL_INTERVAL_TICKS) {
            return;
        }
        lastEvalTick = now;

        ACTIVE_BLAST_ZONES.entrySet().removeIf(entry -> {
            BlastZone z = entry.getValue();
            if (z.expiryTick() <= now) {
                return true;
            }
            Entity shooter = level.getEntity(z.shooterUuid());
            return shooter == null || !shooter.isAlive();
        });

        List<ActiveSubRegionProgress> activeMissions = ActiveCampaignMissionManager.getAllActiveUncompletedMissions();
        if (activeMissions.isEmpty()) {
            BLOCKED_SECONDS_BY_MOB.clear();
            LAST_DIST_BY_MOB.clear();
            return;
        }

        for (ActiveSubRegionProgress progress : activeMissions) {
            if (progress.targetFaction() != Faction.PILLAGER_CONQUERORS
                    || progress.missionType() == MissionType.TUNDRA_SNIPER_HUNT
                    || progress.subX() < 0
                    || progress.subZ() < 0) {
                continue;
            }
            evaluateMissionDistress(level, progress, now);
        }
    }

    private static void evaluateMissionDistress(
            ServerLevel level,
            ActiveSubRegionProgress progress,
            long now) {

        int subMinX = progress.regionX() * RegionData.REGION_SIZE_BLOCKS
                + progress.subX() * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMinZ = progress.regionZ() * RegionData.REGION_SIZE_BLOCKS
                + progress.subZ() * SubRegionPos.SUBREGION_SIZE_BLOCKS;

        AABB rangeBox = new AABB(
                subMinX - SubRegionPos.SUBREGION_SIZE_BLOCKS, level.getMinBuildHeight(), subMinZ - SubRegionPos.SUBREGION_SIZE_BLOCKS,
                subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS * 2, level.getMaxBuildHeight(), subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS * 2);

        List<AbstractWarfrontPillager> candidates = level.getEntitiesOfClass(
                AbstractWarfrontPillager.class,
                rangeBox,
                mob -> isEligibleMissionCaller(mob));

        RegionData regions = RegionData.get(level);
        RegionData.SiegeCampaign siege = (regions != null) ? regions.getSiege(progress.regionX(), progress.regionZ()) : null;
        UUID participantFactionId = (regions != null && siege != null)
                ? CampaignPresenceTracker.resolveCampaignPlayerFactionId(regions, progress.regionX(), progress.regionZ(), siege)
                : null;
        PlayerFactionData factionData = PlayerFactionData.get(level);

        int eligibleCallerCount = 0;
        List<DistressedCaller> distressed = new ArrayList<>();

        for (AbstractWarfrontPillager mob : candidates) {
            if (findActiveBlastZoneContaining(level, mob.position()) != null) {
                continue;
            }

            DistressDestination dest = resolveDistressDestination(
                    level, progress, mob, participantFactionId, factionData);
            if (dest == null) {
                BLOCKED_SECONDS_BY_MOB.remove(mob.getUUID());
                LAST_DIST_BY_MOB.remove(mob.getUUID());
                continue;
            }

            eligibleCallerCount++;

            BlockPos blockingWallPos = findBlockingWallBlock(level, mob, dest.chestVec(), dest.eyeVec());
            if (blockingWallPos == null) {
                BLOCKED_SECONDS_BY_MOB.remove(mob.getUUID());
                LAST_DIST_BY_MOB.remove(mob.getUUID());
                continue;
            }

            double currentDist = Math.sqrt(mob.position().distanceToSqr(dest.chestVec()));
            Double prevDist = LAST_DIST_BY_MOB.put(mob.getUUID(), currentDist);
            boolean notClosing = (prevDist != null) && ((prevDist - currentDist) < CLOSING_PROGRESS_THRESHOLD);
            boolean reachable = isPhysicallyReachable(level, mob, dest.blockPos(), dest.chestVec());

            if (!reachable || notClosing) {
                BLOCKED_SECONDS_BY_MOB.merge(mob.getUUID(), 1, Integer::sum);
                distressed.add(new DistressedCaller(mob, blockingWallPos));
            } else {
                BLOCKED_SECONDS_BY_MOB.remove(mob.getUUID());
            }
        }

        if (distressed.isEmpty()) {
            return;
        }

        int requiredBlockedSeconds = (eligibleCallerCount <= 2)
                ? SOLO_BLOCKED_SECONDS_THRESHOLD
                : MULTI_BLOCKED_SECONDS_THRESHOLD;
        List<DistressedCaller> readyDistressed = new ArrayList<>();
        for (DistressedCaller dc : distressed) {
            if (BLOCKED_SECONDS_BY_MOB.getOrDefault(dc.mob().getUUID(), 0) >= requiredBlockedSeconds) {
                readyDistressed.add(dc);
            }
        }

        boolean thresholdMet = (eligibleCallerCount <= 2)
                ? !readyDistressed.isEmpty()
                : readyDistressed.size() >= 2;
        if (!thresholdMet) {
            return;
        }

        UUID missionId = progress.missionInstanceId();
        UUID existingWbId = MISSION_WALL_BREAKER.get(missionId);
        PillagerCannoneerEntity existingWb = null;
        if (existingWbId != null) {
            Entity e = level.getEntity(existingWbId);
            if (e instanceof PillagerCannoneerEntity c && c.isAlive() && c.isWallBreaker()) {
                existingWb = c;
            } else {
                MISSION_WALL_BREAKER.remove(missionId);
                MISSION_RESPAWN_COOLDOWN.put(missionId, now + RESPAWN_COOLDOWN_TICKS);
            }
        }

        if (existingWb != null) {
            if (existingWb.getBreachTargetPos() != null
                    || (now - existingWb.getLastShotGameTime()) < POST_SHOT_COOLDOWN_TICKS) {
                return;
            }
        } else if (now < MISSION_RESPAWN_COOLDOWN.getOrDefault(missionId, 0L)) {
            return;
        }

        DistressedCaller chosen = readyDistressed.get(0);
        if (existingWb != null) {
            existingWb.assignBreachTarget(chosen.breachPos());
            Warfront.LOGGER.info(
                    "[WallBreaker] Assigned existing Wall-Breaker in Region ({}, {}) Sub ({}, {}) to breach {} ({} blocked caller(s)).",
                    progress.regionX(), progress.regionZ(), progress.subX(), progress.subZ(),
                    chosen.breachPos().toShortString(), readyDistressed.size());
        } else {
            PillagerCannoneerEntity spawned = spawnWallBreakerForMission(
                    level, progress, chosen.mob(), chosen.breachPos(), now);
            if (spawned == null) {
                return;
            }
            MISSION_WALL_BREAKER.put(missionId, spawned.getUUID());
            spawned.assignBreachTarget(chosen.breachPos());
            Warfront.LOGGER.info(
                    "[WallBreaker] Deployed Wall-Breaker in Region ({}, {}) Sub ({}, {}) targeting {} ({} blocked caller(s)).",
                    progress.regionX(), progress.regionZ(), progress.subX(), progress.subZ(),
                    chosen.breachPos().toShortString(), readyDistressed.size());
        }

        for (AbstractWarfrontPillager mob : candidates) {
            BLOCKED_SECONDS_BY_MOB.remove(mob.getUUID());
            LAST_DIST_BY_MOB.remove(mob.getUUID());
        }
    }

    /**
     * Category 3 filter: strictly excludes Attack Roamers, HQ Patrols, stationary garrisons/turrets,
     * ambient Scouts, Wall-Breakers, and non-hunting ambient patrols.
     */
    private static boolean isEligibleMissionCaller(AbstractWarfrontPillager mob) {
        if (!mob.isAlive()
                || mob instanceof PillagerRapidbowEntity
                || (mob instanceof PillagerCannoneerEntity c && c.isWallBreaker())) {
            return false;
        }
        CompoundTag data = mob.getPersistentData();
        if (data.getBoolean("warfront_garrison") || mob.getTags().contains("warfront_garrison")
                || data.getBoolean("isAttackRoamer") || mob.getTags().contains("warfront_attack_roamer")
                || data.getBoolean("isHQSquadMob") || mob.getTags().contains("warfront_hq_patrol")
                || data.getBoolean("warfront_arctic_sniper") || mob.getTags().contains("warfront_arctic_sniper")) {
            return false;
        }
        if ((data.getBoolean("isScoutMob") || mob instanceof PillagerScoutEntity) && !data.getBoolean("isMissionMob")) {
            return false;
        }
        if (data.getBoolean("isPatrolMob") || mob.getTags().contains("warfront_patrol")) {
            return SubregionPatrolManager.isActiveHuntSquadMob(mob.getUUID());
        }
        return data.getBoolean("isMissionMob")
                || mob.getTags().contains("warfront_mission")
                || SubregionPatrolManager.isActiveHuntSquadMob(mob.getUUID());
    }

    /**
     * Resolves the distress destination for Category 2 (player-homing squads regardless of aggro)
     * or Category 1 (coordinate-goal squads marching to a fixed target coordinate).
     */
    @Nullable
    private static DistressDestination resolveDistressDestination(
            ServerLevel level,
            ActiveSubRegionProgress progress,
            AbstractWarfrontPillager mob,
            @Nullable UUID participantFactionId,
            @Nullable PlayerFactionData factionData) {

        boolean isPlayerHomingMission = progress.missionType() == MissionType.DEFEAT_INVADING_FORCES
                || SubregionPatrolManager.isActiveHuntSquadMob(mob.getUUID());

        ServerPlayer recentAggro = mob.getRecentAggroedPlayer(level, RECENT_AGGRO_MEMORY_TICKS);
        if (recentAggro != null) {
            return new DistressDestination(
                    recentAggro.blockPosition(),
                    recentAggro.position().add(0.0D, 1.0D, 0.0D),
                    recentAggro.getEyePosition());
        }

        if (isPlayerHomingMission) {
            ServerPlayer closest = findClosestParticipatingPlayer(
                    level, progress, mob, participantFactionId, factionData);
            if (closest != null) {
                return new DistressDestination(
                        closest.blockPosition(),
                        closest.position().add(0.0D, 1.0D, 0.0D),
                        closest.getEyePosition());
            }
            return null;
        }

        // Category 1: Coordinate-goal squads (e.g. AdvanceToLocationGoal into blocked sites or perimeters)
        for (WrappedGoal wg : mob.goalSelector.getAvailableGoals()) {
            if (wg.getGoal() instanceof AdvanceToLocationGoal advance) {
                int gx = advance.getTargetX();
                int gz = advance.getTargetZ();
                double horizSq = (gx + 0.5D - mob.getX()) * (gx + 0.5D - mob.getX())
                        + (gz + 0.5D - mob.getZ()) * (gz + 0.5D - mob.getZ());
                if (horizSq <= 16.0D) {
                    return null; // Already inside destination area
                }
                int gy = resolveGoalY(level, progress, advance, gx, gz);
                BlockPos blockPos = new BlockPos(gx, gy, gz);
                return new DistressDestination(
                        blockPos,
                        new Vec3(gx + 0.5D, gy + 1.0D, gz + 0.5D),
                        new Vec3(gx + 0.5D, gy + 1.6D, gz + 0.5D));
            }
        }

        return null;
    }

    private static int resolveGoalY(
            ServerLevel level,
            ActiveSubRegionProgress progress,
            AdvanceToLocationGoal advance,
            int gx, int gz) {
        if (advance.getTargetY() != Integer.MIN_VALUE) {
            return advance.getTargetY();
        }
        BlockPos anchor = progress.missionSiteAnchor();
        if (anchor != null) {
            int dx = gx - anchor.getX();
            int dz = gz - anchor.getZ();
            if (dx * dx + dz * dz <= 256) {
                return anchor.getY();
            }
        }
        int dryY = EnemyEncounterSpawner.findDryLandSurfaceY(level, gx, gz);
        if (dryY != Integer.MIN_VALUE) {
            return dryY;
        }
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, gx, gz);
    }

    @Nullable
    private static ServerPlayer findClosestParticipatingPlayer(
            ServerLevel level,
            ActiveSubRegionProgress progress,
            AbstractWarfrontPillager mob,
            @Nullable UUID participantFactionId,
            @Nullable PlayerFactionData factionData) {
        ServerPlayer closest = null;
        double closestDistSq = Double.MAX_VALUE;
        for (ServerPlayer sp : level.players()) {
            if (!sp.isAlive() || sp.isSpectator()) {
                continue;
            }
            if (!CampaignPresenceTracker.isPlayerIn3x3SubRegionRange(
                    sp, progress.regionX(), progress.regionZ(), progress.subX(), progress.subZ())) {
                int spRX = Math.floorDiv(sp.getBlockX(), RegionData.REGION_SIZE_BLOCKS);
                int spRZ = Math.floorDiv(sp.getBlockZ(), RegionData.REGION_SIZE_BLOCKS);
                if (spRX != progress.regionX() || spRZ != progress.regionZ()) {
                    continue;
                }
            }
            if (participantFactionId != null && factionData != null) {
                PlayerFaction pf = factionData.getFactionByPlayer(sp.getUUID());
                if (pf == null || !participantFactionId.equals(pf.getId())) {
                    continue;
                }
            }
            double distSq = mob.distanceToSqr(sp);
            if (distSq < closestDistSq) {
                closestDistSq = distSq;
                closest = sp;
            }
        }
        return closest;
    }

    @Nullable
    private static BlockPos findBlockingWallBlock(
            ServerLevel level,
            AbstractWarfrontPillager mob,
            Vec3 destChestVec,
            Vec3 destEyeVec) {

        Vec3 chestStart = mob.position().add(0.0D, 1.0D, 0.0D);
        BlockHitResult chestHit = level.clip(new ClipContext(
                chestStart, destChestVec, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mob));
        if (chestHit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = chestHit.getBlockPos();
            if (!CannonBombEntity.isProtectedWallBreakerBlock(level, pos, level.getBlockState(pos), null)) {
                return pos.immutable();
            }
        }

        BlockHitResult eyeHit = level.clip(new ClipContext(
                mob.getEyePosition(), destEyeVec,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mob));
        if (eyeHit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = eyeHit.getBlockPos();
            if (!CannonBombEntity.isProtectedWallBreakerBlock(level, pos, level.getBlockState(pos), null)) {
                return pos.immutable();
            }
        }

        return null;
    }

    private static boolean isPhysicallyReachable(
            ServerLevel level,
            AbstractWarfrontPillager mob,
            BlockPos destBlock,
            Vec3 destChestVec) {

        Path path = mob.getNavigation().createPath(destBlock, 0);
        if (path == null || !path.canReach()) {
            return false;
        }
        Node endNode = path.getEndNode();
        if (endNode == null) {
            return false;
        }

        double dx = (endNode.x + 0.5D) - (destBlock.getX() + 0.5D);
        double dz = (endNode.z + 0.5D) - (destBlock.getZ() + 0.5D);
        int dy = Math.abs(endNode.y - destBlock.getY());
        if (dx * dx + dz * dz > 1.5D * 1.5D || dy > 2) {
            return false;
        }

        Vec3 endPos = new Vec3(endNode.x + 0.5D, endNode.y + 1.0D, endNode.z + 0.5D);
        BlockHitResult finalStep = level.clip(new ClipContext(
                endPos, destChestVec, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mob));
        return finalStep.getType() != HitResult.Type.BLOCK;
    }

    @Nullable
    private static PillagerCannoneerEntity spawnWallBreakerForMission(
            ServerLevel level,
            ActiveSubRegionProgress progress,
            AbstractWarfrontPillager caller,
            BlockPos breachPos,
            long now) {

        PillagerCannoneerEntity wb = ModEntities.PILLAGER_CANNONEER.get().create(level);
        if (wb == null) {
            return null;
        }

        Vec3 away = caller.position().subtract(Vec3.atCenterOf(breachPos));
        double horiz = Math.sqrt(away.x * away.x + away.z * away.z);
        double nx = (horiz > 0.01D) ? (away.x / horiz) : 1.0D;
        double nz = (horiz > 0.01D) ? (away.z / horiz) : 0.0D;

        BlockPos spawnPos = null;
        for (int attempt = 0; attempt < 10; attempt++) {
            double dist = 14.0D + level.getRandom().nextDouble() * 6.0D;
            double lateral = (level.getRandom().nextDouble() - 0.5D) * 8.0D;
            int candX = (int) Math.round(caller.getX() + nx * dist - nz * lateral);
            int candZ = (int) Math.round(caller.getZ() + nz * dist + nx * lateral);
            int candY = EnemyEncounterSpawner.findDryLandSurfaceY(level, candX, candZ);
            if (candY != Integer.MIN_VALUE) {
                spawnPos = new BlockPos(candX, candY, candZ);
                break;
            }
        }
        if (spawnPos == null) {
            int fallbackX = caller.getBlockX();
            int fallbackZ = caller.getBlockZ();
            int fallbackY = EnemyEncounterSpawner.findDryLandSurfaceY(level, fallbackX, fallbackZ);
            if (fallbackY == Integer.MIN_VALUE) {
                fallbackY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, fallbackX, fallbackZ);
            }
            spawnPos = new BlockPos(fallbackX, Math.max(level.getMinBuildHeight() + 1, fallbackY), fallbackZ);
        }

        wb.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                level.getRandom().nextFloat() * 360.0F, 0.0F);
        net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(
                wb, level, level.getCurrentDifficultyAt(spawnPos), MobSpawnType.EVENT, null);

        wb.setWallBreaker(true);
        wb.setPersistenceRequired();
        wb.addTag("warfront_mission");
        wb.addTag("warfront_wall_breaker");
        wb.getPersistentData().putBoolean("isMissionMob", true);
        wb.getPersistentData().putBoolean("preventActiveDespawn", true);
        wb.getPersistentData().putUUID("missionInstanceId", progress.missionInstanceId());
        wb.getPersistentData().putInt("originRegionX", progress.regionX());
        wb.getPersistentData().putInt("originRegionZ", progress.regionZ());
        wb.getPersistentData().putInt("originSubX", progress.subX());
        wb.getPersistentData().putInt("originSubZ", progress.subZ());
        wb.getPersistentData().putInt("faction", Faction.PILLAGER_CONQUERORS.id());
        wb.getPersistentData().putString("targetRoleName", "CANNONEER");
        wb.getPersistentData().putLong("spawnGameTime", now);

        if (!level.addFreshEntity(wb)) {
            return null;
        }

        MissionEntityTracker.registerMissionMob(
                wb, progress.missionInstanceId(),
                progress.regionX(), progress.regionZ(),
                progress.subX(), progress.subZ(),
                Faction.PILLAGER_CONQUERORS);
        progress.trackedEntityUuids().add(wb.getUUID());
        return wb;
    }
}
