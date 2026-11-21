package com.warfront.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.util.GeckoLibUtil;

import javax.annotation.Nullable;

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

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    private boolean terrainVariantResolved = false;

    protected AbstractWarfrontPillager(EntityType<? extends AbstractIllager> entityType, Level level) {
        super(entityType, level);
    }

    protected boolean usesTerrainVariant() {
        return false;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(TERRAIN_VARIANT, EntityTerrainVariant.STANDARD.id());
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
        if (!this.level().isClientSide
                && usesTerrainVariant()
                && !this.terrainVariantResolved
                && this.level() instanceof ServerLevel serverLevel) {
            this.setTerrainVariant(EntityTerrainVariant.resolveForMob(this, serverLevel));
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
