package com.warfront.ai.goal;

import com.warfront.region.bridge.SubregionBridge;
import com.warfront.region.bridge.SubregionBridgeManager;
import com.warfront.spawn.PatrolSquad;
import com.warfront.spawn.SubregionPatrolManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.pathfinder.PathType;

import java.util.EnumSet;

/**
 * AI Goal for Subregion Patrol Squad members:
 *
 * Patrol Lifecycle:
 *   1. March in cohesion toward the squad's shared target border waypoint (with formation offsets).
 *      - Normalizes effective march speed across Warriors, Marksmen, Riflemen, and Elites.
 *      - Applies elastic centroid pacing (vanguard waits when >8m ahead; stragglers speed up 1.30x when >8m behind).
 *      - Rallies back to squad centroid for up to 8s (or 75% within 10m) upon exiting combat.
 *   2. Transition to 15-second (300 ticks) hold ground only once arrival quorum is reached within 8m of the waypoint.
 *   3. After 15 seconds, pick another border waypoint at least 48 blocks away and repeat.
 */
public class SubregionPatrolGoal extends Goal {

    private static final double BASE_EFFECTIVE_LAND_SPEED = 0.184D;
    private static final double BASE_EFFECTIVE_WATER_SPEED = 0.2645D;
    private static final double PACING_LEAD_THRESHOLD_BLOCKS = 8.0D;
    private static final double PACING_LAG_THRESHOLD_BLOCKS = 8.0D;
    private static final double CATCHUP_SPEED_MULTIPLIER = 1.30D;
    private static final double MAX_NORMALIZED_SPEED_MULT = 1.45D;
    private static final double PATH_EXTENSION_TRIGGER_DIST_SQ = 6.0D * 6.0D;
    private static final int STUCK_PROGRESS_INTERVAL_TICKS = 40;

    private final Mob mob;
    private final PatrolSquad squad;
    private final int offsetX;
    private final int offsetZ;
    private int repathCooldownTicks = 0;
    private int lookCooldownTicks = 0;
    private int bridgeCheckCooldown = 0;
    private boolean bridgePathfindableCached = true;
    private long bridgeBlacklistUntil = 0L;
    private int bridgeStuckTicks = 0;
    private double lastApproachDistSq = Double.MAX_VALUE;
    private boolean wasWaitingForSquad = false;
    private double lastPacingMultiplier = 1.0D;
    private boolean lastWaterState = false;
    private int lastNavDestX = Integer.MIN_VALUE;
    private int lastNavDestY = -1;
    private int lastNavDestZ = Integer.MIN_VALUE;
    private int marchProgressTicks = 0;
    private double lastProgressCheckX = Double.NaN;
    private double lastProgressCheckZ = Double.NaN;
    private BlockPos lastKnownWaypoint = null;
    private BlockPos activeDetourPos = null;
    private long detourExpiryTick = 0L;
    private int flankRetryCount = 0;
    private int flankSideSign = 1;
    private double stallAnchorX = Double.NaN;
    private double stallAnchorZ = Double.NaN;

    public SubregionPatrolGoal(Mob mob, PatrolSquad squad, int offsetX, int offsetZ) {
        this.mob = mob;
        this.squad = squad;
        this.offsetX = offsetX;
        this.offsetZ = offsetZ;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        if (!mob.isAlive()) return false;
        net.minecraft.world.entity.LivingEntity currentTarget = mob.getTarget();
        if (currentTarget != null && currentTarget.isAlive()) {
            if (squad.shouldSuppressTargetAcquisition(mob.level(), mob, currentTarget)) {
                mob.setTarget(null);
            } else {
                // Yield immediately to combat AI when actively targeting a valid enemy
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
        // Throttle squad target polling to every 10 ticks to avoid 36 UUID lookups per squad per tick
        if ((mob.tickCount + mob.getId()) % 10 == 0) {
            net.minecraft.world.entity.LivingEntity squadTarget = squad.getSquadTarget(mob.level());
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
        wasWaitingForSquad = false;
        lastPacingMultiplier = 1.0D;
        lastWaterState = mob.isInWater();
        resetNavTracking();
        lastKnownWaypoint = squad.getCurrentWaypoint();
    }

    private void resetNavTracking() {
        lastNavDestX = Integer.MIN_VALUE;
        lastNavDestY = -1;
        lastNavDestZ = Integer.MIN_VALUE;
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
        // If this mob acquired a player target, alert the whole squad immediately
        if (mob.getTarget() != null && mob.getTarget().isAlive()) {
            squad.alertSquadToTarget(mob.level(), mob.getTarget());
            return;
        }

        BlockPos waypoint = squad.getCurrentWaypoint();
        if (waypoint == null) return;

        // If squad waypoint changed, reset pathfinding immediately to begin march
        if (lastKnownWaypoint == null || !lastKnownWaypoint.equals(waypoint)) {
            lastKnownWaypoint = waypoint;
            repathCooldownTicks = 0;
            resetNavTracking();
            clearDetourState();
            mob.getNavigation().stop();
        }

        int targetX = waypoint.getX() + offsetX;
        int targetZ = waypoint.getZ() + offsetZ;
        long gameTime = (mob.level() instanceof ServerLevel sl) ? sl.getGameTime() : 0L;

        // Bridge routing: If a bridge exists and destination is on the opposite bank of the river
        SubregionBridge bridge = SubregionBridgeManager.getBridge(mob.level(), squad.getRegionX(), squad.getRegionZ(), squad.getSubX(), squad.getSubZ());
        int navDestX = targetX;
        int navDestY = -1;
        int navDestZ = targetZ;
        boolean crossingBridge = false;

        if (bridge != null && mob.level() instanceof ServerLevel sl) {
            // Check if bridge is currently blacklisted due to impassable obstacles or unreachable path
            if (squad.isBridgeBlacklisted(gameTime) || gameTime < bridgeBlacklistUntil) {
                crossingBridge = false;
            } else if (bridge.isUnderBridge(mob.getX(), mob.getY(), mob.getZ()) && mob.isInWater()) {
                // Under-Bridge Recovery: If mob is trapped under the bridge in water, swim out along the channel
                BlockPos escapePos = bridge.getChannelEscapePos(mob.getX(), mob.getY(), mob.getZ());
                navDestX = escapePos.getX();
                navDestY = escapePos.getY();
                navDestZ = escapePos.getZ();
                crossingBridge = false; // Do not use bridge deck routing while trapped under arch
            } else if (bridge.isOppositeSides(mob.getX(), mob.getZ(), targetX, targetZ)) {
                if (--bridgeCheckCooldown <= 0) {
                    bridgeCheckCooldown = 20;
                    bridgePathfindableCached = bridge.isPathfindable(sl);
                }
                if (bridgePathfindableCached) {
                    crossingBridge = true;
                    BlockPos inlandApron = bridge.getInlandApronPos(mob.getX(), mob.getZ(), 2);
                    BlockPos approach = bridge.getApproachPos(mob.getX(), mob.getZ());
                    BlockPos anchor = bridge.centerAnchor();
                    BlockPos exit = bridge.getExitPos(mob.getX(), mob.getZ());
                    BlockPos exitApron = bridge.getInlandExitApronPos(mob.getX(), mob.getZ(), 2);

                    boolean onDeck = bridge.isOnBridgeDeck(mob.getX(), mob.getY(), mob.getZ());
                    boolean isApproachSide = bridge.isSameSideAsApproach(mob.getX(), mob.getZ(), approach);

                    // Staggered column offsets along the bridge span: keep lateral deviation within +/- 0.6
                    double lateralOffset = (bridge.axis() == Direction.Axis.X)
                            ? Math.clamp(offsetZ * 0.25D, -0.6D, 0.6D)
                            : Math.clamp(offsetX * 0.25D, -0.6D, 0.6D);
                    double longitudinalOffset = (bridge.axis() == Direction.Axis.X)
                            ? Math.clamp(offsetX * 0.35D, -1.5D, 1.5D)
                            : Math.clamp(offsetZ * 0.35D, -1.5D, 1.5D);

                    if (!onDeck && isApproachSide) {
                        double distToApronSq = mob.distanceToSqr(inlandApron.getX() + 0.5D, inlandApron.getY(), inlandApron.getZ() + 0.5D);
                        double distToApproachSq = mob.distanceToSqr(approach.getX() + 0.5D, approach.getY(), approach.getZ() + 0.5D);

                        if (distToApproachSq > 4.0D && distToApronSq > 4.0D) {
                            // Stage 1: Funnel onto the 2-block inland apron along the road centerline
                            navDestX = inlandApron.getX();
                            navDestY = inlandApron.getY();
                            navDestZ = inlandApron.getZ();
                        } else {
                            // Stage 2: Funneled and aligned, enter bridge abutment
                            navDestX = approach.getX();
                            navDestY = approach.getY();
                            navDestZ = approach.getZ();
                        }
                    } else if (isApproachSide) {
                        // Stage 3: On deck, crossing from entrance towards crown anchor with column spacing
                        double distToAnchorSq = mob.distanceToSqr(anchor.getX() + 0.5D, anchor.getY(), anchor.getZ() + 0.5D);
                        if (distToAnchorSq > 4.0D) {
                            if (bridge.axis() == Direction.Axis.X) {
                                navDestX = (int) Math.round(anchor.getX() + longitudinalOffset);
                                navDestZ = (int) Math.round(anchor.getZ() + lateralOffset);
                            } else {
                                navDestX = (int) Math.round(anchor.getX() + lateralOffset);
                                navDestZ = (int) Math.round(anchor.getZ() + longitudinalOffset);
                            }
                            navDestY = anchor.getY();
                        } else {
                            // Reached crown, proceed to exit apron on opposite bank
                            navDestX = exitApron.getX();
                            navDestY = exitApron.getY();
                            navDestZ = exitApron.getZ();
                        }
                    } else {
                        // Stage 4: Past crown, proceed off the bridge to the inland exit apron
                        navDestX = exitApron.getX();
                        navDestY = exitApron.getY();
                        navDestZ = exitApron.getZ();
                    }
                }
            }
        }

        double dx = targetX - mob.getX();
        double dz = targetZ - mob.getZ();
        double distSq = dx * dx + dz * dz;

        if (mob.level() instanceof ServerLevel sl) {
            squad.refreshCohesionState(sl, gameTime);

            // Post-combat rally phase: regroup toward squad centroid for up to 8s or 75% within 10m
            if (!squad.isHoming() && squad.isRallying(gameTime)) {
                double cx = squad.getCentroidX();
                double cz = squad.getCentroidZ();
                if (!Double.isNaN(cx) && !Double.isNaN(cz)) {
                    double rallyTargetX = cx + offsetX * 0.5D;
                    double rallyTargetZ = cz + offsetZ * 0.5D;
                    double rdx = rallyTargetX - mob.getX();
                    double rdz = rallyTargetZ - mob.getZ();
                    if (rdx * rdx + rdz * rdz <= 16.0D) {
                        mob.getNavigation().stop();
                        lookAroundIdly();
                    } else if (--repathCooldownTicks <= 0 || mob.getNavigation().isDone()) {
                        repathCooldownTicks = 12 + mob.getRandom().nextInt(8);
                        navigateTo((int) Math.round(rallyTargetX), (int) Math.round(rallyTargetZ), 1.15D);
                    }
                    return;
                }
            }
        }

        if (squad.isHoldingGround()) {
            wasWaitingForSquad = false;
            lastPacingMultiplier = 1.0D;
            clearDetourState();
            // Phase: Holding ground for 15 seconds (300 ticks)
            if (distSq > 25.0D && mob.level() instanceof ServerLevel holdSl) {
                // Return to formation post if drifted (snapped onto safe walkable ground, never trees/walls)
                BlockPos safePost = PatrolNavigationHelper.resolveSafeWalkTarget(holdSl, targetX, targetZ, waypoint.getY(), 4, null);
                BlockPos moveTarget = safePost != null ? safePost : waypoint;
                mob.getNavigation().moveTo(moveTarget.getX() + 0.5D, moveTarget.getY(), moveTarget.getZ() + 0.5D, getNormalizedSpeed(mob.isInWater(), 1.10D));
            } else {
                mob.getNavigation().stop();
                lookAroundIdly();
            }
            return;
        }

        // Phase: Marching toward waypoint (quorum-based 8m arrival check)
        double wdx = mob.getX() - (waypoint.getX() + 0.5D);
        double wdz = mob.getZ() - (waypoint.getZ() + 0.5D);
        double waypointDistSq = wdx * wdx + wdz * wdz;

        if (!crossingBridge && waypointDistSq <= PatrolSquad.WAYPOINT_QUORUM_RADIUS_BLOCKS * PatrolSquad.WAYPOINT_QUORUM_RADIUS_BLOCKS) {
            squad.notifyArrival(mob.level(), mob);
            if (squad.isHoldingGround()) {
                mob.getNavigation().stop();
                return;
            }
            // Early arrival before quorum: settle onto formation post and wait for squadmates
            if (distSq <= 9.0D) {
                mob.getNavigation().stop();
                lookAroundIdly();
                return;
            }
        }

        // Elastic centroid pacing along march vector
        boolean pauseForTrailing = false;
        double pacingMultiplier = 1.0D;
        if (!squad.isHoming() && !crossingBridge && !mob.isInWater()) {
            double cx = squad.getCentroidX();
            double cz = squad.getCentroidZ();
            double mx = squad.getMarchDirX();
            double mz = squad.getMarchDirZ();
            if (!Double.isNaN(cx) && !Double.isNaN(cz) && (mx * mx + mz * mz) > 0.25D) {
                double relX = mob.getX() - cx;
                double relZ = mob.getZ() - cz;
                double alongMarch = relX * mx + relZ * mz;
                if (alongMarch > PACING_LEAD_THRESHOLD_BLOCKS) {
                    pauseForTrailing = true;
                } else if (alongMarch < -PACING_LAG_THRESHOLD_BLOCKS) {
                    pacingMultiplier = CATCHUP_SPEED_MULTIPLIER;
                }
            }
        }

        if (pauseForTrailing) {
            wasWaitingForSquad = true;
            lastPacingMultiplier = 1.0D;
            resetNavTracking();
            mob.getNavigation().stop();
            lookAroundIdly();
        } else {
            boolean inWater = mob.isInWater();
            if (wasWaitingForSquad) {
                repathCooldownTicks = 0;
                resetNavTracking();
            }
            wasWaitingForSquad = false;

            // Bridge navigation stuck watchdog: trigger blacklist if mob makes no progress for 3s (60 ticks)
            if (crossingBridge && !inWater) {
                double currentDistSq = mob.distanceToSqr(navDestX + 0.5D, (navDestY != -1 ? navDestY : mob.getY()), navDestZ + 0.5D);
                if (lastApproachDistSq - currentDistSq < 0.25D) {
                    bridgeStuckTicks++;
                    if (bridgeStuckTicks >= 60) {
                        long blacklistExpiry = gameTime + 900L;
                        squad.blacklistBridge(blacklistExpiry);
                        bridgeBlacklistUntil = blacklistExpiry;
                        bridgeStuckTicks = 0;
                        lastApproachDistSq = Double.MAX_VALUE;
                        resetNavTracking();
                        mob.getNavigation().stop();
                        repathCooldownTicks = 0;
                        return;
                    }
                } else {
                    bridgeStuckTicks = 0;
                    lastApproachDistSq = currentDistSq;
                }
            } else {
                bridgeStuckTicks = 0;
                lastApproachDistSq = Double.MAX_VALUE;
            }

            // Expire/complete active detour once reached or timed out
            if (activeDetourPos != null) {
                double detourDistSq = mob.distanceToSqr(activeDetourPos.getX() + 0.5D, activeDetourPos.getY(), activeDetourPos.getZ() + 0.5D);
                if (crossingBridge || gameTime >= detourExpiryTick || detourDistSq <= 9.0D) {
                    activeDetourPos = null;
                    repathCooldownTicks = 0;
                    resetNavTracking();
                } else {
                    navDestX = activeDetourPos.getX();
                    navDestY = activeDetourPos.getY();
                    navDestZ = activeDetourPos.getZ();
                }
            }

            // Reset flanking escalation once mob makes clear forward progress past a stall origin
            if (flankRetryCount > 0 && !Double.isNaN(stallAnchorX)) {
                double pDx = mob.getX() - stallAnchorX;
                double pDz = mob.getZ() - stallAnchorZ;
                if ((pDx * pDx + pDz * pDz) >= 64.0D && activeDetourPos == null) {
                    flankRetryCount = 0;
                    stallAnchorX = Double.NaN;
                    stallAnchorZ = Double.NaN;
                }
            }

            if (repathCooldownTicks > 0) {
                repathCooldownTicks--;
            }

            net.minecraft.world.level.pathfinder.Path currentPath = mob.getNavigation().getPath();
            boolean hasActivePath = !mob.getNavigation().isDone()
                    && mob.getNavigation().isInProgress()
                    && currentPath != null
                    && !currentPath.isDone();

            boolean destShifted = lastNavDestX == Integer.MIN_VALUE
                    || (Math.abs(navDestX - lastNavDestX) + Math.abs(navDestZ - lastNavDestZ)) >= 3
                    || (navDestY != -1 && navDestY != lastNavDestY);

            boolean speedOrWaterChanged = Math.abs(pacingMultiplier - lastPacingMultiplier) > 0.05D
                    || inWater != lastWaterState;

            // Adjust movement speed in place on the existing path without rebuilding Node 0
            if (hasActivePath && !destShifted && speedOrWaterChanged) {
                mob.setPathfindingMalus(PathType.WATER, inWater ? 0.0F : 8.0F);
                com.warfront.spawn.WinterHazardHelper.configurePowderSnowPathing(mob);
                mob.getNavigation().setSpeedModifier(getNormalizedSpeed(inWater, pacingMultiplier));
            }
            lastPacingMultiplier = pacingMultiplier;
            lastWaterState = inWater;

            // Detect genuine stall on an active path without interrupting smooth walkers
            boolean stalledOnPath = false;
            if ((hasActivePath || (activeDetourPos != null)) && !destShifted) {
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
                        stalledOnPath = true;
                    }
                }
            } else {
                marchProgressTicks = 0;
                lastProgressCheckX = Double.NaN;
                lastProgressCheckZ = Double.NaN;
            }

            // Seamlessly extend 40-block incremental legs <=6m before reaching current path target
            boolean nearLegEnd = false;
            if (hasActivePath && !destShifted && repathCooldownTicks <= 0) {
                BlockPos pathTarget = currentPath.getTarget();
                double distToPathEndSq = mob.distanceToSqr(pathTarget.getX() + 0.5D, mob.getY(), pathTarget.getZ() + 0.5D);
                double distToNavDestSq = mob.distanceToSqr(navDestX + 0.5D, mob.getY(), navDestZ + 0.5D);
                nearLegEnd = distToPathEndSq <= PATH_EXTENSION_TRIGGER_DIST_SQ && distToNavDestSq > 64.0D;
            }

            boolean hasAttemptedPath = (lastNavDestX != Integer.MIN_VALUE) && !destShifted;
            boolean pathUnreachable = hasAttemptedPath && !hasActivePath && repathCooldownTicks <= 0
                    && currentPath != null && !currentPath.canReach();
            boolean blockedOnObstacle = !crossingBridge && distSq > 25.0D && (stalledOnPath || pathUnreachable);

            if (blockedOnObstacle) {
                if (Double.isNaN(stallAnchorX)) {
                    stallAnchorX = mob.getX();
                    stallAnchorZ = mob.getZ();
                }
                BlockPos detour = null;
                if (inWater || !mob.level().getFluidState(mob.blockPosition()).isEmpty()) {
                    detour = PatrolNavigationHelper.findBankEscapeTarget(mob, 10, null);
                }
                if (detour == null) {
                    int radius = switch (flankRetryCount % 3) {
                        case 0 -> 8;
                        case 1 -> 16;
                        default -> 24;
                    };
                    BlockPos goalTarget = new BlockPos(targetX, waypoint.getY(), targetZ);
                    detour = PatrolNavigationHelper.findEscalatingFlankTarget(mob, goalTarget, radius, flankSideSign, null);
                    flankSideSign = -flankSideSign;
                }
                if (detour == null && flankRetryCount >= 3 && !Double.isNaN(squad.getCentroidX())
                        && mob.level() instanceof ServerLevel sl) {
                    detour = PatrolNavigationHelper.resolveSafeWalkTarget(
                            sl, (int) Math.round(squad.getCentroidX()), (int) Math.round(squad.getCentroidZ()),
                            mob.getBlockY(), 4, null);
                }
                flankRetryCount++;
                if (detour != null) {
                    activeDetourPos = detour;
                    detourExpiryTick = gameTime + 120L; // 6s max detour leg
                    navDestX = detour.getX();
                    navDestY = detour.getY();
                    navDestZ = detour.getZ();
                    destShifted = true;
                    repathCooldownTicks = 0;
                    marchProgressTicks = 0;
                    lastProgressCheckX = Double.NaN;
                    lastProgressCheckZ = Double.NaN;
                }
            }

            boolean shouldRepath = !hasActivePath || destShifted || nearLegEnd || stalledOnPath
                    || (inWater && repathCooldownTicks <= 0);

            if (shouldRepath) {
                repathCooldownTicks = 15 + mob.getRandom().nextInt(10);
                navigateTo(navDestX, navDestY, navDestZ, pacingMultiplier);

                // Runtime pathability check: if path ends short of bridge destination due to impassable barricade
                if (crossingBridge) {
                    net.minecraft.world.level.pathfinder.Path path = mob.getNavigation().getPath();
                    if (path != null && !path.canReach()) {
                        long blacklistExpiry = gameTime + 900L;
                        squad.blacklistBridge(blacklistExpiry);
                        bridgeBlacklistUntil = blacklistExpiry;
                        bridgeStuckTicks = 0;
                        lastApproachDistSq = Double.MAX_VALUE;
                        resetNavTracking();
                        mob.getNavigation().stop();
                        repathCooldownTicks = 0;
                    }
                }
            }
        }
    }

    private void lookAroundIdly() {
        if (--lookCooldownTicks <= 0) {
            lookCooldownTicks = 25 + mob.getRandom().nextInt(30);
            double angle = mob.getRandom().nextDouble() * 2 * Math.PI;
            double lookX = mob.getX() + Math.cos(angle) * 8.0D;
            double lookZ = mob.getZ() + Math.sin(angle) * 8.0D;
            mob.getLookControl().setLookAt(lookX, mob.getEyeY(), lookZ);
        }
    }

    private double getNormalizedSpeed(boolean inWater, double pacingMultiplier) {
        AttributeInstance moveAttr = mob.getAttribute(Attributes.MOVEMENT_SPEED);
        double baseAttr = moveAttr != null ? moveAttr.getBaseValue() : 0.23D;
        double safeAttr = Math.max(0.10D, baseAttr);
        double targetEffective = inWater ? BASE_EFFECTIVE_WATER_SPEED : BASE_EFFECTIVE_LAND_SPEED;
        double normalizedBase = Math.clamp(targetEffective / safeAttr, 0.50D, 1.35D);
        return Math.clamp(normalizedBase * pacingMultiplier, 0.40D, MAX_NORMALIZED_SPEED_MULT);
    }

    private void navigateTo(int destX, int destZ, double pacingMultiplier) {
        navigateTo(destX, -1, destZ, pacingMultiplier);
    }

    private void navigateTo(int destX, int destY, int destZ, double pacingMultiplier) {
        double dx = destX - mob.getX();
        double dz = destZ - mob.getZ();
        double dist = Math.hypot(dx, dz);

        if (dist <= 0.5D) {
            return;
        }

        boolean inWater = mob.isInWater();
        double speed = getNormalizedSpeed(inWater, pacingMultiplier);

        // In water, eliminate pathfinding water malus so mobs swim directly across channels
        mob.setPathfindingMalus(PathType.WATER, inWater ? 0.0F : 8.0F);
        com.warfront.spawn.WinterHazardHelper.configurePowderSnowPathing(mob);
        lastNavDestX = destX;
        lastNavDestY = destY;
        lastNavDestZ = destZ;
        lastWaterState = inWater;
        lastPacingMultiplier = pacingMultiplier;

        int rawX;
        int rawZ;
        if (dist <= PatrolNavigationHelper.LOOKAHEAD_DIRECT_DIST || destY != -1) {
            rawX = destX;
            rawZ = destZ;
        } else {
            // 40-block lookahead step lets A* see past 15-block spruce walls and cave channels in one pass
            double ux = dx / dist;
            double uz = dz / dist;
            rawX = (int) Math.round(mob.getX() + ux * PatrolNavigationHelper.LOOKAHEAD_STEP_BLOCKS);
            rawZ = (int) Math.round(mob.getZ() + uz * PatrolNavigationHelper.LOOKAHEAD_STEP_BLOCKS);
        }

        int finalX = rawX;
        int targetY = destY;
        int finalZ = rawZ;
        if (destY == -1) {
            if (mob.level() instanceof ServerLevel sl) {
                BlockPos safePos = PatrolNavigationHelper.resolveSafeWalkTarget(sl, rawX, rawZ, mob.getBlockY(), 5, null);
                if (safePos != null) {
                    finalX = safePos.getX();
                    targetY = safePos.getY();
                    finalZ = safePos.getZ();
                } else {
                    targetY = mob.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, rawX, rawZ);
                }
            } else {
                targetY = mob.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, rawX, rawZ);
            }
        }

        mob.getNavigation().moveTo(finalX + 0.5D, targetY, finalZ + 0.5D, speed);

        // Anti-stall fallback in water: if ground navigation drops path or is done, directly drive move control
        if (inWater && (mob.getNavigation().isDone() || !mob.getNavigation().isInProgress())) {
            mob.getMoveControl().setWantedPosition(finalX + 0.5D, targetY, finalZ + 0.5D, speed);
        }
    }
}
