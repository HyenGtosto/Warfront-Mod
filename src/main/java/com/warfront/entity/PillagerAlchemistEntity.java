package com.warfront.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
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
import net.minecraft.world.entity.projectile.ThrownPotion;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

/**
 * Pillager Alchemist — tactical backline support specialist.
 * Keeps distance behind allied Pillagers, periodically brews/selects buff potions (left hand)
 * and debuff potions (right hand) based on battlefield status, throws vanilla splash potions at
 * optimal safe coordinates, and triggers a once-per-life invisibility escape below 60% HP.
 */
public class PillagerAlchemistEntity extends AbstractWarfrontPillager {

    public static final byte ACTION_NONE = 0;
    public static final byte ACTION_GRAB_BUFF = 1;
    public static final byte ACTION_GRAB_DEBUFF = 2;
    public static final byte ACTION_THROW_BUFF = 3;
    public static final byte ACTION_THROW_DEBUFF = 4;
    public static final byte ACTION_DRINK_INVISIBILITY = 5;

    public static final byte POTION_NONE = 0;
    // Left-hand buff potions (15s = 300 ticks)
    public static final byte BUFF_SPEED = 1;
    public static final byte BUFF_STRENGTH = 2;
    public static final byte BUFF_RESISTANCE = 3;
    public static final byte BUFF_REGENERATION = 4;

    // Right-hand debuff potions (15s = 300 ticks)
    public static final byte DEBUFF_WEAKNESS = 1;
    public static final byte DEBUFF_SLOWNESS = 2;
    public static final byte DEBUFF_POISON = 3;

    private static final int EFFECT_DURATION_TICKS = 300;      // 15 seconds
    private static final int EFFECT_EXPIRING_TICKS = 80;       // 4 seconds remaining refresh window
    private static final int INVISIBILITY_DURATION_TICKS = 200; // 10 seconds
    private static final int OBSERVE_INTERVAL_TICKS = 80;      // 4 seconds
    private static final int ARMING_WAIT_TICKS = 20;            // 1 seconds after pickup
    private static final int THROW_RECOVERY_TICKS = 30;         // 1.5 seconds between throws

    private static final double REPETITION_PENALTY = 0.75D;
    private static final double MEANINGFUL_OPPORTUNITY_THRESHOLD = 0.50D;

    private enum PotionCategory {
        NONE,
        OFFENSIVE,
        DEFENSIVE,
        DEBUFF
    }

    private static final double MAX_THROW_RANGE = 16.0D;
    private static final double MAX_THROW_RANGE_SQ = MAX_THROW_RANGE * MAX_THROW_RANGE;
    private static final double PREFERRED_DISTANCE = 12.0D;
    private static final double RETREAT_TRIGGER_DISTANCE_SQ = 8.0D * 8.0D;
    private static final double RETREAT_STOP_DISTANCE_SQ = 11.5D * 11.5D;
    private static final double ADVANCE_TRIGGER_DISTANCE_SQ = 16.0D * 16.0D;
    private static final double INVIS_FLEE_STOP_DISTANCE_SQ = 12.5D * 12.5D;
    private static final double SPLASH_HIT_RADIUS_SQ = 3.75D * 3.75D;
    private static final double SPLASH_EXCLUSION_RADIUS_SQ = 4.25D * 4.25D;

    private static final EntityDataAccessor<Byte> ACTION_STATE =
            SynchedEntityData.defineId(PillagerAlchemistEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> LEFT_HAND_POTION =
            SynchedEntityData.defineId(PillagerAlchemistEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> RIGHT_HAND_POTION =
            SynchedEntityData.defineId(PillagerAlchemistEntity.class, EntityDataSerializers.BYTE);

    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop("idle");
    private static final RawAnimation WALK = RawAnimation.begin().thenLoop("walk");
    private static final RawAnimation RUN = RawAnimation.begin().thenLoop("run");
    private static final RawAnimation GRAB_BUFF = RawAnimation.begin().thenPlay("grab_buff_potion");
    private static final RawAnimation GRAB_DEBUFF = RawAnimation.begin().thenPlay("grab_debuff_potion");
    private static final RawAnimation THROW_BUFF = RawAnimation.begin().thenPlay("throw_buff_potion");
    private static final RawAnimation THROW_DEBUFF = RawAnimation.begin().thenPlay("throw_debuff_potion");
    private static final RawAnimation DRINK_INVISIBILITY = RawAnimation.begin().thenPlay("drink_invisibility_potion");

    private int actionDurationTicks = 0;
    private int actionElapsedTicks = 0;
    private byte lastActionState = ACTION_NONE;

    private byte pendingGrabPotion = POTION_NONE;
    private boolean grabApplied = false;

    @Nullable
    private Vec3 pendingThrowPos = null;
    private byte pendingThrowPotion = POTION_NONE;
    private boolean throwExecuted = false;

    private int observeCooldownTicks = 40;
    private int leftReadyDelayTicks = 0;
    private int rightReadyDelayTicks = 0;
    private int throwRecoveryTicks = 0;
    private PotionCategory lastSelectedCategory = PotionCategory.NONE;
    private byte lastDebuffPotion = POTION_NONE;

    private boolean usedInvisibilityEscape = false;
    private boolean invisEscapeApplied = false;
    private int repositionFleeTicks = 0;
    private boolean retreatingFromThreat = false;
    private boolean fleeingMovement = false;

    @Nullable
    private BlockPos indoorBoundsMin = null;
    @Nullable
    private BlockPos indoorBoundsMax = null;
    @Nullable
    private BlockPos indoorHomePos = null;
    private boolean indoorBoundsEnforced = false;
    private boolean transitOverride = false;

    public PillagerAlchemistEntity(EntityType<? extends AbstractIllager> entityType, Level level) {
        super(entityType, level);
        this.xpReward = 12;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 22.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.23D)
                .add(Attributes.ATTACK_DAMAGE, 2.0D)
                .add(Attributes.ARMOR, 2.0D)
                .add(Attributes.FOLLOW_RANGE, 36.0D);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(ACTION_STATE, ACTION_NONE);
        builder.define(LEFT_HAND_POTION, POTION_NONE);
        builder.define(RIGHT_HAND_POTION, POTION_NONE);
    }

    public byte getActionState() {
        return this.entityData.get(ACTION_STATE);
    }

    public void setActionState(byte state, int durationTicks) {
        this.entityData.set(ACTION_STATE, state);
        this.actionDurationTicks = durationTicks;
        this.actionElapsedTicks = 0;
    }

    public byte getLeftHandPotion() {
        return this.entityData.get(LEFT_HAND_POTION);
    }

    public void setLeftHandPotion(byte potion) {
        this.entityData.set(LEFT_HAND_POTION, potion);
    }

    public byte getRightHandPotion() {
        return this.entityData.get(RIGHT_HAND_POTION);
    }

    public void setRightHandPotion(byte potion) {
        this.entityData.set(RIGHT_HAND_POTION, potion);
    }

    public boolean hasLeftBuffPotion() {
        return getLeftHandPotion() != POTION_NONE;
    }

    public boolean hasRightDebuffPotion() {
        return getRightHandPotion() != POTION_NONE;
    }

    public boolean isFleeingMovement() {
        return this.fleeingMovement;
    }

    public void setIndoorBounds(@Nullable BlockPos min, @Nullable BlockPos max, @Nullable BlockPos home, boolean enforced) {
        this.indoorBoundsMin = min != null ? min.immutable() : null;
        this.indoorBoundsMax = max != null ? max.immutable() : null;
        this.indoorHomePos = home != null ? home.immutable() : null;
        this.indoorBoundsEnforced = enforced;
    }

    public boolean isIndoorBoundsEnforced() {
        return this.indoorBoundsEnforced;
    }

    public void setIndoorBoundsEnforced(boolean enforced) {
        this.indoorBoundsEnforced = enforced;
    }

    @Nullable
    public BlockPos getIndoorHomePos() {
        return this.indoorHomePos;
    }

    public boolean isTransitOverride() {
        return this.transitOverride;
    }

    public void setTransitOverride(boolean transitOverride) {
        this.transitOverride = transitOverride;
    }

    public boolean isWithinIndoorBounds() {
        if (this.indoorBoundsMin == null || this.indoorBoundsMax == null) {
            return true;
        }
        int x = this.getBlockX();
        int z = this.getBlockZ();
        return x >= this.indoorBoundsMin.getX() && x <= this.indoorBoundsMax.getX()
                && z >= this.indoorBoundsMin.getZ() && z <= this.indoorBoundsMax.getZ();
    }

    @Override
    public void addAdditionalSaveData(CompoundTag compound) {
        super.addAdditionalSaveData(compound);
        compound.putByte("LeftHandPotion", getLeftHandPotion());
        compound.putByte("RightHandPotion", getRightHandPotion());
        compound.putBoolean("UsedInvisibilityEscape", this.usedInvisibilityEscape);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag compound) {
        super.readAdditionalSaveData(compound);
        if (compound.contains("LeftHandPotion")) {
            setLeftHandPotion(compound.getByte("LeftHandPotion"));
        }
        if (compound.contains("RightHandPotion")) {
            setRightHandPotion(compound.getByte("RightHandPotion"));
        }
        if (compound.contains("UsedInvisibilityEscape")) {
            this.usedInvisibilityEscape = compound.getBoolean("UsedInvisibilityEscape");
        }
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new AlchemistCombatGoal(this));
        this.goalSelector.addGoal(8, new WaterAvoidingRandomStrollGoal(this, 1.0D));
        this.goalSelector.addGoal(9, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(10, new RandomLookAroundGoal(this));

        this.targetSelector.addGoal(1, new HurtByTargetGoal(this, Raider.class).setAlertOthers());
        this.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Player.class, 10, true, false,
                living -> !this.isIndoorBoundsEnforced()
                        || (this.distanceToSqr(living) <= 14.0D * 14.0D && this.hasLineOfSight(living))));
        this.targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(this, AbstractVillager.class, true));
        this.targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(this, IronGolem.class, true));
        this.targetSelector.addGoal(4, new NearestAttackableTargetGoal<>(this, Monster.class, 10, true, false,
                target -> !AlliedFactionHelper.isAllied(this, target)));
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (this.level().isClientSide) {
            return;
        }

        LivingEntity target = this.getTarget();
        boolean hasTarget = target != null && target.isAlive();
        this.setAggressive(hasTarget);
        if (!hasTarget) {
            this.retreatingFromThreat = false;
        }

        if (this.leftReadyDelayTicks > 0) {
            this.leftReadyDelayTicks--;
        }
        if (this.rightReadyDelayTicks > 0) {
            this.rightReadyDelayTicks--;
        }
        if (this.throwRecoveryTicks > 0) {
            this.throwRecoveryTicks--;
        }
        if (this.repositionFleeTicks > 0) {
            this.repositionFleeTicks--;
        }

        // Once-per-lifetime emergency invisibility escape when falling below 60% HP
        if (!this.usedInvisibilityEscape
                && this.isAlive()
                && this.getHealth() < this.getMaxHealth() * 0.6F
                && getActionState() != ACTION_DRINK_INVISIBILITY) {
            triggerInvisibilityEscape();
        }

        boolean fleeingOrRetreating = this.repositionFleeTicks > 0 || this.retreatingFromThreat;
        this.fleeingMovement = fleeingOrRetreating && this.getDeltaMovement().horizontalDistanceSqr() > 0.002D;
        this.setSprinting(fleeingOrRetreating && this.getDeltaMovement().horizontalDistanceSqr() > 0.005D);

        tickActiveAction();
    }

    private void triggerInvisibilityEscape() {
        // Cancel any pending incomplete grab or pre-release throw cleanly without losing already-held bottles
        this.pendingGrabPotion = POTION_NONE;
        this.grabApplied = false;
        this.pendingThrowPos = null;
        this.pendingThrowPotion = POTION_NONE;
        this.throwExecuted = false;

        this.usedInvisibilityEscape = true;
        this.invisEscapeApplied = false;
        this.getNavigation().stop();
        setActionState(ACTION_DRINK_INVISIBILITY, 30);
    }

    private void tickActiveAction() {
        byte action = getActionState();
        if (action == ACTION_NONE) {
            return;
        }

        this.actionElapsedTicks++;

        switch (action) {
            case ACTION_GRAB_BUFF -> {
                if (this.actionElapsedTicks == 11 && !this.grabApplied && this.pendingGrabPotion != POTION_NONE) {
                    this.grabApplied = true;
                    setLeftHandPotion(this.pendingGrabPotion);
                    this.pendingGrabPotion = POTION_NONE;
                    this.playSound(SoundEvents.BOTTLE_FILL, 0.7F, 1.15F);
                }
            }
            case ACTION_GRAB_DEBUFF -> {
                if (this.actionElapsedTicks == 11 && !this.grabApplied && this.pendingGrabPotion != POTION_NONE) {
                    this.grabApplied = true;
                    setRightHandPotion(this.pendingGrabPotion);
                    this.pendingGrabPotion = POTION_NONE;
                    this.playSound(SoundEvents.BOTTLE_FILL, 0.7F, 0.9F);
                }
            }
            case ACTION_THROW_BUFF -> {
                if (this.pendingThrowPos != null) {
                    this.getLookControl().setLookAt(this.pendingThrowPos.x, this.pendingThrowPos.y + 0.5D, this.pendingThrowPos.z, 45.0F, 45.0F);
                }
                if (this.actionElapsedTicks == 15 && !this.throwExecuted) {
                    this.throwExecuted = true;
                    if (this.pendingThrowPos != null && this.pendingThrowPotion != POTION_NONE) {
                        spawnSplashPotion(this.pendingThrowPos, true, this.pendingThrowPotion);
                    }
                    setLeftHandPotion(POTION_NONE);
                    this.pendingThrowPos = null;
                    this.pendingThrowPotion = POTION_NONE;
                    this.throwRecoveryTicks = THROW_RECOVERY_TICKS;
                }
            }
            case ACTION_THROW_DEBUFF -> {
                if (this.pendingThrowPos != null) {
                    this.getLookControl().setLookAt(this.pendingThrowPos.x, this.pendingThrowPos.y + 0.5D, this.pendingThrowPos.z, 45.0F, 45.0F);
                }
                if (this.actionElapsedTicks == 20 && !this.throwExecuted) {
                    this.throwExecuted = true;
                    if (this.pendingThrowPos != null && this.pendingThrowPotion != POTION_NONE) {
                        spawnSplashPotion(this.pendingThrowPos, false, this.pendingThrowPotion);
                    }
                    setRightHandPotion(POTION_NONE);
                    this.pendingThrowPos = null;
                    this.pendingThrowPotion = POTION_NONE;
                    this.throwRecoveryTicks = THROW_RECOVERY_TICKS;
                }
            }
            case ACTION_DRINK_INVISIBILITY -> {
                if (this.actionElapsedTicks == 16 || this.actionElapsedTicks == 21 || this.actionElapsedTicks == 26) {
                    this.playSound(SoundEvents.GENERIC_DRINK, 0.85F, 0.95F + this.getRandom().nextFloat() * 0.1F);
                }
                if (this.actionElapsedTicks == 28 && !this.invisEscapeApplied) {
                    this.invisEscapeApplied = true;
                    this.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, INVISIBILITY_DURATION_TICKS, 0, false, true));
                    this.repositionFleeTicks = 160;
                    this.playSound(SoundEvents.WITCH_DRINK, 1.0F, 1.05F);
                }
            }
            default -> {
            }
        }

        if (this.actionDurationTicks > 0) {
            this.actionDurationTicks--;
            if (this.actionDurationTicks <= 0) {
                if (action == ACTION_GRAB_BUFF) {
                    this.leftReadyDelayTicks = ARMING_WAIT_TICKS;
                } else if (action == ACTION_GRAB_DEBUFF) {
                    this.rightReadyDelayTicks = ARMING_WAIT_TICKS;
                }
                this.entityData.set(ACTION_STATE, ACTION_NONE);
                this.actionElapsedTicks = 0;
            }
        }
    }

    @Override
    public void die(DamageSource damageSource) {
        super.die(damageSource);
        this.pendingGrabPotion = POTION_NONE;
        this.pendingThrowPos = null;
        this.pendingThrowPotion = POTION_NONE;
        this.throwExecuted = false;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, CONTROLLER_MOVEMENT, 4, this::movementPredicate));
        controllers.add(new AnimationController<>(this, CONTROLLER_COMBAT, 2, this::actionPredicate));
    }

    private PlayState movementPredicate(AnimationState<PillagerAlchemistEntity> state) {
        boolean isMoving = state.isMoving()
                || this.walkAnimation.isMoving()
                || this.walkAnimation.speed() > 0.001F
                || state.getLimbSwingAmount() > 0.001F
                || (this.getDeltaMovement().horizontalDistanceSqr() > 0.00005D)
                || (this.getX() != this.xo || this.getZ() != this.zo);
        if (isMoving) {
            if (this.isSprinting() || this.isFleeingMovement()) {
                return state.setAndContinue(RUN);
            }
            return state.setAndContinue(WALK);
        }
        return state.setAndContinue(IDLE);
    }

    private PlayState actionPredicate(AnimationState<PillagerAlchemistEntity> state) {
        byte action = getActionState();
        if (action != this.lastActionState) {
            state.getController().forceAnimationReset();
            this.lastActionState = action;
        }

        return switch (action) {
            case ACTION_GRAB_BUFF -> state.setAndContinue(GRAB_BUFF);
            case ACTION_GRAB_DEBUFF -> state.setAndContinue(GRAB_DEBUFF);
            case ACTION_THROW_BUFF -> state.setAndContinue(THROW_BUFF);
            case ACTION_THROW_DEBUFF -> state.setAndContinue(THROW_DEBUFF);
            case ACTION_DRINK_INVISIBILITY -> state.setAndContinue(DRINK_INVISIBILITY);
            default -> {
                state.getController().forceAnimationReset();
                yield PlayState.STOP;
            }
        };
    }

    private Holder<MobEffect> resolveEffect(boolean isBuff, byte potionId) {
        if (isBuff) {
            return switch (potionId) {
                case BUFF_SPEED -> MobEffects.MOVEMENT_SPEED;
                case BUFF_STRENGTH -> MobEffects.DAMAGE_BOOST;
                case BUFF_RESISTANCE -> MobEffects.DAMAGE_RESISTANCE;
                case BUFF_REGENERATION -> MobEffects.REGENERATION;
                default -> MobEffects.MOVEMENT_SPEED;
            };
        }
        return switch (potionId) {
            case DEBUFF_WEAKNESS -> MobEffects.WEAKNESS;
            case DEBUFF_SLOWNESS -> MobEffects.MOVEMENT_SLOWDOWN;
            case DEBUFF_POISON -> MobEffects.POISON;
            default -> MobEffects.WEAKNESS;
        };
    }

    private void spawnSplashPotion(Vec3 targetPos, boolean isBuff, byte potionId) {
        Holder<MobEffect> effect = resolveEffect(isBuff, potionId);
        int color = effect.value().getColor();

        ItemStack stack = new ItemStack(Items.SPLASH_POTION);
        stack.set(DataComponents.POTION_CONTENTS, new PotionContents(
                Optional.empty(),
                Optional.of(color),
                List.of(new MobEffectInstance(effect, EFFECT_DURATION_TICKS, 0))
        ));

        ThrownPotion potion = new ThrownPotion(this.level(), this);
        potion.setItem(stack);

        double handOffset = isBuff ? 0.3D : -0.3D;
        double yawRad = Math.toRadians(this.getYRot());
        double spawnX = this.getX() - Math.cos(yawRad) * handOffset;
        double spawnY = this.getEyeY() - 0.1D;
        double spawnZ = this.getZ() - Math.sin(yawRad) * handOffset;
        potion.setPos(spawnX, spawnY, spawnZ);

        double dx = targetPos.x - spawnX;
        double dz = targetPos.z - spawnZ;
        double horiz = Math.hypot(dx, dz);
        double dy = (targetPos.y + 0.25D - spawnY) + horiz * 0.22D;
        float speed = (float) Mth.clamp(0.65D + horiz * 0.035D, 0.70D, 1.15D);

        potion.shoot(dx, dy, dz, speed, 1.5F);
        this.level().addFreshEntity(potion);
        this.playSound(SoundEvents.WITCH_THROW, 1.0F, 0.85F + this.getRandom().nextFloat() * 0.3F);
    }

    private boolean isThrowPathClear(Vec3 targetPos) {
        Vec3 from = this.getEyePosition();
        Vec3 to = new Vec3(targetPos.x, targetPos.y + 0.6D, targetPos.z);
        return this.level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
                .getType() == HitResult.Type.MISS;
    }

    private Vec3 snapPointToGround(double x, double z, double fallbackY) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (this.level().hasChunk(bx >> 4, bz >> 4)) {
            int topY = this.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
            if (Math.abs(topY - fallbackY) <= 4.0D) {
                return new Vec3(x, topY, z);
            }
        }
        return new Vec3(x, fallbackY, z);
    }

    private static boolean isWithinSplash(Vec3 point, LivingEntity entity, double horizSq, double maxVert) {
        double dx = point.x - entity.getX();
        double dz = point.z - entity.getZ();
        if (dx * dx + dz * dz > horizSq) {
            return false;
        }
        return Math.abs(point.y - entity.getY()) <= maxVert;
    }

    private List<LivingEntity> gatherNearbyAllies(double radius) {
        return this.level().getEntitiesOfClass(
                LivingEntity.class,
                this.getBoundingBox().inflate(radius),
                e -> e != this && e.isAlive() && AlliedFactionHelper.isAllied(this, e)
        );
    }

    private List<LivingEntity> gatherNearbyEnemies(double radius, @Nullable LivingEntity primaryTarget) {
        List<LivingEntity> enemies = this.level().getEntitiesOfClass(
                LivingEntity.class,
                this.getBoundingBox().inflate(radius),
                e -> e.isAlive()
                        && !AlliedFactionHelper.isAllied(this, e)
                        && (e instanceof Player p ? (!p.isCreative() && !p.isSpectator()) : (e instanceof IronGolem || e instanceof AbstractVillager || e instanceof Monster))
        );
        if (primaryTarget != null && primaryTarget.isAlive() && !AlliedFactionHelper.isAllied(this, primaryTarget) && !enemies.contains(primaryTarget)) {
            enemies.add(primaryTarget);
        }
        return enemies;
    }

    private List<Vec3> collectSafeAllyCandidates(List<LivingEntity> allies, List<LivingEntity> enemies) {
        List<Vec3> raw = new ArrayList<>();
        for (LivingEntity ally : allies) {
            Vec3 pos = ally.position();
            raw.add(pos);
            LivingEntity nearestEnemy = findNearestEntity(pos, enemies);
            if (nearestEnemy != null && pos.distanceToSqr(nearestEnemy.position()) < 6.5D * 6.5D) {
                Vec3 away = new Vec3(pos.x - nearestEnemy.getX(), 0.0D, pos.z - nearestEnemy.getZ());
                double len = away.horizontalDistance();
                if (len > 0.05D) {
                    Vec3 shifted = pos.add(away.scale(3.0D / len));
                    raw.add(snapPointToGround(shifted.x, shifted.z, pos.y));
                }
            }
        }
        // Test ally-pair midpoints for multi-ally splash coverage
        for (int i = 0; i < allies.size(); i++) {
            for (int j = i + 1; j < allies.size(); j++) {
                if (allies.get(i).distanceToSqr(allies.get(j)) <= 36.0D) {
                    Vec3 mid = allies.get(i).position().add(allies.get(j).position()).scale(0.5D);
                    raw.add(snapPointToGround(mid.x, mid.z, mid.y));
                }
            }
        }

        List<Vec3> safe = new ArrayList<>(raw.size());
        for (Vec3 candidate : raw) {
            if (this.distanceToSqr(candidate) > MAX_THROW_RANGE_SQ || !isThrowPathClear(candidate)) {
                continue;
            }
            boolean hitsEnemy = false;
            for (LivingEntity enemy : enemies) {
                if (isWithinSplash(candidate, enemy, SPLASH_EXCLUSION_RADIUS_SQ, 2.5D)) {
                    hitsEnemy = true;
                    break;
                }
            }
            if (!hitsEnemy) {
                safe.add(candidate);
            }
        }
        return safe;
    }

    private List<Vec3> collectSafeEnemyCandidates(List<LivingEntity> allies, List<LivingEntity> enemies) {
        List<Vec3> raw = new ArrayList<>();
        for (LivingEntity enemy : enemies) {
            Vec3 pos = enemy.position();
            Vec3 predicted = pos.add(enemy.getDeltaMovement().x * 6.0D, 0.0D, enemy.getDeltaMovement().z * 6.0D);
            raw.add(predicted);
            raw.add(pos);

            LivingEntity nearestAlly = findNearestEntity(pos, allies);
            if (nearestAlly != null && pos.distanceToSqr(nearestAlly.position()) < 6.5D * 6.5D) {
                Vec3 away = new Vec3(pos.x - nearestAlly.getX(), 0.0D, pos.z - nearestAlly.getZ());
                double len = away.horizontalDistance();
                if (len > 0.05D) {
                    Vec3 shifted = pos.add(away.scale(3.0D / len));
                    raw.add(snapPointToGround(shifted.x, shifted.z, pos.y));
                }
            }
        }

        List<Vec3> safe = new ArrayList<>(raw.size());
        for (Vec3 candidate : raw) {
            if (this.distanceToSqr(candidate) > MAX_THROW_RANGE_SQ || !isThrowPathClear(candidate)) {
                continue;
            }
            if (isWithinSplash(candidate, this, SPLASH_EXCLUSION_RADIUS_SQ, 2.5D)) {
                continue;
            }
            boolean hitsAlly = false;
            for (LivingEntity ally : allies) {
                if (isWithinSplash(candidate, ally, SPLASH_EXCLUSION_RADIUS_SQ, 2.5D)) {
                    hitsAlly = true;
                    break;
                }
            }
            if (!hitsAlly) {
                safe.add(candidate);
            }
        }
        return safe;
    }

    @Nullable
    private Vec3 findOptimalSplashPoint(
            boolean isBuff,
            byte potionId,
            List<LivingEntity> allies,
            List<LivingEntity> enemies,
            @Nullable LivingEntity primaryTarget
    ) {
        Holder<MobEffect> effect = resolveEffect(isBuff, potionId);
        List<Vec3> candidates = isBuff
                ? collectSafeAllyCandidates(allies, enemies)
                : collectSafeEnemyCandidates(allies, enemies);

        Vec3 bestPoint = null;
        double bestScore = 0.0D;

        for (Vec3 candidate : candidates) {
            double score = 0.0D;
            if (isBuff) {
                for (LivingEntity ally : allies) {
                    if (isWithinSplash(candidate, ally, SPLASH_HIT_RADIUS_SQ, 2.2D)) {
                        double need = effectNeed(ally, effect);
                        score += need > 0.0D ? (0.5D + 1.5D * need) : 0.25D;
                        if ((potionId == BUFF_RESISTANCE || potionId == BUFF_REGENERATION)
                                && ally.getHealth() < ally.getMaxHealth() * 0.6F) {
                            score += 1.5D;
                        }
                    }
                }
            } else {
                for (LivingEntity enemy : enemies) {
                    if (isWithinSplash(candidate, enemy, SPLASH_HIT_RADIUS_SQ, 2.2D)) {
                        double need = effectNeed(enemy, effect);
                        double weight = need > 0.0D ? (0.5D + 1.5D * need) : 0.25D;
                        if (enemy == primaryTarget) {
                            weight += 1.0D;
                        }
                        score += weight;
                    }
                }
            }
            if (score > bestScore) {
                bestScore = score;
                bestPoint = candidate;
            }
        }

        return bestPoint;
    }

    @Nullable
    private static LivingEntity findNearestEntity(Vec3 origin, List<LivingEntity> entities) {
        LivingEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (LivingEntity e : entities) {
            double dSq = e.distanceToSqr(origin);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = e;
            }
        }
        return best;
    }

    private static double effectNeed(LivingEntity entity, Holder<MobEffect> effect) {
        MobEffectInstance inst = entity.getEffect(effect);
        if (inst == null) {
            return 1.0D;
        }
        int remaining = inst.getDuration();
        if (remaining <= EFFECT_EXPIRING_TICKS) {
            return ((EFFECT_EXPIRING_TICKS - remaining) / (double) EFFECT_EXPIRING_TICKS) * 0.60D;
        }
        return 0.0D;
    }

    private static boolean isAllyActivelyEngaged(LivingEntity ally, List<LivingEntity> enemies) {
        if (ally instanceof Mob mob && mob.getTarget() != null && mob.getTarget().isAlive()) {
            return true;
        }
        for (LivingEntity enemy : enemies) {
            if (ally.distanceToSqr(enemy) <= 196.0D) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAllyExposedToDamage(LivingEntity ally, List<LivingEntity> enemies) {
        if (ally.getLastHurtByMob() != null && (ally.tickCount - ally.getLastHurtByMobTimestamp()) < 60) {
            return true;
        }
        for (LivingEntity enemy : enemies) {
            if (ally.distanceToSqr(enemy) <= 100.0D) {
                return true;
            }
        }
        return false;
    }

    private boolean isEnemyEngagingAllies(LivingEntity enemy, List<LivingEntity> allies) {
        if (enemy instanceof Mob mob && mob.getTarget() != null && AlliedFactionHelper.isAllied(this, mob.getTarget())) {
            return true;
        }
        if (enemy.distanceToSqr(this) <= 100.0D) {
            return true;
        }
        for (LivingEntity ally : allies) {
            if (enemy.distanceToSqr(ally) <= 100.0D) {
                return true;
            }
        }
        return false;
    }

    private byte selectDebuffWithRecencyBias(@Nullable Vec3 bestEnemyCandidate, List<LivingEntity> enemies) {
        byte[] allDebuffs = { DEBUFF_WEAKNESS, DEBUFF_SLOWNESS, DEBUFF_POISON };
        List<Holder<MobEffect>> debuffEffects = List.of(MobEffects.WEAKNESS, MobEffects.MOVEMENT_SLOWDOWN, MobEffects.POISON);
        double[] weights = new double[3];
        double totalWeight = 0.0D;

        for (int i = 0; i < 3; i++) {
            boolean needed = false;
            if (bestEnemyCandidate != null) {
                for (LivingEntity enemy : enemies) {
                    if (isWithinSplash(bestEnemyCandidate, enemy, SPLASH_HIT_RADIUS_SQ, 2.2D)
                            && effectNeed(enemy, debuffEffects.get(i)) > 0.0D) {
                        needed = true;
                        break;
                    }
                }
            }
            if (!needed) {
                weights[i] = 0.0D;
                continue;
            }
            weights[i] = (allDebuffs[i] == this.lastDebuffPotion) ? 0.35D : 1.0D;
            totalWeight += weights[i];
        }

        if (totalWeight <= 0.0D) {
            for (int i = 0; i < 3; i++) {
                weights[i] = (allDebuffs[i] == this.lastDebuffPotion) ? 0.35D : 1.0D;
                totalWeight += weights[i];
            }
        }

        double roll = this.getRandom().nextDouble() * totalWeight;
        double accum = 0.0D;
        for (int i = 0; i < 3; i++) {
            accum += weights[i];
            if (roll < accum) {
                this.lastDebuffPotion = allDebuffs[i];
                return allDebuffs[i];
            }
        }
        this.lastDebuffPotion = DEBUFF_POISON;
        return DEBUFF_POISON;
    }

    private void evaluateAndSelectPotion(List<LivingEntity> allies, List<LivingEntity> enemies, @Nullable LivingEntity target) {
        boolean leftEmpty = !hasLeftBuffPotion();
        boolean rightEmpty = !hasRightDebuffPotion();
        if (!leftEmpty && !rightEmpty) {
            return;
        }

        List<Vec3> allyCandidates = (leftEmpty && !allies.isEmpty())
                ? collectSafeAllyCandidates(allies, enemies)
                : List.of();
        List<Vec3> enemyCandidates = (rightEmpty && !enemies.isEmpty())
                ? collectSafeEnemyCandidates(allies, enemies)
                : List.of();

        // 1. Offensive Buff Score (Speed & Strength)
        double bestSpeedScore = 0.0D;
        double bestStrengthScore = 0.0D;
        for (Vec3 candidate : allyCandidates) {
            double speedScore = 0.0D;
            double strengthScore = 0.0D;
            for (LivingEntity ally : allies) {
                if (!isWithinSplash(candidate, ally, SPLASH_HIT_RADIUS_SQ, 2.2D)) {
                    continue;
                }
                float hpRatio = ally.getMaxHealth() > 0.0F ? ally.getHealth() / ally.getMaxHealth() : 1.0F;
                double hpWeight = hpRatio > 0.75F ? 1.0D : (hpRatio >= 0.50F ? 0.55D : 0.15D);
                double engageWeight = isAllyActivelyEngaged(ally, enemies) ? 1.0D : 0.55D;
                speedScore += hpWeight * engageWeight * effectNeed(ally, MobEffects.MOVEMENT_SPEED);
                strengthScore += hpWeight * engageWeight * effectNeed(ally, MobEffects.DAMAGE_BOOST);
            }
            if (speedScore > bestSpeedScore) bestSpeedScore = speedScore;
            if (strengthScore > bestStrengthScore) bestStrengthScore = strengthScore;
        }
        double offensiveScore = Math.max(bestSpeedScore, bestStrengthScore);
        byte bestOffensivePotion;
        if (bestSpeedScore > bestStrengthScore + 1.0E-4D) {
            bestOffensivePotion = BUFF_SPEED;
        } else if (bestStrengthScore > bestSpeedScore + 1.0E-4D) {
            bestOffensivePotion = BUFF_STRENGTH;
        } else {
            bestOffensivePotion = this.getRandom().nextBoolean() ? BUFF_SPEED : BUFF_STRENGTH;
        }

        // 2. Defensive Buff Score (Resistance & Regeneration)
        double bestResScore = 0.0D;
        double bestRegenScore = 0.0D;
        boolean urgentDefensive = false;
        for (Vec3 candidate : allyCandidates) {
            double resScore = 0.0D;
            double regenScore = 0.0D;
            for (LivingEntity ally : allies) {
                if (!isWithinSplash(candidate, ally, SPLASH_HIT_RADIUS_SQ, 2.2D)) {
                    continue;
                }
                float hpRatio = ally.getMaxHealth() > 0.0F ? ally.getHealth() / ally.getMaxHealth() : 1.0F;
                if (hpRatio > 0.75F) {
                    continue;
                }
                double hpWeight = hpRatio <= 0.25F ? 2.80D : (hpRatio <= 0.50F ? 1.75D : 0.85D);
                double resNeed = effectNeed(ally, MobEffects.DAMAGE_RESISTANCE);
                double regenNeed = effectNeed(ally, MobEffects.REGENERATION);
                if (hpRatio <= 0.25F && (resNeed > 0.0D || regenNeed > 0.0D)) {
                    urgentDefensive = true;
                }
                double exposureMult = isAllyExposedToDamage(ally, enemies) ? 1.15D : 0.85D;
                resScore += hpWeight * exposureMult * resNeed;
                regenScore += hpWeight * 1.15D * regenNeed;
            }
            if (resScore > bestResScore) bestResScore = resScore;
            if (regenScore > bestRegenScore) bestRegenScore = regenScore;
        }
        double defensiveScore = Math.max(bestResScore, bestRegenScore);
        byte bestDefensivePotion;
        if (bestRegenScore > bestResScore + 1.0E-4D) {
            bestDefensivePotion = BUFF_REGENERATION;
        } else if (bestResScore > bestRegenScore + 1.0E-4D) {
            bestDefensivePotion = BUFF_RESISTANCE;
        } else {
            bestDefensivePotion = this.getRandom().nextBoolean() ? BUFF_RESISTANCE : BUFF_REGENERATION;
        }

        // 3. Enemy Debuff Score (Weakness, Slowness, Poison)
        double debuffScore = 0.0D;
        Vec3 bestEnemyCandidate = null;
        for (Vec3 candidate : enemyCandidates) {
            double score = 0.0D;
            for (LivingEntity enemy : enemies) {
                if (!isWithinSplash(candidate, enemy, SPLASH_HIT_RADIUS_SQ, 2.2D)) {
                    continue;
                }
                double sumNeed = effectNeed(enemy, MobEffects.WEAKNESS)
                        + effectNeed(enemy, MobEffects.MOVEMENT_SLOWDOWN)
                        + effectNeed(enemy, MobEffects.POISON);
                if (sumNeed <= 1.0E-4D) {
                    continue;
                }
                double debuffNeed = sumNeed >= 2.0D
                        ? (0.85D + 0.40D * Math.min(1.0D, sumNeed - 2.0D))
                        : (sumNeed >= 1.0D ? (0.40D + 0.45D * (sumNeed - 1.0D)) : 0.40D * sumNeed);
                double engageMult = isEnemyEngagingAllies(enemy, allies) ? 1.35D : 0.85D;
                double threatMult = (enemy instanceof Player || enemy instanceof IronGolem || enemy == target) ? 1.20D : 0.80D;
                score += debuffNeed * engageMult * threatMult;
            }
            if (score > debuffScore) {
                debuffScore = score;
                bestEnemyCandidate = candidate;
            }
        }

        // 4. Repetition bias (only when meaningful alternatives exist and not urgent defense)
        if (this.lastSelectedCategory == PotionCategory.OFFENSIVE && offensiveScore > 0.0D
                && (defensiveScore >= MEANINGFUL_OPPORTUNITY_THRESHOLD || debuffScore >= MEANINGFUL_OPPORTUNITY_THRESHOLD)) {
            offensiveScore *= REPETITION_PENALTY;
        } else if (this.lastSelectedCategory == PotionCategory.DEFENSIVE && defensiveScore > 0.0D && !urgentDefensive
                && (offensiveScore >= MEANINGFUL_OPPORTUNITY_THRESHOLD || debuffScore >= MEANINGFUL_OPPORTUNITY_THRESHOLD)) {
            defensiveScore *= REPETITION_PENALTY;
        } else if (this.lastSelectedCategory == PotionCategory.DEBUFF && debuffScore > 0.0D
                && (offensiveScore >= MEANINGFUL_OPPORTUNITY_THRESHOLD || defensiveScore >= MEANINGFUL_OPPORTUNITY_THRESHOLD)) {
            debuffScore *= REPETITION_PENALTY;
        }

        // 5. Normalize and select category by weighted random
        double totalScore = offensiveScore + defensiveScore + debuffScore;
        if (totalScore <= 1.0E-6D) {
            return;
        }

        PotionCategory chosen;
        double roll = this.getRandom().nextDouble() * totalScore;
        if (roll < offensiveScore) {
            chosen = PotionCategory.OFFENSIVE;
        } else if (roll < offensiveScore + defensiveScore) {
            chosen = PotionCategory.DEFENSIVE;
        } else {
            chosen = PotionCategory.DEBUFF;
        }

        this.grabApplied = false;
        this.lastSelectedCategory = chosen;
        switch (chosen) {
            case OFFENSIVE -> {
                this.pendingGrabPotion = bestOffensivePotion;
                setActionState(ACTION_GRAB_BUFF, 33);
            }
            case DEFENSIVE -> {
                this.pendingGrabPotion = bestDefensivePotion;
                setActionState(ACTION_GRAB_BUFF, 33);
            }
            case DEBUFF -> {
                this.pendingGrabPotion = selectDebuffWithRecencyBias(bestEnemyCandidate, enemies);
                setActionState(ACTION_GRAB_DEBUFF, 20);
            }
            default -> {
            }
        }
    }

    /**
     * AI Goal managing Alchemist positioning behind allies, 8-second observation/potion pickup,
     * optimal splash targeting, and invisible flee/repositioning.
     */
    static class AlchemistCombatGoal extends Goal {
        private final PillagerAlchemistEntity alchemist;

        AlchemistCombatGoal(PillagerAlchemistEntity alchemist) {
            this.alchemist = alchemist;
            this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public boolean canUse() {
            LivingEntity target = this.alchemist.getTarget();
            return (target != null && target.isAlive())
                    || this.alchemist.repositionFleeTicks > 0
                    || this.alchemist.getActionState() != ACTION_NONE;
        }

        @Override
        public boolean canContinueToUse() {
            return canUse();
        }

        @Override
        public void tick() {
            LivingEntity target = this.alchemist.getTarget();
            byte action = this.alchemist.getActionState();

            if (action == ACTION_DRINK_INVISIBILITY) {
                this.alchemist.getNavigation().stop();
                return;
            }

            if (this.alchemist.isIndoorBoundsEnforced()
                    && !this.alchemist.isWithinIndoorBounds()
                    && this.alchemist.indoorHomePos != null) {
                if ((this.alchemist.tickCount + this.alchemist.getId()) % 10 == 0) {
                    BlockPos home = this.alchemist.indoorHomePos;
                    this.alchemist.getNavigation().moveTo(home.getX() + 0.5D, home.getY(), home.getZ() + 0.5D, 1.15D);
                }
                return;
            }

            // 1. Movement & Positioning (throttled every 10 ticks unless actively fleeing)
            if (!this.alchemist.isTransitOverride()) {
                if (this.alchemist.repositionFleeTicks > 0) {
                    tickFleeReposition(target);
                    return;
                }

                if (action == ACTION_THROW_BUFF || action == ACTION_THROW_DEBUFF) {
                    this.alchemist.getNavigation().stop();
                } else if (target != null && target.isAlive()) {
                    this.alchemist.getLookControl().setLookAt(target, 30.0F, 30.0F);

                    if ((this.alchemist.tickCount + this.alchemist.getId()) % 10 == 0) {
                        tickTacticalPositioning(target);
                    }
                }
            }

            // 2. Observation & Potion Pickup (8s interval) + Safe Splash Throwing
            if (action != ACTION_NONE) {
                return;
            }

            if (this.alchemist.observeCooldownTicks > 0) {
                this.alchemist.observeCooldownTicks--;
            }

            boolean canPick = this.alchemist.observeCooldownTicks <= 0
                    && (!this.alchemist.hasLeftBuffPotion() || !this.alchemist.hasRightDebuffPotion());

            boolean canThrowLeft = this.alchemist.hasLeftBuffPotion()
                    && this.alchemist.leftReadyDelayTicks <= 0
                    && this.alchemist.throwRecoveryTicks <= 0;

            boolean canThrowRight = this.alchemist.hasRightDebuffPotion()
                    && this.alchemist.rightReadyDelayTicks <= 0
                    && this.alchemist.throwRecoveryTicks <= 0;

            if (!canPick && !canThrowLeft && !canThrowRight) {
                return;
            }

            List<LivingEntity> allies = this.alchemist.gatherNearbyAllies(20.0D);
            List<LivingEntity> enemies = this.alchemist.gatherNearbyEnemies(20.0D, target);

            // Throw ready potion first if a safe optimal target exists
            if (canThrowLeft && !allies.isEmpty()) {
                Vec3 buffPoint = this.alchemist.findOptimalSplashPoint(true, this.alchemist.getLeftHandPotion(), allies, enemies, target);
                if (buffPoint != null) {
                    this.alchemist.pendingThrowPos = buffPoint;
                    this.alchemist.pendingThrowPotion = this.alchemist.getLeftHandPotion();
                    this.alchemist.throwExecuted = false;
                    this.alchemist.getNavigation().stop();
                    this.alchemist.setActionState(ACTION_THROW_BUFF, 20);
                    return;
                }
            }

            if (canThrowRight && !enemies.isEmpty()) {
                Vec3 debuffPoint = this.alchemist.findOptimalSplashPoint(false, this.alchemist.getRightHandPotion(), allies, enemies, target);
                if (debuffPoint != null) {
                    this.alchemist.pendingThrowPos = debuffPoint;
                    this.alchemist.pendingThrowPotion = this.alchemist.getRightHandPotion();
                    this.alchemist.throwExecuted = false;
                    this.alchemist.getNavigation().stop();
                    this.alchemist.setActionState(ACTION_THROW_DEBUFF, 30);
                    return;
                }
            }

            // Otherwise, run observation to evaluate 3-category tactical opportunity for an empty hand
            if (canPick && (!allies.isEmpty() || !enemies.isEmpty())) {
                this.alchemist.observeCooldownTicks = OBSERVE_INTERVAL_TICKS;
                this.alchemist.evaluateAndSelectPotion(allies, enemies, target);
            }
        }

        private void tickTacticalPositioning(LivingEntity target) {
            double targetDistSq = this.alchemist.distanceToSqr(target);

            if (targetDistSq < RETREAT_TRIGGER_DISTANCE_SQ) {
                this.alchemist.retreatingFromThreat = true;
            } else if (targetDistSq >= RETREAT_STOP_DISTANCE_SQ) {
                this.alchemist.retreatingFromThreat = false;
            }

            List<LivingEntity> allies = this.alchemist.gatherNearbyAllies(20.0D);
            double allyAvgX = 0.0D;
            double allyAvgZ = 0.0D;
            boolean hasAllies = !allies.isEmpty();
            if (hasAllies) {
                for (LivingEntity ally : allies) {
                    allyAvgX += ally.getX();
                    allyAvgZ += ally.getZ();
                }
                allyAvgX /= allies.size();
                allyAvgZ /= allies.size();
            }

            // 1. Run away when target gets within 8 blocks until back near 12 blocks
            if (this.alchemist.retreatingFromThreat) {
                double dx = this.alchemist.getX() - target.getX();
                double dz = this.alchemist.getZ() - target.getZ();
                double len = Math.hypot(dx, dz);
                if (len <= 0.01D && hasAllies) {
                    dx = allyAvgX - target.getX();
                    dz = allyAvgZ - target.getZ();
                    len = Math.hypot(dx, dz);
                }
                if (len > 0.01D) {
                    double destX = target.getX() + (dx / len) * PREFERRED_DISTANCE;
                    double destZ = target.getZ() + (dz / len) * PREFERRED_DISTANCE;
                    moveToGround(destX, destZ, 1.25D);
                }
                return;
            }

            // 2. Come closer when 16+ blocks away so potions stay in reach
            if (targetDistSq > ADVANCE_TRIGGER_DISTANCE_SQ) {
                double dx = hasAllies ? (allyAvgX - target.getX()) : (this.alchemist.getX() - target.getX());
                double dz = hasAllies ? (allyAvgZ - target.getZ()) : (this.alchemist.getZ() - target.getZ());
                double len = Math.hypot(dx, dz);
                if (len > 0.01D) {
                    double destX = target.getX() + (dx / len) * PREFERRED_DISTANCE;
                    double destZ = target.getZ() + (dz / len) * PREFERRED_DISTANCE;
                    moveToGround(destX, destZ, 1.05D);
                } else {
                    this.alchemist.getNavigation().moveTo(target, 1.05D);
                }
                return;
            }

            // 3. Optimal 8-16 block band: stay ~12 blocks from target while tagging behind allies
            if (hasAllies) {
                double dx = allyAvgX - target.getX();
                double dz = allyAvgZ - target.getZ();
                double allyDist = Math.hypot(dx, dz);
                if (allyDist > 0.01D) {
                    double desiredDist = Mth.clamp(allyDist + 4.5D, 10.0D, 13.5D);
                    double destX = target.getX() + (dx / allyDist) * desiredDist;
                    double destZ = target.getZ() + (dz / allyDist) * desiredDist;
                    if (this.alchemist.distanceToSqr(destX, this.alchemist.getY(), destZ) > 2.25D) {
                        moveToGround(destX, destZ, 1.0D);
                    } else {
                        this.alchemist.getNavigation().stop();
                    }
                    return;
                }
            }

            // Solo fallback within 8-16 blocks: settle near 12 blocks
            if (targetDistSq < 10.5D * 10.5D || targetDistSq > 13.5D * 13.5D) {
                double dx = this.alchemist.getX() - target.getX();
                double dz = this.alchemist.getZ() - target.getZ();
                double len = Math.hypot(dx, dz);
                if (len > 0.01D) {
                    double destX = target.getX() + (dx / len) * PREFERRED_DISTANCE;
                    double destZ = target.getZ() + (dz / len) * PREFERRED_DISTANCE;
                    moveToGround(destX, destZ, 1.0D);
                }
            } else {
                this.alchemist.getNavigation().stop();
            }
        }

        private void tickFleeReposition(@Nullable LivingEntity target) {
            if ((this.alchemist.tickCount + this.alchemist.getId()) % 8 != 0) {
                return;
            }
            List<LivingEntity> enemies = this.alchemist.gatherNearbyEnemies(20.0D, target);
            LivingEntity nearestThreat = findNearestEntity(this.alchemist.position(), enemies);

            // End flee early once safely out of melee reach (>= 12.5m) after initial sprint burst
            if (this.alchemist.repositionFleeTicks < 130
                    && (nearestThreat == null || this.alchemist.distanceToSqr(nearestThreat) >= INVIS_FLEE_STOP_DISTANCE_SQ)) {
                this.alchemist.repositionFleeTicks = 0;
                this.alchemist.getNavigation().stop();
                return;
            }

            if (nearestThreat != null) {
                double dx = this.alchemist.getX() - nearestThreat.getX();
                double dz = this.alchemist.getZ() - nearestThreat.getZ();
                double len = Math.hypot(dx, dz);
                if (len > 0.01D) {
                    double destX = nearestThreat.getX() + (dx / len) * 13.5D;
                    double destZ = nearestThreat.getZ() + (dz / len) * 13.5D;
                    moveToGround(destX, destZ, 1.35D);
                }
            }
        }

        private void moveToGround(double destX, double destZ, double speed) {
            if (this.alchemist.isIndoorBoundsEnforced()
                    && this.alchemist.indoorBoundsMin != null
                    && this.alchemist.indoorBoundsMax != null
                    && this.alchemist.indoorHomePos != null) {
                destX = Mth.clamp(destX, this.alchemist.indoorBoundsMin.getX() + 0.5D, this.alchemist.indoorBoundsMax.getX() + 0.5D);
                destZ = Mth.clamp(destZ, this.alchemist.indoorBoundsMin.getZ() + 0.5D, this.alchemist.indoorBoundsMax.getZ() + 0.5D);
                double floorY = this.alchemist.indoorHomePos.getY();
                this.alchemist.getNavigation().moveTo(destX, floorY, destZ, speed);
                return;
            }

            int bx = Mth.floor(destX);
            int bz = Mth.floor(destZ);
            double destY = this.alchemist.getY();
            if (this.alchemist.level().hasChunk(bx >> 4, bz >> 4)) {
                int topY = this.alchemist.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
                if (Math.abs(topY - this.alchemist.getY()) <= 4.0D) {
                    destY = topY;
                }
            }
            BlockPos destPos = BlockPos.containing(destX, destY, destZ);
            if (!this.alchemist.level().getFluidState(destPos.below()).isEmpty()) {
                return;
            }
            this.alchemist.getNavigation().moveTo(destX, destY, destZ, speed);
        }
    }
}
