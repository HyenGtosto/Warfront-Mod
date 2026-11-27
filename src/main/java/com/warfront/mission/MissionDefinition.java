package com.warfront.mission;

import com.warfront.region.BaseTier;
import com.warfront.region.BiomeCategory;
import com.warfront.region.Faction;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Encapsulates a candidate mission definition template with explicit eligibility rules,
 * biome weight adjustments, and resistance-based scaling rules.
 */
public record MissionDefinition(
        String id,
        MissionType type,
        ObjectiveType objectiveType,
        Faction faction,
        Set<BaseTier> allowedBaseTypes,
        float minResistance,
        float maxResistance,
        int baseWeight,
        Map<BiomeCategory, Double> biomeWeightMultipliers,
        int baseCountMin,
        int baseCountMax,
        float resistanceCountMultiplier,
        List<String> targetRoles,
        String nameKey,
        String descriptionKey
) {
    public MissionDefinition {
        allowedBaseTypes = Set.copyOf(allowedBaseTypes);
        biomeWeightMultipliers = biomeWeightMultipliers != null ? Map.copyOf(biomeWeightMultipliers) : Collections.emptyMap();
        targetRoles = List.copyOf(targetRoles);
    }

    public MissionDefinition(
            String id,
            MissionType type,
            Faction faction,
            Set<BaseTier> allowedBaseTypes,
            float minResistance,
            float maxResistance,
            int baseWeight,
            Map<BiomeCategory, Double> biomeWeightMultipliers,
            int baseCountMin,
            int baseCountMax,
            float resistanceCountMultiplier,
            List<String> targetRoles,
            String nameKey,
            String descriptionKey
    ) {
        this(
                id,
                type,
                type != null ? type.defaultObjectiveType() : ObjectiveType.ELIMINATE_TARGETS,
                faction,
                allowedBaseTypes,
                minResistance,
                maxResistance,
                baseWeight,
                biomeWeightMultipliers,
                baseCountMin,
                baseCountMax,
                resistanceCountMultiplier,
                targetRoles,
                nameKey,
                descriptionKey
        );
    }

    /**
     * Checks if this mission definition is eligible for the specified region base type and resistance.
     *
     * @param baseTier   base structure present in the region
     * @param resistance effective region resistance value (0–100)
     * @return true if eligible for generation
     */
    public boolean isEligible(BaseTier baseTier, float resistance) {
        if (!allowedBaseTypes.contains(baseTier)) {
            return false;
        }
        return resistance >= minResistance && resistance <= maxResistance;
    }

    /**
     * Calculates the selection weight for this definition considering biome multipliers.
     *
     * @param biome the region's biome category
     * @return positive weight value
     */
    public double calculateWeight(BiomeCategory biome) {
        double multiplier = biomeWeightMultipliers.getOrDefault(biome, 1.0);
        return Math.max(0.1, baseWeight * multiplier);
    }

    /**
     * Calculates the selection weight for this definition considering terrain multiplier.
     *
     * @param terrain   the subregion's primary tactical terrain type
     * @param elevation unused for selection (kept for signature compatibility)
     * @return non-negative weight value (0.0 excludes the mission)
     */
    public double calculateWeight(com.warfront.region.terrain.TerrainType terrain, int elevation) {
        double multiplier = com.warfront.spawn.TerrainSpawnDoctrine.getMissionWeightMultiplier(type, terrain);
        return multiplier <= 0.0 ? 0.0 : baseWeight * multiplier;
    }

    /**
     * Calculates the selection weight for this definition across a mixed subregion's
     * proportional primary/secondary terrain profile.
     */
    public double calculateWeight(com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile profile) {
        double multiplier = com.warfront.spawn.TerrainSpawnDoctrine.getMissionWeightMultiplier(type, profile);
        return multiplier <= 0.0 ? 0.0 : baseWeight * multiplier;
    }
}
