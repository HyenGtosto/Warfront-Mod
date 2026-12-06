package com.warfront.block.entity;

import com.warfront.entity.ArtilleryShellEntity;
import com.warfront.sound.WarfrontSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;

import java.util.UUID;

/**
 * BlockEntity controlling the automated targeting, rotation, elevation, and ballistic
 * firing logic of the Pillager Heavy Mortar.
 */
public class MortarBlockEntity extends AbstractTurretBlockEntity implements MortarAudioSource {

    // Speeds: 10 deg/sec rotation (0.5 deg/tick), 5 deg/sec pitch (0.25 deg/tick)
    public static final float YAW_SPEED_DEG_PER_TICK = 0.5F;
    public static final float PITCH_SPEED_DEG_PER_TICK = 0.25F;

    // Cooldown: 15 seconds (300 ticks); post-fire rotation lock: 3 seconds (60 ticks)
    public static final int COOLDOWN_TICKS = 300;
    public static final int POST_FIRE_ROTATION_LOCK_TICKS = 60;

    // Ballistic parameters (Range ~180 blocks)
    public static final double MUZZLE_VELOCITY = 3.0D; // 60 m/s
    public static final double GRAVITY = 0.05D;

    private static final RawAnimation RECOIL_ANIM = RawAnimation.begin().thenPlay("recoil");

    private int recoilTicks = 0;
    private int rotationLockTicks = 0;
    private UUID targetPlayerUuid = null;

    public MortarBlockEntity(BlockPos pos, BlockState state) {
        super(WarfrontBlockEntities.MORTAR.get(), pos, state, 45.0F);
    }

    public void serverTick() {
        if (level == null || !(level instanceof ServerLevel serverLevel)) return;

        if (reloadCooldown > 0) reloadCooldown--;
        if (recoilTicks > 0) recoilTicks--;

        if (this.rotationLockTicks > 0) {
            this.rotationLockTicks--;
            this.targetYaw = this.currentYaw;
            this.targetPitch = this.currentPitch;
            this.prevYaw = this.currentYaw;
            this.prevPitch = this.currentPitch;
            syncAnglesIfChanged(serverLevel, this.rotationLockTicks == 0, 5);
            return;
        }

        scanInterval++;
        if (scanInterval >= 20 || targetPlayerUuid == null) {
            scanInterval = 0;
            acquireTarget(serverLevel);
        }

        // Track targeted player position if valid
        ServerPlayer targetPlayer = null;
        if (targetPlayerUuid != null) {
            targetPlayer = serverLevel.getServer().getPlayerList().getPlayer(targetPlayerUuid);
            if (targetPlayer == null || !isValidTarget(serverLevel, targetPlayer)) {
                targetPlayerUuid = null;
                hasTarget = false;
            }
        }

        if (targetPlayer != null) {
            calculateAimAngles(targetPlayer);
            hasTarget = true;
        }

        // Slew current angles toward target angles (10 deg/sec yaw, 5 deg/sec pitch)
        slewAngles(YAW_SPEED_DEG_PER_TICK, PITCH_SPEED_DEG_PER_TICK);

        // Check if aligned and ready to fire (cooldown gates next shot)
        if (hasTarget && reloadCooldown <= 0) {
            float absYawDiff = Math.abs(Mth.degreesDifference(this.currentYaw, this.targetYaw));
            float absPitchDiff = Math.abs(this.currentPitch - this.targetPitch);

            if (absYawDiff <= 0.8F && absPitchDiff <= 0.5F) {
                fireMortar(serverLevel);
            }
        }

        syncAnglesIfChanged(serverLevel, false, 5);
    }

    public void clientTick() {
        if (this.rotationLockTicks > 0) {
            this.rotationLockTicks--;
            this.prevYaw = this.currentYaw;
            this.prevPitch = this.currentPitch;
        } else {
            clientSlewTick(YAW_SPEED_DEG_PER_TICK, PITCH_SPEED_DEG_PER_TICK);
        }
        if (recoilTicks > 0) {
            recoilTicks--;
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
        return !this.isRemoved();
    }

    private void acquireTarget(ServerLevel serverLevel) {
        ServerPlayer bestTarget = null;
        double bestDistSq = Double.MAX_VALUE;

        for (ServerPlayer player : serverLevel.players()) {
            if (!isValidTarget(serverLevel, player)) continue;

            double distSq = player.distanceToSqr(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.0D, worldPosition.getZ() + 0.5D);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestTarget = player;
            }
        }

        if (bestTarget != null) {
            this.targetPlayerUuid = bestTarget.getUUID();
        } else {
            this.targetPlayerUuid = null;
            this.hasTarget = false;
        }
    }

    private boolean isValidTarget(ServerLevel serverLevel, ServerPlayer player) {
        if (!player.isAlive() || player.isCreative() || player.isSpectator()) {
            return false;
        }
        if (!isIn3x3SubRegions(player.blockPosition())) {
            return false;
        }

        // Minimum range: 12 blocks
        double distSq = player.distanceToSqr(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.0D, worldPosition.getZ() + 0.5D);
        if (distSq < 144.0D) {
            return false;
        }

        // Must see sky: "assume there isnt anything between the shell and player if player can see sky"
        BlockPos playerHeadPos = player.blockPosition().above();
        if (!serverLevel.canSeeSky(playerHeadPos)) {
            int surfaceY = serverLevel.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, player.blockPosition()).getY();
            if (player.getY() < surfaceY - 2) {
                return false;
            }
        }
        return true;
    }

    private void calculateAimAngles(ServerPlayer player) {
        double muzzleX = worldPosition.getX() + 0.5D;
        double muzzleY = worldPosition.getY() + 1.8D;
        double muzzleZ = worldPosition.getZ() + 0.5D;

        double dx = player.getX() - muzzleX;
        double dz = player.getZ() - muzzleZ;
        double dy = player.getY() - muzzleY;
        double distHoriz = Math.sqrt(dx * dx + dz * dz);

        this.targetYaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(dx, -dz)));

        double v0 = MUZZLE_VELOCITY;
        double g = GRAVITY;
        double v0Sq = v0 * v0;
        double term = v0Sq * v0Sq - g * (g * distHoriz * distHoriz + 2.0D * dy * v0Sq);

        if (term >= 0 && distHoriz > 1.0D) {
            double tanTheta = (v0Sq + Math.sqrt(term)) / (g * distHoriz);
            double thetaRad = Math.atan(tanTheta);
            this.targetPitch = Mth.clamp((float) Math.toDegrees(thetaRad), 45.0F, 87.0F);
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

        ArtilleryShellEntity shell = new ArtilleryShellEntity(serverLevel, spawnX, spawnY, spawnZ);
        shell.setDeltaMovement(vx, vy, vz);
        serverLevel.addFreshEntity(shell);

        serverLevel.playSound(null, worldPosition, WarfrontSounds.MORTAR_FIRE.get(), SoundSource.BLOCKS, 1.0F, 1.0F);

        serverLevel.sendParticles(ParticleTypes.EXPLOSION_EMITTER, spawnX, spawnY, spawnZ, 1, 0.0D, 0.0D, 0.0D, 0.0D);
        serverLevel.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, spawnX, spawnY, spawnZ, 20, 0.3D, 0.3D, 0.3D, 0.12D);
        serverLevel.sendParticles(ParticleTypes.FLAME, spawnX, spawnY, spawnZ, 12, 0.2D, 0.2D, 0.2D, 0.15D);

        this.recoilTicks = 15;
        this.reloadCooldown = COOLDOWN_TICKS;
        this.rotationLockTicks = POST_FIRE_ROTATION_LOCK_TICKS;

        triggerAnim("recoil_controller", "recoil");

        setChanged();
        serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
    }

    public float getRecoilOffset(float partialTicks) {
        if (this.recoilTicks <= 0) return 0.0F;
        float progress = (this.recoilTicks - partialTicks) / 10.0F;
        if (progress < 0.3F) {
            return (progress / 0.3F) * 3.5F;
        } else {
            return (1.0F - (progress - 0.3F) / 0.7F) * 3.5F;
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        saveAimNbt(tag);
        tag.putInt("RecoilTicks", this.recoilTicks);
        tag.putInt("RotationLockTicks", this.rotationLockTicks);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        loadAimNbt(tag);
        this.recoilTicks = tag.getInt("RecoilTicks");
        this.rotationLockTicks = tag.getInt("RotationLockTicks");
    }

    @Override
    protected void writeExtraUpdateTag(CompoundTag tag) {
        tag.putInt("RecoilTicks", this.recoilTicks);
        tag.putInt("RotationLockTicks", this.rotationLockTicks);
    }

    @Override
    protected void readExtraUpdateTag(CompoundTag tag) {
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
