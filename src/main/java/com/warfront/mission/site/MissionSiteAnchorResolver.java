package com.warfront.mission.site;

import com.warfront.mission.WeightedMissionSelector;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.region.terrain.RegionBiomeCache;
import com.warfront.region.terrain.TerrainType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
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

    public record CrossSitePlacement(
            BlockPos centerGround,
            Direction slotA,
            int groundYA,
            Direction slotB,
            int groundYB
    ) {
        public CompoundTag toCompoundTag() {
            CompoundTag tag = new CompoundTag();
            tag.putInt("cx", centerGround.getX());
            tag.putInt("cy", centerGround.getY());
            tag.putInt("cz", centerGround.getZ());
            tag.putInt("slotA", slotA.get2DDataValue());
            tag.putInt("groundYA", groundYA);
            tag.putInt("slotB", slotB.get2DDataValue());
            tag.putInt("groundYB", groundYB);
            return tag;
        }

        public static CrossSitePlacement fromCompoundTag(CompoundTag tag) {
            if (tag == null || !tag.contains("cx") || !tag.contains("slotA") || !tag.contains("slotB")) {
                return null;
            }
            BlockPos center = new BlockPos(tag.getInt("cx"), tag.getInt("cy"), tag.getInt("cz"));
            Direction sA = Direction.from2DDataValue(tag.getInt("slotA"));
            Direction sB = Direction.from2DDataValue(tag.getInt("slotB"));
            return new CrossSitePlacement(center, sA, tag.getInt("groundYA"), sB, tag.getInt("groundYB"));
        }
    }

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
        return findBareTerrainSurfaceY(level, x, z, false);
    }

    /**
     * Variant of {@link #findBareTerrainSurfaceY(ServerLevel, int, int)} that optionally scans
     * through solid ice pillars ({@code ICE}, {@code FROSTED_ICE}, {@code PACKED_ICE}, {@code BLUE_ICE})
     * to find dry solid ground underneath while still rejecting liquids and powder snow.
     */
    public static int findBareTerrainSurfaceY(ServerLevel level, int x, int z, boolean ignoreIceBlocks) {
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
                    || state.is(Blocks.POWDER_SNOW)) {
                return Integer.MIN_VALUE;
            }
            if (state.is(Blocks.ICE)
                    || state.is(Blocks.FROSTED_ICE)
                    || state.is(Blocks.PACKED_ICE)
                    || state.is(Blocks.BLUE_ICE)) {
                if (ignoreIceBlocks) {
                    continue;
                }
                if (state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE)) {
                    return Integer.MIN_VALUE;
                }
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
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, false, Set.of(), false);
    }

    public static BlockPos resolveDryLandAnchor(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int footprintWidth, int footprintLength,
            Set<TerrainType> preferredTerrains
    ) {
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, false, preferredTerrains, false);
    }

    /**
     * Resolves a deterministic flat dry-land anchor ignoring solid ice structures (such as Ice Spikes pillars)
     * while still rejecting frozen water and powder snow.
     */
    public static BlockPos resolveDryLandAnchorIgnoringIce(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int footprintWidth, int footprintLength,
            Set<TerrainType> preferredTerrains
    ) {
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, false, preferredTerrains, true);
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
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, true, Set.of(), false);
    }

    public static BlockPos resolveHighElevationDryLandAnchor(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int footprintWidth, int footprintLength,
            Set<TerrainType> preferredTerrains
    ) {
        return resolveAnchorInternal(level, regionX, regionZ, subX, subZ, missionSeed, footprintWidth, footprintLength, true, preferredTerrains, false);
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
        return resolveMultipleDryLandAnchors(
                level, regionX, regionZ, subX, subZ, missionSeed,
                count, footprintWidth, footprintLength, minSeparationBlocks, maxSeparationBlocks,
                preferredTerrains, false);
    }

    public static List<BlockPos> resolveMultipleHighElevationDryLandAnchors(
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
        return resolveMultipleDryLandAnchors(
                level, regionX, regionZ, subX, subZ, missionSeed,
                count, footprintWidth, footprintLength, minSeparationBlocks, maxSeparationBlocks,
                preferredTerrains, true);
    }

    private static List<BlockPos> resolveMultipleDryLandAnchors(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long missionSeed,
            int count,
            int footprintWidth, int footprintLength,
            int minSeparationBlocks,
            int maxSeparationBlocks,
            Set<TerrainType> preferredTerrains,
            boolean preferHighElevation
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
        int[][] surfaceCache = new int[SUBREGION_SIZE][SUBREGION_SIZE];
        for (int[] row : surfaceCache) {
            Arrays.fill(row, Integer.MAX_VALUE);
        }
        record Candidate(BlockPos pos, int tier, int penalty, long tieHash) {}
        List<Candidate> candidates = new ArrayList<>();

        for (int lx = marginX; lx <= maxLX; lx += 3) {
            for (int lz = marginZ; lz <= maxLZ; lz += 3) {
                int worldX = subMinX + lx;
                int worldZ = subMinZ + lz;
                if (isCollidingWithBase(level, regionX, regionZ, worldX, worldZ, halfW, halfL)) {
                    continue;
                }
                DenseFootprintEvaluation eval = evaluateFootprintDense(
                        level, subMinX, subMinZ, surfaceCache, worldX, worldZ, halfW, halfL, false);
                if (!eval.centerDry() || eval.coreWetCount() > 0 || eval.outerWetCount() > 0 || eval.medianY() == Integer.MIN_VALUE) {
                    continue;
                }
                long tieHash = WeightedMissionSelector.mix64(siteSeed ^ (worldX * 7919L) ^ (worldZ * 104729L));
                double distFromCenter = Math.hypot(lx - 32.0, lz - 32.0);
                boolean terrainMatches = matchesPreferredTerrain(level, worldX, worldZ, preferredTerrains);
                int tier;
                int penalty;
                if (preferHighElevation) {
                    tier = (eval.variance() <= 5) ? 0 : 1;
                    int highScore = eval.medianY() * 4
                            - eval.variance() * 6
                            - eval.roughness()
                            - eval.maxLocalStep() * 4
                            - (int) Math.round(distFromCenter * 0.5)
                            - (terrainMatches ? 0 : GENTLE_HIGH_ELEV_MISMATCH_PENALTY);
                    penalty = -highScore;
                } else {
                    tier = 0;
                    penalty = eval.variance() * 100
                            + eval.roughness() * 10
                            + eval.maxLocalStep() * 40
                            + (int) Math.round(distFromCenter * 3.5)
                            + (terrainMatches ? 0 : GENTLE_BIOME_MISMATCH_PENALTY);
                }
                candidates.add(new Candidate(new BlockPos(worldX, eval.medianY(), worldZ), tier, penalty, tieHash));
            }
        }

        if (candidates.isEmpty()) {
            BlockPos fallback = resolveAnchorInternal(
                    level, regionX, regionZ, subX, subZ, missionSeed,
                    footprintWidth, footprintLength, preferHighElevation, preferredTerrains, false);
            return fallback != null ? List.of(fallback) : List.of();
        }

        candidates.sort(Comparator.comparingInt(Candidate::tier)
                .thenComparingInt(Candidate::penalty)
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
            Set<TerrainType> preferredTerrains,
            boolean ignoreIceBlocks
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

        int[][] surfaceCache = new int[SUBREGION_SIZE][SUBREGION_SIZE];
        for (int[] row : surfaceCache) {
            Arrays.fill(row, Integer.MAX_VALUE);
        }

        AnchorCandidateTracker tracker = new AnchorCandidateTracker();

        // 1. Deterministic dense-water + dense-flatness scan gently biased toward subregion center
        int stepX = 2;
        int stepZ = 2;
        int maxLX = marginX + spanX;
        int maxLZ = marginZ + spanZ;
        int centerLX = Math.clamp(SUBREGION_SIZE / 2, marginX, maxLX);
        int centerLZ = Math.clamp(SUBREGION_SIZE / 2, marginZ, maxLZ);
        boolean centerHitInGrid = false;

        for (int lx = marginX; lx <= maxLX; lx += stepX) {
            for (int lz = marginZ; lz <= maxLZ; lz += stepZ) {
                if (lx == centerLX && lz == centerLZ) {
                    centerHitInGrid = true;
                }
                scoreAndTrackCandidate(
                        level, regionX, regionZ, subMinX, subMinZ, lx, lz,
                        halfW, halfL, siteSeed, preferHighElevation, preferredTerrains,
                        ignoreIceBlocks, surfaceCache, tracker);
            }
        }
        if (!centerHitInGrid) {
            scoreAndTrackCandidate(
                    level, regionX, regionZ, subMinX, subMinZ, centerLX, centerLZ,
                    halfW, halfL, siteSeed, preferHighElevation, preferredTerrains,
                    ignoreIceBlocks, surfaceCache, tracker);
        }

        BlockPos resolved = tracker.bestAnchor();
        if (resolved != null) {
            return resolved;
        }

        // 2. Last-resort fallback: Subregion center / deterministic spiral on bare solid ground
        int fallbackX = subMinX + 32;
        int fallbackZ = subMinZ + 32;
        int fallbackY = findBareTerrainSurfaceY(level, fallbackX, fallbackZ, ignoreIceBlocks);
        if (fallbackY == Integer.MIN_VALUE) {
            outerSpiral:
            for (int r = 4; r <= 24; r += 4) {
                for (int dx = -r; dx <= r; dx += 4) {
                    for (int dz = -r; dz <= r; dz += 4) {
                        if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                        int cx = fallbackX + dx;
                        int cz = fallbackZ + dz;
                        int cy = findBareTerrainSurfaceY(level, cx, cz, ignoreIceBlocks);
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

    private static final class AnchorCandidateTracker {
        BlockPos tier1Pos = null;
        int bestTier1Penalty = Integer.MAX_VALUE;
        long bestTier1TieHash = Long.MIN_VALUE;

        int bestHighScore = Integer.MIN_VALUE;
        long bestHighTieHash = Long.MIN_VALUE;
        BlockPos tier1HighFallbackPos = null;
        int bestHighFallbackPenalty = Integer.MAX_VALUE;
        long bestHighFallbackTieHash = Long.MIN_VALUE;

        BlockPos tier2Pos = null;
        int bestTier2Penalty = Integer.MAX_VALUE;
        long bestTier2TieHash = Long.MIN_VALUE;

        BlockPos tier3Pos = null;
        int bestTier3Penalty = Integer.MAX_VALUE;
        long bestTier3TieHash = Long.MIN_VALUE;

        BlockPos bestAnchor() {
            if (tier1Pos != null) return tier1Pos;
            if (tier1HighFallbackPos != null) return tier1HighFallbackPos;
            if (tier2Pos != null) return tier2Pos;
            return tier3Pos;
        }
    }

    private static void scoreAndTrackCandidate(
            ServerLevel level,
            int regionX, int regionZ,
            int subMinX, int subMinZ,
            int lx, int lz,
            int halfW, int halfL,
            long siteSeed,
            boolean preferHighElevation,
            Set<TerrainType> preferredTerrains,
            boolean ignoreIceBlocks,
            int[][] surfaceCache,
            AnchorCandidateTracker tracker
    ) {
        int worldX = subMinX + lx;
        int worldZ = subMinZ + lz;
        if (isCollidingWithBase(level, regionX, regionZ, worldX, worldZ, halfW, halfL)) {
            return;
        }

        DenseFootprintEvaluation eval = evaluateFootprintDense(
                level, subMinX, subMinZ, surfaceCache, worldX, worldZ, halfW, halfL, ignoreIceBlocks);
        if (!eval.centerDry() || eval.medianY() == Integer.MIN_VALUE) {
            return;
        }

        long tieHash = WeightedMissionSelector.mix64(siteSeed ^ (worldX * 7919L) ^ (worldZ * 104729L));
        boolean terrainMatches = matchesPreferredTerrain(level, worldX, worldZ, preferredTerrains);
        double distFromCenter = Math.hypot(lx - 32.0, lz - 32.0);
        int centerPenalty = (int) Math.round(distFromCenter * 3.5);
        int basePenalty = eval.variance() * 100
                + eval.roughness() * 10
                + eval.maxLocalStep() * 40
                + centerPenalty
                + (terrainMatches ? 0 : GENTLE_BIOME_MISMATCH_PENALTY);

        if (eval.coreWetCount() == 0 && eval.outerWetCount() == 0) {
            if (preferHighElevation) {
                if (eval.variance() <= 5) {
                    int score = eval.medianY() * 4
                            - eval.variance() * 6
                            - eval.roughness()
                            - eval.maxLocalStep() * 4
                            - (int) Math.round(distFromCenter * 0.5)
                            - (terrainMatches ? 0 : GENTLE_HIGH_ELEV_MISMATCH_PENALTY);
                    if (score > tracker.bestHighScore
                            || (score == tracker.bestHighScore && tieHash > tracker.bestHighTieHash)) {
                        tracker.bestHighScore = score;
                        tracker.bestHighTieHash = tieHash;
                        tracker.tier1Pos = new BlockPos(worldX, eval.medianY(), worldZ);
                    }
                } else if (tracker.bestHighScore == Integer.MIN_VALUE
                        && (basePenalty < tracker.bestHighFallbackPenalty
                        || (basePenalty == tracker.bestHighFallbackPenalty && tieHash > tracker.bestHighFallbackTieHash))) {
                    tracker.bestHighFallbackPenalty = basePenalty;
                    tracker.bestHighFallbackTieHash = tieHash;
                    tracker.tier1HighFallbackPos = new BlockPos(worldX, eval.medianY(), worldZ);
                }
            } else if (basePenalty < tracker.bestTier1Penalty
                    || (basePenalty == tracker.bestTier1Penalty && tieHash > tracker.bestTier1TieHash)) {
                tracker.bestTier1Penalty = basePenalty;
                tracker.bestTier1TieHash = tieHash;
                tracker.tier1Pos = new BlockPos(worldX, eval.medianY(), worldZ);
            }
        } else if (eval.coreWetCount() == 0) {
            int tier2Penalty = eval.outerWetCount() * 1500 + basePenalty;
            if (tier2Penalty < tracker.bestTier2Penalty
                    || (tier2Penalty == tracker.bestTier2Penalty && tieHash > tracker.bestTier2TieHash)) {
                tracker.bestTier2Penalty = tier2Penalty;
                tracker.bestTier2TieHash = tieHash;
                tracker.tier2Pos = new BlockPos(worldX, eval.medianY(), worldZ);
            }
        } else {
            int tier3Penalty = eval.coreWetCount() * 5000 + eval.outerWetCount() * 1500 + basePenalty;
            if (tier3Penalty < tracker.bestTier3Penalty
                    || (tier3Penalty == tracker.bestTier3Penalty && tieHash > tracker.bestTier3TieHash)) {
                tracker.bestTier3Penalty = tier3Penalty;
                tracker.bestTier3TieHash = tieHash;
                tracker.tier3Pos = new BlockPos(worldX, eval.medianY(), worldZ);
            }
        }
    }

    private record DenseFootprintEvaluation(
            boolean centerDry,
            int coreWetCount,
            int outerWetCount,
            int variance,
            int medianY,
            int roughness,
            int maxLocalStep
    ) {}

    private static int cachedBareSurfaceY(
            ServerLevel level,
            int subMinX,
            int subMinZ,
            int[][] cache,
            int worldX,
            int worldZ,
            boolean ignoreIceBlocks
    ) {
        int lx = worldX - subMinX;
        int lz = worldZ - subMinZ;
        if (lx >= 0 && lx < SUBREGION_SIZE && lz >= 0 && lz < SUBREGION_SIZE) {
            int val = cache[lx][lz];
            if (val != Integer.MAX_VALUE) {
                return val;
            }
            int computed = findBareTerrainSurfaceY(level, worldX, worldZ, ignoreIceBlocks);
            cache[lx][lz] = computed;
            return computed;
        }
        return findBareTerrainSurfaceY(level, worldX, worldZ, ignoreIceBlocks);
    }

    private static int[] buildDenseAxisCoords(int center, int halfSpan) {
        int count = halfSpan + 1; // step 2 over [-halfSpan..+halfSpan] -> ceil((2*halfSpan+1)/2) + (odd? 1 : 0)
        int[] buf = new int[count + 2];
        int n = 0;
        for (int d = -halfSpan; d <= halfSpan; d += 2) {
            buf[n++] = center + d;
        }
        if ((halfSpan & 1) != 0) {
            buf[n++] = center + halfSpan;
        }
        return Arrays.copyOf(buf, n);
    }

    private static DenseFootprintEvaluation evaluateFootprintDense(
            ServerLevel level,
            int subMinX,
            int subMinZ,
            int[][] surfaceCache,
            int cx,
            int cz,
            int hw,
            int hl,
            boolean ignoreIceBlocks
    ) {
        int centerY = cachedBareSurfaceY(level, subMinX, subMinZ, surfaceCache, cx, cz, ignoreIceBlocks);
        boolean centerDry = centerY != Integer.MIN_VALUE;

        int coreHalfW = Math.max(2, (hw * 3) / 5);
        int coreHalfL = Math.max(2, (hl * 3) / 5);
        int coreWetCount = 0;
        int outerWetCount = 0;

        int[] xs = buildDenseAxisCoords(cx, hw);
        int[] zs = buildDenseAxisCoords(cz, hl);
        int[][] grid = new int[xs.length][zs.length];
        int[] dryVals = new int[xs.length * zs.length];
        int dryCount = 0;

        for (int ix = 0; ix < xs.length; ix++) {
            int dx = xs[ix] - cx;
            for (int iz = 0; iz < zs.length; iz++) {
                int dz = zs[iz] - cz;
                int y = cachedBareSurfaceY(level, subMinX, subMinZ, surfaceCache, xs[ix], zs[iz], ignoreIceBlocks);
                grid[ix][iz] = y;
                if (y == Integer.MIN_VALUE) {
                    if (Math.abs(dx) <= coreHalfW && Math.abs(dz) <= coreHalfL) {
                        coreWetCount++;
                    } else {
                        outerWetCount++;
                    }
                } else {
                    dryVals[dryCount++] = y;
                }
            }
        }

        if (dryCount == 0) {
            return new DenseFootprintEvaluation(centerDry, coreWetCount, outerWetCount, 0, centerY, 0, 0);
        }

        Arrays.sort(dryVals, 0, dryCount);
        int minY = dryVals[0];
        int maxY = dryVals[dryCount - 1];
        int medianY = dryVals[dryCount / 2];

        long sumAbsDiff = 0;
        for (int i = 0; i < dryCount; i++) {
            sumAbsDiff += Math.abs(dryVals[i] - medianY);
        }
        int roughness = (int) Math.round((sumAbsDiff * 25.0) / dryCount);

        int maxLocalStep = 0;
        for (int ix = 0; ix < xs.length; ix++) {
            for (int iz = 0; iz < zs.length; iz++) {
                int a = grid[ix][iz];
                if (a == Integer.MIN_VALUE) continue;
                if (ix + 1 < xs.length && grid[ix + 1][iz] != Integer.MIN_VALUE) {
                    maxLocalStep = Math.max(maxLocalStep, Math.abs(a - grid[ix + 1][iz]));
                }
                if (iz + 1 < zs.length && grid[ix][iz + 1] != Integer.MIN_VALUE) {
                    maxLocalStep = Math.max(maxLocalStep, Math.abs(a - grid[ix][iz + 1]));
                }
            }
        }

        return new DenseFootprintEvaluation(centerDry, coreWetCount, outerWetCount, maxY - minY, medianY, roughness, maxLocalStep);
    }

    /**
     * Resolves a terrain-aware plus-shape site placement inside the 64x64 subregion:
     * 1) Scans candidate junction centers for dry walkable terrain (not requiring the full compound to be flat).
     * 2) Independently evaluates each cardinal arm (N/E/S/W) strictly over each structure's actual rotated
     *    footprint to find its natural ground elevation (groundYA, groundYB).
     * 3) Scores all 12 distinct (slotA, slotB) pairs with Option A terraced elevation preference (dY <= 4).
     */
    public static CrossSitePlacement resolveCrossSitePlacement(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long siteSeed,
            int hubHalf,
            Vec3i sizeA, Direction nativeFrontA, boolean rotateA,
            Vec3i sizeB, Direction nativeFrontB, boolean rotateB,
            Set<TerrainType> preferredTerrains
    ) {
        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SUBREGION_SIZE;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SUBREGION_SIZE;
        int subMaxX = subMinX + SUBREGION_SIZE - 1;
        int subMaxZ = subMinZ + SUBREGION_SIZE - 1;

        Direction[] cardinals = { Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST };

        CrossSitePlacement bestPlacement = null;
        int bestPenalty = Integer.MAX_VALUE;
        long bestTieHash = Long.MIN_VALUE;

        for (int lx = 14; lx <= 50; lx += 4) {
            for (int lz = 14; lz <= 50; lz += 4) {
                int cx = subMinX + lx;
                int cz = subMinZ + lz;
                FootprintEvaluation hubEval = evaluateHubWalkability(level, cx, cz, hubHalf);
                if (!hubEval.valid()) {
                    continue;
                }
                int hubGroundY = hubEval.medianY() - 1;
                BlockPos centerGround = new BlockPos(cx, hubGroundY, cz);

                FootprintEvaluation[] evalA = new FootprintEvaluation[4];
                BlockPos[] minA = new BlockPos[4];
                Vec3i[] rotSizeA = new Vec3i[4];

                FootprintEvaluation[] evalB = new FootprintEvaluation[4];
                BlockPos[] minB = new BlockPos[4];
                Vec3i[] rotSizeB = new Vec3i[4];

                for (int d = 0; d < 4; d++) {
                    Direction slot = cardinals[d];

                    Rotation rA = rotateA
                            ? MissionTemplatePlacer.rotationBetween(nativeFrontA, slot.getOpposite())
                            : Rotation.NONE;
                    rotSizeA[d] = MissionTemplatePlacer.rotatedSize(sizeA, rA);
                    minA[d] = MissionTemplatePlacer.computeCrossSlotMinCorner(
                            centerGround, slot, rotSizeA[d].getX(), rotSizeA[d].getZ(), hubHalf);
                    if (!isCollidingWithBase(level, regionX, regionZ,
                            minA[d].getX() + rotSizeA[d].getX() / 2,
                            minA[d].getZ() + rotSizeA[d].getZ() / 2,
                            rotSizeA[d].getX() / 2, rotSizeA[d].getZ() / 2)) {
                        evalA[d] = evaluateFootprintBox(
                                level, minA[d].getX(), minA[d].getZ(), rotSizeA[d].getX(), rotSizeA[d].getZ());
                    } else {
                        evalA[d] = new FootprintEvaluation(false, 0, 0, 0, 0);
                    }

                    Rotation rB = rotateB
                            ? MissionTemplatePlacer.rotationBetween(nativeFrontB, slot.getOpposite())
                            : Rotation.NONE;
                    rotSizeB[d] = MissionTemplatePlacer.rotatedSize(sizeB, rB);
                    minB[d] = MissionTemplatePlacer.computeCrossSlotMinCorner(
                            centerGround, slot, rotSizeB[d].getX(), rotSizeB[d].getZ(), hubHalf);
                    if (!isCollidingWithBase(level, regionX, regionZ,
                            minB[d].getX() + rotSizeB[d].getX() / 2,
                            minB[d].getZ() + rotSizeB[d].getZ() / 2,
                            rotSizeB[d].getX() / 2, rotSizeB[d].getZ() / 2)) {
                        evalB[d] = evaluateFootprintBox(
                                level, minB[d].getX(), minB[d].getZ(), rotSizeB[d].getX(), rotSizeB[d].getZ());
                    } else {
                        evalB[d] = new FootprintEvaluation(false, 0, 0, 0, 0);
                    }
                }

                boolean biomeMatch = matchesPreferredTerrain(level, cx, cz, preferredTerrains);
                int biomePenalty = biomeMatch ? 0 : GENTLE_BIOME_MISMATCH_PENALTY;
                int hubPenalty = hubEval.variance() * 12 + Math.max(0, hubEval.maxLocalStep() - 1) * 55;

                for (int i = 0; i < 4; i++) {
                    if (!evalA[i].valid()) continue;
                    int groundYA = evalA[i].medianY() - 1;
                    int overhangA = computeSubregionOverhang(
                            minA[i].getX(), minA[i].getZ(), rotSizeA[i].getX(), rotSizeA[i].getZ(),
                            subMinX + 1, subMaxX - 1, subMinZ + 1, subMaxZ - 1);
                    int armPenaltyA = evalA[i].variance() * 140 + evalA[i].maxLocalStep() * 70 + evalA[i].roughness() * 12;

                    for (int j = 0; j < 4; j++) {
                        if (i == j || !evalB[j].valid()) continue;
                        int groundYB = evalB[j].medianY() - 1;
                        int overhangB = computeSubregionOverhang(
                                minB[j].getX(), minB[j].getZ(), rotSizeB[j].getX(), rotSizeB[j].getZ(),
                                subMinX + 1, subMaxX - 1, subMinZ + 1, subMaxZ - 1);
                        int armPenaltyB = evalB[j].variance() * 140 + evalB[j].maxLocalStep() * 70 + evalB[j].roughness() * 12;

                        int deltaAHub = Math.abs(groundYA - hubGroundY);
                        int deltaBHub = Math.abs(groundYB - hubGroundY);
                        int deltaAB = Math.abs(groundYA - groundYB);
                        int elevPenalty = Math.max(0, deltaAHub - 2) * 45
                                + Math.max(0, deltaBHub - 2) * 45
                                + Math.max(0, deltaAB - 4) * 35;

                        int overhangPenalty = (overhangA + overhangB) * 80;
                        int totalPenalty = armPenaltyA + armPenaltyB + hubPenalty + elevPenalty + overhangPenalty + biomePenalty;

                        long tieHash = WeightedMissionSelector.mix64(
                                siteSeed ^ (cx * 7919L) ^ (cz * 104729L) ^ (i * 31L) ^ (j * 131L));

                        if (totalPenalty < bestPenalty || (totalPenalty == bestPenalty && tieHash > bestTieHash)) {
                            bestPenalty = totalPenalty;
                            bestTieHash = tieHash;
                            bestPlacement = new CrossSitePlacement(
                                    centerGround, cardinals[i], groundYA, cardinals[j], groundYB);
                        }
                    }
                }
            }
        }

        if (bestPlacement != null) {
            return bestPlacement;
        }

        // Fallback if subregion terrain is heavily submerged: anchor center via standard solver, sample each arm
        BlockPos fallbackAnchor = resolveDryLandAnchor(
                level, regionX, regionZ, subX, subZ, siteSeed, 14, 14, preferredTerrains);
        int fx = (fallbackAnchor != null) ? fallbackAnchor.getX() : (subMinX + 32);
        int fz = (fallbackAnchor != null) ? fallbackAnchor.getZ() : (subMinZ + 32);
        int fy = (fallbackAnchor != null) ? (fallbackAnchor.getY() - 1) : (level.getMinBuildHeight() + 63);
        BlockPos centerGround = new BlockPos(fx, fy, fz);
        Direction[] slots = MissionTemplatePlacer.pickTwoDistinctCardinalSlots(siteSeed);

        Rotation rA = rotateA ? MissionTemplatePlacer.rotationBetween(nativeFrontA, slots[0].getOpposite()) : Rotation.NONE;
        Vec3i rsA = MissionTemplatePlacer.rotatedSize(sizeA, rA);
        BlockPos mA = MissionTemplatePlacer.computeCrossSlotMinCorner(centerGround, slots[0], rsA.getX(), rsA.getZ(), hubHalf);
        int yA = findBareTerrainSurfaceY(level, mA.getX() + rsA.getX() / 2, mA.getZ() + rsA.getZ() / 2);

        Rotation rB = rotateB ? MissionTemplatePlacer.rotationBetween(nativeFrontB, slots[1].getOpposite()) : Rotation.NONE;
        Vec3i rsB = MissionTemplatePlacer.rotatedSize(sizeB, rB);
        BlockPos mB = MissionTemplatePlacer.computeCrossSlotMinCorner(centerGround, slots[1], rsB.getX(), rsB.getZ(), hubHalf);
        int yB = findBareTerrainSurfaceY(level, mB.getX() + rsB.getX() / 2, mB.getZ() + rsB.getZ() / 2);

        return new CrossSitePlacement(
                centerGround,
                slots[0], (yA != Integer.MIN_VALUE) ? (yA - 1) : fy,
                slots[1], (yB != Integer.MIN_VALUE) ? (yB - 1) : fy
        );
    }

    private static int computeSubregionOverhang(
            int boxMinX, int boxMinZ, int widthX, int depthZ,
            int boundMinX, int boundMaxX, int boundMinZ, int boundMaxZ
    ) {
        int boxMaxX = boxMinX + widthX - 1;
        int boxMaxZ = boxMinZ + depthZ - 1;
        int overX = Math.max(0, boundMinX - boxMinX) + Math.max(0, boxMaxX - boundMaxX);
        int overZ = Math.max(0, boundMinZ - boxMinZ) + Math.max(0, boxMaxZ - boundMaxZ);
        return overX + overZ;
    }

    private static FootprintEvaluation evaluateHubWalkability(ServerLevel level, int cx, int cz, int hubHalf) {
        int r = Math.max(2, Math.min(hubHalf, 4));
        int[] xs = { cx - r, cx, cx + r };
        int[] zs = { cz - r, cz, cz + r };
        int[][] grid = new int[3][3];
        int[] flat = new int[9];
        int idx = 0;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;

        for (int ix = 0; ix < 3; ix++) {
            for (int iz = 0; iz < 3; iz++) {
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
        int medianY = flat[4];
        int roughness = 0;
        for (int i = 0; i < 9; i++) {
            roughness += Math.abs(flat[i] - medianY);
        }
        int maxLocalStep = 0;
        for (int ix = 0; ix < 3; ix++) {
            for (int iz = 0; iz < 3; iz++) {
                if (ix + 1 < 3) maxLocalStep = Math.max(maxLocalStep, Math.abs(grid[ix][iz] - grid[ix + 1][iz]));
                if (iz + 1 < 3) maxLocalStep = Math.max(maxLocalStep, Math.abs(grid[ix][iz] - grid[ix][iz + 1]));
            }
        }
        return new FootprintEvaluation(true, maxY - minY, medianY, roughness, maxLocalStep);
    }

    private static FootprintEvaluation evaluateFootprintBox(ServerLevel level, int minX, int minZ, int widthX, int depthZ) {
        int maxX = minX + Math.max(1, widthX) - 1;
        int maxZ = minZ + Math.max(1, depthZ) - 1;
        int[] xs = new int[5];
        int[] zs = new int[5];
        for (int i = 0; i < 5; i++) {
            xs[i] = minX + ((maxX - minX) * i) / 4;
            zs[i] = minZ + ((maxZ - minZ) * i) / 4;
        }
        return sample5x5Footprint(level, xs, zs, false);
    }

    private static FootprintEvaluation evaluateFootprint(ServerLevel level, int cx, int cz, int hw, int hl) {
        return evaluateFootprint(level, cx, cz, hw, hl, false);
    }

    private static FootprintEvaluation evaluateFootprint(ServerLevel level, int cx, int cz, int hw, int hl, boolean ignoreIceBlocks) {
        int[] xs = new int[] { cx - hw, cx - hw / 2, cx, cx + hw / 2, cx + hw };
        int[] zs = new int[] { cz - hl, cz - hl / 2, cz, cz + hl / 2, cz + hl };
        return sample5x5Footprint(level, xs, zs, ignoreIceBlocks);
    }

    private static FootprintEvaluation sample5x5Footprint(ServerLevel level, int[] xs, int[] zs, boolean ignoreIceBlocks) {
        int[][] grid = new int[5][5];
        int[] flat = new int[25];
        int idx = 0;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;

        for (int ix = 0; ix < 5; ix++) {
            for (int iz = 0; iz < 5; iz++) {
                int y = findBareTerrainSurfaceY(level, xs[ix], zs[iz], ignoreIceBlocks);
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

    public static boolean isCollidingWithBase(ServerLevel level, int regionX, int regionZ, int worldX, int worldZ, int halfW, int halfL) {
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
