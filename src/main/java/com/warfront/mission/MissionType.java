package com.warfront.mission;

/**
 * Defines the category of player mission a subregion operation represents.
 *
 * Encompasses:
 * - 4 Easy missions (Resistance < 50%)
 * - 4 Hard missions (Resistance >= 50%)
 * - 1 Outpost Base mission (occupies 1 subregion)
 * - 3 Medium Base / HQ missions (occupies 2 subregions)
 * - 6 Mega-Base missions (occupies 4 subregions)
 * - 4 Defense missions (defending allied / contested territory)
 */
public enum MissionType {
    // ==========================================
    // Universal Easy Mission Types
    // ==========================================
    /** Eliminate Hostiles (Easy): Thin out hostile patrol squads operating in this sector. */
    ELIMINATE_HOSTILES_EASY(ObjectiveType.ELIMINATE_TARGETS),

    // ==========================================
    // Biome-Specific Easy Mission Types (< 50% Resistance)
    // ==========================================
    /** Summit Observation Post: Highlands observation platform with scout tables. */
    MOUNTAIN_LOOKOUT_POST(ObjectiveType.DESTROY_OBJECTIVES),

    /** Highland Ridge Camp: Elevated mountain camp with tents, campfire, and perimeter sentries. */
    MOUNTAIN_RIDGE_CAMP(ObjectiveType.ELIMINATE_TARGETS),

    /** Logging Sawmill: Forest timber clear-cutting sawbenches. */
    FOREST_LOGGING_DEPOT(ObjectiveType.DESTROY_OBJECTIVES),

    /** Woodland Stash: Hidden canopy hunting supply stash. */
    FOREST_HUNTING_STASH(ObjectiveType.DESTROY_OBJECTIVES),

    /** Scout Ambush: Elusive Pillager Scouts stalking wetlands and jungle cover. */
    WETLAND_SCOUT_AMBUSH(ObjectiveType.ELIMINATE_TARGETS),

    /** Overgrown Supply Cache: Concealed stationary supply wagons overgrown by swamp and jungle foliage. */
    WETLAND_SUPPLY_CACHE(ObjectiveType.DESTROY_OBJECTIVES),

    /** Sand / Badlands Road Checkpoint: Twin facing sandstone or red-sandstone guardhouses with 2-phase defense. */
    DESERT_ROAD_CHECKPOINT(ObjectiveType.MULTI_PHASE),

    /** Desert / Badlands Water Wells: Camel stable + tower and open-arch water well pavilion (50% well destruction). */
    DESERT_WATER_WELLS(ObjectiveType.DESTROY_STRUCTURE),

    /** Forward Scout Paddock: Plains wooden horse stable, feeding grounds, and 1-story Wild West tavern (50% destruction). */
    PLAINS_SCOUT_PADDOCK(ObjectiveType.DESTROY_STRUCTURE),

    /** Supply Convoy: Intercept logistical supply pack moving between hostile positions (Open Plains). */
    SUPPLY_CONVOY(ObjectiveType.INTERCEPT),

    /** Icefield Supply Cache: Snow-covered arctic supply depot. */
    TUNDRA_SUPPLY_CACHE(ObjectiveType.DESTROY_OBJECTIVES),

    /** Arctic Sniper Hunt: Four Arctic-camouflaged Riflemen stalking glacial cover. */
    TUNDRA_SNIPER_HUNT(ObjectiveType.ELIMINATE_TARGETS),

    /** Fishing Vessel (River Easy): Compact Pillager fishing trawler with optional escort boats. */
    RIVER_FISHING_VESSEL(ObjectiveType.MULTI_OBJECTIVE),

    /** Cargo Barge (River Easy): Flat-bottomed military cargo sail barge transporting supplies. */
    RIVER_CARGO_BARGE(ObjectiveType.MULTI_OBJECTIVE),

    // ==========================================
    // Universal Hard Mission Types
    // ==========================================
    /** Eliminate Hostiles (Hard): Thin out intensified hostile patrol squads operating in this sector. */
    ELIMINATE_HOSTILES_HARD(ObjectiveType.ELIMINATE_TARGETS),

    /** Strongpoint Assault: Breach and neutralize a heavily fortified pillager redoubt. */
    STRONGPOINT_ASSAULT(ObjectiveType.MULTI_OBJECTIVE),

    /** Officer Hunt: Infiltrate a defended field headquarters and assassinate a high-ranking Officer. */
    OFFICER_HUNT(ObjectiveType.ELIMINATE_LEADER),

    /** Artillery Battery: Sabotage heavy field mortar emplacements shelling the frontline. */
    ARTILLERY_BATTERY(ObjectiveType.MULTI_OBJECTIVE),

    /** Warhorn Tower: Breach the iron perimeter, climb the tower, destroy all 4 warhorns, and defeat the approaching warband. */
    WARHORN_TOWER(ObjectiveType.MULTI_PHASE),

    // ==========================================
    // Biome-Specific Hard Mission Types (>= 50% Resistance)
    // ==========================================
    /** Summit Signal Beacon: Hollow mountain stone bastion with active summit flood light and intelligence annex. */
    MOUNTAIN_BEACON_BASTION(ObjectiveType.DESTROY_OBJECTIVES),

    /** Mountain Ridge Battery: High-altitude mortar pit shelling valleys. */
    MOUNTAIN_RIDGE_BATTERY(ObjectiveType.DESTROY_OBJECTIVES),

    /** Forest Sniping Blinds: Woodland sniping towers with elevated riflemen. */
    FOREST_CANOPY_BLINDS(ObjectiveType.ELIMINATE_TARGETS),

    /** Forest Underground Bunker: Subterranean concrete bunker beneath a grass mound with Commander and munitions storage. */
    FOREST_UNDERGROUND_BUNKER(ObjectiveType.MULTI_OBJECTIVE),

    /** Stilt Redoubt: Circular elevated wetland stone bastion on stilts over a pond. */
    STILT_REDOUBT(ObjectiveType.MULTI_OBJECTIVE),

    /** Alchemical Brewing Compound: Shady wetland two-story lab with patrol guards and Alchemists. */
    WETLAND_ALCHEMICAL_COMPOUND(ObjectiveType.MULTI_OBJECTIVE),

    /** Desert / Badlands Ballista Battery: Walled compound with twin hollow Ballista towers. */
    ARID_BALLISTA_BATTERY(ObjectiveType.MULTI_OBJECTIVE),

    /** Desert / Badlands Excavation Dig Site: Walled ore dig camp with 2-stage clear & hold-ground siege. */
    ARID_EXCAVATION_SITE(ObjectiveType.MULTI_PHASE),

    /** Trenched Field Redoubt: Plains modular branching trench system, bunker, MG & mortar pits with holdout siege. */
    PLAINS_TRENCH_REDOUBT(ObjectiveType.MULTI_PHASE),

    /** Circular Ballista Outpost: Three outward-facing Ballista bunkers in a 120-deg circle with enclosed courtyard. */
    PLAINS_BALLISTA_LINE(ObjectiveType.MULTI_OBJECTIVE),

    /** Arctic Heating Furnace: Walled compound housing a giant industrial furnace and fuel shed. */
    TUNDRA_HEATING_FURNACE(ObjectiveType.MULTI_OBJECTIVE),

    /** Snow Minefield Outpost: Twin stone/ice blockhouses with central fireplace and script-placed minefield. */
    TUNDRA_SNOW_MINEFIELD(ObjectiveType.ELIMINATE_TARGETS),

    /** Prison Barge (River Hard): Heavy prison transport barge with central cell block and command cabin. */
    RIVER_PRISON_BARGE(ObjectiveType.MULTI_OBJECTIVE),

    /** Shipyard (River Hard): Compact naval shipyard with unfinished patrol vessel, docks, and crane. */
    RIVER_SHIPYARD(ObjectiveType.MULTI_OBJECTIVE),

    // ==========================================
    // Outpost Base Mission (1 variant: 1 subregion)
    // ==========================================
    /** Demolish Outpost: Infiltrate and demolish the physical outpost watchtower fortification. */
    OUTPOST_DESTROY_BUILDING(ObjectiveType.DESTROY_STRUCTURE),

    // ==========================================
    // Medium Base / Headquarters (3 variants: 2 subregions)
    // ==========================================
    /** Eliminate Commander: Assassinate the high-ranking commanding officer of the garrison. */
    BASE_KILL_COMMANDER(ObjectiveType.ELIMINATE_LEADER),

    /** Destroy Command Center: Infiltrate communication center and destroy enemy intelligence relay. */
    BASE_DESTROY_INTEL(ObjectiveType.DESTROY_STRUCTURE),

    /** Destroy Storage Depot: Infiltrate supply depot and obliterate frontline supply caches. */
    BASE_DESTROY_SUPPLIES(ObjectiveType.DESTROY_OBJECTIVES),

    // ==========================================
    // Mega Base (6 variants: 4 subregions)
    // ==========================================
    /** Command Bunker: Infiltrate citadel inner sanctum and eliminate High Command (Anchor). */
    COMMAND_BUNKER(ObjectiveType.ELIMINATE_LEADER),

    /** Break the War Room: Obliterate central tactical war room and strategic map charts. */
    BREAK_THE_WAR_ROOM(ObjectiveType.DESTROY_OBJECTIVES),

    /** Munitions Depot: Infiltrate and detonate primary explosive stockpiles fueling the war effort. */
    MUNITIONS_DEPOT(ObjectiveType.DESTROY_OBJECTIVES),

    /** Break the Gates: Shatter heavy reinforced citadel blast gates to allow friendly breach. */
    BREAK_THE_GATES(ObjectiveType.BREACH),

    /** Silence the Guns: Disable fortress heavy artillery and anti-air batteries protecting air corridors. */
    SILENCE_THE_GUNS(ObjectiveType.DESTROY_OBJECTIVES),

    /** Sever Communications: Destroy long-range transmitter array linking base to high command. */
    SEVER_COMMUNICATIONS(ObjectiveType.DESTROY_OBJECTIVES),

    // ==========================================
    // Defense Missions (Defending Allied / Contested Territory)
    // ==========================================
    /** Defeat Invading Forces: Neutralize invading enemy assault waves advancing from contested borders. */
    DEFEAT_INVADING_FORCES(ObjectiveType.ELIMINATE_TARGETS),

    /** Hold the Chokepoint: Hold ground at an improvised perimeter against invading waves using terrain and player defenses. */
    HOLD_THE_CHOKEPOINT(ObjectiveType.SURVIVE_ASSAULT),

    // ==========================================
    // Mobile Field Army Battle Mission (Whole Region)
    // ==========================================
    /** Mobile Field Army Battle: Unified region-wide field battle against a stationed mobile army / horde vanguard. */
    FIELD_BATTLE(ObjectiveType.ELIMINATE_TARGETS);

    private final ObjectiveType defaultObjectiveType;

    MissionType(ObjectiveType defaultObjectiveType) {
        this.defaultObjectiveType = defaultObjectiveType;
    }

    /**
     * Returns the primary objective type that governs this mission category.
     */
    public ObjectiveType defaultObjectiveType() {
        return defaultObjectiveType;
    }

    /**
     * Checks if this mission type represents a mandatory physical base mission.
     */
    public boolean isBaseMission() {
        return switch (this) {
            case OUTPOST_DESTROY_BUILDING,
                 BASE_KILL_COMMANDER,
                 BASE_DESTROY_INTEL,
                 BASE_DESTROY_SUPPLIES,
                 COMMAND_BUNKER,
                 BREAK_THE_WAR_ROOM,
                 MUNITIONS_DEPOT,
                 BREAK_THE_GATES,
                 SILENCE_THE_GUNS,
                 SEVER_COMMUNICATIONS,
                 FIELD_BATTLE -> true;
            default -> false;
        };
    }

    /**
     * Checks if this mission is an army unified field battle.
     */
    public boolean isFieldBattle() {
        return this == FIELD_BATTLE;
    }

    /**
     * Checks if this mission type is an easy tier mission (< 50% resistance).
     */
    public boolean isEasy() {
        return switch (this) {
            case ELIMINATE_HOSTILES_EASY, SUPPLY_CONVOY,
                 MOUNTAIN_LOOKOUT_POST, MOUNTAIN_RIDGE_CAMP,
                 FOREST_LOGGING_DEPOT, FOREST_HUNTING_STASH,
                 WETLAND_SCOUT_AMBUSH, WETLAND_SUPPLY_CACHE,
                 DESERT_ROAD_CHECKPOINT, DESERT_WATER_WELLS,
                 PLAINS_SCOUT_PADDOCK,
                 TUNDRA_SUPPLY_CACHE, TUNDRA_SNIPER_HUNT,
                 RIVER_FISHING_VESSEL, RIVER_CARGO_BARGE -> true;
            default -> false;
        };
    }

    /**
     * Checks if this mission type is a hard tier mission (>= 50% resistance).
     */
    public boolean isHard() {
        return switch (this) {
            case ELIMINATE_HOSTILES_HARD, STRONGPOINT_ASSAULT, OFFICER_HUNT, ARTILLERY_BATTERY, WARHORN_TOWER,
                 MOUNTAIN_BEACON_BASTION, MOUNTAIN_RIDGE_BATTERY,
                 FOREST_CANOPY_BLINDS, FOREST_UNDERGROUND_BUNKER,
                 STILT_REDOUBT, WETLAND_ALCHEMICAL_COMPOUND,
                 ARID_BALLISTA_BATTERY, ARID_EXCAVATION_SITE,
                 PLAINS_TRENCH_REDOUBT, PLAINS_BALLISTA_LINE,
                 TUNDRA_HEATING_FURNACE, TUNDRA_SNOW_MINEFIELD,
                 RIVER_PRISON_BARGE, RIVER_SHIPYARD -> true;
            default -> false;
        };
    }

    /**
     * Checks if this mission type is an Eliminate Hostiles variant (Easy or Hard).
     */
    public boolean isEliminateHostiles() {
        return this == ELIMINATE_HOSTILES_EASY || this == ELIMINATE_HOSTILES_HARD;
    }

    /**
     * Checks if this mission type is a defense tier mission.
     */
    public boolean isDefense() {
        return switch (this) {
            case DEFEAT_INVADING_FORCES, HOLD_THE_CHOKEPOINT -> true;
            default -> false;
        };
    }

    /**
     * Checks if this mission belongs to the Mega Base citadel complex.
     */
    public boolean isBaseTier3() {
        return switch (this) {
            case COMMAND_BUNKER, BREAK_THE_WAR_ROOM, MUNITIONS_DEPOT,
                 BREAK_THE_GATES, SILENCE_THE_GUNS, SEVER_COMMUNICATIONS -> true;
            default -> false;
        };
    }
}
