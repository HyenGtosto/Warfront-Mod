package com.warfront.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.control.BodyRotationControl;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Supply Wagon Cart (Front convoy wagon).
 *
 * Pulled by 2 harnessed horses in front.
 * Starts from a subregion border and navigates through 3 border waypoints.
 * Pauses for 10 seconds upon reaching each border waypoint, then proceeds to the next.
 * Never stops moving between waypoints as long as pulling horses remain alive.
 * If 3rd border goal is reached, convoy escapes and the mission ends in failure.
 */
public class SupplyWagonCartEntity extends PathfinderMob implements GeoEntity {

    @FunctionalInterface
    public interface WaypointResolver {
        BlockPos resolve(ServerLevel level, int regionX, int regionZ, int subX, int subZ, BlockPos currentPos);
    }

    private static WaypointResolver defaultWaypointResolver;
    private static BiConsumer<ServerLevel, SupplyWagonCartEntity> defaultEscapeHandler;

    public static void setDefaultWaypointResolver(WaypointResolver resolver) {
        defaultWaypointResolver = resolver;
    }

    public static void setDefaultEscapeHandler(BiConsumer<ServerLevel, SupplyWagonCartEntity> handler) {
        defaultEscapeHandler = handler;
    }

    private Supplier<BlockPos> nextWaypointSupplier;
    private Runnable onEscapedCallback;

    public void setNextWaypointSupplier(Supplier<BlockPos> supplier) {
        this.nextWaypointSupplier = supplier;
    }

    public void setOnEscapedCallback(Runnable callback) {
        this.onEscapedCallback = callback;
    }

    private static final EntityDataAccessor<Boolean> IS_MOVING =
            SynchedEntityData.defineId(SupplyWagonCartEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> HAS_HORSES =
            SynchedEntityData.defineId(SupplyWagonCartEntity.class, EntityDataSerializers.BOOLEAN);

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    // Linked horses and extension wagon
    private UUID leftHorseUuid = null;
    private UUID rightHorseUuid = null;
    private UUID extensionWagonUuid = null;

    // Subregion border goals (3 goals)
    private int originRegionX;
    private int originRegionZ;
    private int originSubX;
    private int originSubZ;

    private int borderGoalsReached = 0;
    private BlockPos currentTargetWaypoint = null;
    private boolean isWaitingAtWaypoint = false;
    private int waitTicksRemaining = 0;
    private int repathCooldown = 0;
    private boolean stationaryMode = false;
    private boolean customEscapeMission = false;
    private boolean skipWaypointWait = false;
    private final List<BlockPos> customWaypoints = new ArrayList<>();
    private int customWaypointIndex = 0;

    public SupplyWagonCartEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);
    }

    @Override
    protected BodyRotationControl createBodyControl() {
        return new BodyRotationControl(this) {
            @Override
            public void clientTick() {
                yBodyRot = getYRot();
                yHeadRot = getYRot();
            }
        };
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 100.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.28D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.FOLLOW_RANGE, 128.0D)
                .add(Attributes.ARMOR, 6.0D)
                .add(Attributes.STEP_HEIGHT, 1.25D);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(IS_MOVING, false);
        builder.define(HAS_HORSES, true);
    }

    public boolean isMoving() {
        return this.entityData.get(IS_MOVING);
    }

    public void setMoving(boolean moving) {
        this.entityData.set(IS_MOVING, moving);
    }

    public boolean hasHorses() {
        return this.entityData.get(HAS_HORSES);
    }

    public void setHasHorses(boolean hasHorses) {
        this.entityData.set(HAS_HORSES, hasHorses);
    }

    public void setHorses(UUID left, UUID right) {
        this.leftHorseUuid = left;
        this.rightHorseUuid = right;
    }

    public void setExtensionWagon(UUID extensionUuid) {
        this.extensionWagonUuid = extensionUuid;
    }

    public UUID getExtensionWagonUuid() {
        return this.extensionWagonUuid;
    }

    public UUID getLeftHorseUuid() {
        return this.leftHorseUuid;
    }

    public UUID getRightHorseUuid() {
        return this.rightHorseUuid;
    }

    public void setStationaryMode(boolean stationaryMode) {
        this.stationaryMode = stationaryMode;
    }

    public boolean isStationaryMode() {
        return this.stationaryMode;
    }

    public void setCustomEscapeMission(boolean customEscapeMission) {
        this.customEscapeMission = customEscapeMission;
    }

    public boolean isCustomEscapeMission() {
        return this.customEscapeMission;
    }

    public void setSkipWaypointWait(boolean skipWaypointWait) {
        this.skipWaypointWait = skipWaypointWait;
    }

    public void setCustomWaypoints(List<BlockPos> waypoints) {
        this.customWaypoints.clear();
        if (waypoints != null) {
            this.customWaypoints.addAll(waypoints);
        }
        this.customWaypointIndex = 0;
        this.currentTargetWaypoint = this.customWaypoints.isEmpty() ? null : this.customWaypoints.get(0);
        this.isWaitingAtWaypoint = false;
        this.waitTicksRemaining = 0;
        this.repathCooldown = 0;
    }

    /**
     * Finds walkable surface ground Y near {@code refY} so the cart, harnessed horses,
     * and extension trailer pass under overhead archways/gates instead of snapping onto roofs.
     */
    public static int findLocalGroundY(ServerLevel level, int x, int z, int refY) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, refY, z);
        for (int y = refY + 2; y >= refY - 3; y--) {
            pos.setY(y - 1);
            BlockState below = level.getBlockState(pos);
            if (!below.blocksMotion()) {
                continue;
            }
            pos.setY(y);
            if (level.getBlockState(pos).blocksMotion()) {
                continue;
            }
            pos.setY(y + 1);
            if (!level.getBlockState(pos).blocksMotion()) {
                return y;
            }
        }
        int hm = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        return Math.abs(hm - refY) <= 4 ? hm : refY;
    }

    public void setConvoySubregion(int rx, int rz, int sx, int sz) {
        this.originRegionX = rx;
        this.originRegionZ = rz;
        this.originSubX = sx;
        this.originSubZ = sz;
    }

    public int getOriginRegionX() { return originRegionX; }
    public int getOriginRegionZ() { return originRegionZ; }
    public int getOriginSubX() { return originSubX; }
    public int getOriginSubZ() { return originSubZ; }

    @Override
    public boolean isInWall() {
        return false;
    }

    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        if (source.is(DamageTypes.IN_WALL) || source.is(DamageTypes.CRAMMING)) {
            return true;
        }
        return super.isInvulnerableTo(source);
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean isPushedByFluid() {
        return false;
    }

    @Override
    public void push(Entity other) {
        // Wagons are heavy and immune to collision pushes
    }

    @Override
    public void dropLeash(boolean broadcastPacket, boolean dropItem) {
        super.dropLeash(broadcastPacket, false); // Never drop lead items
    }

    @Override
    public void tick() {
        super.tick();

        if (this.level().isClientSide) {
            this.yBodyRot = this.getYRot();
            this.yHeadRot = this.getYRot();
            return;
        }

        ServerLevel serverLevel = (ServerLevel) this.level();

        // 1. Check and maintain pulling horses
        Horse leftHorse = leftHorseUuid != null && serverLevel.getEntity(leftHorseUuid) instanceof Horse h ? h : null;
        Horse rightHorse = rightHorseUuid != null && serverLevel.getEntity(rightHorseUuid) instanceof Horse h ? h : null;

        boolean canPull = (leftHorse != null && leftHorse.isAlive()) || (rightHorse != null && rightHorse.isAlive());
        this.setHasHorses(canPull);

        boolean moving = this.getDeltaMovement().horizontalDistanceSqr() > 0.0004D;
        this.setMoving(moving);

        if (!canPull) {
            // Cannot move without living horses!
            this.getNavigation().stop();
            this.setDeltaMovement(this.getDeltaMovement().multiply(0.5, 1.0, 0.5));
            return;
        }

        // 2. Position living horses strictly in front of the cart
        updateHarnessedHorse(leftHorse, -0.95D);
        updateHarnessedHorse(rightHorse, 0.95D);

        if (this.stationaryMode) {
            this.getNavigation().stop();
            this.setDeltaMovement(0.0D, Math.min(0.0D, this.getDeltaMovement().y), 0.0D);
            this.setMoving(false);
            return;
        }

        // 3. Convoy Waypoint Navigation
        tickConvoyNavigation(serverLevel);
    }

    private void updateHarnessedHorse(Horse horse, double sideOffset) {
        if (horse == null || !horse.isAlive()) return;

        float yaw = this.getYRot();
        float rad = yaw * Mth.DEG_TO_RAD;
        double fwdX = -Mth.sin(rad);
        double fwdZ = Mth.cos(rad);
        double rightX = Mth.cos(rad);
        double rightZ = Mth.sin(rad);

        double targetX = this.getX() + fwdX * 3.6D + rightX * sideOffset;
        double targetZ = this.getZ() + fwdZ * 3.6D + rightZ * sideOffset;
        int targetY = (this.level() instanceof ServerLevel sl)
                ? findLocalGroundY(sl, (int) Math.round(targetX), (int) Math.round(targetZ), this.getBlockY())
                : this.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, (int) Math.round(targetX), (int) Math.round(targetZ));

        // Lock position and rotations to prevent violent spinning
        horse.setPos(targetX, targetY, targetZ);
        horse.resetFallDistance();
        horse.setYRot(yaw);
        horse.setYHeadRot(yaw);
        horse.yBodyRot = yaw;
        horse.yRotO = yaw;
        horse.yBodyRotO = yaw;
        horse.yHeadRotO = yaw;
        horse.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        horse.getNavigation().stop();
    }

    public BlockPos getCurrentTargetWaypoint() {
        return this.currentTargetWaypoint;
    }

    private BlockPos resolveNextWaypoint(ServerLevel serverLevel, BlockPos currentAnchor) {
        if (nextWaypointSupplier != null) {
            return nextWaypointSupplier.get();
        }
        if (defaultWaypointResolver != null) {
            return defaultWaypointResolver.resolve(serverLevel, originRegionX, originRegionZ, originSubX, originSubZ, currentAnchor);
        }
        return null;
    }

    private void tickConvoyNavigation(ServerLevel serverLevel) {
        if (this.customEscapeMission) {
            if (this.customWaypoints.isEmpty()) {
                return;
            }
            this.currentTargetWaypoint = this.customWaypoints.get(
                    Math.min(this.customWaypointIndex, this.customWaypoints.size() - 1));
            double dx = this.currentTargetWaypoint.getX() + 0.5D - this.getX();
            double dz = this.currentTargetWaypoint.getZ() + 0.5D - this.getZ();
            double distSq = dx * dx + dz * dz;
            boolean isFinalGoal = (this.customWaypointIndex >= this.customWaypoints.size() - 1);
            double arriveDistSq = isFinalGoal ? 36.0D : 4.0D;

            if (distSq <= arriveDistSq) {
                this.customWaypointIndex++;
                if (this.customWaypointIndex >= this.customWaypoints.size()) {
                    if (onEscapedCallback != null) {
                        onEscapedCallback.run();
                    }
                    if (extensionWagonUuid != null) {
                        Entity ext = serverLevel.getEntity(extensionWagonUuid);
                        if (ext instanceof SupplyWagonExtensionEntity extWagon) {
                            extWagon.getInventory().clearContent();
                        }
                        if (ext != null) ext.discard();
                    }
                    if (leftHorseUuid != null) {
                        Entity lh = serverLevel.getEntity(leftHorseUuid);
                        if (lh != null) lh.discard();
                    }
                    if (rightHorseUuid != null) {
                        Entity rh = serverLevel.getEntity(rightHorseUuid);
                        if (rh != null) rh.discard();
                    }
                    this.discard();
                    return;
                }
                this.currentTargetWaypoint = this.customWaypoints.get(this.customWaypointIndex);
                this.repathCooldown = 0;
            } else if (--this.repathCooldown <= 0 || this.getNavigation().isDone()) {
                this.repathCooldown = 12;
                int targetY = isFinalGoal
                        ? this.currentTargetWaypoint.getY()
                        : findLocalGroundY(serverLevel, this.currentTargetWaypoint.getX(), this.currentTargetWaypoint.getZ(), this.getBlockY());
                this.getNavigation().moveTo(this.currentTargetWaypoint.getX() + 0.5D, targetY, this.currentTargetWaypoint.getZ() + 0.5D, 1.0D);
            }
            return;
        }

        // Initialize first border waypoint if null
        if (currentTargetWaypoint == null) {
            currentTargetWaypoint = resolveNextWaypoint(serverLevel, this.blockPosition());
            if (currentTargetWaypoint == null) {
                com.warfront.Warfront.LOGGER.error("[Warfront Convoy] Cart {} can't find next waypoint from initial border position {} in Region ({}, {}) Sub ({}, {})!",
                        this.getUUID(), this.blockPosition(), originRegionX, originRegionZ, originSubX, originSubZ);
                return;
            }
        }

        if (currentTargetWaypoint == null) {
            return;
        }

        double dx = currentTargetWaypoint.getX() + 0.5D - this.getX();
        double dz = currentTargetWaypoint.getZ() + 0.5D - this.getZ();
        double distSq = dx * dx + dz * dz;

        if (isWaitingAtWaypoint) {
            // Reached border goal: Wait 10 seconds (200 ticks)
            this.getNavigation().stop();
            waitTicksRemaining--;
            if (waitTicksRemaining <= 0) {
                isWaitingAtWaypoint = false;
                BlockPos prevGoal = currentTargetWaypoint;
                currentTargetWaypoint = resolveNextWaypoint(serverLevel, prevGoal);
                if (currentTargetWaypoint == null) {
                    com.warfront.Warfront.LOGGER.error("[Warfront Convoy] Cart {} can't find next waypoint after goal {} from {} in Region ({}, {}) Sub ({}, {})!",
                            this.getUUID(), borderGoalsReached, prevGoal, originRegionX, originRegionZ, originSubX, originSubZ);
                }
                repathCooldown = 0;
            }
        } else {
            // Marching towards border goal: never stop moving
            if (distSq <= 36.0D) { // Within 6 blocks of goal
                borderGoalsReached++;
                if (borderGoalsReached >= 3) {
                    // Reached 3rd border goal -> Convoy escaped! Mission failed!
                    if (onEscapedCallback != null) {
                        onEscapedCallback.run();
                    } else if (defaultEscapeHandler != null) {
                        defaultEscapeHandler.accept(serverLevel, this);
                    }
                    if (extensionWagonUuid != null) {
                        Entity ext = serverLevel.getEntity(extensionWagonUuid);
                        if (ext != null) ext.discard();
                    }
                    if (leftHorseUuid != null) {
                        Entity lh = serverLevel.getEntity(leftHorseUuid);
                        if (lh != null) lh.discard();
                    }
                    if (rightHorseUuid != null) {
                        Entity rh = serverLevel.getEntity(rightHorseUuid);
                        if (rh != null) rh.discard();
                    }
                    this.discard();
                    return;
                }
                isWaitingAtWaypoint = true;
                waitTicksRemaining = 10 * 20; // 10 seconds hold
                this.getNavigation().stop();
            } else {
                if (--repathCooldown <= 0 || this.getNavigation().isDone()) {
                    repathCooldown = 20;
                    int targetY = serverLevel.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, currentTargetWaypoint.getX(), currentTargetWaypoint.getZ());
                    this.getNavigation().moveTo(currentTargetWaypoint.getX() + 0.5D, targetY, currentTargetWaypoint.getZ() + 0.5D, 1.0D);
                }
            }
        }
    }

    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return false;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (leftHorseUuid != null) tag.putUUID("LeftHorse", leftHorseUuid);
        if (rightHorseUuid != null) tag.putUUID("RightHorse", rightHorseUuid);
        if (extensionWagonUuid != null) tag.putUUID("ExtensionWagon", extensionWagonUuid);
        tag.putInt("OriginRegionX", originRegionX);
        tag.putInt("OriginRegionZ", originRegionZ);
        tag.putInt("OriginSubX", originSubX);
        tag.putInt("OriginSubZ", originSubZ);
        tag.putInt("BorderGoalsReached", borderGoalsReached);
        tag.putBoolean("IsWaitingAtWaypoint", isWaitingAtWaypoint);
        tag.putInt("WaitTicksRemaining", waitTicksRemaining);
        if (currentTargetWaypoint != null) {
            tag.putLong("TargetWaypoint", currentTargetWaypoint.asLong());
        }
        tag.putBoolean("StationaryMode", stationaryMode);
        tag.putBoolean("CustomEscapeMission", customEscapeMission);
        tag.putBoolean("SkipWaypointWait", skipWaypointWait);
        tag.putInt("CustomWaypointIndex", customWaypointIndex);
        if (!customWaypoints.isEmpty()) {
            long[] packed = new long[customWaypoints.size()];
            for (int i = 0; i < customWaypoints.size(); i++) {
                packed[i] = customWaypoints.get(i).asLong();
            }
            tag.putLongArray("CustomWaypoints", packed);
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.hasUUID("LeftHorse")) leftHorseUuid = tag.getUUID("LeftHorse");
        if (tag.hasUUID("RightHorse")) rightHorseUuid = tag.getUUID("RightHorse");
        if (tag.hasUUID("ExtensionWagon")) extensionWagonUuid = tag.getUUID("ExtensionWagon");
        originRegionX = tag.getInt("OriginRegionX");
        originRegionZ = tag.getInt("OriginRegionZ");
        originSubX = tag.getInt("OriginSubX");
        originSubZ = tag.getInt("OriginSubZ");
        borderGoalsReached = tag.getInt("BorderGoalsReached");
        isWaitingAtWaypoint = tag.getBoolean("IsWaitingAtWaypoint");
        waitTicksRemaining = tag.getInt("WaitTicksRemaining");
        if (tag.contains("TargetWaypoint")) {
            currentTargetWaypoint = BlockPos.of(tag.getLong("TargetWaypoint"));
        }
        stationaryMode = tag.getBoolean("StationaryMode");
        customEscapeMission = tag.getBoolean("CustomEscapeMission");
        skipWaypointWait = tag.getBoolean("SkipWaypointWait");
        customWaypointIndex = tag.getInt("CustomWaypointIndex");
        customWaypoints.clear();
        if (tag.contains("CustomWaypoints")) {
            for (long packed : tag.getLongArray("CustomWaypoints")) {
                customWaypoints.add(BlockPos.of(packed));
            }
        }
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "movement", 2, state -> {
            if (this.isMoving()) {
                return state.setAndContinue(RawAnimation.begin().thenLoop("moving"));
            }
            return PlayState.STOP;
        }));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }
}
