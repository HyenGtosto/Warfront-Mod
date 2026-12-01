package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.SalvageMachineryBlock;
import com.warfront.block.WarfrontBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Hybrid dungeon-style generator for Mission 5.3 Trenched Field Redoubt (PLAINS_TRENCH_REDOUBT):
 * - Combines 3 native NBT hero templates (9x6x9 Sunken Bunker, 2x 7x5x7 Mortar Pits, 1x 7x5x7 MG Pit)
 *   with scripted 3-wide, 2-deep gritty trench carving on a 7x7 logical cell grid.
 * - Uses Tetris T-branches, 45-degree double-chamfer corners, elevated slab parapets, sparse dark-oak
 *   duckboards, surface ramp exits, and smooth per-segment |dY| <= 1 terrain elevation stepping.
 */
public final class PlainsTrenchRedoubtBuilder {

    private PlainsTrenchRedoubtBuilder() {
    }

    public static final ResourceKey<LootTable> LOOT_TRENCH_REDOUBT_BUNKER = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/plains_trench_redoubt_bunker"));

    private static final ResourceLocation BUNKER_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_trench_bunker");
    private static final ResourceLocation MORTAR_PIT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_trench_mortar_pit");
    private static final ResourceLocation MG_PIT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_trench_mg_pit");

    public static final int CELL_SIZE = 7;
    private static final Vec3i BUNKER_SIZE = new Vec3i(9, 6, 9);
    private static final Vec3i PIT_SIZE = new Vec3i(7, 4, 7);

    // Direction bitmasks for 4-way cell ports
    public static final int MASK_N = 1 << 0;
    public static final int MASK_E = 1 << 1;
    public static final int MASK_S = 1 << 2;
    public static final int MASK_W = 1 << 3;

    public enum NodeType {
        BUNKER,
        TRENCH_STRAIGHT,
        TRENCH_CORNER,
        TRENCH_T,
        TRENCH_END,
        MORTAR_PIT,
        MG_PIT
    }

    public record TrenchNode(
            int gx,
            int gz,
            int groundY,
            NodeType type,
            int openMask,
            boolean hasSurfaceExit
    ) {
        public long key() {
            return packGridKey(gx, gz);
        }
    }

    public record TrenchGraphLayout(
            int cx,
            int cz,
            boolean bunkerNorthSouth,
            List<TrenchNode> nodes
    ) {
        public CompoundTag toCompoundTag() {
            CompoundTag tag = new CompoundTag();
            tag.putInt("cx", cx);
            tag.putInt("cz", cz);
            tag.putBoolean("bunkerNS", bunkerNorthSouth);
            ListTag list = new ListTag();
            for (TrenchNode n : nodes) {
                CompoundTag nt = new CompoundTag();
                nt.putInt("gx", n.gx());
                nt.putInt("gz", n.gz());
                nt.putInt("gy", n.groundY());
                nt.putString("t", n.type().name());
                nt.putInt("m", n.openMask());
                nt.putBoolean("ex", n.hasSurfaceExit());
                list.add(nt);
            }
            tag.put("nodes", list);
            return tag;
        }

        public static TrenchGraphLayout fromCompoundTag(CompoundTag tag) {
            if (tag == null || !tag.contains("cx") || !tag.contains("nodes", Tag.TAG_LIST)) {
                return null;
            }
            int cx = tag.getInt("cx");
            int cz = tag.getInt("cz");
            boolean ns = tag.getBoolean("bunkerNS");
            ListTag list = tag.getList("nodes", Tag.TAG_COMPOUND);
            List<TrenchNode> nodes = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) {
                CompoundTag nt = list.getCompound(i);
                NodeType type;
                try {
                    type = NodeType.valueOf(nt.getString("t"));
                } catch (Exception e) {
                    continue;
                }
                nodes.add(new TrenchNode(
                        nt.getInt("gx"),
                        nt.getInt("gz"),
                        nt.getInt("gy"),
                        type,
                        nt.getInt("m"),
                        nt.getBoolean("ex")
                ));
            }
            if (nodes.isEmpty()) {
                return null;
            }
            return new TrenchGraphLayout(cx, cz, ns, nodes);
        }
    }

    public record TrenchInteriorBounds(
            List<BoundingBox> perimeterBoxes,
            List<BoundingBox> bunkerAndAdjBoxes,
            Map<Long, BoundingBox> pitBoxByCellKey,
            List<BoundingBox> trenchAndBunkerBoxes,
            List<BoundingBox> allInteriorBoxes
    ) {}

    public record TrenchRedoubtResult(
            BlockPos anchor,
            TrenchGraphLayout layout,
            List<BlockPos> mortarPositions,
            List<BlockPos> mortarMountPositions,
            List<BlockPos> rewardChestPositions,
            BlockPos commanderSpawn,
            BlockPos eliteSpawn,
            List<BlockPos> cannoneerSpawns,
            List<BoundingBox> cannoneerPitBoxes,
            List<BlockPos> mgPitRapidbowSpawns,
            BoundingBox mgPitBox,
            List<BlockPos> trenchRapidbowSpawns,
            List<BlockPos> trenchMarksmanSpawns,
            TrenchInteriorBounds bounds,
            List<BoundingBox> perimeterBoxes,
            List<BlockPos> assaultTargetPoints,
            List<BlockPos> allStructureBlocks
    ) {}

    private static final class MutableNode {
        final int gx;
        final int gz;
        int groundY;
        NodeType type = NodeType.TRENCH_END;
        int openMask = 0;
        boolean hasSurfaceExit = false;
        int depth = 0;
        int branchSide = 0; // -1 for Trunk A, +1 for Trunk B, 0 for Bunker
        final Direction incomingDir;
        int forbiddenDirMask = 0;
        final List<MutableNode> children = new ArrayList<>();
        final List<Direction> childDirs = new ArrayList<>();

        MutableNode(int gx, int gz, int groundY, int depth, int branchSide, Direction incomingDir) {
            this.gx = gx;
            this.gz = gz;
            this.groundY = groundY;
            this.depth = depth;
            this.branchSide = branchSide;
            this.incomingDir = incomingDir;
        }
    }

    private static long packGridKey(int gx, int gz) {
        return (((long) gx) << 32) | (gz & 0xFFFFFFFFL);
    }

    private static int bitForDir(Direction dir) {
        return switch (dir) {
            case NORTH -> MASK_N;
            case EAST -> MASK_E;
            case SOUTH -> MASK_S;
            case WEST -> MASK_W;
            default -> 0;
        };
    }

    private static Direction singleDirFromMask(int mask) {
        if ((mask & MASK_N) != 0) return Direction.NORTH;
        if ((mask & MASK_E) != 0) return Direction.EAST;
        if ((mask & MASK_S) != 0) return Direction.SOUTH;
        return Direction.WEST;
    }

    /**
     * Generates a deterministic branching dungeon trench graph on the 7x7 grid, anchored on
     * dry terrain inside the 64x64 subregion, stepping elevation smoothly (|dY| <= 1 per tile),
     * terminating 3 branches in 2 Mortar Pits + 1 MG Pit.
     */
    public static TrenchGraphLayout generateGraph(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            long siteSeed,
            Set<com.warfront.region.terrain.TerrainType> preferredTerrains
    ) {
        BlockPos centerAbove = MissionSiteAnchorResolver.resolveDryLandAnchor(
                level, regionX, regionZ, subX, subZ, siteSeed, 24, 24, preferredTerrains);
        if (centerAbove == null) {
            centerAbove = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 14, 14, preferredTerrains);
        }
        int subMinX = regionX * com.warfront.region.RegionData.REGION_SIZE_BLOCKS + subX * 64;
        int subMinZ = regionZ * com.warfront.region.RegionData.REGION_SIZE_BLOCKS + subZ * 64;
        int cx = (centerAbove != null) ? centerAbove.getX() : (subMinX + 32);
        int cz = (centerAbove != null) ? centerAbove.getZ() : (subMinZ + 32);
        // Clamp center inward so 3x3 cell span sits nicely inside subregion when possible
        cx = Mth.clamp(cx, subMinX + 18, subMinX + 45);
        cz = Mth.clamp(cz, subMinZ + 18, subMinZ + 45);

        int sampledBunkerY = sampleCellTerrainGroundY(level, cx, cz, 3);
        int centerSurf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, cx, cz);
        int bunkerGroundY = (sampledBunkerY != Integer.MIN_VALUE)
                ? sampledBunkerY
                : ((centerSurf != Integer.MIN_VALUE)
                        ? (centerSurf - 1)
                        : ((centerAbove != null) ? (centerAbove.getY() - 1) : (level.getMinBuildHeight() + 63)));

        // Choose E-W vs N-S bunker doorway axis based on which immediate trunks sit on flatter dry terrain
        int ewScore = scoreAxisImmediate(level, cx, cz, bunkerGroundY, false);
        int nsScore = scoreAxisImmediate(level, cx, cz, bunkerGroundY, true);
        boolean bunkerNS = nsScore < ewScore;

        RandomSource rng = RandomSource.create(siteSeed ^ 0x9E3779B97F4A7C15L);
        Map<Long, MutableNode> graph = new LinkedHashMap<>();

        Direction dirA = bunkerNS ? Direction.NORTH : Direction.WEST;
        Direction dirB = dirA.getOpposite();
        MutableNode bunker = new MutableNode(0, 0, bunkerGroundY, 0, 0, null);
        bunker.type = NodeType.BUNKER;
        bunker.openMask = bitForDir(dirA) | bitForDir(dirB);
        graph.put(packGridKey(0, 0), bunker);

        MutableNode trunkA = createChildNode(level, cx, cz, subMinX, subMinZ, bunker, dirA, -1, graph, true);
        MutableNode trunkB = createChildNode(level, cx, cz, subMinX, subMinZ, bunker, dirB, +1, graph, true);

        List<MutableNode> expandable = new ArrayList<>();
        expandable.add(trunkA);
        expandable.add(trunkB);

        int targetNonBunkerCount = 11 + rng.nextInt(3); // 11-13 nodes (8-10 trenches + 3 pits)
        int attempts = 0;
        while (graph.size() - 1 < targetNonBunkerCount && attempts < 140 && !expandable.isEmpty()) {
            attempts++;
            // Alternate favoring shallower leaves or T-branch expansion
            int idx = rng.nextInt(expandable.size());
            MutableNode parent = expandable.get(idx);
            int childCount = countChildrenOpenPorts(parent) - 1; // minus parent incoming edge
            if (childCount >= 2 || parent.depth >= 4) {
                expandable.remove(idx);
                continue;
            }

            List<Direction> candidateDirs = collectExpandableDirections(level, cx, cz, subMinX, subMinZ, parent, graph, false);
            if (candidateDirs.isEmpty()) {
                expandable.remove(idx);
                continue;
            }

            Direction chosenDir;
            // Encourage 1-2 Tetris T-junctions anywhere in the tree and 45-deg corners on bends
            if (childCount == 0 && candidateDirs.size() >= 2 && rng.nextFloat() < 0.45F && graph.size() < targetNonBunkerCount - 2) {
                // Spawn T-branch (2 children) when space permits
                Direction d1 = pickSlopeWeightedDirection(level, cx, cz, parent, candidateDirs, rng);
                MutableNode c1 = createChildNode(level, cx, cz, subMinX, subMinZ, parent, d1, parent.branchSide, graph, false);
                if (c1 != null) {
                    expandable.add(c1);
                }
                List<Direction> secondDirs = collectExpandableDirections(level, cx, cz, subMinX, subMinZ, parent, graph, false);
                if (!secondDirs.isEmpty() && graph.size() - 1 < targetNonBunkerCount) {
                    Direction d2 = pickSlopeWeightedDirection(level, cx, cz, parent, secondDirs, rng);
                    MutableNode c2 = createChildNode(level, cx, cz, subMinX, subMinZ, parent, d2, parent.branchSide, graph, false);
                    if (c2 != null) {
                        expandable.add(c2);
                    }
                }
                expandable.remove(parent);
                continue;
            } else {
                chosenDir = pickSlopeWeightedDirection(level, cx, cz, parent, candidateDirs, rng);
            }

            MutableNode child = createChildNode(level, cx, cz, subMinX, subMinZ, parent, chosenDir, parent.branchSide, graph, false);
            if (child != null) {
                expandable.add(child);
            }
        }

        // Guarantee at least 3 distinct leaf endpoints for 2 Mortar Pits + 1 MG Pit
        ensureMinimumThreeLeaves(level, cx, cz, subMinX, subMinZ, graph);

        // Select 3 leaf nodes maximizing spatial separation + terrain flatness across both trunks
        List<MutableNode> leaves = new ArrayList<>();
        for (MutableNode node : graph.values()) {
            if (node.type != NodeType.BUNKER && Integer.bitCount(node.openMask) == 1) {
                leaves.add(node);
            }
        }
        leaves.sort(Comparator.comparingInt((MutableNode n) -> n.depth).reversed()
                .thenComparingInt(n -> -(n.gx * n.gx + n.gz * n.gz)));

        List<MutableNode> pickedPits = pickWellSeparatedThreePits(level, cx, cz, leaves);
        if (pickedPits.size() >= 3) {
            pickedPits.get(0).type = NodeType.MORTAR_PIT;
            pickedPits.get(1).type = NodeType.MORTAR_PIT;
            pickedPits.get(2).type = NodeType.MG_PIT;
        } else {
            for (int i = 0; i < pickedPits.size(); i++) {
                pickedPits.get(i).type = (i < 2) ? NodeType.MORTAR_PIT : NodeType.MG_PIT;
            }
        }

        // Clamp rigid pit leaves to within +-3 blocks of their connected parent trench node so mouth seams stay |dH| <= 1/px
        for (MutableNode pit : pickedPits) {
            Direction mouthDir = singleDirFromMask(pit.openMask);
            MutableNode parent = graph.get(packGridKey(pit.gx + mouthDir.getStepX(), pit.gz + mouthDir.getStepZ()));
            if (parent != null) {
                pit.groundY = parent.groundY + Mth.clamp(pit.groundY - parent.groundY, -3, 3);
            }
        }

        // Classify remaining trench corridor nodes by their open port mask
        List<MutableNode> exitCandidates = new ArrayList<>();
        for (MutableNode node : graph.values()) {
            if (node.type == NodeType.BUNKER || node.type == NodeType.MORTAR_PIT || node.type == NodeType.MG_PIT) {
                continue;
            }
            int mask = node.openMask;
            int pop = Integer.bitCount(mask);
            if (pop == 1) {
                node.type = NodeType.TRENCH_END;
                exitCandidates.add(node);
            } else if (pop == 2) {
                boolean straightNS = (mask == (MASK_N | MASK_S));
                boolean straightEW = (mask == (MASK_E | MASK_W));
                node.type = (straightNS || straightEW) ? NodeType.TRENCH_STRAIGHT : NodeType.TRENCH_CORNER;
                if (node.depth >= 1) {
                    exitCandidates.add(node);
                }
            } else {
                node.type = NodeType.TRENCH_T;
            }
        }

        // Place at most 1 surface stair/ramp exit per each side of the trench tree (Trunk A & Trunk B)
        exitCandidates.sort(Comparator.comparingInt((MutableNode n) -> (n.type == NodeType.TRENCH_END ? 0 : 1))
                .thenComparingInt(n -> -n.depth));
        boolean trunkAExitPlaced = false;
        boolean trunkBExitPlaced = false;
        for (MutableNode cand : exitCandidates) {
            if (pickUnopenedDirectionForExit(cand.gx, cand.gz, cand.openMask, graph.keySet()) == null) {
                continue;
            }
            if (cand.branchSide < 0 && !trunkAExitPlaced) {
                cand.hasSurfaceExit = true;
                trunkAExitPlaced = true;
            } else if (cand.branchSide > 0 && !trunkBExitPlaced) {
                cand.hasSurfaceExit = true;
                trunkBExitPlaced = true;
            }
            if (trunkAExitPlaced && trunkBExitPlaced) {
                break;
            }
        }

        List<TrenchNode> frozen = new ArrayList<>(graph.size());
        for (MutableNode mn : graph.values()) {
            frozen.add(new TrenchNode(mn.gx, mn.gz, mn.groundY, mn.type, mn.openMask, mn.hasSurfaceExit));
        }
        return new TrenchGraphLayout(cx, cz, bunkerNS, frozen);
    }

    private static int scoreAxisImmediate(ServerLevel level, int cx, int cz, int baseY, boolean northSouth) {
        int score = 0;
        int dx = northSouth ? 0 : CELL_SIZE;
        int dz = northSouth ? CELL_SIZE : 0;
        for (int s : new int[] { -1, 1 }) {
            int sy = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, cx + s * dx, cz + s * dz);
            if (sy == Integer.MIN_VALUE) {
                score += 500;
            } else {
                score += Math.abs((sy - 1) - baseY) * 20;
            }
        }
        return score;
    }

    private static int countChildrenOpenPorts(MutableNode node) {
        return Integer.bitCount(node.openMask);
    }

    private static List<Direction> collectExpandableDirections(
            ServerLevel level,
            int cx,
            int cz,
            int subMinX,
            int subMinZ,
            MutableNode parent,
            Map<Long, MutableNode> graph,
            boolean relaxSubregionOrHeight
    ) {
        List<Direction> dirs = new ArrayList<>();
        for (Direction d : Direction.Plane.HORIZONTAL) {
            if ((parent.openMask & bitForDir(d)) != 0) continue;
            if ((parent.forbiddenDirMask & bitForDir(d)) != 0) continue;
            if (parent.children.size() == 1 && parent.incomingDir != null
                    && parent.childDirs.get(0) == parent.incomingDir) {
                if (subtreeStepsInDirection(parent.children.get(0), d)) continue;
            }
            int nx = parent.gx + d.getStepX();
            int nz = parent.gz + d.getStepZ();
            if (!isCellValidForExpansion(level, cx, cz, subMinX, subMinZ, parent, nx, nz, graph, relaxSubregionOrHeight)) {
                continue;
            }
            dirs.add(d);
        }
        return dirs;
    }

    private static boolean subtreeStepsInDirection(MutableNode root, Direction dir) {
        for (Direction childDir : root.childDirs) {
            if (childDir == dir) {
                return true;
            }
        }
        for (MutableNode child : root.children) {
            if (subtreeStepsInDirection(child, dir)) {
                return true;
            }
        }
        return false;
    }

    private static void propagateForbiddenDir(MutableNode root, int dirBit) {
        root.forbiddenDirMask |= dirBit;
        for (MutableNode child : root.children) {
            propagateForbiddenDir(child, dirBit);
        }
    }

    private static void applyTJunctionRules(MutableNode parent) {
        if (parent.incomingDir == null || parent.children.size() != 2) {
            return;
        }
        Direction fwd = parent.incomingDir;
        Direction d0 = parent.childDirs.get(0);
        MutableNode c0 = parent.children.get(0);
        Direction d1 = parent.childDirs.get(1);
        MutableNode c1 = parent.children.get(1);
        if (d0 == fwd && d1 != fwd) {
            propagateForbiddenDir(c0, bitForDir(d1));
        } else if (d1 == fwd && d0 != fwd) {
            propagateForbiddenDir(c1, bitForDir(d0));
        }
    }

    private static int sampleCellTerrainGroundY(ServerLevel level, int centerX, int centerZ, int halfSpan) {
        int centerSurf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, centerX, centerZ);
        if (centerSurf == Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        List<Integer> samples = new ArrayList<>(5);
        samples.add(centerSurf);
        int[][] offsets = new int[][] { { -halfSpan, 0 }, { halfSpan, 0 }, { 0, -halfSpan }, { 0, halfSpan } };
        for (int[] off : offsets) {
            int sy = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, centerX + off[0], centerZ + off[1]);
            if (sy != Integer.MIN_VALUE) {
                samples.add(sy);
            }
        }
        samples.sort(Integer::compareTo);
        return samples.get(samples.size() / 2) - 1;
    }

    private static int sampleCellTerrainSpread(ServerLevel level, int centerX, int centerZ, int halfSpan) {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        int count = 0;
        int[][] offsets = new int[][] { { 0, 0 }, { -halfSpan, 0 }, { halfSpan, 0 }, { 0, -halfSpan }, { 0, halfSpan } };
        for (int[] off : offsets) {
            int sy = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, centerX + off[0], centerZ + off[1]);
            if (sy != Integer.MIN_VALUE) {
                min = Math.min(min, sy);
                max = Math.max(max, sy);
                count++;
            }
        }
        return (count >= 2) ? (max - min) : 0;
    }

    private static Direction pickSlopeWeightedDirection(
            ServerLevel level,
            int cx,
            int cz,
            MutableNode parent,
            List<Direction> dirs,
            RandomSource rng
    ) {
        if (dirs.size() <= 1) {
            return dirs.get(0);
        }
        int[] weights = new int[dirs.size()];
        int totalWeight = 0;
        for (int i = 0; i < dirs.size(); i++) {
            Direction d = dirs.get(i);
            int cellX = cx + (parent.gx + d.getStepX()) * CELL_SIZE;
            int cellZ = cz + (parent.gz + d.getStepZ()) * CELL_SIZE;
            int natY = sampleCellTerrainGroundY(level, cellX, cellZ, 2);
            int diff = (natY == Integer.MIN_VALUE) ? 6 : Math.abs(natY - parent.groundY);
            int w = Math.max(2, 12 / (1 + diff));
            weights[i] = w;
            totalWeight += w;
        }
        int pick = rng.nextInt(totalWeight);
        int accum = 0;
        for (int i = 0; i < dirs.size(); i++) {
            accum += weights[i];
            if (pick < accum) {
                return dirs.get(i);
            }
        }
        return dirs.get(dirs.size() - 1);
    }

    private static boolean isCellValidForExpansion(
            ServerLevel level,
            int cx,
            int cz,
            int subMinX,
            int subMinZ,
            MutableNode parent,
            int nx,
            int nz,
            Map<Long, MutableNode> graph,
            boolean relaxSubregionOrHeight
    ) {
        int parentDist = Math.abs(parent.gx) + Math.abs(parent.gz);
        int nextDist = Math.abs(nx) + Math.abs(nz);
        if (nextDist <= parentDist) {
            return false;
        }
        if (Math.abs(nx) > 3 || Math.abs(nz) > 3) {
            return false;
        }
        if (graph.containsKey(packGridKey(nx, nz))) {
            return false;
        }
        int cellCenterX = cx + nx * CELL_SIZE;
        int cellCenterZ = cz + nz * CELL_SIZE;
        int minX = cellCenterX - 3;
        int maxX = cellCenterX + 3;
        int minZ = cellCenterZ - 3;
        int maxZ = cellCenterZ + 3;

        if (!relaxSubregionOrHeight) {
            if (minX < subMinX + 1 || maxX > subMinX + 62 || minZ < subMinZ + 1 || maxZ > subMinZ + 62) {
                return false;
            }
        }
        int natGroundY = sampleCellTerrainGroundY(level, cellCenterX, cellCenterZ, 2);
        if (natGroundY == Integer.MIN_VALUE) {
            return false;
        }
        int maxStep = (parent.type == NodeType.BUNKER) ? 2 : (relaxSubregionOrHeight ? 5 : 4);
        if (Math.abs(natGroundY - parent.groundY) > maxStep) {
            return false;
        }
        return true;
    }

    private static MutableNode createChildNode(
            ServerLevel level,
            int cx,
            int cz,
            int subMinX,
            int subMinZ,
            MutableNode parent,
            Direction dir,
            int branchSide,
            Map<Long, MutableNode> graph,
            boolean forceCreate
    ) {
        int nx = parent.gx + dir.getStepX();
        int nz = parent.gz + dir.getStepZ();
        long nKey = packGridKey(nx, nz);
        if (graph.containsKey(nKey)) {
            return null;
        }
        int cellCenterX = cx + nx * CELL_SIZE;
        int cellCenterZ = cz + nz * CELL_SIZE;
        int natGroundY = sampleCellTerrainGroundY(level, cellCenterX, cellCenterZ, 2);
        int targetGroundY = parent.groundY;
        if (natGroundY != Integer.MIN_VALUE) {
            int maxStep = (parent.type == NodeType.BUNKER) ? 2 : 4;
            targetGroundY = parent.groundY + Mth.clamp(natGroundY - parent.groundY, -maxStep, maxStep);
        } else if (!forceCreate) {
            return null;
        }

        MutableNode child = new MutableNode(nx, nz, targetGroundY, parent.depth + 1, branchSide, dir);
        child.forbiddenDirMask = parent.forbiddenDirMask;
        parent.openMask |= bitForDir(dir);
        child.openMask |= bitForDir(dir.getOpposite());
        parent.children.add(child);
        parent.childDirs.add(dir);
        if (parent.children.size() == 2) {
            applyTJunctionRules(parent);
        }
        graph.put(nKey, child);
        return child;
    }

    private static void ensureMinimumThreeLeaves(
            ServerLevel level,
            int cx,
            int cz,
            int subMinX,
            int subMinZ,
            Map<Long, MutableNode> graph
    ) {
        for (int pass = 0; pass < 4; pass++) {
            int leafCount = 0;
            for (MutableNode node : graph.values()) {
                if (node.type != NodeType.BUNKER && Integer.bitCount(node.openMask) == 1) {
                    leafCount++;
                }
            }
            if (leafCount >= 3) {
                return;
            }
            boolean relax = (pass >= 2);
            boolean added = false;
            List<MutableNode> snapshot = new ArrayList<>(graph.values());
            for (MutableNode parent : snapshot) {
                if (parent.type == NodeType.BUNKER || parent.children.size() >= 2) continue;
                List<Direction> validDirs = collectExpandableDirections(level, cx, cz, subMinX, subMinZ, parent, graph, relax);
                if (!validDirs.isEmpty()) {
                    createChildNode(level, cx, cz, subMinX, subMinZ, parent, validDirs.get(0), parent.branchSide, graph, relax);
                    added = true;
                    break;
                }
            }
            if (!added) break;
        }
    }

    private static List<MutableNode> pickWellSeparatedThreePits(
            ServerLevel level,
            int cx,
            int cz,
            List<MutableNode> leaves
    ) {
        if (leaves.size() <= 3) {
            return new ArrayList<>(leaves);
        }
        // Favor flatter leaf cells for rigid 7x7 NBT pits when distance is comparable
        leaves.sort(Comparator.comparingInt((MutableNode n) -> {
            int cellX = cx + n.gx * CELL_SIZE;
            int cellZ = cz + n.gz * CELL_SIZE;
            return -(n.depth * 12 + (n.gx * n.gx + n.gz * n.gz) * 4 - sampleCellTerrainSpread(level, cellX, cellZ, 2) * 4);
        }));

        List<MutableNode> picked = new ArrayList<>(3);
        picked.add(leaves.get(0));
        // Pick second from opposite trunk if available, else farthest from picked[0]
        MutableNode second = null;
        int bestScore2 = Integer.MIN_VALUE;
        for (int i = 1; i < leaves.size(); i++) {
            MutableNode cand = leaves.get(i);
            int dSq = (cand.gx - picked.get(0).gx) * (cand.gx - picked.get(0).gx)
                    + (cand.gz - picked.get(0).gz) * (cand.gz - picked.get(0).gz);
            int spread = sampleCellTerrainSpread(level, cx + cand.gx * CELL_SIZE, cz + cand.gz * CELL_SIZE, 2);
            int score = dSq * 10 + (cand.branchSide != picked.get(0).branchSide ? 25 : 0) + cand.depth * 3 - spread * 4;
            if (score > bestScore2) {
                bestScore2 = score;
                second = cand;
            }
        }
        if (second != null) picked.add(second);

        MutableNode third = null;
        int bestScore3 = Integer.MIN_VALUE;
        for (MutableNode cand : leaves) {
            if (picked.contains(cand)) continue;
            int minDistSq = Integer.MAX_VALUE;
            for (MutableNode p : picked) {
                int dSq = (cand.gx - p.gx) * (cand.gx - p.gx) + (cand.gz - p.gz) * (cand.gz - p.gz);
                minDistSq = Math.min(minDistSq, dSq);
            }
            int spread = sampleCellTerrainSpread(level, cx + cand.gx * CELL_SIZE, cz + cand.gz * CELL_SIZE, 2);
            int score = minDistSq * 10 + cand.depth * 2 - spread * 4;
            if (score > bestScore3) {
                bestScore3 = score;
                third = cand;
            }
        }
        if (third != null) picked.add(third);
        return picked;
    }

    public static TrenchInteriorBounds computeBounds(TrenchGraphLayout layout) {
        Map<Long, TrenchNode> nodeByKey = new HashMap<>();
        TrenchNode bunkerNode = null;
        for (TrenchNode n : layout.nodes()) {
            nodeByKey.put(n.key(), n);
            if (n.type() == NodeType.BUNKER) {
                bunkerNode = n;
            }
        }
        int cx = layout.cx();
        int cz = layout.cz();

        List<BoundingBox> perimeterBoxes = new ArrayList<>();
        List<BoundingBox> bunkerAndAdjBoxes = new ArrayList<>();
        Map<Long, BoundingBox> pitBoxByCellKey = new LinkedHashMap<>();
        List<BoundingBox> trenchAndBunkerBoxes = new ArrayList<>();
        List<BoundingBox> allInteriorBoxes = new ArrayList<>();

        for (TrenchNode node : layout.nodes()) {
            int minGy = node.groundY();
            int maxGy = node.groundY();
            if (node.type() != NodeType.BUNKER && node.type() != NodeType.MORTAR_PIT && node.type() != NodeType.MG_PIT) {
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if ((node.openMask() & bitForDir(d)) == 0) continue;
                    TrenchNode nb = nodeByKey.get(packGridKey(node.gx() + d.getStepX(), node.gz() + d.getStepZ()));
                    if (nb != null) {
                        minGy = Math.min(minGy, nb.groundY());
                        maxGy = Math.max(maxGy, nb.groundY());
                    }
                }
                minGy -= 1;
                maxGy += 1;
            }

            if (node.type() == NodeType.BUNKER) {
                perimeterBoxes.add(new BoundingBox(cx - 4, minGy - 2, cz - 4, cx + 4, maxGy + 3, cz + 4));
                BoundingBox roomBox = new BoundingBox(cx - 3, minGy - 2, cz - 3, cx + 3, maxGy + 2, cz + 3);
                BoundingBox doorBox = layout.bunkerNorthSouth()
                        ? new BoundingBox(cx - 1, minGy - 2, cz - 4, cx + 1, maxGy + 2, cz + 4)
                        : new BoundingBox(cx - 4, minGy - 2, cz - 1, cx + 4, maxGy + 2, cz + 1);
                bunkerAndAdjBoxes.add(roomBox);
                bunkerAndAdjBoxes.add(doorBox);
                trenchAndBunkerBoxes.add(roomBox);
                trenchAndBunkerBoxes.add(doorBox);
                allInteriorBoxes.add(roomBox);
                allInteriorBoxes.add(doorBox);
                continue;
            }

            int cellMinX = cx + node.gx() * CELL_SIZE - 3;
            int cellMinZ = cz + node.gz() * CELL_SIZE - 3;
            perimeterBoxes.add(new BoundingBox(
                    cellMinX, minGy - 2, cellMinZ,
                    cellMinX + CELL_SIZE - 1, maxGy + 3, cellMinZ + CELL_SIZE - 1));

            if (node.type() == NodeType.MORTAR_PIT || node.type() == NodeType.MG_PIT) {
                BoundingBox pitInterior = new BoundingBox(
                        cellMinX + 1, minGy - 2, cellMinZ + 1,
                        cellMinX + CELL_SIZE - 2, maxGy + 2, cellMinZ + CELL_SIZE - 2);
                pitBoxByCellKey.put(node.key(), pitInterior);
                allInteriorBoxes.add(pitInterior);
                continue;
            }

            // Tight 3-wide interior corridor boxes (center hub + only active open arms; excludes walls & ramps)
            List<BoundingBox> cellInteriors = new ArrayList<>(5);
            cellInteriors.add(new BoundingBox(
                    cellMinX + 2, minGy - 2, cellMinZ + 2,
                    cellMinX + 4, maxGy + 2, cellMinZ + 4));
            int mask = node.openMask();
            if ((mask & MASK_N) != 0) {
                cellInteriors.add(new BoundingBox(cellMinX + 2, minGy - 2, cellMinZ, cellMinX + 4, maxGy + 2, cellMinZ + 1));
            }
            if ((mask & MASK_S) != 0) {
                cellInteriors.add(new BoundingBox(cellMinX + 2, minGy - 2, cellMinZ + 5, cellMinX + 4, maxGy + 2, cellMinZ + 6));
            }
            if ((mask & MASK_W) != 0) {
                cellInteriors.add(new BoundingBox(cellMinX, minGy - 2, cellMinZ + 2, cellMinX + 1, maxGy + 2, cellMinZ + 4));
            }
            if ((mask & MASK_E) != 0) {
                cellInteriors.add(new BoundingBox(cellMinX + 5, minGy - 2, cellMinZ + 2, cellMinX + 6, maxGy + 2, cellMinZ + 4));
            }
            if (Math.abs(node.gx()) + Math.abs(node.gz()) <= 1) {
                bunkerAndAdjBoxes.addAll(cellInteriors);
            }
            trenchAndBunkerBoxes.addAll(cellInteriors);
            allInteriorBoxes.addAll(cellInteriors);
        }

        return new TrenchInteriorBounds(
                List.copyOf(perimeterBoxes),
                List.copyOf(bunkerAndAdjBoxes),
                Map.copyOf(pitBoxByCellKey),
                List.copyOf(trenchAndBunkerBoxes),
                List.copyOf(allInteriorBoxes)
        );
    }

    private static long packBlockKey(int wx, int wz) {
        return (((long) wx) << 32) | (wz & 0xFFFFFFFFL);
    }

    private static final class SpineNode {
        final int id;
        final boolean pinned;
        final int rawY;
        int y;
        int maxAllowedY = Integer.MAX_VALUE;
        final Set<Integer> neighbors = new LinkedHashSet<>();

        SpineNode(int id, boolean pinned, int rawY) {
            this.id = id;
            this.pinned = pinned;
            this.rawY = rawY;
            this.y = rawY;
        }
    }

    /**
     * Pass 0 read-only heightfield pre-scan:
     * Pins rigid NBT room footprints (Bunker, Mortar Pits, MG Pit) to their node groundY, keeps 3x3 trench
     * corners/T-hubs level at their hub height, samples every 1-block trench arm slice against bare terrain,
     * applies smoothing + iterative 1-block Lipschitz relaxation (|dH| <= 1 per block) so slopes hug terrain.
     */
    private static Map<Long, Integer> computeContinuousSpineHeightMap(
            ServerLevel level,
            TrenchGraphLayout layout,
            Map<Long, TrenchNode> nodeByKey
    ) {
        int cx = layout.cx();
        int cz = layout.cz();
        List<SpineNode> spineNodes = new ArrayList<>();
        Map<Long, Integer> blockToId = new HashMap<>();

        // 1. Register pinned hero rooms first (Bunker 9x9, Mortar/MG Pits 7x7)
        TrenchNode bunkerNode = null;
        for (TrenchNode node : layout.nodes()) {
            if (node.type() == NodeType.BUNKER) {
                bunkerNode = node;
                int id = spineNodes.size();
                spineNodes.add(new SpineNode(id, true, node.groundY()));
                for (int dx = -4; dx <= 4; dx++) {
                    for (int dz = -4; dz <= 4; dz++) {
                        blockToId.put(packBlockKey(cx + dx, cz + dz), id);
                    }
                }
            } else if (node.type() == NodeType.MORTAR_PIT || node.type() == NodeType.MG_PIT) {
                int id = spineNodes.size();
                spineNodes.add(new SpineNode(id, true, node.groundY()));
                int pcx = cx + node.gx() * CELL_SIZE;
                int pcz = cz + node.gz() * CELL_SIZE;
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dz = -3; dz <= 3; dz++) {
                        blockToId.put(packBlockKey(pcx + dx, pcz + dz), id);
                    }
                }
            }
        }

        // Track pixel -> allowed neighbor port connections for adjacency wiring
        List<long[]> candidateEdges = new ArrayList<>();

        // 2. Register unpinned trench spine slices
        for (TrenchNode node : layout.nodes()) {
            if (node.type() == NodeType.BUNKER || node.type() == NodeType.MORTAR_PIT || node.type() == NodeType.MG_PIT) {
                continue;
            }
            int cellCx = cx + node.gx() * CELL_SIZE;
            int cellCz = cz + node.gz() * CELL_SIZE;
            int mask = node.openMask();

            if (node.type() == NodeType.TRENCH_STRAIGHT) {
                Direction axisDir = ((mask & (MASK_N | MASK_S)) != 0) ? Direction.SOUTH : Direction.EAST;
                for (int k = -3; k <= 3; k++) {
                    int wx = cellCx + axisDir.getStepX() * k;
                    int wz = cellCz + axisDir.getStepZ() * k;
                    long bKey = packBlockKey(wx, wz);
                    if (blockToId.containsKey(bKey)) {
                        continue; // Already claimed by overlapping 9x9 Bunker wall at cx+-4 / cz+-4
                    }
                    int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
                    int rawY = (surfY != Integer.MIN_VALUE) ? (surfY - 1) : node.groundY();
                    int id = spineNodes.size();
                    SpineNode sn = new SpineNode(id, false, rawY);
                    if (bunkerNode != null && isBunkerThresholdSlice(cx, cz, bunkerNode, wx, wz)) {
                        sn.maxAllowedY = bunkerNode.groundY();
                    }
                    spineNodes.add(sn);
                    blockToId.put(bKey, id);
                }
                for (int k = -3; k <= 2; k++) {
                    int x1 = cellCx + axisDir.getStepX() * k;
                    int z1 = cellCz + axisDir.getStepZ() * k;
                    int x2 = cellCx + axisDir.getStepX() * (k + 1);
                    int z2 = cellCz + axisDir.getStepZ() * (k + 1);
                    candidateEdges.add(new long[] { packBlockKey(x1, z1), packBlockKey(x2, z2) });
                }
            } else {
                // TRENCH_CORNER, TRENCH_T, TRENCH_END: 3x3 center hub stays flat; arms k=2..3 sample contour
                int hubRaw = sampleCellTerrainGroundY(level, cellCx, cellCz, 1);
                if (hubRaw == Integer.MIN_VALUE) {
                    hubRaw = node.groundY();
                }
                int hubId = spineNodes.size();
                SpineNode hubSn = new SpineNode(hubId, false, hubRaw);
                spineNodes.add(hubSn);
                blockToId.put(packBlockKey(cellCx, cellCz), hubId);

                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if ((mask & bitForDir(d)) == 0) continue;
                    // k = 1 shares hubId
                    int k1x = cellCx + d.getStepX();
                    int k1z = cellCz + d.getStepZ();
                    long k1Key = packBlockKey(k1x, k1z);
                    blockToId.putIfAbsent(k1Key, hubId);

                    long prevKey = k1Key;
                    for (int k = 2; k <= 3; k++) {
                        int wx = cellCx + d.getStepX() * k;
                        int wz = cellCz + d.getStepZ() * k;
                        long bKey = packBlockKey(wx, wz);
                        if (!blockToId.containsKey(bKey)) {
                            int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
                            int rawY = (surfY != Integer.MIN_VALUE) ? (surfY - 1) : node.groundY();
                            int id = spineNodes.size();
                            SpineNode sn = new SpineNode(id, false, rawY);
                            if (bunkerNode != null && isBunkerThresholdSlice(cx, cz, bunkerNode, wx, wz)) {
                                sn.maxAllowedY = bunkerNode.groundY();
                            }
                            spineNodes.add(sn);
                            blockToId.put(bKey, id);
                        }
                        candidateEdges.add(new long[] { prevKey, bKey });
                        prevKey = bKey;
                    }
                }
            }

            // Seam connections into open neighboring cells / rooms
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if ((mask & bitForDir(d)) == 0) continue;
                int ex = cellCx + d.getStepX() * 3;
                int ez = cellCz + d.getStepZ() * 3;
                int nx = ex + d.getStepX();
                int nz = ez + d.getStepZ();
                candidateEdges.add(new long[] { packBlockKey(ex, ez), packBlockKey(nx, nz) });
            }
        }

        for (long[] pair : candidateEdges) {
            Integer idA = blockToId.get(pair[0]);
            Integer idB = blockToId.get(pair[1]);
            if (idA != null && idB != null && !idA.equals(idB)) {
                spineNodes.get(idA).neighbors.add(idB);
                spineNodes.get(idB).neighbors.add(idA);
            }
        }

        // Enforce threshold upper bounds before smoothing
        for (SpineNode sn : spineNodes) {
            if (!sn.pinned && sn.y > sn.maxAllowedY) {
                sn.y = sn.maxAllowedY;
            }
        }

        // 3. Two gentle smoothing passes toward neighbor heights while anchoring to rawY
        for (int pass = 0; pass < 2; pass++) {
            int[] nextY = new int[spineNodes.size()];
            for (int i = 0; i < spineNodes.size(); i++) {
                SpineNode sn = spineNodes.get(i);
                if (sn.pinned || sn.neighbors.isEmpty()) {
                    nextY[i] = sn.y;
                    continue;
                }
                float sum = 2.0F * sn.rawY;
                for (int nbId : sn.neighbors) {
                    sum += spineNodes.get(nbId).y;
                }
                int smoothed = Math.round(sum / (2.0F + sn.neighbors.size()));
                nextY[i] = Math.min(sn.maxAllowedY, smoothed);
            }
            for (int i = 0; i < spineNodes.size(); i++) {
                if (!spineNodes.get(i).pinned) {
                    spineNodes.get(i).y = nextY[i];
                }
            }
        }

        // 4. Iterative 1-block Lipschitz relaxation (|u.y - v.y| <= 1) across every corridor edge
        for (int iter = 0; iter < 32; iter++) {
            boolean changed = false;
            for (SpineNode u : spineNodes) {
                for (int nbId : u.neighbors) {
                    if (u.id >= nbId) continue;
                    SpineNode v = spineNodes.get(nbId);
                    if (v.y > u.y + 1) {
                        if (u.pinned && !v.pinned) {
                            v.y = u.y + 1;
                            changed = true;
                        } else if (!u.pinned && v.pinned) {
                            int cand = v.y - 1;
                            if (cand <= u.maxAllowedY) {
                                u.y = cand;
                            } else {
                                // v.pinned cannot descend; handled symmetrically if needed
                            }
                            changed = true;
                        } else if (!u.pinned && !v.pinned) {
                            int errU = Math.abs((u.y + 1) - u.rawY);
                            int errV = Math.abs((v.y - 1) - v.rawY);
                            if (u.y + 1 <= u.maxAllowedY && (errU < errV || v.y > v.maxAllowedY)) {
                                u.y++;
                            } else {
                                v.y--;
                            }
                            changed = true;
                        }
                    } else if (u.y > v.y + 1) {
                        if (v.pinned && !u.pinned) {
                            u.y = Math.min(u.maxAllowedY, v.y + 1);
                            changed = true;
                        } else if (!v.pinned && u.pinned) {
                            v.y = Math.min(v.maxAllowedY, u.y - 1);
                            changed = true;
                        } else if (!u.pinned && !v.pinned) {
                            int errV = Math.abs((v.y + 1) - v.rawY);
                            int errU = Math.abs((u.y - 1) - u.rawY);
                            if (v.y + 1 <= v.maxAllowedY && (errV < errU || u.y > u.maxAllowedY)) {
                                v.y++;
                            } else {
                                u.y--;
                            }
                            changed = true;
                        }
                    }
                }
            }
            if (!changed) break;
        }

        // 5. Anti-dip pass: smooth single-tile degree-2 troughs (v1 == u+1 && v2 == u+1)
        for (SpineNode u : spineNodes) {
            if (u.pinned || u.neighbors.size() != 2 || u.y + 1 > u.maxAllowedY) continue;
            var it = u.neighbors.iterator();
            SpineNode a = spineNodes.get(it.next());
            SpineNode b = spineNodes.get(it.next());
            if (a.y == u.y + 1 && b.y == u.y + 1) {
                u.y++;
            }
        }

        Map<Long, Integer> result = new HashMap<>(blockToId.size());
        for (Map.Entry<Long, Integer> entry : blockToId.entrySet()) {
            result.put(entry.getKey(), spineNodes.get(entry.getValue()).y);
        }
        return result;
    }

    private static boolean isBunkerThresholdSlice(int cx, int cz, TrenchNode bunkerNode, int wx, int wz) {
        for (Direction d : Direction.Plane.HORIZONTAL) {
            if ((bunkerNode.openMask() & bitForDir(d)) == 0) continue;
            if (wx == cx + d.getStepX() * 5 && wz == cz + d.getStepZ() * 5) {
                return true;
            }
        }
        return false;
    }

    /**
     * Carves all dungeon trench cells hugging natural slope contours (|dH| <= 1 per block),
     * places the Central Bunker + 2 Mortar Pits + 1 MG Pit native NBT templates, rearms Mortar
     * Mounts, and returns exact spawn coordinates & containment/perimeter bounding boxes.
     */
    public static TrenchRedoubtResult buildTrenchRedoubtDetailed(
            ServerLevel level,
            TrenchGraphLayout layout,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> mortarPositions = new ArrayList<>();
        List<BlockPos> mortarMountPositions = new ArrayList<>();
        List<BlockPos> rewardChestPositions = new ArrayList<>();
        List<BlockPos> cannoneerSpawns = new ArrayList<>();
        List<BoundingBox> cannoneerPitBoxes = new ArrayList<>();
        List<BlockPos> mgPitRapidbowSpawns = new ArrayList<>();
        List<BlockPos> trenchRapidbowSpawns = new ArrayList<>();
        List<BlockPos> trenchMarksmanSpawns = new ArrayList<>();
        List<BlockPos> assaultTargetPoints = new ArrayList<>();

        Map<Long, TrenchNode> nodeByKey = new HashMap<>();
        TrenchNode bunkerNode = null;
        for (TrenchNode n : layout.nodes()) {
            nodeByKey.put(n.key(), n);
            if (n.type() == NodeType.BUNKER) {
                bunkerNode = n;
            }
        }
        if (bunkerNode == null) {
            bunkerNode = layout.nodes().get(0);
        }

        int cx = layout.cx();
        int cz = layout.cz();
        BlockPos anchor = new BlockPos(cx, bunkerNode.groundY() + 1, cz).immutable();
        TrenchInteriorBounds bounds = computeBounds(layout);
        Map<Long, Integer> spineHeightMap = computeContinuousSpineHeightMap(level, layout, nodeByKey);
        BoundingBox mgPitBox = bounds.perimeterBoxes().get(0); // overwritten by MG_PIT entry below

        // 1. Carve all trench cells first using the continuous contour-hugging spine heightfield
        for (TrenchNode node : layout.nodes()) {
            if (node.type() == NodeType.BUNKER || node.type() == NodeType.MORTAR_PIT || node.type() == NodeType.MG_PIT) {
                continue;
            }
            carveTrenchCell(level, cx, cz, node, nodeByKey, spineHeightMap, snapshot, allPlaced, assaultTargetPoints);
        }

        long lootSeedBase = level.getSeed() ^ ((long) cx * 341873128712L) ^ ((long) cz * 132897987541L);

        // 2. Place Central Command Bunker (9x6x9, native exits WEST & EAST)
        Rotation bunkerRot = layout.bunkerNorthSouth() ? Rotation.CLOCKWISE_90 : Rotation.NONE;
        BlockPos bunkerMin = new BlockPos(cx - 4, bunkerNode.groundY() - 2, cz - 4);
        BlockPos bunkerOrigin = MissionTemplatePlacer.computeOriginForMinCorner(bunkerMin, BUNKER_SIZE, bunkerRot);
        BlockPos commanderSpawn = MissionTemplatePlacer.transformLocalPos(bunkerOrigin, 4, 1, 4, bunkerRot);
        BlockPos eliteSpawn = MissionTemplatePlacer.transformLocalPos(bunkerOrigin, 4, 1, 5, bunkerRot);
        assaultTargetPoints.add(commanderSpawn);

        Optional<StructureTemplate> bunkerOpt = MissionTemplatePlacer.loadTemplate(level, BUNKER_TEMPLATE);
        if (bunkerOpt.isPresent()) {
            // Clear overhanging trees/grass above bunker roof & sides before placing
            MissionTemplatePlacer.clearAirAboveFootprint(
                    level, new BlockPos(cx - 4, bunkerNode.groundY(), cz - 4), 9, 6, 9, snapshot);
            BoundingBox bunkerBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, bunkerOpt.get(), bunkerOrigin, bunkerRot, snapshot, true);
            if (bunkerBox != null) {
                scanPlacedTemplateBlocks(level, bunkerBox, snapshot, allPlaced, rewardChestPositions,
                        null, null, LOOT_TRENCH_REDOUBT_BUNKER, lootSeedBase);
                // Ground bunker floor & wall base down cleanly into slopes
                for (int x = bunkerBox.minX(); x <= bunkerBox.maxX(); x++) {
                    for (int z = bunkerBox.minZ(); z <= bunkerBox.maxZ(); z++) {
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, x, z, bunkerMin.getY() - 1,
                                Blocks.COBBLESTONE.defaultBlockState(), Blocks.COARSE_DIRT.defaultBlockState(),
                                allPlaced, snapshot);
                    }
                }
            }
        }

        // 3. Place 2 Mortar Pits + 1 MG Pit (7x4x7, native entrance mouth facing SOUTH)
        Optional<StructureTemplate> mortarPitOpt = MissionTemplatePlacer.loadTemplate(level, MORTAR_PIT_TEMPLATE);
        Optional<StructureTemplate> mgPitOpt = MissionTemplatePlacer.loadTemplate(level, MG_PIT_TEMPLATE);

        for (TrenchNode node : layout.nodes()) {
            if (node.type() != NodeType.MORTAR_PIT && node.type() != NodeType.MG_PIT) {
                continue;
            }
            int pitCx = cx + node.gx() * CELL_SIZE;
            int pitCz = cz + node.gz() * CELL_SIZE;
            int pitMinX = pitCx - 3;
            int pitMinZ = pitCz - 3;
            BlockPos pitMin = new BlockPos(pitMinX, node.groundY() - 2, pitMinZ);

            Direction mouthDir = singleDirFromMask(node.openMask());
            Rotation pitRot = MissionTemplatePlacer.rotationBetween(Direction.SOUTH, mouthDir);
            BlockPos pitOrigin = MissionTemplatePlacer.computeOriginForMinCorner(pitMin, PIT_SIZE, pitRot);

            Optional<StructureTemplate> tmpl = (node.type() == NodeType.MORTAR_PIT) ? mortarPitOpt : mgPitOpt;
            if (tmpl.isPresent()) {
                clearPitSkyAbove(level, pitMin, snapshot, allPlaced);
                BoundingBox pitBox = MissionTemplatePlacer.placeRotatedTemplate(
                        level, tmpl.get(), pitOrigin, pitRot, snapshot, true);
                if (pitBox != null) {
                    scanPlacedTemplateBlocks(level, pitBox, snapshot, allPlaced, null,
                            mortarPositions, mortarMountPositions, null, lootSeedBase);
                    for (int x = pitBox.minX(); x <= pitBox.maxX(); x++) {
                        for (int z = pitBox.minZ(); z <= pitBox.maxZ(); z++) {
                            MissionTemplatePlacer.buildTowerFoundationColumn(
                                    level, x, z, pitMin.getY() - 1,
                                    Blocks.COBBLESTONE.defaultBlockState(), Blocks.COARSE_DIRT.defaultBlockState(),
                                    allPlaced, snapshot);
                        }
                    }
                }
            }

            // If parent trench starts 1 block higher than the pit floor, place ascending stairs at the pit mouth
            int adjX = pitCx + mouthDir.getStepX() * 4;
            int adjZ = pitCz + mouthDir.getStepZ() * 4;
            int adjSliceY = spineHeightMap.getOrDefault(packBlockKey(adjX, adjZ), node.groundY());
            if (adjSliceY > node.groundY()) {
                int stepY = node.groundY() - 1;
                BlockState stepStair = Blocks.COBBLESTONE_STAIRS.defaultBlockState()
                        .setValue(StairBlock.FACING, mouthDir)
                        .setValue(StairBlock.HALF, Half.BOTTOM);
                BlockState airState = Blocks.AIR.defaultBlockState();
                int mouthX = pitCx + mouthDir.getStepX() * 3;
                int mouthZ = pitCz + mouthDir.getStepZ() * 3;
                for (int off = -1; off <= 1; off++) {
                    int wx = (mouthDir.getAxis() == Direction.Axis.X) ? mouthX : (mouthX + off);
                    int wz = (mouthDir.getAxis() == Direction.Axis.Z) ? mouthZ : (mouthZ + off);
                    if (!level.hasChunkAt(new BlockPos(wx, stepY, wz))) continue;
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, stepY, wz), stepStair, allPlaced);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, stepY + 1, wz), airState, allPlaced);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, stepY + 2, wz), airState, allPlaced);
                }
            }

            BoundingBox interiorPitBox = bounds.pitBoxByCellKey().getOrDefault(
                    node.key(),
                    new BoundingBox(pitMinX + 1, node.groundY() - 2, pitMinZ + 1, pitMinX + 5, node.groundY() + 2, pitMinZ + 5));
            if (node.type() == NodeType.MORTAR_PIT) {
                BlockPos cannoneerPos = MissionTemplatePlacer.transformLocalPos(pitOrigin, 3, 1, 5, pitRot);
                cannoneerSpawns.add(cannoneerPos);
                cannoneerPitBoxes.add(interiorPitBox);
            } else {
                mgPitBox = interiorPitBox;
                mgPitRapidbowSpawns.add(MissionTemplatePlacer.transformLocalPos(pitOrigin, 1, 2, 2, pitRot));
                mgPitRapidbowSpawns.add(MissionTemplatePlacer.transformLocalPos(pitOrigin, 3, 2, 1, pitRot));
                mgPitRapidbowSpawns.add(MissionTemplatePlacer.transformLocalPos(pitOrigin, 5, 2, 2, pitRot));
            }
        }

        // 4. Distribute strictly-contained Trench-Line Garrison (2 Rapidbows + 8 upgradeable Marksmen)
        List<TrenchNode> trenchCells = new ArrayList<>();
        for (TrenchNode n : layout.nodes()) {
            if (n.type() == NodeType.TRENCH_STRAIGHT
                    || n.type() == NodeType.TRENCH_CORNER
                    || n.type() == NodeType.TRENCH_T
                    || n.type() == NodeType.TRENCH_END) {
                trenchCells.add(n);
            }
        }
        // Sort deeper nodes first so Rapidbows hold prominent outer firing junctions
        trenchCells.sort(Comparator.comparingInt((TrenchNode n) -> -(Math.abs(n.gx()) + Math.abs(n.gz()))));

        Set<Long> rapidbowCells = new LinkedHashSet<>();
        for (TrenchNode cell : trenchCells) {
            if (trenchRapidbowSpawns.size() >= 2) break;
            if (Math.abs(cell.gx()) + Math.abs(cell.gz()) >= 2 || trenchCells.size() <= 3) {
                trenchRapidbowSpawns.add(resolveTrenchSpawnPos(level, cx + cell.gx() * CELL_SIZE, cz + cell.gz() * CELL_SIZE, cell.groundY(), spineHeightMap));
                rapidbowCells.add(cell.key());
            }
        }
        for (int i = 0; trenchRapidbowSpawns.size() < 2 && i < trenchCells.size(); i++) {
            TrenchNode cell = trenchCells.get(i);
            if (rapidbowCells.add(cell.key())) {
                trenchRapidbowSpawns.add(resolveTrenchSpawnPos(level, cx + cell.gx() * CELL_SIZE, cz + cell.gz() * CELL_SIZE, cell.groundY(), spineHeightMap));
            }
        }

        // Populate 8 Marksman spawns distributed strictly along the 3-wide interior trench corridors
        List<TrenchNode> marksmanPool = new ArrayList<>();
        for (TrenchNode cell : trenchCells) {
            if (!rapidbowCells.contains(cell.key())) {
                marksmanPool.add(cell);
            }
        }
        if (marksmanPool.isEmpty()) {
            marksmanPool.addAll(trenchCells);
        }
        int cellIdx = 0;
        for (int m = 0; m < 8 && !marksmanPool.isEmpty(); m++) {
            TrenchNode cell = marksmanPool.get(cellIdx % marksmanPool.size());
            cellIdx++;
            int centerWorldX = cx + cell.gx() * CELL_SIZE;
            int centerWorldZ = cz + cell.gz() * CELL_SIZE;
            int sx = centerWorldX;
            int sz = centerWorldZ;
            if (m >= marksmanPool.size()) {
                List<Direction> openDirs = new ArrayList<>(4);
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if ((cell.openMask() & bitForDir(d)) != 0) {
                        openDirs.add(d);
                    }
                }
                if (!openDirs.isEmpty()) {
                    Direction offsetDir = openDirs.get(m % openDirs.size());
                    sx += offsetDir.getStepX();
                    sz += offsetDir.getStepZ();
                }
            }
            BlockPos candidate = resolveTrenchSpawnPos(level, sx, sz, cell.groundY(), spineHeightMap);
            if (level.hasChunkAt(candidate) && level.getBlockState(candidate).isAir()
                    && level.getBlockState(candidate.above()).isAir()
                    && !level.getBlockState(candidate.below()).isAir()) {
                trenchMarksmanSpawns.add(candidate);
            } else {
                trenchMarksmanSpawns.add(resolveTrenchSpawnPos(level, centerWorldX, centerWorldZ, cell.groundY(), spineHeightMap));
            }
        }

        return new TrenchRedoubtResult(
                anchor,
                layout,
                mortarPositions,
                mortarMountPositions,
                rewardChestPositions,
                commanderSpawn,
                eliteSpawn,
                cannoneerSpawns,
                cannoneerPitBoxes,
                mgPitRapidbowSpawns,
                mgPitBox,
                trenchRapidbowSpawns,
                trenchMarksmanSpawns,
                bounds,
                bounds.perimeterBoxes(),
                assaultTargetPoints,
                new ArrayList<>(allPlaced)
        );
    }

    private static BlockPos resolveTrenchSpawnPos(
            ServerLevel level,
            int wx,
            int wz,
            int fallbackGroundY,
            Map<Long, Integer> spineHeightMap
    ) {
        int gy = spineHeightMap.getOrDefault(packBlockKey(wx, wz), fallbackGroundY);
        BlockPos base = new BlockPos(wx, gy - 1, wz);
        if (level.hasChunkAt(base) && !level.getBlockState(base).isAir()) {
            return base.above().immutable();
        }
        return base.immutable();
    }

    private static void carveTrenchCell(
            ServerLevel level,
            int cx,
            int cz,
            TrenchNode node,
            Map<Long, TrenchNode> nodeByKey,
            Map<Long, Integer> spineHeightMap,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            List<BlockPos> assaultTargetPoints
    ) {
        int minX = cx + node.gx() * CELL_SIZE - 3;
        int minZ = cz + node.gz() * CELL_SIZE - 3;
        int gY = node.groundY();
        int mask = node.openMask();
        boolean openN = (mask & MASK_N) != 0;
        boolean openE = (mask & MASK_E) != 0;
        boolean openS = (mask & MASK_S) != 0;
        boolean openW = (mask & MASK_W) != 0;

        boolean isCorner = (node.type() == NodeType.TRENCH_CORNER);
        Rotation cornerRot = Rotation.NONE;
        if (isCorner) {
            // Canonical corner = open NORTH + open EAST
            if (openN && openE) cornerRot = Rotation.NONE;
            else if (openE && openS) cornerRot = Rotation.CLOCKWISE_90;
            else if (openS && openW) cornerRot = Rotation.CLOCKWISE_180;
            else cornerRot = Rotation.COUNTERCLOCKWISE_90;
        }

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState dirt = Blocks.COARSE_DIRT.defaultBlockState();

        // Precompute each tile's resolved slice height for uniform interior carving and surrounding wall height
        int[][] tileSliceY = new int[CELL_SIZE][CELL_SIZE];
        Direction[][] tileStairDir = new Direction[CELL_SIZE][CELL_SIZE];
        for (int lx = 0; lx < CELL_SIZE; lx++) {
            for (int lz = 0; lz < CELL_SIZE; lz++) {
                boolean interior = isLocalTrenchInterior(lx, lz, openN, openE, openS, openW, isCorner, cornerRot);
                if (!interior) {
                    tileSliceY[lx][lz] = Integer.MIN_VALUE;
                    continue;
                }
                int[] sp = resolveInteriorSliceSpinePos(minX, minZ, lx, lz, node);
                int sliceY = spineHeightMap.getOrDefault(packBlockKey(sp[0], sp[1]), gY);
                tileSliceY[lx][lz] = sliceY;
                tileStairDir[lx][lz] = resolveSliceAscendingDir(node, minX, minZ, lx, lz, sp[0], sp[1], sliceY, spineHeightMap);
            }
        }

        for (int lx = 0; lx < CELL_SIZE; lx++) {
            for (int lz = 0; lz < CELL_SIZE; lz++) {
                int wx = minX + lx;
                int wz = minZ + lz;
                boolean interior = tileSliceY[lx][lz] != Integer.MIN_VALUE;

                if (interior) {
                    int sliceY = tileSliceY[lx][lz];
                    if (!level.hasChunkAt(new BlockPos(wx, sliceY, wz))) continue;

                    BlockPos floorPos = new BlockPos(wx, sliceY - 2, wz);
                    BlockState floor = selectTrenchFloorBlock(wx, wz, lx, lz);
                    MissionTemplatePlacer.buildTowerFoundationColumn(level, wx, wz, sliceY - 3, cobble, dirt, allPlaced, snapshot);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, floorPos, floor, allPlaced);

                    Direction stairDir = tileStairDir[lx][lz];
                    if (stairDir != null) {
                        BlockState stepStair = Blocks.COBBLESTONE_STAIRS.defaultBlockState()
                                .setValue(StairBlock.FACING, stairDir)
                                .setValue(StairBlock.HALF, Half.BOTTOM);
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, sliceY - 1, wz), stepStair, allPlaced);
                        for (int y = sliceY; y <= sliceY + 4; y++) {
                            BlockPos airPos = new BlockPos(wx, y, wz);
                            if (!level.getBlockState(airPos).isAir()) {
                                MissionTemplatePlacer.placeStructureBlock(level, snapshot, airPos, air, allPlaced);
                            }
                        }
                    } else if (isLocalTrenchCenterSpine(lx, lz, openN, openE, openS, openW)) {
                        for (int y = sliceY - 1; y <= sliceY + 4; y++) {
                            BlockPos airPos = new BlockPos(wx, y, wz);
                            if (!level.getBlockState(airPos).isAir()) {
                                MissionTemplatePlacer.placeStructureBlock(level, snapshot, airPos, air, allPlaced);
                            }
                        }
                    } else {
                        // Half-block slab elevation on trench path side blocks
                        MissionTemplatePlacer.placeStructureBlock(
                                level, snapshot, new BlockPos(wx, sliceY - 1, wz), selectTrenchSideSlab(wx, wz), allPlaced);
                        for (int y = sliceY; y <= sliceY + 4; y++) {
                            BlockPos airPos = new BlockPos(wx, y, wz);
                            if (!level.getBlockState(airPos).isAir()) {
                                MissionTemplatePlacer.placeStructureBlock(level, snapshot, airPos, air, allPlaced);
                            }
                        }
                    }
                } else if (touchesTrenchInterior(lx, lz, openN, openE, openS, openW, isCorner, cornerRot)) {
                    int wallY = gY;
                    int maxNbY = Integer.MIN_VALUE;
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            int nx = lx + dx;
                            int nz = lz + dz;
                            if (nx >= 0 && nx < CELL_SIZE && nz >= 0 && nz < CELL_SIZE && tileSliceY[nx][nz] != Integer.MIN_VALUE) {
                                maxNbY = Math.max(maxNbY, tileSliceY[nx][nz]);
                            }
                        }
                    }
                    if (maxNbY != Integer.MIN_VALUE) {
                        wallY = maxNbY;
                    }
                    if (!level.hasChunkAt(new BlockPos(wx, wallY, wz))) continue;

                    MissionTemplatePlacer.buildTowerFoundationColumn(level, wx, wz, wallY - 3, cobble, dirt, allPlaced, snapshot);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, wallY - 2, wz), cobble, allPlaced);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, wallY - 1, wz), selectGrittyWallBlock(wx, wallY - 1, wz), allPlaced);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, wallY, wz), selectGrittyWallBlock(wx, wallY, wz), allPlaced);
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, wallY + 1, wz), selectParapetRimSlab(wx, wz), allPlaced);
                    for (int y = wallY + 2; y <= wallY + 4; y++) {
                        BlockPos up = new BlockPos(wx, y, wz);
                        if (!level.getBlockState(up).isAir()) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, up, air, allPlaced);
                        }
                    }
                    if ((lx == 1 || lx == 5) && (lz == 1 || lz == 5) && (Math.abs(wx * 31 + wz * 17) % 5 == 0)) {
                        MissionTemplatePlacer.placeStructureBlock(
                                level, snapshot, new BlockPos(wx, wallY + 1, wz),
                                Blocks.STONE_BRICKS.defaultBlockState(), allPlaced);
                        MissionTemplatePlacer.placeStructureBlock(
                                level, snapshot, new BlockPos(wx, wallY + 2, wz),
                                Blocks.LANTERN.defaultBlockState(), allPlaced);
                    }
                }
            }
        }

        // Cut a terrain-following 3-wide cobblestone ramp exit into one unopened side if flagged
        if (node.hasSurfaceExit()) {
            Direction exitDir = pickUnopenedDirectionForExit(node.gx(), node.gz(), node.openMask(), nodeByKey.keySet());
            if (exitDir != null) {
                int hubY = spineHeightMap.getOrDefault(packBlockKey(minX + 3, minZ + 3), gY);
                BlockPos rampTop = buildSurfaceExitRamp(level, minX, minZ, hubY, exitDir, snapshot, allPlaced);
                assaultTargetPoints.add(rampTop);
            }
        }
    }

    private static int[] resolveInteriorSliceSpinePos(int minX, int minZ, int lx, int lz, TrenchNode node) {
        if (node.type() == NodeType.TRENCH_STRAIGHT) {
            if ((node.openMask() & (MASK_N | MASK_S)) != 0) {
                return new int[] { minX + 3, minZ + lz };
            }
            return new int[] { minX + lx, minZ + 3 };
        }
        if (lz <= 1 || lz >= 5) {
            return new int[] { minX + 3, minZ + lz };
        }
        if (lx <= 1 || lx >= 5) {
            return new int[] { minX + lx, minZ + 3 };
        }
        return new int[] { minX + 3, minZ + 3 };
    }

    private static Direction resolveSliceAscendingDir(
            TrenchNode node,
            int minX,
            int minZ,
            int lx,
            int lz,
            int spX,
            int spZ,
            int sliceY,
            Map<Long, Integer> spineHeightMap
    ) {
        if (node.type() == NodeType.TRENCH_STRAIGHT) {
            Direction[] dirs = ((node.openMask() & (MASK_N | MASK_S)) != 0)
                    ? new Direction[] { Direction.NORTH, Direction.SOUTH }
                    : new Direction[] { Direction.EAST, Direction.WEST };
            for (Direction d : dirs) {
                Integer nbY = spineHeightMap.get(packBlockKey(spX + d.getStepX(), spZ + d.getStepZ()));
                if (nbY != null && nbY == sliceY + 1) {
                    return d;
                }
            }
            return null;
        }

        // On junctions/corners, outer arm slices check their arm axis; hub inner edges (k=1) climb into rising outer arms
        if (lz <= 1 || lz >= 5) {
            for (Direction d : new Direction[] { Direction.NORTH, Direction.SOUTH }) {
                Integer nbY = spineHeightMap.get(packBlockKey(spX + d.getStepX(), spZ + d.getStepZ()));
                if (nbY != null && nbY == sliceY + 1) {
                    return d;
                }
            }
            return null;
        }
        if (lx <= 1 || lx >= 5) {
            for (Direction d : new Direction[] { Direction.EAST, Direction.WEST }) {
                Integer nbY = spineHeightMap.get(packBlockKey(spX + d.getStepX(), spZ + d.getStepZ()));
                if (nbY != null && nbY == sliceY + 1) {
                    return d;
                }
            }
            return null;
        }

        int mask = node.openMask();
        if (lz == 2 && (mask & MASK_N) != 0) {
            Integer outerY = spineHeightMap.get(packBlockKey(minX + 3, minZ + 1));
            if (outerY != null && outerY == sliceY + 1) return Direction.NORTH;
        }
        if (lz == 4 && (mask & MASK_S) != 0) {
            Integer outerY = spineHeightMap.get(packBlockKey(minX + 3, minZ + 5));
            if (outerY != null && outerY == sliceY + 1) return Direction.SOUTH;
        }
        if (lx == 2 && (mask & MASK_W) != 0) {
            Integer outerY = spineHeightMap.get(packBlockKey(minX + 1, minZ + 3));
            if (outerY != null && outerY == sliceY + 1) return Direction.WEST;
        }
        if (lx == 4 && (mask & MASK_E) != 0) {
            Integer outerY = spineHeightMap.get(packBlockKey(minX + 5, minZ + 3));
            if (outerY != null && outerY == sliceY + 1) return Direction.EAST;
        }
        return null;
    }

    private static boolean isLocalTrenchInterior(
            int lx, int lz,
            boolean openN, boolean openE, boolean openS, boolean openW,
            boolean isCorner, Rotation cornerRot
    ) {
        if (isCorner) {
            int[] uv = mapToCanonicalNE(lx, lz, cornerRot);
            int u = uv[0];
            int v = uv[1];
            // Canonical corner connects NORTH (u in 2..4, v <= 2) & EAST (u >= 4, v in 2..4)
            // Outer 45-degree chamfer cuts off (2, 4); inner 45-degree chamfer opens (5, 1)
            boolean northArm = (u >= 2 && u <= 4 && v <= 4);
            boolean eastArm = (v >= 2 && v <= 4 && u >= 2);
            if (u == 2 && v == 4) {
                return false; // Outer 45-deg bevel wall
            }
            if (u == 5 && v == 1) {
                return true; // Inner 45-deg bevel floor
            }
            return northArm || eastArm;
        }
        boolean center = (lx >= 2 && lx <= 4 && lz >= 2 && lz <= 4);
        if (center) return true;
        if (openN && lx >= 2 && lx <= 4 && lz <= 1) return true;
        if (openS && lx >= 2 && lx <= 4 && lz >= 5) return true;
        if (openW && lz >= 2 && lz <= 4 && lx <= 1) return true;
        if (openE && lz >= 2 && lz <= 4 && lx >= 5) return true;
        return false;
    }

    private static boolean isLocalTrenchCenterSpine(
            int lx, int lz,
            boolean openN, boolean openE, boolean openS, boolean openW
    ) {
        if (lx == 3 && lz == 3) return true;
        if (openN && lx == 3 && lz < 3) return true;
        if (openS && lx == 3 && lz > 3) return true;
        if (openW && lz == 3 && lx < 3) return true;
        if (openE && lz == 3 && lx > 3) return true;
        return false;
    }

    private static boolean touchesTrenchInterior(
            int lx, int lz,
            boolean openN, boolean openE, boolean openS, boolean openW,
            boolean isCorner, Rotation cornerRot
    ) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int nx = lx + dx;
                int nz = lz + dz;
                if (nx >= 0 && nx < CELL_SIZE && nz >= 0 && nz < CELL_SIZE
                        && isLocalTrenchInterior(nx, nz, openN, openE, openS, openW, isCorner, cornerRot)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int[] mapToCanonicalNE(int lx, int lz, Rotation rot) {
        // Inverse rotation mapping world-cell (lx, lz) into canonical (N+E) coordinates
        return switch (rot) {
            case CLOCKWISE_90 -> new int[] { lz, CELL_SIZE - 1 - lx };
            case CLOCKWISE_180 -> new int[] { CELL_SIZE - 1 - lx, CELL_SIZE - 1 - lz };
            case COUNTERCLOCKWISE_90 -> new int[] { CELL_SIZE - 1 - lz, lx };
            default -> new int[] { lx, lz };
        };
    }

    private static Direction pickUnopenedDirectionForExit(int gx, int gz, int openMask, Set<Long> occupiedKeys) {
        Direction fallback = null;
        int curDist = Math.abs(gx) + Math.abs(gz);
        for (Direction d : Direction.Plane.HORIZONTAL) {
            if ((openMask & bitForDir(d)) != 0) continue;
            int nx = gx + d.getStepX();
            int nz = gz + d.getStepZ();
            if (occupiedKeys.contains(packGridKey(nx, nz))) continue;
            if (Math.abs(nx) + Math.abs(nz) > curDist) {
                return d;
            }
            if (fallback == null) {
                fallback = d;
            }
        }
        return fallback;
    }

    private static BlockPos buildSurfaceExitRamp(
            ServerLevel level,
            int minX,
            int minZ,
            int gY,
            Direction exitDir,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState dirt = Blocks.COARSE_DIRT.defaultBlockState();
        BlockState stairLower = Blocks.COBBLESTONE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, exitDir)
                .setValue(StairBlock.HALF, Half.BOTTOM);

        // Inner ramp step at wall layer (index 1 from outside, bottom at gY-1) + outer edge meeting terrain
        int wallOffset = (exitDir == Direction.NORTH || exitDir == Direction.WEST) ? 1 : (CELL_SIZE - 2);
        int rimOffset = (exitDir == Direction.NORTH || exitDir == Direction.WEST) ? 0 : (CELL_SIZE - 1);

        int centerOutX = minX + (exitDir.getAxis() == Direction.Axis.X ? (rimOffset + exitDir.getStepX()) : 3);
        int centerOutZ = minZ + (exitDir.getAxis() == Direction.Axis.Z ? (rimOffset + exitDir.getStepZ()) : 3);
        int extSurf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, centerOutX, centerOutZ);
        int outerStepY = (extSurf != Integer.MIN_VALUE)
                ? Mth.clamp(extSurf - 1, gY - 1, gY + 1)
                : gY;

        for (int off = 2; off <= 4; off++) {
            int wxIn = minX + (exitDir.getAxis() == Direction.Axis.X ? wallOffset : off);
            int wzIn = minZ + (exitDir.getAxis() == Direction.Axis.Z ? wallOffset : off);
            int wxOut = minX + (exitDir.getAxis() == Direction.Axis.X ? rimOffset : off);
            int wzOut = minZ + (exitDir.getAxis() == Direction.Axis.Z ? rimOffset : off);

            if (level.hasChunkAt(new BlockPos(wxIn, gY, wzIn))) {
                MissionTemplatePlacer.buildTowerFoundationColumn(level, wxIn, wzIn, gY - 3, cobble, dirt, allPlaced, snapshot);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wxIn, gY - 2, wzIn), dirt, allPlaced);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wxIn, gY - 1, wzIn), stairLower, allPlaced);
                for (int y = gY; y <= gY + 3; y++) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wxIn, y, wzIn), air, allPlaced);
                }
            }
            if (level.hasChunkAt(new BlockPos(wxOut, outerStepY, wzOut))) {
                int rimY = (outerStepY >= gY) ? gY : (gY - 1);
                MissionTemplatePlacer.buildTowerFoundationColumn(level, wxOut, wzOut, rimY - 2, cobble, dirt, allPlaced, snapshot);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wxOut, rimY - 1, wzOut), dirt, allPlaced);
                BlockState outerBlock = (outerStepY >= gY)
                        ? stairLower
                        : Blocks.COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wxOut, rimY, wzOut), outerBlock, allPlaced);
                for (int y = rimY + 1; y <= rimY + 3; y++) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wxOut, y, wzOut), air, allPlaced);
                }
            }
        }
        int cx = minX + 3 + exitDir.getStepX() * 3;
        int cz = minZ + 3 + exitDir.getStepZ() * 3;
        return new BlockPos(cx, outerStepY + 1, cz).immutable();
    }

    private static void clearPitSkyAbove(
            ServerLevel level,
            BlockPos pitMin,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int lx = 0; lx < PIT_SIZE.getX(); lx++) {
            for (int lz = 0; lz < PIT_SIZE.getZ(); lz++) {
                for (int ly = 2; ly <= PIT_SIZE.getY() + 5; ly++) {
                    BlockPos p = pitMin.offset(lx, ly, lz);
                    if (!level.hasChunkAt(p)) continue;
                    if (!level.getBlockState(p).isAir()) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }
    }

    private static void scanPlacedTemplateBlocks(
            ServerLevel level,
            BoundingBox box,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            List<BlockPos> rewardChestPositions,
            List<BlockPos> mortarPositions,
            List<BlockPos> mortarMountPositions,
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
                    } else if (mortarPositions != null && state.is(WarfrontBlocks.MORTAR.get())) {
                        mortarPositions.add(imm);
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
                    } else if (mortarMountPositions != null && state.is(WarfrontBlocks.MORTAR_CANNON_MOUNT.get())) {
                        SalvageMachineryBlock.rearm(level, imm);
                        mortarMountPositions.add(imm);
                    }
                }
            }
        }
    }

    private static BlockState selectTrenchFloorBlock(int wx, int wz, int lx, int lz) {
        int h = Math.abs(wx * 73856093 ^ wz * 19349663);
        // Sparse dark oak duckboard accents along center lane
        if ((lx == 3 || lz == 3) && (h % 7 == 0)) {
            return Blocks.DARK_OAK_PLANKS.defaultBlockState();
        }
        if ((lx == 3 || lz == 3) && (h % 9 == 0)) {
            return Blocks.DARK_OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
        }
        int r = h % 6;
        if (r < 3) return Blocks.COARSE_DIRT.defaultBlockState();
        if (r < 5) return Blocks.PACKED_MUD.defaultBlockState();
        return Blocks.COBBLESTONE.defaultBlockState();
    }

    private static BlockState selectGrittyWallBlock(int wx, int wy, int wz) {
        int h = Math.abs(wx * 73856093 ^ wy * 19349663 ^ wz * 83492791) % 7;
        return switch (h) {
            case 0, 1 -> Blocks.STONE_BRICKS.defaultBlockState();
            case 2 -> Blocks.CRACKED_STONE_BRICKS.defaultBlockState();
            case 3 -> Blocks.MOSSY_STONE_BRICKS.defaultBlockState();
            case 4 -> Blocks.COBBLESTONE.defaultBlockState();
            case 5 -> Blocks.PACKED_MUD.defaultBlockState();
            default -> Blocks.COARSE_DIRT.defaultBlockState();
        };
    }

    private static BlockState selectTrenchSideSlab(int wx, int wz) {
        int h = Math.abs(wx * 49979687 ^ wz * 67867967) % 5;
        Block block = switch (h) {
            case 0, 1 -> Blocks.COBBLESTONE_SLAB;
            case 2, 3 -> Blocks.STONE_BRICK_SLAB;
            default -> Blocks.MUD_BRICK_SLAB;
        };
        return block.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
    }

    private static BlockState selectParapetRimSlab(int wx, int wz) {
        int h = Math.abs(wx * 49979687 ^ wz * 67867967) % 5;
        Block block = switch (h) {
            case 0, 1 -> Blocks.STONE_BRICK_SLAB;
            case 2 -> Blocks.COBBLESTONE_SLAB;
            case 3 -> Blocks.MOSSY_STONE_BRICK_SLAB;
            default -> Blocks.MUD_BRICK_SLAB;
        };
        return block.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
    }
}
