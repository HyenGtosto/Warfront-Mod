package com.warfront.ai.goal;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;

import java.util.EnumSet;

/**
 * Priority-0 circular courtyard containment leash for Plains Ballista Line defenders.
 * Pairs a zero-flag NavFenceGoal (cancels combat paths leaving the circle) with a hard
 * return goal that preempts priority-1/2 combat goals whenever a mob leaves the circle.
 */
public class CircularCourtyardLeashGoal extends Goal {

    private final Mob mob;
    private final BlockPos centerPos;
    private final double maxRadius;
    private final int minY;
    private final int maxY;
    private final double returnSpeed;

    private boolean isRetreating = false;
    private int repathCooldown = 0;
    private int outsideStuckTicks = 0;

    public CircularCourtyardLeashGoal(
            Mob mob,
            BlockPos centerPos,
            double maxRadius,
            int minY,
            int maxY,
            double returnSpeed
    ) {
        this.mob = mob;
        this.centerPos = (centerPos != null) ? centerPos.immutable() : null;
        this.maxRadius = maxRadius;
        this.minY = minY;
        this.maxY = maxY;
        this.returnSpeed = returnSpeed;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    static boolean isPosInsideCircle(double x, double y, double z, BlockPos centerPos, double maxRadius, int minY, int maxY) {
        if (centerPos == null) {
            return false;
        }
        int blockY = (int) Math.floor(y);
        if (blockY < minY || blockY > maxY) {
            return false;
        }
        double dx = x - (centerPos.getX() + 0.5D);
        double dz = z - (centerPos.getZ() + 0.5D);
        return dx * dx + dz * dz <= maxRadius * maxRadius;
    }

    static boolean isBlockInsideCircle(BlockPos pos, BlockPos centerPos, double maxRadius, int minY, int maxY) {
        if (pos == null) {
            return false;
        }
        return isPosInsideCircle(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, centerPos, maxRadius, minY, maxY);
    }

    private boolean isMobInsideBounds() {
        return isPosInsideCircle(this.mob.getX(), this.mob.getY() + 0.1D, this.mob.getZ(),
                this.centerPos, this.maxRadius, this.minY, this.maxY);
    }

    private double horizDistSqToCenter() {
        double dx = this.mob.getX() - (this.centerPos.getX() + 0.5D);
        double dz = this.mob.getZ() - (this.centerPos.getZ() + 0.5D);
        return dx * dx + dz * dz;
    }

    private void triggerRetreat() {
        this.isRetreating = true;
        this.mob.setTarget(null);
        this.mob.setAggressive(false);
        this.repathCooldown = 0;
        this.outsideStuckTicks = 0;
    }

    @Override
    public boolean canUse() {
        if (this.centerPos == null || !this.mob.isAlive()) {
            return false;
        }
        if (this.isRetreating) {
            return true;
        }
        if (!isMobInsideBounds()) {
            triggerRetreat();
            return true;
        }
        LivingEntity target = this.mob.getTarget();
        if (target == null || !target.isAlive()) {
            double idleRadius = Math.max(4.0D, this.maxRadius - 2.0D);
            return horizDistSqToCenter() > idleRadius * idleRadius;
        }
        return false;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.centerPos == null || !this.mob.isAlive()) {
            return false;
        }
        double returnRadius = Math.max(3.5D, this.maxRadius - 3.0D);
        if (this.isRetreating) {
            return !isMobInsideBounds() || horizDistSqToCenter() > returnRadius * returnRadius;
        }
        if (!isMobInsideBounds()) {
            triggerRetreat();
            return true;
        }
        LivingEntity target = this.mob.getTarget();
        if (target != null && target.isAlive()) {
            return false;
        }
        return horizDistSqToCenter() > returnRadius * returnRadius;
    }

    @Override
    public void start() {
        this.repathCooldown = 0;
        this.outsideStuckTicks = 0;
    }

    @Override
    public void stop() {
        this.isRetreating = false;
        this.outsideStuckTicks = 0;
        this.mob.getNavigation().stop();
    }

    @Override
    public void tick() {
        if (this.isRetreating && this.mob.getTarget() != null) {
            this.mob.setTarget(null);
        }
        if (this.repathCooldown <= 0) {
            this.repathCooldown = 10;
            this.mob.getNavigation().moveTo(
                    this.centerPos.getX() + 0.5D, this.centerPos.getY(), this.centerPos.getZ() + 0.5D, this.returnSpeed);
        } else {
            this.repathCooldown--;
        }

        if (!isMobInsideBounds()) {
            this.outsideStuckTicks++;
            if (this.outsideStuckTicks >= 60) {
                this.mob.teleportTo(this.centerPos.getX() + 0.5D, this.centerPos.getY(), this.centerPos.getZ() + 0.5D);
                this.mob.getNavigation().stop();
                this.outsideStuckTicks = 0;
                this.isRetreating = false;
                return;
            }
        } else {
            this.outsideStuckTicks = 0;
        }

        double returnRadius = Math.max(3.5D, this.maxRadius - 3.0D);
        if (isMobInsideBounds() && horizDistSqToCenter() <= returnRadius * returnRadius) {
            this.isRetreating = false;
            this.mob.getNavigation().stop();
        } else {
            this.mob.getLookControl().setLookAt(
                    this.centerPos.getX() + 0.5D, this.centerPos.getY() + 1.0D, this.centerPos.getZ() + 0.5D, 30.0F, 30.0F);
        }
    }

    /**
     * Zero-flag tick monitor that aborts any combat path leading outside the circular courtyard perimeter.
     */
    public static final class NavFenceGoal extends Goal {
        private final Mob mob;
        private final BlockPos centerPos;
        private final double maxRadius;
        private final int minY;
        private final int maxY;

        public NavFenceGoal(Mob mob, BlockPos centerPos, double maxRadius, int minY, int maxY) {
            this.mob = mob;
            this.centerPos = (centerPos != null) ? centerPos.immutable() : null;
            this.maxRadius = maxRadius;
            this.minY = minY;
            this.maxY = maxY;
            this.setFlags(EnumSet.noneOf(Goal.Flag.class));
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public boolean canUse() {
            return this.mob.isAlive() && this.centerPos != null;
        }

        @Override
        public boolean canContinueToUse() {
            return canUse();
        }

        @Override
        public void tick() {
            if (!isPosInsideCircle(this.mob.getX(), this.mob.getY() + 0.1D, this.mob.getZ(),
                    this.centerPos, this.maxRadius, this.minY, this.maxY)) {
                return;
            }
            Path path = this.mob.getNavigation().getPath();
            if (path != null && !path.isDone()) {
                Node end = path.getEndNode();
                BlockPos nextPos = (path.getNextNodeIndex() < path.getNodeCount()) ? path.getNextNodePos() : null;
                boolean endOut = (end != null)
                        && !isBlockInsideCircle(end.asBlockPos(), this.centerPos, this.maxRadius, this.minY, this.maxY);
                boolean nextOut = (nextPos != null)
                        && !isBlockInsideCircle(nextPos, this.centerPos, this.maxRadius, this.minY, this.maxY);
                if (endOut || nextOut) {
                    this.mob.getNavigation().stop();
                }
            }
        }
    }

    public static void attach(
            Mob mob,
            BlockPos centerPos,
            double maxRadius,
            int minY,
            int maxY,
            double returnSpeed
    ) {
        if (mob == null || centerPos == null) {
            return;
        }
        mob.goalSelector.getAvailableGoals().removeIf(w ->
                w.getGoal() instanceof CircularCourtyardLeashGoal
                        || w.getGoal() instanceof NavFenceGoal
                        || w.getGoal() instanceof MissionPostGuardGoal);
        mob.goalSelector.addGoal(0, new NavFenceGoal(mob, centerPos, maxRadius, minY, maxY));
        mob.goalSelector.addGoal(0, new CircularCourtyardLeashGoal(mob, centerPos, maxRadius, minY, maxY, returnSpeed));
    }
}
