package com.warfront.entity.ai.goal;

import com.warfront.entity.JavelinProjectileEntity;
import com.warfront.entity.PillagerLegionnaireEntity;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * AI Goal for State 4 ({@code STANCE_SPEARLESS_SHIELD}): marches behind raised shield
 * to retrieve the thrown javelin projectile, with unreachable fallback and close-range shove.
 */
public class LegionnaireSpearRetrievalGoal extends Goal {
    private static final double PLAYER_WALK_IMPULSE = 0.098D;
    private final PillagerLegionnaireEntity legionnaire;

    public LegionnaireSpearRetrievalGoal(PillagerLegionnaireEntity legionnaire) {
        this.legionnaire = legionnaire;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        return this.legionnaire.getStance() == PillagerLegionnaireEntity.STANCE_SPEARLESS_SHIELD
                && this.legionnaire.getActionState() == PillagerLegionnaireEntity.ACTION_NONE;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void tick() {
        JavelinProjectileEntity javelin = this.legionnaire.getTrackedJavelin();
        LivingEntity target = this.legionnaire.getTarget();

        if (javelin == null) {
            if (this.legionnaire.getSpearlessTicks() >= 20) {
                this.legionnaire.recoverBackupSpear();
            }
            return;
        }

        if (this.legionnaire.getSpearlessTicks() >= PillagerLegionnaireEntity.MAX_SPEARLESS_TICKS) {
            this.legionnaire.consumeTrackedJavelin();
            this.legionnaire.recoverBackupSpear();
            return;
        }

        if (javelin.isInGround() && this.legionnaire.distanceToSqr(javelin) <= PillagerLegionnaireEntity.PICKUP_REACH_SQ) {
            this.legionnaire.getNavigation().stop();
            this.legionnaire.getLookControl().setLookAt(javelin, 45.0F, 45.0F);
            this.legionnaire.startAction(PillagerLegionnaireEntity.ACTION_SPEAR_PICK_UP, 18);
            return;
        }

        double baseSpeed = Math.max(0.05D, this.legionnaire.getAttributeValue(Attributes.MOVEMENT_SPEED));
        double retrievalSpeedMod = Math.sqrt(PLAYER_WALK_IMPULSE) / baseSpeed;
        this.legionnaire.getNavigation().moveTo(javelin.getX(), javelin.getY(), javelin.getZ(), retrievalSpeedMod);
        if (target != null && target.isAlive()) {
            this.legionnaire.getLookControl().setLookAt(target, 35.0F, 35.0F);
            if (this.legionnaire.getShoveCooldownTicks() <= 0 && this.legionnaire.distanceToSqr(target) <= 2.6D * 2.6D) {
                this.legionnaire.setShoveCooldownTicks(24);
                if (target.hurt(this.legionnaire.damageSources().mobAttack(this.legionnaire), 4.0F)) {
                    Vec3 away = target.position().subtract(this.legionnaire.position());
                    Vec3 h = new Vec3(away.x, 0.0D, away.z);
                    if (h.lengthSqr() > 1.0E-4D) {
                        Vec3 n = h.normalize();
                        target.knockback(0.65D, -n.x, -n.z);
                    }
                    this.legionnaire.playSound(SoundEvents.SHIELD_BLOCK, 1.0F, 0.8F);
                }
            }
        } else {
            this.legionnaire.getLookControl().setLookAt(javelin, 35.0F, 35.0F);
        }
    }
}
