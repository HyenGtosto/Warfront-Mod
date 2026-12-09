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
 * Faction-specific mission generator for Pillager Conquerors.
 *
 * Implements:
 * - 4 Easy missions (Resistance < 50%)
 * - 4 Hard missions (Resistance >= 50%)
 * - Mandatory base missions for Outpost (1 variant), Headquarters (3 variants), and Mega Base (6 variants)
 * - 4 Defense missions
 * - Deterministic rolls tied to world seed and reinforcement salt
 * - Preserves the signature base mission on the anchor subregion
 */
public final class PillagerMissionGenerator implements FactionMissionGenerator {

    private static final List<MissionDefinition> EASY_DEFINITIONS = new ArrayList<>();
    private static final List<MissionDefinition> HARD_DEFINITIONS = new ArrayList<>();
    private static final List<MissionDefinition> DEFENSE_DEFINITIONS = new ArrayList<>();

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
    private static final MissionDefinition MEGA_WAR_ROOM_DEF;
    private static final MissionDefinition MEGA_MUNITIONS_DEF;
    private static final MissionDefinition MEGA_GATES_DEF;
    private static final MissionDefinition MEGA_GUNS_DEF;
    private static final MissionDefinition MEGA_COMMS_DEF;

    private static final MissionDefinition FALLBACK_EASY_DEF;
    private static final MissionDefinition FALLBACK_HARD_DEF;
    private static final MissionDefinition DEFEAT_INVADING_FORCES_DEF;
    private static final MissionDefinition HOLD_THE_CHOKEPOINT_DEF;

    static {
        // ==========================================
        // Universal Easy Mission
        // ==========================================
        MissionDefinition eliminateHostilesEasy = new MissionDefinition(
                "pillager_eliminate_hostiles_easy",
                MissionType.ELIMINATE_HOSTILES_EASY,
                ObjectiveType.ELIMINATE_TARGETS,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                25, 25,
                0.0f,
                List.of("WARRIOR", "MARKSMAN"),
                "mission.warfront.eliminate_hostiles.name",
                "mission.warfront.eliminate_hostiles.desc"
        );
        EASY_DEFINITIONS.add(eliminateHostilesEasy);
        FALLBACK_EASY_DEF = eliminateHostilesEasy;

        // Biome-Specific Easy Missions
        EASY_DEFINITIONS.add(new MissionDefinition("pillager_mountain_lookout_post", MissionType.MOUNTAIN_LOOKOUT_POST, ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 5, 5, 0.0f, List.of("SCOUT", "MARKSMAN", "WARRIOR"),
                "mission.warfront.mountain_lookout_post.name", "mission.warfront.mountain_lookout_post.desc"));
        EASY_DEFINITIONS.add(new MissionDefinition("pillager_mountain_ridge_camp", MissionType.MOUNTAIN_RIDGE_CAMP, ObjectiveType.ELIMINATE_TARGETS,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 16, 16, 0.0f, List.of("WARRIOR", "MARKSMAN", "SCOUT"),
                "mission.warfront.mountain_ridge_camp.name", "mission.warfront.mountain_ridge_camp.desc"));

        EASY_DEFINITIONS.add(new MissionDefinition("pillager_forest_logging_depot", MissionType.FOREST_LOGGING_DEPOT, ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 3, 3, 0.03f, List.of("WARRIOR"),
                "mission.warfront.forest_logging_depot.name", "mission.warfront.forest_logging_depot.desc"));
        EASY_DEFINITIONS.add(new MissionDefinition("pillager_forest_hunting_stash", MissionType.FOREST_HUNTING_STASH, ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 2, 2, 0.02f, List.of("MARKSMAN", "WARRIOR"),
                "mission.warfront.forest_hunting_stash.name", "mission.warfront.forest_hunting_stash.desc"));

        EASY_DEFINITIONS.add(new MissionDefinition("pillager_wetland_scout_ambush", MissionType.WETLAND_SCOUT_AMBUSH, ObjectiveType.ELIMINATE_TARGETS,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 3, 3, 0.03f, List.of("SCOUT"),
                "mission.warfront.wetland_scout_ambush.name", "mission.warfront.wetland_scout_ambush.desc"));
        EASY_DEFINITIONS.add(new MissionDefinition("pillager_wetland_supply_cache", MissionType.WETLAND_SUPPLY_CACHE, ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 3, 3, 0.03f, List.of("WARRIOR", "MARKSMAN"),
                "mission.warfront.wetland_supply_cache.name", "mission.warfront.wetland_supply_cache.desc"));

        EASY_DEFINITIONS.add(new MissionDefinition("pillager_desert_road_checkpoint", MissionType.DESERT_ROAD_CHECKPOINT, ObjectiveType.MULTI_PHASE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 9, 9, 0.0f, List.of("WARRIOR", "MARKSMAN"),
                "mission.warfront.desert_road_checkpoint.name", "mission.warfront.desert_road_checkpoint.desc"));
        EASY_DEFINITIONS.add(new MissionDefinition("pillager_desert_water_wells", MissionType.DESERT_WATER_WELLS, ObjectiveType.DESTROY_STRUCTURE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 50, 50, 0.0f, List.of("WARRIOR", "MARKSMAN", "SCOUT"),
                "mission.warfront.desert_water_wells.name", "mission.warfront.desert_water_wells.desc"));

        EASY_DEFINITIONS.add(new MissionDefinition("pillager_plains_scout_paddock", MissionType.PLAINS_SCOUT_PADDOCK, ObjectiveType.DESTROY_STRUCTURE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 50, 50, 0.0f, List.of("SCOUT", "WARRIOR", "ALCHEMIST"),
                "mission.warfront.plains_scout_paddock.name", "mission.warfront.plains_scout_paddock.desc"));
        MissionDefinition supplyConvoy = new MissionDefinition(
                "pillager_supply_convoy",
                MissionType.SUPPLY_CONVOY,
                ObjectiveType.INTERCEPT,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                2, 2,
                0.04f,
                List.of("WARRIOR", "MARKSMAN"),
                "mission.warfront.supply_convoy.name",
                "mission.warfront.supply_convoy.desc"
        );
        EASY_DEFINITIONS.add(supplyConvoy);

        EASY_DEFINITIONS.add(new MissionDefinition("pillager_tundra_supply_cache", MissionType.TUNDRA_SUPPLY_CACHE, ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 3, 3, 0.03f, List.of("WARRIOR", "MARKSMAN"),
                "mission.warfront.tundra_supply_cache.name", "mission.warfront.tundra_supply_cache.desc"));
        EASY_DEFINITIONS.add(new MissionDefinition("pillager_tundra_sniper_hunt", MissionType.TUNDRA_SNIPER_HUNT, ObjectiveType.ELIMINATE_TARGETS,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 4, 4, 0.0f, List.of("RIFLEMAN"),
                "mission.warfront.tundra_sniper_hunt.name", "mission.warfront.tundra_sniper_hunt.desc"));

        // Riverlands Easy Missions
        EASY_DEFINITIONS.add(new MissionDefinition("pillager_river_fishing_vessel", MissionType.RIVER_FISHING_VESSEL, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 6, 6, 0.0f, List.of("WARRIOR", "MARKSMAN"),
                "mission.warfront.river_fishing_vessel.name", "mission.warfront.river_fishing_vessel.desc"));
        EASY_DEFINITIONS.add(new MissionDefinition("pillager_river_cargo_barge", MissionType.RIVER_CARGO_BARGE, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 9, 9, 0.0f, List.of("WARRIOR", "MARKSMAN"),
                "mission.warfront.river_cargo_barge.name", "mission.warfront.river_cargo_barge.desc"));

        // ==========================================
        // Universal Hard Missions (Progressive S-Curve)
        // ==========================================
        MissionDefinition eliminateHostilesHard = new MissionDefinition(
                "pillager_eliminate_hostiles_hard",
                MissionType.ELIMINATE_HOSTILES_HARD,
                ObjectiveType.ELIMINATE_TARGETS,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                50, 50,
                0.0f,
                List.of("WARRIOR", "MARKSMAN", "ARMORED_ELITE"),
                "mission.warfront.eliminate_hostiles.name",
                "mission.warfront.eliminate_hostiles.desc"
        );
        HARD_DEFINITIONS.add(eliminateHostilesHard);

        MissionDefinition strongpointAssault = new MissionDefinition(
                "pillager_strongpoint_assault",
                MissionType.STRONGPOINT_ASSAULT,
                ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                11, 11,
                0.0f,
                List.of("WARRIOR", "ARMORED_ELITE", "RAPIDBOW"),
                "mission.warfront.strongpoint_assault.name",
                "mission.warfront.strongpoint_assault.desc"
        );
        HARD_DEFINITIONS.add(strongpointAssault);
        FALLBACK_HARD_DEF = strongpointAssault;

        MissionDefinition officerHunt = new MissionDefinition(
                "pillager_officer_hunt",
                MissionType.OFFICER_HUNT,
                ObjectiveType.ELIMINATE_LEADER,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                1, 2,
                0.02f,
                List.of("COMMANDER", "ARMORED_ELITE"),
                "mission.warfront.officer_hunt.name",
                "mission.warfront.officer_hunt.desc"
        );
        HARD_DEFINITIONS.add(officerHunt);

        MissionDefinition artilleryBattery = new MissionDefinition(
                "pillager_artillery_battery",
                MissionType.ARTILLERY_BATTERY,
                ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                2, 2,
                0.02f,
                List.of("MARKSMAN", "ARMORED_ELITE"),
                "mission.warfront.artillery_battery.name",
                "mission.warfront.artillery_battery.desc"
        );
        HARD_DEFINITIONS.add(artilleryBattery);

        MissionDefinition warhornTower = new MissionDefinition(
                "pillager_warhorn_tower",
                MissionType.WARHORN_TOWER,
                ObjectiveType.MULTI_PHASE,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                4, 4,
                0.02f,
                List.of("RAPIDBOW", "IRONCLAD", "MARKSMAN", "ARMORED_ELITE"),
                "mission.warfront.warhorn_tower.name",
                "mission.warfront.warhorn_tower.desc"
        );
        HARD_DEFINITIONS.add(warhornTower);

        // Biome-Specific Hard Missions
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_mountain_beacon_bastion", MissionType.MOUNTAIN_BEACON_BASTION, ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 8, 8, 0.02f, List.of("COMMANDER", "IRONCLAD", "RAPIDBOW"),
                "mission.warfront.mountain_beacon_bastion.name", "mission.warfront.mountain_beacon_bastion.desc"));
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_mountain_ridge_battery", MissionType.MOUNTAIN_RIDGE_BATTERY, ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 3, 3, 0.02f, List.of("CANNONEER", "RAPIDBOW", "IRONCLAD"),
                "mission.warfront.mountain_ridge_battery.name", "mission.warfront.mountain_ridge_battery.desc"));

        HARD_DEFINITIONS.add(new MissionDefinition("pillager_forest_canopy_blinds", MissionType.FOREST_CANOPY_BLINDS, ObjectiveType.ELIMINATE_TARGETS,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 1, 1, 0.02f, List.of("ARMORED_ELITE", "MARKSMAN"),
                "mission.warfront.forest_canopy_blinds.name", "mission.warfront.forest_canopy_blinds.desc"));
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_forest_underground_bunker", MissionType.FOREST_UNDERGROUND_BUNKER, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 1, 1, 0.02f, List.of("COMMANDER", "ARMORED_ELITE", "RAPIDBOW", "IRONCLAD"),
                "mission.warfront.forest_underground_bunker.name", "mission.warfront.forest_underground_bunker.desc"));

        HARD_DEFINITIONS.add(new MissionDefinition("pillager_stilt_redoubt", MissionType.STILT_REDOUBT, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 10, 10, 0.02f, List.of("ARMORED_ELITE", "RAPIDBOW", "CANNONEER", "WARRIOR"),
                "mission.warfront.stilt_redoubt.name", "mission.warfront.stilt_redoubt.desc"));
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_wetland_alchemical_compound", MissionType.WETLAND_ALCHEMICAL_COMPOUND, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 2, 2, 0.02f, List.of("ALCHEMIST", "IRONCLAD", "WARRIOR", "MARKSMAN"),
                "mission.warfront.wetland_alchemical_compound.name", "mission.warfront.wetland_alchemical_compound.desc"));

        HARD_DEFINITIONS.add(new MissionDefinition("pillager_arid_ballista_battery", MissionType.ARID_BALLISTA_BATTERY, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 17, 17, 0.02f,
                List.of("ARMORED_ELITE", "COMMANDER", "CANNONEER", "MARKSMAN", "WARRIOR"),
                "mission.warfront.desert_ballista_battery.name", "mission.warfront.desert_ballista_battery.desc"));
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_arid_excavation_site", MissionType.ARID_EXCAVATION_SITE, ObjectiveType.MULTI_PHASE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 19, 19, 0.02f,
                List.of("COMMANDER", "ARMORED_ELITE", "CANNONEER", "RAPIDBOW", "MARKSMAN", "WARRIOR"),
                "mission.warfront.desert_excavation_site.name", "mission.warfront.desert_excavation_site.desc"));

        HARD_DEFINITIONS.add(new MissionDefinition("pillager_plains_trench_redoubt", MissionType.PLAINS_TRENCH_REDOUBT, ObjectiveType.MULTI_PHASE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 17, 17, 0.02f,
                List.of("COMMANDER", "ARMORED_ELITE", "CANNONEER", "RAPIDBOW", "MARKSMAN"),
                "mission.warfront.plains_trench_redoubt.name", "mission.warfront.plains_trench_redoubt.desc"));
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_plains_ballista_line", MissionType.PLAINS_BALLISTA_LINE, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 12, 12, 0.02f,
                List.of("IRONCLAD", "CANNONEER", "RAPIDBOW", "WARRIOR"),
                "mission.warfront.plains_ballista_line.name", "mission.warfront.plains_ballista_line.desc"));

        HARD_DEFINITIONS.add(new MissionDefinition("pillager_tundra_heating_furnace", MissionType.TUNDRA_HEATING_FURNACE, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 12, 12, 0.02f,
                List.of("COMMANDER", "IRONCLAD", "CANNONEER", "RAPIDBOW", "WARRIOR", "MARKSMAN"),
                "mission.warfront.tundra_heating_furnace.name", "mission.warfront.tundra_heating_furnace.desc"));
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_tundra_snow_minefield", MissionType.TUNDRA_SNOW_MINEFIELD, ObjectiveType.ELIMINATE_TARGETS,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 11, 11, 0.02f,
                List.of("COMMANDER", "ARMORED_ELITE", "CANNONEER", "MARKSMAN", "WARRIOR"),
                "mission.warfront.tundra_snow_minefield.name", "mission.warfront.tundra_snow_minefield.desc"));

        // Riverlands Hard Missions
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_river_prison_barge", MissionType.RIVER_PRISON_BARGE, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 15, 15, 0.02f,
                List.of("COMMANDER", "ARMORED_ELITE", "CANNONEER", "MARKSMAN", "WARRIOR"),
                "mission.warfront.river_prison_barge.name", "mission.warfront.river_prison_barge.desc"));
        HARD_DEFINITIONS.add(new MissionDefinition("pillager_river_shipyard", MissionType.RIVER_SHIPYARD, ObjectiveType.MULTI_OBJECTIVE,
                Faction.PILLAGER_CONQUERORS, EnumSet.allOf(BaseTier.class), 0.0f, 100.0f, 100, Map.of(), 13, 13, 0.02f,
                List.of("COMMANDER", "ARMORED_ELITE", "CANNONEER", "MARKSMAN", "WARRIOR"),
                "mission.warfront.river_shipyard.name", "mission.warfront.river_shipyard.desc"));

        // ==========================================
        // Mandatory Base Missions
        // ==========================================
        // Outpost (1 variant)
        OUTPOST_BASE_DEF = new MissionDefinition(
                "pillager_outpost_destroy",
                MissionType.OUTPOST_DESTROY_BUILDING,
                ObjectiveType.DESTROY_STRUCTURE,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_1),
                0.0f, 100.0f,
                100,
                Map.of(),
                6, 8,
                0.05f,
                List.of("WARRIOR", "MARKSMAN", "COMMANDER"),
                "mission.warfront.outpost_destroy.name",
                "mission.warfront.outpost_destroy.desc"
        );

        // Medium Base / HQ (3 variants)
        HQ_COMMANDER_DEF = new MissionDefinition(
                "pillager_base_commander",
                MissionType.BASE_KILL_COMMANDER,
                ObjectiveType.ELIMINATE_LEADER,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_2),
                0.0f, 100.0f,
                100,
                Map.of(),
                1, 2,
                0.04f,
                List.of("COMMANDER", "ARMORED_ELITE"),
                "mission.warfront.base_commander.name",
                "mission.warfront.base_commander.desc"
        );

        HQ_INTEL_DEF = new MissionDefinition(
                "pillager_base_command_center",
                MissionType.BASE_DESTROY_INTEL,
                ObjectiveType.DESTROY_STRUCTURE,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_2),
                0.0f, 100.0f,
                100,
                Map.of(),
                1, 2,
                0.04f,
                List.of("SCOUT", "MARKSMAN", "WARRIOR"),
                "mission.warfront.base_command_center.name",
                "mission.warfront.base_command_center.desc"
        );

        HQ_SUPPLY_DEF = new MissionDefinition(
                "pillager_base_storage",
                MissionType.BASE_DESTROY_SUPPLIES,
                ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_2),
                0.0f, 100.0f,
                100,
                Map.of(),
                3, 4,
                0.04f,
                List.of("WARRIOR", "ARMORED_ELITE"),
                "mission.warfront.base_storage.name",
                "mission.warfront.base_storage.desc"
        );

        // Mega Base (6 variants)
        MEGA_COMMAND_DEF = new MissionDefinition(
                "pillager_command_bunker",
                MissionType.COMMAND_BUNKER,
                ObjectiveType.ELIMINATE_LEADER,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                1, 2,
                0.05f,
                List.of("COMMANDER", "ARMORED_ELITE"),
                "mission.warfront.command_bunker.name",
                "mission.warfront.command_bunker.desc"
        );

        MEGA_WAR_ROOM_DEF = new MissionDefinition(
                "pillager_break_the_war_room",
                MissionType.BREAK_THE_WAR_ROOM,
                ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                4, 4,
                0.05f,
                List.of("WARRIOR", "ARMORED_ELITE"),
                "mission.warfront.break_the_war_room.name",
                "mission.warfront.break_the_war_room.desc"
        );

        MEGA_MUNITIONS_DEF = new MissionDefinition(
                "pillager_munitions_depot",
                MissionType.MUNITIONS_DEPOT,
                ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                4, 4,
                0.05f,
                List.of("WARRIOR", "MARKSMAN"),
                "mission.warfront.munitions_depot.name",
                "mission.warfront.munitions_depot.desc"
        );

        MEGA_GATES_DEF = new MissionDefinition(
                "pillager_break_the_gates",
                MissionType.BREAK_THE_GATES,
                ObjectiveType.BREACH,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                2, 4,
                0.05f,
                List.of("ARMORED_ELITE", "WARRIOR"),
                "mission.warfront.break_the_gates.name",
                "mission.warfront.break_the_gates.desc"
        );

        MEGA_GUNS_DEF = new MissionDefinition(
                "pillager_silence_the_guns",
                MissionType.SILENCE_THE_GUNS,
                ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                3, 3,
                0.05f,
                List.of("MARKSMAN", "ARMORED_ELITE"),
                "mission.warfront.silence_the_guns.name",
                "mission.warfront.silence_the_guns.desc"
        );

        MEGA_COMMS_DEF = new MissionDefinition(
                "pillager_sever_communications",
                MissionType.SEVER_COMMUNICATIONS,
                ObjectiveType.DESTROY_OBJECTIVES,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.of(BaseTier.BASE_TIER_3),
                0.0f, 100.0f,
                100,
                Map.of(),
                3, 3,
                0.05f,
                List.of("SCOUT", "COMMANDER"),
                "mission.warfront.sever_communications.name",
                "mission.warfront.sever_communications.desc"
        );

        // ==========================================
        // 2 Defense Missions (Co-Fallbacks)
        // ==========================================
        MissionDefinition defeatInvadingForces = new MissionDefinition(
                "pillager_defeat_invading_forces",
                MissionType.DEFEAT_INVADING_FORCES,
                ObjectiveType.ELIMINATE_TARGETS,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                50, 50,
                0.0f,
                List.of("WARRIOR", "MARKSMAN", "ARMORED_ELITE"),
                "mission.warfront.defeat_invading_forces.name",
                "mission.warfront.defeat_invading_forces.desc"
        );
        DEFENSE_DEFINITIONS.add(defeatInvadingForces);
        DEFEAT_INVADING_FORCES_DEF = defeatInvadingForces;

        MissionDefinition holdTheChokepoint = new MissionDefinition(
                "pillager_hold_the_chokepoint",
                MissionType.HOLD_THE_CHOKEPOINT,
                ObjectiveType.SURVIVE_ASSAULT,
                Faction.PILLAGER_CONQUERORS,
                EnumSet.allOf(BaseTier.class),
                0.0f, 100.0f,
                100,
                Map.of(),
                100, 100,
                0.0f,
                List.of("WARRIOR", "ARMORED_ELITE", "COMMANDER"),
                "mission.warfront.hold_the_chokepoint.name",
                "mission.warfront.hold_the_chokepoint.desc"
        );
        DEFENSE_DEFINITIONS.add(holdTheChokepoint);
        HOLD_THE_CHOKEPOINT_DEF = holdTheChokepoint;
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
        return generateMissionsWithSeedAndBase(regionX, regionZ, faction, baseTier, resistance, stability, biomeCategory, seed, baseAnchor, false);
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
            BlockPos baseAnchor,
            boolean isDefense
    ) {
        return generateMissionsWithTerrainAndElevation(
                regionX, regionZ, faction, baseTier, resistance, stability, biomeCategory, null, null, seed, baseAnchor, isDefense);
    }

    @Override
    public SubRegionMission[] generateMissionsWithTerrainAndElevation(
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
        return generateMissionsInternal(
                regionX, regionZ, faction, baseTier, resistance, stability,
                biomeCategory, subTerrains, null, subElevations, seed, null, baseAnchor, isDefense);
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
                biomeCategory, subTerrains, null, subElevations, seed, Long.valueOf(baseSeed), baseAnchor, isDefense);
    }

    @Override
    public SubRegionMission[] generateMissionsWithProfilesAndElevation(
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
        return generateMissionsInternal(
                regionX, regionZ, faction, baseTier, resistance, stability,
                biomeCategory, null, subProfiles, subElevations, seed, null, baseAnchor, isDefense);
    }

    @Override
    public SubRegionMission[] generateMissionsWithProfilesElevationAndBaseSeed(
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
        return generateMissionsInternal(
                regionX, regionZ, faction, baseTier, resistance, stability,
                biomeCategory, null, subProfiles, subElevations, seed, Long.valueOf(baseSeed), baseAnchor, isDefense);
    }

    private SubRegionMission[] generateMissionsInternal(
            int regionX, int regionZ,
            Faction faction,
            BaseTier baseTier,
            float resistance,
            float stability,
            BiomeCategory biomeCategory,
            com.warfront.region.terrain.TerrainType[] subTerrains,
            com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile[] subProfiles,
            int[] subElevations,
            long seed,
            Long explicitBaseSeed,
            BlockPos baseAnchor,
            boolean isDefense
    ) {
        SubRegionMission[] missions = new SubRegionMission[4];
        float clampedRes = Math.clamp(resistance, 0.0f, 100.0f);

        // Derive authoritative deterministic region seed
        long effectiveSeed = seed != 0L ? seed : ((regionX * 73856093L) ^ (regionZ * 19349663L));

        // Track regional mission type occurrences (max 2 of any type per region)
        Map<MissionType, Integer> regionTypeCounts = new EnumMap<>(MissionType.class);

        // DEFENSE PROTOCOL: Zero structure generation, co-fallback between Defeat Invading Forces and Hold The Chokepoint
        if (isDefense) {
            for (int i = 0; i < 4; i++) {
                int subX = i % 2;
                int subZ = i / 2;
                long subSeed = effectiveSeed ^ (subX * 83492791L) ^ (subZ * 4393139L)
                        ^ faction.id() ^ 0xDEFE1234ABCDL;

                MissionDefinition def = ((subSeed & 1) == 0) ? DEFEAT_INVADING_FORCES_DEF : HOLD_THE_CHOKEPOINT_DEF;
                com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile subProfile = resolveSubProfile(subProfiles, subTerrains, i);
                int subElevation = (subElevations != null && i < subElevations.length) ? subElevations[i] : 68;

                missions[i] = WeightedMissionSelector.selectAndGenerate(
                        List.of(def),
                        def,
                        regionX, regionZ,
                        subX, subZ,
                        faction,
                        BaseTier.BASE_TIER_0,
                        clampedRes,
                        biomeCategory,
                        subProfile,
                        subElevation,
                        subSeed,
                        regionTypeCounts
                );
            }
            return missions;
        }

        // Determine occupied base subregions & anchor subregion
        int occupiedBaseMask = MissionProfile.getOccupiedBaseSubRegionsMask(regionX, regionZ, baseTier, baseAnchor);
        int anchorSubBit = MissionProfile.getAnchorSubRegionBit(regionX, regionZ, baseAnchor);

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
                    MEGA_WAR_ROOM_DEF, MEGA_MUNITIONS_DEF, MEGA_GATES_DEF, MEGA_GUNS_DEF, MEGA_COMMS_DEF
            ));
            // Deterministic shuffle of the 5 candidate variants using permanent base seed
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

            long subSeed = baseSeed ^ (subX * 83492791L) ^ (subZ * 4393139L)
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
                        : MEGA_WAR_ROOM_DEF;
            } else {
                baseDef = OUTPOST_BASE_DEF;
            }

            com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile subProfile = resolveSubProfile(subProfiles, subTerrains, i);
            int subElevation = (subElevations != null && i < subElevations.length) ? subElevations[i] : 68;

            missions[i] = WeightedMissionSelector.selectAndGenerate(
                    List.of(baseDef),
                    baseDef,
                    regionX, regionZ,
                    subX, subZ,
                    faction,
                    baseTier,
                    clampedRes,
                    biomeCategory,
                    subProfile,
                    subElevation,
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

            long subSeed = effectiveSeed ^ (subX * 83492791L) ^ (subZ * 4393139L)
                    ^ faction.id() ^ ((long) baseTier.id() << 32);

            com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile subProfile = resolveSubProfile(subProfiles, subTerrains, i);
            boolean isRiverSub = subProfile != null && subProfile.primary() == com.warfront.region.terrain.TerrainType.RIVER;
            boolean isHardTier = WeightedMissionSelector.rollHardTier(clampedRes, subSeed);
            List<MissionDefinition> candidatePool = isHardTier ? HARD_DEFINITIONS : EASY_DEFINITIONS;
            MissionDefinition fallbackDef = isHardTier
                    ? (isRiverSub ? HARD_DEFINITIONS.stream().filter(d -> d.type() == MissionType.RIVER_PRISON_BARGE).findFirst().orElse(FALLBACK_HARD_DEF) : FALLBACK_HARD_DEF)
                    : (isRiverSub ? EASY_DEFINITIONS.stream().filter(d -> d.type() == MissionType.RIVER_FISHING_VESSEL).findFirst().orElse(FALLBACK_EASY_DEF) : FALLBACK_EASY_DEF);
            int subElevation = (subElevations != null && i < subElevations.length) ? subElevations[i] : 68;

            missions[i] = WeightedMissionSelector.selectAndGenerate(
                    candidatePool,
                    fallbackDef,
                    regionX, regionZ,
                    subX, subZ,
                    faction,
                    baseTier,
                    clampedRes,
                    biomeCategory,
                    subProfile,
                    subElevation,
                    subSeed,
                    regionTypeCounts
            );
        }

        return missions;
    }

    private static com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile resolveSubProfile(
            com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile[] subProfiles,
            com.warfront.region.terrain.TerrainType[] subTerrains,
            int index
    ) {
        if (subProfiles != null && index < subProfiles.length && subProfiles[index] != null) {
            return subProfiles[index];
        }
        if (subTerrains != null && index < subTerrains.length && subTerrains[index] != null) {
            return new com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile(subTerrains[index], null, 100);
        }
        return null;
    }
}
