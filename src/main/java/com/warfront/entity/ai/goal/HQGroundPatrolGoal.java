package com.warfront.entity.ai.goal;

import com.warfront.ai.goal.PatrolNavigationHelper;
import com.warfront.region.base.hq.HQSquadPatrolManager;
import com.warfront.spawn.WinterHazardHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.phys.AABB;

import java.util.EnumSet;

/**
 * AI goal for mobs belonging to dedicated Pillager Headquarters ground patrol squads.
 * Shares roamer squad composition, tiers, unified border chase-leash rules, safe walkable
 * target snapping, and progressive 8/16/24m Option R1 flanking with {@link com.warfront.spawn.SubregionPatrolManager}.
 */
public class HQGroundPatrolGoal extends Goal {

    private static final int STUCK_PROGRESS_INTERVAL_TICKS = 40;

    private final Mob mob;
    private final HQSquadPatrolManager.HQSquad squad;
    private final int offsetX;
    private final int offsetZ;

    private int repathCooldownTicks = 0;
    private int lookCooldownTicks = 0;
    private BlockPos lastTargetPos = null;
    private BlockPos lastKnownWaypoint = null;

    private int marchProgressTicks = 0;
    private double lastProgressCheckX = Double.NaN;
    private double lastProgressCheckZ = Double.NaN;
    private BlockPos activeDetourPos = null;
    private long detourExpiryTick = 0L;
    private int flankRetryCount = 0;
    private int flankSideSign = 1;
    private double stallAnchorX = Double.NaN;
    private double stallAnchorZ = Double.NaN;

    public HQGroundPatrolGoal(Mob mob, HQSquadPatrolManager.HQSquad squad, int offsetX, int offsetZ) {
        this.mob = mob;
        this.squad = squad;
        this.offsetX = offsetX;
        this.offsetZ = offsetZ;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (!mob.isAlive() || squad.isRetired()) return false;

        LivingEntity currentTarget = mob.getTarget();
        if (currentTarget != null && currentTarget.isAlive()) {
            if (squad.shouldSuppressTargetAcquisition(mob.level(), mob, currentTarget)) {
                mob.setTarget(null);
            } else {
                // In combat within roamer border leash: yield to combat goals
                return false;
            }
        }

        // Retaliate if damaged by player within leash rules
        if (mob.getLastHurtByMob() instanceof net.minecraft.world.entity.player.Player player
                && player.isAlive()
                && !squad.shouldSuppressTargetAcquisition(mob.level(), mob, player)) {
            squad.alertSquadToTarget(mob.level(), player);
            mob.setTarget(player);
            return false;
        }

        // Periodic squad target synchronization
        if ((mob.tickCount + mob.getId()) % 10 == 0) {
            LivingEntity squadTarget = squad.getSquadTarget(mob.level());
            if (squadTarget != null && squadTarget.isAlive()
                    && !squad.shouldSuppressTargetAcquisition(mob.level(), mob, squadTarget)) {
                mob.setTarget(squadTarget);
                return false;
            }
        }

        return true;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        repathCooldownTicks = 0;
        lookCooldownTicks = 0;
        lastTargetPos = null;
        lastKnownWaypoint = squad.getCurrentWaypoint();
        resetProgressTracking();
        clearDetourState();
    }

    private void resetProgressTracking() {
        marchProgressTicks = 0;
        lastProgressCheckX = Double.NaN;
        lastProgressCheckZ = Double.NaN;
    }

    private void clearDetourState() {
        activeDetourPos = null;
        detourExpiryTick = 0L;
        flankRetryCount = 0;
        stallAnchorX = Double.NaN;
        stallAnchorZ = Double.NaN;
    }

    @Override
    public void stop() {
        if (mob.getTarget() != null && mob.getTarget().isAlive()) {
            squad.alertSquadToTarget(mob.level(), mob.getTarget());
        }
        mob.getNavigation().stop();
    }

    @Override
    public void tick() {
        if (mob.getTarget() != null && mob.getTarget().isAlive()) {
            squad.alertSquadToTarget(mob.level(), mob.getTarget());
            return;
        }

        boolean isLeader = squad.isLeader(mob);
        if (isLeader) {
            squad.tickLeader(mob);
        }

        BlockPos waypoint = squad.getCurrentWaypoint();
        if (waypoint == null) return;

        HQSquadPatrolManager.WaypointRole role = squad.getCurrentWaypointRole();
        long gameTime = (mob.level() instanceof ServerLevel sl) ? sl.getGameTime() : 0L;

        if (lastKnownWaypoint == null || !lastKnownWaypoint.equals(waypoint)) {
            lastKnownWaypoint = waypoint;
            lastTargetPos = null;
            repathCooldownTicks = 0;
            resetProgressTracking();
            clearDetourState();
        }

        boolean isPerimeter = (role == HQSquadPatrolManager.WaypointRole.PERIMETER_GROUND);
        boolean allowGroundDetour = isPerimeter || (role == HQSquadPatrolManager.WaypointRole.GATE_ACCESS_GROUND);
        AABB exclBox = allowGroundDetour ? squad.getExteriorExclusionBox() : null;

        // Compute clean formation destination without pushing followers into walls, buttresses, or off ledges
        BlockPos dest = computeSafeDestination(waypoint, role, isLeader, exclBox);

        // Expire completed or timed-out detour
        if (activeDetourPos != null) {
            double detourDistSq = mob.distanceToSqr(activeDetourPos.getX() + 0.5D, activeDetourPos.getY(), activeDetourPos.getZ() + 0.5D);
            if (!allowGroundDetour || gameTime >= detourExpiryTick || detourDistSq <= 9.0D) {
                activeDetourPos = null;
                repathCooldownTicks = 0;
                resetProgressTracking();
            } else {
                dest = activeDetourPos;
            }
        }

        if (flankRetryCount > 0 && !Double.isNaN(stallAnchorX)) {
            double pDx = mob.getX() - stallAnchorX;
            double pDz = mob.getZ() - stallAnchorZ;
            if ((pDx * pDx + pDz * pDz) >= 64.0D && activeDetourPos == null) {
                clearDetourState();
            }
        }

        if (--lookCooldownTicks <= 0) {
            lookCooldownTicks = 20 + mob.getRandom().nextInt(15);
            mob.getLookControl().setLookAt(dest.getX() + 0.5D, dest.getY() + 1.5D, dest.getZ() + 0.5D, 30.0F, 30.0F);
        }

        boolean inWater = mob.isInWater();
        double distSq = mob.distanceToSqr(dest.getX() + 0.5D, dest.getY() + 0.5D, dest.getZ() + 0.5D);

        Path currentPath = mob.getNavigation().getPath();
        boolean hasActivePath = !mob.getNavigation().isDone()
                && mob.getNavigation().isInProgress()
                && currentPath != null
                && !currentPath.isDone();

        // Detect movement stall over 2s
        boolean stalled = false;
        if (distSq > 4.0D && (hasActivePath || activeDetourPos != null)) {
            if (Double.isNaN(lastProgressCheckX)) {
                lastProgressCheckX = mob.getX();
                lastProgressCheckZ = mob.getZ();
                marchProgressTicks = 0;
            } else if (++marchProgressTicks >= STUCK_PROGRESS_INTERVAL_TICKS) {
                double movedSq = (mob.getX() - lastProgressCheckX) * (mob.getX() - lastProgressCheckX)
                        + (mob.getZ() - lastProgressCheckZ) * (mob.getZ() - lastProgressCheckZ);
                lastProgressCheckX = mob.getX();
                lastProgressCheckZ = mob.getZ();
                marchProgressTicks = 0;
                if (movedSq < 2.25D) {
                    stalled = true;
                }
            }
        } else {
            resetProgressTracking();
        }

        boolean hasAttemptedPath = (lastTargetPos != null && lastTargetPos.equals(dest));
        boolean pathUnreachable = hasAttemptedPath && !hasActivePath && repathCooldownTicks <= 0
                && currentPath != null && !currentPath.canReach();
        if (allowGroundDetour && distSq > 9.0D && (stalled || pathUnreachable)) {
            if (isLeader && isPerimeter && flankRetryCount >= 6 && mob.level() instanceof ServerLevel sl) {
                squad.skipUnreachablePerimeterWaypoint(sl);
                clearDetourState();
                resetProgressTracking();
                return;
            }

            if (Double.isNaN(stallAnchorX)) {
                stallAnchorX = mob.getX();
                stallAnchorZ = mob.getZ();
            }

            BlockPos detour = null;
            if (inWater || !mob.level().getFluidState(mob.blockPosition()).isEmpty()) {
                detour = PatrolNavigationHelper.findBankEscapeTarget(mob, 10, exclBox);
            }
            if (detour == null) {
                int radius = switch (flankRetryCount % 3) {
                    case 0 -> 8;
                    case 1 -> 16;
                    default -> 24;
                };
                detour = PatrolNavigationHelper.findEscalatingFlankTarget(mob, waypoint, radius, flankSideSign, exclBox);
                flankSideSign = -flankSideSign;
            }
            flankRetryCount++;
            if (detour != null) {
                activeDetourPos = detour;
                detourExpiryTick = gameTime + 120L;
                dest = detour;
                lastTargetPos = null;
                repathCooldownTicks = 0;
                resetProgressTracking();
            }
        }

        // Repath cleanly (with 40-block lookahead & terrain snapping on perimeter ground legs)
        if (--repathCooldownTicks <= 0 || lastTargetPos == null || !lastTargetPos.equals(dest) || stalled) {
            repathCooldownTicks = 20 + mob.getRandom().nextInt(15);
            lastTargetPos = dest;

            mob.setPathfindingMalus(PathType.WATER, inWater ? 0.0F : 8.0F);
            WinterHazardHelper.configurePowderSnowPathing(mob);

            double currentDistSq = mob.distanceToSqr(dest.getX() + 0.5D, dest.getY() + 0.5D, dest.getZ() + 0.5D);
            if (currentDistSq > 2.0D) {
                double speed = (currentDistSq > 144.0D) ? 1.25D : 1.05D;
                BlockPos navTarget = resolveStepTarget(dest, allowGroundDetour, exclBox);
                mob.getNavigation().moveTo(navTarget.getX() + 0.5D, navTarget.getY(), navTarget.getZ() + 0.5D, speed);
            }
        }
    }

    private BlockPos computeSafeDestination(
            BlockPos waypoint,
            HQSquadPatrolManager.WaypointRole role,
            boolean isLeader,
            AABB exclBox
    ) {
        if (isLeader
                || role == HQSquadPatrolManager.WaypointRole.GATE_ACCESS_ELEVATED
                || role == HQSquadPatrolManager.WaypointRole.GATE_OPEN_ENTRY
                || role == HQSquadPatrolManager.WaypointRole.GATE_CLOSE_ENTRY
                || role == HQSquadPatrolManager.WaypointRole.GATE_OPEN_EXIT
                || role == HQSquadPatrolManager.WaypointRole.GATE_CLOSE_EXIT
                || role == HQSquadPatrolManager.WaypointRole.COURTYARD) {
            return waypoint;
        }

        boolean clampNear = (role == HQSquadPatrolManager.WaypointRole.GATE_ACCESS_GROUND)
                || squad.isNearGate(mob.blockPosition())
                || squad.isNearGate(waypoint);
        int effectiveOffsetX = clampNear ? Math.clamp(offsetX, -1, 1) : offsetX;
        int effectiveOffsetZ = clampNear ? Math.clamp(offsetZ, -1, 1) : offsetZ;
        int rawX = waypoint.getX() + effectiveOffsetX;
        int rawZ = waypoint.getZ() + effectiveOffsetZ;

        if (role == HQSquadPatrolManager.WaypointRole.PERIMETER_GROUND && mob.level() instanceof ServerLevel sl) {
            BlockPos safe = PatrolNavigationHelper.resolveSafeWalkTarget(sl, rawX, rawZ, waypoint.getY(), 4, exclBox);
            return safe != null ? safe : waypoint;
        }
        return waypoint.offset(effectiveOffsetX, 0, effectiveOffsetZ);
    }

    private BlockPos resolveStepTarget(BlockPos dest, boolean allowGroundSnap, AABB exclBox) {
        if (!allowGroundSnap || !(mob.level() instanceof ServerLevel sl)) {
            return dest;
        }
        double dx = dest.getX() + 0.5D - mob.getX();
        double dz = dest.getZ() + 0.5D - mob.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist <= PatrolNavigationHelper.LOOKAHEAD_DIRECT_DIST) {
            return dest;
        }
        int stepX = (int) Math.round(mob.getX() + (dx / dist) * PatrolNavigationHelper.LOOKAHEAD_STEP_BLOCKS);
        int stepZ = (int) Math.round(mob.getZ() + (dz / dist) * PatrolNavigationHelper.LOOKAHEAD_STEP_BLOCKS);
        BlockPos safe = PatrolNavigationHelper.resolveSafeWalkTarget(sl, stepX, stepZ, mob.getBlockY(), 5, exclBox);
        return safe != null ? safe : dest;
    }
}
