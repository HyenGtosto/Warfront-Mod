package com.warfront.entity.ai.goal;

import com.warfront.ai.MeleeEngagementManager;
import com.warfront.entity.PillagerLegionnaireEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;

/**
 * AI Goal for combat pursuit, reserve perimeter holding behind {@link MeleeEngagementManager},
 * and Two-Handed / Shielded spear strikes.
 */
public class LegionnaireCombatGoal extends Goal {
    private final PillagerLegionnaireEntity legionnaire;
    private int repathTimer = 0;

    public LegionnaireCombatGoal(PillagerLegionnaireEntity legionnaire) {
        this.legionnaire = legionnaire;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        LivingEntity target = this.legionnaire.getTarget();
        return target != null && target.isAlive()
                && this.legionnaire.getStance() != PillagerLegionnaireEntity.STANCE_SPEARLESS_SHIELD;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void tick() {
        LivingEntity target = this.legionnaire.getTarget();
        if (target == null || !target.isAlive()) return;

        this.legionnaire.getLookControl().setLookAt(target, 35.0F, 35.0F);

        byte action = this.legionnaire.getActionState();
        if (action != PillagerLegionnaireEntity.ACTION_NONE) {
            if (action == PillagerLegionnaireEntity.ACTION_SPEAR_THROW
                    || action == PillagerLegionnaireEntity.ACTION_TWO_HANDED_THRUST
                    || action == PillagerLegionnaireEntity.ACTION_TWO_HANDED_SWEEP
                    || action == PillagerLegionnaireEntity.ACTION_SHIELDED_THRUST) {
                this.legionnaire.getNavigation().stop();
            }
            return;
        }

        byte stance = this.legionnaire.getStance();
        double distSq = this.legionnaire.distanceToSqr(target);
        boolean isEngaged = MeleeEngagementManager.isEngaged(target, this.legionnaire);

        if (!isEngaged) {
            if (distSq > 36.0D) {
                if (--this.repathTimer <= 0) {
                    this.repathTimer = 6;
                    this.legionnaire.getNavigation().moveTo(target, 0.95D);
                }
            } else {
                this.legionnaire.getNavigation().stop();
            }
            return;
        }

        double reach = (stance == PillagerLegionnaireEntity.STANCE_TWO_HANDED)
                ? PillagerLegionnaireEntity.TWO_HANDED_REACH
                : PillagerLegionnaireEntity.SHIELDED_REACH;
        if (distSq <= reach * reach && this.legionnaire.getSensing().hasLineOfSight(target)) {
            this.legionnaire.getNavigation().stop();
            if (this.legionnaire.getAttackCooldownTicks() <= 0) {
                this.legionnaire.doHurtTarget(target);
            }
            return;
        }

        if (--this.repathTimer <= 0) {
            this.repathTimer = 5;
            int slot = MeleeEngagementManager.getEngagedSlotIndex(target, this.legionnaire);
            double moveSpeed = (stance == PillagerLegionnaireEntity.STANCE_SHIELDED) ? 0.95D : 1.12D;
            if ((slot == 2 || slot == 3) && distSq > reach * reach && distSq < 144.0D) {
                double dX = target.getX() - this.legionnaire.getX();
                double dZ = target.getZ() - this.legionnaire.getZ();
                double dist = Math.sqrt(dX * dX + dZ * dZ);
                if (dist > 0.001D) {
                    double fX = dX / dist;
                    double fZ = dZ / dist;
                    double pX = -fZ;
                    double pZ = fX;
                    double side = (slot == 2) ? 1.0D : -1.0D;
                    double flankX = target.getX() - (fX * 2.0D) + (pX * side * 3.5D);
                    double flankZ = target.getZ() - (fZ * 2.0D) + (pZ * side * 3.5D);
                    this.legionnaire.getNavigation().moveTo(flankX, target.getY(), flankZ, moveSpeed);
                    return;
                }
            }
            this.legionnaire.getNavigation().moveTo(target, moveSpeed);
        }
    }
}
