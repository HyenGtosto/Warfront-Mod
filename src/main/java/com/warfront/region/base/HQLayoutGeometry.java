package com.warfront.region.base;

import com.warfront.Warfront;
import com.warfront.mission.MissionProfile;
import com.warfront.mission.MissionType;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Stateless spatial layout, rotation, facility slot geometry, engagement bounding-box,
 * and gate coordinate definitions for the modular Pillager Headquarters.
 */
public final class HQLayoutGeometry {

    public static final int SIZE_X = 93;
    public static final int SIZE_Z = 93;
    public static final int HEIGHT = 26;
    public static final int MAX_FOUNDATION_DEPTH = 36;

    public static final ResourceLocation TEMPLATE_SHELL = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "base/headquarters/pillager_hq_shell");
    public static final ResourceLocation TEMPLATE_KEEP = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "base/headquarters/pillager_hq_commander_keep");
    public static final ResourceLocation TEMPLATE_INTEL = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "base/headquarters/pillager_hq_intel_bunker");
    public static final ResourceLocation TEMPLATE_SUPPLY = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "base/headquarters/pillager_hq_supply_depot");

    public static final Direction SHELL_INITIAL_FACING = Direction.SOUTH;
    public static final Direction KEEP_INITIAL_FACING = Direction.SOUTH;
    public static final Direction INTEL_INITIAL_FACING = Direction.SOUTH;
    public static final Direction SUPPLY_INITIAL_FACING = Direction.SOUTH;
    public static final Vec3i KEEP_SIZE = new Vec3i(36, 18, 38);

    private HQLayoutGeometry() {
    }

    public static ResourceLocation getTemplateForMission(MissionType type) {
        if (type == null) return TEMPLATE_KEEP;
        return switch (type) {
            case BASE_KILL_COMMANDER -> TEMPLATE_KEEP;
            case BASE_DESTROY_INTEL -> TEMPLATE_INTEL;
            case BASE_DESTROY_SUPPLIES -> TEMPLATE_SUPPLY;
            default -> TEMPLATE_KEEP;
        };
    }

    public static Direction getInitialFacingForMission(MissionType type) {
        if (type == null) return KEEP_INITIAL_FACING;
        return switch (type) {
            case BASE_KILL_COMMANDER -> KEEP_INITIAL_FACING;
            case BASE_DESTROY_INTEL -> INTEL_INITIAL_FACING;
            case BASE_DESTROY_SUPPLIES -> SUPPLY_INITIAL_FACING;
            default -> KEEP_INITIAL_FACING;
        };
    }

    /**
     * Computes the clockwise {@link Rotation} required to rotate a structure from {@code initialFacing}
     * so that its entrance points toward {@code targetFacing}.
     */
    public static Rotation getRotationBetween(Direction initialFacing, Direction targetFacing) {
        int initIdx = initialFacing.get2DDataValue();
        int targIdx = targetFacing.get2DDataValue();
        int stepsClockwise = Math.floorMod(targIdx - initIdx, 4);
        return switch (stepsClockwise) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    /**
     * Closed-form origin offset transformation ensuring a template of unrotated dimensions {@code size}
     * rotated by {@code rotation} around relative pivot (0,0,0) lands with its bounding box minimum
     * corner exactly at {@code targetBoxMinCorner}.
     */
    public static BlockPos getRotatedOrigin(BlockPos targetBoxMinCorner, Vec3i size, Rotation rotation) {
        return switch (rotation) {
            case NONE -> targetBoxMinCorner;
            case CLOCKWISE_90 -> targetBoxMinCorner.offset(size.getZ() - 1, 0, 0);
            case CLOCKWISE_180 -> targetBoxMinCorner.offset(size.getX() - 1, 0, size.getZ() - 1);
            case COUNTERCLOCKWISE_90 -> targetBoxMinCorner.offset(0, 0, size.getX() - 1);
        };
    }

    public static boolean isEastWest(BlockPos anchor) {
        int localX = Math.floorMod(anchor.getX(), RegionData.REGION_SIZE_BLOCKS);
        int localZ = Math.floorMod(anchor.getZ(), RegionData.REGION_SIZE_BLOCKS);
        return Math.abs(localX - 64) > Math.abs(localZ - 64);
    }

    public static BlockPos getShellBoxMin(BlockPos anchor) {
        boolean isEastWest = isEastWest(anchor);
        int baseY = anchor.getY();
        if (isEastWest) {
            return new BlockPos(anchor.getX() - 26, baseY, anchor.getZ() - 46);
        } else {
            return new BlockPos(anchor.getX() - 46, baseY, anchor.getZ() - 26);
        }
    }

    public static int getSubABit(BlockPos anchor) {
        int localX = Math.floorMod(anchor.getX(), RegionData.REGION_SIZE_BLOCKS);
        int localZ = Math.floorMod(anchor.getZ(), RegionData.REGION_SIZE_BLOCKS);
        boolean isEastWest = Math.abs(localX - 64) > Math.abs(localZ - 64);
        if (isEastWest) {
            return (localX >= 64) ? 1 : 0;
        } else {
            return (localZ >= 64) ? 2 : 0;
        }
    }

    public static int getSubBBit(BlockPos anchor) {
        int localX = Math.floorMod(anchor.getX(), RegionData.REGION_SIZE_BLOCKS);
        int localZ = Math.floorMod(anchor.getZ(), RegionData.REGION_SIZE_BLOCKS);
        boolean isEastWest = Math.abs(localX - 64) > Math.abs(localZ - 64);
        if (isEastWest) {
            return (localX >= 64) ? 3 : 2;
        } else {
            return (localZ >= 64) ? 3 : 1;
        }
    }

    public static AABB getHQEngagementAABB(BlockPos anchor, double marginBlocks) {
        boolean isEastWest = isEastWest(anchor);
        int halfX = isEastWest ? 26 : 46;
        int halfZ = isEastWest ? 46 : 26;
        double minX = anchor.getX() - halfX - marginBlocks;
        double maxX = anchor.getX() + halfX + marginBlocks;
        double minZ = anchor.getZ() - halfZ - marginBlocks;
        double maxZ = anchor.getZ() + halfZ + marginBlocks;
        double minY = anchor.getY() - 10 - marginBlocks;
        double maxY = anchor.getY() + HEIGHT + 15 + marginBlocks;
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public static BlockPos getSlotBoxMin(BlockPos shellBoxMin, boolean isEastWest, boolean isSlotA, Vec3i templateSize, Rotation slotRot) {
        int worldW = (slotRot == Rotation.CLOCKWISE_90 || slotRot == Rotation.COUNTERCLOCKWISE_90)
                ? templateSize.getZ() : templateSize.getX();
        int worldL = (slotRot == Rotation.CLOCKWISE_90 || slotRot == Rotation.COUNTERCLOCKWISE_90)
                ? templateSize.getX() : templateSize.getZ();

        int padX = Math.max(0, (40 - worldW) / 2);
        int padZ = Math.max(0, (40 - worldL) / 2);

        if (isEastWest) {
            int baseOffsetX = 6 + padX;
            int baseOffsetZ = (isSlotA ? 6 : 47) + padZ;
            return shellBoxMin.offset(baseOffsetX, 0, baseOffsetZ);
        } else {
            int baseOffsetX = (isSlotA ? 6 : 47) + padX;
            int baseOffsetZ = 6 + padZ;
            return shellBoxMin.offset(baseOffsetX, 0, baseOffsetZ);
        }
    }

    @Nullable
    public static Boolean resolveKeepIsSlotA(@Nullable ServerLevel level, @Nullable BlockPos anchor) {
        if (level == null || anchor == null) {
            return null;
        }
        int rx = Math.floorDiv(anchor.getX(), RegionData.REGION_SIZE_BLOCKS);
        int rz = Math.floorDiv(anchor.getZ(), RegionData.REGION_SIZE_BLOCKS);
        MissionProfile.HQWingContract contract = MissionProfile.getHQWingContract(level.getSeed(), rx, rz, anchor);
        int subABit = getSubABit(anchor);
        int subBBit = getSubBBit(anchor);
        if (contract.getTypeForBit(subABit) == MissionType.BASE_KILL_COMMANDER) {
            return Boolean.TRUE;
        }
        if (contract.getTypeForBit(subBBit) == MissionType.BASE_KILL_COMMANDER) {
            return Boolean.FALSE;
        }
        return null;
    }

    public static Direction getFacilityTargetFacing(boolean isEastWest, boolean isSlotA) {
        if (isEastWest) {
            return isSlotA ? Direction.SOUTH : Direction.NORTH;
        } else {
            return isSlotA ? Direction.EAST : Direction.WEST;
        }
    }

    public static Rotation getKeepRotation(BlockPos anchor, boolean isSlotA) {
        boolean isEastWest = isEastWest(anchor);
        return getRotationBetween(KEEP_INITIAL_FACING, getFacilityTargetFacing(isEastWest, isSlotA));
    }

    public static BlockPos getKeepOrigin(BlockPos anchor, boolean isSlotA) {
        boolean isEastWest = isEastWest(anchor);
        BlockPos shellBoxMin = getShellBoxMin(anchor);
        Rotation keepRot = getKeepRotation(anchor, isSlotA);
        BlockPos keepBoxMin = getSlotBoxMin(shellBoxMin, isEastWest, isSlotA, KEEP_SIZE, keepRot);
        return getRotatedOrigin(keepBoxMin, KEEP_SIZE, keepRot);
    }

    public static boolean isLandfillPenetrable(@Nullable BlockState state) {
        if (state == null || state.isAir()) {
            return true;
        }
        if (state.liquid() || state.canBeReplaced()) {
            return true;
        }
        if (state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) {
            return true;
        }
        return state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS);
    }

    public record HQGate(
            BlockPos thresholdCenter,
            Direction outwardDir,
            Direction leftDir,
            Direction rightDir
    ) {}

    public static List<HQGate> getHQGates(BlockPos anchor, int baseY, boolean isEastWest) {
        List<HQGate> gates = new ArrayList<>(2);
        if (isEastWest) {
            gates.add(new HQGate(
                    new BlockPos(anchor.getX(), baseY, anchor.getZ() - 46),
                    Direction.NORTH,
                    Direction.WEST,
                    Direction.EAST
            ));
            gates.add(new HQGate(
                    new BlockPos(anchor.getX(), baseY, anchor.getZ() + 46),
                    Direction.SOUTH,
                    Direction.EAST,
                    Direction.WEST
            ));
        } else {
            gates.add(new HQGate(
                    new BlockPos(anchor.getX() - 46, baseY, anchor.getZ()),
                    Direction.WEST,
                    Direction.SOUTH,
                    Direction.NORTH
            ));
            gates.add(new HQGate(
                    new BlockPos(anchor.getX() + 46, baseY, anchor.getZ()),
                    Direction.EAST,
                    Direction.NORTH,
                    Direction.SOUTH
            ));
        }
        return gates;
    }
}
