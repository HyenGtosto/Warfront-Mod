package com.warfront.region.base.hq;

import com.warfront.Warfront;
import com.warfront.ai.goal.PatrolNavigationHelper;
import com.warfront.entity.AlliedFactionHelper;
import com.warfront.region.base.HQLayoutGeometry;
import com.warfront.spawn.ManagedSquadLifecycle;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Active Headquarters perimeter &amp; courtyard-detour squad state, including leader-tracked
 * portcullis opening/closing coordination and unified border-relative chase leashes.
 */
public class HQSquad {

    public enum PatrolMode {
        PERIMETER,
        COURTYARD_DETOUR
    }

    public enum WaypointRole {
        PERIMETER_GROUND,
        GATE_ACCESS_GROUND,
        GATE_ACCESS_ELEVATED,
        GATE_OPEN_ENTRY,
        GATE_CLOSE_ENTRY,
        COURTYARD,
        GATE_OPEN_EXIT,
        GATE_CLOSE_EXIT
    }

    public record RouteWaypoint(BlockPos pos, WaypointRole role) {}

    private final UUID squadId;
    private final BlockPos hqAnchor;
    final boolean clockwise;
    private final double borderMinX, borderMaxX, borderMinZ, borderMaxZ;
    private final Set<UUID> memberUuids = ConcurrentHashMap.newKeySet();
    UUID leaderUuid;

    private PatrolMode mode = PatrolMode.PERIMETER;
    private List<RouteWaypoint> currentRoute = new ArrayList<>();
    private int routeIndex = 0;
    private RouteWaypoint currentWaypoint = null;
    private LivingEntity sharedTarget = null;
    private int arrivalCooldown = 0;
    private int cliffStallTicks = 0;
    private long waypointElapsedMarchTicks = 0L;
    private long waypointExpectedTicks = PatrolNavigationHelper.MIN_EXPECTED_MARCH_TICKS;

    private boolean detourEnteredFromNorth = false;
    private HQGatePortcullisController.GateId pendingCloseGate = null;
    private boolean pendingCloseWaitInside = true;

    private volatile boolean retired = false;
    private long unloadedSinceGameTime = -1L;
    private long lastDirectCombatGameTime = 0L;
    private long leashDisengagedUntilGameTime = 0L;
    private boolean wasTargetingLastCheck = false;
    private HQGatePortcullisController controllerRef;

    public HQSquad(UUID squadId, BlockPos hqAnchor, boolean clockwise) {
        this.squadId = squadId;
        this.hqAnchor = hqAnchor;
        this.clockwise = clockwise;
        boolean isEastWest = HQLayoutGeometry.isEastWest(hqAnchor);
        double halfX = isEastWest ? 26.0D : 46.0D;
        double halfZ = isEastWest ? 46.0D : 26.0D;
        this.borderMinX = hqAnchor.getX() - halfX;
        this.borderMaxX = hqAnchor.getX() + halfX;
        this.borderMinZ = hqAnchor.getZ() - halfZ;
        this.borderMaxZ = hqAnchor.getZ() + halfZ;
    }

    public UUID getSquadId() { return squadId; }
    public BlockPos getHqAnchor() { return hqAnchor; }
    public boolean isRetired() { return retired; }
    public synchronized void markRetired() { this.retired = true; }
    public long getUnloadedSinceGameTime() { return unloadedSinceGameTime; }
    public boolean hasMembers() { return !memberUuids.isEmpty(); }
    public synchronized void onMemberLoaded() { this.unloadedSinceGameTime = -1L; }
    public boolean containsMember(UUID uuid) { return uuid != null && memberUuids.contains(uuid); }
    public boolean isLeader(Mob mob) { return leaderUuid != null && leaderUuid.equals(mob.getUUID()); }
    public BlockPos getCurrentWaypoint() { return currentWaypoint != null ? currentWaypoint.pos() : null; }
    public WaypointRole getCurrentWaypointRole() { return currentWaypoint != null ? currentWaypoint.role() : WaypointRole.PERIMETER_GROUND; }
    public PatrolMode getMode() { return mode; }
    public void clearTarget() { this.sharedTarget = null; }
    public void setControllerRef(HQGatePortcullisController controller) { this.controllerRef = controller; }

    public synchronized void addMember(UUID uuid) {
        memberUuids.add(uuid);
        HQSquadPatrolManager.registerMobSquad(uuid, this);
    }

    public synchronized void removeMember(UUID uuid) {
        memberUuids.remove(uuid);
        HQSquadPatrolManager.unregisterMobSquad(uuid, this);
    }

    public synchronized boolean onMemberPermanentlyRemoved(UUID uuid) {
        if (uuid != null) {
            memberUuids.remove(uuid);
            HQSquadPatrolManager.unregisterMobSquad(uuid, this);
        }
        return memberUuids.isEmpty();
    }

    public AABB getExteriorExclusionBox() {
        return new AABB(borderMinX - 1.0D, -64.0D, borderMinZ - 1.0D,
                borderMaxX + 1.0D, 320.0D, borderMaxZ + 1.0D);
    }

    public synchronized void skipUnreachablePerimeterWaypoint(ServerLevel level) {
        if (mode == PatrolMode.PERIMETER && !currentRoute.isEmpty()) {
            BlockPos prev = getCurrentWaypoint();
            routeIndex = (routeIndex + 1) % currentRoute.size();
            currentWaypoint = currentRoute.get(routeIndex);
            arrivalCooldown = 15;
            resetWaypointReachTimer(prev);
        }
    }

    private void resetWaypointReachTimer(BlockPos fromPos) {
        this.waypointElapsedMarchTicks = 0L;
        BlockPos dest = getCurrentWaypoint();
        this.waypointExpectedTicks = PatrolNavigationHelper.computeExpectedMarchTicks(fromPos, dest);
    }

    public synchronized boolean tickStuckReachTimer(ServerLevel level) {
        if (retired || currentWaypoint == null) {
            return false;
        }
        List<Mob> living = getLivingMembers(level);
        if (living.isEmpty() || arrivalCooldown > 0) {
            return false;
        }
        if ((sharedTarget != null && sharedTarget.isAlive())
                || PatrolNavigationHelper.isAnyMemberAggroedOrInCombat(living)) {
            return false;
        }
        this.waypointElapsedMarchTicks += 20L;
        if (this.waypointElapsedMarchTicks < this.waypointExpectedTicks + PatrolNavigationHelper.STUCK_REACH_GRACE_TICKS) {
            return false;
        }
        if (PatrolNavigationHelper.hasPlayerNearAnyMember(level, living)) {
            return false;
        }
        return true;
    }

    public boolean isWithinSoftLeash(LivingEntity target) {
        if (target == null) return true;
        return ManagedSquadLifecycle.isWithinBoxLeash(
                target.getX(), target.getZ(),
                borderMinX, borderMaxX, borderMinZ, borderMaxZ,
                ManagedSquadLifecycle.BORDER_SOFT_LEASH_BLOCKS);
    }

    public boolean isWithinHardLeash(LivingEntity target) {
        if (target == null) return true;
        return ManagedSquadLifecycle.isWithinBoxLeash(
                target.getX(), target.getZ(),
                borderMinX, borderMaxX, borderMinZ, borderMaxZ,
                ManagedSquadLifecycle.BORDER_HARD_LEASH_BLOCKS);
    }

    public boolean shouldSuppressTargetAcquisition(Level level, LivingEntity mob, LivingEntity newTarget) {
        if (level == null || newTarget == null) return false;
        if (!isWithinHardLeash(newTarget)) {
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
        return !isWithinSoftLeash(newTarget);
    }

    public LivingEntity getSquadTarget(Level level) {
        if (sharedTarget != null && !sharedTarget.isAlive()) {
            sharedTarget = null;
        }
        if (sharedTarget != null) {
            return sharedTarget;
        }
        if (level instanceof ServerLevel sl) {
            for (UUID id : memberUuids) {
                Entity e = sl.getEntity(id);
                if (e instanceof Mob m) {
                    LivingEntity t = m.getTarget();
                    if (t != null && t.isAlive() && !AlliedFactionHelper.isAllied(m, t)
                            && !shouldSuppressTargetAcquisition(sl, m, t)) {
                        sharedTarget = t;
                        return t;
                    }
                }
            }
        }
        return null;
    }

    public void alertSquadToTarget(Level level, LivingEntity target) {
        if (target == null || !target.isAlive()) return;
        this.sharedTarget = target;
        if (level instanceof ServerLevel serverLevel) {
            for (UUID id : memberUuids) {
                Entity e = serverLevel.getEntity(id);
                if (e instanceof Mob mob && mob.isAlive() && (mob.getTarget() == null || !mob.getTarget().isAlive())) {
                    if (!AlliedFactionHelper.isAllied(mob, target)
                            && !shouldSuppressTargetAcquisition(serverLevel, mob, target)) {
                        mob.setTarget(target);
                    }
                }
            }
        }
    }

    public synchronized void enforceChaseLeash(ServerLevel level, long gameTime) {
        List<Mob> living = getLivingMembers(level);
        if (living.isEmpty()) {
            this.wasTargetingLastCheck = false;
            return;
        }

        LivingEntity activeTarget = getSquadTarget(level);
        for (Mob mob : living) {
            if ((mob.getLastHurtByMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtByMobTimestamp()) <= 20)
                    || (mob.getLastHurtMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtMobTimestamp()) <= 20)) {
                this.lastDirectCombatGameTime = gameTime;
            }
            if (activeTarget == null) {
                LivingEntity t = mob.getTarget();
                if (t != null && t.isAlive() && !AlliedFactionHelper.isAllied(mob, t)) {
                    activeTarget = t;
                }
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

        if (!isWithinHardLeash(activeTarget)
                || (!isWithinSoftLeash(activeTarget)
                    && (gameTime - this.lastDirectCombatGameTime >= ManagedSquadLifecycle.LEASH_NO_COMBAT_DISENGAGE_TICKS))) {
            this.sharedTarget = null;
            this.leashDisengagedUntilGameTime = gameTime + ManagedSquadLifecycle.LEASH_RETURN_COOLDOWN_TICKS;
            this.wasTargetingLastCheck = false;
            for (Mob mob : living) {
                mob.setTarget(null);
                mob.setLastHurtByMob(null);
                mob.setAggressive(false);
                mob.getNavigation().stop();
            }
            Warfront.LOGGER.debug("[HQ SQUAD] Squad {} exceeded border leash; disengaging.", squadId);
        }
    }

    private List<Mob> getLivingMembers(ServerLevel level) {
        List<Mob> list = new ArrayList<>();
        for (UUID id : memberUuids) {
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob && mob.isAlive()) {
                list.add(mob);
            }
        }
        return list;
    }

    public boolean isNearGate(BlockPos pos) {
        if (pos == null) return false;
        HQGatePortcullisController controller = controllerRef;
        if (controller == null) return false;

        HQGatePortcullisController.GateState n = controller.getGate(HQGatePortcullisController.GateId.NORTH);
        if (n != null && HQSquadPatrolManager.horizontalDistSq(pos, n.getCenterPos()) <= 64.0D) return true;

        HQGatePortcullisController.GateState s = controller.getGate(HQGatePortcullisController.GateId.SOUTH);
        return s != null && HQSquadPatrolManager.horizontalDistSq(pos, s.getCenterPos()) <= 64.0D;
    }

    public void initRoute(ServerLevel level) {
        initRoute(level, null);
    }

    public void initRoute(ServerLevel level, BlockPos nearPos) {
        this.mode = PatrolMode.PERIMETER;
        this.currentRoute = HQSquadPatrolManager.buildPerimeterRoute(level, hqAnchor, clockwise);
        this.routeIndex = (nearPos != null && !currentRoute.isEmpty())
                ? HQSquadPatrolManager.findNearestWaypointIndex(currentRoute, nearPos)
                : 0;
        this.pendingCloseGate = null;
        this.cliffStallTicks = 0;
        if (!currentRoute.isEmpty()) {
            this.currentWaypoint = currentRoute.get(routeIndex);
            resetWaypointReachTimer(nearPos != null ? nearPos : hqAnchor);
        }
    }

    public void tickLeader(Mob leaderMob) {
        if (currentWaypoint == null || currentRoute.isEmpty()) return;

        ServerLevel level = (ServerLevel) leaderMob.level();
        evaluatePendingGateClosure(level, leaderMob);
        refreshActiveGateKeepOpen(level, leaderMob);

        if (arrivalCooldown > 0) {
            arrivalCooldown--;
            return;
        }

        BlockPos wp = currentWaypoint.pos();
        double dx = leaderMob.getX() - (wp.getX() + 0.5D);
        double dy = leaderMob.getY() - wp.getY();
        double dz = leaderMob.getZ() - (wp.getZ() + 0.5D);
        double distSq2D = dx * dx + dz * dz;

        WaypointRole activeRole = currentWaypoint.role();
        double arriveSqLimit = (activeRole == WaypointRole.GATE_CLOSE_ENTRY
                || activeRole == WaypointRole.GATE_CLOSE_EXIT
                || activeRole == WaypointRole.GATE_OPEN_ENTRY
                || activeRole == WaypointRole.GATE_OPEN_EXIT)
                ? 4.0D
                : 9.0D;

        if (distSq2D <= arriveSqLimit && Math.abs(dy) <= 3.5D) {
            cliffStallTicks = 0;
            advanceWaypoint(level);
            resetWaypointReachTimer(leaderMob.blockPosition());
            return;
        }

        WaypointRole role = currentWaypoint.role();
        if (mode == PatrolMode.COURTYARD_DETOUR
                && (role == WaypointRole.GATE_ACCESS_ELEVATED || role == WaypointRole.GATE_OPEN_ENTRY)
                && leaderMob.getY() < (hqAnchor.getY() - 2.0D)
                && (wp.getY() - leaderMob.getY()) > 4.0D) {
            if (distSq2D <= 25.0D || leaderMob.getNavigation().isDone()) {
                cliffStallTicks += 20;
                if (cliffStallTicks >= 100) {
                    this.routeIndex = 0;
                    this.currentWaypoint = currentRoute.get(0);
                    this.cliffStallTicks = 0;
                    resetWaypointReachTimer(leaderMob.blockPosition());
                }
            }
        } else {
            cliffStallTicks = 0;
        }
    }

    private void refreshActiveGateKeepOpen(ServerLevel level, Mob leaderMob) {
        if (mode != PatrolMode.COURTYARD_DETOUR || currentWaypoint == null) return;
        HQGatePortcullisController controller = HQGatePortcullisController.getOrCreate(level, hqAnchor);
        WaypointRole role = currentWaypoint.role();

        HQGatePortcullisController.GateId enterGate = detourEnteredFromNorth
                ? HQGatePortcullisController.GateId.NORTH
                : HQGatePortcullisController.GateId.SOUTH;
        HQGatePortcullisController.GateId exitGate = detourEnteredFromNorth
                ? HQGatePortcullisController.GateId.SOUTH
                : HQGatePortcullisController.GateId.NORTH;

        if (role == WaypointRole.GATE_OPEN_ENTRY || role == WaypointRole.GATE_CLOSE_ENTRY) {
            controller.requestOpen(level, enterGate, squadId);
        } else if (role == WaypointRole.GATE_OPEN_EXIT || role == WaypointRole.GATE_CLOSE_EXIT) {
            controller.requestOpen(level, exitGate, squadId);
        } else if (role == WaypointRole.COURTYARD && !isMobOnCourtyardSide(leaderMob.blockPosition())) {
            controller.requestOpen(level, enterGate, squadId);
            HQGatePortcullisController.GateState enterState = controller.getGate(enterGate);
            if (enterState != null && !enterState.isOpen() && !enterState.isBreached()) {
                for (int i = 0; i < currentRoute.size(); i++) {
                    if (currentRoute.get(i).role() == WaypointRole.GATE_OPEN_ENTRY) {
                        this.routeIndex = i;
                        this.currentWaypoint = currentRoute.get(i);
                        resetWaypointReachTimer(leaderMob.blockPosition());
                        break;
                    }
                }
            }
        }
    }

    private void evaluatePendingGateClosure(ServerLevel level, Mob leaderMob) {
        if (pendingCloseGate == null) return;
        HQGatePortcullisController controller = HQGatePortcullisController.getOrCreate(level, hqAnchor);
        HQGatePortcullisController.GateState gate = controller.getGate(pendingCloseGate);
        if (gate == null || !gate.isOpen()) {
            pendingCloseGate = null;
            return;
        }

        boolean safetyAdvance = (mode == PatrolMode.COURTYARD_DETOUR && pendingCloseWaitInside
                && HQSquadPatrolManager.horizontalDistSq(leaderMob.blockPosition(), gate.getCenterPos()) >= 900.0D);
        if (!safetyAdvance) {
            for (Mob mob : getLivingMembers(level)) {
                if (HQSquadPatrolManager.horizontalDistSq(mob.blockPosition(), gate.getCenterPos()) <= 36.0D) {
                    return;
                }
                if (pendingCloseWaitInside && !isMobOnCourtyardSide(mob.blockPosition())) {
                    return;
                }
                if (!pendingCloseWaitInside && isMobOnCourtyardSide(mob.blockPosition())) {
                    return;
                }
            }
        }

        controller.requestClose(level, pendingCloseGate, squadId);
        pendingCloseGate = null;
    }

    private boolean isMobOnCourtyardSide(BlockPos pos) {
        return pos.getX() >= borderMinX + 5 && pos.getX() <= borderMaxX - 5
                && pos.getZ() >= borderMinZ + 5 && pos.getZ() <= borderMaxZ - 5;
    }

    private void advanceWaypoint(ServerLevel level) {
        HQGatePortcullisController controller = HQGatePortcullisController.getOrCreate(level, hqAnchor);

        if (mode == PatrolMode.PERIMETER) {
            List<BlockPos> northAccess = HQSquadPatrolManager.getGateAccessPositions(level, hqAnchor, true);
            List<BlockPos> southAccess = HQSquadPatrolManager.getGateAccessPositions(level, hqAnchor, false);
            int northTriggerIdx = HQSquadPatrolManager.findNearestWaypointIndex(currentRoute, northAccess.get(0));
            int southTriggerIdx = HQSquadPatrolManager.findNearestWaypointIndex(currentRoute, southAccess.get(0));

            boolean atNorthTrigger = (routeIndex == northTriggerIdx);
            boolean atSouthTrigger = (routeIndex == southTriggerIdx);

            if ((atNorthTrigger || atSouthTrigger) && level.getRandom().nextFloat() < HQSquadPatrolManager.COURTYARD_ENTRY_CHANCE) {
                this.mode = PatrolMode.COURTYARD_DETOUR;
                this.detourEnteredFromNorth = atNorthTrigger;
                this.pendingCloseGate = null;
                this.cliffStallTicks = 0;
                this.currentRoute = HQSquadPatrolManager.buildCourtyardDetourRoute(level, hqAnchor, atNorthTrigger);
                this.routeIndex = 0;
                this.currentWaypoint = currentRoute.get(0);
                this.arrivalCooldown = 15;

                HQGatePortcullisController.GateId enterGate = atNorthTrigger
                        ? HQGatePortcullisController.GateId.NORTH
                        : HQGatePortcullisController.GateId.SOUTH;
                if (currentWaypoint.role() == WaypointRole.GATE_OPEN_ENTRY) {
                    controller.requestOpen(level, enterGate, squadId);
                }
                return;
            }

            routeIndex = (routeIndex + 1) % currentRoute.size();
            currentWaypoint = currentRoute.get(routeIndex);
            arrivalCooldown = 15;

        } else {
            HQGatePortcullisController.GateId enterGate = detourEnteredFromNorth
                    ? HQGatePortcullisController.GateId.NORTH
                    : HQGatePortcullisController.GateId.SOUTH;
            HQGatePortcullisController.GateId exitGate = detourEnteredFromNorth
                    ? HQGatePortcullisController.GateId.SOUTH
                    : HQGatePortcullisController.GateId.NORTH;

            WaypointRole arrivedRole = currentWaypoint.role();
            if (arrivedRole == WaypointRole.GATE_OPEN_ENTRY) {
                controller.requestOpen(level, enterGate, squadId);
            } else if (arrivedRole == WaypointRole.GATE_CLOSE_ENTRY) {
                this.pendingCloseGate = enterGate;
                this.pendingCloseWaitInside = true;
            } else if (arrivedRole == WaypointRole.GATE_OPEN_EXIT) {
                controller.requestOpen(level, exitGate, squadId);
            } else if (arrivedRole == WaypointRole.GATE_CLOSE_EXIT) {
                this.pendingCloseGate = exitGate;
                this.pendingCloseWaitInside = false;
            }

            routeIndex++;
            if (routeIndex < currentRoute.size()) {
                currentWaypoint = currentRoute.get(routeIndex);
                arrivalCooldown = 15;
                if (currentWaypoint.role() == WaypointRole.GATE_OPEN_ENTRY) {
                    controller.requestOpen(level, enterGate, squadId);
                } else if (currentWaypoint.role() == WaypointRole.GATE_OPEN_EXIT) {
                    controller.requestOpen(level, exitGate, squadId);
                }
            } else {
                BlockPos lastExitGroundPos = currentWaypoint.pos();
                this.mode = PatrolMode.PERIMETER;
                this.currentRoute = HQSquadPatrolManager.buildPerimeterRoute(level, hqAnchor, clockwise);
                int nearestIdx = HQSquadPatrolManager.findNearestWaypointIndex(currentRoute, lastExitGroundPos);
                this.routeIndex = (nearestIdx + 1) % this.currentRoute.size();
                this.currentWaypoint = currentRoute.get(routeIndex);
                this.arrivalCooldown = 15;
            }
        }
    }

    public synchronized boolean evaluateLifecycle(ServerLevel level, long gameTime) {
        if (retired) {
            return true;
        }
        int loadedLiving = 0;
        UUID activeLeader = null;

        for (UUID id : new ArrayList<>(memberUuids)) {
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob) {
                Entity.RemovalReason reason = mob.getRemovalReason();
                if (!mob.isAlive() || reason == Entity.RemovalReason.KILLED
                        || (mob.isRemoved() && (reason == null || reason.shouldDestroy()))) {
                    memberUuids.remove(id);
                    HQSquadPatrolManager.unregisterMobSquad(id, this);
                } else {
                    loadedLiving++;
                    if (id.equals(leaderUuid)) {
                        activeLeader = id;
                    }
                }
            } else if (e != null) {
                memberUuids.remove(id);
                HQSquadPatrolManager.unregisterMobSquad(id, this);
            }
        }

        if (memberUuids.isEmpty()) {
            this.retired = true;
            return true;
        }

        if (activeLeader == null) {
            for (UUID id : memberUuids) {
                Entity e = level.getEntity(id);
                if (e instanceof Mob mob && mob.isAlive()) {
                    leaderUuid = id;
                    break;
                }
            }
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
        if (retired) return 0;
        for (UUID id : new ArrayList<>(memberUuids)) {
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob) {
                Entity.RemovalReason reason = mob.getRemovalReason();
                if (!mob.isAlive() || reason == Entity.RemovalReason.KILLED
                        || (mob.isRemoved() && (reason == null || reason.shouldDestroy()))) {
                    memberUuids.remove(id);
                    HQSquadPatrolManager.unregisterMobSquad(id, this);
                }
            }
        }
        return memberUuids.size();
    }

    public void disband(ServerLevel level) {
        this.retired = true;
        HQSquadPatrolManager.unregisterSquadById(squadId, this);
        for (UUID id : memberUuids) {
            HQSquadPatrolManager.unregisterMobSquad(id, this);
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob) {
                mob.discard();
            }
        }
        memberUuids.clear();
    }
}
