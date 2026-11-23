package com.warfront.region.base;

import com.warfront.Warfront;
import com.warfront.mission.MissionProfile;
import com.warfront.mission.MissionType;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Native NBT template generator for the Pillager Headquarters (Medium Base) with dynamic in-code rotation.
 */
public class PillagerHeadquartersGenerator implements BaseBuildingGenerator {

    @Override
    public int getSizeX() {
        return HQLayoutGeometry.SIZE_X;
    }

    @Override
    public int getSizeZ() {
        return HQLayoutGeometry.SIZE_Z;
    }

    @Override
    public int getHeight() {
        return HQLayoutGeometry.HEIGHT;
    }

    @Override
    public int getPerimeterMargin() {
        return 8;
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
        Direction targetShellFacing;
        Direction targetSlotAFacing;
        Direction targetSlotBFacing;

        int baseY = anchor.getY();

        if (isEastWest) {
            minX = anchor.getX() - 26;
            maxX = anchor.getX() + 25;
            minZ = anchor.getZ() - 46;
            maxZ = anchor.getZ() + 46;
            shellBoxMin = new BlockPos(minX, baseY, minZ);

            targetShellFacing = Direction.SOUTH;
            targetSlotAFacing = Direction.SOUTH;
            targetSlotBFacing = Direction.NORTH;

            if (localX >= 64) {
                subABit = 1;
                subBBit = 3;
            } else {
                subABit = 0;
                subBBit = 2;
            }
        } else {
            minX = anchor.getX() - 46;
            maxX = anchor.getX() + 46;
            minZ = anchor.getZ() - 26;
            maxZ = anchor.getZ() + 25;
            shellBoxMin = new BlockPos(minX, baseY, minZ);

            targetShellFacing = Direction.WEST;
            targetSlotAFacing = Direction.EAST;
            targetSlotBFacing = Direction.WEST;

            if (localZ >= 64) {
                subABit = 2;
                subBBit = 3;
            } else {
                subABit = 0;
                subBBit = 1;
            }
        }

        MissionProfile.HQWingContract contract = MissionProfile.getHQWingContract(context.worldSeed(), context.regionX(), context.regionZ(), anchor);
        MissionType missionA = contract.getTypeForBit(subABit);
        MissionType missionB = contract.getTypeForBit(subBBit);
        if (missionA == null) missionA = MissionType.BASE_KILL_COMMANDER;
        if (missionB == null) missionB = MissionType.BASE_DESTROY_INTEL;

        ResourceLocation facilityAId = HQLayoutGeometry.getTemplateForMission(missionA);
        ResourceLocation facilityBId = HQLayoutGeometry.getTemplateForMission(missionB);

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> shellOpt = manager.get(HQLayoutGeometry.TEMPLATE_SHELL);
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

        Rotation shellRot = HQLayoutGeometry.getRotationBetween(HQLayoutGeometry.SHELL_INITIAL_FACING, targetShellFacing);
        Rotation slotARot = HQLayoutGeometry.getRotationBetween(HQLayoutGeometry.getInitialFacingForMission(missionA), targetSlotAFacing);
        Rotation slotBRot = HQLayoutGeometry.getRotationBetween(HQLayoutGeometry.getInitialFacingForMission(missionB), targetSlotBFacing);

        BlockPos slotABoxMin = HQLayoutGeometry.getSlotBoxMin(shellBoxMin, isEastWest, true, facATemplate.getSize(), slotARot);
        BlockPos slotBBoxMin = HQLayoutGeometry.getSlotBoxMin(shellBoxMin, isEastWest, false, facBTemplate.getSize(), slotBRot);

        BlockPos shellOrigin = HQLayoutGeometry.getRotatedOrigin(shellBoxMin, shellTemplate.getSize(), shellRot);
        BlockPos slotAOrigin = HQLayoutGeometry.getRotatedOrigin(slotABoxMin, facATemplate.getSize(), slotARot);
        BlockPos slotBOrigin = HQLayoutGeometry.getRotatedOrigin(slotBBoxMin, facBTemplate.getSize(), slotBRot);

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
                        level.setBlock(mpos, Blocks.AIR.defaultBlockState(), HQGateAccessBuilder.SET_BLOCK_FLAGS);
                    }
                }
            }
        }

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

        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        int subFloorY = baseY - 1;

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                mpos.set(x, baseY, z);
                BlockState floor = level.getBlockState(mpos);
                if (!floor.isAir() && !floor.canBeReplaced()) {
                    for (int depth = 1; depth <= HQLayoutGeometry.MAX_FOUNDATION_DEPTH; depth++) {
                        int downY = subFloorY - depth + 1;
                        if (downY < level.getMinBuildHeight() + 2) break;
                        mpos.set(x, downY, z);
                        BlockState current = level.getBlockState(mpos);
                        if (HQLayoutGeometry.isLandfillPenetrable(current)) {
                            level.setBlock(mpos, cobble, HQGateAccessBuilder.SET_BLOCK_FLAGS);
                        } else {
                            break;
                        }
                    }
                }
            }
        }

        HQGateAccessBuilder.applyPerimeterTerracingAndGateStairs(level, anchor, baseY, isEastWest, minX, maxX, minZ, maxZ, null);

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
        Direction targetShellFacing;
        Direction targetSlotAFacing;
        Direction targetSlotBFacing;

        int baseY = anchor.getY();

        if (isEastWest) {
            shellBoxMin = new BlockPos(anchor.getX() - 26, baseY, anchor.getZ() - 46);
            targetShellFacing = Direction.SOUTH;
            targetSlotAFacing = Direction.SOUTH;
            targetSlotBFacing = Direction.NORTH;
        } else {
            shellBoxMin = new BlockPos(anchor.getX() - 46, baseY, anchor.getZ() - 26);
            targetShellFacing = Direction.WEST;
            targetSlotAFacing = Direction.EAST;
            targetSlotBFacing = Direction.WEST;
        }

        MissionProfile.HQWingContract contract = MissionProfile.getHQWingContract(level.getSeed(), rx, rz, anchor);
        MissionType missionA = contract.getTypeForBit(subABit);
        MissionType missionB = contract.getTypeForBit(subBBit);
        if (missionA == null) missionA = MissionType.BASE_KILL_COMMANDER;
        if (missionB == null) missionB = MissionType.BASE_DESTROY_INTEL;

        ResourceLocation facilityAId = HQLayoutGeometry.getTemplateForMission(missionA);
        ResourceLocation facilityBId = HQLayoutGeometry.getTemplateForMission(missionB);

        Rotation shellRot = HQLayoutGeometry.getRotationBetween(HQLayoutGeometry.SHELL_INITIAL_FACING, targetShellFacing);
        Rotation slotARot = HQLayoutGeometry.getRotationBetween(HQLayoutGeometry.getInitialFacingForMission(missionA), targetSlotAFacing);
        Rotation slotBRot = HQLayoutGeometry.getRotationBetween(HQLayoutGeometry.getInitialFacingForMission(missionB), targetSlotBFacing);

        StructureTemplateManager manager = level.getStructureManager();
        Map<BlockPos, BlockState> result = new HashMap<>();

        manager.get(HQLayoutGeometry.TEMPLATE_SHELL).ifPresent(t ->
                extractRotatedTemplateBlocks(t, HQLayoutGeometry.getRotatedOrigin(shellBoxMin, t.getSize(), shellRot), shellRot, level, result));
        manager.get(facilityAId).ifPresent(t -> {
            BlockPos boxMin = HQLayoutGeometry.getSlotBoxMin(shellBoxMin, isEastWest, true, t.getSize(), slotARot);
            extractRotatedTemplateBlocks(t, HQLayoutGeometry.getRotatedOrigin(boxMin, t.getSize(), slotARot), slotARot, level, result);
        });
        manager.get(facilityBId).ifPresent(t -> {
            BlockPos boxMin = HQLayoutGeometry.getSlotBoxMin(shellBoxMin, isEastWest, false, t.getSize(), slotBRot);
            extractRotatedTemplateBlocks(t, HQLayoutGeometry.getRotatedOrigin(boxMin, t.getSize(), slotBRot), slotBRot, level, result);
        });

        HQGateAccessBuilder.generateAdaptiveStairs(level, anchor, baseY, isEastWest, result);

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
}
