package com.warfront.block.entity;

import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.BallistaBoltEntity;
import com.warfront.entity.SmokeScreenEntity;
import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
import com.warfront.menu.FriendlyBallistaMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.Animation;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;

import java.util.List;
import java.util.UUID;

/**
 * BlockEntity controlling automated targeting, fuel consumption (furnace fuel/coal),
 * ballista bolt chambering, and direct-fire supersonic launching of the Friendly Giant Ballista.
 */
public class FriendlyBallistaBlockEntity extends AbstractPlayerFortificationBlockEntity {

    public static final float YAW_SPEED_DEG_PER_TICK = 0.75F;   // 15 deg/sec
    public static final float PITCH_SPEED_DEG_PER_TICK = 0.375F; // 7.5 deg/sec
    public static final float MIN_PITCH = -25.0F;
    public static final float MAX_PITCH = 35.0F;
    public static final int COOLDOWN_TICKS = 300;                // 15 seconds
    public static final double MUZZLE_VELOCITY = 8.0D;           // 160 m/s
    public static final double GRAVITY = BallistaBoltEntity.GRAVITY;

    private static final RawAnimation FIRE_AND_RELOAD_ANIM =
            RawAnimation.begin()
                    .then("shoot", Animation.LoopType.PLAY_ONCE)
                    .then("reload", Animation.LoopType.PLAY_ONCE);

    private int fireAnimTicks = 0;
    private boolean boltChambered = false;
    private UUID targetEntityUuid = null;

    public FriendlyBallistaBlockEntity(BlockPos pos, BlockState state) {
        super(WarfrontBlockEntities.FRIENDLY_BALLISTA.get(), pos, state, 0.0F);
    }

    @Override
    protected int getChamberDataValue() {
        return this.boltChambered ? 1 : 0;
    }

    @Override
    protected void setChamberDataValue(int value) {
        this.boltChambered = (value == 1);
    }

    @Override
    protected boolean hasChamberedAmmo() {
        return this.boltChambered;
    }

    @Override
    public void voidChamber() {
        this.boltChambered = false;
        setChanged();
    }

    @Override
    public boolean isValidAmmoItem(ItemStack stack) {
        return stack.is(WarfrontBlocks.BALLISTA_BOLT_ITEM.get());
    }

    public boolean isBoltChambered() {
        return this.boltChambered;
    }

    public int getFireAnimTicks() {
        return this.fireAnimTicks;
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
        if (fireAnimTicks > 0) fireAnimTicks--;

        boolean stateChanged = false;

        // 2. Chambering: When chamber is empty, draw 1 Giant Ballista Bolt from ammo slots
        if (!this.boltChambered) {
            for (int i = 0; i < AMMO_SLOTS; i++) {
                ItemStack stack = this.items.get(i);
                if (!stack.isEmpty() && isValidAmmoItem(stack)) {
                    stack.shrink(1);
                    this.boltChambered = true;
                    stateChanged = true;
                    break;
                }
            }
        }

        // 3. Conditional Fuel Burn Logic
        if (tickConditionalFuelBurn()) {
            stateChanged = true;
        }

        // 4. Target Acquisition & Direct-Fire Aiming
        LivingEntity currentTarget = null;
        if (isOperational() && this.boltChambered) {
            this.scanInterval++;
            if (this.scanInterval >= 20 || this.targetEntityUuid == null) {
                this.scanInterval = 0;
                acquireTarget(serverLevel);
            }

            if (this.targetEntityUuid != null) {
                if (serverLevel.getEntity(this.targetEntityUuid) instanceof LivingEntity living && isValidTarget(living)) {
                    currentTarget = living;
                    this.hasTarget = true;
                } else {
                    this.targetEntityUuid = null;
                    this.hasTarget = false;
                }
            }
        } else {
            this.hasTarget = false;
            this.targetEntityUuid = null;
        }

        if (currentTarget != null) {
            calculateAimAngles(currentTarget);
        }

        // 5. Slew angles toward target
        slewAngles(YAW_SPEED_DEG_PER_TICK, PITCH_SPEED_DEG_PER_TICK);

        // 6. Fire ballista when aligned and ready
        if (this.hasTarget && this.reloadCooldown <= 0 && isOperational() && this.boltChambered) {
            float absYawDiff = Math.abs(Mth.degreesDifference(this.currentYaw, this.targetYaw));
            float absPitchDiff = Math.abs(this.currentPitch - this.targetPitch);

            if (absYawDiff <= YAW_SPEED_DEG_PER_TICK && absPitchDiff <= PITCH_SPEED_DEG_PER_TICK) {
                this.currentYaw = this.targetYaw;
                this.currentPitch = this.targetPitch;
                fireBallista(serverLevel);
                stateChanged = true;
            }
        }

        syncAnglesIfChanged(serverLevel, stateChanged, 10);
    }

    public void clientTick() {
        if (this.deactivated) {
            this.prevYaw = this.currentYaw;
            this.prevPitch = this.currentPitch;
            return;
        }
        clientSlewTick(YAW_SPEED_DEG_PER_TICK, PITCH_SPEED_DEG_PER_TICK);
        if (this.fireAnimTicks > 0) {
            this.fireAnimTicks--;
        }
    }

    private void acquireTarget(ServerLevel serverLevel) {
        LivingEntity bestTarget = null;
        double bestDistSq = Double.MAX_VALUE;
        Vec3 muzzlePos = new Vec3(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.5625D, worldPosition.getZ() + 0.5D);

        AABB searchBox = new AABB(worldPosition).inflate(160.0D, 64.0D, 160.0D);
        List<LivingEntity> entities = serverLevel.getEntitiesOfClass(LivingEntity.class, searchBox, this::isValidTarget);

        for (LivingEntity entity : entities) {
            double distSq = entity.distanceToSqr(muzzlePos);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestTarget = entity;
            }
        }

        if (bestTarget != null) {
            this.targetEntityUuid = bestTarget.getUUID();
        } else {
            this.targetEntityUuid = null;
            this.hasTarget = false;
        }
    }

    private boolean isValidTarget(LivingEntity target) {
        if (!target.isAlive() || target.isSpectator()) {
            return false;
        }
        if (target instanceof Player player && player.isCreative()) {
            return false;
        }

        boolean isHostile = (target instanceof Monster) || (target instanceof Raider);
        if (target instanceof Player player && this.level instanceof ServerLevel serverLevel) {
            if (this.ownerFactionId != null) {
                PlayerFactionData data = PlayerFactionData.get(serverLevel);
                PlayerFaction pf = data.getFactionByPlayer(player.getUUID());
                if (pf != null && this.ownerFactionId.equals(pf.getId())) {
                    return false;
                }
            }
        } else if (!isHostile) {
            return false;
        }

        Vec3 muzzlePos = new Vec3(worldPosition.getX() + 0.5D, worldPosition.getY() + 1.5625D, worldPosition.getZ() + 0.5D);
        double distSq = target.distanceToSqr(muzzlePos);
        if (distSq < 64.0D || distSq > 25600.0D) {
            return false;
        }

        double dx = target.getX() - muzzlePos.x;
        double dz = target.getZ() - muzzlePos.z;
        double dy = (target.getY() + target.getBbHeight() * 0.70D) - muzzlePos.y;
        double distHoriz = Math.sqrt(dx * dx + dz * dz);
        if (distHoriz < 1.0E-4D) return false;
        double flightTicks = distHoriz / MUZZLE_VELOCITY;
        double dropComp = 0.5D * GRAVITY * flightTicks * flightTicks;
        double reqPitch = Math.toDegrees(Math.atan2(dy + dropComp, distHoriz));
        if (reqPitch < MIN_PITCH || reqPitch > MAX_PITCH) {
            return false;
        }

        if (!isIn3x3SubRegions(target.blockPosition())) {
            return false;
        }

        if (SmokeScreenEntity.isInsideSmoke(target.position())) {
            return false;
        }

        return this.level instanceof ServerLevel sl && hasLineOfSight(sl, muzzlePos, target.getEyePosition());
    }

    private void calculateAimAngles(LivingEntity target) {
        double muzzleX = worldPosition.getX() + 0.5D;
        double muzzleY = worldPosition.getY() + 1.5625D;
        double muzzleZ = worldPosition.getZ() + 0.5D;

        double rawDx = target.getX() - muzzleX;
        double rawDz = target.getZ() - muzzleZ;
        double rawDist = Math.sqrt(rawDx * rawDx + rawDz * rawDz);
        double flightTicks = rawDist / MUZZLE_VELOCITY;

        Vec3 targetVel = target.getDeltaMovement();
        double targetX = target.getX() + targetVel.x * flightTicks;
        double targetY = target.getY() + target.getBbHeight() * 0.70D;
        double targetZ = target.getZ() + targetVel.z * flightTicks;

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
            this.targetEntityUuid = null;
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

        BallistaBoltEntity bolt = new BallistaBoltEntity(serverLevel, spawnX, spawnY, spawnZ, false, this.ownerFactionId);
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
        this.boltChambered = false;

        triggerAnim("fire_controller", "fire_cycle");

        setChanged();
        serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("container.warfront.friendly_ballista");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int containerId, Inventory playerInventory, Player player) {
        return new FriendlyBallistaMenu(containerId, playerInventory, this, this.dataAccess);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putInt("FireAnimTicks", this.fireAnimTicks);
        tag.putBoolean("BoltChambered", this.boltChambered);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        this.fireAnimTicks = tag.getInt("FireAnimTicks");
        this.boltChambered = tag.getBoolean("BoltChambered");
    }

    @Override
    protected void writeExtraUpdateTag(CompoundTag tag) {
        super.writeExtraUpdateTag(tag);
        tag.putInt("FireAnimTicks", this.fireAnimTicks);
        tag.putBoolean("BoltChambered", this.boltChambered);
    }

    @Override
    protected void readExtraUpdateTag(CompoundTag tag) {
        super.readExtraUpdateTag(tag);
        this.boltChambered = tag.getBoolean("BoltChambered");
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
