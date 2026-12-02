package com.warfront.mission;

import com.warfront.mission.biome.AridBallistaBatteryMissionHandler;
import com.warfront.mission.biome.AridExcavationSiteMissionHandler;
import com.warfront.mission.biome.DesertRoadCheckpointMissionHandler;
import com.warfront.mission.biome.DesertWaterWellsMissionHandler;
import com.warfront.mission.biome.ForestCanopyBlindsMissionHandler;
import com.warfront.mission.biome.ForestHuntingStashMissionHandler;
import com.warfront.mission.biome.ForestLoggingDepotMissionHandler;
import com.warfront.mission.biome.ForestUndergroundBunkerMissionHandler;
import com.warfront.mission.biome.MountainBeaconBastionMissionHandler;
import com.warfront.mission.biome.MountainLookoutPostMissionHandler;
import com.warfront.mission.biome.MountainRidgeBatteryMissionHandler;
import com.warfront.mission.biome.MountainRidgeCampMissionHandler;
import com.warfront.mission.biome.PlainsBallistaLineMissionHandler;
import com.warfront.mission.biome.PlainsScoutPaddockMissionHandler;
import com.warfront.mission.biome.PlainsTrenchRedoubtMissionHandler;
import com.warfront.mission.biome.StiltRedoubtMissionHandler;
import com.warfront.mission.biome.TundraHeatingFurnaceMissionHandler;
import com.warfront.mission.biome.TundraMissionsHandler;
import com.warfront.mission.biome.TundraSupplyCacheMissionHandler;
import com.warfront.mission.biome.WetlandAlchemicalCompoundMissionHandler;
import com.warfront.mission.biome.WetlandScoutAmbushMissionHandler;
import com.warfront.mission.biome.WetlandSupplyCacheMissionHandler;
import com.warfront.mission.easy.ForwardPatrolMissionHandler;
import com.warfront.mission.easy.SupplyConvoyMissionHandler;

import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Central registry mapping {@link MissionType} values to their dedicated {@link MissionObjectiveHandler}.
 * Falls back to {@link KillCountMissionHandler} for any unmigrated mission types.
 */
public final class MissionHandlerRegistry {

    private static final Map<MissionType, MissionObjectiveHandler> HANDLERS = new EnumMap<>(MissionType.class);
    private static final MissionObjectiveHandler DEFAULT_HANDLER = KillCountMissionHandler.getInstance();

    static {
        // Easy Tier Mission Handlers (Iteration 2)
        HANDLERS.put(MissionType.KILL_COUNT, KillCountMissionHandler.getInstance());
        HANDLERS.put(MissionType.FORWARD_PATROL, ForwardPatrolMissionHandler.getInstance());
        HANDLERS.put(MissionType.SUPPLY_CONVOY, SupplyConvoyMissionHandler.getInstance());

        // Base Outpost & Headquarters Mission Handlers
        HANDLERS.put(MissionType.OUTPOST_DESTROY_BUILDING, com.warfront.mission.base.OutpostDestructionMissionHandler.getInstance());
        HANDLERS.put(MissionType.BASE_KILL_COMMANDER, com.warfront.mission.base.HQKillCommanderMissionHandler.getInstance());

        // Mobile Field Army Battle Handler
        HANDLERS.put(MissionType.FIELD_BATTLE, ArmyFieldBattleMissionHandler.getInstance());

        // Hard Tier Mission Handlers (Iteration 3)
        HANDLERS.put(MissionType.STRONGPOINT_ASSAULT, com.warfront.mission.hard.StrongpointAssaultMissionHandler.getInstance());
        HANDLERS.put(MissionType.OFFICER_HUNT, com.warfront.mission.hard.OfficerHuntMissionHandler.getInstance());
        HANDLERS.put(MissionType.ARTILLERY_BATTERY, com.warfront.mission.hard.ArtilleryBatteryMissionHandler.getInstance());
        HANDLERS.put(MissionType.WAR_HORN_RELAY, com.warfront.mission.hard.WarHornRelayMissionHandler.getInstance());
        HANDLERS.put(MissionType.CUT_THE_SUPPLY_LINE, com.warfront.mission.hard.WarHornRelayMissionHandler.getInstance());

        // Defense Mission Handlers (Zero-Structure Defend Operations)
        HANDLERS.put(MissionType.DEFEAT_INVADING_FORCES, com.warfront.mission.defense.DefeatInvadingForcesMissionHandler.getInstance());
        HANDLERS.put(MissionType.HOLD_THE_CHOKEPOINT, com.warfront.mission.defense.HoldTheChokepointMissionHandler.getInstance());

        // Biome-Specific Mission Handlers (Highlands, Woodlands, Wetlands, Arid, Plains, Arctic)
        HANDLERS.put(MissionType.MOUNTAIN_LOOKOUT_POST, MountainLookoutPostMissionHandler.getInstance());
        HANDLERS.put(MissionType.MOUNTAIN_RIDGE_CAMP, MountainRidgeCampMissionHandler.getInstance());
        HANDLERS.put(MissionType.MOUNTAIN_BEACON_BASTION, MountainBeaconBastionMissionHandler.getInstance());
        HANDLERS.put(MissionType.MOUNTAIN_RIDGE_BATTERY, MountainRidgeBatteryMissionHandler.getInstance());

        HANDLERS.put(MissionType.FOREST_LOGGING_DEPOT, ForestLoggingDepotMissionHandler.getInstance());
        HANDLERS.put(MissionType.FOREST_HUNTING_STASH, ForestHuntingStashMissionHandler.getInstance());
        HANDLERS.put(MissionType.FOREST_CANOPY_BLINDS, ForestCanopyBlindsMissionHandler.getInstance());
        HANDLERS.put(MissionType.FOREST_UNDERGROUND_BUNKER, ForestUndergroundBunkerMissionHandler.getInstance());

        HANDLERS.put(MissionType.WETLAND_SCOUT_AMBUSH, WetlandScoutAmbushMissionHandler.getInstance());
        HANDLERS.put(MissionType.WETLAND_SUPPLY_CACHE, WetlandSupplyCacheMissionHandler.getInstance());
        HANDLERS.put(MissionType.STILT_REDOUBT, StiltRedoubtMissionHandler.getInstance());
        HANDLERS.put(MissionType.WETLAND_ALCHEMICAL_COMPOUND, WetlandAlchemicalCompoundMissionHandler.getInstance());

        HANDLERS.put(MissionType.DESERT_ROAD_CHECKPOINT, DesertRoadCheckpointMissionHandler.getInstance());
        HANDLERS.put(MissionType.DESERT_WATER_WELLS, DesertWaterWellsMissionHandler.getInstance());
        HANDLERS.put(MissionType.ARID_BALLISTA_BATTERY, AridBallistaBatteryMissionHandler.getInstance());
        HANDLERS.put(MissionType.ARID_EXCAVATION_SITE, AridExcavationSiteMissionHandler.getInstance());

        HANDLERS.put(MissionType.PLAINS_SCOUT_PADDOCK, PlainsScoutPaddockMissionHandler.getInstance());
        HANDLERS.put(MissionType.PLAINS_TRENCH_REDOUBT, PlainsTrenchRedoubtMissionHandler.getInstance());
        HANDLERS.put(MissionType.PLAINS_BALLISTA_LINE, PlainsBallistaLineMissionHandler.getInstance());

        HANDLERS.put(MissionType.TUNDRA_SUPPLY_CACHE, TundraSupplyCacheMissionHandler.getInstance());
        HANDLERS.put(MissionType.TUNDRA_FROZEN_WATCHPOST, TundraMissionsHandler.getInstance());
        HANDLERS.put(MissionType.TUNDRA_HEATING_FURNACE, TundraHeatingFurnaceMissionHandler.getInstance());
        HANDLERS.put(MissionType.TUNDRA_GARRISON_REDOUBT, TundraMissionsHandler.getInstance());
    }

    private MissionHandlerRegistry() {
    }

    /**
     * Resolves the authoritative {@link MissionObjectiveHandler} for the given mission type.
     */
    public static MissionObjectiveHandler getHandler(MissionType type) {
        if (type == null) {
            return DEFAULT_HANDLER;
        }
        return HANDLERS.getOrDefault(type, DEFAULT_HANDLER);
    }

    /**
     * Clears any runtime caches held by registered mission objective handlers.
     */
    public static void clearAllCaches() {
        Set<MissionObjectiveHandler> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(DEFAULT_HANDLER);
        seen.addAll(HANDLERS.values());
        for (MissionObjectiveHandler handler : seen) {
            handler.clearAll();
        }
    }
}
