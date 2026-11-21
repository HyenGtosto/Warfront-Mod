package com.warfront.spawn;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;

import java.util.UUID;

/**
 * Shared lifecycle, session-token verification, controlled despawn (160m guard),
 * and unload-expiry helpers across {@link SubregionPatrolManager}, {@link RegionScoutManager},
 * {@link AttackRoamerManager}, and {@link com.warfront.region.base.hq.HQSquadPatrolManager}.
 */
public final class ManagedSquadLifecycle {

    /** Horizontal radius within which vanilla despawn is denied for Warfront-managed patrol/scout/roaming mobs. */
    public static final double CONTROLLED_DESPAWN_RADIUS_BLOCKS = 160.0D;
    public static final double CONTROLLED_DESPAWN_RADIUS_SQ = CONTROLLED_DESPAWN_RADIUS_BLOCKS * CONTROLLED_DESPAWN_RADIUS_BLOCKS;

    /** Continuous unloaded duration before an entire squad/scout is retired (30 seconds = 600 ticks). */
    public static final long UNLOADED_EXPIRY_TICKS = 30L * 20L;

    public static final double BORDER_SOFT_LEASH_BLOCKS = 32.0D;
    public static final double BORDER_HARD_LEASH_BLOCKS = 48.0D;
    public static final double HOMING_BORDER_SOFT_LEASH_BLOCKS = 48.0D;
    public static final double HOMING_BORDER_HARD_LEASH_BLOCKS = 64.0D;
    public static final long LEASH_NO_COMBAT_DISENGAGE_TICKS = 3L * 20L;
    public static final long LEASH_RETURN_COOLDOWN_TICKS = 10L * 20L;

    private ManagedSquadLifecycle() {
    }

    /**
     * Checks horizontal distance from an axis-aligned box perimeter [minX..maxX, minZ..maxZ].
     */
    public static boolean isWithinBoxLeash(double x, double z, double minX, double maxX, double minZ, double maxZ, double maxBorderDist) {
        double dx = Math.max(0.0D, Math.max(minX - x, x - maxX));
        double dz = Math.max(0.0D, Math.max(minZ - z, z - maxZ));
        return (dx * dx + dz * dz) <= (maxBorderDist * maxBorderDist);
    }

    /**
     * Applies NeoForge 21.1.x controlled despawn semantics:
     * denies vanilla despawning inside 160 horizontal blocks (and optionally for custom-named mobs),
     * while never suppressing Peaceful mode and never setting Result.ALLOW.
     */
    public static void denyDespawnWithinRadius(MobDespawnEvent event, ServerLevel level, Mob mob, boolean preserveNamed) {
        if (level.getDifficulty() == Difficulty.PEACEFUL) {
            return;
        }
        if (preserveNamed && mob.hasCustomName()) {
            event.setResult(MobDespawnEvent.Result.DENY);
            return;
        }
        for (ServerPlayer player : level.players()) {
            double dx = mob.getX() - player.getX();
            double dz = mob.getZ() - player.getZ();
            if ((dx * dx + dz * dz) <= CONTROLLED_DESPAWN_RADIUS_SQ) {
                event.setResult(MobDespawnEvent.Result.DENY);
                return;
            }
        }
    }

    /**
     * Returns true when a rejoining managed entity belongs to the active session, is alive, and is not Peaceful.
     */
    public static boolean isSessionMobEligible(Mob mob, ServerLevel level, UUID expectedSessionId) {
        if (level.getDifficulty() == Difficulty.PEACEFUL || mob == null || !mob.isAlive()) {
            return false;
        }
        CompoundTag data = mob.getPersistentData();
        return data.hasUUID("warfrontSession") && expectedSessionId.equals(data.getUUID("warfrontSession"));
    }

    /**
     * Strips vanilla random stroll goals so managed squad formation/route goals own movement.
     */
    public static void stripRandomStrollGoals(Mob mob) {
        mob.goalSelector.getAvailableGoals().removeIf(g ->
                g.getGoal() instanceof WaterAvoidingRandomStrollGoal
                        || g.getGoal() instanceof RandomStrollGoal);
    }

    public static boolean shouldDestroyRemoval(Mob mob) {
        Entity.RemovalReason reason = mob.getRemovalReason();
        return reason != null && reason.shouldDestroy();
    }

    public static boolean isUnloadExpired(long unloadedSinceGameTime, long gameTime) {
        return unloadedSinceGameTime >= 0L && (gameTime - unloadedSinceGameTime) >= UNLOADED_EXPIRY_TICKS;
    }
}
