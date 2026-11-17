package com.warfront.region.base;

import com.warfront.Warfront;
import com.warfront.mission.MissionProfile;
import com.warfront.mission.MissionType;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Native NBT template generator for the Pillager Headquarters (Medium Base) with dynamic in-code rotation.
 *
 * <p>Architectural layout & rotation mechanics:</p>
 * <ul>
 *   <li>Single canonical NBT per structure: {@code pillager_hq_shell.nbt} (52x93) and three 40x40 facility templates.</li>
 *   <li>Dynamic Rotation Engine: Calculates the exact {@link Rotation} and closed-form origin offset from each
 *       structure's initial authored facing to its target courtyard facing across East-West and North-South layouts.</li>
 *   <li>Dynamic Column Heightmap Excavation: Carves interior mountain rock to open sky prior to placement.</li>
 *   <li>Stepped Cobblestone Foundation: Extends downward to solid ground so structures never float on slopes.</li>
 *   <li>Full {@link #getPristineBlocks} support applying block state rotations for base protection and instant repair.</li>
 * </ul>
 */
public class PillagerHeadquartersGenerator implements BaseBuildingGenerator {

    public static final int SIZE_X = 93;
    public static final int SIZE_Z = 93;
    public static final int HEIGHT = 26;
    private static final int MAX_FOUNDATION_DEPTH = 36;
    private static final int SET_BLOCK_FLAGS = Block.UPDATE_CLIENTS;
    private static final int GATE_APRON_DEPTH = 3;
    private static final int GATE_HALF_WIDTH = 2;
    private static final int GATE_TERRACE_STEPS = 16;
    private static final int WOOD_LEAF_CLEAR_RADIUS = 2;

    // Single canonical NBT template identifiers
    public static final ResourceLocation TEMPLATE_SHELL = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "base/headquarters/pillager_hq_shell");
    public static final ResourceLocation TEMPLATE_KEEP = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "base/headquarters/pillager_hq_commander_keep");
    public static final ResourceLocation TEMPLATE_INTEL = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "base/headquarters/pillager_hq_intel_bunker");
    public static final ResourceLocation TEMPLATE_SUPPLY = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "base/headquarters/pillager_hq_supply_depot");

    // Configurable initial authored facings of the single NBT files (main gate / front entrance direction)
    public static final Direction SHELL_INITIAL_FACING = Direction.SOUTH;
    public static final Direction KEEP_INITIAL_FACING = Direction.SOUTH;
    public static final Direction INTEL_INITIAL_FACING = Direction.SOUTH;
    public static final Direction SUPPLY_INITIAL_FACING = Direction.SOUTH;
    public static final Vec3i KEEP_SIZE = new Vec3i(36, 18, 38);

    @Override
    public int getSizeX() {
        return SIZE_X;
    }

    @Override
    public int getSizeZ() {
        return SIZE_Z;
    }

    @Override
    public int getHeight() {
        return HEIGHT;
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
        int initIdx = initialFacing.get2DDataValue(); // S=0, W=1, N=2, E=3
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

    /**
     * Resolves the authoritative AABB enclosing the Headquarters and an outer perimeter margin,
     * governing the 16-block maximum chase boundary for wall sentries and garrison defenders.
     */
    public static net.minecraft.world.phys.AABB getHQEngagementAABB(BlockPos anchor, double marginBlocks) {
        boolean isEastWest = isEastWest(anchor);
        int halfX = isEastWest ? 26 : 46;
        int halfZ = isEastWest ? 46 : 26;
        double minX = anchor.getX() - halfX - marginBlocks;
        double maxX = anchor.getX() + halfX + marginBlocks;
        double minZ = anchor.getZ() - halfZ - marginBlocks;
        double maxZ = anchor.getZ() + halfZ + marginBlocks;
        double minY = anchor.getY() - 10 - marginBlocks;
        double maxY = anchor.getY() + HEIGHT + 15 + marginBlocks;
        return new net.minecraft.world.phys.AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * Calculates the minimum corner of a facility slot bounding box within the 40x40 lot,
     * dynamically centering templates smaller than 40x40 (such as the 36x18x38 Commander's Keep)
     * so that generous 2-3 block walkways surround the structure inside the courtyard.
     */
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

    /**
     * Resolves which courtyard wing holds the Commander's Keep for the HQ anchored at {@code anchor},
     * using the exact same {@link MissionProfile#getHQWingContract} contract as structure placement:
     * {@code Boolean.TRUE} for Slot A, {@code Boolean.FALSE} for Slot B, or {@code null} if this HQ
     * omits Commander's Keep (Intel + Supplies wings only).
     */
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

    /**
     * Returns the courtyard-facing entrance direction for a facility slot ({@code isSlotA} vs Slot B).
     */
    public static Direction getFacilityTargetFacing(boolean isEastWest, boolean isSlotA) {
        if (isEastWest) {
            return isSlotA ? Direction.SOUTH : Direction.NORTH;
        } else {
            return isSlotA ? Direction.EAST : Direction.WEST;
        }
    }

    /**
     * Computes the exact rotation of Commander's Keep when placed in {@code isSlotA} (Slot A vs Slot B).
     */
    public static Rotation getKeepRotation(BlockPos anchor, boolean isSlotA) {
        boolean isEastWest = isEastWest(anchor);
        return getRotationBetween(KEEP_INITIAL_FACING, getFacilityTargetFacing(isEastWest, isSlotA));
    }

    /**
     * Computes the rotated origin of Commander's Keep when placed in {@code isSlotA} (Slot A vs Slot B).
     */
    public static BlockPos getKeepOrigin(BlockPos anchor, boolean isSlotA) {
        boolean isEastWest = isEastWest(anchor);
        BlockPos shellBoxMin = getShellBoxMin(anchor);
        Rotation keepRot = getKeepRotation(anchor, isSlotA);
        BlockPos keepBoxMin = getSlotBoxMin(shellBoxMin, isEastWest, isSlotA, KEEP_SIZE, keepRot);
        return getRotatedOrigin(keepBoxMin, KEEP_SIZE, keepRot);
    }

    @Override
    public boolean place(BasePlacementContext context) {
        ServerLevel level = context.level();
        BlockPos anchor = context.anchor();
        if (level == null || anchor == null) {
            return false;
        }

        int localX = Math.floorMod(anchor.getX(), RegionData.REGION_SIZE_BLOCKS);
        int localZ = Math.floorMod(anchor.getZ(), RegionData.REGION_SIZE_BLOCKS);
        boolean isEastWest = Math.abs(localX - 64) > Math.abs(localZ - 64);

        int subABit;
        int subBBit;
        int minX, maxX, minZ, maxZ;
        BlockPos shellBoxMin;
        BlockPos slotABoxMin;
        BlockPos slotBBoxMin;
        Direction targetShellFacing;
        Direction targetSlotAFacing;
        Direction targetSlotBFacing;

        int baseY = anchor.getY();

        if (isEastWest) {
            // 52 wide (X) by 93 long (Z)
            minX = anchor.getX() - 26;
            maxX = anchor.getX() + 25;
            minZ = anchor.getZ() - 46;
            maxZ = anchor.getZ() + 46;
            shellBoxMin = new BlockPos(minX, baseY, minZ);
            slotABoxMin = shellBoxMin.offset(6, 0, 6);   // North Wing (40x40)
            slotBBoxMin = shellBoxMin.offset(6, 0, 47);  // South Wing (40x40)

            targetShellFacing = Direction.SOUTH;
            targetSlotAFacing = Direction.SOUTH; // North wing faces South into courtyard
            targetSlotBFacing = Direction.NORTH; // South wing faces North into courtyard

            if (localX >= 64) {
                subABit = 1;
                subBBit = 3;
            } else {
                subABit = 0;
                subBBit = 2;
            }
        } else {
            // 93 wide (X) by 52 long (Z)
            minX = anchor.getX() - 46;
            maxX = anchor.getX() + 46;
            minZ = anchor.getZ() - 26;
            maxZ = anchor.getZ() + 25;
            shellBoxMin = new BlockPos(minX, baseY, minZ);
            slotABoxMin = shellBoxMin.offset(6, 0, 6);   // West Wing (40x40)
            slotBBoxMin = shellBoxMin.offset(47, 0, 6);  // East Wing (40x40)

            targetShellFacing = Direction.WEST;
            targetSlotAFacing = Direction.EAST;  // West wing faces East into courtyard
            targetSlotBFacing = Direction.WEST;  // East wing faces West into courtyard

            if (localZ >= 64) {
                subABit = 2;
                subBBit = 3;
            } else {
                subABit = 0;
                subBBit = 1;
            }
        }

        // Query authoritative shared 2-wing contract
        MissionProfile.HQWingContract contract = MissionProfile.getHQWingContract(context.worldSeed(), context.regionX(), context.regionZ(), anchor);
        MissionType missionA = contract.getTypeForBit(subABit);
        MissionType missionB = contract.getTypeForBit(subBBit);
        if (missionA == null) missionA = MissionType.BASE_KILL_COMMANDER;
        if (missionB == null) missionB = MissionType.BASE_DESTROY_INTEL;

        ResourceLocation facilityAId = getTemplateForMission(missionA);
        ResourceLocation facilityBId = getTemplateForMission(missionB);

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> shellOpt = manager.get(TEMPLATE_SHELL);
        Optional<StructureTemplate> facAOpt = manager.get(facilityAId);
        Optional<StructureTemplate> facBOpt = manager.get(facilityBId);

        if (shellOpt.isEmpty() || facAOpt.isEmpty() || facBOpt.isEmpty()) {
            Warfront.LOGGER.error("[Warfront] Headquarters template loading failed! shell: {}, facA ({}): {}, facB ({}): {}",
                    shellOpt.isPresent(), facilityAId, facAOpt.isPresent(), facilityBId, facBOpt.isPresent());
            return false;
        }

        StructureTemplate shellTemplate = shellOpt.get();
        StructureTemplate facATemplate = facAOpt.get();
        StructureTemplate facBTemplate = facBOpt.get();

        // Compute dynamic rotations and exact origins
        Rotation shellRot = getRotationBetween(SHELL_INITIAL_FACING, targetShellFacing);
        Rotation slotARot = getRotationBetween(getInitialFacingForMission(missionA), targetSlotAFacing);
        Rotation slotBRot = getRotationBetween(getInitialFacingForMission(missionB), targetSlotBFacing);

        slotABoxMin = getSlotBoxMin(shellBoxMin, isEastWest, true, facATemplate.getSize(), slotARot);
        slotBBoxMin = getSlotBoxMin(shellBoxMin, isEastWest, false, facBTemplate.getSize(), slotBRot);

        BlockPos shellOrigin = getRotatedOrigin(shellBoxMin, shellTemplate.getSize(), shellRot);
        BlockPos slotAOrigin = getRotatedOrigin(slotABoxMin, facATemplate.getSize(), slotARot);
        BlockPos slotBOrigin = getRotatedOrigin(slotBBoxMin, facBTemplate.getSize(), slotBRot);

        // 1. Dynamic Column Heightmap Excavation: Carve interior mountain rock to open sky
        int interiorMinX = minX + 6;
        int interiorMaxX = maxX - 6;
        int interiorMinZ = minZ + 6;
        int interiorMaxZ = maxZ - 6;

        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (int x = interiorMinX; x <= interiorMaxX; x++) {
            for (int z = interiorMinZ; z <= interiorMaxZ; z++) {
                int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                int clearMaxY = Math.max(surfaceY, baseY + 20);
                for (int y = baseY + 1; y <= clearMaxY; y++) {
                    mpos.set(x, y, z);
                    BlockState state = level.getBlockState(mpos);
                    if (!state.isAir()) {
                        level.setBlock(mpos, Blocks.AIR.defaultBlockState(), SET_BLOCK_FLAGS);
                    }
                }
            }
        }

        // 2. Place Native Structure Templates with Computed Rotations
        StructurePlaceSettings shellSettings = new StructurePlaceSettings()
                .setRotation(shellRot)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);
        StructurePlaceSettings slotASettings = new StructurePlaceSettings()
                .setRotation(slotARot)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);
        StructurePlaceSettings slotBSettings = new StructurePlaceSettings()
                .setRotation(slotBRot)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);

        boolean placedShell = shellTemplate.placeInWorld(level, shellOrigin, BlockPos.ZERO, shellSettings, level.getRandom(), Block.UPDATE_ALL);
        facATemplate.placeInWorld(level, slotAOrigin, BlockPos.ZERO, slotASettings, level.getRandom(), Block.UPDATE_ALL);
        facBTemplate.placeInWorld(level, slotBOrigin, BlockPos.ZERO, slotBSettings, level.getRandom(), Block.UPDATE_ALL);

        if (!placedShell) {
            Warfront.LOGGER.error("[Warfront] Failed to place HQ shell template at {}!", shellOrigin);
            return false;
        }

        // 3. Extend Stepped Foundation Downwards to Terrain
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        int subFloorY = baseY - 1;

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                mpos.set(x, baseY, z);
                BlockState floor = level.getBlockState(mpos);
                if (!floor.isAir() && !floor.canBeReplaced()) {
                    for (int depth = 1; depth <= MAX_FOUNDATION_DEPTH; depth++) {
                        int downY = subFloorY - depth + 1;
                        if (downY < level.getMinBuildHeight() + 2) break;
                        mpos.set(x, downY, z);
                        BlockState current = level.getBlockState(mpos);
                        if (isLandfillPenetrable(current)) {
                            level.setBlock(mpos, cobble, SET_BLOCK_FLAGS);
                        } else {
                            break;
                        }
                    }
                }
            }
        }

        // 4. Synchronized Perimeter Stepped Terracing, Vegetation Clearance & Adaptive Entrance Stairs
        applyPerimeterTerracingAndGateStairs(level, anchor, baseY, isEastWest, minX, maxX, minZ, maxZ, null);

        Warfront.LOGGER.info("[Warfront] Placed modular Pillager HQ at {} (Orientation: {}, ShellRot: {}, SlotA: {} [{}], SlotB: {} [{}])",
                shellBoxMin, isEastWest ? "East-West" : "North-South", shellRot, missionA, slotARot, missionB, slotBRot);
        return true;
    }

    @Override
    public Map<BlockPos, BlockState> getPristineBlocks(ServerLevel level, BlockPos anchor) {
        if (level == null || anchor == null) {
            return Map.of();
        }

        int localX = Math.floorMod(anchor.getX(), RegionData.REGION_SIZE_BLOCKS);
        int localZ = Math.floorMod(anchor.getZ(), RegionData.REGION_SIZE_BLOCKS);
        boolean isEastWest = Math.abs(localX - 64) > Math.abs(localZ - 64);

        int rx = Math.floorDiv(anchor.getX(), RegionData.REGION_SIZE_BLOCKS);
        int rz = Math.floorDiv(anchor.getZ(), RegionData.REGION_SIZE_BLOCKS);

        int subABit = isEastWest ? ((localX >= 64) ? 1 : 0) : ((localZ >= 64) ? 2 : 0);
        int subBBit = isEastWest ? ((localX >= 64) ? 3 : 2) : ((localZ >= 64) ? 3 : 1);

        BlockPos shellBoxMin;
        BlockPos slotABoxMin;
        BlockPos slotBBoxMin;
        Direction targetShellFacing;
        Direction targetSlotAFacing;
        Direction targetSlotBFacing;

        int baseY = anchor.getY();

        if (isEastWest) {
            shellBoxMin = new BlockPos(anchor.getX() - 26, baseY, anchor.getZ() - 46);
            slotABoxMin = shellBoxMin.offset(6, 0, 6);
            slotBBoxMin = shellBoxMin.offset(6, 0, 47);
            targetShellFacing = Direction.SOUTH;
            targetSlotAFacing = Direction.SOUTH;
            targetSlotBFacing = Direction.NORTH;
        } else {
            shellBoxMin = new BlockPos(anchor.getX() - 46, baseY, anchor.getZ() - 26);
            slotABoxMin = shellBoxMin.offset(6, 0, 6);
            slotBBoxMin = shellBoxMin.offset(47, 0, 6);
            targetShellFacing = Direction.WEST;
            targetSlotAFacing = Direction.EAST;
            targetSlotBFacing = Direction.WEST;
        }

        MissionProfile.HQWingContract contract = MissionProfile.getHQWingContract(level.getSeed(), rx, rz, anchor);
        MissionType missionA = contract.getTypeForBit(subABit);
        MissionType missionB = contract.getTypeForBit(subBBit);
        if (missionA == null) missionA = MissionType.BASE_KILL_COMMANDER;
        if (missionB == null) missionB = MissionType.BASE_DESTROY_INTEL;

        ResourceLocation facilityAId = getTemplateForMission(missionA);
        ResourceLocation facilityBId = getTemplateForMission(missionB);

        Rotation shellRot = getRotationBetween(SHELL_INITIAL_FACING, targetShellFacing);
        Rotation slotARot = getRotationBetween(getInitialFacingForMission(missionA), targetSlotAFacing);
        Rotation slotBRot = getRotationBetween(getInitialFacingForMission(missionB), targetSlotBFacing);

        StructureTemplateManager manager = level.getStructureManager();
        Map<BlockPos, BlockState> result = new HashMap<>();

        manager.get(TEMPLATE_SHELL).ifPresent(t ->
                extractRotatedTemplateBlocks(t, getRotatedOrigin(shellBoxMin, t.getSize(), shellRot), shellRot, level, result));
        manager.get(facilityAId).ifPresent(t -> {
            BlockPos boxMin = getSlotBoxMin(shellBoxMin, isEastWest, true, t.getSize(), slotARot);
            extractRotatedTemplateBlocks(t, getRotatedOrigin(boxMin, t.getSize(), slotARot), slotARot, level, result);
        });
        manager.get(facilityBId).ifPresent(t -> {
            BlockPos boxMin = getSlotBoxMin(shellBoxMin, isEastWest, false, t.getSize(), slotBRot);
            extractRotatedTemplateBlocks(t, getRotatedOrigin(boxMin, t.getSize(), slotBRot), slotBRot, level, result);
        });

        // Include adaptive entrance stairs in pristine blueprint
        generateAdaptiveStairs(level, anchor, baseY, isEastWest, result);

        return result;
    }

    private void extractRotatedTemplateBlocks(
            StructureTemplate template,
            BlockPos rotatedOrigin,
            Rotation rotation,
            ServerLevel level,
            Map<BlockPos, BlockState> result
    ) {
        CompoundTag tag = template.save(new CompoundTag());
        ListTag paletteTag = tag.contains("palette", Tag.TAG_LIST)
                ? tag.getList("palette", Tag.TAG_COMPOUND)
                : null;
        if (paletteTag == null && tag.contains("palettes", Tag.TAG_LIST)) {
            ListTag palettesList = tag.getList("palettes", Tag.TAG_LIST);
            if (!palettesList.isEmpty()) {
                paletteTag = (ListTag) palettesList.get(0);
            }
        }

        List<BlockState> palette = new ArrayList<>();
        if (paletteTag != null) {
            for (int i = 0; i < paletteTag.size(); i++) {
                palette.add(NbtUtils.readBlockState(
                        level.holderLookup(Registries.BLOCK),
                        paletteTag.getCompound(i)).rotate(rotation));
            }
        }

        ListTag blocksTag = tag.getList("blocks", Tag.TAG_COMPOUND);
        for (int i = 0; i < blocksTag.size(); i++) {
            CompoundTag b = blocksTag.getCompound(i);
            ListTag posTag = b.getList("pos", Tag.TAG_INT);
            int lx = posTag.getInt(0);
            int ly = posTag.getInt(1);
            int lz = posTag.getInt(2);
            int stateIdx = b.getInt("state");
            if (stateIdx >= 0 && stateIdx < palette.size()) {
                BlockState rotatedState = palette.get(stateIdx);
                if (!rotatedState.isAir()) {
                    BlockPos localPos = new BlockPos(lx, ly, lz);
                    BlockPos transformedOffset = StructureTemplate.transform(localPos, Mirror.NONE, rotation, BlockPos.ZERO);
                    BlockPos worldPos = rotatedOrigin.offset(transformedOffset);
                    if (worldPos.getY() >= rotatedOrigin.getY()) {
                        result.put(worldPos.immutable(), rotatedState);
                    }
                }
            }
        }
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
        if (state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS)) {
            return true;
        }
        return false;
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
            // East-West: North Gate (-Z) and South Gate (+Z)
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
            // North-South: West Gate (-X) and East Gate (+X)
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

    /**
     * Synchronizes 2-block perimeter wood/leaf clearance around HQ walls, Option G1 gate-origin
     * stepped upward terrain carving (expanding from each gate front with 90-degree corners while
     * preserving natural terrain blocks), and downward adaptive gate stair construction.
     */
    private void applyPerimeterTerracingAndGateStairs(
            ServerLevel level,
            BlockPos anchor,
            int baseY,
            boolean isEastWest,
            int minX, int maxX, int minZ, int maxZ,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        if (pristineCollector == null) {
            clearPerimeterWoodAndLeaves(level, baseY, minX, maxX, minZ, maxZ);
            for (HQGate gate : getHQGates(anchor, baseY, isEastWest)) {
                clearGateOriginSteppedCarving(level, gate, baseY, minX, maxX, minZ, maxZ);
            }
        }
        generateAdaptiveStairs(level, anchor, baseY, isEastWest, minX, maxX, minZ, maxZ, pristineCollector);
    }

    private void generateAdaptiveStairs(
            ServerLevel level,
            BlockPos anchor,
            int baseY,
            boolean isEastWest,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        int halfX = isEastWest ? 26 : 46;
        int halfZ = isEastWest ? 46 : 26;
        int minX = anchor.getX() - halfX;
        int maxX = minX + (isEastWest ? 51 : 92);
        int minZ = anchor.getZ() - halfZ;
        int maxZ = minZ + (isEastWest ? 92 : 51);
        generateAdaptiveStairs(level, anchor, baseY, isEastWest, minX, maxX, minZ, maxZ, pristineCollector);
    }

    private void generateAdaptiveStairs(
            ServerLevel level,
            BlockPos anchor,
            int baseY,
            boolean isEastWest,
            int minX, int maxX, int minZ, int maxZ,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        List<HQGate> gates = getHQGates(anchor, baseY, isEastWest);
        for (HQGate gate : gates) {
            buildAdaptiveStairsForGate(level, gate, baseY, minX, maxX, minZ, maxZ, pristineCollector);
        }
    }

    /**
     * Deletes any wood or leaf blocks within the 2-block exterior perimeter of [minX..maxX, minZ..maxZ]
     * without carving natural soil or stone terrain along side walls.
     */
    private void clearPerimeterWoodAndLeaves(
            ServerLevel level,
            int baseY,
            int minX, int maxX, int minZ, int maxZ
    ) {
        int worldMaxY = level.getMaxBuildHeight() - 1;
        int worldMinY = level.getMinBuildHeight() + 1;
        int vegBottomY = Math.max(worldMinY, baseY - 12);
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int x = minX - WOOD_LEAF_CLEAR_RADIUS; x <= maxX + WOOD_LEAF_CLEAR_RADIUS; x++) {
            for (int z = minZ - WOOD_LEAF_CLEAR_RADIUS; z <= maxZ + WOOD_LEAF_CLEAR_RADIUS; z++) {
                int dx = Math.max(0, Math.max(minX - x, x - maxX));
                int dz = Math.max(0, Math.max(minZ - z, z - maxZ));
                int d = Math.max(dx, dz);
                if (d == 0 || d > WOOD_LEAF_CLEAR_RADIUS) {
                    continue;
                }

                mpos.set(x, baseY, z);
                if (!level.hasChunkAt(mpos)) {
                    continue;
                }

                int surfaceY = Math.max(
                        level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z),
                        level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z)
                );
                int vegTopY = Math.min(worldMaxY, Math.max(surfaceY + 2, baseY + HEIGHT + 6));
                for (int y = vegBottomY; y <= vegTopY; y++) {
                    mpos.setY(y);
                    BlockState state = level.getBlockState(mpos);
                    if (isWoodOrLeafBlock(state)) {
                        level.setBlock(mpos, Blocks.AIR.defaultBlockState(), SET_BLOCK_FLAGS);
                    }
                }
            }
        }
    }

    /**
     * Carves Option G1 stepped upward terrain starting strictly from the front of a gate origin:
     * - Gate-mouth pad (stepOut = 1..3, |lat| <= 2): flat at floorY = baseY (clears from baseY + 1 up).
     * - Concentric rings k = 1..16 expanding outward & laterally with 90-degree corners:
     *   floorY = baseY + k, leaving natural carved terrain intact while clearing overhangs/foliage above.
     */
    private void clearGateOriginSteppedCarving(
            ServerLevel level,
            HQGate gate,
            int baseY,
            int hqMinX, int hqMaxX, int hqMinZ, int hqMaxZ
    ) {
        BlockPos threshold = gate.thresholdCenter();
        Direction outward = gate.outwardDir();
        Direction left = gate.leftDir();
        int maxStepOut = GATE_APRON_DEPTH + GATE_TERRACE_STEPS;
        int maxLat = GATE_HALF_WIDTH + GATE_TERRACE_STEPS;
        int worldMaxY = level.getMaxBuildHeight() - 1;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int stepOut = 1; stepOut <= maxStepOut; stepOut++) {
            for (int lat = -maxLat; lat <= maxLat; lat++) {
                int k = Math.max(
                        Math.max(0, stepOut - GATE_APRON_DEPTH),
                        Math.max(0, Math.abs(lat) - GATE_HALF_WIDTH)
                );
                if (k > GATE_TERRACE_STEPS) {
                    continue;
                }

                int wx = threshold.getX() + outward.getStepX() * stepOut + left.getStepX() * lat;
                int wz = threshold.getZ() + outward.getStepZ() * stepOut + left.getStepZ() * lat;
                if (wx >= hqMinX && wx <= hqMaxX && wz >= hqMinZ && wz <= hqMaxZ) {
                    continue;
                }

                mpos.set(wx, baseY, wz);
                if (!level.hasChunkAt(mpos)) {
                    continue;
                }

                int targetFloorY = baseY + k;
                int surfaceY = Math.max(
                        level.getHeight(Heightmap.Types.MOTION_BLOCKING, wx, wz),
                        level.getHeight(Heightmap.Types.WORLD_SURFACE, wx, wz)
                );
                int clearTopY = Math.min(worldMaxY, Math.max(surfaceY + 2, targetFloorY + 8));

                for (int y = targetFloorY + 1; y <= clearTopY; y++) {
                    mpos.setY(y);
                    BlockState state = level.getBlockState(mpos);
                    if (!state.isAir() && (state.getFluidState().isEmpty() || isWoodOrLeafBlock(state))) {
                        level.setBlock(mpos, Blocks.AIR.defaultBlockState(), SET_BLOCK_FLAGS);
                    }
                }
            }
        }
    }

    private static void clearWoodAndLeavesAroundStairColumn(
            ServerLevel level,
            int centerX, int centerZ,
            int floorY,
            int hqMinX, int hqMaxX, int hqMinZ, int hqMaxZ
    ) {
        int worldMaxY = level.getMaxBuildHeight() - 1;
        int worldMinY = level.getMinBuildHeight() + 1;
        int minVegY = Math.max(worldMinY, floorY - 4);
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int ox = -WOOD_LEAF_CLEAR_RADIUS; ox <= WOOD_LEAF_CLEAR_RADIUS; ox++) {
            for (int oz = -WOOD_LEAF_CLEAR_RADIUS; oz <= WOOD_LEAF_CLEAR_RADIUS; oz++) {
                int wx = centerX + ox;
                int wz = centerZ + oz;
                // Do not strip template blocks inside the HQ walls
                if (wx >= hqMinX && wx <= hqMaxX && wz >= hqMinZ && wz <= hqMaxZ) {
                    continue;
                }
                mpos.set(wx, floorY, wz);
                if (!level.hasChunkAt(mpos)) {
                    continue;
                }
                int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, wx, wz);
                int maxVegY = Math.min(worldMaxY, Math.max(surfaceY + 2, floorY + 12));
                for (int y = minVegY; y <= maxVegY; y++) {
                    mpos.setY(y);
                    BlockState state = level.getBlockState(mpos);
                    if (isWoodOrLeafBlock(state)) {
                        level.setBlock(mpos, Blocks.AIR.defaultBlockState(), SET_BLOCK_FLAGS);
                    }
                }
            }
        }
    }

    private static boolean isWoodOrLeafBlock(@Nullable BlockState state) {
        return state != null && (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || state.is(BlockTags.WART_BLOCKS));
    }

    private void buildAdaptiveStairsForGate(
            ServerLevel level,
            HQGate gate,
            int baseY,
            int hqMinX, int hqMaxX, int hqMinZ, int hqMaxZ,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        BlockPos threshold = gate.thresholdCenter();
        Direction outward = gate.outwardDir();
        Direction left = gate.leftDir();
        Direction right = gate.rightDir();

        // 1. Suspension check: query terrain 2 blocks outward from the gate
        BlockPos checkPos = threshold.relative(outward, 2);
        int exteriorGroundY = getSolidTerrainSurfaceY(level, checkPos.getX(), checkPos.getZ(), baseY);
        if (baseY - exteriorGroundY <= 1) {
            // Gate is already on solid ground; no stairs needed
            return;
        }

        // 2. Diagonal terrain sampling: choose side with closest terrain elevation
        Direction chosenSide = left;
        int firstHitLeft = Integer.MAX_VALUE;
        int firstHitRight = Integer.MAX_VALUE;
        int minDropLeft = Integer.MAX_VALUE;
        int minDropRight = Integer.MAX_VALUE;

        for (int d = 1; d <= 16; d++) {
            BlockPos pL = threshold.relative(outward, d).relative(left, d);
            BlockPos pR = threshold.relative(outward, d).relative(right, d);
            int yL = getSolidTerrainSurfaceY(level, pL.getX(), pL.getZ(), baseY);
            int yR = getSolidTerrainSurfaceY(level, pR.getX(), pR.getZ(), baseY);

            int expectedY = baseY - d;
            if (expectedY <= yL && firstHitLeft == Integer.MAX_VALUE) {
                firstHitLeft = d;
            }
            if (expectedY <= yR && firstHitRight == Integer.MAX_VALUE) {
                firstHitRight = d;
            }
            minDropLeft = Math.min(minDropLeft, Math.max(0, baseY - yL));
            minDropRight = Math.min(minDropRight, Math.max(0, baseY - yR));
        }

        if (firstHitLeft < firstHitRight) {
            chosenSide = left;
        } else if (firstHitRight < firstHitLeft) {
            chosenSide = right;
        } else {
            chosenSide = (minDropLeft <= minDropRight) ? left : right;
        }

        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stairs = Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, chosenSide.getOpposite());

        // 3. Flat Landing Pad: 3 blocks away from the gate, 3 blocks wide across the gate
        for (int stepOut = 1; stepOut <= 3; stepOut++) {
            for (int lat = -1; lat <= 1; lat++) {
                BlockPos padPos = threshold.relative(outward, stepOut).relative(left, lat);
                if (pristineCollector == null && !level.hasChunkAt(padPos)) {
                    continue;
                }
                setBlockOrCollect(level, padPos, cobble, pristineCollector);
                for (int up = 1; up <= 4; up++) {
                    clearAir(level, padPos.above(up), pristineCollector);
                }
                if (pristineCollector == null) {
                    clearWoodAndLeavesAroundStairColumn(level, padPos.getX(), padPos.getZ(), baseY, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
                }

                // Stepped foundation beneath landing pad down to solid terrain
                for (int depth = 1; depth <= MAX_FOUNDATION_DEPTH; depth++) {
                    int downY = baseY - depth;
                    if (downY < level.getMinBuildHeight() + 2) break;
                    BlockPos fPos = new BlockPos(padPos.getX(), downY, padPos.getZ());
                    BlockState current = level.getBlockState(fPos);
                    if (isLandfillPenetrable(current)) {
                        setBlockOrCollect(level, fPos, cobble, pristineCollector);
                    } else {
                        break;
                    }
                }
            }
        }

        // 4. 90° Side Stairs Ramp:
        // Turns 90° towards chosenSide. The 3 blocks along outwardDir form the 3-block tread width.
        // Descends step-by-step (1 Y per step) in chosenSide with 1 block of foundation directly beneath.
        for (int s = 1; s <= 20; s++) {
            int stepY = baseY - s;
            boolean allTreadsGrounded = true;

            for (int stepOut = 1; stepOut <= 3; stepOut++) {
                BlockPos treadPos = threshold.relative(outward, stepOut).relative(chosenSide, 1 + s);
                if (pristineCollector == null && !level.hasChunkAt(treadPos)) {
                    continue;
                }
                int groundY = getSolidTerrainSurfaceY(level, treadPos.getX(), treadPos.getZ(), stepY);

                if (stepY > groundY) {
                    allTreadsGrounded = false;
                    BlockPos stairPos = new BlockPos(treadPos.getX(), stepY, treadPos.getZ());
                    setBlockOrCollect(level, stairPos, stairs, pristineCollector);

                    // Exactly 1 block foundation directly below each stair
                    BlockPos foundPos = stairPos.below(1);
                    setBlockOrCollect(level, foundPos, cobble, pristineCollector);

                    // 4 blocks air clearance above for player/squad headroom (clears trees/canopy)
                    for (int up = 1; up <= 4; up++) {
                        clearAir(level, stairPos.above(up), pristineCollector);
                    }
                    if (pristineCollector == null) {
                        clearWoodAndLeavesAroundStairColumn(level, stairPos.getX(), stairPos.getZ(), stepY, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
                    }
                } else if (stepY == groundY || stepY == groundY + 1) {
                    // Smooth transition block to natural terrain
                    BlockPos transitionPos = new BlockPos(treadPos.getX(), stepY, treadPos.getZ());
                    setBlockOrCollect(level, transitionPos, cobble, pristineCollector);
                    for (int up = 1; up <= 4; up++) {
                        clearAir(level, transitionPos.above(up), pristineCollector);
                    }
                    if (pristineCollector == null) {
                        clearWoodAndLeavesAroundStairColumn(level, transitionPos.getX(), transitionPos.getZ(), stepY, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
                    }
                }
            }

            if (allTreadsGrounded) {
                break;
            }
        }
    }

    public static int getSolidTerrainSurfaceY(@Nullable ServerLevel level, int x, int z, int startY) {
        if (level == null) return startY;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos(x, startY + 6, z);
        if (!level.hasChunkAt(mpos)) {
            return startY;
        }
        int minBuild = level.getMinBuildHeight() + 1;
        for (int y = startY + 6; y >= minBuild; y--) {
            mpos.setY(y);
            BlockState state = level.getBlockState(mpos);
            if (!isLandfillPenetrable(state)) {
                return y;
            }
        }
        return startY;
    }

    private static void setBlockOrCollect(
            @Nullable ServerLevel level,
            BlockPos pos,
            BlockState state,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        if (pristineCollector != null) {
            pristineCollector.put(pos.immutable(), state);
        }
        if (level != null && pristineCollector == null) {
            level.setBlock(pos, state, SET_BLOCK_FLAGS);
        }
    }

    private static void clearAir(
            @Nullable ServerLevel level,
            BlockPos pos,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        if (level != null && pristineCollector == null) {
            BlockState current = level.getBlockState(pos);
            if (!current.isAir()) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), SET_BLOCK_FLAGS);
            }
        }
    }
}
