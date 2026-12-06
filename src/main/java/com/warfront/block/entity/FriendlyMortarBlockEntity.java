package com.warfront.block.entity;

import com.warfront.entity.FriendlyArtilleryShellEntity;
import com.warfront.menu.FriendlyMortarMenu;
import com.warfront.sound.WarfrontSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;

import java.util.ArrayList;
import java.util.List;

/**
 * BlockEntity controlling the automated targeting, fuel consumption, random chambering,
 * and ballistic firing logic of the Friendly Mortar Support emplacement.
 */
public class FriendlyMortarBlockEntity extends AbstractPlayerFortificationBlockEntity implements MortarAudioSource {

    public static final float YAW_SPEED_DEG_PER_TICK = 0.5F;
    public static final float PITCH_SPEED_DEG_PER_TICK = 0.25F;
    public static final int COOLDOWN_TICKS = 300; // 15 seconds
    public static final int POST_FIRE_ROTATION_LOCK_TICKS = 60; // 3 seconds
    public static final double MUZZLE_VELOCITY = 3.0D; // 60 m/s
    public static final double GRAVITY = 0.05D;

    private static final RawAnimation RECOIL_ANIM = RawAnimation.begin().thenPlay("recoil");

    private int recoilTicks = 0;
    private int rotationLockTicks = 0;
    private LoadedShellType currentLoadedShell = LoadedShellType.NONE;
    private float targetGroundY = 64.0F;
    private Vec3 currentAimTarget = null;

    public FriendlyMortarBlockEntity(BlockPos pos, BlockState state) {
        super(WarfrontBlockEntities.FRIENDLY_MORTAR.get(), pos, state, 45.0F);
    }

    @Override
    protected int getChamberDataValue() {
        return this.currentLoadedShell.getId();
    }

    @Override
    protected void setChamberDataValue(int value) {
        this.currentLoadedShell = LoadedShellType.fromId(value);
    }

    @Override
    protected boolean hasChamberedAmmo() {
        return this.currentLoadedShell != LoadedShellType.NONE;
    }

    @Override
    public void voidChamber() {
        this.currentLoadedShell = LoadedShellType.NONE;
        setChanged();
    }

    @Override
    public boolean isValidAmmoItem(ItemStack stack) {
        return LoadedShellType.fromItem(stack.getItem()) != LoadedShellType.NONE;
    }

    public void serverTick() {
        if (level == null || !(level instanceof ServerLevel serverLevel)) return;

        if (!tickTerritorialVerification(serverLevel)) {
            return;
        }
        if (this.deactivated) {
            return;
        }

        if (reloadCooldown > 0) reloadCooldown--;
        if (recoilTicks > 0) recoilTicks--;

        boolean stateChanged = false;

        // 1. Chambering: When chamber is empty, pick a random non-empty ammo slot and void 1 item
        if (this.currentLoadedShell == LoadedShellType.NONE) {
            List<Integer> availableSlots = new ArrayList<>();
            for (int i = 0; i < AMMO_SLOTS; i++) {
                ItemStack stack = this.items.get(i);
                if (!stack.isEmpty() && LoadedShellType.fromItem(stack.getItem()) != LoadedShellType.NONE) {
                    availableSlots.add(i);
                }
            }
            if (!availableSlots.isEmpty()) {
                int chosenIndex = availableSlots.get(serverLevel.random.nextInt(availableSlots.size()));
                ItemStack chosenStack = this.items.get(chosenIndex);
                this.currentLoadedShell = LoadedShellType.fromItem(chosenStack.getItem());
                chosenStack.shrink(1);
                stateChanged = true;
            }
        }

        // 2. Conditional Fuel Burn Logic
        if (tickConditionalFuelBurn()) {
            stateChanged = true;
        }

        if (this.rotationLockTicks > 0) {
            this.rotationLockTicks--;
            this.targetYaw = this.currentYaw;
            this.targetPitch = this.currentPitch;
            this.prevYaw = this.currentYaw;
            this.prevPitch = this.currentPitch;
            if (this.rotationLockTicks == 0) {
                stateChanged = true;
            }
            syncAnglesIfChanged(serverLevel, stateChanged, 10);
            return;
        }

        // 3. Target Acquisition & Aiming (Only operates if fueled)
        if (isOperational() && this.currentLoadedShell != LoadedShellType.NONE) {
            this.scanInterval++;
            if (this.scanInterval >= 20 || !this.hasTarget) {
                this.scanInterval = 0;
                acquireTarget(serverLevel);
            }

            if (this.currentAimTarget != null) {
                calculateAimAngles(this.currentAimTarget);
                this.hasTarget = true;
            } else {
                this.hasTarget = false;
            }
        } else {
            this.hasTarget = false;
            this.currentAimTarget = null;
        }

        // 4. Slew angles toward target (10 deg/sec yaw, 5 deg/sec pitch)
        slewAngles(YAW_SPEED_DEG_PER_TICK, PITCH_SPEED_DEG_PER_TICK);

        // 5. Fire mortar when aligned and ready
        if (this.hasTarget && this.reloadCooldown <= 0 && isOperational() && this.currentLoadedShell != LoadedShellType.NONE) {
            float absYawDiff = Math.abs(Mth.degreesDifference(this.currentYaw, this.targetYaw));
            float absPitchDiff = Math.abs(this.currentPitch - this.targetPitch);

            if (absYawDiff <= 0.8F && absPitchDiff <= 0.5F) {
                fireMortar(serverLevel);
                stateChanged = true;
            }
        }

        syncAnglesIfChanged(serverLevel, stateChanged, 10);
    }

    public void clientTick() {
        if (this.deactivated) {
            this.prevYaw = this.currentYaw;
            this.prevPitch = this.currentPitch;
            MortarAudioBridge.onClientTick(this);
            return;
        }
        if (this.rotationLockTicks > 0) {
            this.rotationLockTicks--;
            this.prevYaw = this.currentYaw;
            this.prevPitch = this.currentPitch;
        } else {
            clientSlewTick(YAW_SPEED_DEG_PER_TICK, PITCH_SPEED_DEG_PER_TICK);
        }
        if (this.recoilTicks > 0) {
            this.recoilTicks--;
        }
        MortarAudioBridge.onClientTick(this);
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (this.level != null && this.level.isClientSide) {
            MortarAudioBridge.onClientRemoved(this);
        }
    }

    @Override
    public BlockEntity asBlockEntity() {
        return this;
    }

    @Override
    public boolean isTurningForAudio() {
        return this.rotationLockTicks <= 0
                && isAudioActive()
                && MortarAudioSource.hasAngularDelta(this.prevYaw, this.currentYaw, this.prevPitch, this.currentPitch);
    }

    @Override
    public boolean isRotationLockedForAudio() {
        return this.rotationLockTicks > 0;
    }

    @Override
    public boolean isAudioActive() {
        return !this.isRemoved() && !this.deactivated;
    }

    private void acquireTarget(ServerLevel serverLevel) {
        if (this.currentLoadedShell == LoadedShellType.SMOKE) {
            acquireSmokeTarget(serverLevel);
        } else {
            acquireHostileTarget(serverLevel);
        }
    }

    private void acquireSmokeTarget(ServerLevel serverLevel) {
        Vec3 bestMidpoint = null;
        double bestDistSq = Double.MAX_VALUE;

        for (ServerPlayer player : serverLevel.players()) {
            if (!player.isAlive() || player.isCreative() || player.isSpectator()) continue;
            if (!isInRange(player.blockPosition())) continue;

            for (Mob mob : serverLevel.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(32.0D))) {
                if (mob.isAlive() && mob.getTarget() == player) {
                    double distSq = player.distanceToSqr(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.0D, worldPosition.getZ() + 0.5D);
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        bestMidpoint = player.position().add(mob.position()).scale(0.5D);
                        this.targetGroundY = (float) Math.min(player.getY(), mob.getY());
                    }
                }
            }
        }

        this.currentAimTarget = bestMidpoint;
    }

    private void acquireHostileTarget(ServerLevel serverLevel) {
        Monster bestTarget = null;
        double bestDistSq = Double.MAX_VALUE;

        for (Monster monster : serverLevel.getEntitiesOfClass(Monster.class,
                new AABB(worldPosition).inflate(180.0D, 64.0D, 180.0D))) {
            if (!monster.isAlive()) continue;
            if (!isInRange(monster.blockPosition())) continue;

            BlockPos headPos = monster.blockPosition().above();
            if (!serverLevel.canSeeSky(headPos)) {
                int surfaceY = serverLevel.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, monster.blockPosition()).getY();
                if (monster.getY() < surfaceY - 2) {
                    continue;
                }
            }

            double distSq = monster.distanceToSqr(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.0D, worldPosition.getZ() + 0.5D);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestTarget = monster;
            }
        }

        if (bestTarget != null) {
            this.currentAimTarget = bestTarget.position();
            this.targetGroundY = (float) bestTarget.getY();
        } else {
            this.currentAimTarget = null;
        }
    }

    private boolean isInRange(BlockPos targetPos) {
        double distSq = targetPos.distToCenterSqr(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.0D, worldPosition.getZ() + 0.5D);
        if (distSq < 144.0D) {
            return false;
        }
        return isIn3x3SubRegions(targetPos);
    }

    private void calculateAimAngles(Vec3 target) {
        double muzzleX = worldPosition.getX() + 0.5D;
        double muzzleY = worldPosition.getY() + 1.8D;
        double muzzleZ = worldPosition.getZ() + 0.5D;

        double dx = target.x - muzzleX;
        double dy = target.y - muzzleY;
        double dz = target.z - muzzleZ;
        double distHoriz = Math.sqrt(dx * dx + dz * dz);

        this.targetYaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(dx, -dz)));

        double v0 = MUZZLE_VELOCITY;
        double g = GRAVITY;
        double v0Sq = v0 * v0;
        double term = v0Sq * v0Sq - g * (g * distHoriz * distHoriz + 2.0D * dy * v0Sq);

        if (term >= 0 && distHoriz > 1.0D) {
            double tanTheta = (v0Sq + Math.sqrt(term)) / (g * distHoriz);
            this.targetPitch = Mth.clamp((float) Math.toDegrees(Math.atan(tanTheta)), 45.0F, 87.0F);
        } else {
            this.targetPitch = 60.0F;
        }
    }

    private void fireMortar(ServerLevel serverLevel) {
        double pitchRad = Math.toRadians(this.currentPitch);
        double yawRad = Math.toRadians(this.currentYaw);

        double barrelLength = 1.8D;
        double vHoriz = MUZZLE_VELOCITY * Math.cos(pitchRad);
        double vx = vHoriz * Math.sin(yawRad);
        double vz = -vHoriz * Math.cos(yawRad);
        double vy = MUZZLE_VELOCITY * Math.sin(pitchRad);

        double spawnX = worldPosition.getX() + 0.5D + (barrelLength * Math.sin(yawRad) * Math.cos(pitchRad));
        double spawnY = worldPosition.getY() + 1.8D + (barrelLength * Math.sin(pitchRad));
        double spawnZ = worldPosition.getZ() + 0.5D + (-barrelLength * Math.cos(yawRad) * Math.cos(pitchRad));

        FriendlyArtilleryShellEntity shell = new FriendlyArtilleryShellEntity(serverLevel, spawnX, spawnY, spawnZ, this.currentLoadedShell, this.targetGroundY);
        shell.setDeltaMovement(vx, vy, vz);
        serverLevel.addFreshEntity(shell);

        serverLevel.playSound(null, worldPosition, WarfrontSounds.MORTAR_FIRE.get(), SoundSource.BLOCKS, 1.0F, 1.0F);

        serverLevel.sendParticles(ParticleTypes.EXPLOSION_EMITTER, spawnX, spawnY, spawnZ, 1, 0.0D, 0.0D, 0.0D, 0.0D);
        serverLevel.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, spawnX, spawnY, spawnZ, 18, 0.3D, 0.3D, 0.3D, 0.12D);
        serverLevel.sendParticles(ParticleTypes.FLAME, spawnX, spawnY, spawnZ, 10, 0.2D, 0.2D, 0.2D, 0.15D);

        this.recoilTicks = 15;
        this.reloadCooldown = COOLDOWN_TICKS;
        this.rotationLockTicks = POST_FIRE_ROTATION_LOCK_TICKS;
        this.currentLoadedShell = LoadedShellType.NONE;

        triggerAnim("recoil_controller", "recoil");

        setChanged();
        serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("container.warfront.friendly_mortar");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int containerId, Inventory playerInventory, Player player) {
        return new FriendlyMortarMenu(containerId, playerInventory, this, this.dataAccess);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putInt("RecoilTicks", this.recoilTicks);
        tag.putInt("RotationLockTicks", this.rotationLockTicks);
        tag.putByte("LoadedShell", (byte) this.currentLoadedShell.getId());
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        this.recoilTicks = tag.getInt("RecoilTicks");
        this.rotationLockTicks = tag.getInt("RotationLockTicks");
        this.currentLoadedShell = LoadedShellType.fromId(tag.getByte("LoadedShell"));
    }

    @Override
    protected void writeExtraUpdateTag(CompoundTag tag) {
        super.writeExtraUpdateTag(tag);
        tag.putInt("RecoilTicks", this.recoilTicks);
        tag.putInt("RotationLockTicks", this.rotationLockTicks);
        tag.putByte("LoadedShell", (byte) this.currentLoadedShell.getId());
    }

    @Override
    protected void readExtraUpdateTag(CompoundTag tag) {
        super.readExtraUpdateTag(tag);
        this.currentLoadedShell = LoadedShellType.fromId(tag.getByte("LoadedShell"));
        int newRecoil = tag.getInt("RecoilTicks");
        if (newRecoil > 0 && this.recoilTicks <= 0) {
            triggerAnim("recoil_controller", "recoil");
        }
        this.recoilTicks = newRecoil;
        this.rotationLockTicks = tag.getInt("RotationLockTicks");
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "recoil_controller", 0, state -> {
            if (this.recoilTicks > 0) {
                return state.setAndContinue(RECOIL_ANIM);
            }
            return PlayState.STOP;
        }).triggerableAnim("recoil", RECOIL_ANIM));
    }
}
