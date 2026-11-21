package com.warfront.block.entity;

import com.warfront.entity.BallistaBoltEntity;
import com.warfront.entity.SmokeScreenEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.Animation;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;

import java.util.UUID;

/**
 * BlockEntity controlling the automated targeting, horizontal traverse ("Body" bone),
 * vertical elevation ("Ballista" bone), and supersonic bolt firing of the Pillager Giant Ballista.
 */
public class PillagerBallistaBlockEntity extends AbstractTurretBlockEntity {

    // Slew speeds: 15 deg/sec yaw (0.75 deg/tick), 7.5 deg/sec pitch (0.375 deg/tick)
    public static final float YAW_SPEED_DEG_PER_TICK = 0.75F;
    public static final float PITCH_SPEED_DEG_PER_TICK = 0.375F;

    public static final float MIN_PITCH = -25.0F;
    public static final float MAX_PITCH = 35.0F;
    public static final int COOLDOWN_TICKS = 300;
    public static final double MUZZLE_VELOCITY = 7.0D; // 140 m/s
    public static final double GRAVITY = BallistaBoltEntity.GRAVITY; // 0.005 blocks/tick^2

    private static final RawAnimation FIRE_AND_RELOAD_ANIM =
            RawAnimation.begin()
                    .then("shoot", Animation.LoopType.PLAY_ONCE)
                    .then("reload", Animation.LoopType.PLAY_ONCE);

    private int fireAnimTicks = 0;
    private UUID targetPlayerUuid = null;

    public PillagerBallistaBlockEntity(BlockPos pos, BlockState state) {
        super(WarfrontBlockEntities.PILLAGER_BALLISTA.get(), pos, state, 0.0F);
    }

    public void serverTick() {
        if (level == null || !(level instanceof ServerLevel serverLevel)) return;

        if (reloadCooldown > 0) reloadCooldown--;
        if (fireAnimTicks > 0) fireAnimTicks--;

        scanInterval++;
        if (scanInterval >= 20 || targetPlayerUuid == null) {
            scanInterval = 0;
            acquireTarget(serverLevel);
        }

        ServerPlayer targetPlayer = null;
        if (targetPlayerUuid != null) {
            targetPlayer = serverLevel.getServer().getPlayerList().getPlayer(targetPlayerUuid);
            if (targetPlayer == null || !isValidTarget(serverLevel, targetPlayer)) {
                targetPlayerUuid = null;
                hasTarget = false;
            }
        }

        if (targetPlayer != null) {
            this.hasTarget = true;
            calculateAimAngles(targetPlayer);
        }

        slewAngles(YAW_SPEED_DEG_PER_TICK, PITCH_SPEED_DEG_PER_TICK);

        if (hasTarget && reloadCooldown <= 0) {
            float absYawDiff = Math.abs(Mth.degreesDifference(this.currentYaw, this.targetYaw));
            float absPitchDiff = Math.abs(this.currentPitch - this.targetPitch);

            if (absYawDiff <= YAW_SPEED_DEG_PER_TICK && absPitchDiff <= PITCH_SPEED_DEG_PER_TICK) {
                this.currentYaw = this.targetYaw;
                this.currentPitch = this.targetPitch;
                fireBallista(serverLevel);
            }
        }

        syncAnglesIfChanged(serverLevel, false, 5);
    }

    public void clientTick() {
        clientSlewTick(YAW_SPEED_DEG_PER_TICK, PITCH_SPEED_DEG_PER_TICK);
        if (fireAnimTicks > 0) {
            fireAnimTicks--;
        }
    }

    private void acquireTarget(ServerLevel serverLevel) {
        ServerPlayer bestTarget = null;
        double bestDistSq = Double.MAX_VALUE;

        for (ServerPlayer player : serverLevel.players()) {
            if (!isValidTarget(serverLevel, player)) continue;

            double distSq = player.distanceToSqr(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.5625D, worldPosition.getZ() + 0.5D);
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

        Vec3 muzzlePos = new Vec3(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.5625D, worldPosition.getZ() + 0.5D);
        double distSq = player.distanceToSqr(muzzlePos);
        if (distSq < 64.0D || distSq > 25600.0D) {
            return false;
        }

        double dx = player.getX() - muzzlePos.x;
        double dz = player.getZ() - muzzlePos.z;
        double dy = (player.getY() + player.getBbHeight() * 0.70D) - muzzlePos.y;
        double distHoriz = Math.sqrt(dx * dx + dz * dz);
        if (distHoriz < 1.0E-4D) return false;
        double flightTicks = distHoriz / MUZZLE_VELOCITY;
        double dropComp = 0.5D * GRAVITY * flightTicks * flightTicks;
        double reqPitch = Math.toDegrees(Math.atan2(dy + dropComp, distHoriz));
        if (reqPitch < MIN_PITCH || reqPitch > MAX_PITCH) {
            return false;
        }

        if (SmokeScreenEntity.isInsideSmoke(player.position())) {
            return false;
        }
        return hasLineOfSight(serverLevel, muzzlePos, player.getEyePosition());
    }

    private void calculateAimAngles(ServerPlayer player) {
        double muzzleX = worldPosition.getX() + 0.5D;
        double muzzleY = worldPosition.getY() + 1.5625D;
        double muzzleZ = worldPosition.getZ() + 0.5D;

        double rawDx = player.getX() - muzzleX;
        double rawDz = player.getZ() - muzzleZ;
        double rawDist = Math.sqrt(rawDx * rawDx + rawDz * rawDz);
        double flightTicks = rawDist / MUZZLE_VELOCITY;

        Vec3 playerVel = player.getDeltaMovement();
        double targetX = player.getX() + playerVel.x * flightTicks;
        double targetY = player.getY() + player.getBbHeight() * 0.70D;
        double targetZ = player.getZ() + playerVel.z * flightTicks;

        double dx = targetX - muzzleX;
        double dz = targetZ - muzzleZ;
        double dy = targetY - muzzleY;
        double distHoriz = Math.sqrt(dx * dx + dz * dz);

        this.targetYaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(dx, -dz)));

        double dropCompensation = 0.5D * GRAVITY * flightTicks * flightTicks;
        double pitchRad = Math.atan2(dy + dropCompensation, Math.max(1.0D, distHoriz));
        float rawPitch = (float) Math.toDegrees(pitchRad);
        if (rawPitch < MIN_PITCH || rawPitch > MAX_PITCH) {
            this.hasTarget = false;
            this.targetPlayerUuid = null;
            return;
        }
        this.targetPitch = rawPitch;
    }

    private void fireBallista(ServerLevel serverLevel) {
        double pitchRad = Math.toRadians(this.currentPitch);
        double yawRad = Math.toRadians(this.currentYaw);

        double dirX = Math.sin(yawRad) * Math.cos(pitchRad);
        double dirY = Math.sin(pitchRad);
        double dirZ = -Math.cos(yawRad) * Math.cos(pitchRad);

        double vx = dirX * MUZZLE_VELOCITY;
        double vy = dirY * MUZZLE_VELOCITY;
        double vz = dirZ * MUZZLE_VELOCITY;

        double spawnOffset = 1.6D;
        double spawnX = worldPosition.getX() + 0.5D + dirX * spawnOffset;
        double spawnY = worldPosition.getY() + 1.5625D + dirY * spawnOffset;
        double spawnZ = worldPosition.getZ() + 0.5D + dirZ * spawnOffset;

        BallistaBoltEntity bolt = new BallistaBoltEntity(serverLevel, spawnX, spawnY, spawnZ, true, null);
        bolt.setDeltaMovement(vx, vy, vz);
        serverLevel.addFreshEntity(bolt);

        serverLevel.playSound(null, worldPosition, SoundEvents.CROSSBOW_SHOOT, SoundSource.BLOCKS, 6.0F, 0.55F);
        serverLevel.playSound(null, worldPosition, SoundEvents.WARDEN_SONIC_BOOM, SoundSource.BLOCKS, 4.5F, 1.35F);
        serverLevel.playSound(null, worldPosition, SoundEvents.IRON_GOLEM_ATTACK, SoundSource.BLOCKS, 3.5F, 0.75F);

        serverLevel.sendParticles(ParticleTypes.SONIC_BOOM, spawnX, spawnY, spawnZ, 1, 0.0D, 0.0D, 0.0D, 0.0D);
        serverLevel.sendParticles(ParticleTypes.CLOUD, spawnX, spawnY, spawnZ, 14, 0.25D, 0.25D, 0.25D, 0.08D);
        serverLevel.sendParticles(ParticleTypes.CRIT, spawnX, spawnY, spawnZ, 10, 0.2D, 0.2D, 0.2D, 0.15D);

        this.fireAnimTicks = 85;
        this.reloadCooldown = COOLDOWN_TICKS;

        triggerAnim("fire_controller", "fire_cycle");

        setChanged();
        serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        saveAimNbt(tag);
        tag.putInt("FireAnimTicks", this.fireAnimTicks);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        loadAimNbt(tag);
        this.fireAnimTicks = tag.getInt("FireAnimTicks");
    }

    @Override
    protected void writeExtraUpdateTag(CompoundTag tag) {
        tag.putInt("FireAnimTicks", this.fireAnimTicks);
    }

    @Override
    protected void readExtraUpdateTag(CompoundTag tag) {
        int newFireTicks = tag.getInt("FireAnimTicks");
        if (newFireTicks > 0 && this.fireAnimTicks <= 0) {
            triggerAnim("fire_controller", "fire_cycle");
        }
        this.fireAnimTicks = newFireTicks;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "fire_controller", 0, state -> {
            if (this.fireAnimTicks > 0) {
                return state.setAndContinue(FIRE_AND_RELOAD_ANIM);
            }
            state.getController().stop();
            return PlayState.STOP;
        }).triggerableAnim("fire_cycle", FIRE_AND_RELOAD_ANIM));
    }
}
