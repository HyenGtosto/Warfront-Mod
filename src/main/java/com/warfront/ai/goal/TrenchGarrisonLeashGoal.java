package com.warfront.ai.goal;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Priority-0 containment leash for Trenched Field Redoubt defenders.
 * Pairs a proactive zero-flag NavFenceGoal (cancels combat paths that exit interior boxes)
 * with a hard return goal that preempts priority-1/2 combat goals whenever a mob leaves
 * its assigned trench/pit interior or exceeds its post leash radius.
 */
public class TrenchGarrisonLeashGoal extends Goal {

    private final Mob mob;
    private final BlockPos postPos;
    private final double maxLeashDistance;
    private final List<BoundingBox> allowedBoxes;
    private final double returnSpeed;

    private boolean isRetreating = false;
    private int repathCooldown = 0;
    private int outsideStuckTicks = 0;

    public TrenchGarrisonLeashGoal(
            Mob mob,
            BlockPos postPos,
            double maxLeashDistance,
            List<BoundingBox> allowedBoxes,
            double returnSpeed
    ) {
        this.mob = mob;
        this.postPos = (postPos != null) ? postPos.immutable() : null;
        this.maxLeashDistance = maxLeashDistance;
        this.allowedBoxes = (allowedBoxes != null) ? new ArrayList<>(allowedBoxes) : List.of();
        this.returnSpeed = returnSpeed;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    static boolean isPosAllowed(BlockPos pos, BlockPos postPos, double maxLeashDistance, List<BoundingBox> allowedBoxes) {
        if (pos == null || postPos == null || allowedBoxes == null || allowedBoxes.isEmpty()) {
            return false;
        }
        double dx = (pos.getX() + 0.5D) - (postPos.getX() + 0.5D);
        double dy = pos.getY() - postPos.getY();
        double dz = (pos.getZ() + 0.5D) - (postPos.getZ() + 0.5D);
        if (dx * dx + dy * dy + dz * dz > maxLeashDistance * maxLeashDistance) {
            return false;
        }
        for (BoundingBox box : allowedBoxes) {
            if (box.isInside(pos)) {
                return true;
            }
        }
        return false;
    }

    private boolean isMobInsideBounds() {
        BlockPos feet = BlockPos.containing(this.mob.getX(), this.mob.getY() + 0.1D, this.mob.getZ());
        return isPosAllowed(feet, this.postPos, this.maxLeashDistance, this.allowedBoxes);
    }

    private double distSqToPost() {
        return this.mob.distanceToSqr(this.postPos.getX() + 0.5D, this.postPos.getY(), this.postPos.getZ() + 0.5D);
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
        if (this.postPos == null || !this.mob.isAlive()) {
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
            return distSqToPost() > 6.25D;
        }
        return false;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.postPos == null || !this.mob.isAlive()) {
            return false;
        }
        if (this.isRetreating) {
            return !isMobInsideBounds() || distSqToPost() > 6.25D;
        }
        if (!isMobInsideBounds()) {
            triggerRetreat();
            return true;
        }
        LivingEntity target = this.mob.getTarget();
        if (target != null && target.isAlive()) {
            return false;
        }
        return distSqToPost() > 4.0D;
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
                    this.postPos.getX() + 0.5D, this.postPos.getY(), this.postPos.getZ() + 0.5D, this.returnSpeed);
        } else {
            this.repathCooldown--;
        }

        if (!isMobInsideBounds()) {
            this.outsideStuckTicks++;
            if (this.outsideStuckTicks >= 60) {
                this.mob.teleportTo(this.postPos.getX() + 0.5D, this.postPos.getY(), this.postPos.getZ() + 0.5D);
                this.mob.getNavigation().stop();
                this.outsideStuckTicks = 0;
                this.isRetreating = false;
                return;
            }
        } else {
            this.outsideStuckTicks = 0;
        }

        if (isMobInsideBounds() && distSqToPost() <= 4.0D) {
            this.isRetreating = false;
            this.mob.getNavigation().stop();
        } else {
            this.mob.getLookControl().setLookAt(
                    this.postPos.getX() + 0.5D, this.postPos.getY() + 1.0D, this.postPos.getZ() + 0.5D, 30.0F, 30.0F);
        }
    }

    /**
     * Zero-flag tick monitor that aborts any combat path leading outside the defender's allowed interior bounds
     * so ranged units stay firing from cover rather than walking up ramps or embrasures.
     */
    public static final class NavFenceGoal extends Goal {
        private final Mob mob;
        private final BlockPos postPos;
        private final double maxLeashDistance;
        private final List<BoundingBox> allowedBoxes;

        public NavFenceGoal(Mob mob, BlockPos postPos, double maxLeashDistance, List<BoundingBox> allowedBoxes) {
            this.mob = mob;
            this.postPos = (postPos != null) ? postPos.immutable() : null;
            this.maxLeashDistance = maxLeashDistance;
            this.allowedBoxes = (allowedBoxes != null) ? new ArrayList<>(allowedBoxes) : List.of();
            this.setFlags(EnumSet.noneOf(Goal.Flag.class));
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public boolean canUse() {
            return this.mob.isAlive() && this.postPos != null && !this.allowedBoxes.isEmpty();
        }

        @Override
        public boolean canContinueToUse() {
            return canUse();
        }

        @Override
        public void tick() {
            BlockPos feet = BlockPos.containing(this.mob.getX(), this.mob.getY() + 0.1D, this.mob.getZ());
            if (!isPosAllowed(feet, this.postPos, this.maxLeashDistance, this.allowedBoxes)) {
                return;
            }
            Path path = this.mob.getNavigation().getPath();
            if (path != null && !path.isDone()) {
                Node end = path.getEndNode();
                BlockPos nextPos = (path.getNextNodeIndex() < path.getNodeCount()) ? path.getNextNodePos() : null;
                boolean endOut = (end != null)
                        && !isPosAllowed(end.asBlockPos(), this.postPos, this.maxLeashDistance, this.allowedBoxes);
                boolean nextOut = (nextPos != null)
                        && !isPosAllowed(nextPos, this.postPos, this.maxLeashDistance, this.allowedBoxes);
                if (endOut || nextOut) {
                    this.mob.getNavigation().stop();
                }
            }
        }
    }

    public static void attach(
            Mob mob,
            BlockPos postPos,
            double maxLeashDistance,
            List<BoundingBox> allowedBoxes,
            double returnSpeed
    ) {
        if (mob == null || postPos == null) {
            return;
        }
        mob.goalSelector.getAvailableGoals().removeIf(w ->
                w.getGoal() instanceof TrenchGarrisonLeashGoal
                        || w.getGoal() instanceof NavFenceGoal
                        || w.getGoal() instanceof MissionPostGuardGoal);
        mob.goalSelector.addGoal(0, new NavFenceGoal(mob, postPos, maxLeashDistance, allowedBoxes));
        mob.goalSelector.addGoal(0, new TrenchGarrisonLeashGoal(mob, postPos, maxLeashDistance, allowedBoxes, returnSpeed));
    }
}
