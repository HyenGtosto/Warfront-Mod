package com.warfront.entity;

import com.warfront.ai.MeleeEngagementManager;
import com.warfront.entity.ai.goal.EliteDuelCombatController;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.level.Level;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;

/**
 * Pillager Elite — 1v1 Melee Specialist & Duelist for the Pillager Conqueror faction.
 * Wields a two-handed greatsword, deflects projectiles, and uses a repeating crossbow
 * for distance punishment with a 3-stock randomized depletion mechanic.
 * Scale: 2.5+ blocks tall.
 */
public class PillagerEliteEntity extends AbstractWarfrontPillager {

    // Action state constants
    public static final byte ACTION_IDLE = 0;
    public static final byte ACTION_UNSHEATHE = 1;
    public static final byte ACTION_STANCE_SWORD = 2;
    public static final byte ACTION_ATTACK_1 = 3;
    public static final byte ACTION_SHEATHE = 4;
    public static final byte ACTION_SWORD_TO_XBOW = 5;
    public static final byte ACTION_STANCE_XBOW = 6;
    public static final byte ACTION_SHOOT_XBOW = 7;
    public static final byte ACTION_XBOW_TO_SWORD = 8;
    public static final byte ACTION_BLOCK = 9;
    public static final byte ACTION_ATTACK_2 = 10;
    public static final byte ACTION_ATTACK_3 = 11;
    public static final byte ACTION_ATTACK_4 = 12;
    public static final byte ACTION_KICK = 13;
    public static final byte ACTION_STAB_WINDUP = 14;
    public static final byte ACTION_STAB_CHARGE = 15;
    public static final byte ACTION_STAB_THRUST = 16;

    // Animation durations in ticks (20 TPS)
    public static final int UNSHEATHE_TICKS = 31;         // 1.5417s
    public static final int UNSHEATHE_GRAB_TICK = 10;      // Frame where sword is drawn from back
    public static final int ATTACK_1_TICKS = 16;          // 0.7917s
    public static final int ATTACK_1_DAMAGE_TICK = 8;     // 0.4000s
    public static final int ATTACK_1_LINK_TICK = 12;      // Frame to chain into Attack 2
    public static final int ATTACK_2_TICKS = 20;          // 1.0000s
    public static final int ATTACK_2_DAMAGE_TICK = 9;     // 0.4700s (User spec)
    public static final int ATTACK_2_LINK_TICK = 13;      // Frame to chain into Attack 3
    public static final int ATTACK_3_TICKS = 20;          // 1.0000s
    public static final int ATTACK_3_DAMAGE_TICK = 9;     // 0.4600s (User spec)
    public static final int ATTACK_3_LINK_TICK = 13;      // Frame to chain into Attack 4
    public static final int ATTACK_4_TICKS = 20;          // 1.0000s
    public static final int ATTACK_4_DAMAGE_TICK = 12;    // 0.6000s (User spec)
    public static final int ATTACK_4_RECOVERY_TICKS = 24; // Enforced recovery freeze after finisher
    public static final int KICK_TICKS = 20;              // 1.0000s
    public static final int KICK_DAMAGE_TICK = 12;        // 0.6000s (User spec contact frame)
    public static final int KICK_WHIFF_COOLDOWN = 35;      // 1.7500s vulnerability freeze on whiff
    public static final int KICK_SUCCESS_COOLDOWN = 10;    // 0.5000s recovery on successful shield break
    public static final int STAB_WINDUP_TICKS = 10;       // 0.5000s (Telegraph & tracking)
    public static final int STAB_CHARGE_MAX_TICKS = 25;   // 1.2500s max sprint duration
    public static final int STAB_THRUST_TICKS = 15;       // 0.7500s
    public static final int STAB_THRUST_DAMAGE_TICK = 4;  // 0.2000s (User spec contact frame)
    public static final int SHEATHE_TICKS = 30;           // 1.5000s
    public static final int SHEATHE_INSERT_TICK = 20;     // Frame where sword enters sheathe
    public static final int SWORD_TO_XBOW_TICKS = 21;     // 1.0417s
    public static final int SWORD_TO_XBOW_SWAP_TICK = 10; // Frame where xbow becomes active
    public static final int SHOOT_XBOW_TICKS = 32;        // 1.6000s (Fires at 12, 18, 24)
    public static final int XBOW_TO_SWORD_TICKS = 20;     // 1.0000s
    public static final int XBOW_TO_SWORD_SWAP_TICK = 10; // Frame where xbow holsters back to sword
    public static final int BLOCK_TICKS = 11;             // 0.5417s (Active deflection 2..8)

    // Directional attack arcs in degrees (frontal cone angle)
    public static final float ATTACK_1_ARC_DEGREES = 110.0F;
    public static final float ATTACK_2_ARC_DEGREES = 150.0F;
    public static final float ATTACK_3_ARC_DEGREES = 80.0F;
    public static final float ATTACK_4_ARC_DEGREES = 40.0F;
    public static final float STAB_ARC_DEGREES = 60.0F;

    private static final EntityDataAccessor<Byte> ACTION_STATE =
            SynchedEntityData.defineId(PillagerEliteEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Boolean> SWORD_DRAWN =
            SynchedEntityData.defineId(PillagerEliteEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> CROSSBOW_DRAWN =
            SynchedEntityData.defineId(PillagerEliteEntity.class, EntityDataSerializers.BOOLEAN);

    // Animation definitions
    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop("idle");
    private static final RawAnimation WALK = RawAnimation.begin().thenLoop("walk");
    private static final RawAnimation RUN = RawAnimation.begin().thenLoop("run");
    private static final RawAnimation UNSHEATHE_SWORD = RawAnimation.begin().thenPlay("unsheathe_sword");
    private static final RawAnimation STANCE_TWO_HANDED = RawAnimation.begin().thenLoop("stance_two_handed");
    private static final RawAnimation ATTACK_1 = RawAnimation.begin().thenPlay("attack_1");
    private static final RawAnimation ATTACK_2 = RawAnimation.begin().thenPlay("attack_2");
    private static final RawAnimation ATTACK_3 = RawAnimation.begin().thenPlay("attack_3");
    private static final RawAnimation ATTACK_4 = RawAnimation.begin().thenPlay("attack_4");
    private static final RawAnimation KICK = RawAnimation.begin().thenPlay("kick");
    private static final RawAnimation STAB_WINDUP = RawAnimation.begin().thenPlay("stab_windup");
    private static final RawAnimation STAB_CHARGE = RawAnimation.begin().thenLoop("stab_charge");
    private static final RawAnimation STAB_THRUST = RawAnimation.begin().thenPlay("stab_thrust");
    private static final RawAnimation SHEATHE_SWORD = RawAnimation.begin().thenPlay("sheathe_sword");
    private static final RawAnimation SWORD_TO_CROSSBOW = RawAnimation.begin().thenPlay("sword_to_crossbow");
    private static final RawAnimation STANCE_CROSSBOW = RawAnimation.begin().thenLoop("stance_crossbow");
    private static final RawAnimation SHOOT_CROSSBOW = RawAnimation.begin().thenPlay("shoot_crossbow");
    private static final RawAnimation CROSSBOW_TO_SWORD = RawAnimation.begin().thenPlay("crossbow_to_sword");
    private static final RawAnimation BLOCK = RawAnimation.begin().thenPlay("block");

    // Combat state machine & client animation reset tracking
    private byte lastActionState = ACTION_IDLE;
    private final EliteDuelCombatController duelCombat = new EliteDuelCombatController();

    public PillagerEliteEntity(EntityType<? extends AbstractIllager> entityType, Level level) {
        super(entityType, level);
        this.xpReward = 20;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 50.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.22D)
                .add(Attributes.ATTACK_DAMAGE, 8.0D) // Base damage 8 as requested
                .add(Attributes.ARMOR, 8.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.75D)
                .add(Attributes.FOLLOW_RANGE, 32.0D)
                .add(Attributes.STEP_HEIGHT, 0.6D);
    }

    @Override
    public float maxUpStep() {
        byte state = getActionState();
        if (state == ACTION_STAB_CHARGE || state == ACTION_STAB_THRUST) {
            return 1.0625F; // 1 full block + carpet/snow layer allowance during charge
        }
        return super.maxUpStep();
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(ACTION_STATE, ACTION_IDLE);
        builder.define(SWORD_DRAWN, false);
        builder.define(CROSSBOW_DRAWN, false);
    }

    public byte getActionState() {
        return this.entityData.get(ACTION_STATE);
    }

    public void setActionState(byte state) {
        this.entityData.set(ACTION_STATE, state);
    }

    public boolean isSwordDrawn() {
        return this.entityData.get(SWORD_DRAWN);
    }

    public void setSwordDrawn(boolean drawn) {
        this.entityData.set(SWORD_DRAWN, drawn);
    }

    public boolean isCrossbowDrawn() {
        return this.entityData.get(CROSSBOW_DRAWN);
    }

    public void setCrossbowDrawn(boolean drawn) {
        this.entityData.set(CROSSBOW_DRAWN, drawn);
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(0, new FloatGoal(this));

        // Idle goals: strictly suppressed during combat so they never hijack rotation or movement
        this.goalSelector.addGoal(8, new WaterAvoidingRandomStrollGoal(this, 1.0D) {
            @Override
            public boolean canUse() {
                return !PillagerEliteEntity.this.isAggressive() && PillagerEliteEntity.this.getTarget() == null && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return !PillagerEliteEntity.this.isAggressive() && PillagerEliteEntity.this.getTarget() == null && super.canContinueToUse();
            }
        });
        this.goalSelector.addGoal(9, new LookAtPlayerGoal(this, Player.class, 8.0F) {
            @Override
            public boolean canUse() {
                return !PillagerEliteEntity.this.isAggressive() && PillagerEliteEntity.this.getTarget() == null && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return !PillagerEliteEntity.this.isAggressive() && PillagerEliteEntity.this.getTarget() == null && super.canContinueToUse();
            }
        });
        this.goalSelector.addGoal(10, new RandomLookAroundGoal(this) {
            @Override
            public boolean canUse() {
                return !PillagerEliteEntity.this.isAggressive() && PillagerEliteEntity.this.getTarget() == null && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return !PillagerEliteEntity.this.isAggressive() && PillagerEliteEntity.this.getTarget() == null && super.canContinueToUse();
            }
        });

        this.targetSelector.addGoal(1, new HurtByTargetGoal(this, Raider.class).setAlertOthers());
        this.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Player.class, true));
        this.targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(this, AbstractVillager.class, true));
        this.targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(this, IronGolem.class, true));
        this.targetSelector.addGoal(4, new NearestAttackableTargetGoal<>(this, Monster.class, 10, true, false,
                target -> !AlliedFactionHelper.isAllied(this, target)));
    }

    @Override
    public void aiStep() {
        super.aiStep();
        this.duelCombat.tickCombat(this);
    }

    /**
     * Intercepts incoming damage. If projectile damage arrives while blocking (or during deflect window),
     * negates 100% of damage, reflects the projectile, and plays metallic sparks.
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.duelCombat.tryBlockIncomingProjectile(this, source)) {
            return false;
        }
        boolean hurt = super.hurt(source, amount);
        if (hurt && !this.level().isClientSide) {
            if (this.getTarget() == null && source.getEntity() instanceof LivingEntity attacker && !AlliedFactionHelper.isAllied(this, attacker)) {
                this.setTarget(attacker);
            }
            MeleeEngagementManager.onDirectMeleeHitByPlayer(source, this, true);
        }
        return hurt;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, CONTROLLER_MOVEMENT, 4, this::movementPredicate));
        controllers.add(new AnimationController<>(this, CONTROLLER_COMBAT, 2, this::actionPredicate));
    }

    private PlayState movementPredicate(AnimationState<PillagerEliteEntity> state) {
        byte action = getActionState();

        // During steerable charged sprint, drive the legs with RUN at 2.3x playback speed
        if (action == ACTION_STAB_CHARGE) {
            state.getController().setAnimationSpeed(2.3D);
            return state.setAndContinue(RUN);
        }

        // Neutral 1.0x animation playback speed for all other states
        state.getController().setAnimationSpeed(1.0D);

        boolean isAttacking = (action == ACTION_ATTACK_1 || action == ACTION_ATTACK_2 || action == ACTION_ATTACK_3 || action == ACTION_ATTACK_4 || action == ACTION_KICK
                || action == ACTION_STAB_WINDUP || action == ACTION_STAB_THRUST);

        boolean isMoving = state.isMoving()
                || this.walkAnimation.isMoving()
                || this.walkAnimation.speed() > 0.001F
                || state.getLimbSwingAmount() > 0.001F
                || (this.getDeltaMovement().horizontalDistanceSqr() > 0.00005D)
                || (this.getX() != this.xo || this.getZ() != this.zo);

        if (isMoving && !isAttacking) {
            if (this.isSprinting() || this.isAggressive() || (this.getTarget() != null && this.getTarget().isAlive())) {
                return state.setAndContinue(RUN);
            }
            return state.setAndContinue(WALK);
        }

        // When committed into an attack, yield movement controller so it does not contend for arm/body bones
        if (isAttacking) {
            state.getController().stop();
            return PlayState.STOP;
        }

        // When stationary or during non-attack actions:
        if (action == ACTION_STANCE_XBOW || action == ACTION_SHOOT_XBOW) {
            return state.setAndContinue(STANCE_CROSSBOW);
        }
        if (action == ACTION_STANCE_SWORD && isSwordDrawn()) {
            return state.setAndContinue(STANCE_TWO_HANDED);
        }
        return state.setAndContinue(IDLE);
    }

    private static boolean isAttackAction(byte action) {
        return action == ACTION_ATTACK_1 || action == ACTION_ATTACK_2 || action == ACTION_ATTACK_3 || action == ACTION_ATTACK_4;
    }

    private PlayState actionPredicate(AnimationState<PillagerEliteEntity> state) {
        byte action = getActionState();
        if (action != this.lastActionState) {
            boolean isComboChain = isAttackAction(this.lastActionState) && isAttackAction(action);
            if (isComboChain) {
                state.getController().transitionLength(0);
            } else {
                state.getController().transitionLength(2);
            }
            state.getController().forceAnimationReset();
            this.lastActionState = action;
        }

        switch (action) {
            case ACTION_UNSHEATHE:
                return state.setAndContinue(UNSHEATHE_SWORD);
            case ACTION_ATTACK_1:
                return state.setAndContinue(ATTACK_1);
            case ACTION_ATTACK_2:
                return state.setAndContinue(ATTACK_2);
            case ACTION_ATTACK_3:
                return state.setAndContinue(ATTACK_3);
            case ACTION_ATTACK_4:
                return state.setAndContinue(ATTACK_4);
            case ACTION_KICK:
                return state.setAndContinue(KICK);
            case ACTION_STAB_WINDUP:
                return state.setAndContinue(STAB_WINDUP);
            case ACTION_STAB_CHARGE:
                return state.setAndContinue(STAB_CHARGE);
            case ACTION_STAB_THRUST:
                return state.setAndContinue(STAB_THRUST);
            case ACTION_SHEATHE:
                return state.setAndContinue(SHEATHE_SWORD);
            case ACTION_BLOCK:
                return state.setAndContinue(BLOCK);
            case ACTION_SWORD_TO_XBOW:
                return state.setAndContinue(SWORD_TO_CROSSBOW);
            case ACTION_SHOOT_XBOW:
                return state.setAndContinue(SHOOT_CROSSBOW);
            case ACTION_XBOW_TO_SWORD:
                return state.setAndContinue(CROSSBOW_TO_SWORD);
            case ACTION_STANCE_SWORD:
                return state.setAndContinue(STANCE_TWO_HANDED);
            case ACTION_STANCE_XBOW:
                return state.setAndContinue(STANCE_CROSSBOW);
            default:
                state.getController().stop();
                return PlayState.STOP;
        }
    }

    @Override
    public void setTarget(LivingEntity target) {
        if (target != null && AlliedFactionHelper.isAllied(this, target)) {
            return;
        }
        LivingEntity oldTarget = this.getTarget();
        if (oldTarget != null && !oldTarget.equals(target)) {
            MeleeEngagementManager.releaseSlot(oldTarget, this);
        }
        super.setTarget(target);
    }

    @Override
    public void die(DamageSource damageSource) {
        super.die(damageSource);
        MeleeEngagementManager.onMobDied(this.getTarget(), this);
    }

    @Override
    public void remove(Entity.RemovalReason reason) {
        super.remove(reason);
        MeleeEngagementManager.releaseAll(this);
    }

    @Override
    public void addAdditionalSaveData(CompoundTag compound) {
        super.addAdditionalSaveData(compound);
        compound.putByte("ActionState", getActionState());
        compound.putBoolean("SwordDrawn", isSwordDrawn());
        compound.putBoolean("CrossbowDrawn", isCrossbowDrawn());
        this.duelCombat.addAdditionalSaveData(compound);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag compound) {
        super.readAdditionalSaveData(compound);
        if (compound.contains("ActionState")) {
            setActionState(compound.getByte("ActionState"));
        }
        if (compound.contains("SwordDrawn")) {
            setSwordDrawn(compound.getBoolean("SwordDrawn"));
        }
        if (compound.contains("CrossbowDrawn")) {
            setCrossbowDrawn(compound.getBoolean("CrossbowDrawn"));
        }
        this.duelCombat.readAdditionalSaveData(compound);
    }
}
