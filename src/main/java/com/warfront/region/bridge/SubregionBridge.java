package com.warfront.region.bridge;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Represents a procedurally placed military arch bridge spanning a river
 * across the center of a subregion.
 */
public record SubregionBridge(
        long subKey,
        int regionX,
        int regionZ,
        int subX,
        int subZ,
        Direction.Axis axis,
        BlockPos bankA,
        BlockPos centerAnchor,
        BlockPos bankB,
        int spanLength,
        int width
) {

    /**
     * Checks whether two horizontal points are on opposite sides of the river
     * divided by the bridge's central axis.
     */
    public boolean isOppositeSides(double x1, double z1, double x2, double z2) {
        if (axis == Direction.Axis.X) {
            // Bridge spans along X (West <-> East), river runs North <-> South (along Z).
            // Bisector is at centerAnchor.getX().
            boolean side1 = x1 < centerAnchor.getX();
            boolean side2 = x2 < centerAnchor.getX();
            return side1 != side2;
        } else {
            // Bridge spans along Z (North <-> South), river runs West <-> East (along X).
            // Bisector is at centerAnchor.getZ().
            boolean side1 = z1 < centerAnchor.getZ();
            boolean side2 = z2 < centerAnchor.getZ();
            return side1 != side2;
        }
    }

    /**
     * Returns the bridge approach entry waypoint on the same bank as the given position.
     */
    public BlockPos getApproachPos(double x, double z) {
        if (axis == Direction.Axis.X) {
            return (x < centerAnchor.getX()) ? bankA : bankB;
        } else {
            return (z < centerAnchor.getZ()) ? bankA : bankB;
        }
    }

    /**
     * Returns the bridge exit approach waypoint on the opposite bank from the given position.
     */
    public BlockPos getExitPos(double x, double z) {
        if (axis == Direction.Axis.X) {
            return (x < centerAnchor.getX()) ? bankB : bankA;
        } else {
            return (z < centerAnchor.getZ()) ? bankB : bankA;
        }
    }

    /**
     * Checks whether the given position is within the physical roadway footprint of the bridge.
     */
    public boolean isOnBridgeDeck(double x, double z) {
        double halfWidth = (width / 2.0D) + 1.0D;
        if (axis == Direction.Axis.X) {
            double minX = Math.min(bankA.getX(), bankB.getX()) - 1.0D;
            double maxX = Math.max(bankA.getX(), bankB.getX()) + 1.0D;
            double minZ = centerAnchor.getZ() - halfWidth;
            double maxZ = centerAnchor.getZ() + halfWidth;
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        } else {
            double minZ = Math.min(bankA.getZ(), bankB.getZ()) - 1.0D;
            double maxZ = Math.max(bankA.getZ(), bankB.getZ()) + 1.0D;
            double minX = centerAnchor.getX() - halfWidth;
            double maxX = centerAnchor.getX() + halfWidth;
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    /**
     * Calculates the expected deck surface elevation Y at the given horizontal coordinates.
     */
    public double getExpectedDeckY(double x, double z) {
        if (axis == Direction.Axis.X) {
            int minX = Math.min(bankA.getX(), bankB.getX());
            int maxX = Math.max(bankA.getX(), bankB.getX());
            int midX = centerAnchor.getX();
            int yStart = (bankA.getX() <= bankB.getX()) ? bankA.getY() : bankB.getY();
            int yEnd = (bankA.getX() <= bankB.getX()) ? bankB.getY() : bankA.getY();
            int yMid = centerAnchor.getY();
            if (x <= midX) {
                double span = Math.max(1.0, midX - minX);
                double t = Math.clamp((x - minX) / span, 0.0, 1.0);
                return yStart + t * (yMid - yStart);
            } else {
                double span = Math.max(1.0, maxX - midX);
                double t = Math.clamp((x - midX) / span, 0.0, 1.0);
                return yMid + t * (yEnd - yMid);
            }
        } else {
            int minZ = Math.min(bankA.getZ(), bankB.getZ());
            int maxZ = Math.max(bankA.getZ(), bankB.getZ());
            int midZ = centerAnchor.getZ();
            int yStart = (bankA.getZ() <= bankB.getZ()) ? bankA.getY() : bankB.getY();
            int yEnd = (bankA.getZ() <= bankB.getZ()) ? bankB.getY() : bankA.getY();
            int yMid = centerAnchor.getY();
            if (z <= midZ) {
                double span = Math.max(1.0, midZ - minZ);
                double t = Math.clamp((z - minZ) / span, 0.0, 1.0);
                return yStart + t * (yMid - yStart);
            } else {
                double span = Math.max(1.0, maxZ - midZ);
                double t = Math.clamp((z - midZ) / span, 0.0, 1.0);
                return yMid + t * (yEnd - yMid);
            }
        }
    }

    /**
     * Elevation-aware check: returns true if the entity is within horizontal bounds
     * AND standing on or just above the bridge deck floor (within 1.5 below to 2.5 above).
     */
    public boolean isOnBridgeDeck(double x, double y, double z) {
        if (!isOnBridgeDeck(x, z)) {
            return false;
        }
        double expectedY = getExpectedDeckY(x, z);
        return y >= expectedY - 1.5D && y <= expectedY + 2.5D;
    }

    /**
     * Checks if an entity is horizontally under the bridge footprint, but vertically
     * below the bridge deck (e.g. trapped in water or under the arch).
     */
    public boolean isUnderBridge(double x, double y, double z) {
        if (!isOnBridgeDeck(x, z)) {
            return false;
        }
        double expectedY = getExpectedDeckY(x, z);
        return y < expectedY - 1.5D;
    }

    /**
     * Returns an inland apron funnel waypoint positioned distance blocks inland along the road centerline
     * on the same bank as the given position.
     */
    public BlockPos getInlandApronPos(double x, double z, int distance) {
        BlockPos approach = getApproachPos(x, z);
        return getInlandApronForBank(approach, distance);
    }

    public BlockPos getInlandApronPos(double x, double z) {
        return getInlandApronPos(x, z, 2);
    }

    /**
     * Returns an inland exit apron waypoint positioned distance blocks inland along the road centerline
     * on the destination bank.
     */
    public BlockPos getInlandExitApronPos(double x, double z, int distance) {
        BlockPos exit = getExitPos(x, z);
        return getInlandApronForBank(exit, distance);
    }

    public BlockPos getInlandExitApronPos(double x, double z) {
        return getInlandExitApronPos(x, z, 2);
    }

    public BlockPos getInlandApronForBank(BlockPos bankPos, int distance) {
        if (axis == Direction.Axis.X) {
            int dir = (bankPos.getX() < centerAnchor.getX()) ? -1 : 1;
            return new BlockPos(bankPos.getX() + dir * distance, bankPos.getY(), centerAnchor.getZ());
        } else {
            int dir = (bankPos.getZ() < centerAnchor.getZ()) ? -1 : 1;
            return new BlockPos(centerAnchor.getX(), bankPos.getY(), bankPos.getZ() + dir * distance);
        }
    }

    /**
     * Computes an autonomous channel escape waypoint for mobs stuck under the bridge arch in water.
     * Moves along the river channel perpendicular to the bridge axis (4 blocks clear of the bridge width)
     * toward the nearest dry river bank.
     */
    public BlockPos getChannelEscapePos(double mobX, double mobY, double mobZ) {
        if (axis == Direction.Axis.X) {
            // River channel flows North <-> South (along Z). Clear bridge width (halfWidth = 3.5 -> 4.5 blocks).
            int escapeZ = (mobZ >= centerAnchor.getZ()) ? centerAnchor.getZ() + 5 : centerAnchor.getZ() - 5;
            // Target nearest dry river bank
            int targetX = (mobX < centerAnchor.getX()) ? bankA.getX() - 2 : bankB.getX() + 2;
            return new BlockPos(targetX, (int) Math.round(mobY), escapeZ);
        } else {
            // River channel flows West <-> East (along X). Clear bridge width.
            int escapeX = (mobX >= centerAnchor.getX()) ? centerAnchor.getX() + 5 : centerAnchor.getX() - 5;
            int targetZ = (mobZ < centerAnchor.getZ()) ? bankA.getZ() - 2 : bankB.getZ() + 2;
            return new BlockPos(escapeX, (int) Math.round(mobY), targetZ);
        }
    }

    /**
     * Checks if the given position is on the same side of the center anchor as the specified approach.
     */
    public boolean isSameSideAsApproach(double x, double z, BlockPos approach) {
        if (axis == Direction.Axis.X) {
            boolean ptSide = x < centerAnchor.getX();
            boolean appSide = approach.getX() < centerAnchor.getX();
            return ptSide == appSide;
        } else {
            boolean ptSide = z < centerAnchor.getZ();
            boolean appSide = approach.getZ() < centerAnchor.getZ();
            return ptSide == appSide;
        }
    }

    /**
     * Checks if the bridge deck is structurally intact and passable.
     * Delegates to the comprehensive 3D pathfindable check across the entire bridge span.
     */
    public boolean isIntact(ServerLevel level) {
        return isPathfindable(level);
    }

    /**
     * Evaluates whether an entity can reliably pathfind across the bridge from bank to bank.
     * Performs a 3D breadth-first traversal across the bridge deck corridor, ensuring:
     * - Every step has solid floor support (no un-steppable holes, trenches, or death traps).
     * - Every step has clear 2-block headroom (no blockades, fences, or walls blocking passage).
     * - Adjacent elevation steps are traversable by standard biped mobs (step up <= 1, step down <= 2).
     *
     * Returns true only if a continuous, traversable route exists connecting Bank A to Bank B.
     */
    public boolean isPathfindable(ServerLevel level) {
        if (axis == Direction.Axis.X) {
            return isPathfindableAlongX(level);
        } else {
            return isPathfindableAlongZ(level);
        }
    }

    private boolean isPathfindableAlongX(ServerLevel level) {
        int minX = Math.min(bankA.getX(), bankB.getX());
        int maxX = Math.max(bankA.getX(), bankB.getX());
        int centerZ = centerAnchor.getZ();

        java.util.Queue<BlockPos> queue = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> visited = new java.util.HashSet<>();

        for (int w = -1; w <= 1; w++) {
            int z = centerZ + w;
            int expectedY = (int) Math.round(getExpectedDeckY(minX, z));
            for (int dy = -1; dy <= 2; dy++) {
                BlockPos pos = new BlockPos(minX, expectedY + dy, z);
                if (isWalkableNode(level, pos)) {
                    queue.add(pos);
                    visited.add(pos);
                }
            }
        }

        if (queue.isEmpty()) {
            return false;
        }

        while (!queue.isEmpty()) {
            BlockPos current = queue.poll();
            if (current.getX() >= maxX) {
                return true;
            }

            int[][] deltas = new int[][] {
                    { 1, 0 },  // Forward
                    { 0, 1 },  // Lateral right
                    { 0, -1 }, // Lateral left
                    { -1, 0 }  // Backtrack
            };

            for (int[] d : deltas) {
                int nx = current.getX() + d[0];
                int nz = current.getZ() + d[1];

                if (nx < minX || nx > maxX || nz < centerZ - 1 || nz > centerZ + 1) {
                    continue;
                }

                for (int dy = 1; dy >= -2; dy--) {
                    BlockPos nextPos = new BlockPos(nx, current.getY() + dy, nz);
                    if (!visited.contains(nextPos) && isWalkableNode(level, nextPos)) {
                        visited.add(nextPos);
                        queue.add(nextPos);
                        break;
                    }
                }
            }
        }

        return false;
    }

    private boolean isPathfindableAlongZ(ServerLevel level) {
        int minZ = Math.min(bankA.getZ(), bankB.getZ());
        int maxZ = Math.max(bankA.getZ(), bankB.getZ());
        int centerX = centerAnchor.getX();

        java.util.Queue<BlockPos> queue = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> visited = new java.util.HashSet<>();

        for (int w = -1; w <= 1; w++) {
            int x = centerX + w;
            int expectedY = (int) Math.round(getExpectedDeckY(x, minZ));
            for (int dy = -1; dy <= 2; dy++) {
                BlockPos pos = new BlockPos(x, expectedY + dy, minZ);
                if (isWalkableNode(level, pos)) {
                    queue.add(pos);
                    visited.add(pos);
                }
            }
        }

        if (queue.isEmpty()) {
            return false;
        }

        while (!queue.isEmpty()) {
            BlockPos current = queue.poll();
            if (current.getZ() >= maxZ) {
                return true;
            }

            int[][] deltas = new int[][] {
                    { 0, 1 },  // Forward
                    { 1, 0 },  // Lateral
                    { -1, 0 }, // Lateral
                    { 0, -1 }  // Backtrack
            };

            for (int[] d : deltas) {
                int nx = current.getX() + d[0];
                int nz = current.getZ() + d[1];

                if (nz < minZ || nz > maxZ || nx < centerX - 1 || nx > centerX + 1) {
                    continue;
                }

                for (int dy = 1; dy >= -2; dy--) {
                    BlockPos nextPos = new BlockPos(nx, current.getY() + dy, nz);
                    if (!visited.contains(nextPos) && isWalkableNode(level, nextPos)) {
                        visited.add(nextPos);
                        queue.add(nextPos);
                        break;
                    }
                }
            }
        }

        return false;
    }

    private boolean isWalkableNode(ServerLevel level, BlockPos footPos) {
        BlockPos floorPos = footPos.below();
        BlockState floorState = level.getBlockState(floorPos);
        net.minecraft.world.level.material.FluidState floorFluid = level.getFluidState(floorPos);

        if (!floorState.blocksMotion() || !floorFluid.isEmpty()) {
            return false;
        }

        BlockState footState = level.getBlockState(footPos);
        net.minecraft.world.level.material.FluidState footFluid = level.getFluidState(footPos);
        if (footState.blocksMotion() || !footFluid.isEmpty()) {
            return false;
        }

        BlockState headState = level.getBlockState(footPos.above());
        return !headState.blocksMotion();
    }

    public CompoundTag toCompoundTag() {
        CompoundTag tag = new CompoundTag();
        tag.putLong("sub_key", subKey);
        tag.putInt("rx", regionX);
        tag.putInt("rz", regionZ);
        tag.putInt("sx", subX);
        tag.putInt("sz", subZ);
        tag.putString("axis", axis.name());
        tag.put("bank_a", NbtUtils.writeBlockPos(bankA));
        tag.put("anchor", NbtUtils.writeBlockPos(centerAnchor));
        tag.put("bank_b", NbtUtils.writeBlockPos(bankB));
        tag.putInt("span", spanLength);
        tag.putInt("width", width);
        return tag;
    }

    public static SubregionBridge fromCompoundTag(CompoundTag tag) {
        long subKey = tag.getLong("sub_key");
        int rx = tag.getInt("rx");
        int rz = tag.getInt("rz");
        int sx = tag.getInt("sx");
        int sz = tag.getInt("sz");
        Direction.Axis axis = Direction.Axis.valueOf(tag.getString("axis"));
        BlockPos bankA = NbtUtils.readBlockPos(tag, "bank_a").orElse(BlockPos.ZERO);
        BlockPos anchor = NbtUtils.readBlockPos(tag, "anchor").orElse(BlockPos.ZERO);
        BlockPos bankB = NbtUtils.readBlockPos(tag, "bank_b").orElse(BlockPos.ZERO);
        int span = tag.getInt("span");
        int width = tag.getInt("width");
        return new SubregionBridge(subKey, rx, rz, sx, sz, axis, bankA, anchor, bankB, span, width);
    }
}
