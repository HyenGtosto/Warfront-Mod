package com.warfront.block.entity;

import com.warfront.entity.SmokeScreenEntity;
import com.warfront.region.SubRegionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import software.bernie.geckolib.animatable.GeoBlockEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * Shared base for automated ballistic & direct-fire turrets (Enemy Mortar/Ballista and Friendly Fortifications).
 * Centralizes aim angle slewing, delta-guarded sync packets, 3x3 subregion range checks,
 * foliage-aware line-of-sight tracing with SmokeScreen occlusion, and GeckoLib instance caching.
 */
public abstract class AbstractTurretBlockEntity extends BlockEntity implements GeoBlockEntity {

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    protected float currentYaw = 0.0F;
    protected float currentPitch;
    protected float targetYaw = 0.0F;
    protected float targetPitch;
    protected float prevYaw = 0.0F;
    protected float prevPitch;

    protected int reloadCooldown = 0;
    protected boolean hasTarget = false;
    protected int scanInterval = 0;

    protected float lastSyncedYaw = Float.NaN;
    protected float lastSyncedPitch = Float.NaN;
    protected boolean lastSyncedHasTarget = false;

    protected AbstractTurretBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, float initialPitch) {
        super(type, pos, state);
        this.currentPitch = initialPitch;
        this.targetPitch = initialPitch;
        this.prevPitch = initialPitch;
    }

    protected void slewAngles(float yawSpeedDegPerTick, float pitchSpeedDegPerTick) {
        this.prevYaw = this.currentYaw;
        this.prevPitch = this.currentPitch;

        float yawDiff = Mth.degreesDifference(this.currentYaw, this.targetYaw);
        this.currentYaw = Mth.wrapDegrees(this.currentYaw + Mth.clamp(yawDiff, -yawSpeedDegPerTick, yawSpeedDegPerTick));
        this.currentPitch = Mth.approach(this.currentPitch, this.targetPitch, pitchSpeedDegPerTick);
    }

    protected void clientSlewTick(float yawSpeedDegPerTick, float pitchSpeedDegPerTick) {
        slewAngles(yawSpeedDegPerTick, pitchSpeedDegPerTick);
    }

    protected void syncAnglesIfChanged(ServerLevel serverLevel, boolean forceStateChanged, int intervalTicks) {
        if (!forceStateChanged && (this.scanInterval % intervalTicks != 0)) {
            return;
        }
        boolean angleChanged = Float.isNaN(this.lastSyncedYaw)
                || Math.abs(Mth.degreesDifference(this.currentYaw, this.lastSyncedYaw)) > 0.05F
                || Math.abs(this.currentPitch - this.lastSyncedPitch) > 0.05F
                || this.hasTarget != this.lastSyncedHasTarget;
        if (forceStateChanged || angleChanged) {
            this.lastSyncedYaw = this.currentYaw;
            this.lastSyncedPitch = this.currentPitch;
            this.lastSyncedHasTarget = this.hasTarget;
            setChanged();
            serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    protected boolean isIn3x3SubRegions(BlockPos targetPos) {
        int chunkX = Math.floorDiv(worldPosition.getX(), 16);
        int chunkZ = Math.floorDiv(worldPosition.getZ(), 16);
        SubRegionPos turretSub = SubRegionPos.fromChunk(chunkX, chunkZ);
        int tGlobalX = turretSub.regionX() * 2 + turretSub.subX();
        int tGlobalZ = turretSub.regionZ() * 2 + turretSub.subZ();

        int targetChunkX = Math.floorDiv(targetPos.getX(), 16);
        int targetChunkZ = Math.floorDiv(targetPos.getZ(), 16);
        SubRegionPos targetSub = SubRegionPos.fromChunk(targetChunkX, targetChunkZ);
        int pGlobalX = targetSub.regionX() * 2 + targetSub.subX();
        int pGlobalZ = targetSub.regionZ() * 2 + targetSub.subZ();

        return Math.abs(pGlobalX - tGlobalX) <= 1 && Math.abs(pGlobalZ - tGlobalZ) <= 1;
    }

    protected boolean hasLineOfSight(ServerLevel serverLevel, Vec3 start, Vec3 end) {
        if (SmokeScreenEntity.isInsideSmoke(start)
                || SmokeScreenEntity.isInsideSmoke(end)
                || SmokeScreenEntity.isObstructedBySmoke(start, end)) {
            return false;
        }

        Vec3 dir = end.subtract(start);
        double totalDist = dir.length();
        if (totalDist < 1.0D) {
            return true;
        }
        Vec3 unitDir = dir.scale(1.0D / totalDist);
        // Start outside the turret's own 3x3 block footprint
        Vec3 rayStart = start.add(unitDir.scale(1.8D));
        if (rayStart.distanceToSqr(start) >= end.distanceToSqr(start)) {
            return true;
        }

        for (int attempt = 0; attempt < 8; attempt++) {
            BlockHitResult hit = serverLevel.clip(new ClipContext(
                    rayStart,
                    end,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    CollisionContext.empty()
            ));
            if (hit.getType() == HitResult.Type.MISS) {
                return true;
            }
            BlockPos hitPos = hit.getBlockPos();
            if (Math.abs(hitPos.getX() - worldPosition.getX()) <= 1
                    && Math.abs(hitPos.getY() - worldPosition.getY()) <= 2
                    && Math.abs(hitPos.getZ() - worldPosition.getZ()) <= 1) {
                rayStart = hit.getLocation().add(unitDir.scale(0.25D));
                continue;
            }
            BlockState hitState = serverLevel.getBlockState(hitPos);
            if (isPassableFoliage(serverLevel, hitState, hitPos)) {
                rayStart = hit.getLocation().add(unitDir.scale(0.2D));
                if (rayStart.distanceToSqr(start) >= end.distanceToSqr(start)) {
                    return true;
                }
            } else {
                return false;
            }
        }
        return false;
    }

    protected static boolean isPassableFoliage(ServerLevel level, BlockState state, BlockPos pos) {
        if (state.isAir() || !state.blocksMotion() || state.canBeReplaced()) {
            return true;
        }
        if (state.is(BlockTags.LEAVES) || state.is(BlockTags.REPLACEABLE) || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.SMALL_FLOWERS) || state.is(BlockTags.TALL_FLOWERS) || state.is(BlockTags.CROPS)) {
            return true;
        }
        return state.getCollisionShape(level, pos).isEmpty();
    }

    public float getYaw(float partialTicks) {
        return Mth.rotLerp(partialTicks, this.prevYaw, this.currentYaw);
    }

    public float getPitch(float partialTicks) {
        return Mth.lerp(partialTicks, this.prevPitch, this.currentPitch);
    }

    protected void saveAimNbt(CompoundTag tag) {
        tag.putFloat("CurrentYaw", this.currentYaw);
        tag.putFloat("CurrentPitch", this.currentPitch);
        tag.putFloat("TargetYaw", this.targetYaw);
        tag.putFloat("TargetPitch", this.targetPitch);
        tag.putInt("ReloadCooldown", this.reloadCooldown);
    }

    protected void loadAimNbt(CompoundTag tag) {
        this.currentYaw = tag.getFloat("CurrentYaw");
        this.currentPitch = tag.getFloat("CurrentPitch");
        this.targetYaw = tag.getFloat("TargetYaw");
        this.targetPitch = tag.getFloat("TargetPitch");
        this.reloadCooldown = tag.getInt("ReloadCooldown");
        this.prevYaw = this.currentYaw;
        this.prevPitch = this.currentPitch;
    }

    protected void writeExtraUpdateTag(CompoundTag tag) {
    }

    protected void readExtraUpdateTag(CompoundTag tag) {
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = super.getUpdateTag(registries);
        tag.putFloat("CurrentYaw", this.currentYaw);
        tag.putFloat("CurrentPitch", this.currentPitch);
        tag.putFloat("TargetYaw", this.targetYaw);
        tag.putFloat("TargetPitch", this.targetPitch);
        writeExtraUpdateTag(tag);
        return tag;
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public void onDataPacket(Connection net, ClientboundBlockEntityDataPacket pkt, HolderLookup.Provider lookupProvider) {
        CompoundTag tag = pkt.getTag();
        if (tag != null) {
            float newYaw = tag.getFloat("CurrentYaw");
            float newPitch = tag.getFloat("CurrentPitch");
            this.targetYaw = tag.getFloat("TargetYaw");
            this.targetPitch = tag.getFloat("TargetPitch");
            readExtraUpdateTag(tag);

            if (Math.abs(Mth.degreesDifference(this.currentYaw, newYaw)) > 5.0F) {
                this.currentYaw = newYaw;
                this.prevYaw = newYaw;
            }
            if (Math.abs(this.currentPitch - newPitch) > 5.0F) {
                this.currentPitch = newPitch;
                this.prevPitch = newPitch;
            }
        }
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }
}
