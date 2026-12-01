package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import com.warfront.region.terrain.TerrainType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Builder and bunker-driven terrain resolver for Mission 5.4 PLAINS_BALLISTA_LINE.
 * Places 3 grid-aligned outward-facing 9x8x9 Ballista bunkers spaced 120 degrees around a circular
 * courtyard (R = 13), connected by an enclosed 1.5-2 block circular stone/fence perimeter wall
 * (no gates) and a central 7x5x7 open wooden munitions canopy.
 */
public final class PlainsBallistaLineBuilder {

    private PlainsBallistaLineBuilder() {
    }

    public static final ResourceKey<LootTable> LOOT_BALLISTA_CANOPY = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/plains_ballista_line_canopy"));

    private static final ResourceLocation[] BUNKER_TEMPLATES = new ResourceLocation[] {
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_ballista_bunker_north"),
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_ballista_bunker_se"),
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_ballista_bunker_sw")
    };
    private static final ResourceLocation CANOPY_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_ballista_canopy");

    private static final Vec3i[] BUNKER_SIZES = new Vec3i[] {
            new Vec3i(9, 8, 8), // North
            new Vec3i(8, 8, 8), // SE
            new Vec3i(8, 8, 8)  // SW
    };
    private static final Vec3i CANOPY_SIZE = new Vec3i(7, 5, 7);

    // 120-degree circle layout local min/max X/Z footprints {minX, minZ, maxX, maxZ} before site Rotation
    private static final int[][] BUNKER_LOCAL_BOXES = new int[][] {
            { -4, -17, 4, -10 },   // North (9x8)
            { 7, 3, 14, 10 },      // SE (8x8)
            { -14, 3, -7, 10 }     // SW (8x8)
    };

    // Rapidbow ground-floor spawns in local template coordinates (2 per bunker)
    private static final int[][][] BUNKER_LOCAL_RAPIDBOW_SPAWNS = new int[][][] {
            { { 2, 1, 2 }, { 6, 1, 2 } }, // North
            { { 6, 1, 3 }, { 5, 1, 6 } }, // SE
            { { 2, 1, 3 }, { 3, 1, 6 } }  // SW
    };

    public static final double COURTYARD_FLOOR_RADIUS = 12.0D;
    public static final double WALL_INNER_RADIUS_SQ = 11.8D * 11.8D;
    public static final double WALL_OUTER_RADIUS_SQ = 13.6D * 13.6D;
    public static final double COURTYARD_LEASH_RADIUS = 11.2D;

    public record BallistaCircleLayout(
            int cx,
            int cz,
            Rotation rotation,
            int courtyardY,
            int[] bunkerYs
    ) {
        public CompoundTag toCompoundTag() {
            CompoundTag tag = new CompoundTag();
            tag.putInt("cx", cx);
            tag.putInt("cz", cz);
            tag.putInt("rot", rotation.ordinal());
            tag.putInt("cy", courtyardY);
            tag.putInt("by0", bunkerYs[0]);
            tag.putInt("by1", bunkerYs[1]);
            tag.putInt("by2", bunkerYs[2]);
            return tag;
        }

        public static BallistaCircleLayout fromCompoundTag(CompoundTag tag) {
            if (tag == null || !tag.contains("cx") || !tag.contains("cy")) {
                return null;
            }
            Rotation[] rots = Rotation.values();
            int rotIdx = Mth.clamp(tag.getInt("rot"), 0, rots.length - 1);
            return new BallistaCircleLayout(
                    tag.getInt("cx"),
                    tag.getInt("cz"),
                    rots[rotIdx],
                    tag.getInt("cy"),
                    new int[] { tag.getInt("by0"), tag.getInt("by1"), tag.getInt("by2") }
            );
        }

        public BoundingBox[] resolveBunkerFootprints() {
            BoundingBox[] boxes = new BoundingBox[3];
            for (int i = 0; i < 3; i++) {
                boxes[i] = rotateLocalFootprint(cx, cz, i, bunkerYs[i], rotation);
            }
            return boxes;
        }
    }

    public record BallistaLineResult(
            BlockPos anchor,
            BallistaCircleLayout layout,
            List<BlockPos> ballistaPositions,
            List<BlockPos> rewardChestPositions,
            List<BlockPos> bunkerRapidbowSpawns,
            List<BoundingBox> bunkerRapidbowBoxes,
            List<BlockPos> ironcladSpawns,
            List<BlockPos> warriorSpawns,
            List<BlockPos> cannoneerSpawns,
            List<BlockPos> allStructureBlocks
    ) {}

    public static int[] rotateOffset(int dx, int dz, Rotation rotation) {
        return switch (rotation) {
            case CLOCKWISE_90 -> new int[] { -dz, dx };
            case CLOCKWISE_180 -> new int[] { -dx, -dz };
            case COUNTERCLOCKWISE_90 -> new int[] { dz, -dx };
            default -> new int[] { dx, dz };
        };
    }

    public static BoundingBox rotateLocalFootprint(int cx, int cz, int bunkerIdx, int bunkerY, Rotation rotation) {
        int[] lb = BUNKER_LOCAL_BOXES[bunkerIdx];
        int[][] corners = new int[][] {
                { lb[0], lb[1] },
                { lb[2], lb[3] },
                { lb[0], lb[3] },
                { lb[2], lb[1] }
        };
        int rMinX = Integer.MAX_VALUE;
        int rMinZ = Integer.MAX_VALUE;
        int rMaxX = Integer.MIN_VALUE;
        int rMaxZ = Integer.MIN_VALUE;
        for (int[] c : corners) {
            int[] rc = rotateOffset(c[0], c[1], rotation);
            rMinX = Math.min(rMinX, rc[0]);
            rMaxX = Math.max(rMaxX, rc[0]);
            rMinZ = Math.min(rMinZ, rc[1]);
            rMaxZ = Math.max(rMaxZ, rc[1]);
        }
        return new BoundingBox(
                cx + rMinX, bunkerY, cz + rMinZ,
                cx + rMaxX, bunkerY + BUNKER_SIZES[bunkerIdx].getY() - 1, cz + rMaxZ);
    }

    public static BoundingBox computeBunkerGroundInteriorBox(BoundingBox footprint) {
        return new BoundingBox(
                footprint.minX() + 1, footprint.minY(), footprint.minZ() + 1,
                footprint.maxX() - 1, footprint.minY() + 3, footprint.maxZ() - 1);
    }

    /**
     * Resolves circular layout center and rotation by scoring terrain directly under all 3 bunker
     * positions instead of assuming a single flat center coordinate.
     */
    public static BallistaCircleLayout resolveCircleLayout(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            long siteSeed,
            Set<TerrainType> preferredTerrains
    ) {
        int subMinX = regionX * com.warfront.region.RegionData.REGION_SIZE_BLOCKS + subX * 64;
        int subMinZ = regionZ * com.warfront.region.RegionData.REGION_SIZE_BLOCKS + subZ * 64;

        int bestCx = subMinX + 32;
        int bestCz = subMinZ + 32;
        Rotation bestRot = Rotation.NONE;
        int[] bestBys = new int[] { level.getMinBuildHeight() + 63, level.getMinBuildHeight() + 63, level.getMinBuildHeight() + 63 };
        int bestScore = Integer.MAX_VALUE;

        // Coarse scan across safe subregion interior bounds where 17-block radius sits inside 64x64
        for (int cx = subMinX + 19; cx <= subMinX + 45; cx += 4) {
            for (int cz = subMinZ + 19; cz <= subMinZ + 45; cz += 4) {
                for (Rotation rot : Rotation.values()) {
                    CandidateEval eval = evaluateCircleCandidate(level, cx, cz, rot);
                    if (eval != null && eval.score < bestScore) {
                        bestScore = eval.score;
                        bestCx = cx;
                        bestCz = cz;
                        bestRot = rot;
                        bestBys = eval.bunkerYs;
                    }
                }
            }
        }

        // Fine 1-block refinement around best candidate
        if (bestScore < Integer.MAX_VALUE) {
            int baseCx = bestCx;
            int baseCz = bestCz;
            for (int cx = Math.max(subMinX + 18, baseCx - 3); cx <= Math.min(subMinX + 46, baseCx + 3); cx++) {
                for (int cz = Math.max(subMinZ + 18, baseCz - 3); cz <= Math.min(subMinZ + 46, baseCz + 3); cz++) {
                    for (Rotation rot : Rotation.values()) {
                        CandidateEval eval = evaluateCircleCandidate(level, cx, cz, rot);
                        if (eval != null && eval.score < bestScore) {
                            bestScore = eval.score;
                            bestCx = cx;
                            bestCz = cz;
                            bestRot = rot;
                            bestBys = eval.bunkerYs;
                        }
                    }
                }
            }
        } else {
            // Fallback anchor if terrain had water across the coarse grid
            BlockPos dry = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 32, 32, preferredTerrains);
            int fallbackY = (dry != null) ? (dry.getY() - 1) : (level.getMinBuildHeight() + 63);
            if (dry != null) {
                bestCx = Mth.clamp(dry.getX(), subMinX + 18, subMinX + 46);
                bestCz = Mth.clamp(dry.getZ(), subMinZ + 18, subMinZ + 46);
            }
            bestBys = new int[] { fallbackY, fallbackY, fallbackY };
        }

        int[] sorted = bestBys.clone();
        java.util.Arrays.sort(sorted);
        int courtyardY = sorted[1];
        int[] clampedBys = new int[3];
        for (int i = 0; i < 3; i++) {
            clampedBys[i] = courtyardY + Mth.clamp(bestBys[i] - courtyardY, -2, 2);
        }

        return new BallistaCircleLayout(bestCx, bestCz, bestRot, courtyardY, clampedBys);
    }

    private record CandidateEval(int score, int[] bunkerYs) {}

    private static CandidateEval evaluateCircleCandidate(ServerLevel level, int cx, int cz, Rotation rot) {
        int[] bunkerYs = new int[3];
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        int totalSpread = 0;

        for (int i = 0; i < 3; i++) {
            BoundingBox box = rotateLocalFootprint(cx, cz, i, 0, rot);
            int bx = (box.minX() + box.maxX()) / 2;
            int bz = (box.minZ() + box.maxZ()) / 2;
            int[] sample = sampleFootprintGroundAndSpread(level, bx, bz, 3);
            if (sample == null) {
                return null;
            }
            bunkerYs[i] = sample[0];
            totalSpread += sample[1];
            minY = Math.min(minY, sample[0]);
            maxY = Math.max(maxY, sample[0]);
        }

        int[] sorted = bunkerYs.clone();
        java.util.Arrays.sort(sorted);
        int medianY = sorted[1];

        // Also inspect 4 cardinal points on the courtyard ring so center digging/walls don't sit over deep water
        int waterPenalty = 0;
        int courtyardSlopePenalty = 0;
        for (int[] cOff : new int[][] { { 0, 0 }, { 7, 0 }, { -7, 0 }, { 0, 7 }, { 0, -7 } }) {
            int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, cx + cOff[0], cz + cOff[1]);
            if (surfY == Integer.MIN_VALUE) {
                waterPenalty += 250;
            } else {
                courtyardSlopePenalty += Math.abs((surfY - 1) - medianY) * 4;
            }
        }

        int score = (maxY - minY) * 35 + totalSpread * 8 + waterPenalty + courtyardSlopePenalty;
        return new CandidateEval(score, bunkerYs);
    }

    private static int[] sampleFootprintGroundAndSpread(ServerLevel level, int centerX, int centerZ, int halfSpan) {
        int centerSurf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, centerX, centerZ);
        if (centerSurf == Integer.MIN_VALUE) {
            return null;
        }
        List<Integer> ys = new ArrayList<>(5);
        ys.add(centerSurf - 1);
        int min = centerSurf - 1;
        int max = centerSurf - 1;
        int[][] offsets = new int[][] { { -halfSpan, 0 }, { halfSpan, 0 }, { 0, -halfSpan }, { 0, halfSpan } };
        for (int[] off : offsets) {
            int sy = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, centerX + off[0], centerZ + off[1]);
            if (sy == Integer.MIN_VALUE) {
                return null;
            }
            int gy = sy - 1;
            ys.add(gy);
            min = Math.min(min, gy);
            max = Math.max(max, gy);
        }
        ys.sort(Integer::compareTo);
        return new int[] { ys.get(ys.size() / 2), max - min };
    }

    /**
     * Digs and levels the circular courtyard to meet the 3 bunker floor levels, builds the enclosed
     * 1.5-2 block circular stone/fence perimeter wall (zero gates), places the central canopy +
     * chests, places the 3 rotated 9x8x9 Ballista bunker NBT templates, and returns all spawns/bounds.
     */
    public static BallistaLineResult buildBallistaLineDetailed(
            ServerLevel level,
            BallistaCircleLayout layout,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> ballistaPositions = new ArrayList<>();
        List<BlockPos> rewardChestPositions = new ArrayList<>();
        List<BlockPos> bunkerRapidbowSpawns = new ArrayList<>();
        List<BoundingBox> bunkerRapidbowBoxes = new ArrayList<>();
        List<BlockPos> ironcladSpawns = new ArrayList<>();
        List<BlockPos> warriorSpawns = new ArrayList<>();
        List<BlockPos> cannoneerSpawns = new ArrayList<>();

        int cx = layout.cx();
        int cz = layout.cz();
        int courtyardY = layout.courtyardY();
        Rotation rot = layout.rotation();
        BoundingBox[] bunkerBoxes = layout.resolveBunkerFootprints();
        BlockPos anchor = new BlockPos(cx, courtyardY + 1, cz).immutable();

        // A. Pre-scan existing bare terrain heights across the circle before mutating blocks
        int scanR = 16;
        int[][] natSurf = new int[scanR * 2 + 1][scanR * 2 + 1];
        for (int dx = -scanR; dx <= scanR; dx++) {
            for (int dz = -scanR; dz <= scanR; dz++) {
                int sy = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, cx + dx, cz + dz);
                natSurf[dx + scanR][dz + scanR] = (sy != Integer.MIN_VALUE) ? sy : (courtyardY + 1);
            }
        }

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState dirt = Blocks.COARSE_DIRT.defaultBlockState();

        // B & C. Script circular courtyard (r <= 12.0) and enclosed 1.5-2 block perimeter wall (11.8 < r <= 13.6)
        for (int dx = -14; dx <= 14; dx++) {
            for (int dz = -14; dz <= 14; dz++) {
                int wx = cx + dx;
                int wz = cz + dz;
                if (!level.hasChunkAt(new BlockPos(wx, courtyardY, wz))) continue;

                double rSq = dx * dx + dz * dz;
                if (isInsideAnyBunkerFootprint(wx, wz, bunkerBoxes)) {
                    continue;
                }

                int localFloorY = computeLocalCourtyardFloorY(wx, wz, courtyardY, bunkerBoxes);
                int rawTopY = natSurf[dx + scanR][dz + scanR];

                if (rSq <= COURTYARD_FLOOR_RADIUS * COURTYARD_FLOOR_RADIUS) {
                    MissionTemplatePlacer.buildTowerFoundationColumn(level, wx, wz, localFloorY - 1, cobble, dirt, allPlaced, snapshot);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, localFloorY, wz), selectCourtyardFloor(wx, wz), allPlaced);
                    int clearTop = Math.max(localFloorY + 6, rawTopY + 3);
                    for (int y = localFloorY + 1; y <= clearTop; y++) {
                        BlockPos up = new BlockPos(wx, y, wz);
                        if (!level.getBlockState(up).isAir()) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, up, air, allPlaced);
                        }
                    }
                }

                if (rSq > WALL_INNER_RADIUS_SQ && rSq <= WALL_OUTER_RADIUS_SQ) {
                    // Enclosed 1.5-2 block perimeter wall (no gates)
                    MissionTemplatePlacer.buildTowerFoundationColumn(level, wx, wz, localFloorY - 1, cobble, dirt, allPlaced, snapshot);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, localFloorY, wz), cobble, allPlaced);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, localFloorY + 1, wz), selectWallStone(wx, localFloorY + 1, wz), allPlaced);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, localFloorY + 2, wz), selectWallTopBlock(wx, wz), allPlaced);
                    int clearTop = Math.max(localFloorY + 6, rawTopY + 3);
                    for (int y = localFloorY + 3; y <= clearTop; y++) {
                        BlockPos up = new BlockPos(wx, y, wz);
                        if (!level.getBlockState(up).isAir()) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, up, air, allPlaced);
                        }
                    }
                }
            }
        }

        long lootSeedBase = level.getSeed() ^ ((long) cx * 341873128712L) ^ ((long) cz * 132897987541L);

        // D. Place Central Open Wooden Canopy (7x5x7) at courtyard center
        Optional<StructureTemplate> canopyOpt = MissionTemplatePlacer.loadTemplate(level, CANOPY_TEMPLATE);
        if (canopyOpt.isPresent()) {
            BlockPos canopyMin = new BlockPos(cx - 3, courtyardY, cz - 3);
            BlockPos canopyOrigin = MissionTemplatePlacer.computeOriginForMinCorner(canopyMin, CANOPY_SIZE, rot);
            MissionTemplatePlacer.clearAirAboveFootprint(level, canopyMin, 7, 5, 7, snapshot);
            BoundingBox canopyBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, canopyOpt.get(), canopyOrigin, rot, snapshot, true);
            if (canopyBox != null) {
                scanPlacedTemplateBlocks(level, canopyBox, snapshot, allPlaced, rewardChestPositions, null,
                        LOOT_BALLISTA_CANOPY, lootSeedBase);
                for (int x = canopyBox.minX(); x <= canopyBox.maxX(); x++) {
                    for (int z = canopyBox.minZ(); z <= canopyBox.maxZ(); z++) {
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, x, z, canopyMin.getY() - 1, cobble, dirt, allPlaced, snapshot);
                    }
                }
            }
        }

        // E. Place 3 Rotated Outward-Facing Ballista Bunkers (North 9x8x8, SE/SW 8x8x8) + extract Rapidbow posts
        for (int i = 0; i < 3; i++) {
            BoundingBox bFoot = bunkerBoxes[i];
            BlockPos bunkerMin = new BlockPos(bFoot.minX(), bFoot.minY(), bFoot.minZ());
            BlockPos bunkerOrigin = MissionTemplatePlacer.computeOriginForMinCorner(bunkerMin, BUNKER_SIZES[i], rot);

            Optional<StructureTemplate> tmplOpt = MissionTemplatePlacer.loadTemplate(level, BUNKER_TEMPLATES[i]);
            if (tmplOpt.isPresent()) {
                int rotSizeX = bFoot.getXSpan();
                int rotSizeZ = bFoot.getZSpan();
                MissionTemplatePlacer.clearAirAboveFootprint(level, bunkerMin, rotSizeX, 11, rotSizeZ, snapshot);
                BoundingBox bunkerBox = MissionTemplatePlacer.placeRotatedTemplate(
                        level, tmplOpt.get(), bunkerOrigin, rot, snapshot, true);
                if (bunkerBox != null) {
                    scanPlacedTemplateBlocks(level, bunkerBox, snapshot, allPlaced, null, ballistaPositions,
                            null, lootSeedBase);
                    for (int x = bunkerBox.minX(); x <= bunkerBox.maxX(); x++) {
                        for (int z = bunkerBox.minZ(); z <= bunkerBox.maxZ(); z++) {
                            MissionTemplatePlacer.buildTowerFoundationColumn(
                                    level, x, z, bunkerMin.getY() - 1, cobble, dirt, allPlaced, snapshot);
                        }
                    }
                }
            }

            BoundingBox groundInterior = computeBunkerGroundInteriorBox(bFoot);
            for (int[] localSpawn : BUNKER_LOCAL_RAPIDBOW_SPAWNS[i]) {
                BlockPos worldSpawn = MissionTemplatePlacer.transformLocalPos(
                        bunkerOrigin, localSpawn[0], localSpawn[1], localSpawn[2], rot);
                bunkerRapidbowSpawns.add(worldSpawn.immutable());
                bunkerRapidbowBoxes.add(groundInterior);
            }
        }

        // F. Compute 6 Courtyard Garrison Spawns (2 Ironclads, 2 Warriors, 2 Cannoneers) in clear courtyard ring
        int[][] ironcladOffsets = new int[][] { { -6, -4 }, { 6, -4 } };
        int[][] warriorOffsets = new int[][] { { 0, -6 }, { 0, 6 } };
        int[][] cannoneerOffsets = new int[][] { { -6, 4 }, { 6, 4 } };

        for (int[] off : ironcladOffsets) {
            int[] rOff = rotateOffset(off[0], off[1], rot);
            ironcladSpawns.add(findCourtyardSpawnPos(level, cx + rOff[0], cz + rOff[1], courtyardY, bunkerBoxes));
        }
        for (int[] off : warriorOffsets) {
            int[] rOff = rotateOffset(off[0], off[1], rot);
            warriorSpawns.add(findCourtyardSpawnPos(level, cx + rOff[0], cz + rOff[1], courtyardY, bunkerBoxes));
        }
        for (int[] off : cannoneerOffsets) {
            int[] rOff = rotateOffset(off[0], off[1], rot);
            cannoneerSpawns.add(findCourtyardSpawnPos(level, cx + rOff[0], cz + rOff[1], courtyardY, bunkerBoxes));
        }

        return new BallistaLineResult(
                anchor,
                layout,
                ballistaPositions,
                rewardChestPositions,
                bunkerRapidbowSpawns,
                bunkerRapidbowBoxes,
                ironcladSpawns,
                warriorSpawns,
                cannoneerSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    private static boolean isInsideAnyBunkerFootprint(int wx, int wz, BoundingBox[] bunkerBoxes) {
        for (BoundingBox b : bunkerBoxes) {
            if (wx >= b.minX() && wx <= b.maxX() && wz >= b.minZ() && wz <= b.maxZ()) {
                return true;
            }
        }
        return false;
    }

    private static int computeLocalCourtyardFloorY(
            int wx,
            int wz,
            int courtyardY,
            BoundingBox[] bunkerBoxes
    ) {
        int bestDelta = 0;
        int minEdgeDist = Integer.MAX_VALUE;
        for (BoundingBox b : bunkerBoxes) {
            int dx = (wx < b.minX()) ? (b.minX() - wx) : (wx > b.maxX() ? (wx - b.maxX()) : 0);
            int dz = (wz < b.minZ()) ? (b.minZ() - wz) : (wz > b.maxZ() ? (wz - b.maxZ()) : 0);
            int edgeDist = Math.max(dx, dz);
            if (edgeDist < minEdgeDist) {
                minEdgeDist = edgeDist;
                int diff = b.minY() - courtyardY;
                if (edgeDist <= 1) {
                    bestDelta = diff;
                } else if (edgeDist <= 3) {
                    bestDelta = (diff >= 0) ? Math.min(diff, 1) : Math.max(diff, -1);
                } else {
                    bestDelta = 0;
                }
            }
        }
        return courtyardY + bestDelta;
    }

    private static BlockPos findCourtyardSpawnPos(
            ServerLevel level,
            int wx,
            int wz,
            int courtyardY,
            BoundingBox[] bunkerBoxes
    ) {
        int floorY = computeLocalCourtyardFloorY(wx, wz, courtyardY, bunkerBoxes);
        for (int y = floorY; y <= floorY + 2; y++) {
            BlockPos feet = new BlockPos(wx, y + 1, wz);
            if (level.hasChunkAt(feet)
                    && !level.getBlockState(feet.below()).isAir()
                    && level.getBlockState(feet).isAir()
                    && level.getBlockState(feet.above()).isAir()) {
                return feet.immutable();
            }
        }
        return new BlockPos(wx, floorY + 1, wz).immutable();
    }

    private static void scanPlacedTemplateBlocks(
            ServerLevel level,
            BoundingBox box,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            List<BlockPos> rewardChestPositions,
            List<BlockPos> ballistaPositions,
            ResourceKey<LootTable> chestLoot,
            long lootSeedBase
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int y = box.minY(); y <= box.maxY(); y++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(pos)) continue;
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;

                    BlockPos imm = pos.immutable();
                    allPlaced.add(imm);
                    if (snapshot != null) {
                        snapshot.recordOriginalState(imm, air);
                    }

                    if (chestLoot != null && rewardChestPositions != null && state.is(Blocks.CHEST)) {
                        rewardChestPositions.add(imm);
                        ForestMissionStructures.assignChestLootTable(
                                level, imm, chestLoot, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                    } else if (ballistaPositions != null && state.is(WarfrontBlocks.PILLAGER_BALLISTA.get())) {
                        ballistaPositions.add(imm);
                        for (int dx = -1; dx <= 1; dx++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                for (int dy = 1; dy <= 8; dy++) {
                                    BlockPos sky = imm.offset(dx, dy, dz);
                                    if (level.hasChunkAt(sky) && !level.getBlockState(sky).isAir()) {
                                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, sky, air, allPlaced);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private static BlockState selectCourtyardFloor(int wx, int wz) {
        int h = Math.abs(wx * 73856093 ^ wz * 19349663) % 7;
        if (h < 3) return Blocks.COARSE_DIRT.defaultBlockState();
        if (h < 5) return Blocks.DIRT_PATH.defaultBlockState();
        if (h == 5) return Blocks.GRAVEL.defaultBlockState();
        return Blocks.COBBLESTONE.defaultBlockState();
    }

    private static BlockState selectWallStone(int wx, int wy, int wz) {
        int h = Math.abs(wx * 73856093 ^ wy * 19349663 ^ wz * 83492791) % 5;
        return switch (h) {
            case 0, 1 -> Blocks.STONE_BRICKS.defaultBlockState();
            case 2 -> Blocks.CRACKED_STONE_BRICKS.defaultBlockState();
            case 3 -> Blocks.MOSSY_STONE_BRICKS.defaultBlockState();
            default -> Blocks.COBBLESTONE.defaultBlockState();
        };
    }

    private static BlockState selectWallTopBlock(int wx, int wz) {
        int h = Math.abs(wx * 49979687 ^ wz * 67867967);
        if ((wx + wz) % 2 == 0) {
            return Blocks.SPRUCE_FENCE.defaultBlockState();
        }
        Block slab = (h % 3 == 0) ? Blocks.COBBLESTONE_SLAB : Blocks.STONE_BRICK_SLAB;
        return slab.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
    }
}
