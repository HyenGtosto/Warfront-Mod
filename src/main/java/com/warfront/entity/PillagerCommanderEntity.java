package com.warfront.entity;

import com.warfront.ai.CommanderOrder;
import com.warfront.ai.MeleeEngagementManager;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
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
import net.minecraft.world.level.levelgen.Heightmap;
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
 * Pillager Commander — general and tactician.
 * Holds backline position behind frontline troops, rallying them with banner swings
 * and sword raises until personally threatened, where he draws his sword for fierce melee defense.
 */
public class PillagerCommanderEntity extends AbstractWarfrontPillager {

    public static final byte ACTION_NONE = 0;
    public static final byte ACTION_UNSHEATHE = 1;
    public static final byte ACTION_SHEATHE = 2;
    public static final byte ACTION_ATTACK1 = 3;
    public static final byte ACTION_ATTACK2 = 4;
    public static final byte ACTION_SWORD_RAISE = 5;
    public static final byte ACTION_BANNER_SWING = 6;

    private static final EntityDataAccessor<Byte> ACTION_STATE =
            SynchedEntityData.defineId(PillagerCommanderEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Boolean> SWORD_DRAWN =
            SynchedEntityData.defineId(PillagerCommanderEntity.class, EntityDataSerializers.BOOLEAN);

    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop("idle");
    private static final RawAnimation WALK = RawAnimation.begin().thenLoop("walk");
    private static final RawAnimation RUN = RawAnimation.begin().thenLoop("run");
    private static final RawAnimation UNSHEATHE = RawAnimation.begin().thenPlay("unsheathe");
    private static final RawAnimation SHEATHE = RawAnimation.begin().thenPlay("sheathe");
    private static final RawAnimation ATTACK1 = RawAnimation.begin().thenPlay("attack1");
    private static final RawAnimation ATTACK2 = RawAnimation.begin().thenPlay("attack2");
    private static final RawAnimation SWORD_RAISE = RawAnimation.begin().thenPlay("sword_raise");
    private static final RawAnimation BANNER_SWING = RawAnimation.begin().thenPlay("banner_swing");

    private int actionDurationTicks = 0;
    private int attackCooldownTicks = 0;
    private boolean alternateAttack = false;
    private LivingEntity pendingAttackTarget = null;
    private int attackImpactTicks = -1;
    private byte lastActionState = ACTION_NONE;
    private int lastHitTargetTick = 0;
    private int sheatheCooldownTicks = 0;
    private int tacticalCycleTimer = 300;
    private CommanderOrder lastIssuedOrder = CommanderOrder.NONE;
    private int lastThreatCheckTick = -100;
    private boolean cachedDirectlyThreatened = false;

    public PillagerCommanderEntity(EntityType<? extends AbstractIllager> entityType, Level level) {
        super(entityType, level);
        this.xpReward = 12;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 25.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.21D)
                .add(Attributes.ATTACK_DAMAGE, 8.5D)
                .add(Attributes.ARMOR, 7.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.25D)
                .add(Attributes.FOLLOW_RANGE, 36.0D);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(ACTION_STATE, ACTION_NONE);
        builder.define(SWORD_DRAWN, false);
    }

    public byte getActionState() {
        return this.entityData.get(ACTION_STATE);
    }

    public void setActionState(byte state, int durationTicks) {
        this.entityData.set(ACTION_STATE, state);
        this.actionDurationTicks = durationTicks;
    }

    public boolean isSwordDrawn() {
        return this.entityData.get(SWORD_DRAWN);
    }

    public void setSwordDrawn(boolean drawn) {
        this.entityData.set(SWORD_DRAWN, drawn);
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new CommanderTacticsGoal(this));
        this.goalSelector.addGoal(2, new CommanderMeleeGoal(this, 1.05D));
        this.goalSelector.addGoal(8, new WaterAvoidingRandomStrollGoal(this, 1.0D));
        this.goalSelector.addGoal(9, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(10, new RandomLookAroundGoal(this));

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
        if (!this.level().isClientSide) {
            LivingEntity target = this.getTarget();
            boolean hasTarget = target != null && target.isAlive();
            this.setAggressive(hasTarget);
            this.setSprinting(hasTarget && isDirectlyThreatened() && (this.getDeltaMovement().horizontalDistanceSqr() > 0.005D));

            if (this.sheatheCooldownTicks > 0) {
                this.sheatheCooldownTicks--;
            }

            // 12-second hit timeout: sheathe sword if no hits landed for 240 ticks, retaining aggro on target
            if (this.isSwordDrawn()) {
                if (this.tickCount - this.lastHitTargetTick >= 240) {
                    this.setSwordDrawn(false);
                    this.setActionState(ACTION_SHEATHE, 20);
                    this.sheatheCooldownTicks = 80; // 4s grace cooldown before re-drawing
                    this.lastHitTargetTick = 0;
                    this.getNavigation().stop();
                    this.playSound(SoundEvents.ARMOR_EQUIP_IRON.value(), 1.0F, 0.9F);
                }
            }

            if (this.actionDurationTicks > 0) {
                this.actionDurationTicks--;
                if (this.actionDurationTicks <= 0) {
                    this.entityData.set(ACTION_STATE, ACTION_NONE);
                }
            }

            if (this.attackCooldownTicks > 0) {
                this.attackCooldownTicks--;
            }

            // Damage impact frame calculation (contact frame at 8 ticks)
            if (this.attackImpactTicks > 0) {
                this.attackImpactTicks--;
                if (this.pendingAttackTarget != null && this.pendingAttackTarget.isAlive()) {
                    this.getLookControl().setLookAt(this.pendingAttackTarget, 30.0F, 30.0F);
                }
                if (this.attackImpactTicks == 0) {
                    this.attackImpactTicks = -1;
                    if (this.pendingAttackTarget != null && this.pendingAttackTarget.isAlive()) {
                        double reach = this.getBbWidth() * 2.0F + this.pendingAttackTarget.getBbWidth() + 1.2D;
                        if (this.distanceToSqr(this.pendingAttackTarget) <= reach * reach) {
                            super.doHurtTarget(this.pendingAttackTarget);
                            this.lastHitTargetTick = this.tickCount; // Refresh 12-second timer on successful hit!
                            this.playSound(SoundEvents.PLAYER_ATTACK_CRIT, 1.0F, 0.85F);
                        }
                    }
                    this.pendingAttackTarget = null;
                }
            }
        }
    }

    @Override
    public void die(DamageSource damageSource) {
        super.die(damageSource);
        this.attackImpactTicks = -1;
        this.pendingAttackTarget = null;
    }

    public boolean isDirectlyThreatened() {
        LivingEntity target = getTarget();
        if (target == null || !target.isAlive()) return false;

        double distSq = distanceToSqr(target);

        // Player is right in face (< 4 blocks)
        if (distSq < 16.0D) {
            return true;
        }

        // Sheathe grace cooldown: prevents instant re-unsheathing after 12s timeout
        if (this.sheatheCooldownTicks > 0) {
            return false;
        }

        // Commander took very recent damage from a hostile attacker (within 3 seconds)
        LivingEntity lastAttacker = this.getLastHurtByMob();
        if (lastAttacker != null
                && !AlliedFactionHelper.isAllied(this, lastAttacker)
                && (this.tickCount - this.getLastHurtByMobTimestamp() < 60)) {
            return true;
        }

        // Currently drawn sword melee stance continues until timeout or target loss
        if (this.isSwordDrawn()) {
            return true;
        }

        // Short-circuit BEFORE running 36x36x36 AABB scan if target is >= 10m away
        if (distSq >= 100.0D) {
            return false;
        }

        // Cache 18m AABB ally scan for 5 ticks
        if (this.tickCount - this.lastThreatCheckTick >= 5) {
            this.lastThreatCheckTick = this.tickCount;
            List<AbstractIllager> allies = this.level().getEntitiesOfClass(
                    AbstractIllager.class,
                    this.getBoundingBox().inflate(18.0D),
                    e -> e != this && e.isAlive()
            );
            this.cachedDirectlyThreatened = allies.isEmpty();
        }
        return this.cachedDirectlyThreatened;
    }

    @Override
    public boolean doHurtTarget(Entity target) {
        if (!(target instanceof LivingEntity livingTarget)) return false;
        if (this.attackImpactTicks > 0 || this.actionDurationTicks > 0 || this.attackCooldownTicks > 0) return false;

        if (!this.level().isClientSide) {
            this.pendingAttackTarget = livingTarget;
            this.attackImpactTicks = 8; // Contact frame at 8 ticks (~0.4s)
            this.attackCooldownTicks = 24; // 18 ticks animation + 6 ticks recovery
            byte attackType = alternateAttack ? ACTION_ATTACK2 : ACTION_ATTACK1;
            alternateAttack = !alternateAttack;
            setActionState(attackType, 18);
            this.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 1.0F, 0.9F);
        }
        return true;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, CONTROLLER_MOVEMENT, 4, this::movementPredicate));
        controllers.add(new AnimationController<>(this, CONTROLLER_COMBAT, 2, this::actionPredicate));
    }

    private PlayState movementPredicate(AnimationState<PillagerCommanderEntity> state) {
        boolean isMoving = state.isMoving()
                || this.walkAnimation.isMoving()
                || this.walkAnimation.speed() > 0.001F
                || state.getLimbSwingAmount() > 0.001F
                || (this.getDeltaMovement().horizontalDistanceSqr() > 0.00005D)
                || (this.getX() != this.xo || this.getZ() != this.zo);
        if (isMoving) {
            if (this.isSprinting() || this.isAggressive() || (this.getTarget() != null && isDirectlyThreatened())) {
                return state.setAndContinue(RUN);
            }
            return state.setAndContinue(WALK);
        }
        return state.setAndContinue(IDLE);
    }

    private PlayState actionPredicate(AnimationState<PillagerCommanderEntity> state) {
        byte action = getActionState();
        if (action != this.lastActionState) {
            state.getController().forceAnimationReset();
            this.lastActionState = action;
        }

        return switch (action) {
            case ACTION_BANNER_SWING -> state.setAndContinue(BANNER_SWING);
            case ACTION_SWORD_RAISE -> state.setAndContinue(SWORD_RAISE);
            case ACTION_UNSHEATHE -> state.setAndContinue(UNSHEATHE);
            case ACTION_SHEATHE -> state.setAndContinue(SHEATHE);
            case ACTION_ATTACK1 -> state.setAndContinue(ATTACK1);
            case ACTION_ATTACK2 -> state.setAndContinue(ATTACK2);
            default -> {
                state.getController().forceAnimationReset();
                yield PlayState.STOP;
            }
        };
    }

    @Override
    public AbstractIllager.IllagerArmPose getArmPose() {
        if (isSwordDrawn() || isAggressive()) {
            return AbstractIllager.IllagerArmPose.ATTACKING;
        }
        return AbstractIllager.IllagerArmPose.NEUTRAL;
    }

    /**
     * Executes Offensive Formation via sword raise animation:
     * - Broadcasts {@link CommanderOrder#OFFENSIVE} for 20s (400 ticks): +25% ranged reload speed and trigger-discipline bypass.
     * - Expands player melee engagement limit to 4 with lateral pincer flanking.
     */
    public void castSwordRaise() {
        setActionState(ACTION_SWORD_RAISE, 28);
        this.playSound(SoundEvents.PILLAGER_CELEBRATE, 1.2F, 1.0F);
        this.getNavigation().stop();
        broadcastOrder(CommanderOrder.OFFENSIVE, 400);
    }

    /**
     * Executes Defensive Formation via flag rally banner swing:
     * - Broadcasts {@link CommanderOrder#DEFENSIVE} for 20s (400 ticks): full ranged line-of-fire/AoE discipline and Warrior shield-wall line.
     * - Reduces player melee engagement limit to 1 so reserve Warriors hold formation.
     */
    public void castFlagRally() {
        setActionState(ACTION_BANNER_SWING, 52);
        this.playSound(SoundEvents.RAID_HORN.value(), 1.5F, 1.0F);
        this.getNavigation().stop();
        broadcastOrder(CommanderOrder.DEFENSIVE, 400);
    }

    private void broadcastOrder(CommanderOrder order, int durationTicks) {
        this.lastIssuedOrder = order;
        if (!(this.level() instanceof ServerLevel sl)) {
            return;
        }

        boolean offensive = (order == CommanderOrder.OFFENSIVE);
        var selfParticle = offensive ? ParticleTypes.FLAME : ParticleTypes.ENCHANT;
        var allyParticle = offensive ? ParticleTypes.ANGRY_VILLAGER : ParticleTypes.HAPPY_VILLAGER;
        sl.sendParticles(selfParticle, this.getX(), this.getEyeY() + 0.7D, this.getZ(), 10, 0.45D, 0.45D, 0.45D, 0.05D);

        List<LivingEntity> allies = this.level().getEntitiesOfClass(
                LivingEntity.class,
                this.getBoundingBox().inflate(24.0D),
                e -> e.isAlive() && AlliedFactionHelper.isAllied(this, e)
        );
        for (LivingEntity ally : allies) {
            if (ally instanceof AbstractWarfrontPillager pillager) {
                pillager.applyCommanderOrder(order, durationTicks);
            }
            sl.sendParticles(allyParticle, ally.getX(), ally.getY() + ally.getBbHeight() * 0.75D, ally.getZ(), 4, 0.25D, 0.25D, 0.25D, 0.03D);
        }

        List<Player> players = this.level().getEntitiesOfClass(
                Player.class,
                this.getBoundingBox().inflate(24.0D),
                p -> p.isAlive() && !AlliedFactionHelper.isAllied(this, p)
        );
        for (Player player : players) {
            MeleeEngagementManager.applyCommanderOrder(player.getUUID(), this.level(), order, durationTicks);
        }

        LivingEntity target = this.getTarget();
        if (target instanceof Player p && !players.contains(p)) {
            MeleeEngagementManager.applyCommanderOrder(p.getUUID(), this.level(), order, durationTicks);
        }
    }

    private CommanderOrder chooseTacticalOrder(LivingEntity target) {
        List<AbstractWarfrontPillager> allies = this.level().getEntitiesOfClass(
                AbstractWarfrontPillager.class,
                this.getBoundingBox().inflate(24.0D),
                e -> e != this && e.isAlive() && AlliedFactionHelper.isAllied(this, e)
        );

        int meleeCount = 0;
        int rangedCount = 0;
        int reserveWarriors = 0;
        double hpSum = 0.0D;

        for (AbstractWarfrontPillager ally : allies) {
            float maxHp = Math.max(1.0F, ally.getMaxHealth());
            hpSum += ally.getHealth() / maxHp;

            if (ally instanceof PillagerWarriorEntity warrior) {
                meleeCount++;
                if (target != null && !MeleeEngagementManager.isEngaged(target, warrior)) {
                    reserveWarriors++;
                }
            } else if (ally instanceof PillagerLegionnaireEntity
                    || ally instanceof PillagerEliteEntity
                    || ally instanceof PillagerScoutEntity) {
                meleeCount++;
            } else if (ally instanceof PillagerMarksmanEntity
                    || ally instanceof PillagerRiflemanEntity
                    || ally instanceof PillagerCannoneerEntity
                    || ally instanceof PillagerRapidbowEntity) {
                rangedCount++;
            }
        }

        double avgHpRatio = allies.isEmpty() ? 1.0D : (hpSum / allies.size());

        double offensiveScore = 1.0D
                + meleeCount * 0.9D
                + rangedCount * 0.6D
                + (avgHpRatio >= 0.65D ? 1.5D : 0.3D)
                + (meleeCount >= 2 ? 1.2D : 0.0D);

        double defensiveScore = 0.8D
                + rangedCount * 1.15D
                + reserveWarriors * 1.1D
                + (avgHpRatio < 0.65D ? 2.2D : 0.4D)
                + (rangedCount >= 1 && meleeCount >= 1 ? 1.0D : 0.0D);

        if (this.lastIssuedOrder == CommanderOrder.OFFENSIVE) {
            offensiveScore *= 0.65D;
        } else if (this.lastIssuedOrder == CommanderOrder.DEFENSIVE) {
            defensiveScore *= 0.65D;
        }

        double totalScore = offensiveScore + defensiveScore;
        if (totalScore <= 0.0D) {
            return CommanderOrder.OFFENSIVE;
        }
        return (this.getRandom().nextDouble() * totalScore) < offensiveScore
                ? CommanderOrder.OFFENSIVE
                : CommanderOrder.DEFENSIVE;
    }

    /**
     * AI Goal: Commander stands behind allies and periodically casts sword raise or banner swing to rally troops.
     */
    static class CommanderTacticsGoal extends Goal {
        private final PillagerCommanderEntity commander;

        public CommanderTacticsGoal(PillagerCommanderEntity commander) {
            this.commander = commander;
            this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public boolean canUse() {
            LivingEntity target = this.commander.getTarget();
            return target != null && target.isAlive() && !this.commander.isSwordDrawn() && !this.commander.isDirectlyThreatened();
        }

        @Override
        public boolean canContinueToUse() {
            LivingEntity target = this.commander.getTarget();
            return target != null && target.isAlive() && !this.commander.isSwordDrawn() && !this.commander.isDirectlyThreatened();
        }

        @Override
        public void tick() {
            LivingEntity target = this.commander.getTarget();
            if (target == null) return;

            this.commander.getLookControl().setLookAt(target, 30.0F, 30.0F);

            byte action = this.commander.getActionState();
            if (action == ACTION_BANNER_SWING || action == ACTION_SWORD_RAISE) {
                this.commander.getNavigation().stop();
            } else if (action == ACTION_NONE && (this.commander.tickCount + this.commander.getId()) % 10 == 0) {
                // Throttle frontline positioning AABB scan and navigation to every 10 ticks
                List<AbstractIllager> allies = this.commander.level().getEntitiesOfClass(
                        AbstractIllager.class,
                        this.commander.getBoundingBox().inflate(20.0D),
                        e -> e != this.commander && e.isAlive()
                );

                if (!allies.isEmpty()) {
                    double avgX = 0, avgZ = 0;
                    for (AbstractIllager ally : allies) {
                        avgX += ally.getX();
                        avgZ += ally.getZ();
                    }
                    avgX /= allies.size();
                    avgZ /= allies.size();

                    // Position behind allies away from target
                    double dirX = avgX - target.getX();
                    double dirZ = avgZ - target.getZ();
                    double dist = Math.sqrt(dirX * dirX + dirZ * dirZ);
                    if (dist > 0.01) {
                        dirX /= dist;
                        dirZ /= dist;
                        double destX = avgX + dirX * 6.0D;
                        double destZ = avgZ + dirZ * 6.0D;
                        int blockDestX = Mth.floor(destX);
                        int blockDestZ = Mth.floor(destZ);
                        double destY = this.commander.level().hasChunk(blockDestX >> 4, blockDestZ >> 4)
                                ? this.commander.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, blockDestX, blockDestZ)
                                : this.commander.getY();
                        this.commander.getNavigation().moveTo(destX, destY, destZ, 1.0D);
                    }
                }
            }

            // Periodic 15-second ability cycle (300 ticks) when aggroed and sheathed
            this.commander.tacticalCycleTimer--;
            if (this.commander.tacticalCycleTimer <= 0) {
                this.commander.tacticalCycleTimer = 300;
                if (this.commander.getActionState() == ACTION_NONE) {
                    CommanderOrder order = this.commander.chooseTacticalOrder(target);
                    if (order == CommanderOrder.DEFENSIVE) {
                        this.commander.castFlagRally();
                    } else {
                        this.commander.castSwordRaise();
                    }
                }
            }
        }
    }

    /**
     * Melee Goal active only when commander is directly threatened / engaged.
     */
    static class CommanderMeleeGoal extends MeleeAttackGoal {
        private final PillagerCommanderEntity commander;

        public CommanderMeleeGoal(PillagerCommanderEntity commander, double speedModifier) {
            super(commander, speedModifier, false);
            this.commander = commander;
        }

        @Override
        public boolean canUse() {
            return super.canUse() && this.commander.isDirectlyThreatened();
        }

        @Override
        public boolean canContinueToUse() {
            return super.canContinueToUse() && this.commander.isSwordDrawn();
        }

        @Override
        public void start() {
            super.start();
            if (!this.commander.isSwordDrawn()) {
                this.commander.setSwordDrawn(true);
                this.commander.setActionState(ACTION_UNSHEATHE, 20);
                this.commander.lastHitTargetTick = this.commander.tickCount;
            }
        }

        @Override
        public void stop() {
            super.stop();
            LivingEntity target = this.commander.getTarget();
            if ((target == null || !target.isAlive() || this.commander.distanceToSqr(target) > 256.0D)
                    && this.commander.isSwordDrawn()
                    && this.commander.getActionState() == ACTION_NONE) {
                this.commander.setSwordDrawn(false);
                this.commander.setActionState(ACTION_SHEATHE, 20);
                this.commander.lastHitTargetTick = 0;
            }
        }
    }
}
