package com.warfront.ai.goal;

import com.warfront.region.bridge.SubregionBridge;
import com.warfront.region.bridge.SubregionBridgeManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.pathfinder.PathType;

import java.util.EnumSet;

/**
 * Phase 1 AI Goal for Attack Roamers: Directional advance toward frontline destination.
 *
 * Directs the mob to navigate along a directional vector toward its assigned formation post (targetX, targetZ)
 * using incremental waypoints (max 20 blocks per step) to guarantee robust long-distance
 * pathfinding across the entire region.
 *
 * Automatically yields when a combat target is acquired (Phase 2), and finishes when the mob
 * arrives within holding distance (<= 4 blocks) of the target (Phase 3).
 */
public class AdvanceToLocationGoal extends Goal {

    private final Mob mob;
    private int targetX;
    private int explicitTargetY = Integer.MIN_VALUE;
    private int targetZ;
    private final double speedModifier;
    private int repathCooldownTicks = 0;
    private long bridgeBlacklistUntil = 0L;
    private int bridgeStuckTicks = 0;
    private double lastApproachDistSq = Double.MAX_VALUE;
    private int bridgeCheckCooldown = 0;
    private boolean bridgePathfindableCached = true;
    private boolean crossingBridge = false;
    private int lastNavX = 0;
    private int lastNavY = -1;
    private int lastNavZ = 0;

    public static final double ARRIVAL_DIST_SQ = 4.0D * 4.0D; // 16.0 blocks squared

    public AdvanceToLocationGoal(Mob mob, int targetX, int targetZ, double speedModifier) {
        this.mob = mob;
        this.targetX = targetX;
        this.targetZ = targetZ;
        this.speedModifier = speedModifier;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE));
    }

    public void setTargetLocation(int newTargetX, int newTargetZ) {
        this.targetX = newTargetX;
        this.explicitTargetY = Integer.MIN_VALUE;
        this.targetZ = newTargetZ;
    }

    public void setTargetLocation(int newTargetX, int newTargetY, int newTargetZ) {
        this.targetX = newTargetX;
        this.explicitTargetY = newTargetY;
        this.targetZ = newTargetZ;
    }

    public int getTargetY() {
        return explicitTargetY;
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        if (!mob.isAlive()) return false;
        if (mob.getTarget() != null && mob.getTarget().isAlive()) return false;
        return getHorizontalDistanceSq() > ARRIVAL_DIST_SQ;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        repathCooldownTicks = 0;
        navigateToTarget();
    }

    @Override
    public void stop() {
        mob.getNavigation().stop();
    }

    @Override
    public void tick() {
        if (mob.level() instanceof ServerLevel sl) {
            long gameTime = sl.getGameTime();
            // Bridge navigation stuck watchdog: trigger blacklist if mob makes no progress for 3s (60 ticks)
            if (crossingBridge && !mob.isInWater()) {
                double currentDistSq = mob.distanceToSqr(lastNavX + 0.5D, (lastNavY != -1 ? lastNavY : mob.getY()), lastNavZ + 0.5D);
                if (lastApproachDistSq - currentDistSq < 0.25D) {
                    bridgeStuckTicks++;
                    if (bridgeStuckTicks >= 60) {
                        bridgeBlacklistUntil = gameTime + 900L;
                        bridgeStuckTicks = 0;
                        lastApproachDistSq = Double.MAX_VALUE;
                        crossingBridge = false;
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
        }

        if (--repathCooldownTicks <= 0 || mob.getNavigation().isDone()) {
            repathCooldownTicks = 20 + mob.getRandom().nextInt(15);
            navigateToTarget();
        }
    }

    private void navigateToTarget() {
        int navX = targetX;
        int navY = -1;
        int navZ = targetZ;
        crossingBridge = false;

        SubregionBridge bridge = SubregionBridgeManager.getBridgeAt(mob.level(), mob.blockPosition());
        if (bridge != null && mob.level() instanceof ServerLevel sl) {
            long gameTime = sl.getGameTime();
            if (gameTime < bridgeBlacklistUntil) {
                crossingBridge = false;
            } else if (bridge.isUnderBridge(mob.getX(), mob.getY(), mob.getZ()) && mob.isInWater()) {
                BlockPos escapePos = bridge.getChannelEscapePos(mob.getX(), mob.getY(), mob.getZ());
                navX = escapePos.getX();
                navY = escapePos.getY();
                navZ = escapePos.getZ();
                crossingBridge = false;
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

                    if (!onDeck && isApproachSide) {
                        double distToApronSq = mob.distanceToSqr(inlandApron.getX() + 0.5D, inlandApron.getY(), inlandApron.getZ() + 0.5D);
                        double distToApproachSq = mob.distanceToSqr(approach.getX() + 0.5D, approach.getY(), approach.getZ() + 0.5D);

                        if (distToApproachSq > 4.0D && distToApronSq > 4.0D) {
                            navX = inlandApron.getX();
                            navY = inlandApron.getY();
                            navZ = inlandApron.getZ();
                        } else {
                            navX = approach.getX();
                            navY = approach.getY();
                            navZ = approach.getZ();
                        }
                    } else if (isApproachSide) {
                        double distToAnchorSq = mob.distanceToSqr(anchor.getX() + 0.5D, anchor.getY(), anchor.getZ() + 0.5D);
                        if (distToAnchorSq > 4.0D) {
                            navX = anchor.getX();
                            navY = anchor.getY();
                            navZ = anchor.getZ();
                        } else {
                            navX = exitApron.getX();
                            navY = exitApron.getY();
                            navZ = exitApron.getZ();
                        }
                    } else {
                        navX = exitApron.getX();
                        navY = exitApron.getY();
                        navZ = exitApron.getZ();
                    }
                }
            }
        }

        lastNavX = navX;
        lastNavY = navY;
        lastNavZ = navZ;

        double dx = navX - mob.getX();
        double dz = navZ - mob.getZ();
        double dist = Math.hypot(dx, dz);

        if (dist <= 0.5D) {
            return;
        }

        boolean inWater = mob.isInWater();
        double effectiveSpeed = inWater ? 1.15D : speedModifier;
        mob.setPathfindingMalus(PathType.WATER, inWater ? 0.0F : 8.0F);
        com.warfront.spawn.WinterHazardHelper.configurePowderSnowPathing(mob);

        int targetY;
        if (dist <= 20.0D) {
            targetY = (navY != -1) ? navY
                    : (this.explicitTargetY != Integer.MIN_VALUE ? this.explicitTargetY
                    : mob.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, navX, navZ));
            mob.getNavigation().moveTo(navX + 0.5D, targetY, navZ + 0.5D, effectiveSpeed);
        } else {
            // Incremental waypoint step (20 blocks forward)
            double ux = dx / dist;
            double uz = dz / dist;
            int stepX = (int) Math.round(mob.getX() + ux * 20.0D);
            int stepZ = (int) Math.round(mob.getZ() + uz * 20.0D);
            targetY = (navY != -1) ? navY : mob.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, stepX, stepZ);
            mob.getNavigation().moveTo(stepX + 0.5D, targetY, stepZ + 0.5D, effectiveSpeed);
        }

        if (inWater && (mob.getNavigation().isDone() || !mob.getNavigation().isInProgress())) {
            mob.getMoveControl().setWantedPosition(navX + 0.5D, targetY, navZ + 0.5D, effectiveSpeed);
        }

        // Runtime pathability check: if path ends short of bridge destination due to barricades/trenches
        if (crossingBridge) {
            net.minecraft.world.level.pathfinder.Path path = mob.getNavigation().getPath();
            if (path != null && !path.canReach()) {
                if (mob.level() instanceof ServerLevel sl) {
                    bridgeBlacklistUntil = sl.getGameTime() + 900L;
                }
                crossingBridge = false;
                bridgeStuckTicks = 0;
                lastApproachDistSq = Double.MAX_VALUE;
                mob.getNavigation().stop();
                repathCooldownTicks = 0;
            }
        }
    }

    private double getHorizontalDistanceSq() {
        double dx = targetX - mob.getX();
        double dz = targetZ - mob.getZ();
        return dx * dx + dz * dz;
    }

    public int getTargetX() { return targetX; }
    public int getTargetZ() { return targetZ; }
}
