package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import com.warfront.mission.site.MissionTemplatePlacer.GenericStructureResult;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.BlastFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SmokerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * Structure builders for Dense Woodland (Forest & Taiga) biome missions.
 */
public final class ForestMissionStructures {

    private ForestMissionStructures() {
    }

    public record ForestLoggingDepotResult(
            BlockPos anchor,
            List<BlockPos> woodProcessingPositions,
            List<BlockPos> chestPositions,
            List<BlockPos> woodworkerSpawnPositions,
            List<BlockPos> allStructureBlocks
    ) {}

    public static GenericStructureResult buildForestLoggingDepot(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        ForestLoggingDepotResult detailed = buildForestLoggingDepotDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.woodProcessingPositions());
    }

    /**
     * Builds the release-grade Mission 2.1 Logging Sawmill (FOREST_LOGGING_DEPOT) compound.
     */
    public static ForestLoggingDepotResult buildForestLoggingDepotDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> woodProcessingPositions = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState sprucePlanks = Blocks.SPRUCE_PLANKS.defaultBlockState();
        BlockState spruceLogY = Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
        BlockState spruceLogX = Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        BlockState spruceLogZ = Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Z);
        BlockState strippedSpruceY = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
        BlockState strippedSpruceX = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        BlockState spruceFence = Blocks.SPRUCE_FENCE.defaultBlockState();
        BlockState cobbleWall = Blocks.COBBLESTONE_WALL.defaultBlockState();
        BlockState polishedAndesite = Blocks.POLISHED_ANDESITE.defaultBlockState();
        BlockState smoothStone = Blocks.SMOOTH_STONE.defaultBlockState();
        BlockState coarseDirt = Blocks.COARSE_DIRT.defaultBlockState();
        BlockState podzol = Blocks.PODZOL.defaultBlockState();
        BlockState grassBlock = Blocks.GRASS_BLOCK.defaultBlockState();

        // 1. Active Surrounding Forestry Clearing
        for (int x = -15; x <= 15; x++) {
            for (int z = -14; z <= 15; z++) {
                boolean insideCorePad = (x >= -11 && x <= 11 && z >= -7 && z <= 11);
                for (int y = -5; y <= 30; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    BlockState existing = level.getBlockState(p);
                    if (existing.isAir()) continue;

                    boolean isTreeOrBrush = MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing);
                    if (isTreeOrBrush || (insideCorePad && y >= 1 && y <= 11)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        // 2. Work Yard Grading & Stepped Foundations for Cabin + 3 Log Holder Pads + Forecourt
        for (int x = -10; x <= 10; x++) {
            for (int z = -6; z <= 10; z++) {
                boolean isCabinFootprint = (x >= -5 && x <= 5 && z >= -6 && z <= 4);
                boolean isWestHolder1 = (x >= -10 && x <= -6 && z >= 1 && z <= 5);
                boolean isWestHolder2 = (x >= -10 && x <= -6 && z >= -4 && z <= 0);
                boolean isEastHolder3 = (x >= 6 && x <= 10 && z >= -1 && z <= 3);
                boolean isForecourt = (x >= -8 && x <= 8 && z >= 3 && z <= 10);

                if (!isCabinFootprint && !isWestHolder1 && !isWestHolder2 && !isEastHolder3 && !isForecourt) {
                    continue;
                }

                int hash = Math.abs((x * 734287) ^ (z * 912931));
                BlockState yardSurface;
                if (x >= -3 && x <= 3 && z >= -4 && z <= 2) {
                    yardSurface = sprucePlanks;
                } else if (z == 3 && x >= -2 && x <= 2) {
                    yardSurface = strippedSpruceX;
                } else if (x >= -4 && x <= 4 && z >= -5 && z <= 3) {
                    yardSurface = cobble;
                } else if (hash % 5 == 0) {
                    yardSurface = podzol;
                } else if (hash % 4 == 0 && (Math.abs(x) >= 7 || z >= 8)) {
                    yardSurface = grassBlock;
                } else {
                    yardSurface = coarseDirt;
                }

                BlockPos floorPos = new BlockPos(bx + x, by, bz + z);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, floorPos, yardSurface, allPlaced);
                MissionTemplatePlacer.buildTowerFoundationColumn(level, bx + x, bz + z, by - 1, cobble, stoneBricks, allPlaced, snapshot);
            }
        }

        // 3. Main Sawmill Cabin Walls (x in [-4..4], z in [-5..3], Y = 1..4)
        for (int x = -4; x <= 4; x++) {
            for (int z = -5; z <= 3; z++) {
                boolean isWestWall = (x == -4);
                boolean isEastWall = (x == 4);
                boolean isNorthWall = (z == -5);
                boolean isSouthWall = (z == 3);
                if (!isWestWall && !isEastWall && !isNorthWall && !isSouthWall) {
                    continue;
                }

                if (isSouthWall && x >= -2 && x <= 2) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + x, by + 4, bz + z), spruceLogX, allPlaced);
                    continue;
                }

                boolean isCorner = (isWestWall || isEastWall) && (isNorthWall || isSouthWall);
                boolean isNorthPost = isNorthWall && (x == -2 || x == 2);

                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + x, by + 1, bz + z), cobble, allPlaced);

                for (int y = 2; y <= 3; y++) {
                    BlockPos wallPos = new BlockPos(bx + x, by + y, bz + z);
                    if (isCorner || isNorthPost) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, wallPos, spruceLogY, allPlaced);
                    } else if ((isWestWall || isEastWall) && (z == 1 || z == -1 || z == -3)) {
                        if (z == -1 && y == 2) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, wallPos, spruceLogX, allPlaced);
                        } else if (z == -1 && y == 3) {
                            Direction outward = isWestWall ? Direction.WEST : Direction.EAST;
                            BlockState topFlap = Blocks.SPRUCE_TRAPDOOR.defaultBlockState()
                                    .setValue(TrapDoorBlock.FACING, outward)
                                    .setValue(TrapDoorBlock.HALF, Half.TOP)
                                    .setValue(TrapDoorBlock.OPEN, false);
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, wallPos, topFlap, allPlaced);
                        } else {
                            Direction outward = isWestWall ? Direction.WEST : Direction.EAST;
                            BlockState shutter = Blocks.SPRUCE_TRAPDOOR.defaultBlockState()
                                    .setValue(TrapDoorBlock.FACING, outward)
                                    .setValue(TrapDoorBlock.HALF, y == 3 ? Half.TOP : Half.BOTTOM)
                                    .setValue(TrapDoorBlock.OPEN, true);
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, wallPos, shutter, allPlaced);
                        }
                    } else if (isNorthWall && (x == -1 || x == 0)) {
                        if (x == -1 && y == 2) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, wallPos, spruceLogZ, allPlaced);
                        } else if (y == 3) {
                            BlockState flap = Blocks.SPRUCE_TRAPDOOR.defaultBlockState()
                                    .setValue(TrapDoorBlock.FACING, Direction.NORTH)
                                    .setValue(TrapDoorBlock.HALF, Half.TOP)
                                    .setValue(TrapDoorBlock.OPEN, false);
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, wallPos, flap, allPlaced);
                        }
                    } else {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, wallPos, sprucePlanks, allPlaced);
                    }
                }

                BlockPos topWallPos = new BlockPos(bx + x, by + 4, bz + z);
                if (isCorner) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, topWallPos, spruceLogY, allPlaced);
                } else if (isSouthWall || isNorthWall) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, topWallPos, spruceLogX, allPlaced);
                } else {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, topWallPos, spruceLogZ, allPlaced);
                }
            }
        }

        // Exterior Log-Feed Rollers & Incoming Timber Logs
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 5, by + 1, bz - 1), cobbleWall, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 5, by + 2, bz - 1), spruceLogX, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 5, by + 1, bz - 1), cobbleWall, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 5, by + 2, bz - 1), spruceLogX, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 1, by + 1, bz - 6), cobbleWall, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 1, by + 2, bz - 6), spruceLogZ, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx, by + 1, bz - 6), cobbleWall, allPlaced);

        // 4. Pitched A-Frame Gable Roof with 1-Block Eaves Overhang
        BlockState stairWest = Blocks.SPRUCE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.EAST)
                .setValue(StairBlock.HALF, Half.BOTTOM);
        BlockState stairEast = Blocks.SPRUCE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.WEST)
                .setValue(StairBlock.HALF, Half.BOTTOM);
        BlockState soffitWest = Blocks.SPRUCE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.WEST)
                .setValue(StairBlock.HALF, Half.TOP);
        BlockState soffitEast = Blocks.SPRUCE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.EAST)
                .setValue(StairBlock.HALF, Half.TOP);
        BlockState ridgeSlab = Blocks.SPRUCE_SLAB.defaultBlockState()
                .setValue(SlabBlock.TYPE, SlabType.BOTTOM);

        for (int z = -6; z <= 4; z++) {
            boolean isGableWall = (z == -5 || z == 3);
            boolean isGableEaves = (z == -6 || z == 4);

            for (int step = 0; step <= 4; step++) {
                int xLeft = -5 + step;
                int xRight = 5 - step;
                int roofY = 4 + step;

                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + xLeft, by + roofY, bz + z), stairWest, allPlaced);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + xRight, by + roofY, bz + z), stairEast, allPlaced);

                if (step < 4) {
                    if (isGableEaves || isGableWall) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + xLeft + 1, by + roofY, bz + z), soffitWest, allPlaced);
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + xRight - 1, by + roofY, bz + z), soffitEast, allPlaced);
                    }
                }
            }

            MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx, by + 8, bz + z), sprucePlanks, allPlaced);
            MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx, by + 9, bz + z), ridgeSlab, allPlaced);

            if (isGableWall) {
                for (int y = 5; y <= 7; y++) {
                    int maxSpan = 7 - y;
                    for (int gx = -maxSpan; gx <= maxSpan; gx++) {
                        BlockState gableBlock = (gx == 0) ? strippedSpruceY : sprucePlanks;
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + gx, by + y, bz + z), gableBlock, allPlaced);
                    }
                }
            }
        }

        // Interior collar-tie rafter beam & hanging lanterns
        for (int x = -3; x <= 3; x++) {
            MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + x, by + 5, bz - 1), spruceLogX, allPlaced);
        }
        BlockState hangingLantern = Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx, by + 3, bz + 3), hangingLantern, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx, by + 4, bz - 1), hangingLantern, allPlaced);

        BlockState verticalChain = Blocks.CHAIN.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 2, by + 4, bz), verticalChain, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 2, by + 4, bz + 1), verticalChain, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 2, by + 3, bz), spruceLogZ, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 2, by + 3, bz + 1), spruceLogZ, allPlaced);

        // 5. Interior Wood-Processing Saw-Benches, Chute Feed Tables & 6 Tracked Objective Machinery Blocks
        BlockState sawEast = Blocks.STONECUTTER.defaultBlockState().setValue(StonecutterBlock.FACING, Direction.EAST);
        BlockState sawSouth = Blocks.STONECUTTER.defaultBlockState().setValue(StonecutterBlock.FACING, Direction.SOUTH);
        BlockState sawWest = Blocks.STONECUTTER.defaultBlockState().setValue(StonecutterBlock.FACING, Direction.WEST);
        BlockState blastSouth = Blocks.BLAST_FURNACE.defaultBlockState().setValue(BlastFurnaceBlock.FACING, Direction.SOUTH);
        BlockState smokerWest = Blocks.SMOKER.defaultBlockState().setValue(SmokerBlock.FACING, Direction.WEST);

        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 3, by + 1, bz + 2), polishedAndesite, allPlaced);
        BlockPos saw1 = new BlockPos(bx - 3, by + 1, bz + 1).immutable();
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, saw1, sawEast, allPlaced);
        woodProcessingPositions.add(saw1);

        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 2, by + 1, bz + 1), smoothStone, allPlaced);
        BlockPos drive2 = new BlockPos(bx - 2, by + 1, bz).immutable();
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, drive2, blastSouth, allPlaced);
        woodProcessingPositions.add(drive2);

        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 3, by + 1, bz - 1), sprucePlanks, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 3, by + 2, bz - 1), spruceLogX, allPlaced);
        BlockPos saw3 = new BlockPos(bx - 3, by + 1, bz - 2).immutable();
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, saw3, sawSouth, allPlaced);
        woodProcessingPositions.add(saw3);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 3, by + 1, bz - 4), spruceLogY, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 3, by + 2, bz - 4), spruceLogY, allPlaced);

        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 1, by + 1, bz - 4), polishedAndesite, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 1, by + 2, bz - 4), spruceLogZ, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx, by + 1, bz - 4), polishedAndesite, allPlaced);
        BlockPos saw4 = new BlockPos(bx - 1, by + 1, bz - 3).immutable();
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, saw4, sawSouth, allPlaced);
        woodProcessingPositions.add(saw4);

        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz - 3), smokerWest, allPlaced);
        BlockPos bench5 = new BlockPos(bx + 2, by + 1, bz - 3).immutable();
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, bench5, Blocks.CRAFTING_TABLE.defaultBlockState(), allPlaced);
        woodProcessingPositions.add(bench5);

        BlockPos saw6 = new BlockPos(bx + 3, by + 1, bz - 2).immutable();
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, saw6, sawWest, allPlaced);
        woodProcessingPositions.add(saw6);

        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz - 1), sprucePlanks, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 3, by + 2, bz - 1), spruceLogX, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz), Blocks.FLETCHING_TABLE.defaultBlockState(), allPlaced);

        // 2 Stocked Lumber Reward Chests on the front-right interior bay
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz + 1), sprucePlanks, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz + 2), sprucePlanks, allPlaced);
        BlockPos chest1Pos = new BlockPos(bx + 2, by + 1, bz + 1).immutable();
        BlockPos chest2Pos = new BlockPos(bx + 2, by + 1, bz + 2).immutable();
        BlockState chest1State = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.WEST)
                .setValue(ChestBlock.TYPE, ChestType.LEFT);
        BlockState chest2State = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.WEST)
                .setValue(ChestBlock.TYPE, ChestType.RIGHT);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, chest1Pos, chest1State, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, chest2Pos, chest2State, allPlaced);
        chestPositions.add(chest1Pos);
        chestPositions.add(chest2Pos);
        fillLoggingDepotChests(level, chest1Pos, chest2Pos);

        // 6. Three Exterior Fenced Log Holders / Stacked Timber Racks
        for (int x = -9; x <= -8; x++) {
            for (int z = 2; z <= 4; z++) {
                for (int y = 1; y <= 2; y++) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + x, by + y, bz + z), spruceLogZ, allPlaced);
                }
            }
        }
        for (int z : new int[]{2, 4}) {
            for (int y = 1; y <= 2; y++) {
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 10, by + y, bz + z), spruceFence, allPlaced);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx - 7, by + y, bz + z), spruceFence, allPlaced);
            }
        }

        for (int x = -9; x <= -7; x++) {
            for (int z = -3; z <= -2; z++) {
                for (int y = 1; y <= 2; y++) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + x, by + y, bz + z), spruceLogX, allPlaced);
                }
            }
        }
        for (int x : new int[]{-9, -7}) {
            for (int y = 1; y <= 2; y++) {
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + x, by + y, bz - 4), spruceFence, allPlaced);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + x, by + y, bz - 1), spruceFence, allPlaced);
            }
        }

        for (int x = 7; x <= 8; x++) {
            for (int z = 0; z <= 2; z++) {
                for (int y = 1; y <= 2; y++) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + x, by + y, bz + z), spruceLogZ, allPlaced);
                }
            }
        }
        for (int z : new int[]{0, 2}) {
            for (int y = 1; y <= 2; y++) {
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 6, by + y, bz + z), spruceFence, allPlaced);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(bx + 9, by + y, bz + z), spruceFence, allPlaced);
            }
        }

        // 7. Scattered Felled Tree Stumps Across the Clearing
        int[][] stumpOffsets = {
                {-1, 8}, {1, 6}, {3, 7}, {3, 10}, {5, 8},
                {-8, 8}, {9, -3}, {-7, -6}
        };
        for (int[] offset : stumpOffsets) {
            int sx = bx + offset[0];
            int sz = bz + offset[1];
            int stumpBaseY;
            if (offset[0] >= -8 && offset[0] <= 8 && offset[1] >= 3 && offset[1] <= 10) {
                stumpBaseY = by + 1;
            } else {
                int surf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, sx, sz);
                if (surf == Integer.MIN_VALUE) {
                    surf = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sx, sz);
                }
                stumpBaseY = Math.clamp(surf, by - 4, by + 5);
                BlockPos belowStump = new BlockPos(sx, stumpBaseY - 1, sz);
                if (level.getBlockState(belowStump).isAir()) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, belowStump, coarseDirt, allPlaced);
                }
            }
            MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(sx, stumpBaseY, sz), spruceLogY, allPlaced);
        }

        List<BlockPos> woodworkerSpawns = List.of(
                new BlockPos(bx - 1, by + 1, bz - 1),
                new BlockPos(bx + 1, by + 1, bz - 2),
                new BlockPos(bx - 4, by + 1, bz + 4),
                new BlockPos(bx + 4, by + 1, bz + 4),
                new BlockPos(bx - 6, by + 1, bz + 3),
                new BlockPos(bx - 6, by + 1, bz - 2),
                new BlockPos(bx + 10, by + 1, bz + 1)
        );

        return new ForestLoggingDepotResult(
                anchor,
                woodProcessingPositions,
                chestPositions,
                woodworkerSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    public static void fillLoggingDepotChests(ServerLevel level, BlockPos chest1Pos, BlockPos chest2Pos) {
        if (chest1Pos != null && level.hasChunkAt(chest1Pos) && level.getBlockEntity(chest1Pos) instanceof ChestBlockEntity c1) {
            c1.clearContent();
            c1.setItem(0, new ItemStack(Items.SPRUCE_LOG, 64));
            c1.setItem(1, new ItemStack(Items.SPRUCE_LOG, 64));
            c1.setItem(2, new ItemStack(Items.OAK_LOG, 64));
            c1.setItem(3, new ItemStack(Items.DARK_OAK_LOG, 32));
            c1.setItem(4, new ItemStack(Items.STRIPPED_SPRUCE_LOG, 32));
            c1.setChanged();
        }
        if (chest2Pos != null && level.hasChunkAt(chest2Pos) && level.getBlockEntity(chest2Pos) instanceof ChestBlockEntity c2) {
            c2.clearContent();
            c2.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 64));
            c2.setItem(1, new ItemStack(Items.SPRUCE_PLANKS, 64));
            c2.setItem(2, new ItemStack(Items.OAK_PLANKS, 64));
            c2.setItem(3, new ItemStack(WarfrontBlocks.CURED_SIEGE_TIMBER.get(), 4));
            c2.setItem(4, new ItemStack(Items.IRON_AXE, 1));
            c2.setChanged();
        }
    }

    public record ForestHuntingStashResult(
            BlockPos anchor,
            List<BlockPos> chestPositions,
            List<BlockPos> doorGuardSpawnPositions,
            List<BlockPos> westPatrolSpawnPositions,
            List<BlockPos> eastPatrolSpawnPositions,
            List<BlockPos> allStructureBlocks
    ) {}

    private static final ResourceLocation FOREST_HUNTING_STASH_SHACK_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "forest_hunting_stash_shack");

    public static GenericStructureResult buildForestHuntingStash(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        ForestHuntingStashResult detailed = buildForestHuntingStashDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.chestPositions());
    }

    /**
     * Places a single unrotated 8x7x8 Woodland Stash shack at anchor (used by /warfront mission structure).
     */
    public static ForestHuntingStashResult buildForestHuntingStashShackSingle(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> chests = new ArrayList<>();
        placeHuntingStashShackInstance(level, anchor.getX(), anchor.getY(), anchor.getZ(),
                Rotation.NONE, 1, snapshot, allPlaced, chests, true);
        return new ForestHuntingStashResult(anchor, chests, List.of(), List.of(), List.of(), new ArrayList<>(allPlaced));
    }

    /**
     * Builds Mission 2.2 Woodland Stash (FOREST_HUNTING_STASH).
     */
    public static ForestHuntingStashResult buildForestHuntingStashDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> allChests = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        int[][] shackSpecs = new int[][] {
                { bx - 10, bz, 0 },
                { bx, bz - 10, 1 },
                { bx + 10, bz, 2 }
        };
        Rotation[] shackRotations = new Rotation[] {
                Rotation.COUNTERCLOCKWISE_90,
                Rotation.NONE,
                Rotation.CLOCKWISE_90
        };

        for (int i = 0; i < shackSpecs.length; i++) {
            int cx = shackSpecs[i][0];
            int cz = shackSpecs[i][1];
            int themeIdx = shackSpecs[i][2];

            int localSurfaceY = resolveLocalMedianSurfaceY(level, cx, cz, by, 3, 3);
            placeHuntingStashShackInstance(
                    level, cx, localSurfaceY, cz,
                    shackRotations[i], themeIdx, snapshot, allPlaced, allChests, false
            );
        }

        int[][][] pathSegments = new int[][][] {
                { { bx - 6, bz }, { bx, bz + 1 } },
                { { bx, bz - 6 }, { bx, bz + 1 } },
                { { bx + 6, bz }, { bx, bz + 1 } },
                { { bx, bz + 1 }, { bx, bz + 8 } }
        };
        for (int[][] seg : pathSegments) {
            carveHuntingStashConnectingPath(level, seg[0][0], seg[0][1], seg[1][0], seg[1][1],
                    shackSpecs, by, snapshot, allPlaced);
        }

        List<BlockPos> doorGuardSpawns = new ArrayList<>();
        int[][] rawDoorGuards = new int[][] {
                { bx - 6, bz - 2 }, { bx - 6, bz + 1 },
                { bx - 2, bz - 6 }, { bx + 1, bz - 6 },
                { bx + 5, bz - 2 }, { bx + 5, bz + 1 }
        };
        for (int[] spot : rawDoorGuards) {
            doorGuardSpawns.add(snapSpawnToBareTerrain(level, spot[0], spot[1], by));
        }

        List<BlockPos> westPatrolSpawns = new ArrayList<>();
        int[][] rawWestPatrol = new int[][] {
                { bx - 15, bz + 1 }, { bx - 16, bz + 3 }, { bx - 14, bz + 4 }
        };
        for (int[] spot : rawWestPatrol) {
            westPatrolSpawns.add(snapSpawnToBareTerrain(level, spot[0], spot[1], by));
        }

        List<BlockPos> eastPatrolSpawns = new ArrayList<>();
        int[][] rawEastPatrol = new int[][] {
                { bx + 15, bz + 1 }, { bx + 16, bz + 3 }, { bx + 14, bz + 4 }
        };
        for (int[] spot : rawEastPatrol) {
            eastPatrolSpawns.add(snapSpawnToBareTerrain(level, spot[0], spot[1], by));
        }

        return new ForestHuntingStashResult(
                anchor,
                allChests,
                doorGuardSpawns,
                westPatrolSpawns,
                eastPatrolSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    private static void placeHuntingStashShackInstance(
            ServerLevel level,
            int centerX, int surfaceY, int centerZ,
            Rotation rotation,
            int themeIndex,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            List<BlockPos> chestsOut,
            boolean skipSurroundingTreeClear
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();

        if (!skipSurroundingTreeClear) {
            for (int dx = -6; dx <= 5; dx++) {
                for (int dz = -6; dz <= 5; dz++) {
                    boolean insideShackBox = (dx >= -4 && dx <= 3 && dz >= -4 && dz <= 3);
                    for (int dy = -4; dy <= 28; dy++) {
                        BlockPos p = new BlockPos(centerX + dx, surfaceY + dy, centerZ + dz);
                        BlockState existing = level.getBlockState(p);
                        if (existing.isAir()) continue;
                        if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)
                                || (insideShackBox && dy >= 0 && dy <= 6)) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                        }
                    }
                }
            }
        }

        Optional<StructureTemplate> opt = MissionTemplatePlacer.loadTemplate(level, FOREST_HUNTING_STASH_SHACK_TEMPLATE);
        if (opt.isEmpty()) {
            return;
        }
        StructureTemplate template = opt.get();
        Vec3i size = template.getSize();
        int minX = centerX - 4;
        int baseY = surfaceY - 1;
        int minZ = centerZ - 4;
        BlockPos boxMin = new BlockPos(minX, baseY, minZ);

        MissionTemplatePlacer.recordPreExistingVolume(level, boxMin, size, snapshot);

        BlockPos rotatedOrigin = switch (rotation) {
            case NONE -> boxMin;
            case CLOCKWISE_90 -> boxMin.offset(size.getZ() - 1, 0, 0);
            case CLOCKWISE_180 -> boxMin.offset(size.getX() - 1, 0, size.getZ() - 1);
            case COUNTERCLOCKWISE_90 -> boxMin.offset(0, 0, size.getX() - 1);
        };
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(rotation)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(true);

        boolean ok = template.placeInWorld(level, rotatedOrigin, BlockPos.ZERO, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!ok) {
            Warfront.LOGGER.error("[Warfront] Failed to place woodland stash shack template at {}", boxMin);
            return;
        }

        List<BlockPos> localChests = new ArrayList<>();
        for (int dx = 0; dx < size.getX(); dx++) {
            for (int dy = 0; dy < size.getY(); dy++) {
                for (int dz = 0; dz < size.getZ(); dz++) {
                    BlockPos p = boxMin.offset(dx, dy, dz);
                    BlockState placedState = level.getBlockState(p);
                    if (!placedState.isAir()) {
                        BlockPos imm = p.immutable();
                        allPlaced.add(imm);
                        if (snapshot != null) {
                            snapshot.recordOriginalState(imm, air);
                        }
                        if (dy == 0) {
                            MissionTemplatePlacer.buildTowerFoundationColumn(level, imm.getX(), imm.getZ(), baseY - 1, cobble, stoneBricks, allPlaced, snapshot);
                        }
                        if (placedState.is(Blocks.CHEST)) {
                            localChests.add(imm);
                            chestsOut.add(imm);
                        }
                    }
                }
            }
        }
        fillHuntingStashShackChests(level, localChests, themeIndex);
    }

    private static int resolveLocalMedianSurfaceY(ServerLevel level, int cx, int cz, int anchorY, int rx, int rz) {
        int[] ys = new int[9];
        int count = 0;
        for (int dx : new int[]{-rx, 0, rx}) {
            for (int dz : new int[]{-rz, 0, rz}) {
                int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, cx + dx, cz + dz);
                if (y != Integer.MIN_VALUE) {
                    ys[count++] = y;
                }
            }
        }
        if (count == 0) {
            return anchorY;
        }
        Arrays.sort(ys, 0, count);
        int median = ys[count / 2];
        return Math.clamp(median, anchorY - 3, anchorY + 3);
    }

    private static BlockPos snapSpawnToBareTerrain(ServerLevel level, int x, int z, int fallbackY) {
        int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, x, z);
        int clampedY = (y == Integer.MIN_VALUE) ? fallbackY : Math.clamp(y, fallbackY - 4, fallbackY + 4);
        return new BlockPos(x, clampedY, z).immutable();
    }

    private static void carveHuntingStashConnectingPath(
            ServerLevel level,
            int x0, int z0, int x1, int z1,
            int[][] shackSpecs,
            int anchorY,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        int steps = Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0)) * 2 + 2;
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState dirtPath = Blocks.DIRT_PATH.defaultBlockState();
        BlockState coarseDirt = Blocks.COARSE_DIRT.defaultBlockState();
        BlockState mossyCobble = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        Set<Long> visitedCols = new HashSet<>();

        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int cx = (int) Math.round(x0 + (x1 - x0) * t);
            int cz = (int) Math.round(z0 + (z1 - z0) * t);

            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (Math.abs(ox) + Math.abs(oz) > 1) continue;
                    int px = cx + ox;
                    int pz = cz + oz;
                    long key = ChunkPos.asLong(px, pz);
                    if (!visitedCols.add(key)) continue;

                    boolean insideAnyShack = false;
                    for (int[] spec : shackSpecs) {
                        int sx = spec[0];
                        int sz = spec[1];
                        if (px >= sx - 4 && px <= sx + 3 && pz >= sz - 4 && pz <= sz + 3) {
                            insideAnyShack = true;
                            break;
                        }
                    }
                    if (insideAnyShack) continue;

                    int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, px, pz);
                    if (surfY == Integer.MIN_VALUE || Math.abs(surfY - anchorY) > 6) continue;

                    for (int cy = surfY; cy <= surfY + 5; cy++) {
                        BlockPos abovePos = new BlockPos(px, cy, pz);
                        BlockState st = level.getBlockState(abovePos);
                        if (!st.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(st)) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, abovePos, air, allPlaced);
                        }
                    }

                    BlockPos groundPos = new BlockPos(px, surfY - 1, pz);
                    BlockState ground = level.getBlockState(groundPos);
                    if ((ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.DIRT) || ground.is(Blocks.PODZOL)
                            || ground.is(Blocks.COARSE_DIRT) || ground.is(Blocks.ROOTED_DIRT) || ground.is(Blocks.MYCELIUM))
                            && level.getBlockState(groundPos.above()).isAir()) {
                        int h = Math.abs((px * 73856093) ^ (pz * 19349663));
                        BlockState pathBlock = (h % 10 == 0) ? mossyCobble : ((h % 4 == 0) ? coarseDirt : dirtPath);
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, groundPos, pathBlock, allPlaced);
                    }
                }
            }
        }
    }

    public static void fillHuntingStashShackChests(ServerLevel level, List<BlockPos> chestPositions, int themeIndex) {
        if (chestPositions == null || chestPositions.isEmpty()) return;
        for (int idx = 0; idx < chestPositions.size(); idx++) {
            BlockPos chestPos = chestPositions.get(idx);
            if (chestPos == null || !level.hasChunkAt(chestPos)
                    || !(level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest)) {
                continue;
            }
            chest.clearContent();
            if (themeIndex == 0) {
                chest.setItem(0, new ItemStack(Items.EMERALD, 3 + (idx % 4)));
                chest.setItem(1, new ItemStack(Items.GOLD_INGOT, 2 + (idx % 3)));
                chest.setItem(2, new ItemStack(Items.IRON_INGOT, 4 + (idx % 4)));
                chest.setItem(3, new ItemStack(idx % 2 == 0 ? Items.LAPIS_LAZULI : Items.REDSTONE, 6));
                if (idx % 3 == 0) {
                    chest.setItem(4, new ItemStack(Items.EXPERIENCE_BOTTLE, 3));
                }
                if (idx == 0) {
                    chest.setItem(5, new ItemStack(Items.DIAMOND, 1));
                } else if (idx == 4) {
                    chest.setItem(5, new ItemStack(Items.GOLDEN_APPLE, 1));
                }
            } else if (themeIndex == 1) {
                chest.setItem(0, new ItemStack(Items.ARROW, 12 + (idx % 3) * 4));
                if (idx % 4 == 0) chest.setItem(1, new ItemStack(Items.CROSSBOW, 1));
                else if (idx % 4 == 1) chest.setItem(1, new ItemStack(Items.BOW, 1));
                else if (idx % 4 == 2) chest.setItem(1, new ItemStack(Items.IRON_SWORD, 1));
                else chest.setItem(1, new ItemStack(Items.IRON_AXE, 1));
                if (idx == 2 || idx == 6) chest.setItem(2, new ItemStack(Items.SHIELD, 1));
                if (idx % 2 == 1) chest.setItem(3, new ItemStack(Items.SPECTRAL_ARROW, 6));
                if (idx == 0 || idx == 4) chest.setItem(4, new ItemStack(WarfrontBlocks.GIANT_BOLT_BUNDLE.get(), 1));
            } else {
                chest.setItem(0, new ItemStack(idx % 2 == 0 ? Items.SPRUCE_LOG : Items.OAK_LOG, 16 + (idx % 3) * 8));
                chest.setItem(1, new ItemStack(Items.SPRUCE_PLANKS, 24));
                chest.setItem(2, new ItemStack(idx % 2 == 0 ? Items.COBBLESTONE : Items.STONE_BRICKS, 24));
                chest.setItem(3, new ItemStack(Items.SPRUCE_FENCE, 8));
                chest.setItem(4, new ItemStack(Items.TORCH, 8));
                if (idx == 0 || idx == 4) chest.setItem(5, new ItemStack(WarfrontBlocks.CURED_SIEGE_TIMBER.get(), 2));
            }
            chest.setChanged();
        }
    }

    public static GenericStructureResult buildForestCanopyBlinds(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState log = Blocks.DARK_OAK_LOG.defaultBlockState();
        BlockState planks = Blocks.DARK_OAK_PLANKS.defaultBlockState();
        BlockState fence = Blocks.DARK_OAK_FENCE.defaultBlockState();
        BlockState core = WarfrontBlocks.MISSION_TARGET_CORE.get().defaultBlockState();

        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                MissionTemplatePlacer.buildFoundationColumn(level, bx + x, bz + z, by - 1, planks, placed, snapshot);
                for (int y = 0; y <= 7; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, planks, 3);
                placed.add(fl);
                if (Math.abs(x) == 5 || Math.abs(z) == 5) {
                    BlockPos p = new BlockPos(bx + x, by + 1, bz + z);
                    snapshot.setBlock(level, p, fence, 3);
                    placed.add(p);
                }
            }
        }

        int[][] towerOffsets = {{-3, -3}, {3, 3}};
        for (int[] off : towerOffsets) {
            int tx = bx + off[0];
            int tz = bz + off[1];
            for (int y = 1; y <= 4; y++) {
                BlockPos pillar = new BlockPos(tx, by + y, tz);
                snapshot.setBlock(level, pillar, log, 3);
                placed.add(pillar);
            }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos plat = new BlockPos(tx + dx, by + 4, tz + dz);
                    snapshot.setBlock(level, plat, planks, 3);
                    placed.add(plat);
                }
            }
        }

        BlockPos cPos = new BlockPos(bx, by + 1, bz);
        snapshot.setBlock(level, cPos, core, 3);
        placed.add(cPos);
        targets.add(cPos);

        return new GenericStructureResult(placed, targets);
    }
}
