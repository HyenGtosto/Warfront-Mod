package com.warfront.entity;

import com.warfront.mission.site.MissionSiteAnchorResolver;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * Pillager Scout — fast, evasive skirmisher dual-wielding daggers.
 */
public class PillagerScoutEntity extends AbstractWarfrontPillager {

    private static final EntityDataAccessor<Boolean> DAGGERS_DRAWN =
            SynchedEntityData.defineId(PillagerScoutEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Byte> ACTION_STATE =
            SynchedEntityData.defineId(PillagerScoutEntity.class, EntityDataSerializers.BYTE);

    public static final byte ACTION_NONE = 0;
    public static final byte ACTION_UNSHEATHE = 1;
    public static final byte ACTION_SHEATHE = 2;
    public static final byte ACTION_ATTACK1 = 3;
    public static final byte ACTION_ATTACK2 = 4;
    public static final byte ACTION_LOOK = 5;
    public static final byte ACTION_ALERT = 6;
    public static final byte ACTION_SMOKE_BOMB = 7;

    public static final int SMOKE_BOMB_ACTION_TICKS = 20;
    public static final int SMOKE_BOMB_IMPACT_TICKS = 13;
    public static final int SMOKE_BOMB_COOLDOWN_TICKS = 240;
    public static final float SMOKE_BOMB_RADIUS = 4.2F;
    public static final int SMOKE_BOMB_DURATION_TICKS = 90;

    private static final RawAnimation WALK = RawAnimation.begin().thenLoop("walk");
    private static final RawAnimation RUN = RawAnimation.begin().thenLoop("run");
    private static final RawAnimation UNSHEATHE = RawAnimation.begin().thenPlay("unsheathe");
    private static final RawAnimation SHEATHE = RawAnimation.begin().thenPlay("sheathe");
    private static final RawAnimation ATTACK1 = RawAnimation.begin().thenPlay("attack1");
    private static final RawAnimation ATTACK2 = RawAnimation.begin().thenPlay("attack2");
    private static final RawAnimation LOOK = RawAnimation.begin().thenPlay("look");
    private static final RawAnimation ALERT = RawAnimation.begin().thenPlay("alert");
    private static final RawAnimation SMOKE_BOMB = RawAnimation.begin().thenPlay("smoke_bomb");

    private boolean alternateAttack = false;
    private int actionTicks = 0;
    private LivingEntity pendingAttackTarget = null;
    private int attackImpactTicks = -1;
    private int leapCooldownTicks = 0;
    private int smokeBombCooldownTicks = 0;
    private int smokeBombImpactTicks = -1;
    private int smokeRetreatTicks = 0;
    private boolean tacticalSprint = false;
    private byte lastActionState = ACTION_NONE;

    public PillagerScoutEntity(EntityType<? extends AbstractIllager> entityType, Level level) {
        super(entityType, level);
        this.xpReward = 6;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 16.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.28D)
                .add(Attributes.ATTACK_DAMAGE, 5.0D)
                .add(Attributes.ARMOR, 2.0D)
                .add(Attributes.FOLLOW_RANGE, 48.0D);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DAGGERS_DRAWN, false);
        builder.define(ACTION_STATE, ACTION_NONE);
    }

    public boolean areDaggersDrawn() {
        return this.entityData.get(DAGGERS_DRAWN);
    }

    public void setDaggersDrawn(boolean drawn) {
        this.entityData.set(DAGGERS_DRAWN, drawn);
    }

    public byte getActionState() {
        return this.entityData.get(ACTION_STATE);
    }

    public void setActionState(byte state, int durationTicks) {
        this.entityData.set(ACTION_STATE, state);
        this.actionTicks = durationTicks;
    }

    public void setTacticalSprint(boolean tacticalSprint) {
        this.tacticalSprint = tacticalSprint;
    }

    public boolean isAmbushScout() {
        return this.getTags().contains("warfront_ambush_scout");
    }

    public boolean isUsingSmokeBomb() {
        return getActionState() == ACTION_SMOKE_BOMB || this.smokeBombImpactTicks >= 0;
    }

    public boolean isSmokeBombImpactPending() {
        return this.smokeBombImpactTicks > 0;
    }

    public boolean isSmokeRetreating() {
        return this.smokeRetreatTicks > 0;
    }

    public boolean canUseSmokeBomb() {
        return this.smokeBombCooldownTicks <= 0
                && this.smokeBombImpactTicks < 0
                && getActionState() != ACTION_SMOKE_BOMB;
    }

    public boolean triggerSmokeBomb() {
        if (!canUseSmokeBomb()) {
            return false;
        }
        setActionState(ACTION_SMOKE_BOMB, SMOKE_BOMB_ACTION_TICKS);
        this.smokeBombImpactTicks = SMOKE_BOMB_IMPACT_TICKS;
        this.smokeBombCooldownTicks = SMOKE_BOMB_COOLDOWN_TICKS;
        this.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 0.9F, 1.4F);
        return true;
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new com.warfront.ai.goal.ScoutReconGoal(this));
        this.goalSelector.addGoal(1, new ScoutSmokeRetreatGoal(this));
        this.goalSelector.addGoal(2, new Raider.HoldGroundAttackGoal(this, 10.0F));
        this.goalSelector.addGoal(3, new MeleeAttackGoal(this, 1.20D, false));
        this.goalSelector.addGoal(8, new WaterAvoidingRandomStrollGoal(this, 1.0D));
        this.goalSelector.addGoal(9, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(10, new RandomLookAroundGoal(this));

        this.targetSelector.addGoal(1, new HurtByTargetGoal(this, Raider.class).setAlertOthers());
        // Condition player targeting so random passive sightings don't bypass the spyglass look mechanic and ambush scouts obey ScoutAmbushGoal
        this.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Player.class, 10, true, false,
                living -> !this.isAmbushScout()
                        && living instanceof Player player
                        && !player.isCreative()
                        && !player.isSpectator()
                        && (this.areDaggersDrawn() || this.getTarget() != null)));
        this.targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(this, AbstractVillager.class, true));
        this.targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(this, IronGolem.class, true));
        this.targetSelector.addGoal(4, new NearestAttackableTargetGoal<>(this, Monster.class, 10, true, false,
                target -> !AlliedFactionHelper.isAllied(this, target)));
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!this.level().isClientSide) {
            byte currentAction = getActionState();
            if (currentAction == ACTION_LOOK || currentAction == ACTION_ALERT) {
                // Interrupted by player attack!
                // Cancel look/alert state, immediately draw daggers to defend
                setActionState(ACTION_NONE, 0);
                setDaggersDrawn(true);
                setActionState(ACTION_UNSHEATHE, 18);
                if (source.getEntity() instanceof LivingEntity attacker) {
                    this.setTarget(attacker);
                }
            }
        }
        return super.hurt(source, amount);
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (!this.level().isClientSide) {
            LivingEntity target = this.getTarget();
            boolean hasTarget = target != null && target.isAlive();
            this.setAggressive(hasTarget);
            this.setSprinting((hasTarget || this.tacticalSprint) && (this.getDeltaMovement().horizontalDistanceSqr() > 0.005D));

            if (this.actionTicks > 0) {
                this.actionTicks--;
                if (this.actionTicks <= 0) {
                    this.entityData.set(ACTION_STATE, ACTION_NONE);
                }
            }

            if (this.leapCooldownTicks > 0) {
                this.leapCooldownTicks--;
            }

            if (this.smokeBombCooldownTicks > 0) {
                this.smokeBombCooldownTicks--;
            }

            if (this.smokeRetreatTicks > 0) {
                this.smokeRetreatTicks--;
            }

            if (this.smokeBombImpactTicks > 0) {
                this.smokeBombImpactTicks--;
                if (this.smokeBombImpactTicks == 0) {
                    this.smokeBombImpactTicks = -1;
                    if (this.level() instanceof ServerLevel serverLevel) {
                        SmokeScreenEntity smoke = new SmokeScreenEntity(
                                serverLevel,
                                this.getX(),
                                this.getY() + 0.1D,
                                this.getZ(),
                                SMOKE_BOMB_RADIUS,
                                SMOKE_BOMB_DURATION_TICKS
                        );
                        smoke.setOwnerUuid(this.getUUID());
                        serverLevel.addFreshEntity(smoke);
                        serverLevel.playSound(null, this.blockPosition(), SoundEvents.SPLASH_POTION_BREAK, SoundSource.HOSTILE, 1.0F, 0.85F);
                        serverLevel.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, this.getX(), this.getY() + 0.25D, this.getZ(), 18, 0.45D, 0.2D, 0.45D, 0.02D);
                        serverLevel.sendParticles(ParticleTypes.LARGE_SMOKE, this.getX(), this.getY() + 0.25D, this.getZ(), 14, 0.4D, 0.2D, 0.4D, 0.04D);
                    }
                }
            }

            // Evasive retreat leap & defensive smoke bomb when wounded below 50% HP (regional patrol Scouts)
            if (!isAmbushScout() && hasTarget && this.getHealth() <= 10.0F && canUseSmokeBomb()) {
                if (triggerSmokeBomb()) {
                    this.smokeRetreatTicks = SMOKE_BOMB_IMPACT_TICKS + 80;
                }
            }
            if (!isSmokeBombImpactPending() && hasTarget && this.getHealth() <= 11.0F && this.leapCooldownTicks <= 0) {
                double distSq = this.distanceToSqr(target);
                if (distSq < 12.25D) { // Within 3.5 blocks
                    Vec3 jumpVec = this.position().subtract(target.position()).normalize().scale(0.75D).add(0.0D, 0.35D, 0.0D);
                    this.setDeltaMovement(jumpVec);
                    this.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 1.0F, 1.8F);
                    this.leapCooldownTicks = 140; // 7 seconds cooldown
                }
            }

            // Damage impact frame calculation (contact frame at 5 ticks)
            if (this.attackImpactTicks > 0) {
                this.attackImpactTicks--;
                if (this.pendingAttackTarget != null && this.pendingAttackTarget.isAlive()) {
                    this.getLookControl().setLookAt(this.pendingAttackTarget, 30.0F, 30.0F);
                }
                if (this.attackImpactTicks == 0) {
                    this.attackImpactTicks = -1;
                    if (this.pendingAttackTarget != null && this.pendingAttackTarget.isAlive()) {
                        double reach = this.getBbWidth() * 2.0F + this.pendingAttackTarget.getBbWidth() + 1.0D;
                        if (this.distanceToSqr(this.pendingAttackTarget) <= reach * reach) {
                            super.doHurtTarget(this.pendingAttackTarget);
                            this.playSound(SoundEvents.PLAYER_ATTACK_CRIT, 1.0F, 1.2F);
                        }
                    }
                    this.pendingAttackTarget = null;
                }
            }

            // Stance management: unsheathe when target acquired, sheathe when peaceful (do not interrupt smoke bomb)
            if (!isUsingSmokeBomb() && this.actionTicks <= 0) {
                if (hasTarget && !areDaggersDrawn()) {
                    setDaggersDrawn(true);
                    setActionState(ACTION_UNSHEATHE, 18);
                } else if (!hasTarget && areDaggersDrawn() && this.tickCount % 40 == 0) {
                    setDaggersDrawn(false);
                    setActionState(ACTION_SHEATHE, 18);
                }
            }
        }
    }

    @Override
    public void die(DamageSource damageSource) {
        super.die(damageSource);
        this.attackImpactTicks = -1;
        this.smokeBombImpactTicks = -1;
        this.smokeRetreatTicks = 0;
        this.pendingAttackTarget = null;
    }

    @Override
    public boolean doHurtTarget(Entity target) {
        if (!(target instanceof LivingEntity livingTarget)) return false;
        if (this.attackImpactTicks > 0) return false;

        if (!this.level().isClientSide) {
            this.pendingAttackTarget = livingTarget;
            this.attackImpactTicks = 5; // Contact frame at 5 ticks (~0.25s)
            byte attackType = alternateAttack ? ACTION_ATTACK2 : ACTION_ATTACK1;
            alternateAttack = !alternateAttack;
            setActionState(attackType, 10);
            this.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 1.0F, 1.3F);
        }
        return true;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, CONTROLLER_MOVEMENT, 4, this::movementPredicate));
        controllers.add(new AnimationController<>(this, CONTROLLER_COMBAT, 2, this::actionPredicate));
    }

    private PlayState movementPredicate(AnimationState<PillagerScoutEntity> state) {
        byte action = getActionState();
        if (action == ACTION_LOOK || action == ACTION_ALERT || action == ACTION_SMOKE_BOMB) {
            return PlayState.STOP;
        }
        boolean isMoving = state.isMoving()
                || this.walkAnimation.isMoving()
                || this.walkAnimation.speed() > 0.001F
                || state.getLimbSwingAmount() > 0.001F
                || (this.getDeltaMovement().horizontalDistanceSqr() > 0.00005D)
                || (this.getX() != this.xo || this.getZ() != this.zo);
        if (isMoving) {
            if (this.isSprinting() || this.isAggressive() || (this.getTarget() != null && this.getTarget().isAlive())) {
                return state.setAndContinue(RUN);
            }
            return state.setAndContinue(WALK);
        }
        return PlayState.STOP;
    }

    private PlayState actionPredicate(AnimationState<PillagerScoutEntity> state) {
        byte action = getActionState();
        if (action != this.lastActionState) {
            state.getController().forceAnimationReset();
            this.lastActionState = action;
        }

        return switch (action) {
            case ACTION_LOOK -> state.setAndContinue(LOOK);
            case ACTION_ALERT -> state.setAndContinue(ALERT);
            case ACTION_SMOKE_BOMB -> state.setAndContinue(SMOKE_BOMB);
            case ACTION_UNSHEATHE -> state.setAndContinue(UNSHEATHE);
            case ACTION_SHEATHE -> state.setAndContinue(SHEATHE);
            case ACTION_ATTACK1 -> state.setAndContinue(ATTACK1);
            case ACTION_ATTACK2 -> state.setAndContinue(ATTACK2);
            default -> {
                if (this.swinging && state.getController().getAnimationState() == AnimationController.State.STOPPED) {
                    state.getController().forceAnimationReset();
                    yield state.setAndContinue(alternateAttack ? ATTACK2 : ATTACK1);
                }
                yield PlayState.STOP;
            }
        };
    }

    @Override
    public AbstractIllager.IllagerArmPose getArmPose() {
        if (this.isAggressive()) {
            return AbstractIllager.IllagerArmPose.ATTACKING;
        }
        return AbstractIllager.IllagerArmPose.NEUTRAL;
    }

    /**
     * Post-smoke-bomb tactical retreat sprint for regional field Scouts while retaining target aggro.
     */
    private static final class ScoutSmokeRetreatGoal extends Goal {
        private static final double RETREAT_SPEED = 1.32D;

        private final PillagerScoutEntity scout;
        private BlockPos escapePos = null;
        private int repathTicks = 0;

        ScoutSmokeRetreatGoal(PillagerScoutEntity scout) {
            this.scout = scout;
            this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public boolean canUse() {
            return this.scout.isAlive() && !this.scout.isAmbushScout() && this.scout.isSmokeRetreating();
        }

        @Override
        public boolean canContinueToUse() {
            return canUse();
        }

        @Override
        public void start() {
            this.escapePos = null;
            this.repathTicks = 0;
        }

        @Override
        public void stop() {
            this.scout.setTacticalSprint(false);
            this.scout.getNavigation().stop();
            this.escapePos = null;
        }

        @Override
        public void tick() {
            if (!(this.scout.level() instanceof ServerLevel serverLevel)) {
                return;
            }
            LivingEntity threat = this.scout.getTarget();
            if (threat == null || !threat.isAlive()) {
                threat = this.scout.getLastHurtByMob();
            }

            if (this.scout.isSmokeBombImpactPending() || this.scout.getActionState() == ACTION_SMOKE_BOMB) {
                this.scout.setTacticalSprint(false);
                this.scout.getNavigation().stop();
                if (threat != null) {
                    this.scout.getLookControl().setLookAt(threat, 30.0F, 30.0F);
                }
                return;
            }

            this.scout.setTacticalSprint(true);
            if (this.repathTicks > 0) {
                this.repathTicks--;
            }

            boolean needWaypoint = this.escapePos == null
                    || this.scout.blockPosition().closerThan(this.escapePos, 2.5D)
                    || (this.repathTicks <= 0 && this.scout.getNavigation().isDone());
            if (needWaypoint) {
                this.escapePos = pickRetreatWaypoint(serverLevel, threat);
                this.repathTicks = 15;
            }
            if (this.escapePos != null && (this.scout.getNavigation().isDone() || this.scout.tickCount % 10 == 0)) {
                this.scout.getNavigation().moveTo(
                        this.escapePos.getX() + 0.5D,
                        this.escapePos.getY(),
                        this.escapePos.getZ() + 0.5D,
                        RETREAT_SPEED
                );
            }
        }

        private BlockPos pickRetreatWaypoint(ServerLevel level, LivingEntity threat) {
            Vec3 away = null;
            if (threat != null) {
                Vec3 delta = this.scout.position().subtract(threat.position());
                Vec3 horiz = new Vec3(delta.x, 0.0D, delta.z);
                if (horiz.lengthSqr() > 1.0E-4D) {
                    away = horiz.normalize();
                }
            }
            double baseAngle = away != null
                    ? Math.atan2(away.z, away.x)
                    : this.scout.getRandom().nextDouble() * Math.PI * 2.0D;

            BlockPos best = null;
            double bestDistSq = -1.0D;
            for (int attempt = 0; attempt < 16; attempt++) {
                double spread = (this.scout.getRandom().nextDouble() - 0.5D) * Math.PI * 0.9D;
                double angle = baseAngle + spread;
                double dist = 14.0D + this.scout.getRandom().nextDouble() * 6.0D;
                int tx = (int) Math.round(this.scout.getX() + Math.cos(angle) * dist);
                int tz = (int) Math.round(this.scout.getZ() + Math.sin(angle) * dist);

                int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, tx, tz);
                if (y == Integer.MIN_VALUE) {
                    continue;
                }
                BlockPos cand = new BlockPos(tx, y, tz);
                if (!level.getFluidState(cand).isEmpty() || !level.getFluidState(cand.below()).isEmpty()) {
                    continue;
                }
                BlockState below = level.getBlockState(cand.below());
                if (!below.blocksMotion() || level.getBlockState(cand).blocksMotion() || level.getBlockState(cand.above()).blocksMotion()) {
                    continue;
                }
                double score = threat != null ? cand.distToCenterSqr(threat.getX(), cand.getY(), threat.getZ()) : cand.distSqr(this.scout.blockPosition());
                if (score > bestDistSq) {
                    bestDistSq = score;
                    best = cand;
                }
            }
            if (best == null) {
                double angle = baseAngle;
                int tx = (int) Math.round(this.scout.getX() + Math.cos(angle) * 14.0D);
                int tz = (int) Math.round(this.scout.getZ() + Math.sin(angle) * 14.0D);
                best = new BlockPos(tx, this.scout.getBlockY(), tz);
            }
            return best;
        }
    }
}
