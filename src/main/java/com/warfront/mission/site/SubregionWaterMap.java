package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.claim.PlayerConstructionTracker;
import com.warfront.region.SubRegionPos;
import com.warfront.region.bridge.SubregionBridge;
import com.warfront.region.bridge.SubregionBridgeManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Hydrographic 64x64 (+ 6-block apron) surface map for deterministic River mission placement.
 *
 * Implements:
 * - Explicit UNKNOWN state for unloaded apron chunks (never treated as shoreline or open water)
 * - Natural-block protection whitelist + BlockEntity / PlayerConstructionTracker guards
 * - Contiguous 4-connected same-elevation water components + isolated per-component shore BFS
 * - Ice-as-Water detection (Blocks.ICE / FROSTED_ICE / PACKED_ICE treated as valid water surface)
 * - Base & SubregionBridge (+3 block margin) obstacle masking
 */
public final class SubregionWaterMap {

    public static final int SUBREGION_SIZE = SubRegionPos.SUBREGION_SIZE_BLOCKS; // 64
    public static final int PAD = 6;
    public static final int GRID_SIZE = SUBREGION_SIZE + 2 * PAD; // 76
    public static final int MAX_SHORE_DIST = 64;

    public enum CellType {
        DRY_LAND,
        WATER,
        BLOCKED,
        UNKNOWN
    }

    private final int subMinX;
    private final int subMinZ;
    private final int canonicalWaterY;
    private final CellType[][] types;
    private final int[][] surfaceY;
    private final int[][] waterDepth;
    private final int[][] skyClearHeight;
    private final int[][] shoreDist;
    private final boolean[][] frozenSurface;
    private final int[][] compId;
    private final int[] compWaterY;
    private final boolean[] compHasShore;
    private final int[] compCoreArea;

    private SubregionWaterMap(
            int subMinX,
            int subMinZ,
            CellType[][] types,
            int[][] surfaceY,
            int[][] waterDepth,
            int[][] skyClearHeight,
            boolean[][] frozenSurface
    ) {
        this.subMinX = subMinX;
        this.subMinZ = subMinZ;
        this.types = types;
        this.surfaceY = surfaceY;
        this.waterDepth = waterDepth;
        this.skyClearHeight = skyClearHeight;
        this.frozenSurface = frozenSurface;
        this.compId = new int[GRID_SIZE][GRID_SIZE];
        for (int gx = 0; gx < GRID_SIZE; gx++) {
            for (int gz = 0; gz < GRID_SIZE; gz++) {
                this.compId[gx][gz] = -1;
            }
        }

        List<Integer> cWaterY = new ArrayList<>();
        List<Integer> cCoreArea = new ArrayList<>();
        computeComponents(types, surfaceY, compId, cWaterY, cCoreArea);

        int nComps = cWaterY.size();
        this.compWaterY = new int[nComps];
        this.compHasShore = new boolean[nComps];
        this.compCoreArea = new int[nComps];
        int domY = 62;
        int bestCore = -1;
        for (int c = 0; c < nComps; c++) {
            this.compWaterY[c] = cWaterY.get(c);
            this.compCoreArea[c] = cCoreArea.get(c);
            if (this.compCoreArea[c] > bestCore) {
                bestCore = this.compCoreArea[c];
                domY = this.compWaterY[c];
            }
        }
        this.canonicalWaterY = domY;
        this.shoreDist = computePerComponentShoreDistanceBfs(types, compId, compHasShore);
    }

    public int subMinX() { return subMinX; }
    public int subMinZ() { return subMinZ; }
    public int canonicalWaterY() { return canonicalWaterY; }

    public static boolean areAllSubregionChunksLoaded(ServerLevel level, int rx, int rz, int sx, int sz) {
        if (level == null) return false;
        int minChunkX = (rx * 8) + (sx * 4);
        int minChunkZ = (rz * 8) + (sz * 4);
        for (int cx = minChunkX; cx < minChunkX + 4; cx++) {
            for (int cz = minChunkZ; cz < minChunkZ + 4; cz++) {
                if (!level.hasChunk(cx, cz)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Explicit safety whitelist ensuring natural terrain/foliage/ice/water can be cleared or dredged
     * while protecting player constructions, Warfront blocks, and any BlockEntities.
     */
    public static boolean isSafeNaturalModifiableBlock(
            BlockState state,
            BlockPos pos,
            Set<BlockPos> trackedPlayerBlocks
    ) {
        if (state == null || state.isAir()) {
            return true;
        }
        if (trackedPlayerBlocks != null && trackedPlayerBlocks.contains(pos)) {
            return false;
        }
        if (state.hasBlockEntity()) {
            return false;
        }
        if (Warfront.MOD_ID.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) {
            return false;
        }
        return state.is(Blocks.WATER)
                || isIceBlock(state)
                || state.is(Blocks.SNOW)
                || state.is(Blocks.SNOW_BLOCK)
                || state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.TERRACOTTA)
                || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.LOGS)
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.SMALL_FLOWERS)
                || state.is(BlockTags.REPLACEABLE)
                || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.SANDSTONE)
                || state.is(Blocks.RED_SANDSTONE)
                || state.is(Blocks.MUD)
                || state.is(Blocks.PACKED_MUD)
                || state.is(Blocks.MYCELIUM)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.ROOTED_DIRT)
                || state.is(Blocks.KELP)
                || state.is(Blocks.KELP_PLANT)
                || state.is(Blocks.SEAGRASS)
                || state.is(Blocks.TALL_SEAGRASS)
                || state.is(Blocks.LILY_PAD)
                || state.is(Blocks.SUGAR_CANE)
                || state.is(Blocks.VINE)
                || state.is(Blocks.MOSS_BLOCK)
                || state.is(Blocks.MOSS_CARPET)
                || state.is(Blocks.DRIPSTONE_BLOCK)
                || state.is(Blocks.CALCITE)
                || state.is(Blocks.TUFF);
    }

    /**
     * Scans a live ServerLevel subregion (+6 border apron where loaded) and computes multi-elevation
     * water components + isolated per-component BFS shore distances.
     */
    public static SubregionWaterMap capture(ServerLevel level, int rx, int rz, int sx, int sz) {
        long startNano = System.nanoTime();
        int subMinX = rx * 128 + sx * SUBREGION_SIZE;
        int subMinZ = rz * 128 + sz * SUBREGION_SIZE;

        CellType[][] types = new CellType[GRID_SIZE][GRID_SIZE];
        int[][] surfY = new int[GRID_SIZE][GRID_SIZE];
        int[][] depth = new int[GRID_SIZE][GRID_SIZE];
        int[][] clearH = new int[GRID_SIZE][GRID_SIZE];
        boolean[][] frozen = new boolean[GRID_SIZE][GRID_SIZE];

        Set<BlockPos> trackedPlayerBlocks =
                PlayerConstructionTracker.getInstance().collectTrackedPositionsNearSubregion(rx, rz, sx, sz);

        SubregionBridge bridge = SubregionBridgeManager.getBridge(level, rx, rz, sx, sz);
        int bMinX = Integer.MAX_VALUE, bMaxX = Integer.MIN_VALUE;
        int bMinZ = Integer.MAX_VALUE, bMaxZ = Integer.MIN_VALUE;
        if (bridge != null) {
            int halfW = (bridge.width() / 2) + 3;
            if (bridge.axis() == net.minecraft.core.Direction.Axis.X) {
                bMinX = Math.min(bridge.bankA().getX(), bridge.bankB().getX()) - 3;
                bMaxX = Math.max(bridge.bankA().getX(), bridge.bankB().getX()) + 3;
                bMinZ = bridge.centerAnchor().getZ() - halfW;
                bMaxZ = bridge.centerAnchor().getZ() + halfW;
            } else {
                bMinZ = Math.min(bridge.bankA().getZ(), bridge.bankB().getZ()) - 3;
                bMaxZ = Math.max(bridge.bankA().getZ(), bridge.bankB().getZ()) + 3;
                bMinX = bridge.centerAnchor().getX() - halfW;
                bMaxX = bridge.centerAnchor().getX() + halfW;
            }
        }

        int minBuildY = level.getMinBuildHeight() + 1;
        int maxBuildY = level.getMaxBuildHeight() - 1;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int gx = 0; gx < GRID_SIZE; gx++) {
            int lx = gx - PAD;
            int wx = subMinX + lx;
            for (int gz = 0; gz < GRID_SIZE; gz++) {
                int lz = gz - PAD;
                int wz = subMinZ + lz;

                if (!level.hasChunk(wx >> 4, wz >> 4)) {
                    types[gx][gz] = CellType.UNKNOWN;
                    continue;
                }

                if (MissionSiteAnchorResolver.isCollidingWithBase(level, rx, rz, wx, wz, 2, 2)
                        || (bridge != null && wx >= bMinX && wx <= bMaxX && wz >= bMinZ && wz <= bMaxZ)) {
                    types[gx][gz] = CellType.BLOCKED;
                    continue;
                }

                int topY = Math.min(maxBuildY, level.getHeight(Heightmap.Types.WORLD_SURFACE, wx, wz));
                CellType foundType = CellType.BLOCKED;
                int foundY = level.getSeaLevel() - 1;
                int foundDepth = 0;
                boolean isIce = false;

                mpos.set(wx, topY, wz);
                for (int y = topY; y >= minBuildY; y--) {
                    mpos.setY(y);
                    BlockState state = level.getBlockState(mpos);
                    if (state.isAir()) {
                        continue;
                    }
                    if (!isSafeNaturalModifiableBlock(state, mpos, trackedPlayerBlocks)) {
                        foundType = CellType.BLOCKED;
                        break;
                    }
                    if (state.is(Blocks.LAVA) || state.is(Blocks.MAGMA_BLOCK)) {
                        foundType = CellType.BLOCKED;
                        break;
                    }
                    if (isWaterOrRiverIce(level, mpos, state)) {
                        foundType = CellType.WATER;
                        foundY = y;
                        isIce = isIceBlock(state);
                        foundDepth = measureWaterDepth(level, wx, y, wz, minBuildY);
                        break;
                    }
                    if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(state)) {
                        continue;
                    }
                    if (state.blocksMotion()) {
                        foundType = CellType.DRY_LAND;
                        foundY = y;
                        break;
                    }
                }

                // Protect subsurface & overhead player structures in the build envelope [foundY-2..foundY+16]
                if (foundType == CellType.WATER || foundType == CellType.DRY_LAND) {
                    int lowY = (foundType == CellType.WATER) ? Math.max(minBuildY, foundY - 2) : foundY;
                    int highY = Math.min(maxBuildY, foundY + 16);
                    for (int cy = lowY; cy <= highY; cy++) {
                        mpos.setY(cy);
                        BlockState st = level.getBlockState(mpos);
                        if (!st.isAir() && !isSafeNaturalModifiableBlock(st, mpos, trackedPlayerBlocks)) {
                            foundType = CellType.BLOCKED;
                            break;
                        }
                    }
                }

                types[gx][gz] = foundType;
                surfY[gx][gz] = foundY;
                depth[gx][gz] = foundDepth;
                frozen[gx][gz] = isIce;

                if (foundType == CellType.WATER || foundType == CellType.DRY_LAND) {
                    int sky = 0;
                    for (int cy = foundY + 1; cy <= Math.min(maxBuildY, foundY + 20); cy++) {
                        mpos.setY(cy);
                        BlockState above = level.getBlockState(mpos);
                        if (above.isAir() || !above.blocksMotion() || MissionSiteAnchorResolver.isIgnorableSurfaceFeature(above)) {
                            sky++;
                        } else {
                            break;
                        }
                    }
                    clearH[gx][gz] = sky;
                } else {
                    clearH[gx][gz] = 0;
                }
            }
        }

        SubregionWaterMap map = new SubregionWaterMap(subMinX, subMinZ, types, surfY, depth, clearH, frozen);
        long elapsedMs = (System.nanoTime() - startNano) / 1_000_000L;
        if (elapsedMs > 25L) {
            Warfront.LOGGER.warn("[Warfront] SubregionWaterMap.capture at ({},{}) Sub ({},{}) took {} ms", rx, rz, sx, sz, elapsedMs);
        } else {
            Warfront.LOGGER.debug("[Warfront] SubregionWaterMap.capture at ({},{}) Sub ({},{}) took {} ms", rx, rz, sx, sz, elapsedMs);
        }
        return map;
    }

    /**
     * Headless 64x64 core synthetic-grid factory (mirrors border cells into apron for closed-grid tests).
     */
    public static SubregionWaterMap fromSyntheticGrid(
            int subMinX,
            int subMinZ,
            int canonicalWaterY,
            CellType[][] coreTypes,
            int[][] coreSurfaceY,
            int[][] coreWaterDepth,
            int[][] coreSkyClear
    ) {
        CellType[][] types = new CellType[GRID_SIZE][GRID_SIZE];
        int[][] surfY = new int[GRID_SIZE][GRID_SIZE];
        int[][] depth = new int[GRID_SIZE][GRID_SIZE];
        int[][] clearH = new int[GRID_SIZE][GRID_SIZE];
        boolean[][] frozen = new boolean[GRID_SIZE][GRID_SIZE];

        for (int gx = 0; gx < GRID_SIZE; gx++) {
            int cx = Math.clamp(gx - PAD, 0, SUBREGION_SIZE - 1);
            for (int gz = 0; gz < GRID_SIZE; gz++) {
                int cz = Math.clamp(gz - PAD, 0, SUBREGION_SIZE - 1);
                types[gx][gz] = coreTypes[cx][cz];
                surfY[gx][gz] = coreSurfaceY[cx][cz];
                depth[gx][gz] = coreWaterDepth[cx][cz];
                clearH[gx][gz] = coreSkyClear[cx][cz];
            }
        }
        return new SubregionWaterMap(subMinX, subMinZ, types, surfY, depth, clearH, frozen);
    }

    /**
     * Headless full 76x76 synthetic-grid factory supporting explicit UNKNOWN / non-uniform apron tests.
     */
    public static SubregionWaterMap fromSyntheticFullGrid(
            int subMinX,
            int subMinZ,
            CellType[][] fullTypes,
            int[][] fullSurfaceY,
            int[][] fullWaterDepth,
            int[][] fullSkyClear
    ) {
        CellType[][] types = new CellType[GRID_SIZE][GRID_SIZE];
        int[][] surfY = new int[GRID_SIZE][GRID_SIZE];
        int[][] depth = new int[GRID_SIZE][GRID_SIZE];
        int[][] clearH = new int[GRID_SIZE][GRID_SIZE];
        boolean[][] frozen = new boolean[GRID_SIZE][GRID_SIZE];

        for (int gx = 0; gx < GRID_SIZE; gx++) {
            System.arraycopy(fullTypes[gx], 0, types[gx], 0, GRID_SIZE);
            System.arraycopy(fullSurfaceY[gx], 0, surfY[gx], 0, GRID_SIZE);
            System.arraycopy(fullWaterDepth[gx], 0, depth[gx], 0, GRID_SIZE);
            System.arraycopy(fullSkyClear[gx], 0, clearH[gx], 0, GRID_SIZE);
        }
        return new SubregionWaterMap(subMinX, subMinZ, types, surfY, depth, clearH, frozen);
    }

    private static void computeComponents(
            CellType[][] types,
            int[][] surfY,
            int[][] compIdOut,
            List<Integer> compWaterYOut,
            List<Integer> compCoreAreaOut
    ) {
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int[] dxs = { 1, -1, 0, 0 };
        int[] dzs = { 0, 0, 1, -1 };

        for (int gx = 0; gx < GRID_SIZE; gx++) {
            for (int gz = 0; gz < GRID_SIZE; gz++) {
                if (types[gx][gz] != CellType.WATER || compIdOut[gx][gz] != -1) {
                    continue;
                }
                int cid = compWaterYOut.size();
                int targetY = surfY[gx][gz];
                int coreCount = 0;
                compIdOut[gx][gz] = cid;
                q.addLast((gx << 8) | gz);

                while (!q.isEmpty()) {
                    int packed = q.removeFirst();
                    int x = packed >> 8;
                    int z = packed & 0xFF;
                    if (x >= PAD && x < PAD + SUBREGION_SIZE && z >= PAD && z < PAD + SUBREGION_SIZE) {
                        coreCount++;
                    }
                    for (int i = 0; i < 4; i++) {
                        int nx = x + dxs[i];
                        int nz = z + dzs[i];
                        if (nx >= 0 && nx < GRID_SIZE && nz >= 0 && nz < GRID_SIZE
                                && types[nx][nz] == CellType.WATER
                                && compIdOut[nx][nz] == -1
                                && surfY[nx][nz] == targetY) {
                            compIdOut[nx][nz] = cid;
                            q.addLast((nx << 8) | nz);
                        }
                    }
                }
                compWaterYOut.add(targetY);
                compCoreAreaOut.add(coreCount);
            }
        }
    }

    private static int[][] computePerComponentShoreDistanceBfs(
            CellType[][] types,
            int[][] compId,
            boolean[] compHasShoreOut
    ) {
        int[][] dist = new int[GRID_SIZE][GRID_SIZE];
        ArrayDeque<Integer> queue = new ArrayDeque<>(GRID_SIZE * GRID_SIZE);
        int[] dxs = { 1, -1, 0, 0 };
        int[] dzs = { 0, 0, 1, -1 };

        for (int gx = 0; gx < GRID_SIZE; gx++) {
            for (int gz = 0; gz < GRID_SIZE; gz++) {
                if (types[gx][gz] != CellType.WATER) {
                    dist[gx][gz] = 0;
                    continue;
                }
                int c = compId[gx][gz];
                boolean adjShore = false;
                for (int i = 0; i < 4; i++) {
                    int nx = gx + dxs[i];
                    int nz = gz + dzs[i];
                    if (nx < 0 || nx >= GRID_SIZE || nz < 0 || nz >= GRID_SIZE) {
                        continue;
                    }
                    CellType nt = types[nx][nz];
                    if (nt == CellType.DRY_LAND || nt == CellType.BLOCKED
                            || (nt == CellType.WATER && compId[nx][nz] != c)) {
                        adjShore = true;
                        break;
                    }
                }
                if (adjShore) {
                    dist[gx][gz] = 1;
                    compHasShoreOut[c] = true;
                    queue.addLast((gx << 8) | gz);
                } else {
                    dist[gx][gz] = Integer.MAX_VALUE;
                }
            }
        }

        while (!queue.isEmpty()) {
            int packed = queue.removeFirst();
            int gx = packed >> 8;
            int gz = packed & 0xFF;
            int c = compId[gx][gz];
            int nextD = dist[gx][gz] + 1;
            for (int i = 0; i < 4; i++) {
                int nx = gx + dxs[i];
                int nz = gz + dzs[i];
                if (nx >= 0 && nx < GRID_SIZE && nz >= 0 && nz < GRID_SIZE
                        && types[nx][nz] == CellType.WATER
                        && compId[nx][nz] == c
                        && dist[nx][nz] > nextD) {
                    dist[nx][nz] = nextD;
                    queue.addLast((nx << 8) | nz);
                }
            }
        }
        return dist;
    }

    private static boolean isIceBlock(BlockState state) {
        return state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE) || state.is(Blocks.PACKED_ICE);
    }

    private static boolean isWaterOrRiverIce(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.is(Blocks.WATER)) {
            return true;
        }
        if (isIceBlock(state)) {
            BlockState below = level.getBlockState(pos.below());
            if (below.is(Blocks.WATER) || isIceBlock(below)) {
                return true;
            }
            Holder<Biome> biome = level.getNoiseBiome(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2);
            String path = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");
            return path.contains("river");
        }
        return false;
    }

    private static int measureWaterDepth(ServerLevel level, int wx, int surfaceY, int wz, int minBuildY) {
        int d = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(wx, surfaceY, wz);
        for (int i = 0; i < 8 && (surfaceY - i) >= minBuildY; i++) {
            p.setY(surfaceY - i);
            BlockState st = level.getBlockState(p);
            if (st.is(Blocks.WATER) || isIceBlock(st)
                    || st.is(Blocks.KELP) || st.is(Blocks.KELP_PLANT)
                    || st.is(Blocks.SEAGRASS) || st.is(Blocks.TALL_SEAGRASS)) {
                d++;
            } else {
                break;
            }
        }
        return d;
    }

    public boolean inCore(int lx, int lz) {
        return lx >= 0 && lx < SUBREGION_SIZE && lz >= 0 && lz < SUBREGION_SIZE;
    }

    public boolean inGrid(int lx, int lz) {
        int gx = lx + PAD;
        int gz = lz + PAD;
        return gx >= 0 && gx < GRID_SIZE && gz >= 0 && gz < GRID_SIZE;
    }

    public CellType cellType(int lx, int lz) {
        int gx = lx + PAD;
        int gz = lz + PAD;
        if (gx < 0 || gx >= GRID_SIZE || gz < 0 || gz >= GRID_SIZE) return CellType.UNKNOWN;
        return types[gx][gz];
    }

    public int surfaceY(int lx, int lz) {
        int gx = lx + PAD;
        int gz = lz + PAD;
        if (gx < 0 || gx >= GRID_SIZE || gz < 0 || gz >= GRID_SIZE) return canonicalWaterY;
        return surfaceY[gx][gz];
    }

    public int waterDepth(int lx, int lz) {
        int gx = lx + PAD;
        int gz = lz + PAD;
        if (gx < 0 || gx >= GRID_SIZE || gz < 0 || gz >= GRID_SIZE) return 0;
        return waterDepth[gx][gz];
    }

    public int skyClearHeight(int lx, int lz) {
        int gx = lx + PAD;
        int gz = lz + PAD;
        if (gx < 0 || gx >= GRID_SIZE || gz < 0 || gz >= GRID_SIZE) return 0;
        return skyClearHeight[gx][gz];
    }

    public int shoreDist(int lx, int lz) {
        int gx = lx + PAD;
        int gz = lz + PAD;
        if (gx < 0 || gx >= GRID_SIZE || gz < 0 || gz >= GRID_SIZE) return 0;
        int d = shoreDist[gx][gz];
        return (d == Integer.MAX_VALUE) ? MAX_SHORE_DIST : Math.min(MAX_SHORE_DIST, d);
    }

    public int compId(int lx, int lz) {
        int gx = lx + PAD;
        int gz = lz + PAD;
        if (gx < 0 || gx >= GRID_SIZE || gz < 0 || gz >= GRID_SIZE) return -1;
        return compId[gx][gz];
    }

    public int compWaterY(int cid) {
        return (cid >= 0 && cid < compWaterY.length) ? compWaterY[cid] : canonicalWaterY;
    }

    public boolean compHasShore(int cid) {
        return cid >= 0 && cid < compHasShore.length && compHasShore[cid];
    }

    public int countWalkableDryLandCellsInCore() {
        int count = 0;
        for (int gx = PAD; gx < PAD + SUBREGION_SIZE; gx++) {
            for (int gz = PAD; gz < PAD + SUBREGION_SIZE; gz++) {
                if (types[gx][gz] == CellType.DRY_LAND && skyClearHeight[gx][gz] >= 3) {
                    count++;
                }
            }
        }
        return count;
    }

    public boolean hasAnyFrozenWaterInCore() {
        for (int gx = PAD; gx < PAD + SUBREGION_SIZE; gx++) {
            for (int gz = PAD; gz < PAD + SUBREGION_SIZE; gz++) {
                if (frozenSurface[gx][gz]) return true;
            }
        }
        return false;
    }
}
