package com.warfront.entity.ai.goal;

import com.warfront.ai.MeleeEngagementManager;
import com.warfront.entity.PillagerEliteEntity;
import com.warfront.entity.PillagerWarriorEntity;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Encapsulates the Pillager Elite's 1v1 duel state machine, combo chaining,
 * steerable lunge/thrust, shield-punishing kick, reactive sword projectile deflection,
 * and repeating crossbow spacing punish mechanics.
 */
public final class EliteDuelCombatController {
    private int actionTicks = 0;
    private int attackCooldownTicks = 0;
    private int stabCooldownTicks = 0;
    private int crossbowCooldownTicks = 0;
    private int blockCooldownTicks = 0;
    private int outOfCombatTicks = 0;
    private int spacedOutTicks = 0;
    private int aimTicks = 0;
    private boolean kickConnected = false;
    private int crossbowStock = 0;

    public void tickCombat(PillagerEliteEntity elite) {
        if (this.attackCooldownTicks > 0) this.attackCooldownTicks--;
        if (this.stabCooldownTicks > 0) this.stabCooldownTicks--;
        if (this.crossbowCooldownTicks > 0) this.crossbowCooldownTicks--;
        if (this.blockCooldownTicks > 0) this.blockCooldownTicks--;

        if (elite.level().isClientSide) {
            return;
        }

        LivingEntity target = elite.getTarget();
        boolean hasTarget = target != null && target.isAlive();
        elite.setAggressive(hasTarget);

        byte state = elite.getActionState();

        // 1. Proactive Projectile Sensing for Sword Deflection (Interleaved Modulo Throttled)
        if (state == PillagerEliteEntity.ACTION_STANCE_SWORD && elite.isSwordDrawn() && !elite.isCrossbowDrawn()
                && this.blockCooldownTicks <= 0 && ((elite.tickCount + elite.getId()) % 4 == 0)) {
            checkIncomingProjectilesForBlock(elite);
            state = elite.getActionState();
        }

        // 2. Target presence & combat entry/exit
        if (hasTarget) {
            this.outOfCombatTicks = 0;
            elite.getLookControl().setLookAt(target, 30.0F, 30.0F);

            if (!elite.isSwordDrawn() && state == PillagerEliteEntity.ACTION_IDLE) {
                elite.setActionState(PillagerEliteEntity.ACTION_UNSHEATHE);
                this.actionTicks = 0;
            }
        } else {
            if (elite.isSwordDrawn() && (state == PillagerEliteEntity.ACTION_STANCE_SWORD || state == PillagerEliteEntity.ACTION_IDLE)) {
                this.outOfCombatTicks++;
                if (this.outOfCombatTicks >= 60) {
                    elite.setActionState(PillagerEliteEntity.ACTION_SHEATHE);
                    this.actionTicks = 0;
                }
            }
        }

        // 3. Action State Machine Execution
        state = elite.getActionState();
        switch (state) {
            case PillagerEliteEntity.ACTION_UNSHEATHE -> tickUnsheathe(elite);
            case PillagerEliteEntity.ACTION_STANCE_SWORD -> tickSwordStance(elite, target, hasTarget);
            case PillagerEliteEntity.ACTION_ATTACK_1 -> tickAttack1(elite, target, hasTarget);
            case PillagerEliteEntity.ACTION_ATTACK_2 -> tickAttack2(elite, target, hasTarget);
            case PillagerEliteEntity.ACTION_ATTACK_3 -> tickAttack3(elite, target, hasTarget);
            case PillagerEliteEntity.ACTION_ATTACK_4 -> tickAttack4(elite, target);
            case PillagerEliteEntity.ACTION_KICK -> tickKick(elite, target);
            case PillagerEliteEntity.ACTION_STAB_WINDUP -> tickStabWindup(elite, target);
            case PillagerEliteEntity.ACTION_STAB_CHARGE -> tickStabCharge(elite, target);
            case PillagerEliteEntity.ACTION_STAB_THRUST -> tickStabThrust(elite);
            case PillagerEliteEntity.ACTION_BLOCK -> tickBlock(elite);
            case PillagerEliteEntity.ACTION_SWORD_TO_XBOW -> tickSwordToXbow(elite);
            case PillagerEliteEntity.ACTION_STANCE_XBOW -> tickStanceXbow(elite, target, hasTarget);
            case PillagerEliteEntity.ACTION_SHOOT_XBOW -> tickShootXbow(elite, target);
            case PillagerEliteEntity.ACTION_XBOW_TO_SWORD -> tickXbowToSword(elite, target, hasTarget);
            case PillagerEliteEntity.ACTION_SHEATHE -> tickSheathe(elite);
            default -> {
            }
        }
    }

    private void tickUnsheathe(PillagerEliteEntity elite) {
        this.actionTicks++;
        if (this.actionTicks >= PillagerEliteEntity.UNSHEATHE_GRAB_TICK && !elite.isSwordDrawn()) {
            elite.setSwordDrawn(true);
            elite.playSound(SoundEvents.ARMOR_EQUIP_IRON.value(), 1.0F, 1.2F);
        }
        if (this.actionTicks >= PillagerEliteEntity.UNSHEATHE_TICKS) {
            elite.setSwordDrawn(true);
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
        }
    }

    private void tickSwordStance(PillagerEliteEntity elite, LivingEntity target, boolean hasTarget) {
        if (!hasTarget) return;

        double distSq = elite.distanceToSqr(target);
        double meleeReach = 3.2D;
        boolean isEngaged = MeleeEngagementManager.requestSlot(target, elite, true);

        if (!isEngaged) {
            if (distSq <= meleeReach * meleeReach && this.attackCooldownTicks <= 0) {
                initiateMeleeAttack(elite, target);
            } else if (distSq > 36.0D) {
                this.spacedOutTicks = 0;
                elite.getNavigation().moveTo(target, 1.0D);
            } else {
                this.spacedOutTicks = 0;
                elite.getNavigation().stop();
                elite.getLookControl().setLookAt(target, 35.0F, 35.0F);
            }
        } else {
            if (distSq <= meleeReach * meleeReach && this.attackCooldownTicks <= 0) {
                initiateMeleeAttack(elite, target);
            } else if (distSq >= 4.5D * 4.5D && distSq <= 12.0D * 12.0D && this.stabCooldownTicks <= 0 && elite.hasLineOfSight(target)) {
                this.spacedOutTicks = 0;
                elite.setActionState(PillagerEliteEntity.ACTION_STAB_WINDUP);
                this.actionTicks = 0;
                elite.getNavigation().stop();
                elite.playSound(SoundEvents.ARMOR_EQUIP_IRON.value(), 1.0F, 1.2F);
            } else if (distSq >= 7.0D * 7.0D && distSq <= 16.0D * 16.0D && elite.hasLineOfSight(target)) {
                this.spacedOutTicks++;
                if (this.spacedOutTicks >= 25 && this.crossbowCooldownTicks <= 0) {
                    this.spacedOutTicks = 0;
                    elite.setActionState(PillagerEliteEntity.ACTION_SWORD_TO_XBOW);
                    this.actionTicks = 0;
                    elite.getNavigation().stop();
                } else {
                    moveToEngagedTarget(elite, target, distSq, meleeReach);
                }
            } else {
                this.spacedOutTicks = 0;
                moveToEngagedTarget(elite, target, distSq, meleeReach);
            }
        }
    }

    private void tickAttack1(PillagerEliteEntity elite, LivingEntity target, boolean hasTarget) {
        this.actionTicks++;
        if (target != null) {
            faceTarget(elite, target, 60.0F, 60.0F);
        }
        elite.setDeltaMovement(elite.getDeltaMovement().multiply(0.3D, 1.0D, 0.3D));

        if (this.actionTicks == PillagerEliteEntity.ATTACK_1_DAMAGE_TICK) {
            executeAttackDamage(elite, 1.0F, 0.45D, 0.85F, PillagerEliteEntity.ATTACK_1_ARC_DEGREES, false);
        }

        if (this.actionTicks >= PillagerEliteEntity.ATTACK_1_LINK_TICK) {
            if (hasTarget && elite.distanceToSqr(target) <= 3.5D * 3.5D) {
                faceTarget(elite, target, 60.0F, 60.0F);
                this.actionTicks = 0;
                if (isTargetActivelyBlocking(target) && elite.getRandom().nextFloat() < 0.30F) {
                    this.kickConnected = false;
                    elite.setActionState(PillagerEliteEntity.ACTION_KICK);
                } else {
                    elite.setActionState(PillagerEliteEntity.ACTION_ATTACK_2);
                    Vec3 fwd = elite.getLookAngle().multiply(0.18D, 0.0D, 0.18D);
                    elite.setDeltaMovement(elite.getDeltaMovement().add(fwd));
                }
                return;
            }
        }

        if (this.actionTicks >= PillagerEliteEntity.ATTACK_1_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            this.attackCooldownTicks = 16;
        }
    }

    private void tickAttack2(PillagerEliteEntity elite, LivingEntity target, boolean hasTarget) {
        this.actionTicks++;
        if (target != null) {
            faceTarget(elite, target, 60.0F, 60.0F);
        }
        elite.setDeltaMovement(elite.getDeltaMovement().multiply(0.3D, 1.0D, 0.3D));

        if (this.actionTicks == PillagerEliteEntity.ATTACK_2_DAMAGE_TICK) {
            executeAttackDamage(elite, 1.0F, 0.50D, 0.90F, PillagerEliteEntity.ATTACK_2_ARC_DEGREES, false);
        }

        if (this.actionTicks >= PillagerEliteEntity.ATTACK_2_LINK_TICK) {
            if (hasTarget && elite.distanceToSqr(target) <= 3.5D * 3.5D) {
                faceTarget(elite, target, 60.0F, 60.0F);
                this.actionTicks = 0;
                if (isTargetActivelyBlocking(target) && elite.getRandom().nextFloat() < 0.30F) {
                    this.kickConnected = false;
                    elite.setActionState(PillagerEliteEntity.ACTION_KICK);
                } else {
                    elite.setActionState(PillagerEliteEntity.ACTION_ATTACK_3);
                    Vec3 fwd = elite.getLookAngle().multiply(0.18D, 0.0D, 0.18D);
                    elite.setDeltaMovement(elite.getDeltaMovement().add(fwd));
                }
                return;
            }
        }

        if (this.actionTicks >= PillagerEliteEntity.ATTACK_2_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            this.attackCooldownTicks = 16;
        }
    }

    private void tickAttack3(PillagerEliteEntity elite, LivingEntity target, boolean hasTarget) {
        this.actionTicks++;
        if (target != null) {
            faceTarget(elite, target, 60.0F, 60.0F);
        }
        elite.setDeltaMovement(elite.getDeltaMovement().multiply(0.3D, 1.0D, 0.3D));

        if (this.actionTicks == PillagerEliteEntity.ATTACK_3_DAMAGE_TICK) {
            executeAttackDamage(elite, 1.125F, 0.55D, 0.95F, PillagerEliteEntity.ATTACK_3_ARC_DEGREES, false);
        }

        if (this.actionTicks >= PillagerEliteEntity.ATTACK_3_LINK_TICK) {
            if (hasTarget && elite.distanceToSqr(target) <= 3.5D * 3.5D) {
                faceTarget(elite, target, 60.0F, 60.0F);
                this.actionTicks = 0;
                if (isTargetActivelyBlocking(target) && elite.getRandom().nextFloat() < 0.30F) {
                    this.kickConnected = false;
                    elite.setActionState(PillagerEliteEntity.ACTION_KICK);
                } else {
                    elite.setActionState(PillagerEliteEntity.ACTION_ATTACK_4);
                    Vec3 fwd = elite.getLookAngle().multiply(0.22D, 0.0D, 0.22D);
                    elite.setDeltaMovement(elite.getDeltaMovement().add(fwd));
                }
                return;
            }
        }

        if (this.actionTicks >= PillagerEliteEntity.ATTACK_3_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            this.attackCooldownTicks = 16;
        }
    }

    private void tickAttack4(PillagerEliteEntity elite, LivingEntity target) {
        this.actionTicks++;
        if (target != null) {
            faceTarget(elite, target, 60.0F, 60.0F);
        }
        elite.setDeltaMovement(elite.getDeltaMovement().multiply(0.25D, 1.0D, 0.25D));

        if (this.actionTicks == PillagerEliteEntity.ATTACK_4_DAMAGE_TICK) {
            executeAttackDamage(elite, 1.50F, 1.20D, 0.75F, PillagerEliteEntity.ATTACK_4_ARC_DEGREES, true);
        }

        if (this.actionTicks >= PillagerEliteEntity.ATTACK_4_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            this.attackCooldownTicks = PillagerEliteEntity.ATTACK_4_RECOVERY_TICKS;
        }
    }

    private void tickKick(PillagerEliteEntity elite, LivingEntity target) {
        this.actionTicks++;
        if (target != null) {
            faceTarget(elite, target, 60.0F, 60.0F);
        }
        elite.setDeltaMovement(elite.getDeltaMovement().multiply(0.3D, 1.0D, 0.3D));

        if (this.actionTicks == PillagerEliteEntity.KICK_DAMAGE_TICK) {
            executeKickAttack(elite);
        }

        if (this.actionTicks >= PillagerEliteEntity.KICK_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            this.attackCooldownTicks = this.kickConnected
                    ? PillagerEliteEntity.KICK_SUCCESS_COOLDOWN
                    : PillagerEliteEntity.KICK_WHIFF_COOLDOWN;
        }
    }

    private void tickStabWindup(PillagerEliteEntity elite, LivingEntity target) {
        this.actionTicks++;
        if (target != null) {
            faceTarget(elite, target, 45.0F, 45.0F);
        }
        elite.setDeltaMovement(elite.getDeltaMovement().multiply(0.2D, 1.0D, 0.2D));

        if (this.actionTicks >= PillagerEliteEntity.STAB_WINDUP_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STAB_CHARGE);
            this.actionTicks = 0;
            elite.playSound(SoundEvents.RAVAGER_ROAR, 0.6F, 1.6F);
        }
    }

    private void tickStabCharge(PillagerEliteEntity elite, LivingEntity target) {
        this.actionTicks++;
        if (target != null && target.isAlive()) {
            double dX = target.getX() - elite.getX();
            double dZ = target.getZ() - elite.getZ();
            float desiredYaw = (float) (Math.atan2(dZ, dX) * (180.0D / Math.PI)) - 90.0F;
            float yawDiff = Mth.wrapDegrees(desiredYaw - elite.getYRot());
            float maxTurn = 6.0F;
            float turn = Mth.clamp(yawDiff, -maxTurn, maxTurn);
            float newYaw = elite.getYRot() + turn;
            elite.setYRot(newYaw);
            elite.yBodyRot = newYaw;
            elite.yHeadRot = newYaw;

            Vec3 fwd = Vec3.directionFromRotation(0.0F, newYaw);
            double speed = 0.46D;
            elite.setDeltaMovement(fwd.x * speed, elite.getDeltaMovement().y, fwd.z * speed);

            double distSq = elite.distanceToSqr(target);
            Vec3 look = elite.getLookAngle();
            Vec3 toTarget = target.position().subtract(elite.position()).normalize();
            double dot = look.x * toTarget.x + look.z * toTarget.z;

            if (distSq <= 3.0D * 3.0D && dot > 0.60D) {
                elite.setActionState(PillagerEliteEntity.ACTION_STAB_THRUST);
                this.actionTicks = 0;
                Vec3 thrustImpulse = elite.getLookAngle().multiply(0.25D, 0.0D, 0.25D);
                elite.setDeltaMovement(elite.getDeltaMovement().add(thrustImpulse));
                return;
            }
        }

        if (this.actionTicks >= PillagerEliteEntity.STAB_CHARGE_MAX_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            this.attackCooldownTicks = 20;
            this.stabCooldownTicks = 160;
            elite.playSound(SoundEvents.PLAYER_ATTACK_WEAK, 1.0F, 0.8F);
        }
    }

    private void tickStabThrust(PillagerEliteEntity elite) {
        this.actionTicks++;
        elite.setDeltaMovement(elite.getDeltaMovement().multiply(0.25D, 1.0D, 0.25D));

        if (this.actionTicks == PillagerEliteEntity.STAB_THRUST_DAMAGE_TICK) {
            executeThrustDamage(elite);
        }

        if (this.actionTicks >= PillagerEliteEntity.STAB_THRUST_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            this.attackCooldownTicks = 12;
            this.stabCooldownTicks = 160;
        }
    }

    private void tickBlock(PillagerEliteEntity elite) {
        this.actionTicks++;
        elite.setDeltaMovement(elite.getDeltaMovement().multiply(0.2D, 1.0D, 0.2D));
        if (this.actionTicks >= PillagerEliteEntity.BLOCK_TICKS) {
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            this.blockCooldownTicks = 50;
        }
    }

    private void tickSwordToXbow(PillagerEliteEntity elite) {
        this.actionTicks++;
        if (this.actionTicks >= PillagerEliteEntity.SWORD_TO_XBOW_SWAP_TICK && !elite.isCrossbowDrawn()) {
            elite.setCrossbowDrawn(true);
            elite.playSound(SoundEvents.CROSSBOW_LOADING_START.value(), 1.0F, 1.3F);
        }
        if (this.actionTicks >= PillagerEliteEntity.SWORD_TO_XBOW_TICKS) {
            elite.setCrossbowDrawn(true);
            this.crossbowStock = 3;
            this.aimTicks = 0;
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_XBOW);
            this.actionTicks = 0;
        }
    }

    private void tickStanceXbow(PillagerEliteEntity elite, LivingEntity target, boolean hasTarget) {
        if (hasTarget) {
            elite.getNavigation().stop();
            faceTarget(elite, target, 60.0F, 60.0F);
            double distSq = elite.distanceToSqr(target);

            if (distSq < 4.5D * 4.5D) {
                this.crossbowStock = 0;
                elite.setActionState(PillagerEliteEntity.ACTION_XBOW_TO_SWORD);
                this.actionTicks = 0;
                return;
            }

            if (distSq < 7.0D * 7.0D) {
                Vec3 away = elite.position().subtract(target.position()).normalize();
                elite.setDeltaMovement(elite.getDeltaMovement().add(away.x * 0.05D, 0.0D, away.z * 0.05D));
            }

            this.aimTicks++;
            if (this.aimTicks >= 12 && elite.hasLineOfSight(target)) {
                this.aimTicks = 0;
                elite.setActionState(PillagerEliteEntity.ACTION_SHOOT_XBOW);
                this.actionTicks = 0;
            }
        } else {
            this.crossbowStock = 0;
            elite.setActionState(PillagerEliteEntity.ACTION_XBOW_TO_SWORD);
            this.actionTicks = 0;
        }
    }

    private void tickShootXbow(PillagerEliteEntity elite, LivingEntity target) {
        this.actionTicks++;
        elite.getNavigation().stop();
        if (target != null) {
            faceTarget(elite, target, 60.0F, 60.0F);
        }
        elite.setDeltaMovement(0.0D, elite.getDeltaMovement().y, 0.0D);

        if (this.actionTicks == 12 || this.actionTicks == 18 || this.actionTicks == 24) {
            fireRepeatingBolt(elite, target);
        }

        if (this.actionTicks >= PillagerEliteEntity.SHOOT_XBOW_TICKS) {
            int consumed = elite.getRandom().nextInt(3) + 1;
            if (consumed >= this.crossbowStock) {
                this.crossbowStock = 0;
                this.crossbowCooldownTicks = 160;
                elite.setActionState(PillagerEliteEntity.ACTION_XBOW_TO_SWORD);
                this.actionTicks = 0;
            } else {
                this.crossbowStock -= consumed;
                this.aimTicks = 0;
                elite.setActionState(PillagerEliteEntity.ACTION_STANCE_XBOW);
                this.actionTicks = 0;
            }
        }
    }

    private void tickXbowToSword(PillagerEliteEntity elite, LivingEntity target, boolean hasTarget) {
        this.actionTicks++;
        if (this.actionTicks >= PillagerEliteEntity.XBOW_TO_SWORD_SWAP_TICK && elite.isCrossbowDrawn()) {
            elite.setCrossbowDrawn(false);
            elite.playSound(SoundEvents.ARMOR_EQUIP_IRON.value(), 1.0F, 1.1F);
        }
        if (this.actionTicks >= PillagerEliteEntity.XBOW_TO_SWORD_TICKS) {
            elite.setCrossbowDrawn(false);
            elite.setActionState(PillagerEliteEntity.ACTION_STANCE_SWORD);
            this.actionTicks = 0;
            if (hasTarget) {
                elite.getNavigation().moveTo(target, 1.25D);
            }
        }
    }

    private void tickSheathe(PillagerEliteEntity elite) {
        this.actionTicks++;
        if (this.actionTicks >= PillagerEliteEntity.SHEATHE_INSERT_TICK && elite.isSwordDrawn()) {
            elite.setSwordDrawn(false);
            elite.playSound(SoundEvents.ARMOR_EQUIP_GENERIC.value(), 1.0F, 0.9F);
        }
        if (this.actionTicks >= PillagerEliteEntity.SHEATHE_TICKS) {
            elite.setSwordDrawn(false);
            elite.setActionState(PillagerEliteEntity.ACTION_IDLE);
            this.actionTicks = 0;
        }
    }

    private void checkIncomingProjectilesForBlock(PillagerEliteEntity elite) {
        AABB scanBox = elite.getBoundingBox().inflate(8.0D);
        List<Projectile> projectiles = elite.level().getEntitiesOfClass(Projectile.class, scanBox,
                p -> p.getOwner() != elite && p.getDeltaMovement().lengthSqr() > 0.08D);

        Vec3 eliteCenter = elite.position().add(0, elite.getEyeHeight() * 0.5D, 0);

        for (Projectile proj : projectiles) {
            Vec3 toElite = eliteCenter.subtract(proj.position());
            double dist = toElite.length();
            if (dist <= 7.0D) {
                Vec3 projVel = proj.getDeltaMovement().normalize();
                double headingDot = projVel.dot(toElite.normalize());
                if (headingDot > 0.70D) {
                    elite.getLookControl().setLookAt(proj, 60.0F, 60.0F);
                    elite.setActionState(PillagerEliteEntity.ACTION_BLOCK);
                    this.actionTicks = 0;
                    elite.getNavigation().stop();
                    break;
                }
            }
        }
    }

    /**
     * Checks whether incoming projectile damage should be deflected by active or reactive greatsword block.
     *
     * @return true if damage was blocked and negated
     */
    public boolean tryBlockIncomingProjectile(PillagerEliteEntity elite, DamageSource source) {
        if (!source.is(DamageTypeTags.IS_PROJECTILE)) {
            return false;
        }
        Entity projEntity = source.getDirectEntity();
        byte state = elite.getActionState();

        boolean isBlocking = (state == PillagerEliteEntity.ACTION_BLOCK && this.actionTicks >= 2 && this.actionTicks <= 8);

        if (!isBlocking && state == PillagerEliteEntity.ACTION_STANCE_SWORD
                && elite.isSwordDrawn() && !elite.isCrossbowDrawn() && this.blockCooldownTicks <= 0) {
            isBlocking = true;
            elite.setActionState(PillagerEliteEntity.ACTION_BLOCK);
            this.actionTicks = 3;
        }

        if (isBlocking && projEntity != null) {
            Vec3 look = elite.getLookAngle();
            Vec3 toProj = projEntity.position().subtract(elite.position()).normalize();
            double facingDot = look.x * toProj.x + look.z * toProj.z;

            if (facingDot > -0.2D) {
                if (projEntity instanceof Projectile projectile) {
                    projectile.discard();
                }

                if (elite.level() instanceof ServerLevel serverLevel) {
                    serverLevel.sendParticles(ParticleTypes.CRIT,
                            projEntity.getX(), projEntity.getY(), projEntity.getZ(),
                            10, 0.2, 0.2, 0.2, 0.15);
                }
                elite.playSound(SoundEvents.ANVIL_LAND, 0.7F, 1.8F);
                elite.playSound(SoundEvents.SHIELD_BLOCK, 1.0F, 1.0F);
                this.blockCooldownTicks = 40;
                return true;
            }
        }
        return false;
    }

    private void fireRepeatingBolt(PillagerEliteEntity elite, LivingEntity target) {
        if (target == null) return;

        double dX = target.getX() - elite.getX();
        double dY = target.getY(0.3333333333333333D) - (elite.getY() + 1.35D);
        double dZ = target.getZ() - elite.getZ();
        double dDist = Math.sqrt(dX * dX + dZ * dZ);

        AbstractArrow arrow = ProjectileUtil.getMobArrow(elite, new ItemStack(Items.ARROW), 1.0F, null);
        arrow.setPos(elite.getX(), elite.getY() + 1.35D, elite.getZ());
        arrow.shoot(dX, dY + dDist * 0.08D, dZ, 2.4F, 2.0F);
        arrow.setBaseDamage(3.5D);

        elite.level().addFreshEntity(arrow);
        elite.playSound(SoundEvents.CROSSBOW_SHOOT, 1.0F, 1.25F);
    }

    private void executeAttackDamage(PillagerEliteEntity elite, float damageMultiplier, double knockbackStrength, float pitch, float arcDegrees, boolean isFinisher) {
        double reach = 3.5D;
        Vec3 look = elite.getLookAngle();
        Vec3 origin = elite.position().add(0, 1.2, 0);

        AABB attackBox = elite.getBoundingBox().inflate(reach, 1.5D, reach);
        List<LivingEntity> potentialTargets = elite.level().getEntitiesOfClass(LivingEntity.class, attackBox,
                e -> e != elite && e.isAlive() && !elite.isAlliedTo(e));

        float baseDamage = (float) elite.getAttributeValue(Attributes.ATTACK_DAMAGE);
        float damage = baseDamage * damageMultiplier;
        boolean hitAny = false;
        double minDot = Math.cos(Math.toRadians(arcDegrees * 0.5F));

        for (LivingEntity victim : potentialTargets) {
            Vec3 toTarget = victim.position().add(0, victim.getEyeHeight() * 0.5, 0).subtract(origin);
            if (toTarget.lengthSqr() <= reach * reach) {
                Vec3 dir = toTarget.normalize();
                double dot = look.x * dir.x + look.z * dir.z;
                if (dot > minDot) {
                    DamageSource source = elite.damageSources().mobAttack(elite);
                    if (victim.hurt(source, damage)) {
                        hitAny = true;
                        victim.knockback(knockbackStrength, -dir.x, -dir.z);
                    }
                }
            }
        }

        if (elite.level() instanceof ServerLevel serverLevel) {
            double px = elite.getX() + look.x * 1.5D;
            double py = elite.getY() + 1.2D;
            double pz = elite.getZ() + look.z * 1.5D;
            serverLevel.sendParticles(ParticleTypes.SWEEP_ATTACK, px, py, pz, isFinisher ? 2 : 1, 0.0, 0.0, 0.0, 0.0);
            if (isFinisher && hitAny) {
                serverLevel.sendParticles(ParticleTypes.CRIT, px, py, pz, 12, 0.3, 0.3, 0.3, 0.2);
            }
        }

        if (hitAny) {
            elite.playSound(isFinisher ? SoundEvents.PLAYER_ATTACK_KNOCKBACK : SoundEvents.PLAYER_ATTACK_CRIT, 1.0F, pitch);
        } else {
            elite.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 1.0F, pitch);
        }
    }

    private void faceTarget(PillagerEliteEntity elite, LivingEntity target, float maxHeadRot, float maxHeadPitch) {
        if (target == null) return;
        double dX = target.getX() - elite.getX();
        double dZ = target.getZ() - elite.getZ();
        float targetYaw = (float) (Math.atan2(dZ, dX) * (180.0D / Math.PI)) - 90.0F;
        elite.setYRot(targetYaw);
        elite.yBodyRot = targetYaw;
        elite.yHeadRot = targetYaw;
        elite.getLookControl().setLookAt(target, maxHeadRot, maxHeadPitch);
    }

    private boolean isTargetActivelyBlocking(LivingEntity target) {
        if (target == null) return false;
        return target.isBlocking()
                || (target instanceof PillagerWarriorEntity warrior && warrior.isShieldRaised());
    }

    private void initiateMeleeAttack(PillagerEliteEntity elite, LivingEntity target) {
        this.spacedOutTicks = 0;
        this.actionTicks = 0;
        this.kickConnected = false;
        elite.getNavigation().stop();
        faceTarget(elite, target, 60.0F, 60.0F);

        if (isTargetActivelyBlocking(target) && elite.getRandom().nextFloat() < 0.30F) {
            elite.setActionState(PillagerEliteEntity.ACTION_KICK);
        } else {
            elite.setActionState(PillagerEliteEntity.ACTION_ATTACK_1);
        }
    }

    private void executeKickAttack(PillagerEliteEntity elite) {
        double reach = 3.5D;
        Vec3 look = elite.getLookAngle();
        Vec3 origin = elite.position().add(0, 1.2, 0);

        AABB attackBox = elite.getBoundingBox().inflate(reach, 1.5D, reach);
        List<LivingEntity> potentialTargets = elite.level().getEntitiesOfClass(LivingEntity.class, attackBox,
                e -> e != elite && e.isAlive() && !elite.isAlliedTo(e));

        boolean hitShield = false;

        for (LivingEntity victim : potentialTargets) {
            Vec3 toTarget = victim.position().add(0, victim.getEyeHeight() * 0.5, 0).subtract(origin);
            if (toTarget.lengthSqr() <= reach * reach) {
                Vec3 dir = toTarget.normalize();
                double dot = look.x * dir.x + look.z * dir.z;
                if (dot > 0.15D) {
                    boolean isShieldGuarding = victim.isBlocking();
                    if (victim instanceof PillagerWarriorEntity warrior && warrior.isShieldRaised()) {
                        isShieldGuarding = true;
                    }

                    if (isShieldGuarding) {
                        hitShield = true;

                        if (victim instanceof Player player) {
                            ItemStack activeItem = player.getUseItem();
                            Item shieldItem = activeItem.isEmpty() ? Items.SHIELD : activeItem.getItem();
                            player.getCooldowns().addCooldown(shieldItem, 100);
                            player.stopUsingItem();
                            player.level().broadcastEntityEvent(player, (byte) 30);
                        } else if (victim instanceof PillagerWarriorEntity warrior) {
                            warrior.disableShield(200);
                        }

                        victim.hurt(elite.damageSources().mobAttack(elite), 1.0F);

                        victim.knockback(1.65D, -dir.x, -dir.z);
                        if (victim instanceof ServerPlayer sPlayer) {
                            sPlayer.hurtMarked = true;
                            sPlayer.connection.send(new ClientboundSetEntityMotionPacket(sPlayer));
                        }

                        if (elite.level() instanceof ServerLevel serverLevel) {
                            serverLevel.sendParticles(ParticleTypes.CRIT, victim.getX(), victim.getY() + 1.0D, victim.getZ(), 15, 0.3, 0.3, 0.3, 0.2);
                        }
                    }
                }
            }
        }

        this.kickConnected = hitShield;

        if (hitShield) {
            elite.playSound(SoundEvents.SHIELD_BREAK, 1.0F, 0.9F);
            elite.playSound(SoundEvents.PLAYER_ATTACK_KNOCKBACK, 1.0F, 0.8F);
        } else {
            elite.playSound(SoundEvents.PLAYER_ATTACK_WEAK, 0.9F, 1.2F);
        }
    }

    private void executeThrustDamage(PillagerEliteEntity elite) {
        double reach = 3.5D;
        Vec3 look = elite.getLookAngle();
        Vec3 lookHorizontal = new Vec3(look.x, 0.0D, look.z);
        if (lookHorizontal.lengthSqr() > 1.0E-5D) {
            lookHorizontal = lookHorizontal.normalize();
        } else {
            lookHorizontal = new Vec3(0, 0, 1);
        }
        Vec3 myPos = elite.position();

        AABB attackBox = elite.getBoundingBox().inflate(reach, 1.5D, reach);
        List<LivingEntity> potentialTargets = elite.level().getEntitiesOfClass(LivingEntity.class, attackBox,
                e -> e != elite && e.isAlive() && !elite.isAlliedTo(e));

        float damage = 11.0F;
        boolean hitAny = false;

        for (LivingEntity victim : potentialTargets) {
            Vec3 rel = victim.position().subtract(myPos);
            double forwardDist = rel.x * lookHorizontal.x + rel.z * lookHorizontal.z;
            double lateralDist = rel.x * (-lookHorizontal.z) + rel.z * lookHorizontal.x;
            double dy = Math.abs(victim.getY() - elite.getY());

            if (forwardDist >= -0.2D && forwardDist <= reach && Math.abs(lateralDist) <= 1.0D && dy <= 2.0D) {
                DamageSource source = elite.damageSources().mobAttack(elite);
                if (victim.hurt(source, damage)) {
                    hitAny = true;
                    victim.knockback(0.75D, -lookHorizontal.x, -lookHorizontal.z);
                    if (victim instanceof ServerPlayer sPlayer) {
                        sPlayer.hurtMarked = true;
                        sPlayer.connection.send(new ClientboundSetEntityMotionPacket(sPlayer));
                    }
                }
            }
        }

        if (elite.level() instanceof ServerLevel serverLevel) {
            double px = elite.getX() + lookHorizontal.x * 1.8D;
            double py = elite.getY() + 1.2D;
            double pz = elite.getZ() + lookHorizontal.z * 1.8D;
            serverLevel.sendParticles(ParticleTypes.CRIT, px, py, pz, 15, 0.3, 0.3, 0.3, 0.2);
        }

        if (hitAny) {
            elite.playSound(SoundEvents.PLAYER_ATTACK_CRIT, 1.0F, 0.75F);
        } else {
            elite.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 1.0F, 0.8F);
        }
    }

    private void moveToEngagedTarget(PillagerEliteEntity elite, LivingEntity target, double distSq, double meleeReach) {
        int slot = MeleeEngagementManager.getEngagedSlotIndex(target, elite);
        if ((slot == 2 || slot == 3) && distSq > meleeReach * meleeReach && distSq < 144.0D) {
            double dX = target.getX() - elite.getX();
            double dZ = target.getZ() - elite.getZ();
            double dist = Math.sqrt(dX * dX + dZ * dZ);
            if (dist > 0.001D) {
                double fX = dX / dist;
                double fZ = dZ / dist;
                double pX = -fZ;
                double pZ = fX;
                double side = (slot == 2) ? 1.0D : -1.0D;
                double flankX = target.getX() - (fX * 2.0D) + (pX * side * 4.0D);
                double flankZ = target.getZ() - (fZ * 2.0D) + (pZ * side * 4.0D);
                elite.getNavigation().moveTo(flankX, target.getY(), flankZ, 1.25D);
                return;
            }
        }
        elite.getNavigation().moveTo(target, 1.25D);
    }

    public void addAdditionalSaveData(CompoundTag compound) {
        compound.putInt("CrossbowStock", this.crossbowStock);
        compound.putInt("CrossbowCooldown", this.crossbowCooldownTicks);
    }

    public void readAdditionalSaveData(CompoundTag compound) {
        if (compound.contains("CrossbowStock")) {
            this.crossbowStock = compound.getInt("CrossbowStock");
        }
        if (compound.contains("CrossbowCooldown")) {
            this.crossbowCooldownTicks = compound.getInt("CrossbowCooldown");
        }
    }
}
