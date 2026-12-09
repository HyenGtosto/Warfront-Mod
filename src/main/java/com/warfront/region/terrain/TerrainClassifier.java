package com.warfront.region.terrain;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side tactical terrain classification engine.
 *
 * Consumes full 4x4 block (QuartPos) biome histograms from {@link RegionBiomeCache}
 * without triggering chunk generation or 3D noise router evaluations.
 * Computes subregion-level ground-truth terrain and averages across macro regions
 * to produce dual-element compound names (e.g. "Rivery Plains", "Mountainous Jungle").
 */
public final class TerrainClassifier {

    public record SubRegionTerrainData(TerrainType primary, TerrainType secondary, String displayName) {
    }

    /**
     * Hidden internal subregion terrain composition used strictly for mixed-region mission
     * selection weights without modifying player-facing map HUD readouts.
     */
    public record SubRegionMissionProfile(TerrainType primary, TerrainType secondary, int primaryWeightPct) {
        public SubRegionMissionProfile {
            if (primary == null) {
                primary = TerrainType.PLAINS;
            }
            if (secondary == null || secondary == primary) {
                secondary = null;
                primaryWeightPct = 100;
            } else {
                primaryWeightPct = Math.clamp(primaryWeightPct, 1, 99);
            }
        }

        public int secondaryWeightPct() {
            return secondary != null ? Math.max(0, 100 - primaryWeightPct) : 0;
        }
    }

    private static final int REGION_LAND_LOCK_PCT = 40;
    private static final int REGION_RIVER_SECONDARY_PCT = 8;
    private static final int SUBREGION_RIVER_SECONDARY_PCT = 12;
    private static final int DEFAULT_SECONDARY_PCT = 20;

    private static final Map<Long, String> REGION_NAME_CACHE = new ConcurrentHashMap<>();
    private static final Map<Long, SubRegionTerrainData> SUBREGION_DATA_CACHE = new ConcurrentHashMap<>();
    private static final Map<Long, SubRegionMissionProfile> SUBREGION_MISSION_PROFILE_CACHE = new ConcurrentHashMap<>();
    private static volatile long cachedSeed = Long.MIN_VALUE;

    private TerrainClassifier() {
    }

    private static void ensureSeed(ServerLevel level) {
        if (level != null) {
            long seed = level.getSeed();
            if (cachedSeed != seed) {
                cachedSeed = seed;
                REGION_NAME_CACHE.clear();
                SUBREGION_DATA_CACHE.clear();
                SUBREGION_MISSION_PROFILE_CACHE.clear();
            }
        }
    }

    /**
     * Resolves the authoritative compound terrain name for a macro region (e.g. "Rivery Plains", "Mountainous Jungle").
     */
    public static String getRegionTerrainName(ServerLevel level, int rx, int rz) {
        if (level == null) {
            return "Plains";
        }
        ensureSeed(level);
        long key = ChunkPos.asLong(rx, rz);
        String cached = REGION_NAME_CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        RegionBiomeCache.RegionBiomeTile tile = RegionBiomeCache.getOrComputeTile(level, rx, rz);
        int[] counts = new int[TerrainType.values().length];
        for (int qz = 0; qz < RegionBiomeCache.QUARTS_PER_REGION; qz++) {
            for (int qx = 0; qx < RegionBiomeCache.QUARTS_PER_REGION; qx++) {
                TerrainType t = RegionBiomeCache.getPaletteEntry(tile.quartBiomeIndex(qx, qz)).terrainType();
                counts[t.ordinal()]++;
            }
        }

        String compoundName = classifyHistogram(
                counts,
                RegionBiomeCache.QUARTS_PER_REGION_SQ,
                REGION_RIVER_SECONDARY_PCT,
                DEFAULT_SECONDARY_PCT).displayName();
        REGION_NAME_CACHE.put(key, compoundName);
        return compoundName;
    }

    /**
     * Resolves the tactical terrain classification for a 64 x 64 block subregion.
     */
    public static SubRegionTerrainData getSubRegionTerrain(ServerLevel level, int rx, int rz, int sx, int sz) {
        ensureSeed(level);
        long subKey = subRegionKey(rx, rz, sx, sz);
        SubRegionTerrainData cached = SUBREGION_DATA_CACHE.get(subKey);
        if (cached != null) {
            return cached;
        }

        if (level == null) {
            SubRegionTerrainData fallback = new SubRegionTerrainData(TerrainType.PLAINS, null, "PLAINS");
            SUBREGION_DATA_CACHE.put(subKey, fallback);
            return fallback;
        }

        RegionBiomeCache.RegionBiomeTile tile = RegionBiomeCache.getOrComputeTile(level, rx, rz);
        int[] counts = countSubRegionTerrainQuarts(tile, sx, sz);

        SubRegionTerrainData data = classifyHistogram(
                counts,
                256,
                SUBREGION_RIVER_SECONDARY_PCT,
                DEFAULT_SECONDARY_PCT);
        SUBREGION_DATA_CACHE.put(subKey, data);
        return data;
    }

    /**
     * Resolves the hidden internal mission terrain profile (primary + optional >=20% non-aquatic
     * secondary terrain and proportional share) for a 64 x 64 block subregion.
     */
    public static SubRegionMissionProfile getSubRegionMissionProfile(ServerLevel level, int rx, int rz, int sx, int sz) {
        ensureSeed(level);
        long subKey = subRegionKey(rx, rz, sx, sz);
        SubRegionMissionProfile cached = SUBREGION_MISSION_PROFILE_CACHE.get(subKey);
        if (cached != null) {
            return cached;
        }
        if (level == null) {
            SubRegionMissionProfile fallback = new SubRegionMissionProfile(TerrainType.PLAINS, null, 100);
            SUBREGION_MISSION_PROFILE_CACHE.put(subKey, fallback);
            return fallback;
        }

        RegionBiomeCache.RegionBiomeTile tile = RegionBiomeCache.getOrComputeTile(level, rx, rz);
        int[] counts = countSubRegionTerrainQuarts(tile, sx, sz);
        TerrainType[] types = TerrainType.values();
        int totalQuarts = 256;
        if (counts[TerrainType.RIVER.ordinal()] * 100 > totalQuarts * 50) {
            SubRegionMissionProfile riverProfile = new SubRegionMissionProfile(TerrainType.RIVER, null, 100);
            SUBREGION_MISSION_PROFILE_CACHE.put(subKey, riverProfile);
            return riverProfile;
        }
        int aquaticTotal = counts[TerrainType.RIVER.ordinal()] + counts[TerrainType.OCEAN.ordinal()];
        int landTotal = totalQuarts - aquaticTotal;
        boolean lockPrimaryToLand = (landTotal * 100) >= (totalQuarts * REGION_LAND_LOCK_PCT);

        TerrainType primary = TerrainType.PLAINS;
        int primaryCount = -1;
        for (TerrainType t : types) {
            if (lockPrimaryToLand && (t == TerrainType.RIVER || t == TerrainType.OCEAN)) {
                continue;
            }
            int count = counts[t.ordinal()];
            if (count > primaryCount) {
                primary = t;
                primaryCount = count;
            }
        }

        TerrainType secondary = null;
        int secondaryCount = -1;
        for (TerrainType t : types) {
            if (t == primary || t == TerrainType.RIVER || t == TerrainType.OCEAN) {
                continue;
            }
            int count = counts[t.ordinal()];
            if ((count * 100) >= (totalQuarts * DEFAULT_SECONDARY_PCT) && count > secondaryCount) {
                secondary = t;
                secondaryCount = count;
            }
        }

        int primaryWeightPct = 100;
        if (secondary != null && (primaryCount + secondaryCount) > 0) {
            primaryWeightPct = Math.clamp(Math.round((primaryCount * 100.0f) / (primaryCount + secondaryCount)), 1, 99);
        }

        SubRegionMissionProfile profile = new SubRegionMissionProfile(primary, secondary, primaryWeightPct);
        SUBREGION_MISSION_PROFILE_CACHE.put(subKey, profile);
        return profile;
    }

    public static long packSubRegionMissionProfiles(SubRegionMissionProfile[] profiles) {
        long packed = 0L;
        for (int i = 0; i < 4; i++) {
            SubRegionMissionProfile p = (profiles != null && i < profiles.length && profiles[i] != null)
                    ? profiles[i]
                    : new SubRegionMissionProfile(TerrainType.PLAINS, null, 100);
            int primOrd = p.primary().ordinal() & 0xF;
            int secOrd = (p.secondary() != null ? p.secondary().ordinal() : 15) & 0xF;
            int pct = Math.clamp(p.primaryWeightPct(), 0, 100) & 0xFF;
            long slot = (long) (primOrd | (secOrd << 4) | (pct << 8));
            packed |= (slot << (i * 16));
        }
        return packed;
    }

    public static SubRegionMissionProfile[] unpackSubRegionMissionProfiles(long packed) {
        TerrainType[] types = TerrainType.values();
        SubRegionMissionProfile[] profiles = new SubRegionMissionProfile[4];
        for (int i = 0; i < 4; i++) {
            int slot = (int) ((packed >>> (i * 16)) & 0xFFFFL);
            int primOrd = slot & 0xF;
            int secOrd = (slot >>> 4) & 0xF;
            int pct = (slot >>> 8) & 0xFF;
            TerrainType primary = primOrd < types.length ? types[primOrd] : TerrainType.PLAINS;
            TerrainType secondary = (secOrd != 15 && secOrd < types.length && types[secOrd] != primary) ? types[secOrd] : null;
            int weightPct = (secondary != null && pct >= 1 && pct <= 99) ? pct : 100;
            profiles[i] = new SubRegionMissionProfile(primary, secondary, weightPct);
        }
        return profiles;
    }

    private static int[] countSubRegionTerrainQuarts(RegionBiomeCache.RegionBiomeTile tile, int sx, int sz) {
        int startQX = (sx & 1) * 16;
        int startQZ = (sz & 1) * 16;
        int[] counts = new int[TerrainType.values().length];

        for (int qz = startQZ; qz < startQZ + 16; qz++) {
            for (int qx = startQX; qx < startQX + 16; qx++) {
                TerrainType t = RegionBiomeCache.getPaletteEntry(tile.quartBiomeIndex(qx, qz)).terrainType();
                counts[t.ordinal()]++;
            }
        }
        return counts;
    }

    private static SubRegionTerrainData classifyHistogram(
            int[] counts,
            int totalQuarts,
            int riverSecondaryPct,
            int defaultSecondaryPct
    ) {
        TerrainType[] types = TerrainType.values();
        int aquaticTotal = counts[TerrainType.RIVER.ordinal()] + counts[TerrainType.OCEAN.ordinal()];
        int landTotal = totalQuarts - aquaticTotal;
        boolean lockPrimaryToLand = (landTotal * 100) >= (totalQuarts * REGION_LAND_LOCK_PCT);

        TerrainType primary = TerrainType.PLAINS;
        int primaryCount = -1;
        for (TerrainType t : types) {
            if (lockPrimaryToLand && (t == TerrainType.RIVER || t == TerrainType.OCEAN)) {
                continue;
            }
            int count = counts[t.ordinal()];
            if (count > primaryCount) {
                primary = t;
                primaryCount = count;
            }
        }

        TerrainType secondary = null;
        int secondaryCount = -1;
        for (TerrainType t : types) {
            if (t == primary) {
                continue;
            }
            int count = counts[t.ordinal()];
            int thresholdPct = (t == TerrainType.RIVER) ? riverSecondaryPct : defaultSecondaryPct;
            if ((count * 100) >= (totalQuarts * thresholdPct) && count > secondaryCount) {
                secondary = t;
                secondaryCount = count;
            }
        }

        String displayName = (secondary != null)
                ? (secondary.name() + ":" + primary.name())
                : primary.name();
        return new SubRegionTerrainData(primary, secondary, displayName);
    }

    /**
     * Resolves a raw terrain descriptor (structured "SEC:PRIM" ID, single enum name, or legacy English string)
     * into a fully localized translatable Component.
     */
    public static net.minecraft.network.chat.Component getLocalizedTerrainComponent(String raw) {
        if (raw == null || raw.isEmpty()) {
            return TerrainType.PLAINS.getNounComponent();
        }
        // Case 1: Structured format "SECONDARY:PRIMARY" (e.g. "RIVER:PLAINS")
        if (raw.contains(":")) {
            String[] parts = raw.split(":", 2);
            try {
                TerrainType sec = TerrainType.valueOf(parts[0].trim().toUpperCase(java.util.Locale.ROOT));
                TerrainType prim = TerrainType.valueOf(parts[1].trim().toUpperCase(java.util.Locale.ROOT));
                return net.minecraft.network.chat.Component.translatable("terrain.warfront.compound", sec.getPrefixComponent(), prim.getNounComponent());
            } catch (Exception ignored) {
            }
        }
        // Case 2: Structured single enum name "PLAINS"
        try {
            TerrainType prim = TerrainType.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
            return prim.getNounComponent();
        } catch (Exception ignored) {
        }
        // Case 3: Legacy compound English string "Rivery Plains"
        if (raw.contains(" ")) {
            String[] parts = raw.split(" ", 2);
            TerrainType sec = findByPrefix(parts[0]);
            TerrainType prim = findByNoun(parts[1]);
            if (sec != null && prim != null) {
                return net.minecraft.network.chat.Component.translatable("terrain.warfront.compound", sec.getPrefixComponent(), prim.getNounComponent());
            }
        }
        // Case 4: Legacy single English noun "Plains"
        TerrainType prim = findByNoun(raw);
        if (prim != null) {
            return prim.getNounComponent();
        }
        return net.minecraft.network.chat.Component.literal(raw);
    }

    private static TerrainType findByPrefix(String prefix) {
        for (TerrainType t : TerrainType.values()) {
            if (t.getPrefix().equalsIgnoreCase(prefix)) return t;
        }
        return null;
    }

    private static TerrainType findByNoun(String noun) {
        for (TerrainType t : TerrainType.values()) {
            if (t.getNoun().equalsIgnoreCase(noun)) return t;
        }
        return null;
    }

    public static long subRegionKey(int regionX, int regionZ, int subX, int subZ) {
        long reg = ChunkPos.asLong(regionX, regionZ);
        int subIdx = (subZ & 1) << 1 | (subX & 1);
        return (reg << 2) | subIdx;
    }

    public static void clearCaches() {
        REGION_NAME_CACHE.clear();
        SUBREGION_DATA_CACHE.clear();
        SUBREGION_MISSION_PROFILE_CACHE.clear();
        cachedSeed = Long.MIN_VALUE;
    }
}
