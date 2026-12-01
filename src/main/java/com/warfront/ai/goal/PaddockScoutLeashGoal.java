package com.warfront.ai.goal;

import com.warfront.entity.PillagerScoutEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;

/**
 * AI Goal for Forward Scout Paddock garrison Scouts:
 * - Lets Scouts roam freely around the paddock/tavern courtyard using normal stroll goals.
 * - Enforces a distance leash around the paddock center (returns inside idle radius,
 *   breaks combat and retreats if pulled beyond combatLeashRadius).
 * - Ensures daggers are drawn whenever engaging an active target.
 */
public class PaddockScoutLeashGoal extends Goal {

    private final PillagerScoutEntity scout;
    private final BlockPos centerPos;
    private final double idleLeashRadius;
    private final double combatLeashRadius;
    private final double returnSpeed;

    private boolean isRetreating = false;
    private int repathCooldown = 0;

    public PaddockScoutLeashGoal(
            PillagerScoutEntity scout,
            BlockPos centerPos,
            double idleLeashRadius,
            double combatLeashRadius,
            double returnSpeed
    ) {
        this.scout = scout;
        this.centerPos = centerPos != null ? centerPos.immutable() : null;
        this.idleLeashRadius = idleLeashRadius;
        this.combatLeashRadius = Math.max(idleLeashRadius + 4.0D, combatLeashRadius);
        this.returnSpeed = returnSpeed;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (this.centerPos == null || !this.scout.isAlive()) {
            return false;
        }
        if (this.isRetreating) {
            return true;
        }

        double distSq = this.scout.distanceToSqr(
                this.centerPos.getX() + 0.5D, this.centerPos.getY(), this.centerPos.getZ() + 0.5D);
        LivingEntity target = this.scout.getTarget();
        if (target != null && target.isAlive()) {
            if (!this.scout.areDaggersDrawn()) {
                this.scout.setDaggersDrawn(true);
            }
            if (distSq > this.combatLeashRadius * this.combatLeashRadius) {
                triggerRetreat();
                return true;
            }
            return false;
        }

        return distSq > this.idleLeashRadius * this.idleLeashRadius;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.centerPos == null || !this.scout.isAlive()) {
            return false;
        }
        double distSq = this.scout.distanceToSqr(
                this.centerPos.getX() + 0.5D, this.centerPos.getY(), this.centerPos.getZ() + 0.5D);
        double stopRadius = Math.max(4.0D, this.idleLeashRadius - 5.0D);

        if (this.isRetreating) {
            return distSq > stopRadius * stopRadius;
        }

        LivingEntity target = this.scout.getTarget();
        if (target != null && target.isAlive()) {
            if (distSq > this.combatLeashRadius * this.combatLeashRadius) {
                triggerRetreat();
                return true;
            }
            return false;
        }

        return distSq > stopRadius * stopRadius;
    }

    private void triggerRetreat() {
        this.isRetreating = true;
        this.scout.setTarget(null);
        this.scout.setAggressive(false);
        this.repathCooldown = 0;
    }

    @Override
    public void start() {
        this.repathCooldown = 0;
    }

    @Override
    public void stop() {
        this.isRetreating = false;
        this.scout.setTacticalSprint(false);
        this.scout.getNavigation().stop();
    }

    @Override
    public void tick() {
        if (this.centerPos == null) {
            return;
        }
        this.scout.setTacticalSprint(this.isRetreating);
        if (this.repathCooldown <= 0) {
            this.repathCooldown = 12;
            this.scout.getNavigation().moveTo(
                    this.centerPos.getX() + 0.5D,
                    this.centerPos.getY(),
                    this.centerPos.getZ() + 0.5D,
                    this.returnSpeed
            );
        } else {
            this.repathCooldown--;
        }
    }
}
