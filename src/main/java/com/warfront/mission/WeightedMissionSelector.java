package com.warfront.mission;

import com.warfront.region.BaseTier;
import com.warfront.region.BiomeCategory;
import com.warfront.region.Faction;
import com.warfront.region.terrain.TerrainClassifier;
import com.warfront.region.terrain.TerrainType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shared generic deterministic mission selection and descriptor generation engine.
 *
 * Implements eligibility filtering, regional frequency cap (max 2 instances per mission type
 * in a region), repeat dampening, biome-weighted selection, and deterministic count and role
 * determination without runtime side effects.
 */
public final class WeightedMissionSelector {

    /** Maximum allowed instances of any single mission type within a single region. */
    public static final int MAX_MISSION_TYPE_INSTANCES_PER_REGION = 2;

    /** Weight multiplier applied to candidates that have already been picked once in the region. */
    public static final double REPEAT_DAMPENING_FACTOR = 0.45;

    /** Lower resistance bound for the progressive S-curve (0% chance for Hard tier at or below this value). */
    public static final float S_CURVE_MIN_RESISTANCE = 20.0f;

    /** Upper resistance bound for the progressive S-curve (100% chance for Hard tier at or above this value). */
    public static final float S_CURVE_MAX_RESISTANCE = 80.0f;

    /** Deterministic salt for subregion tier rolls. */
    private static final long TIER_ROLL_SALT = 0x7E3A9F1D4B2C8895L;

    /**
     * Calculates the probability (0.0 to 1.0) that a subregion rolls a Hard tier mission
     * based on a cubic Hermite smoothstep S-curve across [S_CURVE_MIN_RESISTANCE, S_CURVE_MAX_RESISTANCE].
     */
    public static float calculateHardMissionProbability(float resistance) {
        float clamped = Math.clamp(resistance, 0.0f, 100.0f);
        if (clamped <= S_CURVE_MIN_RESISTANCE) {
            return 0.0f;
        }
        if (clamped >= S_CURVE_MAX_RESISTANCE) {
            return 1.0f;
        }
        float t = (clamped - S_CURVE_MIN_RESISTANCE) / (S_CURVE_MAX_RESISTANCE - S_CURVE_MIN_RESISTANCE);
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * Deterministically rolls whether a subregion should generate a Hard tier mission
     * using the S-curve probability and the subregion's pseudo-random seed.
     */
    public static boolean rollHardTier(float resistance, long subSeed) {
        float pHard = calculateHardMissionProbability(resistance);
        if (pHard <= 0.0f) return false;
        if (pHard >= 1.0f) return true;

        long hash = mix64(subSeed ^ TIER_ROLL_SALT);
        double roll = ((hash & 0x7FFFFFFFFFFFFFFFL) % 100000) / 100000.0;
        return roll < pHard;
    }

    private static boolean isMutuallyExcluded(MissionType type, Map<MissionType, Integer> regionTypeCounts) {
        if (regionTypeCounts == null || type == null) {
            return false;
        }
        if (type == MissionType.ELIMINATE_HOSTILES_EASY) {
            return regionTypeCounts.getOrDefault(MissionType.ELIMINATE_HOSTILES_HARD, 0) > 0;
        }
        if (type == MissionType.ELIMINATE_HOSTILES_HARD) {
            return regionTypeCounts.getOrDefault(MissionType.ELIMINATE_HOSTILES_EASY, 0) > 0;
        }
        return false;
    }

    private WeightedMissionSelector() {
    }

    /**
     * High-quality 64-bit mixer (SplitMix64) to eliminate bit correlation and modulo bias
     * across coordinate shifts and pseudo-random seeds.
     */
    public static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /**
     * Backward-compatible overload without regional frequency tracking.
     */
    public static SubRegionMission selectAndGenerate(
            List<MissionDefinition> candidatePool,
            MissionDefinition fallbackDefinition,
            int regionX, int regionZ,
            int subX, int subZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            BiomeCategory biomeCategory,
            long seed
    ) {
        return selectAndGenerate(
                candidatePool,
                fallbackDefinition,
                regionX, regionZ,
                subX, subZ,
                faction,
                baseTier,
                resistance,
                biomeCategory,
                seed,
                null
        );
    }

    /**
     * Generates a deterministic {@link SubRegionMission} from a candidate pool of definitions,
     * enforcing the regional frequency cap (max 2 of any type per region) and repeat dampening.
     *
     * @param candidatePool      faction-specific candidate definitions
     * @param fallbackDefinition safe fallback definition if no candidates match constraints
     * @param regionX            region X coordinate
     * @param regionZ            region Z coordinate
     * @param subX               subregion X index (0 or 1)
     * @param subZ               subregion Z index (0 or 1)
     * @param faction            target enemy faction
     * @param baseTier           region base structure type
     * @param resistance         effective resistance value (0–100)
     * @param biomeCategory      region biome classification
     * @param seed               deterministic subregion seed
     * @param regionTypeCounts   tracking map of existing MissionType counts for this region, or null
     * @return immutable {@link SubRegionMission} descriptor
     */
    public static SubRegionMission selectAndGenerate(
            List<MissionDefinition> candidatePool,
            MissionDefinition fallbackDefinition,
            int regionX, int regionZ,
            int subX, int subZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            BiomeCategory biomeCategory,
            long seed,
            Map<MissionType, Integer> regionTypeCounts
    ) {
        return selectAndGenerate(
                candidatePool,
                fallbackDefinition,
                regionX, regionZ,
                subX, subZ,
                faction,
                baseTier,
                resistance,
                biomeCategory,
                (TerrainClassifier.SubRegionMissionProfile) null,
                68,
                seed,
                regionTypeCounts
        );
    }

    /**
     * Generates a deterministic {@link SubRegionMission} from a candidate pool of definitions,
     * incorporating physical terrain and elevation data into selection weights and objective quotas.
     */
    public static SubRegionMission selectAndGenerate(
            List<MissionDefinition> candidatePool,
            MissionDefinition fallbackDefinition,
            int regionX, int regionZ,
            int subX, int subZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            BiomeCategory biomeCategory,
            TerrainType terrain,
            int elevation,
            long seed,
            Map<MissionType, Integer> regionTypeCounts
    ) {
        TerrainClassifier.SubRegionMissionProfile profile = (terrain != null)
                ? new TerrainClassifier.SubRegionMissionProfile(terrain, null, 100)
                : null;
        return selectAndGenerate(
                candidatePool,
                fallbackDefinition,
                regionX, regionZ,
                subX, subZ,
                faction,
                baseTier,
                resistance,
                biomeCategory,
                profile,
                elevation,
                seed,
                regionTypeCounts
        );
    }

    /**
     * Generates a deterministic {@link SubRegionMission} from a candidate pool of definitions,
     * incorporating hidden subregion terrain composition (primary + secondary blend) for selection
     * weights while keeping elevation exclusively for objective quota scaling.
     */
    public static SubRegionMission selectAndGenerate(
            List<MissionDefinition> candidatePool,
            MissionDefinition fallbackDefinition,
            int regionX, int regionZ,
            int subX, int subZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            BiomeCategory biomeCategory,
            TerrainClassifier.SubRegionMissionProfile terrainProfile,
            int elevation,
            long seed,
            Map<MissionType, Integer> regionTypeCounts
    ) {
        float clampedRes = Math.clamp(resistance, 0.0f, 100.0f);

        // 1. Filter candidate definitions by BaseTier, Resistance eligibility, mutual exclusion, and Regional Quota
        List<MissionDefinition> eligible = new ArrayList<>();
        for (MissionDefinition def : candidatePool) {
            if (def.isEligible(baseTier, clampedRes) && !isMutuallyExcluded(def.type(), regionTypeCounts)) {
                int count = (regionTypeCounts != null) ? regionTypeCounts.getOrDefault(def.type(), 0) : 0;
                if (count < MAX_MISSION_TYPE_INSTANCES_PER_REGION) {
                    eligible.add(def);
                }
            }
        }

        // If quota filtering left no candidates (e.g., custom pool with fewer than 2 types),
        // gracefully fall back to base eligibility without quota cap while preserving mutual exclusion
        if (eligible.isEmpty()) {
            for (MissionDefinition def : candidatePool) {
                if (def.isEligible(baseTier, clampedRes) && !isMutuallyExcluded(def.type(), regionTypeCounts)) {
                    eligible.add(def);
                }
            }
        }

        if (eligible.isEmpty()) {
            eligible.add(fallbackDefinition);
        }

        // 2. Filter out biome-forbidden (weight <= 0.0) missions
        List<MissionDefinition> positiveCandidates = new ArrayList<>(eligible.size());
        for (MissionDefinition def : eligible) {
            double baseWeight = (terrainProfile != null)
                    ? def.calculateWeight(terrainProfile)
                    : def.calculateWeight(biomeCategory);
            if (baseWeight > 0.0) {
                positiveCandidates.add(def);
            }
        }

        // On River subregions (2 missions per tier pool), prefer unseen distinct types before allowing 2x repeats
        boolean preferUnseen = (terrainProfile != null && terrainProfile.primary() == TerrainType.RIVER && regionTypeCounts != null);
        boolean hasUnseen = false;
        if (preferUnseen) {
            for (MissionDefinition def : positiveCandidates) {
                if (regionTypeCounts.getOrDefault(def.type(), 0) == 0) {
                    hasUnseen = true;
                    break;
                }
            }
        }

        List<MissionDefinition> weightedCandidates = new ArrayList<>(positiveCandidates.size());
        double[] rawCumulativeWeights = new double[Math.max(1, positiveCandidates.size())];
        double totalWeight = 0.0;
        for (MissionDefinition def : positiveCandidates) {
            int count = (regionTypeCounts != null) ? regionTypeCounts.getOrDefault(def.type(), 0) : 0;
            if (hasUnseen && count > 0) {
                continue;
            }
            double baseWeight = (terrainProfile != null)
                    ? def.calculateWeight(terrainProfile)
                    : def.calculateWeight(biomeCategory);
            double adjustedWeight = (count == 1) ? (baseWeight * REPEAT_DAMPENING_FACTOR) : baseWeight;
            if (adjustedWeight <= 0.0) {
                continue;
            }
            totalWeight += adjustedWeight;
            rawCumulativeWeights[weightedCandidates.size()] = totalWeight;
            weightedCandidates.add(def);
        }

        if (weightedCandidates.isEmpty()) {
            weightedCandidates.add(fallbackDefinition);
            rawCumulativeWeights[0] = 1.0;
            totalWeight = 1.0;
        }

        // 3. High-entropy deterministic weighted roll
        long rollHash = mix64(seed ^ 0x5DEECE66DL);
        double roll = ((rollHash & 0x7FFFFFFFFFFFFFFFL) % 100000) / 100000.0 * totalWeight;
        MissionDefinition selected = weightedCandidates.get(0);
        for (int i = 0; i < weightedCandidates.size(); i++) {
            if (roll <= rawCumulativeWeights[i]) {
                selected = weightedCandidates.get(i);
                break;
            }
        }

        // Record selection in regional frequency map
        if (regionTypeCounts != null) {
            regionTypeCounts.merge(selected.type(), 1, Integer::sum);
        }

        // 4. Deterministically calculate target count based on terrain, elevation, and resistance scaling
        int countSpan = Math.max(0, selected.baseCountMax() - selected.baseCountMin());
        long countHash = mix64(seed ^ 0x123456789L);
        int resBonus = (int) (clampedRes * selected.resistanceCountMultiplier());
        long varHash = mix64(seed ^ 0x987654321L);
        int subVariation = (int) ((varHash & 0x7FFFFFFFFFFFFFFFL) % 3); // 0, 1, or 2

        TerrainType primaryTerrain = (terrainProfile != null) ? terrainProfile.primary() : null;
        int finalTargetCount = com.warfront.spawn.TerrainSpawnDoctrine.calculateTargetCount(
                selected.type(),
                primaryTerrain,
                elevation,
                selected.baseCountMin(),
                selected.baseCountMax(),
                resBonus,
                subVariation,
                countHash
        );

        // 5. Deterministically pick target role
        String selectedRole = "BASIC";
        if (!selected.targetRoles().isEmpty()) {
            long roleHash = mix64(seed ^ 0xABCDEF012L);
            int roleIdx = (int) ((roleHash & 0x7FFFFFFFFFFFFFFFL) % selected.targetRoles().size());
            selectedRole = selected.targetRoles().get(roleIdx);
        }

        String resolvedNameKey = selected.nameKey();
        String resolvedDescKey = selected.descriptionKey();
        if (com.warfront.mission.site.AridMissionStructures.isBadlandsMissionProfile(terrainProfile)) {
            if (selected.type() == MissionType.DESERT_ROAD_CHECKPOINT) {
                resolvedNameKey = "mission.warfront.badlands_road_checkpoint.name";
                resolvedDescKey = "mission.warfront.badlands_road_checkpoint.desc";
            } else if (selected.type() == MissionType.DESERT_WATER_WELLS) {
                resolvedNameKey = "mission.warfront.badlands_water_wells.name";
                resolvedDescKey = "mission.warfront.badlands_water_wells.desc";
            } else if (selected.type() == MissionType.ARID_BALLISTA_BATTERY) {
                resolvedNameKey = "mission.warfront.badlands_ballista_battery.name";
                resolvedDescKey = "mission.warfront.badlands_ballista_battery.desc";
            } else if (selected.type() == MissionType.ARID_EXCAVATION_SITE) {
                resolvedNameKey = "mission.warfront.badlands_excavation_site.name";
                resolvedDescKey = "mission.warfront.badlands_excavation_site.desc";
            }
        }

        return new SubRegionMission(
                selected.type(),
                selected.objectiveType(),
                faction,
                subX,
                subZ,
                finalTargetCount,
                selectedRole,
                resolvedNameKey,
                resolvedDescKey,
                baseTier,
                biomeCategory,
                seed,
                selected.type().isBaseMission()
        );
    }
}
