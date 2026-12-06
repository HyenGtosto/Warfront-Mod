package com.warfront.mission;

import com.warfront.region.BaseTier;
import com.warfront.region.BiomeCategory;
import com.warfront.region.Faction;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/**
 * Fallback mission generator for unassigned or neutral factions.
 */
public final class DefaultMissionGenerator implements FactionMissionGenerator {

    private static final List<MissionDefinition> EASY_DEFINITIONS = new ArrayList<>();
    private static final List<MissionDefinition> HARD_DEFINITIONS = new ArrayList<>();
    private static final MissionDefinition FALLBACK_EASY_DEF;
    private static final MissionDefinition FALLBACK_HARD_DEF;

    static {
        MissionDefinition eliminateHostilesEasy = new MissionDefinition(
                "default_eliminate_hostiles_easy",
                MissionType.ELIMINATE_HOSTILES_EASY,
                ObjectiveType.ELIMINATE_TARGETS,
                Faction.UNCLAIMED,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                25, 25,
                0.0f,
                List.of("BASIC"),
                "mission.warfront.eliminate_hostiles.name",
                "mission.warfront.eliminate_hostiles.desc"
        );
        EASY_DEFINITIONS.add(eliminateHostilesEasy);
        FALLBACK_EASY_DEF = eliminateHostilesEasy;

        HARD_DEFINITIONS.add(new MissionDefinition(
                "default_eliminate_hostiles_hard",
                MissionType.ELIMINATE_HOSTILES_HARD,
                ObjectiveType.ELIMINATE_TARGETS,
                Faction.UNCLAIMED,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                50, 50,
                0.0f,
                List.of("BASIC"),
                "mission.warfront.eliminate_hostiles.name",
                "mission.warfront.eliminate_hostiles.desc"
        ));

        MissionDefinition strongpoint = new MissionDefinition(
                "default_strongpoint",
                MissionType.STRONGPOINT_ASSAULT,
                ObjectiveType.MULTI_OBJECTIVE,
                Faction.UNCLAIMED,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                11, 11,
                0.0f,
                List.of("BASIC"),
                "mission.warfront.default_strongpoint.name",
                "mission.warfront.default_strongpoint.desc"
        );
        HARD_DEFINITIONS.add(strongpoint);
        FALLBACK_HARD_DEF = strongpoint;

        HARD_DEFINITIONS.add(new MissionDefinition(
                "default_officer",
                MissionType.OFFICER_HUNT,
                ObjectiveType.ELIMINATE_LEADER,
                Faction.UNCLAIMED,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                1, 2,
                0.04f,
                List.of("COMMANDER"),
                "mission.warfront.default_officer.name",
                "mission.warfront.default_officer.desc"
        ));

        HARD_DEFINITIONS.add(new MissionDefinition(
                "default_artillery",
                MissionType.ARTILLERY_BATTERY,
                ObjectiveType.DESTROY_OBJECTIVES,
                Faction.UNCLAIMED,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                2, 2,
                0.03f,
                List.of("BASIC"),
                "mission.warfront.default_artillery.name",
                "mission.warfront.default_artillery.desc"
        ));

        HARD_DEFINITIONS.add(new MissionDefinition(
                "default_war_horn",
                MissionType.WARHORN_TOWER,
                ObjectiveType.MULTI_PHASE,
                Faction.UNCLAIMED,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                4, 4,
                0.03f,
                List.of("BASIC"),
                "mission.warfront.default_war_horn.name",
                "mission.warfront.default_war_horn.desc"
        ));
    }

    @Override
    public SubRegionMission[] generateMissions(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability
    ) {
        return generateMissionsWithSeedAndBase(regionX, regionZ, faction, baseTier, resistance, stability, BiomeCategory.STANDARD, 0L, null);
    }

    @Override
    public SubRegionMission[] generateMissionsWithBiome(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory
    ) {
        return generateMissionsWithSeedAndBase(regionX, regionZ, faction, baseTier, resistance, stability, biomeCategory, 0L, null);
    }

    @Override
    public SubRegionMission[] generateMissionsWithSeedAndBase(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            long seed,
            BlockPos baseAnchor
    ) {
        SubRegionMission[] missions = new SubRegionMission[4];
        long effectiveSeed = seed != 0L ? seed : ((regionX * 31213L) ^ (regionZ * 65537L));
        float clampedRes = Math.clamp(resistance, 0.0f, 100.0f);
        Map<MissionType, Integer> regionTypeCounts = new EnumMap<>(MissionType.class);

        // Pass 2: Resolve and assign regular missions for unoccupied subregions via progressive S-curve
        for (int i = 0; i < 4; i++) {
            int subX = i % 2;
            int subZ = i / 2;
            long subSeed = effectiveSeed ^ (subX * 104729L) ^ (subZ * 224737L);

            boolean isHardTier = WeightedMissionSelector.rollHardTier(clampedRes, subSeed);
            List<MissionDefinition> candidatePool = isHardTier ? HARD_DEFINITIONS : EASY_DEFINITIONS;
            MissionDefinition fallbackDef = isHardTier ? FALLBACK_HARD_DEF : FALLBACK_EASY_DEF;

            missions[i] = WeightedMissionSelector.selectAndGenerate(
                    candidatePool,
                    fallbackDef,
                    regionX, regionZ,
                    subX, subZ,
                    faction,
                    baseTier,
                    clampedRes,
                    biomeCategory,
                    subSeed,
                    regionTypeCounts
            );
        }
        return missions;
    }
}
