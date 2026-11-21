package com.warfront.ai.goal;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Shared ground-target sanitization, water/cave bank escape, and progressive multi-radius
 * flanking utilities for {@link SubregionPatrolGoal} and {@link HQGroundPatrolGoal}.
 */
public final class PatrolNavigationHelper {

    public static final double PATROL_FOLLOW_RANGE = 64.0D;
    public static final double LOOKAHEAD_STEP_BLOCKS = 40.0D;
    public static final double LOOKAHEAD_DIRECT_DIST = 44.0D;
    public static final long STUCK_REACH_GRACE_TICKS = 400L; // 20s post-ETA grace
    public static final long MIN_EXPECTED_MARCH_TICKS = 100L; // 5s minimum expected leg duration
    public static final double PREDICTED_MARCH_SPEED_BPS = 2.5D;
    public static final double DESPAWN_PLAYER_CLEAR_RADIUS_SQ = 24.0D * 24.0D;

    private static final int[] FLANK_ANGLES_DEG = {45, 75, 105, 135};

    private PatrolNavigationHelper() {
    }

    public static boolean isFoliageOrWood(@Nullable BlockState state) {
        return state != null && (state.is(BlockTags.LOGS)
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.WART_BLOCKS));
    }

    /**
     * Raises A* search range on patrol mobs so 40-block pathing can detour naturally around
     * 15+ block wide spruce groves and cave waterways.
     */
    public static void ensurePatrolFollowRange(@Nullable Mob mob) {
        if (mob == null) return;
        AttributeInstance attr = mob.getAttribute(Attributes.FOLLOW_RANGE);
        if (attr != null && attr.getBaseValue() < PATROL_FOLLOW_RANGE) {
            attr.setBaseValue(PATROL_FOLLOW_RANGE);
        }
    }

    /**
     * Checks that a column is not buried beneath a stone cave roof or building overhang
     * (tree canopies/leaves overhead remain allowed on forest floors).
     */
    public static boolean hasNonFoliageRoofOverhead(ServerLevel level, int x, int feetY, int z) {
        BlockPos feet = new BlockPos(x, feetY, z);
        if (level.canSeeSky(feet)) {
            return false;
        }
        int maxY = Math.min(level.getMaxBuildHeight() - 1, feetY + 12);
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos(x, feetY + 2, z);
        for (int y = feetY + 2; y <= maxY; y++) {
            mpos.setY(y);
            BlockState state = level.getBlockState(mpos);
            if (state.blocksMotion() && !isFoliageOrWood(state)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Validates dry solid non-log/non-leaf footing with 2-block air headroom and no subterranean roof.
     */
    public static boolean isValidWalkableStandPos(ServerLevel level, int x, int y, int z, boolean rejectRoofs) {
        if (y <= level.getMinBuildHeight() + 1 || y >= level.getMaxBuildHeight() - 2) {
            return false;
        }
        BlockPos floorPos = new BlockPos(x, y - 1, z);
        if (!level.hasChunkAt(floorPos)) {
            return false;
        }

        BlockState floor = level.getBlockState(floorPos);
        if (floor.isAir() || floor.liquid() || floor.is(Blocks.POWDER_SNOW)
                || !floor.blocksMotion() || isFoliageOrWood(floor)
                || !level.getFluidState(floorPos).isEmpty()) {
            return false;
        }

        BlockPos feetPos = new BlockPos(x, y, z);
        BlockState feet = level.getBlockState(feetPos);
        if (feet.blocksMotion() || feet.liquid() || feet.is(Blocks.POWDER_SNOW)
                || !level.getFluidState(feetPos).isEmpty()) {
            return false;
        }

        BlockPos headPos = new BlockPos(x, y + 1, z);
        BlockState head = level.getBlockState(headPos);
        if (head.blocksMotion() || head.liquid() || head.is(Blocks.POWDER_SNOW)
                || !level.getFluidState(headPos).isEmpty()) {
            return false;
        }

        return !rejectRoofs || !hasNonFoliageRoofOverhead(level, x, y, z);
    }

    /**
     * Resolves the real walkable dry ground Y near {@code referenceY} at {@code (x, z)}, descending past
     * tree canopies, logs, and overhangs rather than returning tree-top or roof heights.
     *
     * @return standing air Y coordinate, or {@code Integer.MIN_VALUE} if no valid footing exists here.
     */
    public static int findValidStandY(ServerLevel level, int x, int z, int referenceY, boolean rejectRoofs) {
        if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
            return Integer.MIN_VALUE;
        }

        int surface = Math.max(
                level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z),
                level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z)
        );
        int topY = Math.min(level.getMaxBuildHeight() - 2, Math.max(surface + 1, referenceY + 10));
        int minY = Math.max(level.getMinBuildHeight() + 2, referenceY - 12);

        int bestY = Integer.MIN_VALUE;
        int bestDelta = Integer.MAX_VALUE;
        for (int y = topY; y >= minY; y--) {
            if (isValidWalkableStandPos(level, x, y, z, rejectRoofs)) {
                int delta = Math.abs(y - referenceY);
                if (delta < bestDelta) {
                    bestDelta = delta;
                    bestY = y;
                    if (delta == 0) {
                        break;
                    }
                }
            }
        }
        return bestY;
    }

    /**
     * Checks if horizontal {@code (x, z)} sits inside an XZ exclusion box (such as the HQ wall shell).
     */
    public static boolean isInsideXZBox(@Nullable AABB box, int x, int z) {
        return box != null
                && x >= box.minX && x <= box.maxX
                && z >= box.minZ && z <= box.maxZ;
    }

    /**
     * Snaps a raw destination {@code (rawX, rawZ)} onto the closest unobstructed dry ground block outside
     * {@code excludedXZBox} within {@code searchRadius}, preventing targets inside trees, walls, or streams.
     */
    @Nullable
    public static BlockPos resolveSafeWalkTarget(
            ServerLevel level,
            int rawX, int rawZ,
            int referenceY,
            int searchRadius,
            @Nullable AABB excludedXZBox
    ) {
        if (!isInsideXZBox(excludedXZBox, rawX, rawZ)) {
            int centerY = findValidStandY(level, rawX, rawZ, referenceY, true);
            if (centerY != Integer.MIN_VALUE && Math.abs(centerY - referenceY) <= 10) {
                return new BlockPos(rawX, centerY, rawZ);
            }
        }

        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;

        for (int r = 1; r <= searchRadius; r++) {
            for (int ox = -r; ox <= r; ox++) {
                for (int oz = -r; oz <= r; oz++) {
                    if (Math.max(Math.abs(ox), Math.abs(oz)) != r) {
                        continue;
                    }
                    int cx = rawX + ox;
                    int cz = rawZ + oz;
                    if (isInsideXZBox(excludedXZBox, cx, cz)) {
                        continue;
                    }
                    int cy = findValidStandY(level, cx, cz, referenceY, true);
                    if (cy == Integer.MIN_VALUE) {
                        continue;
                    }
                    double cost = (ox * ox + oz * oz) + 4.0D * Math.abs(cy - referenceY);
                    if (cost < bestCost) {
                        bestCost = cost;
                        best = new BlockPos(cx, cy, cz);
                    }
                }
            }
            if (best != null && bestCost <= (r * r + 8.0D)) {
                return best;
            }
        }

        return best;
    }

    /**
     * Finds the nearest dry solid bank at or above the mob's current water/channel elevation.
     */
    @Nullable
    public static BlockPos findBankEscapeTarget(Mob mob, int maxRadius, @Nullable AABB excludedXZBox) {
        if (!(mob.level() instanceof ServerLevel level)) {
            return null;
        }
        int mx = mob.getBlockX();
        int my = mob.getBlockY();
        int mz = mob.getBlockZ();

        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int r = 1; r <= maxRadius; r++) {
            for (int ox = -r; ox <= r; ox++) {
                for (int oz = -r; oz <= r; oz++) {
                    if (Math.max(Math.abs(ox), Math.abs(oz)) != r) {
                        continue;
                    }
                    int cx = mx + ox;
                    int cz = mz + oz;
                    if (isInsideXZBox(excludedXZBox, cx, cz)) {
                        continue;
                    }
                    int cy = findValidStandY(level, cx, cz, my, true);
                    if (cy != Integer.MIN_VALUE && cy >= my && cy <= my + 4) {
                        double d2 = ox * ox + oz * oz;
                        if (d2 < bestDistSq) {
                            bestDistSq = d2;
                            best = new BlockPos(cx, cy, cz);
                        }
                    }
                }
            }
            if (best != null) {
                return best;
            }
        }
        return null;
    }

    /**
     * Sweeps alternating lateral flanking vectors at {@code radius} (e.g. 8, 16, 24 blocks) to route
     * around wide spruce tree walls, rocky cliffs, and cave waterways blocking the direct chord.
     */
    @Nullable
    public static BlockPos findEscalatingFlankTarget(
            Mob mob,
            BlockPos goalPos,
            int radius,
            int sideSign,
            @Nullable AABB excludedXZBox
    ) {
        if (!(mob.level() instanceof ServerLevel level)) {
            return null;
        }

        double dx = goalPos.getX() + 0.5D - mob.getX();
        double dz = goalPos.getZ() + 0.5D - mob.getZ();
        double len = Math.hypot(dx, dz);
        double ux = (len > 1.0E-4D) ? (dx / len) : 1.0D;
        double uz = (len > 1.0E-4D) ? (dz / len) : 0.0D;
        int refY = mob.getBlockY();

        int firstSign = (sideSign >= 0) ? 1 : -1;
        for (int angleDeg : FLANK_ANGLES_DEG) {
            for (int sign : new int[]{firstSign, -firstSign}) {
                double rad = Math.toRadians(angleDeg * sign);
                double cos = Math.cos(rad);
                double sin = Math.sin(rad);
                double fx = ux * cos - uz * sin;
                double fz = ux * sin + uz * cos;

                int probeX = (int) Math.round(mob.getX() + fx * radius);
                int probeZ = (int) Math.round(mob.getZ() + fz * radius);
                BlockPos resolved = resolveSafeWalkTarget(level, probeX, probeZ, refY, 3, excludedXZBox);
                if (resolved != null && mob.distanceToSqr(resolved.getX() + 0.5D, resolved.getY(), resolved.getZ() + 0.5D) >= 9.0D) {
                    return resolved;
                }
            }
        }
        return null;
    }

    public static long computeExpectedMarchTicks(@Nullable BlockPos from, @Nullable BlockPos to) {
        if (from == null || to == null) {
            return MIN_EXPECTED_MARCH_TICKS;
        }
        double dist = Math.sqrt(from.distSqr(to));
        long expected = (long) Math.ceil((dist / PREDICTED_MARCH_SPEED_BPS) * 20.0D);
        return Math.max(MIN_EXPECTED_MARCH_TICKS, expected);
    }

    public static boolean isAnyMemberAggroedOrInCombat(Iterable<Mob> livingMobs) {
        for (Mob mob : livingMobs) {
            if (mob == null || !mob.isAlive()) continue;
            if (mob.getTarget() != null && mob.getTarget().isAlive()) {
                return true;
            }
            if ((mob.getLastHurtByMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtByMobTimestamp()) <= 60)
                    || (mob.getLastHurtMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtMobTimestamp()) <= 60)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasPlayerNearAnyMember(ServerLevel level, Iterable<Mob> livingMobs) {
        List<ServerPlayer> players = level.players();
        if (players.isEmpty()) {
            return false;
        }
        for (Mob mob : livingMobs) {
            if (mob == null || !mob.isAlive()) continue;
            for (ServerPlayer player : players) {
                if (!player.isSpectator() && mob.distanceToSqr(player) <= DESPAWN_PLAYER_CLEAR_RADIUS_SQ) {
                    return true;
                }
            }
        }
        return false;
    }
}
