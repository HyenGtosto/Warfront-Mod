package com.warfront.mission;

import com.warfront.region.BaseTier;
import com.warfront.region.BiomeCategory;
import com.warfront.region.Faction;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Faction-specific mission generator for the Undead Horde.
 *
 * Implements:
 * - 4 Easy missions (Resistance < 50%)
 * - 4 Hard missions (Resistance >= 50%)
 * - Deterministic rolls tied to world seed and reinforcement salt
 * - Mandatory base missions for Outpost, Medium Base (HQ), and Mega Base
 * - Always preserves signature base mission on the anchor subregion
 */
public final class UndeadMissionGenerator implements FactionMissionGenerator {

    private static final List<MissionDefinition> EASY_DEFINITIONS = new ArrayList<>();
    private static final List<MissionDefinition> HARD_DEFINITIONS = new ArrayList<>();

    // Base mission definitions
    private static final MissionDefinition OUTPOST_BASE_DEF;
    private static final MissionDefinition HQ_COMMANDER_DEF;
    private static final MissionDefinition HQ_INTEL_DEF;
    private static final MissionDefinition HQ_SUPPLY_DEF;

    static MissionDefinition getHQDefinition(MissionType type) {
        return switch (type) {
            case BASE_KILL_COMMANDER -> HQ_COMMANDER_DEF;
            case BASE_DESTROY_INTEL -> HQ_INTEL_DEF;
            case BASE_DESTROY_SUPPLIES -> HQ_SUPPLY_DEF;
            default -> HQ_INTEL_DEF;
        };
    }

    private static final MissionDefinition MEGA_COMMAND_DEF;
    private static final MissionDefinition MEGA_POWER_DEF;
    private static final MissionDefinition MEGA_MUNITIONS_DEF;
    private static final MissionDefinition MEGA_GATE_DEF;
    private static final MissionDefinition MEGA_AIR_DEF;
    private static final MissionDefinition MEGA_COMMS_DEF;

    private static final MissionDefinition FALLBACK_EASY_DEF;
    private static final MissionDefinition FALLBACK_HARD_DEF;

    static {
        // ==========================================
        // 4 Easy Named Missions (Progressive S-Curve)
        // ==========================================
        MissionDefinition patrolSweep = new MissionDefinition(
                "zombie_patrol_sweep",
                MissionType.FORWARD_PATROL,
                Faction.UNDEAD_HORDE,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                5, 8,
                0.05f,
                List.of("FODDER", "BASIC"),
                "mission.warfront.zombie_patrol_sweep.name",
                "mission.warfront.zombie_patrol_sweep.desc"
        );
        EASY_DEFINITIONS.add(patrolSweep);
        FALLBACK_EASY_DEF = patrolSweep;

        MissionDefinition scoutIntercept = new MissionDefinition(
                "zombie_scout_interception",
                MissionType.SUPPLY_CONVOY,
                Faction.UNDEAD_HORDE,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                4, 6,
                0.05f,
                List.of("FAST_CHASER"),
                "mission.warfront.zombie_scout_interception.name",
                "mission.warfront.zombie_scout_interception.desc"
        );
        EASY_DEFINITIONS.add(scoutIntercept);

        // ==========================================
        // 4 Hard Named Missions (Progressive S-Curve)
        // ==========================================
        MissionDefinition heavySiege = new MissionDefinition(
                "zombie_heavy_siege",
                MissionType.STRONGPOINT_ASSAULT,
                Faction.UNDEAD_HORDE,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                10, 15,
                0.08f,
                List.of("TANK", "FODDER"),
                "mission.warfront.zombie_heavy_siege.name",
                "mission.warfront.zombie_heavy_siege.desc"
        );
        HARD_DEFINITIONS.add(heavySiege);
        FALLBACK_HARD_DEF = heavySiege;

        MissionDefinition championHunt = new MissionDefinition(
                "zombie_champion_hunt",
                MissionType.OFFICER_HUNT,
                Faction.UNDEAD_HORDE,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                6, 10,
                0.06f,
                List.of("TANK", "MUTANT"),
                "mission.warfront.zombie_champion_hunt.name",
                "mission.warfront.zombie_champion_hunt.desc"
        );
        HARD_DEFINITIONS.add(championHunt);

        MissionDefinition sporeBattery = new MissionDefinition(
                "zombie_spore_battery",
                MissionType.ARTILLERY_BATTERY,
                Faction.UNDEAD_HORDE,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                10, 16,
                0.08f,
                List.of("TANK", "SPEWER", "FODDER"),
                "mission.warfront.zombie_spore_battery.name",
                "mission.warfront.zombie_spore_battery.desc"
        );
        HARD_DEFINITIONS.add(sporeBattery);

        MissionDefinition attritionStand = new MissionDefinition(
                "zombie_attrition_stand",
                MissionType.CUT_THE_SUPPLY_LINE,
                Faction.UNDEAD_HORDE,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                12, 20,
                0.10f,
                List.of("TANK", "FAST_CHASER", "FODDER"),
                "mission.warfront.zombie_attrition_stand.name",
                "mission.warfront.zombie_attrition_stand.desc"
        );
        HARD_DEFINITIONS.add(attritionStand);

        // ==========================================
        // Mandatory Base Missions
        // ==========================================
        // Outpost (1 variant)
        OUTPOST_BASE_DEF = new MissionDefinition(
                "zombie_outpost_destroy",
                MissionType.OUTPOST_DESTROY_BUILDING,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_1),
                0.0f, 100.0f,
                100,
                Map.of(),
                6, 10,
                0.05f,
                List.of("TANK", "FODDER"),
                "mission.warfront.zombie_outpost_destroy.name",
                "mission.warfront.zombie_outpost_destroy.desc"
        );

        // Medium Base / HQ (3 variants)
        HQ_COMMANDER_DEF = new MissionDefinition(
                "zombie_base_commander",
                MissionType.BASE_KILL_COMMANDER,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_2),
                0.0f, 100.0f,
                100,
                Map.of(),
                8, 12,
                0.06f,
                List.of("HIVEMIND_CONTROLLER", "TANK"),
                "mission.warfront.zombie_base_commander.name",
                "mission.warfront.zombie_base_commander.desc"
        );

        HQ_INTEL_DEF = new MissionDefinition(
                "zombie_base_intel",
                MissionType.BASE_DESTROY_INTEL,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_2),
                0.0f, 100.0f,
                100,
                Map.of(),
                6, 10,
                0.05f,
                List.of("FAST_CHASER", "SPEWER"),
                "mission.warfront.zombie_base_intel.name",
                "mission.warfront.zombie_base_intel.desc"
        );

        HQ_SUPPLY_DEF = new MissionDefinition(
                "zombie_base_supplies",
                MissionType.BASE_DESTROY_SUPPLIES,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_2),
                0.0f, 100.0f,
                100,
                Map.of(),
                6, 10,
                0.05f,
                List.of("TANK", "FODDER"),
                "mission.warfront.zombie_base_supplies.name",
                "mission.warfront.zombie_base_supplies.desc"
        );

        // Mega Base (6 variants)
        MEGA_COMMAND_DEF = new MissionDefinition(
                "zombie_mega_command",
                MissionType.COMMAND_BUNKER,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                12, 18,
                0.09f,
                List.of("PRIME_HIVEMIND", "TANK"),
                "mission.warfront.zombie_mega_command.name",
                "mission.warfront.zombie_mega_command.desc"
        );

        MEGA_POWER_DEF = new MissionDefinition(
                "zombie_mega_power",
                MissionType.BREAK_THE_WAR_ROOM,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                10, 15,
                0.07f,
                List.of("TANK", "SPEWER"),
                "mission.warfront.zombie_mega_power.name",
                "mission.warfront.zombie_mega_power.desc"
        );

        MEGA_MUNITIONS_DEF = new MissionDefinition(
                "zombie_mega_munitions",
                MissionType.MUNITIONS_DEPOT,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                10, 15,
                0.07f,
                List.of("FODDER", "SPEWER"),
                "mission.warfront.zombie_mega_munitions.name",
                "mission.warfront.zombie_mega_munitions.desc"
        );

        MEGA_GATE_DEF = new MissionDefinition(
                "zombie_mega_gate",
                MissionType.BREAK_THE_GATES,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                12, 18,
                0.08f,
                List.of("TANK", "FODDER"),
                "mission.warfront.zombie_mega_gate.name",
                "mission.warfront.zombie_mega_gate.desc"
        );

        MEGA_AIR_DEF = new MissionDefinition(
                "zombie_mega_air",
                MissionType.SILENCE_THE_GUNS,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                10, 15,
                0.07f,
                List.of("SPEWER", "FAST_CHASER"),
                "mission.warfront.zombie_mega_air.name",
                "mission.warfront.zombie_mega_air.desc"
        );

        MEGA_COMMS_DEF = new MissionDefinition(
                "zombie_mega_comms",
                MissionType.SEVER_COMMUNICATIONS,
                Faction.UNDEAD_HORDE,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                10, 15,
                0.07f,
                List.of("FAST_CHASER", "HIVEMIND_CONTROLLER"),
                "mission.warfront.zombie_mega_comms.name",
                "mission.warfront.zombie_mega_comms.desc"
        );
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
        return generateMissionsInternal(
                regionX, regionZ, faction, baseTier, resistance, stability,
                biomeCategory, seed, null, baseAnchor);
    }

    @Override
    public SubRegionMission[] generateMissionsWithTerrainElevationAndBaseSeed(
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
        return generateMissionsInternal(
                regionX, regionZ, faction, baseTier, resistance, stability,
                biomeCategory, seed, Long.valueOf(baseSeed), baseAnchor);
    }

    private SubRegionMission[] generateMissionsInternal(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            long seed,
            Long explicitBaseSeed,
            BlockPos baseAnchor
    ) {
        SubRegionMission[] missions = new SubRegionMission[4];
        float clampedRes = Math.clamp(resistance, 0.0f, 100.0f);

        // Derive authoritative deterministic region seed
        long effectiveSeed = seed != 0L ? seed : ((regionX * 31213L) ^ (regionZ * 65537L));

        // Determine occupied base subregions & anchor subregion
        int occupiedBaseMask = MissionProfile.getOccupiedBaseSubRegionsMask(regionX, regionZ, baseTier, baseAnchor);
        int anchorSubBit = MissionProfile.getAnchorSubRegionBit(regionX, regionZ, baseAnchor);

        // Track regional mission type occurrences (max 2 of any type per region)
        Map<MissionType, Integer> regionTypeCounts = new EnumMap<>(MissionType.class);

        // Permanent unsalted base seed: derived from raw worldSeed when supplied, immune to partial victory rerolls
        long baseSeed = (explicitBaseSeed != null)
                ? explicitBaseSeed
                : MissionProfile.calculateBaseSeed(effectiveSeed, regionX, regionZ, baseAnchor);

        MissionProfile.HQWingContract hqContract = null;
        if (baseTier == BaseTier.BASE_TIER_2 && Integer.bitCount(occupiedBaseMask) == 2) {
            hqContract = MissionProfile.getHQWingContractFromBaseSeed(baseSeed, regionX, regionZ, baseAnchor);
        }

        // Prepare Mega Base 3 secondary variants (if Mega Base)
        List<MissionDefinition> megaSecondaryDefs = null;
        if (baseTier == BaseTier.BASE_TIER_3) {
            List<MissionDefinition> candidates = new ArrayList<>(List.of(
                    MEGA_POWER_DEF, MEGA_MUNITIONS_DEF, MEGA_GATE_DEF, MEGA_AIR_DEF, MEGA_COMMS_DEF
            ));
            Random rng = new Random(WeightedMissionSelector.mix64(baseSeed ^ 0xCAFEBABE1234L));
            Collections.shuffle(candidates, rng);
            megaSecondaryDefs = candidates.subList(0, 3);
        }
        int megaSecondaryIdx = 0;

        // Pass 1: Resolve and assign mandatory base missions for occupied subregions using unsalted baseSeed
        for (int i = 0; i < 4; i++) {
            int subX = i % 2;
            int subZ = i / 2;
            int bit = subZ * 2 + subX;

            boolean isOccupiedByBase = (occupiedBaseMask & (1 << bit)) != 0;
            if (!isOccupiedByBase) {
                continue;
            }

            long subSeed = baseSeed ^ (subX * 104729L) ^ (subZ * 224737L)
                    ^ faction.id() ^ ((long) baseTier.id() << 32);

            MissionDefinition baseDef;
            if (baseTier == BaseTier.BASE_TIER_2) {
                baseDef = (hqContract != null)
                        ? hqContract.getDefinitionForBit(faction, bit)
                        : HQ_INTEL_DEF;
                if (baseDef == null) {
                    baseDef = HQ_INTEL_DEF;
                }
            } else if (bit == anchorSubBit) {
                baseDef = switch (baseTier) {
                    case BASE_TIER_1 -> OUTPOST_BASE_DEF;
                    case BASE_TIER_3 -> MEGA_COMMAND_DEF;
                    default -> FALLBACK_HARD_DEF;
                };
            } else if (baseTier == BaseTier.BASE_TIER_3) {
                baseDef = (megaSecondaryDefs != null && megaSecondaryIdx < megaSecondaryDefs.size())
                        ? megaSecondaryDefs.get(megaSecondaryIdx++)
                        : MEGA_POWER_DEF;
            } else {
                baseDef = OUTPOST_BASE_DEF;
            }

            missions[i] = WeightedMissionSelector.selectAndGenerate(
                    List.of(baseDef),
                    baseDef,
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

        // Pass 2: Resolve and assign regular missions for unoccupied subregions via progressive S-curve
        for (int i = 0; i < 4; i++) {
            if (missions[i] != null) {
                continue;
            }

            int subX = i % 2;
            int subZ = i / 2;

            long subSeed = effectiveSeed ^ (subX * 104729L) ^ (subZ * 224737L)
                    ^ faction.id() ^ ((long) baseTier.id() << 32);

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
