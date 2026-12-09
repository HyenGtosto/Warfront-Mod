package com.warfront.entity;

import com.warfront.ai.CommanderOrder;
import com.warfront.block.WarfrontBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.util.GeckoLibUtil;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Shared base for all Warfront Pillager Conquerors combat units.
 * Centralizes non-recursive {@link AlliedFactionHelper} faction diplomacy,
 * standardized GeckoLib controller identifiers, {@link EntityTerrainVariant} resolution,
 * instance caching, and default illager audio/pose hooks.
 */
public abstract class AbstractWarfrontPillager extends AbstractIllager implements GeoEntity {

    public static final String CONTROLLER_MOVEMENT = "movement";
    public static final String CONTROLLER_COMBAT = "combat";

    private static final EntityDataAccessor<Byte> TERRAIN_VARIANT =
            SynchedEntityData.defineId(AbstractWarfrontPillager.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> COMMANDER_ORDER =
            SynchedEntityData.defineId(AbstractWarfrontPillager.class, EntityDataSerializers.BYTE);

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    private boolean terrainVariantResolved = false;
    private long commanderOrderExpiryGameTime = 0L;
    @Nullable
    private UUID lastPlayerTargetUuid = null;
    private long lastPlayerTargetGameTime = -1L;

    protected AbstractWarfrontPillager(EntityType<? extends AbstractIllager> entityType, Level level) {
        super(entityType, level);
        this.setPathfindingMalus(PathType.DANGER_OTHER, 40.0F);
    }

    @Override
    protected PathNavigation createNavigation(Level level) {
        return new GroundPathNavigation(this, level) {
            @Override
            protected PathFinder createPathFinder(int maxVisitedNodes) {
                this.nodeEvaluator = new WalkNodeEvaluator() {
                    @Override
                    public PathType getPathType(PathfindingContext context, int x, int y, int z) {
                        var mine = WarfrontBlocks.PILLAGER_LANDMINE.get();
                        if (context.getBlockState(new BlockPos(x, y - 1, z)).is(mine)
                                || context.getBlockState(new BlockPos(x, y - 2, z)).is(mine)) {
                            return PathType.DANGER_OTHER;
                        }
                        return super.getPathType(context, x, y, z);
                    }
                };
                this.nodeEvaluator.setCanPassDoors(true);
                return new PathFinder(this.nodeEvaluator, maxVisitedNodes);
            }
        };
    }

    protected boolean usesTerrainVariant() {
        return false;
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(0, new com.warfront.ai.goal.EvacuateBlastZoneGoal(this));
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(TERRAIN_VARIANT, EntityTerrainVariant.STANDARD.id());
        builder.define(COMMANDER_ORDER, CommanderOrder.NONE.id());
    }

    public void applyCommanderOrder(CommanderOrder order, int durationTicks) {
        if (order == null || order == CommanderOrder.NONE || durationTicks <= 0) {
            this.entityData.set(COMMANDER_ORDER, CommanderOrder.NONE.id());
            this.commanderOrderExpiryGameTime = 0L;
            return;
        }
        this.entityData.set(COMMANDER_ORDER, order.id());
        this.commanderOrderExpiryGameTime = this.level().getGameTime() + durationTicks;
    }

    public CommanderOrder getActiveCommanderOrder() {
        if (!this.level().isClientSide && this.level().getGameTime() >= this.commanderOrderExpiryGameTime) {
            return CommanderOrder.NONE;
        }
        return CommanderOrder.byId(this.entityData.get(COMMANDER_ORDER));
    }

    public boolean isUnderOffensiveOrder() {
        return getActiveCommanderOrder() == CommanderOrder.OFFENSIVE;
    }

    public boolean isUnderDefensiveOrder() {
        return getActiveCommanderOrder() == CommanderOrder.DEFENSIVE;
    }

    public EntityTerrainVariant getTerrainVariant() {
        return EntityTerrainVariant.byId(this.entityData.get(TERRAIN_VARIANT));
    }

    public void setTerrainVariant(EntityTerrainVariant variant) {
        this.entityData.set(TERRAIN_VARIANT, variant != null ? variant.id() : EntityTerrainVariant.STANDARD.id());
        this.terrainVariantResolved = true;
    }

    @Nullable
    @Override
    public SpawnGroupData finalizeSpawn(
            ServerLevelAccessor level,
            DifficultyInstance difficulty,
            MobSpawnType spawnType,
            @Nullable SpawnGroupData spawnGroupData
    ) {
        SpawnGroupData data = super.finalizeSpawn(level, difficulty, spawnType, spawnGroupData);
        if (usesTerrainVariant()) {
            this.setTerrainVariant(EntityTerrainVariant.resolveForMob(this, level.getLevel()));
        }
        return data;
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (!this.level().isClientSide) {
            if (this.entityData.get(COMMANDER_ORDER) != CommanderOrder.NONE.id()
                    && this.level().getGameTime() >= this.commanderOrderExpiryGameTime) {
                this.entityData.set(COMMANDER_ORDER, CommanderOrder.NONE.id());
            }
            if (usesTerrainVariant()
                    && !this.terrainVariantResolved
                    && this.level() instanceof ServerLevel serverLevel) {
                this.setTerrainVariant(EntityTerrainVariant.resolveForMob(this, serverLevel));
            }
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag compound) {
        super.addAdditionalSaveData(compound);
        if (usesTerrainVariant()) {
            compound.putByte("TerrainVariant", this.entityData.get(TERRAIN_VARIANT));
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag compound) {
        super.readAdditionalSaveData(compound);
        if (usesTerrainVariant() && compound.contains("TerrainVariant")) {
            this.entityData.set(TERRAIN_VARIANT, compound.getByte("TerrainVariant"));
            this.terrainVariantResolved = true;
        }
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }

    @Override
    public boolean isAlliedTo(Entity other) {
        if (AlliedFactionHelper.isAllied(this, other)) {
            return true;
        }
        return super.isAlliedTo(other);
    }

    @Override
    public boolean canAttack(LivingEntity target) {
        if (AlliedFactionHelper.isAllied(this, target)) {
            return false;
        }
        return super.canAttack(target);
    }

    @Override
    public void setTarget(@Nullable LivingEntity target) {
        if (target != null && AlliedFactionHelper.isAllied(this, target)) {
            return;
        }
        super.setTarget(target);
        if (target instanceof ServerPlayer sp && !this.level().isClientSide) {
            this.lastPlayerTargetUuid = sp.getUUID();
            this.lastPlayerTargetGameTime = this.level().getGameTime();
        }
    }

    @Nullable
    public ServerPlayer getRecentAggroedPlayer(ServerLevel level, long maxAgeTicks) {
        if (level == null) {
            return null;
        }
        if (this.getTarget() instanceof ServerPlayer sp && sp.isAlive() && !sp.isSpectator()) {
            this.lastPlayerTargetUuid = sp.getUUID();
            this.lastPlayerTargetGameTime = level.getGameTime();
            return sp;
        }
        if (this.lastPlayerTargetUuid != null
                && this.lastPlayerTargetGameTime >= 0L
                && (level.getGameTime() - this.lastPlayerTargetGameTime) <= maxAgeTicks) {
            if (level.getPlayerByUUID(this.lastPlayerTargetUuid) instanceof ServerPlayer sp
                    && sp.isAlive()
                    && !sp.isSpectator()) {
                return sp;
            }
        }
        return null;
    }

    @Override
    public void setLastHurtByMob(@Nullable LivingEntity livingEntity) {
        if (livingEntity != null && AlliedFactionHelper.isAllied(this, livingEntity)) {
            return;
        }
        super.setLastHurtByMob(livingEntity);
    }

    @Override
    public void applyRaidBuffs(ServerLevel level, int wave, boolean unused) {
    }

    @Override
    public SoundEvent getCelebrateSound() {
        return SoundEvents.PILLAGER_CELEBRATE;
    }

    @Override
    protected SoundEvent getAmbientSound() {
        return SoundEvents.PILLAGER_AMBIENT;
    }

    @Override
    protected SoundEvent getHurtSound(DamageSource damageSource) {
        return SoundEvents.PILLAGER_HURT;
    }

    @Override
    protected SoundEvent getDeathSound() {
        return SoundEvents.PILLAGER_DEATH;
    }

    @Override
    public AbstractIllager.IllagerArmPose getArmPose() {
        return AbstractIllager.IllagerArmPose.NEUTRAL;
    }
}
