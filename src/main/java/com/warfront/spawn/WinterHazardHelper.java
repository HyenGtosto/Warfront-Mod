package com.warfront.spawn;

import com.warfront.entity.EntityTerrainVariant;
import com.warfront.entity.PillagerAlchemistEntity;
import com.warfront.entity.PillagerCannoneerEntity;
import com.warfront.entity.PillagerCommanderEntity;
import com.warfront.entity.PillagerEliteEntity;
import com.warfront.entity.PillagerIroncladEntity;
import com.warfront.entity.PillagerLegionnaireEntity;
import com.warfront.entity.PillagerMarksmanEntity;
import com.warfront.entity.PillagerRapidbowEntity;
import com.warfront.entity.PillagerRiflemanEntity;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.entity.PillagerWarriorEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PowderSnowBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import javax.annotation.Nullable;
import java.util.Locale;

/**
 * Manages snowy biome powder-snow counterplay across Warfront mobs:
 *   - Choice A: Equips leather snow-boots strictly on upgraded/elite Pillagers in snowy/arctic biomes
 *     (including vanilla powder-snow biomes such as grove and snowy_slopes), never on Warriors/Marksmen.
 *   - Choice 2.1 (Option 1A): Applies PathType.DANGER_POWDER_SNOW = 40.0F to unbooted mobs so squads
 *     detour around visible thin veins instead of treating them as 0.0F highways.
 *   - Option 2A (Physics Clamber Vault): Provides a periodic ~1s physical clamber lunge (vy = 0.76D)
 *     when trapped in powder snow, clearing 1-block pit lips despite vanilla's setDeltaMovement(ZERO).
 */
public final class WinterHazardHelper {

    private static final float UNBOOTED_POWDER_SNOW_MALUS = 40.0F;
    private static final double CLAMBER_UP_IMPULSE = 0.76D;
    private static final double CLAMBER_HORIZ_IMPULSE = 0.42D;
    private static final String CHECKED_KEY = "warfront_winter_checked";

    private WinterHazardHelper() {
    }

    public static boolean isManagedMob(Mob mob) {
        if (mob == null) {
            return false;
        }
        if (mob instanceof PillagerWarriorEntity
                || mob instanceof PillagerMarksmanEntity
                || mob instanceof PillagerRiflemanEntity
                || mob instanceof PillagerLegionnaireEntity
                || mob instanceof PillagerEliteEntity
                || mob instanceof PillagerCommanderEntity
                || mob instanceof PillagerAlchemistEntity
                || mob instanceof PillagerScoutEntity
                || mob instanceof PillagerCannoneerEntity
                || mob instanceof PillagerRapidbowEntity
                || mob instanceof PillagerIroncladEntity) {
            return true;
        }
        CompoundTag data = mob.getPersistentData();
        return data.getBoolean("warfront_roaming")
                || data.getBoolean("isPatrolMob")
                || data.getBoolean("isScoutMob")
                || data.getBoolean("isMissionMob")
                || data.getBoolean("warfront_garrison")
                || data.getBoolean("isAttackRoamer");
    }

    public static boolean isWinterBootEligible(Mob mob) {
        return mob instanceof PillagerRiflemanEntity
                || mob instanceof PillagerLegionnaireEntity
                || mob instanceof PillagerEliteEntity
                || mob instanceof PillagerCommanderEntity
                || mob instanceof PillagerAlchemistEntity
                || mob instanceof PillagerScoutEntity;
    }

    public static boolean isSnowyBiome(Mob mob, ServerLevel level) {
        if (mob == null || level == null) {
            return false;
        }
        if (EntityTerrainVariant.resolveForMob(mob, level) == EntityTerrainVariant.ARCTIC) {
            return true;
        }
        BlockPos pos = mob.blockPosition();
        Holder<Biome> biomeHolder = level.getNoiseBiome(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2);
        String path = biomeHolder.unwrapKey()
                .map(k -> k.location().getPath().toLowerCase(Locale.ROOT))
                .orElse("");
        if (path.contains("snow")
                || path.contains("frozen")
                || path.contains("ice")
                || path.contains("grove")
                || path.contains("slopes")
                || path.contains("jagged_peaks")) {
            return true;
        }
        return biomeHolder.value().coldEnoughToSnow(pos);
    }

    /**
     * Configures powder-snow pathfinding malus cleanly based on current footwear capability.
     */
    public static void configurePowderSnowPathing(Mob mob) {
        if (mob == null) {
            return;
        }
        float malus = PowderSnowBlock.canEntityWalkOnPowderSnow(mob) ? 0.0F : UNBOOTED_POWDER_SNOW_MALUS;
        mob.setPathfindingMalus(PathType.DANGER_POWDER_SNOW, malus);
    }

    /**
     * Called when a Warfront mob joins a server level (initial spawn or chunk reload).
     * Grants leather boots once to snowy-biome upgraded/elite units and restores runtime pathfinding malus.
     */
    public static void onMobJoin(Mob mob, ServerLevel level) {
        if (mob == null || level == null || !isManagedMob(mob)) {
            return;
        }
        CompoundTag data = mob.getPersistentData();
        if (!data.getBoolean(CHECKED_KEY)) {
            data.putBoolean(CHECKED_KEY, true);
            if (isWinterBootEligible(mob)
                    && mob.getItemBySlot(EquipmentSlot.FEET).isEmpty()
                    && isSnowyBiome(mob, level)) {
                mob.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.LEATHER_BOOTS));
                mob.setDropChance(EquipmentSlot.FEET, 0.0F);
            }
        }
        configurePowderSnowPathing(mob);
    }

    /**
     * Server entity tick hook for active climb-out reflex when an unbooted Warfront mob is trapped inside powder snow.
     */
    public static void onEntityTick(EntityTickEvent.Post event) {
        if (!(event.getEntity() instanceof Mob mob) || mob.level().isClientSide()) {
            return;
        }
        if (!mob.isInPowderSnow || !mob.isAlive()) {
            return;
        }
        if (!isManagedMob(mob) || PowderSnowBlock.canEntityWalkOnPowderSnow(mob)) {
            return;
        }

        int phase = mob.tickCount + mob.getId();
        boolean isClamberTick = (phase % 20 == 0);
        boolean isSteerTick = (phase % 6 == 0);
        if (!isClamberTick && !isSteerTick) {
            return;
        }

        BlockPos escapePos = findNearestFirmFoothold(mob, mob.level());
        if (escapePos != null) {
            mob.getMoveControl().setWantedPosition(escapePos.getX() + 0.5D, escapePos.getY(), escapePos.getZ() + 0.5D, 1.0D);
        }

        if (isClamberTick) {
            double ux = 0.0D;
            double uz = 0.0D;
            if (escapePos != null) {
                double dx = (escapePos.getX() + 0.5D) - mob.getX();
                double dz = (escapePos.getZ() + 0.5D) - mob.getZ();
                double horizDist = Math.hypot(dx, dz);
                if (horizDist > 0.1D) {
                    ux = dx / horizDist;
                    uz = dz / horizDist;
                }
            } else {
                Vec3 look = mob.getLookAngle();
                double horizLen = Math.hypot(look.x, look.z);
                if (horizLen > 0.1D) {
                    ux = look.x / horizLen;
                    uz = look.z / horizLen;
                }
            }
            // Clear vanilla JumpControl/ground state so jumpFromGround() does not clamp vy back down to 0.42F
            mob.setJumping(false);
            mob.setOnGround(false);
            // 0.76 * 1.5 = +1.14 blocks in tick 1 before Entity.move() zeroes deltaMovement, clearing 1-block pit lips
            mob.setDeltaMovement(ux * CLAMBER_HORIZ_IMPULSE, CLAMBER_UP_IMPULSE, uz * CLAMBER_HORIZ_IMPULSE);
            mob.hasImpulse = true;
        }
    }

    @Nullable
    private static BlockPos findNearestFirmFoothold(Mob mob, Level level) {
        BlockPos origin = mob.blockPosition();
        BlockPos.MutableBlockPos groundPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos feetPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos headPos = new BlockPos.MutableBlockPos();

        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                for (int dy = 2; dy >= -1; dy--) {
                    int px = origin.getX() + dx;
                    int py = origin.getY() + dy;
                    int pz = origin.getZ() + dz;

                    groundPos.set(px, py - 1, pz);
                    BlockState groundState = level.getBlockState(groundPos);
                    if (groundState.isAir()
                            || groundState.is(Blocks.POWDER_SNOW)
                            || !groundState.getFluidState().isEmpty()
                            || !groundState.blocksMotion()) {
                        continue;
                    }

                    feetPos.set(px, py, pz);
                    BlockState feetState = level.getBlockState(feetPos);
                    if (feetState.is(Blocks.POWDER_SNOW)
                            || !feetState.getFluidState().isEmpty()
                            || feetState.blocksMotion()) {
                        continue;
                    }

                    headPos.set(px, py + 1, pz);
                    BlockState headState = level.getBlockState(headPos);
                    if (headState.is(Blocks.POWDER_SNOW)
                            || !headState.getFluidState().isEmpty()
                            || headState.blocksMotion()) {
                        continue;
                    }

                    double dSq = mob.distanceToSqr(px + 0.5D, py, pz + 0.5D);
                    if (dSq < bestDistSq) {
                        bestDistSq = dSq;
                        best = new BlockPos(px, py, pz);
                    }
                    break;
                }
            }
        }
        return best;
    }
}
