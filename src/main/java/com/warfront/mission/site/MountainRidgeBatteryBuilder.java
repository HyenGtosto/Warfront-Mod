package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.region.terrain.TerrainType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Terrain-respecting Great Wall mortar line builder for MOUNTAIN_RIDGE_BATTERY.
 *
 * Places 3 7x7x5 NBT mortar towers (filled 5x5 below walking level, hollow 7x7 at mortar level)
 * in a straight cardinal line across natural ridge elevation, connected by two 3-wide script-generated
 * stone/deepslate-brick walls with a 1-block walkable stair-stepped corridor and opposite-side
 * flank access stairways.
 */
public final class MountainRidgeBatteryBuilder {

    private MountainRidgeBatteryBuilder() {}

    public static final ResourceLocation TOWER_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "mountain/mountain_mortar_tower");

    public static final int TOWER_SIZE = 7;
    public static final int TOWER_HEIGHT = 5;
    public static final int TOWER_SPACING = 17; // T1=-17, T2=0, T3=+17 -> two 10-block spans
    public static final int SPAN_LENGTH = 10;   // s in [-13..-4] and [+4..+13]

    private static final int SUBREGION_SIZE = SubRegionPos.SUBREGION_SIZE_BLOCKS;

    public record RidgeWallLayout(
            int cx,
            int cz,
            boolean axisIsZ,
            int[] towerOriginYs
    ) {
        public CompoundTag toCompoundTag() {
            CompoundTag tag = new CompoundTag();
            tag.putInt("cx", cx);
            tag.putInt("cz", cz);
            tag.putBoolean("axisIsZ", axisIsZ);
            tag.putInt("ty0", towerOriginYs[0]);
            tag.putInt("ty1", towerOriginYs[1]);
            tag.putInt("ty2", towerOriginYs[2]);
            return tag;
        }

        public static RidgeWallLayout fromCompoundTag(CompoundTag tag) {
            if (tag == null || !tag.contains("cx") || !tag.contains("cz") || !tag.contains("ty0")) {
                return null;
            }
            return new RidgeWallLayout(
                    tag.getInt("cx"),
                    tag.getInt("cz"),
                    tag.getBoolean("axisIsZ"),
                    new int[] { tag.getInt("ty0"), tag.getInt("ty1"), tag.getInt("ty2") }
            );
        }

        public BlockPos anchor() {
            return new BlockPos(cx, towerOriginYs[1] + 2, cz);
        }

        public int axisStepX() {
            return axisIsZ ? 0 : 1;
        }

        public int axisStepZ() {
            return axisIsZ ? 1 : 0;
        }

        public int perpStepX() {
            return axisIsZ ? 1 : 0;
        }

        public int perpStepZ() {
            return axisIsZ ? 0 : 1;
        }

        public BlockPos towerCenter(int idx) {
            int offset = (idx - 1) * TOWER_SPACING;
            return new BlockPos(
                    cx + axisStepX() * offset,
                    towerOriginYs[idx],
                    cz + axisStepZ() * offset
            );
        }

        public List<BlockPos> expectedMortarPositions() {
            List<BlockPos> list = new ArrayList<>(3);
            for (int i = 0; i < 3; i++) {
                BlockPos tc = towerCenter(i);
                list.add(new BlockPos(tc.getX(), tc.getY() + 3, tc.getZ()));
            }
            return list;
        }

        public List<BlockPos> expectedCannoneerSpawns() {
            List<BlockPos> list = new ArrayList<>(3);
            for (int i = 0; i < 3; i++) {
                BlockPos tc = towerCenter(i);
                // Placed on the 1-block walkable perimeter ring clear of the 3x3 mortar hitbox,
                // adjacent to the open side embrasure ((3,4,0) -> -Z on E-W, or +X on N-S).
                if (axisIsZ) {
                    list.add(new BlockPos(tc.getX() + 2, tc.getY() + 3, tc.getZ()));
                } else {
                    list.add(new BlockPos(tc.getX(), tc.getY() + 3, tc.getZ() - 2));
                }
            }
            return list;
        }
    }

    public record RidgeBatteryBuildResult(
            BlockPos anchor,
            RidgeWallLayout layout,
            List<BlockPos> allStructureBlocks,
            List<BlockPos> mortarPositions,
            List<BlockPos> cannoneerSpawns,
            List<BlockPos> rapidbowSpawns,
            List<BlockPos> ironcladSpawns
    ) {}

    public static RidgeWallLayout resolveRidgeWallLayout(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            long siteSeed,
            Set<TerrainType> preferredTerrains
    ) {
        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SUBREGION_SIZE;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SUBREGION_SIZE;

        RidgeWallLayout bestLayout = null;
        int bestScore = Integer.MAX_VALUE;
        long bestTieHash = Long.MIN_VALUE;

        for (boolean axisIsZ : new boolean[] { false, true }) {
            int minX = axisIsZ ? 9 : 22;
            int maxX = axisIsZ ? 54 : 41;
            int minZ = axisIsZ ? 22 : 9;
            int maxZ = axisIsZ ? 41 : 54;

            for (int lx = minX; lx <= maxX; lx += 2) {
                for (int lz = minZ; lz <= maxZ; lz += 2) {
                    int wx = subMinX + lx;
                    int wz = subMinZ + lz;
                    int hw = axisIsZ ? 7 : 21;
                    int hl = axisIsZ ? 21 : 7;
                    if (MissionSiteAnchorResolver.isCollidingWithBase(level, regionX, regionZ, wx, wz, hw, hl)) {
                        continue;
                    }
                    CandidateEval eval = evaluateLineCandidate(level, wx, wz, axisIsZ, lx, lz);
                    if (eval == null) continue;
                    long tie = com.warfront.mission.WeightedMissionSelector.mix64(
                            siteSeed ^ (wx * 7919L) ^ (wz * 104729L) ^ (axisIsZ ? 17L : 31L));
                    if (eval.score < bestScore || (eval.score == bestScore && tie > bestTieHash)) {
                        bestScore = eval.score;
                        bestTieHash = tie;
                        bestLayout = new RidgeWallLayout(wx, wz, axisIsZ, eval.towerOriginYs);
                    }
                }
            }
        }

        if (bestLayout != null) {
            return bestLayout;
        }

        BlockPos fallback = MissionSiteAnchorResolver.resolveHighElevationDryLandAnchor(
                level, regionX, regionZ, subX, subZ, siteSeed, 39, 11, preferredTerrains);
        int cx = Mth.clamp(fallback != null ? fallback.getX() : (subMinX + 32), subMinX + 22, subMinX + 41);
        int cz = Mth.clamp(fallback != null ? fallback.getZ() : (subMinZ + 32), subMinZ + 9, subMinZ + 54);
        int[] fallbackYs = new int[3];
        for (int i = 0; i < 3; i++) {
            int tx = cx + (i - 1) * TOWER_SPACING;
            int surf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, tx, cz);
            if (surf == Integer.MIN_VALUE) {
                surf = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, cz);
            }
            fallbackYs[i] = Math.max(level.getMinBuildHeight() + 5, surf - 1);
        }
        clampAdjacentTowers(fallbackYs);
        return new RidgeWallLayout(cx, cz, false, fallbackYs);
    }

    public static RidgeWallLayout resolveLayoutAtExactAnchor(ServerLevel level, BlockPos anchor, boolean axisIsZ) {
        int[] ys = new int[3];
        int ax = axisIsZ ? 0 : 1;
        int az = axisIsZ ? 1 : 0;
        for (int i = 0; i < 3; i++) {
            int offset = (i - 1) * TOWER_SPACING;
            int tx = anchor.getX() + ax * offset;
            int tz = anchor.getZ() + az * offset;
            int surf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, tx, tz);
            if (surf == Integer.MIN_VALUE) {
                surf = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz);
            }
            ys[i] = Math.max(level.getMinBuildHeight() + 5, surf - 1);
        }
        clampAdjacentTowers(ys);
        return new RidgeWallLayout(anchor.getX(), anchor.getZ(), axisIsZ, ys);
    }

    private record CandidateEval(int score, int[] towerOriginYs) {}

    private static CandidateEval evaluateLineCandidate(
            ServerLevel level, int cx, int cz, boolean axisIsZ, int lx, int lz) {
        int ax = axisIsZ ? 0 : 1;
        int az = axisIsZ ? 1 : 0;
        int[] towerYs = new int[3];
        int totalSpread = 0;

        for (int i = 0; i < 3; i++) {
            int offset = (i - 1) * TOWER_SPACING;
            int tx = cx + ax * offset;
            int tz = cz + az * offset;
            int[] sample = sampleTowerGroundAndSpread(level, tx, tz);
            if (sample == null) {
                return null;
            }
            towerYs[i] = sample[0];
            totalSpread += sample[1];
        }

        // Reject cliffs too steep for smooth connecting wall stairs (> 10 blocks between adjacent towers)
        if (Math.abs(towerYs[0] - towerYs[1]) > 10 || Math.abs(towerYs[2] - towerYs[1]) > 10) {
            return null;
        }

        int wetWallCount = 0;
        for (int s = -13; s <= 13; s++) {
            if (Math.abs(s) <= 3) continue;
            int sx = cx + ax * s;
            int sz = cz + az * s;
            if (MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, sx, sz) == Integer.MIN_VALUE) {
                wetWallCount++;
            }
        }
        if (wetWallCount > 2) {
            return null;
        }

        int[] clamped = towerYs.clone();
        clampAdjacentTowers(clamped);

        int avgY = (clamped[0] + clamped[1] + clamped[2]) / 3;
        int gradeDelta = Math.abs(clamped[0] - clamped[1]) + Math.abs(clamped[2] - clamped[1]);
        int adjustPenalty = Math.abs(clamped[0] - towerYs[0]) + Math.abs(clamped[2] - towerYs[2]);
        double distFromCenter = Math.hypot(lx - 32.0D, lz - 32.0D);

        int score = totalSpread * 12
                + wetWallCount * 120
                + adjustPenalty * 25
                + gradeDelta * 3
                + (int) Math.round(distFromCenter * 1.5D)
                - avgY * 3;
        return new CandidateEval(score, clamped);
    }

    private static int[] sampleTowerGroundAndSpread(ServerLevel level, int cx, int cz) {
        int[][] offsets = { {0, 0}, {-2, -2}, {2, -2}, {-2, 2}, {2, 2} };
        int[] ys = new int[offsets.length];
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int i = 0; i < offsets.length; i++) {
            int standY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(
                    level, cx + offsets[i][0], cz + offsets[i][1]);
            if (standY == Integer.MIN_VALUE) {
                return null;
            }
            int groundY = standY - 1;
            ys[i] = groundY;
            min = Math.min(min, groundY);
            max = Math.max(max, groundY);
        }
        Arrays.sort(ys);
        return new int[] { ys[ys.length / 2], max - min };
    }

    private static void clampAdjacentTowers(int[] towerOriginYs) {
        towerOriginYs[0] = towerOriginYs[1] + Mth.clamp(towerOriginYs[0] - towerOriginYs[1], -7, 7);
        towerOriginYs[2] = towerOriginYs[1] + Mth.clamp(towerOriginYs[2] - towerOriginYs[1], -7, 7);
    }

    public static RidgeBatteryBuildResult buildRidgeBattery(
            ServerLevel level,
            RidgeWallLayout layout,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> mortarPositions = new ArrayList<>();
        List<BlockPos> rapidbowSpawns = new ArrayList<>();
        List<BlockPos> ironcladSpawns = new ArrayList<>();

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, TOWER_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new RidgeBatteryBuildResult(
                    layout.anchor(),
                    layout,
                    List.of(),
                    layout.expectedMortarPositions(),
                    layout.expectedCannoneerSpawns(),
                    List.of(layout.anchor()),
                    List.of(layout.anchor())
            );
        }
        StructureTemplate template = templateOpt.get();
        Rotation rotation = layout.axisIsZ() ? Rotation.CLOCKWISE_90 : Rotation.NONE;
        Vec3i size = template.getSize();

        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState crackedStoneBricks = Blocks.CRACKED_STONE_BRICKS.defaultBlockState();
        BlockState mossyStoneBricks = Blocks.MOSSY_STONE_BRICKS.defaultBlockState();
        BlockState deepslateBricks = Blocks.DEEPSLATE_BRICKS.defaultBlockState();
        BlockState crackedDeepslateBricks = Blocks.CRACKED_DEEPSLATE_BRICKS.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        int ax = layout.axisStepX();
        int az = layout.axisStepZ();
        int px = layout.perpStepX();
        int pz = layout.perpStepZ();

        // 1. Pre-clear surface foliage over towers & connecting wall footprints
        for (int s = -20; s <= 20; s++) {
            int maxPerp = (Math.abs(s) <= 3 || Math.abs(s) >= 14) ? 3 : 2;
            for (int perp = -maxPerp; perp <= maxPerp; perp++) {
                int wx = layout.cx() + ax * s + px * perp;
                int wz = layout.cz() + az * s + pz * perp;
                int minTowerY = Math.min(layout.towerOriginYs()[0],
                        Math.min(layout.towerOriginYs()[1], layout.towerOriginYs()[2]));
                int maxTowerY = Math.max(layout.towerOriginYs()[0],
                        Math.max(layout.towerOriginYs()[1], layout.towerOriginYs()[2])) + 8;
                for (int y = minTowerY; y <= maxTowerY; y++) {
                    BlockPos p = new BlockPos(wx, y, wz);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(bs)) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                        }
                    }
                }
            }
        }

        // 2. Place the 3 7x7x5 mortar towers, seal outer ends, add foundations, clear mortar sky shafts
        for (int i = 0; i < 3; i++) {
            BlockPos tc = layout.towerCenter(i);
            BlockPos targetMinCorner = new BlockPos(tc.getX() - 3, tc.getY(), tc.getZ() - 3);
            BlockPos placeOrigin = MissionTemplatePlacer.computeOriginForMinCorner(targetMinCorner, size, rotation);
            if (MissionTemplatePlacer.placeRotatedTemplate(level, template, placeOrigin, rotation, snapshot, true) == null) {
                continue;
            }

            // Record placed template blocks + build foundations below y=0 (5x5 core)
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    for (int dy = 0; dy < TOWER_HEIGHT; dy++) {
                        BlockPos p = new BlockPos(tc.getX() + dx, tc.getY() + dy, tc.getZ() + dz);
                        if (!level.hasChunkAt(p)) continue;
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            allPlaced.add(imm);
                            if (snapshot != null) {
                                snapshot.recordOriginalState(imm, air);
                            }
                            if (bs.is(WarfrontBlocks.MORTAR.get())) {
                                mortarPositions.add(imm);
                                clearMortarFiringShaft(level, imm, snapshot, allPlaced);
                            }
                        }
                    }
                    // 5x5 core foundation below y=0
                    if (Math.abs(dx) <= 2 && Math.abs(dz) <= 2) {
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, tc.getX() + dx, tc.getZ() + dz, tc.getY() - 1,
                                crackedDeepslateBricks, deepslateBricks, allPlaced, snapshot);
                    }
                }
            }

            // Seal the outer end faces of T1 (-axis) and T3 (+axis) while keeping inner doorways open
            if (i == 0 || i == 2) {
                int endSign = (i == 0) ? -3 : 3;
                int ex = tc.getX() + ax * endSign;
                int ez = tc.getZ() + az * endSign;
                MissionTemplatePlacer.placeStructureBlock(
                        level, snapshot, new BlockPos(ex, tc.getY() + 3, ez), crackedStoneBricks, allPlaced);
                MissionTemplatePlacer.placeStructureBlock(
                        level, snapshot, new BlockPos(ex, tc.getY() + 4, ez),
                        Blocks.DEEPSLATE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                        allPlaced);
            }
        }

        // 3. Build the two 3-wide connecting wall spans (Span 0: T1<->T2, Span 1: T2<->T3)
        buildConnectingWallSpan(
                level, layout, 0, -13, 1,
                snapshot, allPlaced, rapidbowSpawns, ironcladSpawns,
                stoneBricks, crackedStoneBricks, mossyStoneBricks, deepslateBricks, crackedDeepslateBricks);
        buildConnectingWallSpan(
                level, layout, 1, 4, -1,
                snapshot, allPlaced, rapidbowSpawns, ironcladSpawns,
                stoneBricks, crackedStoneBricks, mossyStoneBricks, deepslateBricks, crackedDeepslateBricks);

        return new RidgeBatteryBuildResult(
                layout.anchor(),
                layout,
                new ArrayList<>(allPlaced),
                mortarPositions.isEmpty() ? layout.expectedMortarPositions() : mortarPositions,
                layout.expectedCannoneerSpawns(),
                rapidbowSpawns,
                ironcladSpawns
        );
    }

    private static void clearMortarFiringShaft(
            ServerLevel level, BlockPos mortarPos, MissionSiteSnapshot snapshot, Set<BlockPos> allPlaced) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 1; dy <= 8; dy++) {
                    BlockPos sky = mortarPos.offset(dx, dy, dz);
                    if (level.hasChunkAt(sky) && !level.getBlockState(sky).isAir()) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, sky, air, allPlaced);
                    }
                }
            }
        }
    }

    private static void buildConnectingWallSpan(
            ServerLevel level,
            RidgeWallLayout layout,
            int spanIdx,
            int startS,
            int flankSideSign,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            List<BlockPos> rapidbowSpawns,
            List<BlockPos> ironcladSpawns,
            BlockState stoneBricks,
            BlockState crackedStoneBricks,
            BlockState mossyStoneBricks,
            BlockState deepslateBricks,
            BlockState crackedDeepslateBricks
    ) {
        int ax = layout.axisStepX();
        int az = layout.axisStepZ();
        int px = layout.perpStepX();
        int pz = layout.perpStepZ();

        int leftFloorY = layout.towerOriginYs()[spanIdx] + 2;
        int rightFloorY = layout.towerOriginYs()[spanIdx + 1] + 2;

        int[] walkFloorY = new int[SPAN_LENGTH];
        for (int k = 0; k < SPAN_LENGTH; k++) {
            int s = startS + k;
            int wx = layout.cx() + ax * s;
            int wz = layout.cz() + az * s;
            int standY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
            int groundY = (standY != Integer.MIN_VALUE)
                    ? (standY - 1)
                    : Mth.lerpInt((float) k / (SPAN_LENGTH - 1), leftFloorY - 2, rightFloorY - 2);
            walkFloorY[k] = groundY + 2;
        }

        // Pin both tower doorway landings flush
        walkFloorY[0] = leftFloorY;
        walkFloorY[SPAN_LENGTH - 1] = rightFloorY;

        // Smooth interior & eliminate 1-tile V-valleys before Lipschitz relaxation
        for (int pass = 0; pass < 3; pass++) {
            int[] next = walkFloorY.clone();
            for (int k = 1; k < SPAN_LENGTH - 1; k++) {
                next[k] = Math.round((walkFloorY[k - 1] + walkFloorY[k] * 2.0F + walkFloorY[k + 1]) / 4.0F);
            }
            walkFloorY = next;
        }
        enforceLipschitz(walkFloorY);

        // Keep mid-span gate/Rapidbow platform flat across k = 4 and k = 5 so flanking & bolt LOS stay clean
        int rapidK = 4;
        walkFloorY[rapidK + 1] = walkFloorY[rapidK];
        enforceLipschitz(walkFloorY);

        Direction posAxisDir = layout.axisIsZ() ? Direction.SOUTH : Direction.EAST;
        Direction negAxisDir = posAxisDir.getOpposite();
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState stoneWall = Blocks.STONE_BRICK_WALL.defaultBlockState();

        for (int k = 0; k < SPAN_LENGTH; k++) {
            int s = startS + k;
            int cx = layout.cx() + ax * s;
            int cz = layout.cz() + az * s;
            int fy = walkFloorY[k];

            boolean stepUpLeft = k > 0 && walkFloorY[k - 1] > fy;
            boolean stepUpRight = k < SPAN_LENGTH - 1 && walkFloorY[k + 1] > fy;
            boolean isFlatTile = !stepUpLeft && !stepUpRight;
            boolean isStairTile = (stepUpLeft ^ stepUpRight) && k != rapidK && k != rapidK + 1;
            Direction stairFacing = stepUpLeft ? negAxisDir : posAxisDir;

            int walkwayTopY = isStairTile ? (fy + 1) : fy;

            // 1. Center walk path (perp = 0)
            fillColumnDownToSolid(level, cx, cz, fy, stoneBricks, crackedStoneBricks, deepslateBricks, allPlaced, snapshot);
            if (isStairTile) {
                BlockState stair = Blocks.STONE_BRICK_STAIRS.defaultBlockState()
                        .setValue(StairBlock.FACING, stairFacing)
                        .setValue(StairBlock.HALF, Half.BOTTOM);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(cx, fy + 1, cz), stair, allPlaced);
            }
            for (int clearY = walkwayTopY + 1; clearY <= walkwayTopY + 4; clearY++) {
                BlockPos clearPos = new BlockPos(cx, clearY, cz);
                if (level.hasChunkAt(clearPos) && !level.getBlockState(clearPos).isAir()) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, clearPos, air, allPlaced);
                }
            }

            // 2. Left & right 1-block parapets (perp = -1 and +1)
            for (int perp : new int[] { -1, 1 }) {
                int wx = cx + px * perp;
                int wz = cz + pz * perp;
                boolean isFlankGate = (k == rapidK && perp == flankSideSign);
                int solidParapetTop = isFlankGate ? fy : (walkwayTopY + 1);

                fillColumnDownToSolid(level, wx, wz, solidParapetTop,
                        crackedDeepslateBricks, deepslateBricks, stoneBricks, allPlaced, snapshot);

                if (isFlankGate) {
                    // Open 2-block gate headroom onto the flank access stairway
                    for (int cy = fy + 1; cy <= fy + 3; cy++) {
                        BlockPos gp = new BlockPos(wx, cy, wz);
                        if (level.hasChunkAt(gp) && !level.getBlockState(gp).isAir()) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, gp, air, allPlaced);
                        }
                    }
                } else {
                    int crenellationY = walkwayTopY + 2;
                    boolean lowForRapidbow = (k == rapidK || k == rapidK + 1);
                    if (!lowForRapidbow && isFlatTile && (k % 2 == 0)) {
                        BlockState merlon = ((k + spanIdx) % 4 == 0) ? mossyStoneBricks : crackedStoneBricks;
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, crenellationY, wz), merlon, allPlaced);
                    } else if (lowForRapidbow || isStairTile) {
                        BlockState lowSlab = Blocks.DEEPSLATE_BRICK_SLAB.defaultBlockState()
                                .setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, crenellationY, wz), lowSlab, allPlaced);
                    } else if (k == 2 || k == 7) {
                        MissionTemplatePlacer.placeStructureBlock(
                                level, snapshot, new BlockPos(wx, crenellationY, wz), Blocks.LANTERN.defaultBlockState(), allPlaced);
                    } else {
                        BlockPos clearPos = new BlockPos(wx, crenellationY, wz);
                        if (level.hasChunkAt(clearPos) && !level.getBlockState(clearPos).isAir()) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, clearPos, air, allPlaced);
                        }
                    }
                    BlockPos highClear = new BlockPos(wx, crenellationY + 1, wz);
                    if (level.hasChunkAt(highClear) && !level.getBlockState(highClear).isAir()) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, highClear, air, allPlaced);
                    }
                }
            }
        }

        // 4. Rapidbow on the flat mid-span tile flanked by low embrasures
        int rapidS = startS + rapidK;
        int rapidFloorY = walkFloorY[rapidK];
        rapidbowSpawns.add(new BlockPos(layout.cx() + ax * rapidS, rapidFloorY + 1, layout.cz() + az * rapidS));

        // 5. Flank access stairway descending perpendicularly from the gate at (rapidS, rapidFloorY) down to natural ground
        int gateX = layout.cx() + ax * rapidS + px * flankSideSign;
        int gateZ = layout.cz() + az * rapidS + pz * flankSideSign;
        Direction climbUpPerp = layout.axisIsZ()
                ? (flankSideSign > 0 ? Direction.WEST : Direction.EAST)
                : (flankSideSign > 0 ? Direction.NORTH : Direction.SOUTH);

        int prevStepY = rapidFloorY;
        int landingX = gateX + px * flankSideSign;
        int landingY = rapidFloorY;
        int landingZ = gateZ + pz * flankSideSign;

        for (int out = 1; out <= 7; out++) {
            int sx = gateX + px * flankSideSign * out;
            int sz = gateZ + pz * flankSideSign * out;
            int standY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, sx, sz);
            int targetStepY = prevStepY - 1;

            fillColumnDownToSolid(level, sx, sz, targetStepY - 1,
                    crackedStoneBricks, deepslateBricks, stoneBricks, allPlaced, snapshot);
            BlockState stair = Blocks.STONE_BRICK_STAIRS.defaultBlockState()
                    .setValue(StairBlock.FACING, climbUpPerp)
                    .setValue(StairBlock.HALF, Half.BOTTOM);
            MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(sx, targetStepY, sz), stair, allPlaced);

            for (int cy = targetStepY + 1; cy <= targetStepY + 3; cy++) {
                BlockPos cp = new BlockPos(sx, cy, sz);
                if (level.hasChunkAt(cp) && !level.getBlockState(cp).isAir()) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, cp, air, allPlaced);
                }
            }

            // Low side guide curb on early stair steps above terrain
            if (out <= 2) {
                int curbX = sx - ax;
                int curbZ = sz - az;
                MissionTemplatePlacer.placeStructureBlock(
                        level, snapshot, new BlockPos(curbX, targetStepY, curbZ), stoneWall, allPlaced);
            }

            prevStepY = targetStepY;
            landingX = sx + px * flankSideSign;
            landingZ = sz + pz * flankSideSign;
            int landStand = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, landingX, landingZ);
            landingY = (landStand != Integer.MIN_VALUE)
                    ? landStand
                    : Math.max(level.getMinBuildHeight() + 5,
                            level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, landingX, landingZ));

            if (standY != Integer.MIN_VALUE && targetStepY <= standY) {
                break;
            }
        }

        // Ironclad guards the open bottom ground landing of the flank stairway (fits 1.2x3.0 hitbox)
        ironcladSpawns.add(new BlockPos(landingX, landingY, landingZ));
    }

    private static void enforceLipschitz(int[] heights) {
        for (int pass = 0; pass < heights.length * 2; pass++) {
            for (int k = 1; k < heights.length - 1; k++) {
                heights[k] = Mth.clamp(heights[k], heights[k - 1] - 1, heights[k - 1] + 1);
            }
            for (int k = heights.length - 2; k >= 1; k--) {
                heights[k] = Mth.clamp(heights[k], heights[k + 1] - 1, heights[k + 1] + 1);
            }
        }
    }

    private static void fillColumnDownToSolid(
            ServerLevel level,
            int wx,
            int wz,
            int topY,
            BlockState topState,
            BlockState deepState,
            BlockState midState,
            Set<BlockPos> allPlaced,
            MissionSiteSnapshot snapshot
    ) {
        for (int depth = 0; depth < 14; depth++) {
            int y = topY - depth;
            if (y <= level.getMinBuildHeight() + 1) break;
            BlockPos p = new BlockPos(wx, y, wz);
            if (!level.hasChunkAt(p)) break;
            if (depth > 0) {
                BlockState existing = level.getBlockState(p);
                boolean replaceable = existing.isAir()
                        || existing.liquid()
                        || !existing.blocksMotion()
                        || existing.is(BlockTags.LEAVES);
                if (!replaceable) {
                    break;
                }
            }
            BlockState fill = (depth == 0) ? topState : ((depth % 3 == 0) ? deepState : midState);
            MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, fill, allPlaced);
        }
    }
}
