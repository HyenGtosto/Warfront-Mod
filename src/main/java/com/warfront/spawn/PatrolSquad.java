package com.warfront.spawn;

import com.warfront.Warfront;
import com.warfront.ai.goal.PatrolNavigationHelper;
import com.warfront.entity.AlliedFactionHelper;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Active patrol squad state within a single 64x64 subregion, owning formation cohesion,
 * outlier-resistant centroid pacing, post-combat rally, waypoint quorum holds, and chase leashes.
 */
public class PatrolSquad {

    public static final int HOLD_GROUND_DURATION_TICKS = 15 * 20;
    public static final long CENTROID_REFRESH_INTERVAL_TICKS = 20L;
    public static final double CENTROID_OUTLIER_MAX_DIST = 24.0D;
    public static final long POST_COMBAT_RALLY_TICKS = 8L * 20L;
    public static final double RALLY_COHESION_RADIUS_BLOCKS = 10.0D;
    public static final double RALLY_COMPLETION_FRACTION = 0.75D;
    public static final double WAYPOINT_QUORUM_RADIUS_BLOCKS = 8.0D;
    public static final double WAYPOINT_QUORUM_FRACTION = 0.65D;

    private final UUID squadId;
    private final int regionX;
    private final int regionZ;
    private final int subX;
    private final int subZ;
    private final Set<UUID> memberUuids = ConcurrentHashMap.newKeySet();
    private final Set<UUID> arrivedMembers = ConcurrentHashMap.newKeySet();

    private BlockPos currentWaypoint;
    private boolean holdingGround = false;
    private int holdTicksRemaining = 0;
    private volatile boolean engagedInCombat = false;
    private volatile boolean cooldownRefunded = false;
    private volatile boolean retired = false;
    private long unloadedSinceGameTime = -1L;
    private long rallyUntilGameTime = 0L;
    private boolean combatWasActiveLastEval = false;
    private volatile double centroidX = Double.NaN;
    private volatile double centroidZ = Double.NaN;
    private volatile double marchDirX = 0.0D;
    private volatile double marchDirZ = 0.0D;
    private long lastCentroidRefreshGameTime = Long.MIN_VALUE;
    private long lastDirectCombatGameTime = 0L;
    private long leashDisengagedUntilGameTime = 0L;
    private boolean wasTargetingLastCheck = false;
    private volatile long bridgeBlacklistUntilGameTime = 0L;
    private long waypointElapsedMarchTicks = 0L;
    private long waypointExpectedTicks = PatrolNavigationHelper.MIN_EXPECTED_MARCH_TICKS;
    private UUID homingPlayerUuid = null;
    private BlockPos occupationHub = null;
    private boolean huntModeActive = false;

    public PatrolSquad(UUID squadId, int regionX, int regionZ, int subX, int subZ, BlockPos initialWaypoint) {
        this.squadId = squadId;
        this.regionX = regionX;
        this.regionZ = regionZ;
        this.subX = subX;
        this.subZ = subZ;
        this.currentWaypoint = initialWaypoint;
    }

    public UUID getSquadId() { return squadId; }
    public int getRegionX() { return regionX; }
    public int getRegionZ() { return regionZ; }
    public int getSubX() { return subX; }
    public int getSubZ() { return subZ; }
    public BlockPos getCurrentWaypoint() { return currentWaypoint; }
    public boolean isHoldingGround() { return holdingGround; }
    public boolean wasEngagedInCombat() { return engagedInCombat; }
    public void markEngaged() { this.engagedInCombat = true; }
    public boolean isRetired() { return retired; }
    public synchronized void markRetired() { this.retired = true; }
    public boolean containsMember(UUID uuid) { return uuid != null && memberUuids.contains(uuid); }
    public Set<UUID> getMemberUuidsView() { return memberUuids; }
    public long getUnloadedSinceGameTime() { return unloadedSinceGameTime; }
    public boolean isRallying(long gameTime) { return rallyUntilGameTime > 0L && gameTime < rallyUntilGameTime; }
    public double getCentroidX() { return centroidX; }
    public double getCentroidZ() { return centroidZ; }
    public double getMarchDirX() { return marchDirX; }
    public double getMarchDirZ() { return marchDirZ; }
    public boolean isBridgeBlacklisted(long gameTime) { return gameTime < bridgeBlacklistUntilGameTime; }

    public synchronized void blacklistBridge(long untilGameTime) {
        this.bridgeBlacklistUntilGameTime = Math.max(this.bridgeBlacklistUntilGameTime, untilGameTime);
    }

    /**
     * Dynamically redirects a non-engaged, non-homing patrol squad toward a mission point of interest
     * (such as the nearest active supply cache to the player).
     */
    public synchronized void redirectToWaypoint(ServerLevel level, BlockPos targetPos) {
        if (retired || homingPlayerUuid != null || targetPos == null || level == null) {
            return;
        }
        List<Mob> living = getLivingMembers(level);
        if (living.isEmpty() || PatrolNavigationHelper.isAnyMemberAggroedOrInCombat(living)) {
            return;
        }
        if (this.currentWaypoint != null && this.currentWaypoint.distSqr(targetPos) <= 36.0D) {
            return;
        }
        BlockPos prev = this.currentWaypoint != null ? this.currentWaypoint : targetPos;
        this.currentWaypoint = targetPos;
        this.holdingGround = false;
        this.holdTicksRemaining = 0;
        this.arrivedMembers.clear();
        this.lastCentroidRefreshGameTime = Long.MIN_VALUE;
        resetWaypointReachTimer(prev);
    }

    /**
     * Binds or refreshes an occupation hub (e.g. Forward Scout Paddock courtyard) so this squad
     * alternates waypoints between the hub and the subregion borders:
     * middle of structure -> border -> middle of structure.
     */
    public synchronized void setOccupationHub(ServerLevel level, BlockPos hubPos) {
        if (hubPos == null) {
            return;
        }
        boolean isNewHub = this.occupationHub == null || this.occupationHub.distSqr(hubPos) > 16.0D;
        this.occupationHub = hubPos.immutable();
        if (isNewHub) {
            redirectToWaypoint(level, this.occupationHub);
        }
    }

    public synchronized void clearOccupationHub() {
        this.occupationHub = null;
    }

    public synchronized boolean isHuntModeActive() {
        return this.huntModeActive;
    }

    public synchronized void clearHuntMode() {
        this.huntModeActive = false;
    }

    /**
     * Directs a non-aggroed squad toward an attacking player's position during Eliminate Hostiles.
     * Aggro/combat resets the march/stuck timer; while unaggroed, the stuck despawn timer keeps ticking.
     */
    public synchronized void updatePlayerHuntWaypoint(ServerLevel level, BlockPos playerPos) {
        if (retired || homingPlayerUuid != null || playerPos == null || level == null) {
            return;
        }
        List<Mob> living = getLivingMembers(level);
        if (living.isEmpty()) {
            return;
        }
        if (PatrolNavigationHelper.isAnyMemberAggroedOrInCombat(living)) {
            this.huntModeActive = false;
            this.waypointElapsedMarchTicks = 0L;
            return;
        }

        BlockPos safeTarget = PatrolNavigationHelper.resolveSafeWalkTarget(
                level, playerPos.getX(), playerPos.getZ(), playerPos.getY(), 5, null);
        BlockPos target = (safeTarget != null) ? safeTarget.immutable() : playerPos.immutable();

        this.holdingGround = false;
        this.holdTicksRemaining = 0;
        this.arrivedMembers.clear();

        if (!this.huntModeActive) {
            BlockPos fromPos = (!Double.isNaN(this.centroidX) && !Double.isNaN(this.centroidZ))
                    ? new BlockPos((int) Math.round(this.centroidX), living.get(0).getBlockY(), (int) Math.round(this.centroidZ))
                    : living.get(0).blockPosition();
            this.huntModeActive = true;
            this.currentWaypoint = target;
            this.lastCentroidRefreshGameTime = Long.MIN_VALUE;
            resetWaypointReachTimer(fromPos);
        } else if (this.currentWaypoint == null || this.currentWaypoint.distSqr(target) >= 4.0D) {
            this.currentWaypoint = target;
            this.lastCentroidRefreshGameTime = Long.MIN_VALUE;
        }
    }

    public synchronized void resetWaypointReachTimer(BlockPos fromPos) {
        this.waypointElapsedMarchTicks = 0L;
        this.waypointExpectedTicks = PatrolNavigationHelper.computeExpectedMarchTicks(fromPos, currentWaypoint);
    }

    public synchronized boolean tickStuckReachTimer(ServerLevel level, long gameTime) {
        if (retired || currentWaypoint == null || holdingGround || homingPlayerUuid != null) {
            return false;
        }
        if (rallyUntilGameTime > 0L && gameTime < rallyUntilGameTime) {
            return false;
        }
        List<Mob> living = getLivingMembers(level);
        if (living.isEmpty()) {
            return false;
        }
        if (PatrolNavigationHelper.isAnyMemberAggroedOrInCombat(living)) {
            this.waypointElapsedMarchTicks = 0L;
            return false;
        }
        this.waypointElapsedMarchTicks += SubregionPatrolManager.EVAL_INTERVAL_TICKS;
        if (this.waypointElapsedMarchTicks < this.waypointExpectedTicks + PatrolNavigationHelper.STUCK_REACH_GRACE_TICKS) {
            return false;
        }
        if (PatrolNavigationHelper.hasPlayerNearAnyMember(level, living)) {
            return false;
        }
        return true;
    }

    public synchronized void discardMembers(ServerLevel level) {
        for (Mob mob : getLivingMembers(level)) {
            mob.discard();
        }
        memberUuids.clear();
        arrivedMembers.clear();
    }

    public synchronized boolean claimCooldownRefund() {
        if (cooldownRefunded) {
            return false;
        }
        cooldownRefunded = true;
        return true;
    }

    public synchronized void onMemberLoaded() {
        this.unloadedSinceGameTime = -1L;
    }

    public synchronized boolean onMemberPermanentlyRemoved(UUID uuid, boolean killed) {
        if (uuid == null) {
            return memberUuids.isEmpty();
        }
        memberUuids.remove(uuid);
        arrivedMembers.remove(uuid);
        if (killed) {
            engagedInCombat = true;
        }
        return memberUuids.isEmpty();
    }

    public double getHomeCenterX() {
        return regionX * RegionData.REGION_SIZE_BLOCKS + subX * PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS + (PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS * 0.5D);
    }

    public double getHomeCenterZ() {
        return regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS + (PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS * 0.5D);
    }

    public double getActiveChaseLeashBlocks() {
        return homingPlayerUuid != null ? ManagedSquadLifecycle.HOMING_BORDER_SOFT_LEASH_BLOCKS : ManagedSquadLifecycle.BORDER_SOFT_LEASH_BLOCKS;
    }

    public double getHardChaseLeashBlocks() {
        return homingPlayerUuid != null ? ManagedSquadLifecycle.HOMING_BORDER_HARD_LEASH_BLOCKS : ManagedSquadLifecycle.BORDER_HARD_LEASH_BLOCKS;
    }

    public boolean isWithinChaseLeash(LivingEntity target) {
        return isWithinSubregionBorder(target, getActiveChaseLeashBlocks());
    }

    public boolean isWithinHardChaseLeash(LivingEntity target) {
        return isWithinSubregionBorder(target, getHardChaseLeashBlocks());
    }

    private boolean isWithinSubregionBorder(LivingEntity target, double borderMargin) {
        if (target == null) return true;
        double subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS;
        double subMaxX = subMinX + PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS;
        double subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS;
        double subMaxZ = subMinZ + PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS;
        return ManagedSquadLifecycle.isWithinBoxLeash(target.getX(), target.getZ(), subMinX, subMaxX, subMinZ, subMaxZ, borderMargin);
    }

    public boolean shouldSuppressTargetAcquisition(Level level, LivingEntity mob, LivingEntity newTarget) {
        if (level == null || newTarget == null) return false;
        if (!isWithinHardChaseLeash(newTarget)) {
            return true;
        }
        boolean directlyHurtMob = mob instanceof Mob m
                && m.getLastHurtByMob() == newTarget
                && m.getLastHurtByMobTimestamp() > 0
                && (m.tickCount - m.getLastHurtByMobTimestamp()) <= 40;
        if (directlyHurtMob) {
            return false;
        }
        if (level.getGameTime() < this.leashDisengagedUntilGameTime) {
            return true;
        }
        return !isWithinChaseLeash(newTarget);
    }

    public synchronized void addMember(UUID uuid) {
        memberUuids.add(uuid);
        SubregionPatrolManager.registerMobSquad(uuid, this);
    }

    public synchronized void removeMember(UUID uuid) {
        memberUuids.remove(uuid);
        arrivedMembers.remove(uuid);
        SubregionPatrolManager.unregisterMobSquad(uuid, this);
    }

    public synchronized boolean evaluateLifecycle(ServerLevel level, long gameTime) {
        if (retired) {
            return true;
        }
        int loadedLiving = 0;

        for (UUID id : new ArrayList<>(memberUuids)) {
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob) {
                Entity.RemovalReason removalReason = mob.getRemovalReason();
                if (!mob.isAlive() || removalReason == Entity.RemovalReason.KILLED) {
                    memberUuids.remove(id);
                    arrivedMembers.remove(id);
                    SubregionPatrolManager.unregisterMobSquad(id, this);
                    engagedInCombat = true;
                } else if (mob.isRemoved() && (removalReason == null || removalReason.shouldDestroy())) {
                    memberUuids.remove(id);
                    arrivedMembers.remove(id);
                    SubregionPatrolManager.unregisterMobSquad(id, this);
                } else {
                    loadedLiving++;
                    if (mob.getTarget() != null || mob.getLastHurtByMob() != null) {
                        this.engagedInCombat = true;
                    }
                }
            } else if (e != null) {
                memberUuids.remove(id);
                arrivedMembers.remove(id);
                SubregionPatrolManager.unregisterMobSquad(id, this);
            }
        }

        if (memberUuids.isEmpty()) {
            this.retired = true;
            return true;
        }

        if (loadedLiving > 0) {
            this.unloadedSinceGameTime = -1L;
            return false;
        }

        if (this.unloadedSinceGameTime < 0L) {
            this.unloadedSinceGameTime = gameTime;
        }
        if (ManagedSquadLifecycle.isUnloadExpired(this.unloadedSinceGameTime, gameTime)) {
            this.retired = true;
            return true;
        }
        return false;
    }

    public synchronized int countLiving(ServerLevel level) {
        if (retired) {
            return 0;
        }
        for (UUID id : new ArrayList<>(memberUuids)) {
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob) {
                Entity.RemovalReason removalReason = mob.getRemovalReason();
                if (!mob.isAlive() || removalReason == Entity.RemovalReason.KILLED) {
                    memberUuids.remove(id);
                    arrivedMembers.remove(id);
                    SubregionPatrolManager.unregisterMobSquad(id, this);
                    this.engagedInCombat = true;
                } else if (mob.isRemoved() && (removalReason == null || removalReason.shouldDestroy())) {
                    memberUuids.remove(id);
                    arrivedMembers.remove(id);
                    SubregionPatrolManager.unregisterMobSquad(id, this);
                }
            }
        }
        return memberUuids.size();
    }

    public synchronized void refreshCohesionState(ServerLevel level, long gameTime) {
        if (retired) return;
        if (gameTime - lastCentroidRefreshGameTime < CENTROID_REFRESH_INTERVAL_TICKS && !Double.isNaN(centroidX)) {
            return;
        }
        List<Mob> living = getLivingMembers(level);
        boolean anyActiveCombat = false;
        for (Mob mob : living) {
            if ((mob.getTarget() != null && mob.getTarget().isAlive() && !shouldSuppressTargetAcquisition(level, mob, mob.getTarget()))
                    || (mob.getLastHurtByMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtByMobTimestamp()) <= 40)) {
                anyActiveCombat = true;
                this.engagedInCombat = true;
            }
        }

        if (combatWasActiveLastEval && !anyActiveCombat && living.size() >= 2 && homingPlayerUuid == null) {
            this.rallyUntilGameTime = gameTime + POST_COMBAT_RALLY_TICKS;
            this.holdingGround = false;
            this.holdTicksRemaining = 0;
            this.arrivedMembers.clear();
        }
        combatWasActiveLastEval = anyActiveCombat;

        if (living.isEmpty()) {
            this.centroidX = Double.NaN;
            this.centroidZ = Double.NaN;
            this.marchDirX = 0.0D;
            this.marchDirZ = 0.0D;
            this.lastCentroidRefreshGameTime = gameTime;
            return;
        }

        if (living.size() == 1) {
            this.centroidX = living.get(0).getX();
            this.centroidZ = living.get(0).getZ();
        } else {
            int n = living.size();
            double[] xs = new double[n];
            double[] zs = new double[n];
            for (int i = 0; i < n; i++) {
                xs[i] = living.get(i).getX();
                zs[i] = living.get(i).getZ();
            }
            Arrays.sort(xs);
            Arrays.sort(zs);
            double medX = xs[n / 2];
            double medZ = zs[n / 2];

            double maxOutlierDistSq = CENTROID_OUTLIER_MAX_DIST * CENTROID_OUTLIER_MAX_DIST;
            double sumX = 0.0D;
            double sumZ = 0.0D;
            int inliers = 0;
            for (Mob mob : living) {
                double dx = mob.getX() - medX;
                double dz = mob.getZ() - medZ;
                if (dx * dx + dz * dz <= maxOutlierDistSq) {
                    sumX += mob.getX();
                    sumZ += mob.getZ();
                    inliers++;
                }
            }
            if (inliers > 0) {
                this.centroidX = sumX / inliers;
                this.centroidZ = sumZ / inliers;
            } else {
                this.centroidX = medX;
                this.centroidZ = medZ;
            }
        }

        if (rallyUntilGameTime > 0L) {
            if (gameTime >= rallyUntilGameTime || living.size() <= 1) {
                rallyUntilGameTime = 0L;
            } else {
                double rallyRadSq = RALLY_COHESION_RADIUS_BLOCKS * RALLY_COHESION_RADIUS_BLOCKS;
                int within = 0;
                for (Mob mob : living) {
                    double dx = mob.getX() - centroidX;
                    double dz = mob.getZ() - centroidZ;
                    if (dx * dx + dz * dz <= rallyRadSq) {
                        within++;
                    }
                }
                int required = (int) Math.ceil(living.size() * RALLY_COMPLETION_FRACTION);
                if (within >= required) {
                    rallyUntilGameTime = 0L;
                }
            }
        }

        if (currentWaypoint != null && !Double.isNaN(centroidX)) {
            double dx = (currentWaypoint.getX() + 0.5D) - centroidX;
            double dz = (currentWaypoint.getZ() + 0.5D) - centroidZ;
            double len = Math.hypot(dx, dz);
            if (len > 1.0D) {
                this.marchDirX = dx / len;
                this.marchDirZ = dz / len;
            } else {
                this.marchDirX = 0.0D;
                this.marchDirZ = 0.0D;
            }
        } else {
            this.marchDirX = 0.0D;
            this.marchDirZ = 0.0D;
        }
        this.lastCentroidRefreshGameTime = gameTime;
    }

    public List<Mob> getLivingMembers(Level level) {
        List<Mob> living = new ArrayList<>();
        for (UUID id : memberUuids) {
            Entity e = level instanceof ServerLevel sl ? sl.getEntity(id) : null;
            if (e instanceof Mob mob && mob.isAlive()) {
                living.add(mob);
            }
        }
        return living;
    }

    public void enableHoming(UUID playerUuid) {
        this.homingPlayerUuid = playerUuid;
        this.holdingGround = false;
        this.holdTicksRemaining = 0;
        this.arrivedMembers.clear();
        this.rallyUntilGameTime = 0L;
        this.leashDisengagedUntilGameTime = 0L;
    }

    public boolean isHoming() {
        return homingPlayerUuid != null;
    }

    public UUID getHomingPlayerUuid() {
        return homingPlayerUuid;
    }

    public synchronized void notifyArrival(Level level, Mob arrivingMob) {
        if (holdingGround || homingPlayerUuid != null || arrivingMob == null || !arrivingMob.isAlive() || currentWaypoint == null) {
            return;
        }
        UUID mobId = arrivingMob.getUUID();
        if (!memberUuids.contains(mobId)) {
            return;
        }
        double dx = arrivingMob.getX() - (currentWaypoint.getX() + 0.5D);
        double dz = arrivingMob.getZ() - (currentWaypoint.getZ() + 0.5D);
        if ((dx * dx + dz * dz) > (WAYPOINT_QUORUM_RADIUS_BLOCKS * WAYPOINT_QUORUM_RADIUS_BLOCKS)) {
            return;
        }

        arrivedMembers.add(mobId);

        int livingCount = level instanceof ServerLevel sl ? countLiving(sl) : memberUuids.size();
        arrivedMembers.removeIf(id -> !memberUuids.contains(id));

        if (livingCount <= 0) {
            return;
        }
        int required = livingCount == 1
                ? 1
                : Math.max(2, (int) Math.ceil(livingCount * WAYPOINT_QUORUM_FRACTION));

        if (arrivedMembers.size() >= required) {
            if (this.huntModeActive) {
                this.huntModeActive = false;
                this.arrivedMembers.clear();
                this.waypointElapsedMarchTicks = 0L;
            } else {
                holdingGround = true;
                holdTicksRemaining = HOLD_GROUND_DURATION_TICKS;
                arrivedMembers.clear();
            }
        }
    }

    public synchronized void tickHoldTimer(ServerLevel level) {
        if (homingPlayerUuid != null) {
            Entity e = level.getEntity(homingPlayerUuid);
            if (e instanceof Player p && p.isAlive()) {
                this.currentWaypoint = p.blockPosition();
                alertSquadToTarget(level, p);
                return;
            } else {
                this.homingPlayerUuid = null;
            }
        }
        if (holdingGround) {
            holdTicksRemaining -= SubregionPatrolManager.EVAL_INTERVAL_TICKS;
            if (holdTicksRemaining <= 0) {
                holdingGround = false;
                holdTicksRemaining = 0;
                arrivedMembers.clear();
                lastCentroidRefreshGameTime = Long.MIN_VALUE;
                BlockPos prevWaypoint = currentWaypoint;
                BlockPos nextWaypoint = null;
                if (this.occupationHub != null) {
                    boolean atHub = prevWaypoint != null && prevWaypoint.distSqr(this.occupationHub) <= 64.0D;
                    if (atHub) {
                        nextWaypoint = PatrolNavigationHelper.pickNextBorderWaypoint(level, regionX, regionZ, subX, subZ, prevWaypoint);
                    } else {
                        nextWaypoint = this.occupationHub;
                    }
                } else {
                    nextWaypoint = PatrolNavigationHelper.pickNextBorderWaypoint(level, regionX, regionZ, subX, subZ, currentWaypoint);
                }
                if (nextWaypoint != null && !nextWaypoint.equals(currentWaypoint)) {
                    currentWaypoint = nextWaypoint;
                    resetWaypointReachTimer(prevWaypoint);
                    Warfront.LOGGER.info("[PATROL] Squad {} hold complete. Reselected next waypoint: {}", squadId, currentWaypoint);
                } else {
                    int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS;
                    int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS;
                    int currX = currentWaypoint != null ? currentWaypoint.getX() : subMinX + 32;
                    int currZ = currentWaypoint != null ? currentWaypoint.getZ() : subMinZ + 32;
                    int px = subMinX + Math.floorMod(currX - subMinX + 32, PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS);
                    int pz = subMinZ + Math.floorMod(currZ - subMinZ + 32, PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS);
                    int py = EnemyEncounterSpawner.findDryLandSurfaceY(level, px, pz);
                    if (py != Integer.MIN_VALUE) {
                        currentWaypoint = new BlockPos(px, py, pz);
                        resetWaypointReachTimer(prevWaypoint);
                        Warfront.LOGGER.info("[PATROL] Squad {} hold complete. Perturbed waypoint across subregion to: {}", squadId, currentWaypoint);
                    }
                }
            }
        }
    }

    public LivingEntity getSquadTarget(Level level) {
        for (Mob mob : getLivingMembers(level)) {
            LivingEntity target = mob.getTarget();
            if (target != null && target.isAlive() && !AlliedFactionHelper.isAllied(mob, target)) {
                return target;
            }
        }
        return null;
    }

    public void alertSquadToTarget(Level level, LivingEntity target) {
        if (target == null || !target.isAlive()) return;
        for (Mob mob : getLivingMembers(level)) {
            if (AlliedFactionHelper.isAllied(mob, target)) continue;
            if (shouldSuppressTargetAcquisition(level, mob, target)) continue;
            this.engagedInCombat = true;
            if (mob.getTarget() == null || !mob.getTarget().isAlive()) {
                mob.setTarget(target);
            }
        }
    }

    public synchronized void enforceChaseLeash(ServerLevel level, long gameTime) {
        List<Mob> living = getLivingMembers(level);
        if (living.isEmpty()) {
            this.wasTargetingLastCheck = false;
            return;
        }

        LivingEntity activeTarget = null;
        for (Mob mob : living) {
            if ((mob.getLastHurtByMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtByMobTimestamp()) <= SubregionPatrolManager.EVAL_INTERVAL_TICKS)
                    || (mob.getLastHurtMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtMobTimestamp()) <= SubregionPatrolManager.EVAL_INTERVAL_TICKS)) {
                this.lastDirectCombatGameTime = gameTime;
            }
            if (activeTarget == null) {
                LivingEntity t = mob.getTarget();
                if (t != null && t.isAlive() && !AlliedFactionHelper.isAllied(mob, t)) {
                    activeTarget = t;
                }
            }
        }

        if (activeTarget == null && this.homingPlayerUuid != null) {
            Entity homingEntity = level.getEntity(this.homingPlayerUuid);
            if (homingEntity instanceof Player p && p.isAlive()) {
                activeTarget = p;
            }
        }

        if (activeTarget == null) {
            this.wasTargetingLastCheck = false;
            return;
        }

        if (!this.wasTargetingLastCheck) {
            this.wasTargetingLastCheck = true;
            this.lastDirectCombatGameTime = Math.max(this.lastDirectCombatGameTime, gameTime);
        }

        if (!isWithinHardChaseLeash(activeTarget)
                || (!isWithinChaseLeash(activeTarget)
                    && (gameTime - this.lastDirectCombatGameTime >= ManagedSquadLifecycle.LEASH_NO_COMBAT_DISENGAGE_TICKS))) {
            this.homingPlayerUuid = null;
            this.holdingGround = false;
            this.holdTicksRemaining = 0;
            this.arrivedMembers.clear();
            this.rallyUntilGameTime = gameTime + POST_COMBAT_RALLY_TICKS;
            this.combatWasActiveLastEval = false;
            this.lastCentroidRefreshGameTime = Long.MIN_VALUE;
            this.leashDisengagedUntilGameTime = gameTime + ManagedSquadLifecycle.LEASH_RETURN_COOLDOWN_TICKS;
            this.wasTargetingLastCheck = false;

            int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS;
            int subMaxX = subMinX + PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS - 1;
            int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS;
            int subMaxZ = subMinZ + PatrolNavigationHelper.SUBREGION_SIZE_BLOCKS - 1;
            if (this.currentWaypoint == null
                    || this.currentWaypoint.getX() < subMinX || this.currentWaypoint.getX() > subMaxX
                    || this.currentWaypoint.getZ() < subMinZ || this.currentWaypoint.getZ() > subMaxZ) {
                BlockPos homeWaypoint = PatrolNavigationHelper.pickRandomBorderPoint(level, regionX, regionZ, subX, subZ);
                if (homeWaypoint != null) {
                    this.currentWaypoint = homeWaypoint;
                }
            }

            for (Mob mob : living) {
                mob.setTarget(null);
                mob.setLastHurtByMob(null);
                mob.setAggressive(false);
                mob.getNavigation().stop();
            }

            Warfront.LOGGER.debug("[PATROL] Squad {} exceeded {}m border leash; disengaging.",
                    squadId, (int) getActiveChaseLeashBlocks());
        }
    }

    public void syncSquadTarget(Level level) {
        List<Mob> living = getLivingMembers(level);
        LivingEntity target = null;
        for (Mob mob : living) {
            LivingEntity t = mob.getTarget();
            if (t != null && t.isAlive()
                    && !AlliedFactionHelper.isAllied(mob, t)
                    && !shouldSuppressTargetAcquisition(level, mob, t)) {
                target = t;
                break;
            }
        }
        if (target != null) {
            this.engagedInCombat = true;
            for (Mob mob : living) {
                if (AlliedFactionHelper.isAllied(mob, target)) continue;
                if (shouldSuppressTargetAcquisition(level, mob, target)) continue;
                if (mob.getTarget() == null || !mob.getTarget().isAlive()) {
                    mob.setTarget(target);
                }
            }
        }
    }
}
