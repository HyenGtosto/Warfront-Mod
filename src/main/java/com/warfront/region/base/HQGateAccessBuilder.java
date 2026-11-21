package com.warfront.region.base;

import com.warfront.region.base.HQLayoutGeometry.HQGate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Adaptive HQ perimeter terracing, gate-origin stepped carving, 90-degree corner stair planning,
 * and built-stair waypoint tracing for HQ ground patrol squads.
 */
public final class HQGateAccessBuilder {

    static final int SET_BLOCK_FLAGS = Block.UPDATE_CLIENTS;
    private static final int GATE_APRON_DEPTH = 3;
    private static final int GATE_HALF_WIDTH = 2;
    private static final int GATE_TERRACE_STEPS = 16;
    private static final int WOOD_LEAF_CLEAR_RADIUS = 2;
    private static final int MAX_RELIABLE_STAIR_DROP = 16;
    private static final int MAX_SIDE_WALK_SCAN = 68;
    private static final int RUNOUT_PROBE_LENGTH = 4;
    private static final int STAIR_WAYPOINT_STRIDE = 8;

    private enum GateAccessCase {
        NONE,
        CASE_1_DIRECT_STAIRS,
        CASE_2_END_WALKWAY,
        CASE_3_CORNER_WRAP
    }

    private record StairEvaluation(
            boolean valid,
            boolean directLand,
            boolean hasCliffEdge,
            int steps,
            double penalty
    ) {}

    private record GateAccessPlan(
            GateAccessCase accessCase,
            Direction chosenSide,
            int cornerDist,
            int endWalkEndLat,
            int sideWalkEndBack,
            int stairSteps,
            boolean directLand,
            double penalty
    ) {}

    private HQGateAccessBuilder() {
    }

    public static void applyPerimeterTerracingAndGateStairs(
            ServerLevel level,
            BlockPos anchor,
            int baseY,
            boolean isEastWest,
            int minX, int maxX, int minZ, int maxZ,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        if (pristineCollector == null) {
            clearPerimeterWoodAndLeaves(level, baseY, minX, maxX, minZ, maxZ);
            for (HQGate gate : HQLayoutGeometry.getHQGates(anchor, baseY, isEastWest)) {
                clearGateOriginSteppedCarving(level, gate, baseY, minX, maxX, minZ, maxZ);
            }
        }
        generateAdaptiveStairs(level, anchor, baseY, isEastWest, minX, maxX, minZ, maxZ, pristineCollector);
    }

    public static void generateAdaptiveStairs(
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

    private static void generateAdaptiveStairs(
            ServerLevel level,
            BlockPos anchor,
            int baseY,
            boolean isEastWest,
            int minX, int maxX, int minZ, int maxZ,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        List<HQGate> gates = HQLayoutGeometry.getHQGates(anchor, baseY, isEastWest);
        for (HQGate gate : gates) {
            buildAdaptiveStairsForGate(level, gate, baseY, minX, maxX, minZ, maxZ, pristineCollector);
        }
    }

    private static void clearPerimeterWoodAndLeaves(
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
                int vegTopY = Math.min(worldMaxY, Math.max(surfaceY + 2, baseY + HQLayoutGeometry.HEIGHT + 6));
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

    private static void clearGateOriginSteppedCarving(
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

                if (stepOut <= GATE_APRON_DEPTH + 1 && Math.abs(lat) <= GATE_HALF_WIDTH + 1) {
                    int minFenceY = Math.max(level.getMinBuildHeight() + 1, targetFloorY - 2);
                    for (int y = targetFloorY; y >= minFenceY; y--) {
                        mpos.setY(y);
                        if (isFenceOrGateBlock(level.getBlockState(mpos))) {
                            level.setBlock(mpos, Blocks.AIR.defaultBlockState(), SET_BLOCK_FLAGS);
                        }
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
                    if (isWoodOrLeafBlock(state) || isFenceOrGateBlock(state)) {
                        level.setBlock(mpos, Blocks.AIR.defaultBlockState(), SET_BLOCK_FLAGS);
                    }
                }
            }
        }
    }

    private static boolean isWoodOrLeafBlock(@Nullable BlockState state) {
        return state != null && (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || state.is(BlockTags.WART_BLOCKS));
    }

    private static boolean isFenceOrGateBlock(@Nullable BlockState state) {
        return state != null && (state.is(BlockTags.FENCES) || state.is(BlockTags.FENCE_GATES) || state.is(BlockTags.WALLS));
    }

    private static boolean isManMadeRunoutObstacle(@Nullable BlockState state) {
        return state != null && (isFenceOrGateBlock(state)
                || state.is(BlockTags.PLANKS)
                || state.is(BlockTags.WOODEN_STAIRS)
                || state.is(BlockTags.DOORS));
    }

    private static void buildAdaptiveStairsForGate(
            ServerLevel level,
            HQGate gate,
            int baseY,
            int hqMinX, int hqMaxX, int hqMinZ, int hqMaxZ,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        BlockPos threshold = gate.thresholdCenter();
        Direction outward = gate.outwardDir();

        BlockPos checkPos2 = threshold.relative(outward, 2);
        BlockPos checkPos3 = threshold.relative(outward, 3);
        int exteriorGroundY = Math.min(
                getSolidTerrainSurfaceY(level, checkPos2.getX(), checkPos2.getZ(), baseY, true),
                getSolidTerrainSurfaceY(level, checkPos3.getX(), checkPos3.getZ(), baseY, true)
        );
        if (baseY - exteriorGroundY <= 1) {
            return;
        }

        GateAccessPlan plan = planGateAccess(level, gate, baseY, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
        if (plan.accessCase() == GateAccessCase.NONE || plan.chosenSide() == null) {
            return;
        }

        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        Direction chosenSide = plan.chosenSide();

        boolean fullPadPillar = (plan.accessCase() == GateAccessCase.CASE_1_DIRECT_STAIRS);
        for (int stepOut = 1; stepOut <= 3; stepOut++) {
            for (int lat = -1; lat <= 1; lat++) {
                BlockPos padPos = threshold.relative(outward, stepOut).relative(chosenSide, lat);
                placeDeckColumn(level, padPos, baseY, cobble, fullPadPillar,
                        hqMinX, hqMaxX, hqMinZ, hqMaxZ, pristineCollector);
            }
        }

        if (plan.accessCase() == GateAccessCase.CASE_1_DIRECT_STAIRS) {
            BlockPos stairOrigin = threshold.relative(outward, 2).relative(chosenSide, 1);
            buildStairFlight(level, stairOrigin, outward, chosenSide, baseY, plan.stairSteps(),
                    hqMinX, hqMaxX, hqMinZ, hqMaxZ, pristineCollector);
            return;
        }

        if (plan.accessCase() == GateAccessCase.CASE_2_END_WALKWAY) {
            for (int lat = 2; lat <= plan.endWalkEndLat(); lat++) {
                for (int stepOut = 1; stepOut <= 3; stepOut++) {
                    BlockPos walkPos = threshold.relative(outward, stepOut).relative(chosenSide, lat);
                    placeDeckColumn(level, walkPos, baseY, cobble, false,
                            hqMinX, hqMaxX, hqMinZ, hqMaxZ, pristineCollector);
                }
            }
            if (!plan.directLand() && plan.stairSteps() > 0) {
                BlockPos stairOrigin = threshold.relative(outward, 2).relative(chosenSide, plan.endWalkEndLat());
                buildStairFlight(level, stairOrigin, outward, chosenSide, baseY, plan.stairSteps(),
                        hqMinX, hqMaxX, hqMinZ, hqMaxZ, pristineCollector);
            }
            return;
        }

        int cornerDist = plan.cornerDist();
        for (int lat = 2; lat <= cornerDist; lat++) {
            for (int stepOut = 1; stepOut <= 3; stepOut++) {
                BlockPos walkPos = threshold.relative(outward, stepOut).relative(chosenSide, lat);
                placeDeckColumn(level, walkPos, baseY, cobble, false,
                        hqMinX, hqMaxX, hqMinZ, hqMaxZ, pristineCollector);
            }
        }

        for (int lat = cornerDist + 1; lat <= cornerDist + 3; lat++) {
            for (int stepOut = 1; stepOut <= 3; stepOut++) {
                BlockPos cornerPos = threshold.relative(outward, stepOut).relative(chosenSide, lat);
                placeDeckColumn(level, cornerPos, baseY, cobble, true,
                        hqMinX, hqMaxX, hqMinZ, hqMaxZ, pristineCollector);
            }
        }

        Direction backDir = outward.getOpposite();
        int cornerBandCenterLat = cornerDist + 2;
        for (int b = 1; b <= plan.sideWalkEndBack(); b++) {
            for (int lat = cornerBandCenterLat - 1; lat <= cornerBandCenterLat + 1; lat++) {
                BlockPos sideWalkPos = threshold.relative(outward, 1).relative(backDir, b).relative(chosenSide, lat);
                placeDeckColumn(level, sideWalkPos, baseY, cobble, false,
                        hqMinX, hqMaxX, hqMinZ, hqMaxZ, pristineCollector);
            }
        }

        if (!plan.directLand() && plan.stairSteps() > 0) {
            BlockPos stairOrigin = threshold.relative(outward, 1)
                    .relative(backDir, plan.sideWalkEndBack())
                    .relative(chosenSide, cornerBandCenterLat);
            buildStairFlight(level, stairOrigin, chosenSide, backDir, baseY, plan.stairSteps(),
                    hqMinX, hqMaxX, hqMinZ, hqMaxZ, pristineCollector);
        }
    }

    private static GateAccessPlan planGateAccess(
            ServerLevel level,
            HQGate gate,
            int baseY,
            int hqMinX, int hqMaxX, int hqMinZ, int hqMaxZ
    ) {
        BlockPos threshold = gate.thresholdCenter();
        Direction outward = gate.outwardDir();
        Direction[] sides = { gate.leftDir(), gate.rightDir() };

        GateAccessPlan bestCase1 = null;
        for (Direction side : sides) {
            int cornerDist = getEndWallCornerDistance(gate, side, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
            int maxDirectSteps = Math.min(MAX_RELIABLE_STAIR_DROP, Math.max(1, cornerDist - 1));
            BlockPos startEdgeCenter = threshold.relative(outward, 2).relative(side, 1);
            StairEvaluation eval = evaluateCandidateAtOrigin(level, startEdgeCenter, outward, side, baseY, maxDirectSteps, 0.0, false);
            if (eval.valid() && !eval.directLand() && !eval.hasCliffEdge()) {
                GateAccessPlan cand = new GateAccessPlan(
                        GateAccessCase.CASE_1_DIRECT_STAIRS, side, cornerDist,
                        1, 0, eval.steps(), false, eval.penalty());
                if (bestCase1 == null || cand.penalty() < bestCase1.penalty()) {
                    bestCase1 = cand;
                }
            }
        }
        if (bestCase1 != null) {
            return bestCase1;
        }

        GateAccessPlan bestCase2 = null;
        for (Direction side : sides) {
            int cornerDist = getEndWallCornerDistance(gate, side, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
            for (int walkLat = 2; walkLat <= cornerDist; walkLat++) {
                int remainingEdge = (cornerDist + 3) - walkLat;
                int maxStepsHere = Math.min(MAX_RELIABLE_STAIR_DROP, Math.max(0, remainingEdge));
                BlockPos edgeCenter = threshold.relative(outward, 2).relative(side, walkLat);
                StairEvaluation eval = evaluateCandidateAtOrigin(level, edgeCenter, outward, side, baseY, maxStepsHere, walkLat, true);
                if (eval.valid() && !eval.hasCliffEdge()) {
                    GateAccessPlan cand = new GateAccessPlan(
                            GateAccessCase.CASE_2_END_WALKWAY, side, cornerDist,
                            walkLat, 0, eval.steps(), eval.directLand(), eval.penalty());
                    if (bestCase2 == null || cand.penalty() < bestCase2.penalty()) {
                        bestCase2 = cand;
                    }
                }
            }
        }
        if (bestCase2 != null) {
            return bestCase2;
        }

        Direction backDir = outward.getOpposite();
        GateAccessPlan bestCase3Clean = null;
        GateAccessPlan bestCase3Fallback = null;

        for (Direction side : sides) {
            int cornerDist = getEndWallCornerDistance(gate, side, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
            int cornerBandCenterLat = cornerDist + 2;
            for (int backStep = 1; backStep <= MAX_SIDE_WALK_SCAN; backStep++) {
                double totalWalkLen = cornerDist + 3.0 + backStep;
                BlockPos sideEdgeCenter = threshold.relative(outward, 1)
                        .relative(backDir, backStep)
                        .relative(side, cornerBandCenterLat);

                StairEvaluation eval = evaluateCandidateAtOrigin(
                        level, sideEdgeCenter, side, backDir, baseY, MAX_RELIABLE_STAIR_DROP, totalWalkLen, true);
                if (eval.valid() && !eval.hasCliffEdge()) {
                    GateAccessPlan cand = new GateAccessPlan(
                            GateAccessCase.CASE_3_CORNER_WRAP, side, cornerDist,
                            cornerDist, backStep, eval.steps(), eval.directLand(), eval.penalty());
                    if (bestCase3Clean == null || cand.penalty() < bestCase3Clean.penalty()) {
                        bestCase3Clean = cand;
                    }
                }

                StairEvaluation fbEval = evaluateCandidateAtOrigin(
                        level, sideEdgeCenter, side, backDir, baseY, HQLayoutGeometry.MAX_FOUNDATION_DEPTH, totalWalkLen, true);
                if (fbEval.valid()) {
                    GateAccessPlan cand = new GateAccessPlan(
                            GateAccessCase.CASE_3_CORNER_WRAP, side, cornerDist,
                            cornerDist, backStep, fbEval.steps(), fbEval.directLand(), fbEval.penalty());
                    if (bestCase3Fallback == null || cand.penalty() < bestCase3Fallback.penalty()) {
                        bestCase3Fallback = cand;
                    }
                }
            }
        }

        if (bestCase3Clean != null) {
            return bestCase3Clean;
        }
        if (bestCase3Fallback != null) {
            return bestCase3Fallback;
        }

        Direction defaultSide = sides[0];
        return new GateAccessPlan(GateAccessCase.CASE_3_CORNER_WRAP, defaultSide,
                getEndWallCornerDistance(gate, defaultSide, hqMinX, hqMaxX, hqMinZ, hqMaxZ),
                25, 16, 0, true, Double.MAX_VALUE);
    }

    private static StairEvaluation evaluateCandidateAtOrigin(
            ServerLevel level,
            BlockPos lastDeckCenter,
            Direction widthAxis,
            Direction descentDir,
            int baseY,
            int maxStairSteps,
            double walkLen,
            boolean allowDirectLand
    ) {
        if (!level.hasChunkAt(lastDeckCenter)) {
            return new StairEvaluation(false, false, true, 0, Double.MAX_VALUE);
        }

        if (allowDirectLand) {
            BlockPos nextCenter = lastDeckCenter.relative(descentDir, 1);
            if (level.hasChunkAt(nextCenter)) {
                int minG = Integer.MAX_VALUE;
                int maxG = Integer.MIN_VALUE;
                boolean loaded = true;
                for (int w = -1; w <= 1; w++) {
                    BlockPos col = nextCenter.relative(widthAxis, w);
                    if (!level.hasChunkAt(col)) {
                        loaded = false;
                        break;
                    }
                    int gy = getSolidTerrainSurfaceY(level, col.getX(), col.getZ(), baseY, true);
                    minG = Math.min(minG, gy);
                    maxG = Math.max(maxG, gy);
                }
                if (loaded && minG >= baseY - 1 && maxG <= baseY + 1) {
                    return scoreRunoutLanding(level, nextCenter, widthAxis, descentDir, baseY, 0, maxG - minG, walkLen, true);
                }
            }
        }

        if (maxStairSteps <= 0) {
            return new StairEvaluation(false, false, true, 0, Double.MAX_VALUE);
        }

        for (int s = 1; s <= maxStairSteps; s++) {
            int stepY = baseY - s;
            BlockPos rowCenter = lastDeckCenter.relative(descentDir, s);
            int minG = Integer.MAX_VALUE;
            int maxG = Integer.MIN_VALUE;
            boolean allGrounded = true;

            for (int w = -1; w <= 1; w++) {
                BlockPos col = rowCenter.relative(widthAxis, w);
                if (!level.hasChunkAt(col)) {
                    return new StairEvaluation(false, false, true, 0, Double.MAX_VALUE);
                }
                int gy = getSolidTerrainSurfaceY(level, col.getX(), col.getZ(), stepY, true);
                minG = Math.min(minG, gy);
                maxG = Math.max(maxG, gy);
                if (stepY > gy) {
                    allGrounded = false;
                }
            }

            if (allGrounded) {
                return scoreRunoutLanding(level, rowCenter, widthAxis, descentDir, stepY, s, maxG - minG, walkLen, false);
            }
        }

        return new StairEvaluation(false, false, true, 0, Double.MAX_VALUE);
    }

    private static StairEvaluation scoreRunoutLanding(
            ServerLevel level,
            BlockPos footCenter,
            Direction widthAxis,
            Direction descentDir,
            int footY,
            int stairSteps,
            int treadMismatch,
            double walkLen,
            boolean directLand
    ) {
        int minRunoutY = Integer.MAX_VALUE;
        int maxRunoutY = Integer.MIN_VALUE;
        int liquidCount = 0;
        int manMadeCount = 0;

        for (int f = 1; f <= RUNOUT_PROBE_LENGTH; f++) {
            for (int w = -1; w <= 1; w++) {
                BlockPos probe = footCenter.relative(descentDir, f).relative(widthAxis, w);
                if (!level.hasChunkAt(probe)) {
                    return new StairEvaluation(false, directLand, true, stairSteps, Double.MAX_VALUE);
                }
                int gy = getSolidTerrainSurfaceY(level, probe.getX(), probe.getZ(), footY + 3, true);
                minRunoutY = Math.min(minRunoutY, gy);
                maxRunoutY = Math.max(maxRunoutY, gy);

                BlockPos surfCheck = new BlockPos(probe.getX(), gy + 1, probe.getZ());
                BlockPos groundCheck = new BlockPos(probe.getX(), gy, probe.getZ());
                if (!level.getBlockState(surfCheck).getFluidState().isEmpty()
                        || !level.getBlockState(groundCheck).getFluidState().isEmpty()) {
                    liquidCount++;
                }
                if (isManMadeRunoutObstacle(level.getBlockState(surfCheck))
                        || isManMadeRunoutObstacle(level.getBlockState(groundCheck))
                        || isManMadeRunoutObstacle(level.getBlockState(surfCheck.above()))) {
                    manMadeCount++;
                }
            }
        }

        int maxDropPastFoot = Math.max(0, footY - minRunoutY);
        int maxRisePastFoot = Math.max(0, maxRunoutY - footY);
        int runoutRelief = Math.max(0, maxRunoutY - minRunoutY);
        boolean hasCliffEdge = maxDropPastFoot >= 3 || maxRisePastFoot >= 4
                || liquidCount > 3 || treadMismatch >= 3 || manMadeCount >= 2;

        double penalty = maxDropPastFoot * 40.0
                + runoutRelief * 15.0
                + treadMismatch * 25.0
                + liquidCount * 30.0
                + manMadeCount * 80.0
                + stairSteps * 3.0
                + walkLen * 1.5;

        return new StairEvaluation(true, directLand, hasCliffEdge, stairSteps, penalty);
    }

    private static int getEndWallCornerDistance(HQGate gate, Direction side, int hqMinX, int hqMaxX, int hqMinZ, int hqMaxZ) {
        BlockPos t = gate.thresholdCenter();
        return switch (side) {
            case SOUTH -> hqMaxZ - t.getZ();
            case NORTH -> t.getZ() - hqMinZ;
            case EAST -> hqMaxX - t.getX();
            case WEST -> t.getX() - hqMinX;
            default -> 25;
        };
    }

    private static void placeDeckColumn(
            ServerLevel level,
            BlockPos deckPos,
            int baseY,
            BlockState cobble,
            boolean fullPillar,
            int hqMinX, int hqMaxX, int hqMinZ, int hqMaxZ,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        if (pristineCollector == null && !level.hasChunkAt(deckPos)) {
            return;
        }
        setBlockOrCollect(level, deckPos, cobble, pristineCollector);
        clearWalkableHeadroom(level, deckPos.getX(), deckPos.getZ(), baseY, pristineCollector);
        if (pristineCollector == null) {
            clearWoodAndLeavesAroundStairColumn(level, deckPos.getX(), deckPos.getZ(), baseY, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
        }

        if (fullPillar) {
            for (int depth = 1; depth <= HQLayoutGeometry.MAX_FOUNDATION_DEPTH; depth++) {
                int downY = baseY - depth;
                if (downY < level.getMinBuildHeight() + 2) break;
                BlockPos fPos = new BlockPos(deckPos.getX(), downY, deckPos.getZ());
                if (HQLayoutGeometry.isLandfillPenetrable(level.getBlockState(fPos))) {
                    setBlockOrCollect(level, fPos, cobble, pristineCollector);
                } else {
                    break;
                }
            }
        } else {
            BlockPos underside = deckPos.below(1);
            if (underside.getY() >= level.getMinBuildHeight() + 2 && HQLayoutGeometry.isLandfillPenetrable(level.getBlockState(underside))) {
                setBlockOrCollect(level, underside, cobble, pristineCollector);
            }
        }
    }

    private static void buildStairFlight(
            ServerLevel level,
            BlockPos lastDeckCenter,
            Direction widthAxis,
            Direction descentDir,
            int baseY,
            int steps,
            int hqMinX, int hqMaxX, int hqMinZ, int hqMaxZ,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stairs = Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, descentDir.getOpposite());

        for (int s = 1; s <= steps; s++) {
            int stepY = baseY - s;
            boolean allTreadsGrounded = true;

            for (int w = -1; w <= 1; w++) {
                BlockPos treadPos = lastDeckCenter.relative(descentDir, s).relative(widthAxis, w);
                if (pristineCollector == null && !level.hasChunkAt(treadPos)) {
                    continue;
                }
                int groundY = getSolidTerrainSurfaceY(level, treadPos.getX(), treadPos.getZ(), stepY, true);

                if (stepY > groundY) {
                    allTreadsGrounded = false;
                    BlockPos stairPos = new BlockPos(treadPos.getX(), stepY, treadPos.getZ());
                    setBlockOrCollect(level, stairPos, stairs, pristineCollector);
                    setBlockOrCollect(level, stairPos.below(1), cobble, pristineCollector);
                    clearWalkableHeadroom(level, stairPos.getX(), stairPos.getZ(), stepY, pristineCollector);
                    if (pristineCollector == null) {
                        clearWoodAndLeavesAroundStairColumn(level, stairPos.getX(), stairPos.getZ(), stepY, hqMinX, hqMaxX, hqMinZ, hqMaxZ);
                    }
                } else if (stepY == groundY || stepY == groundY + 1) {
                    BlockPos transitionPos = new BlockPos(treadPos.getX(), stepY, treadPos.getZ());
                    setBlockOrCollect(level, transitionPos, cobble, pristineCollector);
                    clearWalkableHeadroom(level, transitionPos.getX(), transitionPos.getZ(), stepY, pristineCollector);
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

    private static void clearWalkableHeadroom(
            @Nullable ServerLevel level,
            int x, int z,
            int floorY,
            @Nullable Map<BlockPos, BlockState> pristineCollector
    ) {
        if (level == null || pristineCollector != null) {
            return;
        }
        int surfaceY = Math.max(
                level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z),
                level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z)
        );
        int clearTopY = Math.min(level.getMaxBuildHeight() - 1, Math.max(surfaceY + 1, floorY + 5));
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos(x, floorY + 1, z);
        for (int y = floorY + 1; y <= clearTopY; y++) {
            mpos.setY(y);
            BlockState state = level.getBlockState(mpos);
            if (!state.isAir() && (state.getFluidState().isEmpty() || isWoodOrLeafBlock(state))) {
                level.setBlock(mpos, Blocks.AIR.defaultBlockState(), SET_BLOCK_FLAGS);
            }
        }
    }

    /**
     * Traces the actual built cobblestone landing, 3-wide end/side walkways, 90-degree corner turn,
     * and descending stairs in the world so HQ squads walk cleanly from solid ground up to the gate.
     */
    public static List<BlockPos> getGateAccessWaypoints(ServerLevel level, BlockPos anchor, HQGate gate) {
        int baseY = anchor.getY();
        BlockPos threshold = gate.thresholdCenter();
        Direction outward = gate.outwardDir();
        Direction left = gate.leftDir();
        Direction right = gate.rightDir();

        BlockPos padCenter = new BlockPos(
                threshold.getX() + outward.getStepX() * 2,
                baseY,
                threshold.getZ() + outward.getStepZ() * 2
        );

        if (level == null || !level.hasChunkAt(padCenter) || !level.getBlockState(padCenter).is(Blocks.COBBLESTONE)) {
            BlockPos groundApproach = threshold.relative(outward, 4);
            int groundY = getSolidTerrainSurfaceY(level, groundApproach.getX(), groundApproach.getZ(), baseY + 4);
            return List.of(new BlockPos(groundApproach.getX(), groundY + 1, groundApproach.getZ()));
        }

        Direction activeSide = null;
        boolean immediateStairs = false;
        for (Direction side : new Direction[]{left, right}) {
            BlockPos probe = padCenter.relative(side, 2);
            if (!level.hasChunkAt(probe)) continue;
            if (level.getBlockState(probe.below(1)).getBlock() instanceof StairBlock) {
                activeSide = side;
                immediateStairs = true;
                break;
            }
            if (level.getBlockState(probe).is(Blocks.COBBLESTONE)) {
                activeSide = side;
                immediateStairs = false;
                break;
            }
        }

        if (activeSide == null) {
            return List.of(padCenter.above(1));
        }

        List<BlockPos> gateToGround = new ArrayList<>();
        gateToGround.add(padCenter.above(1));

        if (immediateStairs) {
            traceBuiltStairsToGround(level, padCenter.relative(activeSide, 1), activeSide, baseY, gateToGround);
        } else {
            BlockPos lastEmitted = padCenter.above(1);
            int d = 2;
            boolean finished = false;
            while (d <= 40 && !finished) {
                BlockPos cur = padCenter.relative(activeSide, d);
                if (!level.hasChunkAt(cur)) break;

                if (level.getBlockState(cur.below(1)).getBlock() instanceof StairBlock) {
                    BlockPos topOfStairs = cur.relative(activeSide.getOpposite(), 1);
                    if (lastEmitted.distManhattan(topOfStairs.above(1)) >= 3) {
                        gateToGround.add(topOfStairs.above(1));
                    }
                    traceBuiltStairsToGround(level, topOfStairs, activeSide, baseY, gateToGround);
                    finished = true;
                } else if (level.getBlockState(cur).is(Blocks.COBBLESTONE)) {
                    BlockPos aheadTwo = cur.relative(activeSide, 2);
                    BlockPos backTwo = cur.relative(outward.getOpposite(), 2);
                    boolean endTerminates = !level.hasChunkAt(aheadTwo)
                            || (!level.getBlockState(aheadTwo).is(Blocks.COBBLESTONE)
                            && !(level.getBlockState(aheadTwo.below(1)).getBlock() instanceof StairBlock));
                    boolean turnsBack = level.hasChunkAt(backTwo)
                            && (level.getBlockState(backTwo).is(Blocks.COBBLESTONE)
                            || level.getBlockState(backTwo.below(1)).getBlock() instanceof StairBlock);

                    if (endTerminates && turnsBack) {
                        BlockPos cornerTop = cur.above(1);
                        gateToGround.add(cornerTop);
                        lastEmitted = cornerTop;

                        Direction backDir = outward.getOpposite();
                        for (int b = 2; b <= MAX_SIDE_WALK_SCAN + 8; b++) {
                            BlockPos sideCur = cur.relative(backDir, b);
                            if (!level.hasChunkAt(sideCur)) break;

                            if (level.getBlockState(sideCur.below(1)).getBlock() instanceof StairBlock) {
                                BlockPos sideStairTop = sideCur.relative(backDir.getOpposite(), 1);
                                if (lastEmitted.distManhattan(sideStairTop.above(1)) >= 3) {
                                    gateToGround.add(sideStairTop.above(1));
                                }
                                traceBuiltStairsToGround(level, sideStairTop, backDir, baseY, gateToGround);
                                finished = true;
                                break;
                            } else if (level.getBlockState(sideCur).is(Blocks.COBBLESTONE)) {
                                if (b % STAIR_WAYPOINT_STRIDE == 0) {
                                    BlockPos mid = sideCur.above(1);
                                    gateToGround.add(mid);
                                    lastEmitted = mid;
                                }
                            } else {
                                int gy = getSolidTerrainSurfaceY(level, sideCur.getX(), sideCur.getZ(), baseY + 3);
                                gateToGround.add(new BlockPos(sideCur.getX(), gy + 1, sideCur.getZ()));
                                finished = true;
                                break;
                            }
                        }
                        if (!finished) {
                            BlockPos endSide = cur.relative(backDir, 8);
                            int gy = getSolidTerrainSurfaceY(level, endSide.getX(), endSide.getZ(), baseY + 3);
                            gateToGround.add(new BlockPos(endSide.getX(), gy + 1, endSide.getZ()));
                            finished = true;
                        }
                    } else if (d % STAIR_WAYPOINT_STRIDE == 0) {
                        BlockPos mid = cur.above(1);
                        gateToGround.add(mid);
                        lastEmitted = mid;
                    }
                    d++;
                } else {
                    int gy = getSolidTerrainSurfaceY(level, cur.getX(), cur.getZ(), baseY + 3);
                    gateToGround.add(new BlockPos(cur.getX(), gy + 1, cur.getZ()));
                    finished = true;
                }
            }
        }

        Collections.reverse(gateToGround);
        return gateToGround;
    }

    private static void traceBuiltStairsToGround(
            ServerLevel level,
            BlockPos lastDeckEdge,
            Direction descentDir,
            int baseY,
            List<BlockPos> outGateToGround
    ) {
        int lastStepS = 0;
        int lastFloorY = baseY;
        for (int s = 1; s <= HQLayoutGeometry.MAX_FOUNDATION_DEPTH; s++) {
            int stepY = baseY - s;
            BlockPos check = lastDeckEdge.relative(descentDir, s).atY(stepY);
            if (!level.hasChunkAt(check)) break;
            BlockState state = level.getBlockState(check);
            boolean isStair = state.getBlock() instanceof StairBlock;
            boolean isBottomTransition = state.is(Blocks.COBBLESTONE) && s > 1;
            if (!isStair && !isBottomTransition) {
                break;
            }
            lastStepS = s;
            lastFloorY = stepY;
            if (isStair && s % STAIR_WAYPOINT_STRIDE == 0) {
                outGateToGround.add(check.above(1));
            }
        }

        BlockPos groundStep = lastDeckEdge.relative(descentDir, lastStepS + 2);
        int groundY = getSolidTerrainSurfaceY(level, groundStep.getX(), groundStep.getZ(), lastFloorY + 3);
        outGateToGround.add(new BlockPos(groundStep.getX(), groundY + 1, groundStep.getZ()));
    }

    public static int getSolidTerrainSurfaceY(@Nullable ServerLevel level, int x, int z, int startY) {
        return getSolidTerrainSurfaceY(level, x, z, startY, false);
    }

    public static int getSolidTerrainSurfaceY(@Nullable ServerLevel level, int x, int z, int startY, boolean ignoreFencesAndWalls) {
        if (level == null) return startY;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos(x, startY + 6, z);
        if (!level.hasChunkAt(mpos)) {
            return startY;
        }
        int minBuild = level.getMinBuildHeight() + 1;
        for (int y = startY + 6; y >= minBuild; y--) {
            mpos.setY(y);
            BlockState state = level.getBlockState(mpos);
            if (ignoreFencesAndWalls && isFenceOrGateBlock(state)) {
                continue;
            }
            if (!HQLayoutGeometry.isLandfillPenetrable(state)) {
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
}
