package com.warfront.mission.site;

import com.warfront.mission.WeightedMissionSelector;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.region.terrain.RegionBiomeCache;
import com.warfront.region.terrain.TerrainType;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Deterministic bounded search algorithm for resolving dry-land temporary mission site anchor coordinates.
 *
 * Implements tree-ignoring bare-terrain footprint evaluation:
 * - Deterministic seed: siteSeed = missionSeed ^ (subX * 104729L) ^ (subZ * 224737L)
 * - Restricts placement strictly within the 64x64 subregion bounds with structure-aware margins
 * - Evaluates bare natural ground beneath trees, canopies, mushrooms, vines, bamboo, and surface brush
 * - Validates that NO part of the structure footprint touches water, rivers, lakes, oceans, ice, or powder snow
 * - Exhaustively scores 5x5 footprint flatness (variance, roughness around medianY, local step delta)
 * - Returns stand-level median terrain elevation (bareGroundTopY + 1) across the footprint
 */
public final class MissionSiteAnchorResolver {

    private static final int SUBREGION_SIZE = SubRegionPos.SUBREGION_SIZE_BLOCKS; // 64
    private static final int BORDER_MARGIN = 12;
    private static final int GENTLE_BIOME_MISMATCH_PENALTY = 220;
    private static final int GENTLE_HIGH_ELEV_MISMATCH_PENALTY = 14;

    private MissionSiteAnchorResolver() {
    }

    /**
     * Returns true if a block belongs to surface trees, foliage, mushrooms, or brush that should
     * be ignored during terrain elevation queries and cleared cleanly by site builders.
     * Callers must veto fluids/liquids, powder snow, and ice BEFORE calling this helper.
     */
    public static boolean isIgnorableSurfaceFeature(BlockState state) {
        return state.isAir()
                || state.is(BlockTags.LOGS)
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.WART_BLOCKS)
                || state.is(Blocks.RED_MUSHROOM_BLOCK)
                || state.is(Blocks.BROWN_MUSHROOM_BLOCK)
                || state.is(Blocks.MUSHROOM_STEM)
                || state.is(Blocks.VINE)
                || state.is(Blocks.MANGROVE_ROOTS)
                || state.is(Blocks.BEE_NEST)
                || state.is(Blocks.COCOA)
                || state.is(Blocks.BAMBOO)
                || state.is(Blocks.BAMBOO_SAPLING)
                || state.is(Blocks.MELON)
                || state.is(Blocks.PUMPKIN)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.MOSS_CARPET)
                || state.is(Blocks.SNOW)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.REPLACEABLE)
                || !state.blocksMotion();
    }

    /**
     * Scans downward from WORLD_SURFACE at (x, z) through trees, canopies, giant mushrooms,
     * vines, and surface vegetation to locate bare natural solid ground.
     *
     * @return Stand-level Y coordinate directly atop bare solid terrain (groundY + 1),
     *         or {@code Integer.MIN_VALUE} if unloaded, liquid/fluid, powder snow, or surface ice.
     */
    public static int findBareTerrainSurfaceY(ServerLevel level, int x, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)) {
            return Integer.MIN_VALUE;
        }
        int minY = level.getMinBuildHeight() + 1;
        int topY = Math.min(level.getMaxBuildHeight() - 1, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z));
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos(x, topY, z);

        for (int y = topY; y >= minY; y--) {
            mpos.setY(y);
            BlockState state = level.getBlockState(mpos);
            if (!level.getFluidState(mpos).isEmpty()
                    || state.liquid()
                    || state.is(Blocks.POWDER_SNOW)
                    || state.is(Blocks.ICE)
                    || state.is(Blocks.FROSTED_ICE)) {
                return Integer.MIN_VALUE;
            }
            if (isIgnorableSurfaceFeature(state)) {
                continue;
            }
            return y + 1;
        }
        return Integer.MIN_VALUE;
    }

    /**
     * Resolves a deterministic, dry-land anchor position for a standard small site.
     */
    public static BlockPos resolveDryLandAnchor(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed
    ) {
        return resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, missionSeed, 10, 10);
    }

    /**
     * Resolves a deterministic, dry-land anchor position validating the complete footprint of the structure.
     *
     * @param level           ServerLevel
     * @param regionX         Region X coordinate
     * @param regionZ         Region Z coordinate
     * @param subX            Subregion X index (0 or 1)
     * @param subZ            Subregion Z index (0 or 1)
     * @param missionSeed     Region authoritative mission seed
     * @param footprintWidth  Structure horizontal X size
     * @param footprintLength Structure horizontal Z size
     * @return Validated {@link BlockPos} anchor centered on flat, dry land
     */
    public static BlockPos resolveDryLandAnchor(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int footprintWidth, int footprintLength
    ) {
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, false, Set.of());
    }

    public static BlockPos resolveDryLandAnchor(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int footprintWidth, int footprintLength,
            Set<TerrainType> preferredTerrains
    ) {
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, false, preferredTerrains);
    }

    /**
     * Resolves a deterministic, dry-land anchor preferring high-elevation ridge points
     * while maintaining flat-enough footing (variance <= 5).
     */
    public static BlockPos resolveHighElevationDryLandAnchor(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int footprintWidth, int footprintLength
    ) {
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, true, Set.of());
    }

    public static BlockPos resolveHighElevationDryLandAnchor(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int footprintWidth, int footprintLength,
            Set<TerrainType> preferredTerrains
    ) {
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, true, preferredTerrains);
    }

    public static List<BlockPos> resolveMultipleDryLandAnchors(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int count,
            int footprintWidth, int footprintLength,
            int minSeparationBlocks,
            int maxSeparationBlocks
    ) {
        return resolveMultipleDryLandAnchors(
                level, regionX, regionZ, subX, subZ, missionSeed,
                count, footprintWidth, footprintLength, minSeparationBlocks, maxSeparationBlocks, Set.of());
    }

    public static List<BlockPos> resolveMultipleDryLandAnchors(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int count,
            int footprintWidth, int footprintLength,
            int minSeparationBlocks,
            int maxSeparationBlocks,
            Set<TerrainType> preferredTerrains
    ) {
        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SUBREGION_SIZE;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SUBREGION_SIZE;

        int halfW = Math.max(1, footprintWidth / 2);
        int halfL = Math.max(1, footprintLength / 2);
        int marginX = Math.clamp(halfW + 3, 6, 26);
        int marginZ = Math.clamp(halfL + 3, 6, 26);
        int maxLX = SUBREGION_SIZE - marginX;
        int maxLZ = SUBREGION_SIZE - marginZ;

        long siteSeed = missionSeed ^ (subX * 104729L) ^ (subZ * 224737L);
        record Candidate(BlockPos pos, int penalty, long tieHash) {}
        List<Candidate> candidates = new ArrayList<>();

        for (int lx = marginX; lx <= maxLX; lx += 4) {
            for (int lz = marginZ; lz <= maxLZ; lz += 4) {
                int worldX = subMinX + lx;
                int worldZ = subMinZ + lz;
                if (isCollidingWithBase(level, regionX, regionZ, worldX, worldZ, halfW, halfL)) {
                    continue;
                }
                FootprintEvaluation eval = evaluateFootprint(level, worldX, worldZ, halfW, halfL);
                if (!eval.valid()) {
                    continue;
                }
                long tieHash = WeightedMissionSelector.mix64(siteSeed ^ (worldX * 7919L) ^ (worldZ * 104729L));
                int penalty = eval.variance() * 100 + eval.roughness() * 10 + eval.maxLocalStep() * 40;
                if (!matchesPreferredTerrain(level, worldX, worldZ, preferredTerrains)) {
                    penalty += GENTLE_BIOME_MISMATCH_PENALTY;
                }
                candidates.add(new Candidate(new BlockPos(worldX, eval.medianY(), worldZ), penalty, tieHash));
            }
        }

        if (candidates.isEmpty()) {
            BlockPos fallback = resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, preferredTerrains);
            return fallback != null ? List.of(fallback) : List.of();
        }

        candidates.sort(Comparator.comparingInt(Candidate::penalty)
                .thenComparing(Comparator.comparingLong(Candidate::tieHash).reversed()));

        List<BlockPos> selected = new ArrayList<>();
        long minSepSq = (long) minSeparationBlocks * minSeparationBlocks;
        long maxSepSq = (long) maxSeparationBlocks * maxSeparationBlocks;

        for (Candidate cand : candidates) {
            if (selected.size() >= count) {
                break;
            }
            if (selected.isEmpty()) {
                selected.add(cand.pos());
                continue;
            }
            boolean farEnoughFromAll = true;
            boolean nearAtLeastOne = false;
            for (BlockPos prev : selected) {
                long dSq = horizDistSq(cand.pos(), prev);
                if (dSq < minSepSq) {
                    farEnoughFromAll = false;
                    break;
                }
                if (dSq <= maxSepSq) {
                    nearAtLeastOne = true;
                }
            }
            if (farEnoughFromAll && nearAtLeastOne) {
                selected.add(cand.pos());
            }
        }

        int relaxedMinSep = Math.max(footprintWidth + 2, 10);
        long relaxedMinSepSq = (long) relaxedMinSep * relaxedMinSep;
        if (selected.size() < count) {
            for (Candidate cand : candidates) {
                if (selected.size() >= count) {
                    break;
                }
                boolean farEnough = true;
                for (BlockPos prev : selected) {
                    long dSq = horizDistSq(cand.pos(), prev);
                    if (dSq < relaxedMinSepSq) {
                        farEnough = false;
                        break;
                    }
                }
                if (farEnough) {
                    selected.add(cand.pos());
                }
            }
        }

        return selected;
    }

    private static long horizDistSq(BlockPos a, BlockPos b) {
        long dx = a.getX() - b.getX();
        long dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    private static boolean matchesPreferredTerrain(ServerLevel level, int worldX, int worldZ, Set<TerrainType> preferredTerrains) {
        if (preferredTerrains == null || preferredTerrains.isEmpty() || level == null) {
            return true;
        }
        TerrainType spotTerrain = TerrainType.fromBiome(RegionBiomeCache.sampleSurfaceBiomeAtBlock(level, worldX, worldZ));
        return preferredTerrains.contains(spotTerrain);
    }

    private static BlockPos resolveAnchorInternal(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int footprintWidth, int footprintLength,
            boolean preferHighElevation,
            Set<TerrainType> preferredTerrains
    ) {
        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SUBREGION_SIZE;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SUBREGION_SIZE;

        int halfW = Math.max(1, footprintWidth / 2);
        int halfL = Math.max(1, footprintLength / 2);

        int marginX = Math.clamp(halfW + 3, 6, 26);
        int marginZ = Math.clamp(halfL + 3, 6, 26);
        int spanX = Math.max(1, SUBREGION_SIZE - 2 * marginX);
        int spanZ = Math.max(1, SUBREGION_SIZE - 2 * marginZ);

        long siteSeed = missionSeed ^ (subX * 104729L) ^ (subZ * 224737L);

        BlockPos bestPos = null;
        int bestPenalty = Integer.MAX_VALUE;
        long bestTieHash = Long.MIN_VALUE;

        int bestHighScore = Integer.MIN_VALUE;
        long bestHighTieHash = Long.MIN_VALUE;
        BlockPos bestFallbackPos = null;
        int bestFallbackPenalty = Integer.MAX_VALUE;
        long bestFallbackTieHash = Long.MIN_VALUE;

        // 1. Exhaustive deterministic interior grid scan evaluating bare-terrain 5x5 flatness
        int stepX = Math.max(2, Math.min(4, Math.max(1, spanX / 6)));
        int stepZ = Math.max(2, Math.min(4, Math.max(1, spanZ / 6)));
        int maxLX = marginX + spanX;
        int maxLZ = marginZ + spanZ;

        for (int lx = marginX; lx <= maxLX; lx += stepX) {
            for (int lz = marginZ; lz <= maxLZ; lz += stepZ) {
                int worldX = subMinX + lx;
                int worldZ = subMinZ + lz;

                if (isCollidingWithBase(level, regionX, regionZ, worldX, worldZ, halfW, halfL)) {
                    continue;
                }

                FootprintEvaluation eval = evaluateFootprint(level, worldX, worldZ, halfW, halfL);
                if (!eval.valid()) {
                    continue;
                }

                long tieHash = WeightedMissionSelector.mix64(siteSeed ^ (worldX * 7919L) ^ (worldZ * 104729L));
                boolean terrainMatches = matchesPreferredTerrain(level, worldX, worldZ, preferredTerrains);
                int penalty = eval.variance() * 100 + eval.roughness() * 10 + eval.maxLocalStep() * 40
                        + (terrainMatches ? 0 : GENTLE_BIOME_MISMATCH_PENALTY);

                if (preferHighElevation) {
                    if (eval.variance() <= 5) {
                        int score = eval.medianY() * 4 - eval.variance() * 6 - eval.roughness() - eval.maxLocalStep() * 4
                                - (terrainMatches ? 0 : GENTLE_HIGH_ELEV_MISMATCH_PENALTY);
                        if (score > bestHighScore || (score == bestHighScore && tieHash > bestHighTieHash)) {
                            bestHighScore = score;
                            bestHighTieHash = tieHash;
                            bestPos = new BlockPos(worldX, eval.medianY(), worldZ);
                        }
                    } else if (bestHighScore == Integer.MIN_VALUE
                            && (penalty < bestFallbackPenalty || (penalty == bestFallbackPenalty && tieHash > bestFallbackTieHash))) {
                        bestFallbackPenalty = penalty;
                        bestFallbackTieHash = tieHash;
                        bestFallbackPos = new BlockPos(worldX, eval.medianY(), worldZ);
                    }
                } else {
                    if (penalty < bestPenalty || (penalty == bestPenalty && tieHash > bestTieHash)) {
                        bestPenalty = penalty;
                        bestTieHash = tieHash;
                        bestPos = new BlockPos(worldX, eval.medianY(), worldZ);
                    }
                }
            }
        }

        if (bestPos != null) {
            return bestPos;
        }
        if (bestFallbackPos != null) {
            return bestFallbackPos;
        }

        // 2. Safe fallback: Subregion center / deterministic spiral on bare solid ground
        int fallbackX = subMinX + 32;
        int fallbackZ = subMinZ + 32;
        int fallbackY = findBareTerrainSurfaceY(level, fallbackX, fallbackZ);
        if (fallbackY == Integer.MIN_VALUE) {
            outerSpiral:
            for (int r = 4; r <= 24; r += 4) {
                for (int dx = -r; dx <= r; dx += 4) {
                    for (int dz = -r; dz <= r; dz += 4) {
                        if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                        int cx = fallbackX + dx;
                        int cz = fallbackZ + dz;
                        int cy = findBareTerrainSurfaceY(level, cx, cz);
                        if (cy != Integer.MIN_VALUE) {
                            fallbackX = cx;
                            fallbackZ = cz;
                            fallbackY = cy;
                            break outerSpiral;
                        }
                    }
                }
            }
        }
        if (fallbackY == Integer.MIN_VALUE) {
            fallbackY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, fallbackX, fallbackZ);
        }
        return new BlockPos(fallbackX, Math.max(level.getMinBuildHeight() + 5, fallbackY), fallbackZ);
    }

    private record FootprintEvaluation(boolean valid, int variance, int medianY, int roughness, int maxLocalStep) {}

    private static FootprintEvaluation evaluateFootprint(ServerLevel level, int cx, int cz, int hw, int hl) {
        int[] xs = new int[] { cx - hw, cx - hw / 2, cx, cx + hw / 2, cx + hw };
        int[] zs = new int[] { cz - hl, cz - hl / 2, cz, cz + hl / 2, cz + hl };

        int[][] grid = new int[5][5];
        int[] flat = new int[25];
        int idx = 0;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;

        for (int ix = 0; ix < 5; ix++) {
            for (int iz = 0; iz < 5; iz++) {
                int y = findBareTerrainSurfaceY(level, xs[ix], zs[iz]);
                if (y == Integer.MIN_VALUE) {
                    return new FootprintEvaluation(false, 0, 0, 0, 0);
                }
                grid[ix][iz] = y;
                flat[idx++] = y;
                minY = Math.min(minY, y);
                maxY = Math.max(maxY, y);
            }
        }

        Arrays.sort(flat);
        int medianY = flat[12];

        int roughness = 0;
        for (int i = 0; i < 25; i++) {
            roughness += Math.abs(flat[i] - medianY);
        }

        int maxLocalStep = 0;
        for (int ix = 0; ix < 5; ix++) {
            for (int iz = 0; iz < 5; iz++) {
                if (ix + 1 < 5) {
                    maxLocalStep = Math.max(maxLocalStep, Math.abs(grid[ix][iz] - grid[ix + 1][iz]));
                }
                if (iz + 1 < 5) {
                    maxLocalStep = Math.max(maxLocalStep, Math.abs(grid[ix][iz] - grid[ix][iz + 1]));
                }
            }
        }

        return new FootprintEvaluation(true, maxY - minY, medianY, roughness, maxLocalStep);
    }

    private static boolean isCollidingWithBase(ServerLevel level, int regionX, int regionZ, int worldX, int worldZ, int halfW, int halfL) {
        if (level == null) return false;
        RegionData regions = RegionData.get(level);
        if (regions == null) return false;
        RegionData.Region reg = regions.regionAt(regionX, regionZ);
        if (reg == null || reg.baseTier() == com.warfront.region.BaseTier.BASE_TIER_0 || reg.baseAnchor() == null) {
            return false;
        }
        int baseHalf = switch (reg.baseTier()) {
            case BASE_TIER_3 -> 52;
            case BASE_TIER_2 -> 48;
            default -> 18;
        };
        int dx = Math.abs(worldX - reg.baseAnchor().getX());
        int dz = Math.abs(worldZ - reg.baseAnchor().getZ());
        return (dx < baseHalf + halfW + 6) && (dz < baseHalf + halfL + 6);
    }
}
