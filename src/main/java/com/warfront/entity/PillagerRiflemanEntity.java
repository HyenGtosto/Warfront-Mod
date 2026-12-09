package com.warfront.entity;

import com.warfront.ai.goal.ArcticSniperHuntGoal;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.control.BodyRotationControl;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.EnumSet;
import java.util.List;

/**
 * Pillager Rifleman — Elite marksman armed with a bolt-action Mauser 98 rifle and bayonet.
 * Features an internal 5-round magazine, bolt cycling between shots, tactical reloading,
 * close-quarters bayonet strikes, and high-velocity armor-piercing ballistics.
 */
public class PillagerRiflemanEntity extends AbstractWarfrontPillager implements RangedAttackMob {

    public static final byte STATE_IDLE = 0;
    public static final byte STATE_IDLE_TO_AIM = 1;
    public static final byte STATE_AIMING = 2;
    public static final byte STATE_SHOOTING = 3;
    public static final byte STATE_BOLT_CYCLE = 4;
    public static final byte STATE_RELOADING = 5;
    public static final byte STATE_BAYONET_STAB = 6;
    public static final byte STATE_AIM_TO_IDLE = 7;
    public static final byte STATE_IDLE_TO_CROUCH = 8;
    public static final byte STATE_CROUCH_STANCE = 9;
    public static final byte STATE_CROUCH_SHOOT = 10;
    public static final byte STATE_CROUCH_BOLT_CYCLE = 11;
    public static final byte STATE_CROUCH_TO_IDLE = 12;

    public static final int MAX_AMMO = 5;
    public static final double MAX_STANDARD_ENGAGE_RANGE = 32.0D;

    private static final EntityDataAccessor<Byte> COMBAT_STATE =
            SynchedEntityData.defineId(PillagerRiflemanEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Integer> CURRENT_AMMO =
            SynchedEntityData.defineId(PillagerRiflemanEntity.class, EntityDataSerializers.INT);

    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop("idle");
    private static final RawAnimation WALK = RawAnimation.begin().thenLoop("walk");
    private static final RawAnimation RUN = RawAnimation.begin().thenLoop("run");
    private static final RawAnimation COMBAT_STANCE = RawAnimation.begin().thenLoop("combat_stance");
    private static final RawAnimation IDLE_TO_AIM = RawAnimation.begin().thenPlayAndHold("idle_to_aim");
    private static final RawAnimation AIMING = RawAnimation.begin().thenLoop("aiming");
    private static final RawAnimation SHOOT = RawAnimation.begin().thenPlayAndHold("shoot");
    private static final RawAnimation COCK_BOLT = RawAnimation.begin().thenPlayAndHold("cock_bolt");
    private static final RawAnimation RELOAD = RawAnimation.begin().thenPlayAndHold("reload");
    private static final RawAnimation BAYONET_STAB = RawAnimation.begin().thenPlayAndHold("bayonet_stab");
    private static final RawAnimation AIM_TO_IDLE = RawAnimation.begin().thenPlayAndHold("aim_to_idle");
    private static final RawAnimation IDLE_TO_CROUCH = RawAnimation.begin().thenPlayAndHold("idle_to_crouch");
    private static final RawAnimation CROUCH_STANCE = RawAnimation.begin().thenLoop("crouch_stance");
    private static final RawAnimation CROUCH_SHOOT = RawAnimation.begin().thenPlayAndHold("crouch_shoot");
    private static final RawAnimation CROUCH_COCK_BOLT = RawAnimation.begin().thenPlayAndHold("crouch_cock_bolt");
    private static final RawAnimation CROUCH_TO_IDLE = RawAnimation.begin().thenPlayAndHold("crouch_to_idle");

    private byte lastCombatState = STATE_IDLE;
    private EntityTerrainVariant lastClientTerrainVariant = EntityTerrainVariant.STANDARD;
    private RiflemanAttackGoal attackGoal;
    private ArcticSniperHuntGoal arcticSniperGoal;

    public PillagerRiflemanEntity(EntityType<? extends AbstractIllager> entityType, Level level) {
        super(entityType, level);
        this.xpReward = 12;
    }

    @Override
    protected boolean usesTerrainVariant() {
        return true;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 24.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.22D)
                .add(Attributes.ATTACK_DAMAGE, 6.0D) // Bayonet strike damage
                .add(Attributes.ARMOR, 6.0D)
                .add(Attributes.FOLLOW_RANGE, 28.0D);
    }

    public boolean isTowerSniper() {
        return this.getPersistentData().getBoolean("warfront_stationary_sniper")
                || this.getTags().contains("warfront_tower_sniper");
    }

    public boolean isArcticHuntSniper() {
        return this.getPersistentData().getBoolean("warfront_arctic_sniper")
                || this.getTags().contains("warfront_arctic_sniper");
    }

    public boolean hasArcticSniperGoal() {
        return this.arcticSniperGoal != null;
    }

    public boolean isCrouchedCombatState(byte state) {
        return state >= STATE_IDLE_TO_CROUCH && state <= STATE_CROUCH_TO_IDLE;
    }

    public void installArcticSniperGoal(ArcticSniperHuntGoal goal) {
        this.goalSelector.getAvailableGoals().removeIf(w -> {
            Goal g = w.getGoal();
            return g instanceof RiflemanAttackGoal
                    || g instanceof ArcticSniperHuntGoal
                    || g instanceof Raider.HoldGroundAttackGoal
                    || g instanceof WaterAvoidingRandomStrollGoal
                    || g instanceof RandomStrollGoal
                    || g instanceof LookAtPlayerGoal
                    || g instanceof RandomLookAroundGoal
                    || "LongDistancePatrolGoal".equals(g.getClass().getSimpleName())
                    || "PathfindToRaidGoal".equals(g.getClass().getSimpleName())
                    || "RaiderMoveThroughVillageGoal".equals(g.getClass().getSimpleName());
        });
        this.targetSelector.getAvailableGoals().removeIf(w -> {
            Goal g = w.getGoal();
            return g instanceof HurtByTargetGoal || g instanceof DynamicRangeTargetGoal;
        });
        this.attackGoal = null;
        this.arcticSniperGoal = goal;
        this.goalSelector.addGoal(2, goal);
        this.setTarget(null);
        this.setAggressive(false);
        this.setSprinting(false);
        this.setCombatState(STATE_IDLE);
    }

    public double getMaxEngageRange() {
        if (isTowerSniper() || isArcticHuntSniper()) {
            return Math.max(MAX_STANDARD_ENGAGE_RANGE, this.getAttributeValue(Attributes.FOLLOW_RANGE));
        }
        return MAX_STANDARD_ENGAGE_RANGE;
    }

    private static boolean isStationaryCombatState(byte state) {
        return state == STATE_IDLE_TO_AIM
                || state == STATE_AIMING
                || state == STATE_SHOOTING
                || state == STATE_BAYONET_STAB
                || state == STATE_IDLE_TO_CROUCH
                || state == STATE_CROUCH_STANCE
                || state == STATE_CROUCH_SHOOT
                || state == STATE_CROUCH_BOLT_CYCLE
                || state == STATE_CROUCH_TO_IDLE;
    }

    @Override
    protected BodyRotationControl createBodyControl() {
        return new BodyRotationControl(this) {
            @Override
            public void clientTick() {
                if (isStationaryCombatState(getCombatState())) {
                    yBodyRot = getYRot();
                    yHeadRot = getYRot();
                } else {
                    super.clientTick();
                }
            }
        };
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(COMBAT_STATE, STATE_IDLE);
        builder.define(CURRENT_AMMO, MAX_AMMO);
    }

    public byte getCombatState() {
        return this.entityData.get(COMBAT_STATE);
    }

    public void setCombatState(byte state) {
        this.entityData.set(COMBAT_STATE, state);
    }

    public int getAmmo() {
        return this.entityData.get(CURRENT_AMMO);
    }

    public void setAmmo(int ammo) {
        this.entityData.set(CURRENT_AMMO, Math.clamp(ammo, 0, MAX_AMMO));
    }

    /**
     * Governs bone visibility in PillagerRiflemanModel:
     * When true (during bolt cocking & reloading), real arm parts are hidden and dummy_right_arm is visible.
     */
    public boolean isUsingDummyArm() {
        byte s = getCombatState();
        return s == STATE_BOLT_CYCLE || s == STATE_RELOADING || s == STATE_CROUCH_BOLT_CYCLE;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag compound) {
        super.addAdditionalSaveData(compound);
        compound.putInt("CurrentAmmo", getAmmo());
        compound.putByte("CombatState", getCombatState());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag compound) {
        super.readAdditionalSaveData(compound);
        if (compound.contains("CurrentAmmo")) {
            setAmmo(compound.getInt("CurrentAmmo"));
        }
        if (compound.contains("CombatState")) {
            setCombatState(compound.getByte("CombatState"));
        }
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        boolean hurtResult = super.hurt(source, amount);
        if (hurtResult && amount > 0.0F && !this.level().isClientSide) {
            if (this.getPersistentData().getBoolean("warfront_deck_contained")
                    && (this.isInWater() || this.isUnderWater())) {
                return true;
            }
            Entity attacker = source.getEntity();
            if (this.arcticSniperGoal != null) {
                this.arcticSniperGoal.onHurt(source, amount, attacker);
            } else if (this.attackGoal != null) {
                this.attackGoal.onHurt(source, amount, attacker);
            }
        }
        return hurtResult;
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (!this.level().isClientSide && this.arcticSniperGoal == null && !isArcticHuntSniper()) {
            LivingEntity target = this.getTarget();
            boolean hasTarget = target != null && target.isAlive();
            this.setAggressive(hasTarget);
            byte combatState = getCombatState();
            boolean retreating = hasTarget
                    && (combatState == STATE_BOLT_CYCLE || combatState == STATE_RELOADING || combatState == STATE_AIM_TO_IDLE)
                    && this.distanceToSqr(target) < 144.0D;
            this.setSprinting(hasTarget && (combatState == STATE_IDLE || retreating) && (this.getDeltaMovement().horizontalDistanceSqr() > 0.005D));
        }
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.attackGoal = new RiflemanAttackGoal(this, 1.0D, (float) MAX_STANDARD_ENGAGE_RANGE);
        this.goalSelector.addGoal(2, this.attackGoal);
        this.goalSelector.addGoal(3, new Raider.HoldGroundAttackGoal(this, 10.0F));
        this.goalSelector.addGoal(8, new WaterAvoidingRandomStrollGoal(this, 1.0D));
        this.goalSelector.addGoal(9, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(10, new RandomLookAroundGoal(this));

        this.targetSelector.addGoal(1, new HurtByTargetGoal(this, Raider.class).setAlertOthers());
        this.targetSelector.addGoal(2, new DynamicRangeTargetGoal<>(this, Player.class, true));
        this.targetSelector.addGoal(3, new DynamicRangeTargetGoal<>(this, AbstractVillager.class, true));
        this.targetSelector.addGoal(3, new DynamicRangeTargetGoal<>(this, IronGolem.class, true));
        this.targetSelector.addGoal(4, new DynamicRangeTargetGoal<>(this, Monster.class, 10, true, false,
                target -> !AlliedFactionHelper.isAllied(this, target)));
    }

    @Override
    public void performRangedAttack(LivingEntity target, float distanceFactor) {
        fireRifleShot(target, 0.15F, false, false);
    }

    public Vec3 getShotOriginEyePos(boolean crouched) {
        return new Vec3(this.getX(), this.getEyeY() - (crouched ? 0.35D : 0.0D), this.getZ());
    }

    public void fireRifleShot(LivingEntity target, float inaccuracy, boolean arcticShot, boolean crouched) {
        if (isRiflemanInLineOfSight(target, crouched)) {
            return;
        }

        RifleBulletEntity bullet = new RifleBulletEntity(this.level(), this);
        double spawnY = this.getEyeY() - (crouched ? 0.35D : 0.1D);
        bullet.setPos(this.getX(), spawnY, this.getZ());
        double dX = target.getX() - this.getX();
        double dY = target.getY(0.5D) - bullet.getY();
        double dZ = target.getZ() - this.getZ();

        bullet.shoot(dX, dY, dZ, 4.8F, inaccuracy);

        // Punchy gunshot audio: amplified for long-range arctic sniper encounters
        float explodeVol = arcticShot ? 3.2F : 1.8F;
        float crackVol = arcticShot ? 2.4F : 1.0F;
        this.level().playSound(null, this.blockPosition(), SoundEvents.GENERIC_EXPLODE.value(), SoundSource.HOSTILE, explodeVol, 1.8F);
        this.level().playSound(null, this.blockPosition(), SoundEvents.CROSSBOW_SHOOT, SoundSource.HOSTILE, crackVol, 0.6F);

        if (this.level() instanceof ServerLevel sl) {
            Vec3 origin = getShotOriginEyePos(crouched);
            Vec3 lookDir = new Vec3(dX, dY, dZ);
            if (lookDir.lengthSqr() > 1.0E-4D) {
                lookDir = lookDir.normalize();
            } else {
                lookDir = this.getLookAngle();
            }
            Vec3 muzzlePos = origin.add(lookDir.scale(0.8D));
            for (ServerPlayer sp : sl.players()) {
                if (sp.distanceToSqr(muzzlePos.x, muzzlePos.y, muzzlePos.z) <= 96.0D * 96.0D) {
                    sl.sendParticles(sp, ParticleTypes.SMALL_FLAME, true, muzzlePos.x, muzzlePos.y, muzzlePos.z, 2, 0.05, 0.05, 0.05, 0.02);
                    sl.sendParticles(sp, ParticleTypes.CAMPFIRE_COSY_SMOKE, true, muzzlePos.x, muzzlePos.y, muzzlePos.z, 3, 0.05, 0.05, 0.05, 0.01);
                    if (arcticShot) {
                        sl.sendParticles(sp, ParticleTypes.SNOWFLAKE, true, muzzlePos.x, muzzlePos.y, muzzlePos.z, 4, 0.1, 0.08, 0.1, 0.03);
                    }
                }
            }
        }

        this.level().addFreshEntity(bullet);
    }

    /**
     * Line of Fire Safety: checks if another allied Rifleman or Pillager is in direct line of fire.
     */
    public boolean isRiflemanInLineOfSight(LivingEntity target) {
        return isRiflemanInLineOfSight(target, false);
    }

    public boolean isRiflemanInLineOfSight(LivingEntity target, boolean crouched) {
        if (target == null || !target.isAlive() || isUnderOffensiveOrder()) return false;

        Vec3 start = getShotOriginEyePos(crouched);
        Vec3 end = new Vec3(target.getX(), target.getY(0.5D), target.getZ());
        Vec3 rayVec = end.subtract(start);
        double distTarget = rayVec.length();
        if (distTarget < 0.2D) return false;

        Vec3 rayDir = rayVec.normalize();
        AABB corridorBox = this.getBoundingBox().expandTowards(rayVec).inflate(1.5D);

        List<LivingEntity> fellows = this.level().getEntitiesOfClass(
                LivingEntity.class,
                corridorBox,
                other -> other != this && other.isAlive() && AlliedFactionHelper.isAllied(this, other) && !(other instanceof PillagerIroncladEntity)
        );

        for (LivingEntity other : fellows) {
            Vec3 toOther = other.getBoundingBox().getCenter().subtract(start);
            double projection = toOther.dot(rayDir);
            if (projection <= 0.2D || projection >= distTarget - 0.4D) continue;

            AABB inflatedBox = other.getBoundingBox().inflate(0.35D, 0.25D, 0.35D);
            if (inflatedBox.clip(start, end).isPresent() || inflatedBox.contains(start)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, CONTROLLER_MOVEMENT, 4, this::movementPredicate));
        controllers.add(new AnimationController<>(this, CONTROLLER_COMBAT, 2, this::attackPredicate));
    }

    private PlayState movementPredicate(AnimationState<PillagerRiflemanEntity> state) {
        EntityTerrainVariant variant = getTerrainVariant();
        if (variant != this.lastClientTerrainVariant) {
            state.getController().forceAnimationReset();
            this.lastClientTerrainVariant = variant;
        }

        byte combatState = getCombatState();
        // Cede bone control completely during stationary full-body combat actions
        if (isStationaryCombatState(combatState)) {
            return PlayState.STOP;
        }

        boolean isMoving = state.isMoving()
                || this.walkAnimation.isMoving()
                || this.walkAnimation.speed() > 0.001F
                || state.getLimbSwingAmount() > 0.001F
                || (this.getDeltaMovement().horizontalDistanceSqr() > 0.00005D)
                || (this.getX() != this.xo || this.getZ() != this.zo);

        if (isMoving) {
            if (this.isSprinting()
                    || (this.isAggressive() && combatState == STATE_IDLE)
                    || (this.getTarget() != null && this.getTarget().isAlive() && combatState == STATE_IDLE)) {
                return state.setAndContinue(RUN);
            }
            return state.setAndContinue(WALK);
        }

        if (combatState == STATE_BOLT_CYCLE || combatState == STATE_RELOADING) {
            return state.setAndContinue(COMBAT_STANCE);
        }
        return state.setAndContinue(IDLE);
    }

    private PlayState attackPredicate(AnimationState<PillagerRiflemanEntity> state) {
        EntityTerrainVariant variant = getTerrainVariant();
        if (variant != this.lastClientTerrainVariant) {
            state.getController().forceAnimationReset();
            this.lastClientTerrainVariant = variant;
        }

        byte s = getCombatState();
        if (s != this.lastCombatState) {
            state.getController().forceAnimationReset();
            this.lastCombatState = s;
        }
        state.getController().setAnimationSpeed(
                ((s == STATE_RELOADING || s == STATE_BOLT_CYCLE || s == STATE_CROUCH_BOLT_CYCLE) && isUnderOffensiveOrder()) ? (4.0D / 3.0D) : 1.0D
        );
        if (s == STATE_IDLE) {
            return PlayState.STOP;
        }

        return switch (s) {
            case STATE_IDLE_TO_AIM -> state.setAndContinue(IDLE_TO_AIM);
            case STATE_AIMING -> state.setAndContinue(AIMING);
            case STATE_SHOOTING -> state.setAndContinue(SHOOT);
            case STATE_BOLT_CYCLE -> state.setAndContinue(COCK_BOLT);
            case STATE_RELOADING -> state.setAndContinue(RELOAD);
            case STATE_BAYONET_STAB -> state.setAndContinue(BAYONET_STAB);
            case STATE_AIM_TO_IDLE -> state.setAndContinue(AIM_TO_IDLE);
            case STATE_IDLE_TO_CROUCH -> state.setAndContinue(IDLE_TO_CROUCH);
            case STATE_CROUCH_STANCE -> state.setAndContinue(CROUCH_STANCE);
            case STATE_CROUCH_SHOOT -> state.setAndContinue(CROUCH_SHOOT);
            case STATE_CROUCH_BOLT_CYCLE -> state.setAndContinue(CROUCH_COCK_BOLT);
            case STATE_CROUCH_TO_IDLE -> state.setAndContinue(CROUCH_TO_IDLE);
            default -> PlayState.STOP;
        };
    }

    @Override
    public AbstractIllager.IllagerArmPose getArmPose() {
        byte s = getCombatState();
        if (s == STATE_AIMING || s == STATE_SHOOTING || s == STATE_IDLE_TO_AIM
                || s == STATE_IDLE_TO_CROUCH || s == STATE_CROUCH_STANCE || s == STATE_CROUCH_SHOOT) {
            return AbstractIllager.IllagerArmPose.CROSSBOW_HOLD;
        }
        if (s == STATE_RELOADING || s == STATE_BOLT_CYCLE || s == STATE_CROUCH_BOLT_CYCLE) {
            return AbstractIllager.IllagerArmPose.CROSSBOW_CHARGE;
        }
        return AbstractIllager.IllagerArmPose.NEUTRAL;
    }

    /**
     * AI Goal coordinating sniper spacing, aiming transitions, bolt cycling, reloading increments,
     * bayonet close-quarters defense, and out-of-combat magazine top-offs.
     */
    static class RiflemanAttackGoal extends Goal {
        private static final int BASE_BOLT_TICKS = 20;
        private static final int FAST_BOLT_TICKS = 15;
        private static final int BASE_RELOAD_TICKS = 120;
        private static final int FAST_RELOAD_TICKS = 90;
        private static final int[] BASE_BULLET_TICKS = {23, 43, 63, 83, 103};
        private static final int[] FAST_BULLET_TICKS = {17, 32, 47, 62, 77};

        private final PillagerRiflemanEntity mob;
        private final double speedModifier;
        private final float attackRadius;
        private int attackPhaseTicks = 0;
        private int currentPhase = STATE_IDLE;
        private int seeTime = 0;
        private int repositionCooldown = 0;
        private int outOfCombatTicks = 0;
        private int reloadMilestonesTriggered = 0;

        public RiflemanAttackGoal(PillagerRiflemanEntity mob, double speedModifier, float attackRadius) {
            this.mob = mob;
            this.speedModifier = speedModifier;
            this.attackRadius = attackRadius;
            this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        private double getMaxShootRangeSq() {
            double range = this.mob.isTowerSniper()
                    ? Math.max(this.attackRadius, this.mob.getAttributeValue(Attributes.FOLLOW_RANGE))
                    : Math.min(MAX_STANDARD_ENGAGE_RANGE, this.attackRadius);
            return range * range;
        }

        public void onHurt(DamageSource source, float amount, Entity attacker) {
            // 1. If taking damage while reloading:
            if (this.currentPhase == STATE_RELOADING) {
                // User directive: "If ammo == 0 interrupt shouldnt work."
                if (this.mob.getAmmo() == 0) {
                    return; // Do not interrupt, stay in reload
                }

                // Ammo > 0: reload IS interrupted!
                double distSqToAttacker = (attacker != null) ? this.mob.distanceToSqr(attacker) : Double.MAX_VALUE;
                if (attacker instanceof LivingEntity livingAttacker
                        && distSqToAttacker <= 3.0D * 3.0D
                        && this.mob.getTerrainVariant() != EntityTerrainVariant.ARCTIC) {
                    this.mob.setTarget(livingAttacker);
                    this.currentPhase = STATE_BAYONET_STAB;
                    this.attackPhaseTicks = 0;
                    this.mob.setCombatState(STATE_BAYONET_STAB);
                } else {
                    if (attacker instanceof LivingEntity livingAttacker && this.mob.canAttack(livingAttacker)) {
                        this.mob.setTarget(livingAttacker);
                    }
                    this.currentPhase = STATE_AIMING;
                    this.attackPhaseTicks = 0;
                    this.mob.setCombatState(STATE_AIMING);
                }
                return;
            }

            // 2. Reflex bayonet stab when hit during aiming or bolt cycling if attacker is within melee reach (<= 3.0m):
            if ((this.currentPhase == STATE_AIMING || this.currentPhase == STATE_BOLT_CYCLE)
                    && this.mob.getTerrainVariant() != EntityTerrainVariant.ARCTIC) {
                double distSqToAttacker = (attacker != null) ? this.mob.distanceToSqr(attacker) : Double.MAX_VALUE;
                if (attacker instanceof LivingEntity livingAttacker && distSqToAttacker <= 3.0D * 3.0D) {
                    this.mob.setTarget(livingAttacker);
                    this.currentPhase = STATE_BAYONET_STAB;
                    this.attackPhaseTicks = 0;
                    this.mob.setCombatState(STATE_BAYONET_STAB);
                }
            }
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            // Invariant Pitfall 25: Must tick every game tick to maintain strict sync with animations
            return true;
        }

        @Override
        public boolean canUse() {
            LivingEntity target = this.mob.getTarget();
            if (target != null && target.isAlive()) {
                return true;
            }
            // Out of combat top-off: if ammo < 5 and out of combat for >= 300 ticks (15s)
            if (this.outOfCombatTicks >= 300 && this.mob.getAmmo() < MAX_AMMO) {
                return true;
            }
            return false;
        }

        @Override
        public boolean canContinueToUse() {
            // Invariant Pitfall 26: Prevent aborting mid-animation or transitional recovery
            LivingEntity target = this.mob.getTarget();
            if (target != null && target.isAlive()) {
                return true;
            }
            return this.currentPhase == STATE_BOLT_CYCLE
                    || this.currentPhase == STATE_RELOADING
                    || this.currentPhase == STATE_BAYONET_STAB
                    || this.currentPhase == STATE_AIM_TO_IDLE;
        }

        @Override
        public void start() {
            super.start();
            LivingEntity target = this.mob.getTarget();
            if (target != null && target.isAlive()) {
                if (this.mob.distanceToSqr(target) <= getMaxShootRangeSq()) {
                    this.currentPhase = STATE_IDLE_TO_AIM;
                    this.mob.setCombatState(STATE_IDLE_TO_AIM);
                } else {
                    this.currentPhase = STATE_IDLE;
                    this.mob.setCombatState(STATE_IDLE);
                }
                this.attackPhaseTicks = 0;
            } else if (this.mob.getAmmo() < MAX_AMMO) {
                // Out of combat reload
                this.currentPhase = STATE_RELOADING;
                this.attackPhaseTicks = 0;
                this.reloadMilestonesTriggered = 0;
                this.mob.setCombatState(STATE_RELOADING);
            }
            this.repositionCooldown = 0;
        }

        @Override
        public void stop() {
            super.stop();
            this.seeTime = 0;
            this.currentPhase = STATE_IDLE;
            this.reloadMilestonesTriggered = 0;
            this.mob.setCombatState(STATE_IDLE);
            this.mob.getNavigation().stop();
        }

        @Override
        public void tick() {
            LivingEntity target = this.mob.getTarget();

            if (target == null || !target.isAlive()) {
                this.outOfCombatTicks++;
                handleTargetlessTick();
                return;
            }

            this.outOfCombatTicks = 0;
            double distSq = this.mob.distanceToSqr(target.getX(), target.getY(), target.getZ());
            double maxShootRangeSq = getMaxShootRangeSq();
            boolean inRange = distSq <= maxShootRangeSq;
            boolean canSee = this.mob.getSensing().hasLineOfSight(target);

            if (canSee) {
                this.seeTime++;
            } else {
                this.seeTime = 0;
            }

            if (this.repositionCooldown > 0) {
                this.repositionCooldown--;
            }

            // Directional lock during stationary weapon actions (when target is within firing range)
            boolean holdStationaryLock = this.currentPhase == STATE_SHOOTING
                    || this.currentPhase == STATE_BAYONET_STAB
                    || ((this.currentPhase == STATE_AIMING || this.currentPhase == STATE_IDLE_TO_AIM) && inRange);
            if (holdStationaryLock) {
                this.mob.getNavigation().stop();
                double dX = target.getX() - this.mob.getX();
                double dZ = target.getZ() - this.mob.getZ();
                float targetYaw = (float) (Math.atan2(dZ, dX) * (180.0D / Math.PI)) - 90.0F;
                this.mob.setYRot(targetYaw);
                this.mob.yBodyRot = targetYaw;
                this.mob.yHeadRot = targetYaw;
                this.mob.getLookControl().setLookAt(target, 60.0F, 60.0F);
            } else {
                // Tactical spacing / closing distance
                this.mob.getLookControl().setLookAt(target, 30.0F, 30.0F);
                applyTacticalSpacing(target, distSq, canSee);
            }

            this.attackPhaseTicks++;

            switch (this.currentPhase) {
                case STATE_IDLE -> {
                    if (inRange) {
                        this.currentPhase = STATE_IDLE_TO_AIM;
                        this.attackPhaseTicks = 0;
                        this.mob.setCombatState(STATE_IDLE_TO_AIM);
                    } else {
                        this.mob.setCombatState(STATE_IDLE);
                    }
                }
                case STATE_IDLE_TO_AIM -> {
                    if (!inRange && !this.mob.isTowerSniper()) {
                        this.currentPhase = STATE_IDLE;
                        this.attackPhaseTicks = 0;
                        this.mob.setCombatState(STATE_IDLE);
                        return;
                    }
                    this.mob.setCombatState(STATE_IDLE_TO_AIM);
                    if (this.attackPhaseTicks >= 10) { // 0.5s transition
                        this.currentPhase = STATE_AIMING;
                        this.attackPhaseTicks = 0;
                        this.mob.setCombatState(STATE_AIMING);
                    }
                }
                case STATE_AIMING -> {
                    if (!inRange) {
                        if (this.mob.isTowerSniper()) {
                            this.attackPhaseTicks = 0;
                            this.mob.setCombatState(STATE_AIMING);
                        } else {
                            this.currentPhase = STATE_IDLE;
                            this.attackPhaseTicks = 0;
                            this.mob.setCombatState(STATE_IDLE);
                        }
                        return;
                    }
                    this.mob.setCombatState(STATE_AIMING);

                    // Bayonet close-quarters defense: target within 2.5 blocks (distSq <= 6.25), skipped for bayonetteless Arctic model
                    if (distSq <= 6.25D && this.mob.getTerrainVariant() != EntityTerrainVariant.ARCTIC) {
                        this.currentPhase = STATE_BAYONET_STAB;
                        this.attackPhaseTicks = 0;
                        this.mob.setCombatState(STATE_BAYONET_STAB);
                        return;
                    }

                    // If completely empty, transition immediately to reload
                    if (this.mob.getAmmo() <= 0) {
                        this.currentPhase = STATE_RELOADING;
                        this.attackPhaseTicks = 0;
                        this.reloadMilestonesTriggered = 0;
                        this.mob.setCombatState(STATE_RELOADING);
                        return;
                    }

                    // Aim acquisition: 20 ticks (1.0s)
                    if (this.attackPhaseTicks >= 20 && canSee) {
                        boolean shouldCheckLane = (this.attackPhaseTicks == 20) || ((this.mob.tickCount + this.mob.getId()) % 4 == 0);
                        boolean blockedByFellow = shouldCheckLane && this.mob.isRiflemanInLineOfSight(target);
                        if (blockedByFellow) {
                            this.attackPhaseTicks = 21; // Hold fire!
                            this.repositionCooldown = 0;
                        } else if (shouldCheckLane) {
                            this.currentPhase = STATE_SHOOTING;
                            this.attackPhaseTicks = 0;
                            this.mob.setCombatState(STATE_SHOOTING);
                        }
                    }
                }
                case STATE_SHOOTING -> {
                    this.mob.setCombatState(STATE_SHOOTING);
                    // Fire high-velocity rifle round on tick 2 synchronized with gunshot recoil jerk
                    if (this.attackPhaseTicks == 2) {
                        if (!this.mob.isRiflemanInLineOfSight(target)) {
                            this.mob.performRangedAttack(target, 1.0F);
                            this.mob.setAmmo(this.mob.getAmmo() - 1);
                        }
                    }
                    // Full shooting animation length (0.5s = 10 ticks)
                    if (this.attackPhaseTicks >= 10) {
                        this.attackPhaseTicks = 0;
                        if (this.mob.getAmmo() > 0) {
                            // Rounds remaining: cycle bolt to chamber next round
                            this.currentPhase = STATE_BOLT_CYCLE;
                            this.mob.setCombatState(STATE_BOLT_CYCLE);
                        } else {
                            // 5th round just fired: skip bolt cocking and start reload directly!
                            this.currentPhase = STATE_RELOADING;
                            this.reloadMilestonesTriggered = 0;
                            this.mob.setCombatState(STATE_RELOADING);
                        }
                    }
                }
                case STATE_BOLT_CYCLE -> advanceBoltCycle(STATE_AIMING);
                case STATE_RELOADING -> advanceReload(STATE_AIMING);
                case STATE_BAYONET_STAB -> {
                    this.mob.setCombatState(STATE_BAYONET_STAB);
                    // Bayonet thrust damage frame: tick 7
                    if (this.attackPhaseTicks == 7) {
                        if (distSq <= 9.0D) { // within 3.0 blocks reach
                            target.hurt(this.mob.damageSources().mobAttack(this.mob), 7.0F);
                            this.mob.playSound(SoundEvents.PLAYER_ATTACK_CRIT, 1.0F, 0.9F);
                        }
                    }
                    // Full bayonet thrust duration: 0.75s = 15 ticks
                    if (this.attackPhaseTicks >= 15) {
                        this.currentPhase = STATE_AIMING;
                        this.attackPhaseTicks = 0;
                        this.mob.setCombatState(STATE_AIMING);
                    }
                }
                case STATE_AIM_TO_IDLE -> {
                    this.mob.setCombatState(STATE_AIM_TO_IDLE);
                    if (this.attackPhaseTicks >= 10) {
                        this.currentPhase = STATE_IDLE;
                        this.attackPhaseTicks = 0;
                        this.mob.setCombatState(STATE_IDLE);
                    }
                }
            }
        }

        private void advanceBoltCycle(byte nextPhase) {
            this.mob.setCombatState(STATE_BOLT_CYCLE);
            boolean fast = this.mob.isUnderOffensiveOrder();
            int soundTick = fast ? 3 : 4;
            int boltDuration = fast ? FAST_BOLT_TICKS : BASE_BOLT_TICKS;
            if (this.attackPhaseTicks == soundTick) {
                this.mob.playSound(SoundEvents.PILLAGER_AMBIENT, 0.4F, 1.8F);
            }
            if (this.attackPhaseTicks >= boltDuration) {
                this.currentPhase = nextPhase;
                this.attackPhaseTicks = 0;
                this.mob.setCombatState(nextPhase);
            }
        }

        private void advanceReload(byte nextPhase) {
            this.mob.setCombatState(STATE_RELOADING);
            boolean fast = this.mob.isUnderOffensiveOrder();
            int[] bulletTicks = fast ? FAST_BULLET_TICKS : BASE_BULLET_TICKS;
            int reloadDuration = fast ? FAST_RELOAD_TICKS : BASE_RELOAD_TICKS;

            while (this.reloadMilestonesTriggered < bulletTicks.length
                    && this.attackPhaseTicks >= bulletTicks[this.reloadMilestonesTriggered]) {
                this.reloadMilestonesTriggered++;
                this.mob.setAmmo(this.mob.getAmmo() + 1);
                this.mob.playSound(SoundEvents.CROSSBOW_LOADING_MIDDLE.value(), 0.8F, 1.3F);
            }

            if (this.attackPhaseTicks >= reloadDuration) {
                this.mob.setAmmo(MAX_AMMO);
                this.attackPhaseTicks = 0;
                this.reloadMilestonesTriggered = 0;
                this.currentPhase = nextPhase;
                this.mob.setCombatState(nextPhase);
            }
        }

        private void handleTargetlessTick() {
            this.attackPhaseTicks++;
            switch (this.currentPhase) {
                case STATE_BOLT_CYCLE -> advanceBoltCycle(STATE_AIM_TO_IDLE);
                case STATE_RELOADING -> advanceReload(STATE_AIM_TO_IDLE);
                case STATE_AIMING, STATE_IDLE_TO_AIM -> {
                    this.currentPhase = STATE_AIM_TO_IDLE;
                    this.attackPhaseTicks = 0;
                    this.mob.setCombatState(STATE_AIM_TO_IDLE);
                }
                case STATE_AIM_TO_IDLE -> {
                    if (this.attackPhaseTicks >= 10) {
                        this.currentPhase = STATE_IDLE;
                        this.attackPhaseTicks = 0;
                        this.mob.setCombatState(STATE_IDLE);
                    }
                }
                case STATE_BAYONET_STAB -> {
                    if (this.attackPhaseTicks >= 15) {
                        this.currentPhase = STATE_AIM_TO_IDLE;
                        this.attackPhaseTicks = 0;
                        this.mob.setCombatState(STATE_AIM_TO_IDLE);
                    }
                }
                default -> {
                    // Out-of-combat top-off trigger
                    if (this.outOfCombatTicks >= 300 && this.mob.getAmmo() < MAX_AMMO) {
                        this.currentPhase = STATE_RELOADING;
                        this.attackPhaseTicks = 0;
                        this.reloadMilestonesTriggered = 0;
                        this.mob.setCombatState(STATE_RELOADING);
                        this.outOfCombatTicks = 0;
                    }
                }
            }
        }

        private void applyTacticalSpacing(LivingEntity target, double distSq, boolean canSee) {
            if (this.mob.isTowerSniper()) {
                this.mob.getNavigation().stop();
                return;
            }
            double desiredMinDistSq = 12.0D * 12.0D; // 144.0
            double desiredMaxDistSq = 32.0D * 32.0D; // 1024.0

            if (distSq < desiredMinDistSq) {
                // Target too close: back away tactically
                Vec3 awayDir = this.mob.position().subtract(target.position()).normalize();
                Vec3 dest = this.mob.position().add(awayDir.scale(6.0D));
                this.mob.getNavigation().moveTo(dest.x, dest.y, dest.z, this.speedModifier * 1.15D);
            } else if (distSq > desiredMaxDistSq || !canSee) {
                // Target too far or out of sight: close distance
                this.mob.getNavigation().moveTo(target, this.speedModifier);
            } else {
                this.mob.getNavigation().stop();
            }
        }
    }

    /**
     * Target goal that dynamically syncs its {@link net.minecraft.world.entity.ai.targeting.TargetingConditions}
     * range from {@link Attributes#FOLLOW_RANGE} on each scan so runtime buffs (such as 64-block tower snipers)
     * take effect immediately and expand vertical search bounds for elevated perches.
     */
    private static final class DynamicRangeTargetGoal<T extends LivingEntity> extends NearestAttackableTargetGoal<T> {
        DynamicRangeTargetGoal(Mob mob, Class<T> targetType, boolean mustSee) {
            super(mob, targetType, mustSee);
        }

        DynamicRangeTargetGoal(
                Mob mob,
                Class<T> targetType,
                int randomInterval,
                boolean mustSee,
                boolean mustReach,
                @javax.annotation.Nullable java.util.function.Predicate<LivingEntity> targetPredicate
        ) {
            super(mob, targetType, randomInterval, mustSee, mustReach, targetPredicate);
        }

        @Override
        protected double getFollowDistance() {
            double base = super.getFollowDistance();
            if (this.mob instanceof PillagerRiflemanEntity rifleman
                    && !rifleman.isTowerSniper()
                    && !rifleman.isArcticHuntSniper()) {
                return Math.min(MAX_STANDARD_ENGAGE_RANGE, base);
            }
            return base;
        }

        @Override
        protected void findTarget() {
            this.targetConditions.range(this.getFollowDistance());
            super.findTarget();
        }

        @Override
        protected AABB getTargetSearchArea(double targetDistance) {
            return this.mob.getBoundingBox().inflate(targetDistance, Math.max(4.0D, targetDistance * 0.5D), targetDistance);
        }
    }
}
