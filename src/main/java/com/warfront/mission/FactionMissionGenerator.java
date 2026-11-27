package com.warfront.mission;

import com.warfront.region.BaseTier;
import com.warfront.region.BiomeCategory;
import com.warfront.region.Faction;
import net.minecraft.core.BlockPos;

/**
 * Interface for faction-specific mission generation algorithms.
 *
 * Each faction (e.g. Zombie Horde, Pillager Conquerors) provides its own
 * generator implementation with distinct rules for objective difficulty,
 * enemy role composition, base type eligibility, and biome affinities.
 */
public interface FactionMissionGenerator {

    /**
     * Legacy entry point: Generates 4 deterministic subregion missions.
     */
    SubRegionMission[] generateMissions(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability
    );

    /**
     * Generates 4 deterministic subregion missions including biome categorization.
     */
    default SubRegionMission[] generateMissionsWithBiome(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory
    ) {
        return generateMissions(regionX, regionZ, faction, baseTier, resistance, stability);
    }

    /**
     * Primary modern entry point: Generates 4 deterministic subregion missions
     * incorporating world seed/salt and base anchor coordinates for mandatory base missions.
     *
     * @param regionX       region X coordinate
     * @param regionZ       region Z coordinate
     * @param faction       owning faction
     * @param baseTier      base structure present in the region
     * @param resistance    effective Resistance value (0-100)
     * @param stability     effective Stability value (0-100)
     * @param biomeCategory biome category
     * @param seed          authoritative deterministic seed (worldSeed ^ salt)
     * @param baseAnchor    authoritative base anchor block coordinate (if any)
     * @return array of 4 {@link SubRegionMission} assignments, indexed by {@code subZ * 2 + subX}
     */
    default SubRegionMission[] generateMissionsWithSeedAndBase(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            long seed,
            BlockPos baseAnchor
    ) {
        return generateMissionsWithBiome(regionX, regionZ, faction, baseTier, resistance, stability, biomeCategory);
    }

    /**
     * Primary modern entry point with defense flag: Generates 4 deterministic subregion missions
     * incorporating world seed/salt, base anchor, and defense state.
     */
    default SubRegionMission[] generateMissionsWithSeedAndBase(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            long seed,
            BlockPos baseAnchor,
            boolean isDefense
    ) {
        return generateMissionsWithSeedAndBase(regionX, regionZ, faction, baseTier, resistance, stability, biomeCategory, seed, baseAnchor);
    }

    /**
     * Comprehensive entry point with terrain and elevation: Generates 4 deterministic subregion missions
     * incorporating physical terrain types, elevations, seed, base anchor, and defense state.
     */
    default SubRegionMission[] generateMissionsWithTerrainAndElevation(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            com.warfront.region.terrain.TerrainType[] subTerrains,
            int[] subElevations,
            long seed,
            BlockPos baseAnchor,
            boolean isDefense
    ) {
        return generateMissionsWithSeedAndBase(regionX, regionZ, faction, baseTier, resistance, stability, biomeCategory, seed, baseAnchor, isDefense);
    }

    /**
     * Authoritative entry point separating the salted/regional {@code seed} (for regular Pass 2 missions)
     * from the unsalted {@code baseSeed} derived from raw {@code worldSeed} (for Pass 1 base subregions,
     * HQ wing contracts, and Mega Base variant assignments).
     */
    default SubRegionMission[] generateMissionsWithTerrainElevationAndBaseSeed(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            com.warfront.region.terrain.TerrainType[] subTerrains,
            int[] subElevations,
            long seed,
            long baseSeed,
            BlockPos baseAnchor,
            boolean isDefense
    ) {
        return generateMissionsWithTerrainAndElevation(
                regionX, regionZ, faction, baseTier, resistance, stability,
                biomeCategory, subTerrains, subElevations, seed, baseAnchor, isDefense);
    }

    default SubRegionMission[] generateMissionsWithProfilesAndElevation(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile[] subProfiles,
            int[] subElevations,
            long seed,
            BlockPos baseAnchor,
            boolean isDefense
    ) {
        com.warfront.region.terrain.TerrainType[] subTerrains = null;
        if (subProfiles != null) {
            subTerrains = new com.warfront.region.terrain.TerrainType[subProfiles.length];
            for (int i = 0; i < subProfiles.length; i++) {
                subTerrains[i] = subProfiles[i] != null ? subProfiles[i].primary() : null;
            }
        }
        return generateMissionsWithTerrainAndElevation(
                regionX, regionZ, faction, baseTier, resistance, stability,
                biomeCategory, subTerrains, subElevations, seed, baseAnchor, isDefense);
    }

    default SubRegionMission[] generateMissionsWithProfilesElevationAndBaseSeed(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile[] subProfiles,
            int[] subElevations,
            long seed,
            long baseSeed,
            BlockPos baseAnchor,
            boolean isDefense
    ) {
        com.warfront.region.terrain.TerrainType[] subTerrains = null;
        if (subProfiles != null) {
            subTerrains = new com.warfront.region.terrain.TerrainType[subProfiles.length];
            for (int i = 0; i < subProfiles.length; i++) {
                subTerrains[i] = subProfiles[i] != null ? subProfiles[i].primary() : null;
            }
        }
        return generateMissionsWithTerrainElevationAndBaseSeed(
                regionX, regionZ, faction, baseTier, resistance, stability,
                biomeCategory, subTerrains, subElevations, seed, baseSeed, baseAnchor, isDefense);
    }
}
