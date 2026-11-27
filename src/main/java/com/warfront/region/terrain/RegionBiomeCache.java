package com.warfront.region.terrain;

import com.warfront.map.BiomeMapColors;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Unified, session-resident Overworld biome and climate elevation cache at full
 * 4x4 block (QuartPos) resolution across 128x128 strategic regions.
 *
 * <p>Eliminates chunk-center aliasing, underground cave-biome leaks, loaded/unloaded
 * chunk seams, and duplicate multi-noise lookups by sampling lock-free directly
 * from {@link BiomeSource#getNoiseBiome(int, int, int, Climate.Sampler)} with
 * unified climate surface height estimation and upward cave bypass.</p>
 */
public final class RegionBiomeCache {

    public static final int QUARTS_PER_CHUNK = 4;
    public static final int CHUNKS_PER_REGION = 8;
    public static final int QUARTS_PER_REGION = QUARTS_PER_CHUNK * CHUNKS_PER_REGION; // 32
    public static final int QUARTS_PER_REGION_SQ = QUARTS_PER_REGION * QUARTS_PER_REGION; // 1024
    public static final int CHUNKS_PER_REGION_SQ = CHUNKS_PER_REGION * CHUNKS_PER_REGION; // 64
    public static final int WATER_COLOR_FLAG = 0x01000000;

    private static final ResourceLocation FALLBACK_BIOME_ID = ResourceLocation.withDefaultNamespace("plains");
    private static final PaletteEntry FALLBACK_ENTRY = new PaletteEntry(
            FALLBACK_BIOME_ID, null, TerrainType.PLAINS, false, false, false, false, 68);

    public record PaletteEntry(
            ResourceLocation id,
            Holder<Biome> holder,
            TerrainType terrainType,
            boolean isOcean,
            boolean isDeepOcean,
            boolean isRiver,
            boolean isBeach,
            int calibratedElevation
    ) {
        public boolean isAquaticOrBeach() {
            return isOcean || isRiver || isBeach;
        }
    }

    public record RegionBiomeTile(
            int regionX,
            int regionZ,
            byte[] quartBiomeIndices,
            byte[] chunkElevations
    ) {
        public int quartBiomeIndex(int localQX, int localQZ) {
            return quartBiomeIndices[(localQZ << 5) | localQX] & 0xFF;
        }

        public int chunkElevation(int localCX, int localCZ) {
            return chunkElevations[(localCZ << 3) | localCX] & 0xFF;
        }
    }

    private static volatile long cachedSeed = Long.MIN_VALUE;
    private static volatile long sessionId = 1L;
    private static final ConcurrentHashMap<Long, RegionBiomeTile> TILE_CACHE = new ConcurrentHashMap<>();
    private static final Object PALETTE_LOCK = new Object();
    private static final CopyOnWriteArrayList<PaletteEntry> PALETTE = new CopyOnWriteArrayList<>();
    private static final ConcurrentHashMap<Holder<Biome>, Integer> HOLDER_TO_INDEX = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ResourceLocation, Integer> ID_TO_INDEX = new ConcurrentHashMap<>();

    static {
        resetPaletteLocked();
    }

    private RegionBiomeCache() {
    }

    private static void resetPaletteLocked() {
        PALETTE.clear();
        HOLDER_TO_INDEX.clear();
        ID_TO_INDEX.clear();
        PALETTE.add(FALLBACK_ENTRY);
        ID_TO_INDEX.put(FALLBACK_BIOME_ID, 0);
    }

    private static ServerLevel ensureOverworld(ServerLevel level) {
        if (level != null && level.dimension() != Level.OVERWORLD) {
            if (level.getServer() != null && level.getServer().overworld() != null) {
                return level.getServer().overworld();
            }
        }
        return level;
    }

    private static void ensureSeed(ServerLevel overworld) {
        if (overworld == null) {
            return;
        }
        long seed = overworld.getSeed();
        if (cachedSeed != seed) {
            synchronized (PALETTE_LOCK) {
                if (cachedSeed != seed) {
                    TILE_CACHE.clear();
                    resetPaletteLocked();
                    cachedSeed = seed;
                    sessionId = nextSessionId(seed);
                }
            }
        }
    }

    private static long nextSessionId(long seed) {
        long next = (System.nanoTime() ^ seed ^ (sessionId * 0x9E3779B97F4A7C15L)) | 1L;
        return next == sessionId ? (next + 2L) | 1L : next;
    }

    public static long getSessionId(ServerLevel level) {
        ServerLevel overworld = ensureOverworld(level);
        ensureSeed(overworld);
        return sessionId;
    }

    public static PaletteEntry getPaletteEntry(int index) {
        if (index < 0 || index >= PALETTE.size()) {
            return FALLBACK_ENTRY;
        }
        return PALETTE.get(index);
    }

    public static int[] snapshotPaletteRgb() {
        int size = PALETTE.size();
        int[] packed = new int[size];
        for (int i = 0; i < size; i++) {
            PaletteEntry entry = PALETTE.get(i);
            int rgb = BiomeMapColors.colorForId(entry.id()) & 0x00FFFFFF;
            int waterBit = (entry.isOcean() || entry.isRiver()) ? WATER_COLOR_FLAG : 0;
            packed[i] = waterBit | rgb;
        }
        return packed;
    }

    private static int registerBiome(Holder<Biome> biome) {
        if (biome == null) {
            return 0;
        }
        Integer existing = HOLDER_TO_INDEX.get(biome);
        if (existing != null) {
            return existing;
        }
        synchronized (PALETTE_LOCK) {
            existing = HOLDER_TO_INDEX.get(biome);
            if (existing != null) {
                return existing;
            }
            ResourceLocation id = biome.unwrapKey().map(k -> k.location()).orElse(null);
            if (id != null) {
                Integer byId = ID_TO_INDEX.get(id);
                if (byId != null) {
                    if (byId == 0 && PALETTE.get(0).holder() == null) {
                        // Keep fallback slot 0 cleanly distinct only if ID is not plains;
                        // if it IS minecraft:plains, reuse index 0 without replacing fallback semantics.
                        HOLDER_TO_INDEX.put(biome, 0);
                        return 0;
                    }
                    HOLDER_TO_INDEX.put(biome, byId);
                    return byId;
                }
            }
            if (PALETTE.size() >= 256) {
                return 0;
            }
            String path = id != null ? id.getPath().toLowerCase() : "";
            boolean isDeepOcean = biome.is(BiomeTags.IS_DEEP_OCEAN)
                    || (path.contains("deep") && path.contains("ocean"));
            boolean isOcean = isDeepOcean || biome.is(BiomeTags.IS_OCEAN) || path.contains("ocean");
            boolean isRiver = biome.is(BiomeTags.IS_RIVER) || path.contains("river");
            boolean isBeach = biome.is(BiomeTags.IS_BEACH) || path.contains("beach") || path.contains("shore");
            TerrainType terrainType = TerrainType.fromPath(path);
            int calibratedElev = BiomeElevation.getCalibratedElevation(biome);

            int newIdx = PALETTE.size();
            PaletteEntry entry = new PaletteEntry(
                    id != null ? id : FALLBACK_BIOME_ID,
                    biome,
                    terrainType,
                    isOcean,
                    isDeepOcean,
                    isRiver,
                    isBeach,
                    calibratedElev
            );
            PALETTE.add(entry);
            HOLDER_TO_INDEX.put(biome, newIdx);
            if (id != null) {
                ID_TO_INDEX.put(id, newIdx);
            }
            return newIdx;
        }
    }

    public static RegionBiomeTile getCachedTile(ServerLevel level, int regionX, int regionZ) {
        ServerLevel overworld = ensureOverworld(level);
        if (overworld == null) {
            return null;
        }
        ensureSeed(overworld);
        return TILE_CACHE.get(ChunkPos.asLong(regionX, regionZ));
    }

    public static RegionBiomeTile getOrComputeTile(ServerLevel level, int regionX, int regionZ) {
        ServerLevel overworld = ensureOverworld(level);
        if (overworld == null) {
            byte[] emptyQuarts = new byte[QUARTS_PER_REGION_SQ];
            byte[] defaultElevs = new byte[CHUNKS_PER_REGION_SQ];
            java.util.Arrays.fill(defaultElevs, (byte) 68);
            return new RegionBiomeTile(regionX, regionZ, emptyQuarts, defaultElevs);
        }
        ensureSeed(overworld);
        long key = ChunkPos.asLong(regionX, regionZ);
        RegionBiomeTile cached = TILE_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        RegionBiomeTile computed = computeTile(overworld, regionX, regionZ);
        RegionBiomeTile raced = TILE_CACHE.putIfAbsent(key, computed);
        return raced != null ? raced : computed;
    }

    private static RegionBiomeTile computeTile(ServerLevel overworld, int regionX, int regionZ) {
        BiomeSource biomeSource = overworld.getChunkSource().getGenerator().getBiomeSource();
        RandomState randomState = overworld.getChunkSource().randomState();
        Climate.Sampler sampler = randomState != null ? randomState.sampler() : null;

        int minChunkX = regionX * CHUNKS_PER_REGION;
        int minChunkZ = regionZ * CHUNKS_PER_REGION;
        int minY = overworld.getMinBuildHeight();
        int maxY = overworld.getMaxBuildHeight();

        int[] chunkClimateOffsets = new int[CHUNKS_PER_REGION_SQ];
        int[] chunkSampleQuartY = new int[CHUNKS_PER_REGION_SQ];

        for (int cz = 0; cz < CHUNKS_PER_REGION; cz++) {
            for (int cx = 0; cx < CHUNKS_PER_REGION; cx++) {
                int cIdx = (cz << 3) | cx;
                int offset = BiomeElevation.computeClimateOffset(sampler, minChunkX + cx, minChunkZ + cz);
                chunkClimateOffsets[cIdx] = offset;
                int estSurfaceY = Math.clamp(68 + offset, 40, 240);
                int clampedY = Math.clamp(estSurfaceY, minY, maxY - 1);
                chunkSampleQuartY[cIdx] = clampedY >> 2;
            }
        }

        byte[] quartBiomeIndices = new byte[QUARTS_PER_REGION_SQ];
        int baseQX = minChunkX << 2;
        int baseQZ = minChunkZ << 2;

        for (int localQZ = 0; localQZ < QUARTS_PER_REGION; localQZ++) {
            int localCZ = localQZ >> 2;
            int rowOffset = localQZ << 5;
            int chunkRowOffset = localCZ << 3;
            for (int localQX = 0; localQX < QUARTS_PER_REGION; localQX++) {
                int localCX = localQX >> 2;
                int sampleQY = chunkSampleQuartY[chunkRowOffset | localCX];
                Holder<Biome> biome = sampleSurfaceBiomeFromSource(
                        overworld, biomeSource, sampler, baseQX + localQX, baseQZ + localQZ, sampleQY, minY, maxY);
                quartBiomeIndices[rowOffset | localQX] = (byte) registerBiome(biome);
            }
        }

        byte[] chunkElevations = new byte[CHUNKS_PER_REGION_SQ];
        for (int cz = 0; cz < CHUNKS_PER_REGION; cz++) {
            int qzStart = cz << 2;
            for (int cx = 0; cx < CHUNKS_PER_REGION; cx++) {
                int qxStart = cx << 2;
                int baseElevSum = 0;
                for (int dz = 0; dz < QUARTS_PER_CHUNK; dz++) {
                    int qRow = (qzStart + dz) << 5;
                    for (int dx = 0; dx < QUARTS_PER_CHUNK; dx++) {
                        int pIdx = quartBiomeIndices[qRow | (qxStart + dx)] & 0xFF;
                        baseElevSum += getPaletteEntry(pIdx).calibratedElevation();
                    }
                }
                int avgBase = Math.round(baseElevSum / 16.0f);
                int cIdx = (cz << 3) | cx;
                int finalElev = BiomeElevation.combineBaseAndClimateOffset(avgBase, chunkClimateOffsets[cIdx]);
                chunkElevations[cIdx] = (byte) Math.clamp(finalElev, 0, 255);
            }
        }

        return new RegionBiomeTile(regionX, regionZ, quartBiomeIndices, chunkElevations);
    }

    private static Holder<Biome> sampleSurfaceBiomeFromSource(
            ServerLevel overworld,
            BiomeSource biomeSource,
            Climate.Sampler sampler,
            int qx,
            int qz,
            int sampleQuartY,
            int minY,
            int maxY
    ) {
        if (biomeSource == null || sampler == null) {
            return overworld.getNoiseBiome(qx, sampleQuartY, qz);
        }
        Holder<Biome> biome = biomeSource.getNoiseBiome(qx, sampleQuartY, qz, sampler);
        if (BiomeElevation.isCaveBiome(biome)) {
            int sampleY = Math.clamp(sampleQuartY << 2, minY, maxY - 1);
            int upwardY = Math.max(sampleY + 32, 120);
            while (upwardY < maxY - 16) {
                Holder<Biome> candidate = biomeSource.getNoiseBiome(qx, upwardY >> 2, qz, sampler);
                if (!BiomeElevation.isCaveBiome(candidate)) {
                    return candidate;
                }
                upwardY += 32;
            }
        }
        return biome;
    }

    /**
     * Direct lock-free surface biome query at block coordinates using unified climate surface estimation
     * and cave-bypass without computing or storing an entire 32x32 region tile.
     */
    public static Holder<Biome> sampleSurfaceBiomeDirect(ServerLevel level, int blockX, int blockZ) {
        ServerLevel overworld = ensureOverworld(level);
        if (overworld == null) {
            return null;
        }
        BiomeSource biomeSource = overworld.getChunkSource().getGenerator().getBiomeSource();
        RandomState randomState = overworld.getChunkSource().randomState();
        Climate.Sampler sampler = randomState != null ? randomState.sampler() : null;

        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        int offset = BiomeElevation.computeClimateOffset(sampler, chunkX, chunkZ);
        int estSurfaceY = Math.clamp(68 + offset, 40, 240);
        int minY = overworld.getMinBuildHeight();
        int maxY = overworld.getMaxBuildHeight();
        int sampleQY = Math.clamp(estSurfaceY, minY, maxY - 1) >> 2;
        return sampleSurfaceBiomeFromSource(overworld, biomeSource, sampler, blockX >> 2, blockZ >> 2, sampleQY, minY, maxY);
    }

    /**
     * Samples the surface biome at block coordinates, preferring an already-cached {@link RegionBiomeTile}
     * and otherwise executing {@link #sampleSurfaceBiomeDirect} identically.
     */
    public static Holder<Biome> sampleSurfaceBiomeAtBlock(ServerLevel level, int blockX, int blockZ) {
        ServerLevel overworld = ensureOverworld(level);
        if (overworld == null) {
            return null;
        }
        int regionX = Math.floorDiv(blockX, 128);
        int regionZ = Math.floorDiv(blockZ, 128);
        RegionBiomeTile tile = getCachedTile(overworld, regionX, regionZ);
        if (tile != null) {
            int localQX = Math.floorMod(blockX >> 2, QUARTS_PER_REGION);
            int localQZ = Math.floorMod(blockZ >> 2, QUARTS_PER_REGION);
            Holder<Biome> cachedHolder = getPaletteEntry(tile.quartBiomeIndex(localQX, localQZ)).holder();
            if (cachedHolder != null) {
                return cachedHolder;
            }
        }
        return sampleSurfaceBiomeDirect(overworld, blockX, blockZ);
    }

    /**
     * Pre-bakes all region biome tiles in the given inclusive region bounds in parallel using
     * lock-free noise biome sampling.
     */
    public static void preBakeRegions(ServerLevel level, int minRX, int maxRX, int minRZ, int maxRZ) {
        ServerLevel overworld = ensureOverworld(level);
        if (overworld == null) {
            return;
        }
        ensureSeed(overworld);
        int count = Math.max(0, (maxRX - minRX + 1) * (maxRZ - minRZ + 1));
        List<long[]> coords = new ArrayList<>(count);
        for (int rx = minRX; rx <= maxRX; rx++) {
            for (int rz = minRZ; rz <= maxRZ; rz++) {
                coords.add(new long[] { rx, rz });
            }
        }
        coords.parallelStream().forEach(c -> getOrComputeTile(overworld, (int) c[0], (int) c[1]));
    }

    public static void clearAll() {
        synchronized (PALETTE_LOCK) {
            TILE_CACHE.clear();
            resetPaletteLocked();
            long prevSeed = cachedSeed;
            cachedSeed = Long.MIN_VALUE;
            sessionId = nextSessionId(prevSeed);
        }
    }
}
