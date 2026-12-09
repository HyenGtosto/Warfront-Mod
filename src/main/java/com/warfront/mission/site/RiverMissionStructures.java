package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import com.warfront.mission.site.MissionTemplatePlacer.PlacementResult;
import com.warfront.mission.site.WaterSiteAnchorResolver.BargePlacement;
import com.warfront.mission.site.WaterSiteAnchorResolver.HullFootprintSpec;
import com.warfront.mission.site.WaterSiteAnchorResolver.ShipyardPlacement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Water-safe structure assembly and diff-based objective target extraction for all River missions.
 * Pre-loads all required templates BEFORE mutating any blocks, protects non-natural/player blocks,
 * and collects placed positions & objective blocks strictly from actual diff modifications.
 */
public final class RiverMissionStructures {

    private RiverMissionStructures() {
    }

    public static final ResourceKey<LootTable> LOOT_FISHING_VESSEL = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/river_fishing_vessel"));
    public static final ResourceKey<LootTable> LOOT_CARGO_BARGE = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/river_cargo_barge"));
    public static final ResourceKey<LootTable> LOOT_PRISON_BARGE = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/river_prison_barge"));
    public static final ResourceKey<LootTable> LOOT_SHIPYARD = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/river_shipyard"));

    private static final ResourceLocation HULL_BOW = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_barge_hull_bow");
    private static final ResourceLocation HULL_MID = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_barge_hull_mid");
    private static final ResourceLocation HULL_STERN = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_barge_hull_stern");
    private static final ResourceLocation CARGO_BARGE_TOP = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_cargo_barge_top");
    private static final ResourceLocation AUX_SKIFF = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_aux_skiff");
    private static final ResourceLocation PRISON_BARGE_TOP = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_prison_barge_top");
    private static final ResourceLocation FISHING_VESSEL = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_fishing_vessel");
    private static final ResourceLocation FISHING_BOAT = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_fishing_boat");
    private static final ResourceLocation SHIPYARD_SLIPWAY = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_shipyard_slipway");
    private static final ResourceLocation SHIPYARD_CRANE = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_shipyard_crane");
    private static final ResourceLocation SHIPYARD_WORKSHOP = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_shipyard_workshop");
    private static final ResourceLocation SHIPYARD_STORAGE_BARGE = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "river/river_shipyard_storage_barge");

    public record CargoOrFishingResult(
            BlockPos anchor,
            List<BlockPos> allStructureBlocks,
            List<BlockPos> targetCrates,
            List<BlockPos> chestPositions,
            List<BoundingBox> walkableBoxes,
            List<GarrisonSpawn> garrisonSpawns
    ) {}

    public record PrisonBargeResult(
            BlockPos anchor,
            List<BlockPos> allStructureBlocks,
            List<BlockPos> cellDoorLowerPositions,
            List<BlockPos> prisonerSpawns,
            List<BlockPos> chestPositions,
            List<BoundingBox> walkableBoxes,
            List<GarrisonSpawn> garrisonSpawns
    ) {}

    public record ShipyardResult(
            BlockPos anchor,
            List<BlockPos> allStructureBlocks,
            List<BlockPos> craneBlocks,
            List<BlockPos> chestPositions,
            List<BoundingBox> walkableBoxes,
            List<GarrisonSpawn> garrisonSpawns,
            BoundingBox dryLandBox
    ) {}

    public record GarrisonSpawn(String role, BlockPos pos, double leashRadius, float yaw) {}

    private static CargoOrFishingResult emptyCargoOrFishing(BlockPos origin) {
        return new CargoOrFishingResult(origin, List.of(), List.of(), List.of(), List.of(), List.of());
    }

    // =========================================================================
    // 1. Fishing Vessel (15 x 11 x 7 + 1-2 optional 5 x 3 x 3 boats)
    // =========================================================================
    public static CargoOrFishingResult buildFishingVessel(
            ServerLevel level,
            BargePlacement placement,
            MissionSiteSnapshot snapshot
    ) {
        HullFootprintSpec spec = HullFootprintSpec.fishingVessel();
        Vec3i baseSize = new Vec3i(spec.length(), spec.height(), spec.width());
        Rotation rot = placement.rotation();
        BlockPos origin = MissionTemplatePlacer.computeOriginForMinCorner(placement.minCorner(), baseSize, rot);

        Optional<StructureTemplate> tpl = MissionTemplatePlacer.loadTemplate(level, FISHING_VESSEL);
        if (tpl.isEmpty()) {
            return emptyCargoOrFishing(origin);
        }
        Optional<StructureTemplate> boatTpl = MissionTemplatePlacer.loadTemplate(level, FISHING_BOAT);

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> modified = new LinkedHashSet<>();
        dredgeAndClearHullAir(level, origin, spec, rot, placement.waterY(), snapshot, allPlaced);

        PlacementResult mainRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, tpl.get(), origin, rot, snapshot, true);
        if (mainRes == null) {
            return emptyCargoOrFishing(origin);
        }
        modified.addAll(mainRes.modifiedPositions());

        if (boatTpl.isPresent()) {
            if (placement.portAuxFree()) {
                BlockPos bOrigin = MissionTemplatePlacer.transformLocalPos(origin, 5, 0, -4, rot);
                PlacementResult bRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                        level, boatTpl.get(), bOrigin, rot, snapshot, true);
                if (bRes != null) modified.addAll(bRes.modifiedPositions());
            }
            if (placement.starboardAuxFree()) {
                BlockPos bOrigin = MissionTemplatePlacer.transformLocalPos(origin, 5, 0, spec.width() + 1, rot);
                PlacementResult bRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                        level, boatTpl.get(), bOrigin, rot, snapshot, true);
                if (bRes != null) modified.addAll(bRes.modifiedPositions());
            }
        }

        List<BlockPos> crates = new ArrayList<>();
        List<BlockPos> chests = new ArrayList<>();
        extractTargetsAndChests(level, modified, allPlaced, crates, chests, null,
                LOOT_FISHING_VESSEL, level.getSeed() ^ origin.asLong());

        List<BoundingBox> walkable = List.of(
                transformBox(origin, 1, 2, 1, 13, 8, 5, rot)
        );
        float baseYaw = MissionTemplatePlacer.transformYaw(-90.0F, rot);
        List<GarrisonSpawn> spawns = List.of(
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 4, 3, 3, rot), 7.0D, baseYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 7, 3, 4, rot), 7.0D, baseYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 7, 3, 3, rot), 7.0D, baseYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 3, 3, 3, rot), 5.0D, baseYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 11, 6, 2, rot), 3.5D, baseYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 11, 6, 4, rot), 3.5D, baseYaw)
        );

        return new CargoOrFishingResult(origin, new ArrayList<>(allPlaced), crates, chests, walkable, spawns);
    }

    // =========================================================================
    // 1B. Compact Skiff Skirmish (Stage-2 Fallback: 5 x 3 x 3 boat + 4 crew + 1 crate)
    // =========================================================================
    public static CargoOrFishingResult buildCompactSkiffSkirmish(
            ServerLevel level,
            BargePlacement placement,
            MissionSiteSnapshot snapshot
    ) {
        HullFootprintSpec spec = HullFootprintSpec.compactSkiff();
        Vec3i baseSize = new Vec3i(spec.length(), spec.height(), spec.width());
        Rotation rot = placement.rotation();
        BlockPos origin = MissionTemplatePlacer.computeOriginForMinCorner(placement.minCorner(), baseSize, rot);

        Optional<StructureTemplate> boatTpl = MissionTemplatePlacer.loadTemplate(level, FISHING_BOAT);
        if (boatTpl.isEmpty()) {
            return emptyCargoOrFishing(origin);
        }

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> modified = new LinkedHashSet<>();
        dredgeAndClearHullAir(level, origin, spec, rot, placement.waterY(), snapshot, allPlaced);

        PlacementResult mainRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, boatTpl.get(), origin, rot, snapshot, true);
        if (mainRes == null) {
            return emptyCargoOrFishing(origin);
        }
        modified.addAll(mainRes.modifiedPositions());

        if (placement.portAuxFree()) {
            BlockPos bOrigin = MissionTemplatePlacer.transformLocalPos(origin, 0, 0, -4, rot);
            PlacementResult bRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                    level, boatTpl.get(), bOrigin, rot, snapshot, true);
            if (bRes != null) modified.addAll(bRes.modifiedPositions());
        }

        // Replace the center supply barrel placed by boatTpl at (2, 1, 1) with AMMO_RACK supply crate objective
        BlockPos cratePos = MissionTemplatePlacer.transformLocalPos(origin, 2, 1, 1, rot);
        List<BlockPos> crates = new ArrayList<>();
        if (level.hasChunkAt(cratePos)) {
            MissionTemplatePlacer.placeStructureBlock(level, snapshot, cratePos, WarfrontBlocks.AMMO_RACK.get().defaultBlockState(), allPlaced);
            crates.add(cratePos.immutable());
        }

        List<BlockPos> chests = new ArrayList<>();
        extractTargetsAndChests(level, modified, allPlaced, null, chests, null,
                LOOT_FISHING_VESSEL, level.getSeed() ^ origin.asLong());

        List<BoundingBox> walkable = new ArrayList<>();
        walkable.add(transformBox(origin, 0, 1, 0, 4, 4, 2, rot));
        if (placement.portAuxFree()) {
            walkable.add(transformBox(origin, 0, 1, -4, 4, 4, -2, rot));
        }

        float baseYaw = MissionTemplatePlacer.transformYaw(-90.0F, rot);
        List<GarrisonSpawn> spawns = new ArrayList<>();
        spawns.add(new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 1, 1, 1, rot), 3.0D, baseYaw));
        spawns.add(new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 3, 1, 1, rot), 3.0D, baseYaw));
        if (placement.portAuxFree()) {
            spawns.add(new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 1, 1, -3, rot), 3.0D, baseYaw));
            spawns.add(new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 3, 1, -3, rot), 3.0D, baseYaw));
        }

        return new CargoOrFishingResult(origin, new ArrayList<>(allPlaced), crates, chests, walkable, spawns);
    }

    // =========================================================================
    // 2. Cargo Barge (Bow + 1x Mid + Stern = 25 x 13 x 11 + Overlay + Skiff)
    // =========================================================================
    public static CargoOrFishingResult buildCargoBarge(
            ServerLevel level,
            BargePlacement placement,
            MissionSiteSnapshot snapshot
    ) {
        HullFootprintSpec spec = HullFootprintSpec.cargoBarge();
        Vec3i totalSize = new Vec3i(spec.length(), spec.height(), spec.width());
        Rotation rot = placement.rotation();
        BlockPos origin = MissionTemplatePlacer.computeOriginForMinCorner(placement.minCorner(), totalSize, rot);

        Optional<StructureTemplate> bow = MissionTemplatePlacer.loadTemplate(level, HULL_BOW);
        Optional<StructureTemplate> mid = MissionTemplatePlacer.loadTemplate(level, HULL_MID);
        Optional<StructureTemplate> stern = MissionTemplatePlacer.loadTemplate(level, HULL_STERN);
        Optional<StructureTemplate> topTpl = MissionTemplatePlacer.loadTemplate(level, CARGO_BARGE_TOP);
        if (bow.isEmpty() || mid.isEmpty() || stern.isEmpty() || topTpl.isEmpty()) {
            return emptyCargoOrFishing(origin);
        }
        Optional<StructureTemplate> skiffTpl = MissionTemplatePlacer.loadTemplate(level, AUX_SKIFF);

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> modified = new LinkedHashSet<>();
        dredgeAndClearHullAir(level, origin, spec, rot, placement.waterY(), snapshot, allPlaced);

        if (!placeModularHull(level, origin, rot, 1, bow.get(), mid.get(), stern.get(), snapshot, modified)) {
            return emptyCargoOrFishing(origin);
        }
        PlacementResult topRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, topTpl.get(), origin, rot, snapshot, true);
        if (topRes == null) {
            return emptyCargoOrFishing(origin);
        }
        modified.addAll(topRes.modifiedPositions());

        if (skiffTpl.isPresent()) {
            if (placement.portAuxFree()) {
                BlockPos skiffOrigin = MissionTemplatePlacer.transformLocalPos(origin, 9, 0, -4, rot);
                PlacementResult sRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                        level, skiffTpl.get(), skiffOrigin, rot, snapshot, true);
                if (sRes != null) modified.addAll(sRes.modifiedPositions());
            } else if (placement.starboardAuxFree()) {
                BlockPos skiffOrigin = MissionTemplatePlacer.transformLocalPos(origin, 9, 0, spec.width() + 1, rot);
                PlacementResult sRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                        level, skiffTpl.get(), skiffOrigin, rot, snapshot, true);
                if (sRes != null) modified.addAll(sRes.modifiedPositions());
            }
        }

        List<BlockPos> crates = new ArrayList<>();
        List<BlockPos> chests = new ArrayList<>();
        extractTargetsAndChests(level, modified, allPlaced, crates, chests, null,
                LOOT_CARGO_BARGE, level.getSeed() ^ origin.asLong());

        List<BoundingBox> walkable = List.of(
                transformBox(origin, 2, 2, 1, 22, 11, 9, rot)
        );
        float bowYaw = MissionTemplatePlacer.transformYaw(-90.0F, rot);
        List<GarrisonSpawn> spawns = List.of(
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 4, 3, 5, rot), 6.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 7, 3, 4, rot), 9.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 10, 3, 6, rot), 9.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 13, 3, 4, rot), 9.0D, bowYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 9, 3, 7, rot), 6.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 19, 3, 5, rot), 6.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 16, 7, 3, rot), 5.0D, bowYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 18, 7, 4, rot), 4.5D, bowYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 19, 7, 5, rot), 4.5D, bowYaw)
        );

        return new CargoOrFishingResult(origin, new ArrayList<>(allPlaced), crates, chests, walkable, spawns);
    }

    // =========================================================================
    // 3. Prison Barge (Bow + 2x Mid + Stern = 32 x 15 x 11 + Prison Overlay)
    // =========================================================================
    public static PrisonBargeResult buildPrisonBarge(
            ServerLevel level,
            BargePlacement placement,
            MissionSiteSnapshot snapshot
    ) {
        HullFootprintSpec spec = HullFootprintSpec.prisonBarge();
        Vec3i totalSize = new Vec3i(spec.length(), spec.height(), spec.width());
        Rotation rot = placement.rotation();
        BlockPos origin = MissionTemplatePlacer.computeOriginForMinCorner(placement.minCorner(), totalSize, rot);

        Optional<StructureTemplate> bow = MissionTemplatePlacer.loadTemplate(level, HULL_BOW);
        Optional<StructureTemplate> mid = MissionTemplatePlacer.loadTemplate(level, HULL_MID);
        Optional<StructureTemplate> stern = MissionTemplatePlacer.loadTemplate(level, HULL_STERN);
        Optional<StructureTemplate> topTpl = MissionTemplatePlacer.loadTemplate(level, PRISON_BARGE_TOP);
        if (bow.isEmpty() || mid.isEmpty() || stern.isEmpty() || topTpl.isEmpty()) {
            return new PrisonBargeResult(origin, List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> modified = new LinkedHashSet<>();
        dredgeAndClearHullAir(level, origin, spec, rot, placement.waterY(), snapshot, allPlaced);

        if (!placeModularHull(level, origin, rot, 2, bow.get(), mid.get(), stern.get(), snapshot, modified)) {
            return new PrisonBargeResult(origin, List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
        PlacementResult topRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, topTpl.get(), origin, rot, snapshot, true);
        if (topRes == null) {
            return new PrisonBargeResult(origin, List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
        modified.addAll(topRes.modifiedPositions());

        List<BlockPos> doors = new ArrayList<>();
        List<BlockPos> chests = new ArrayList<>();
        extractTargetsAndChests(level, modified, allPlaced, null, chests, doors,
                LOOT_PRISON_BARGE, level.getSeed() ^ origin.asLong());

        List<BlockPos> prisonerSpawns = List.of(
                MissionTemplatePlacer.transformLocalPos(origin, 13, 3, 5, rot),
                MissionTemplatePlacer.transformLocalPos(origin, 17, 3, 5, rot),
                MissionTemplatePlacer.transformLocalPos(origin, 20, 3, 5, rot)
        );
        List<BoundingBox> walkable = List.of(
                transformBox(origin, 2, 2, 1, 30, 14, 9, rot)
        );

        float bowYaw = MissionTemplatePlacer.transformYaw(-90.0F, rot);
        List<GarrisonSpawn> spawns = List.of(
                new GarrisonSpawn("CANNONEER", MissionTemplatePlacer.transformLocalPos(origin, 5, 6, 5, rot), 4.0D, bowYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 4, 6, 3, rot), 4.5D, bowYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 4, 6, 7, rot), 4.5D, bowYaw),
                new GarrisonSpawn("ARMORED_ELITE", MissionTemplatePlacer.transformLocalPos(origin, 10, 3, 3, rot), 9.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 14, 3, 2, rot), 9.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 19, 3, 2, rot), 9.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 15, 3, 8, rot), 9.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 21, 3, 8, rot), 9.0D, bowYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 13, 8, 5, rot), 6.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 16, 8, 4, rot), 7.0D, bowYaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 20, 8, 5, rot), 6.0D, bowYaw),
                new GarrisonSpawn("ARMORED_ELITE", MissionTemplatePlacer.transformLocalPos(origin, 27, 3, 6, rot), 7.0D, bowYaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 24, 9, 6, rot), 6.0D, bowYaw),
                new GarrisonSpawn("COMMANDER", MissionTemplatePlacer.transformLocalPos(origin, 27, 9, 5, rot), 6.0D, bowYaw),
                new GarrisonSpawn("CANNONEER", MissionTemplatePlacer.transformLocalPos(origin, 27, 13, 5, rot), 4.0D, bowYaw)
        );

        return new PrisonBargeResult(origin, new ArrayList<>(allPlaced), doors, prisonerSpawns, chests, walkable, spawns);
    }

    // =========================================================================
    // 4. Shipyard (Modular Mixed Land/Water or Open-Lake Floating Composite)
    // =========================================================================
    public static ShipyardResult buildShipyard(
            ServerLevel level,
            ShipyardPlacement placement,
            MissionSiteSnapshot snapshot
    ) {
        final int coreLen = 29;
        final int coreWid = 23;
        final int coreHeight = 16;
        Rotation rot = placement.rotation();
        BlockPos origin = MissionTemplatePlacer.computeOriginForMinCorner(
                placement.minCorner(), new Vec3i(coreLen, coreHeight, coreWid), rot);

        Optional<StructureTemplate> workshopTpl = MissionTemplatePlacer.loadTemplate(level, SHIPYARD_WORKSHOP);
        Optional<StructureTemplate> craneTpl = MissionTemplatePlacer.loadTemplate(level, SHIPYARD_CRANE);
        Optional<StructureTemplate> slipwayTpl = MissionTemplatePlacer.loadTemplate(level, SHIPYARD_SLIPWAY);
        Optional<StructureTemplate> storageTpl = MissionTemplatePlacer.loadTemplate(level, SHIPYARD_STORAGE_BARGE);
        if (workshopTpl.isEmpty() || craneTpl.isEmpty() || slipwayTpl.isEmpty() || storageTpl.isEmpty()) {
            return new ShipyardResult(origin, List.of(), List.of(), List.of(), List.of(), List.of(), placement.dryLandBox());
        }

        int bx0 = 15, bz0 = 24;
        if (placement.bargeSlot() == 1) { bx0 = 30; bz0 = 13; }
        else if (placement.bargeSlot() == 2) { bx0 = 1; bz0 = 16; }

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> modified = new LinkedHashSet<>();
        List<BlockPos> craneBlocks = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();

        // Clear only natural blocks/foliage within actual module footprints (never touching slot-0/1/2 water unnecessarily)
        clearAboveDeckRegion(level, origin, rot, 0, 10, 6, 14, 3, 12, snapshot, allPlaced);
        clearAboveDeckRegion(level, origin, rot, 12, 20, 0, 8, 3, 14, snapshot, allPlaced);
        clearAboveDeckRegion(level, origin, rot, 12, 28, 10, 22, 3, 11, snapshot, allPlaced);
        clearAboveDeckRegion(level, origin, rot, bx0, bx0 + 10, bz0, bz0 + 6, 3, 6, snapshot, allPlaced);

        // 1. Workshop & Watchtower (0..10, 6..14)
        BlockPos wsOrigin = MissionTemplatePlacer.transformLocalPos(origin, 0, 0, 6, rot);
        PlacementResult wsRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, workshopTpl.get(), wsOrigin, rot, snapshot, true);
        if (wsRes != null) modified.addAll(wsRes.modifiedPositions());
        buildPierCornerPilings(level, origin, rot, 0, 10, 6, 14, placement.waterY() - 2, snapshot, allPlaced);

        // 2. Crane Platform (12..20, 0..8) rotated CCW_90 so jib faces Slipway
        Rotation craneWorldRot = composeRotation(rot, Rotation.COUNTERCLOCKWISE_90);
        BlockPos craneMinCornerWorld = transformSubBoxMinCorner(origin, rot, 12, 0, 9, 9);
        BlockPos craneOrigin = MissionTemplatePlacer.computeOriginForMinCorner(
                craneMinCornerWorld, craneTpl.get().getSize(), craneWorldRot);
        PlacementResult crRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, craneTpl.get(), craneOrigin, craneWorldRot, snapshot, true);
        if (crRes != null) {
            int craneTrackMinY = craneOrigin.getY() + 3;
            for (BlockPos p : crRes.modifiedPositions()) {
                BlockState bs = level.getBlockState(p);
                if (!bs.isAir() && !bs.is(Blocks.WATER) && !isRiverIce(bs)) {
                    allPlaced.add(p);
                    if (p.getY() >= craneTrackMinY) {
                        craneBlocks.add(p);
                    }
                }
            }
        }
        buildPierCornerPilings(level, origin, rot, 12, 20, 0, 8, placement.waterY() - 2, snapshot, allPlaced);

        // 3. Slipway & Unfinished Vessel (12..28, 10..22)
        BlockPos slipOrigin = MissionTemplatePlacer.transformLocalPos(origin, 12, 0, 10, rot);
        PlacementResult slipRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, slipwayTpl.get(), slipOrigin, rot, snapshot, true);
        if (slipRes != null) modified.addAll(slipRes.modifiedPositions());
        buildPierCornerPilings(level, origin, rot, 12, 28, 10, 22, placement.waterY() - 2, snapshot, allPlaced);

        // 4. Storage Barge at chosen slot
        BlockPos bargeOrigin = MissionTemplatePlacer.transformLocalPos(origin, bx0, 0, bz0, rot);
        PlacementResult stRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, storageTpl.get(), bargeOrigin, rot, snapshot, true);
        if (stRes != null) modified.addAll(stRes.modifiedPositions());

        extractTargetsAndChests(level, modified, allPlaced, null, chestPositions, null,
                LOOT_SHIPYARD, level.getSeed() ^ origin.asLong());

        // 5. Connect Shipyard modules with 3-wide solid plank walkways at y=2 + clear gangplank threshold fences
        buildConnectingWalkway(level, origin, rot, 10, 12, 10, 12, snapshot, allPlaced);
        buildConnectingWalkway(level, origin, rot, 13, 15, 8, 10, snapshot, allPlaced);
        if (placement.bargeSlot() == 0) {
            buildConnectingWalkway(level, origin, rot, 18, 20, 22, 24, snapshot, allPlaced);
            clearWalkwayEntrance(level, origin, rot, 18, 20, 22, 24, snapshot);
        } else if (placement.bargeSlot() == 1) {
            buildConnectingWalkway(level, origin, rot, 28, 30, 15, 17, snapshot, allPlaced);
            clearWalkwayEntrance(level, origin, rot, 28, 30, 15, 17, snapshot);
        } else {
            buildConnectingWalkway(level, origin, rot, 4, 6, 14, 16, snapshot, allPlaced);
            clearWalkwayEntrance(level, origin, rot, 4, 6, 14, 16, snapshot);
        }

        // Tight per-module & walkway walkable bounds (no empty open water rectangles)
        List<BoundingBox> walkable = List.of(
                transformBox(origin, 0, 2, 6, 10, 12, 14, rot),
                transformBox(origin, 12, 2, 0, 20, 13, 8, rot),
                transformBox(origin, 12, 2, 10, 28, 11, 22, rot),
                transformBox(origin, 10, 2, 10, 12, 5, 12, rot),
                transformBox(origin, 13, 2, 8, 15, 5, 10, rot),
                transformBox(origin, bx0, 2, bz0 - 2, bx0 + 10, 6, bz0 + 6, rot)
        );

        float yaw = MissionTemplatePlacer.transformYaw(-90.0F, rot);
        List<GarrisonSpawn> spawns = List.of(
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 4, 3, 10, rot), 8.0D, yaw),
                new GarrisonSpawn("COMMANDER", MissionTemplatePlacer.transformLocalPos(origin, 5, 3, 12, rot), 8.0D, yaw),
                new GarrisonSpawn("CANNONEER", MissionTemplatePlacer.transformLocalPos(origin, 8, 8, 9, rot), 3.5D, yaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 9, 8, 11, rot), 3.5D, yaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 14, 3, 4, rot), 7.0D, yaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 18, 3, 6, rot), 7.0D, yaw),
                new GarrisonSpawn("ARMORED_ELITE", MissionTemplatePlacer.transformLocalPos(origin, 14, 3, 11, rot), 9.0D, yaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 20, 3, 11, rot), 9.0D, yaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, 25, 3, 11, rot), 7.0D, yaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 17, 4, 16, rot), 8.0D, yaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, 20, 3, 21, rot), 9.0D, yaw),
                new GarrisonSpawn("WARRIOR", MissionTemplatePlacer.transformLocalPos(origin, bx0 + 4, 3, bz0 + 5, rot), 7.0D, yaw),
                new GarrisonSpawn("MARKSMAN", MissionTemplatePlacer.transformLocalPos(origin, bx0 + 9, 3, bz0 + 3, rot), 6.0D, yaw)
        );

        return new ShipyardResult(origin, new ArrayList<>(allPlaced), craneBlocks, chestPositions, walkable, spawns, placement.dryLandBox());
    }

    // =========================================================================
    // Shared Modular Assembly & Post-Placement Helpers
    // =========================================================================
    private static boolean placeModularHull(
            ServerLevel level, BlockPos placeOrigin, Rotation rot, int midCount,
            StructureTemplate bow, StructureTemplate mid, StructureTemplate stern,
            MissionSiteSnapshot snapshot, Set<BlockPos> modifiedOut
    ) {
        int cursorX = 0;
        PlacementResult bRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, bow, MissionTemplatePlacer.transformLocalPos(placeOrigin, cursorX, 0, 0, rot), rot, snapshot, true);
        if (bRes == null) return false;
        modifiedOut.addAll(bRes.modifiedPositions());
        cursorX += 9;

        for (int i = 0; i < midCount; i++) {
            PlacementResult mRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                    level, mid, MissionTemplatePlacer.transformLocalPos(placeOrigin, cursorX, 0, 0, rot), rot, snapshot, true);
            if (mRes == null) return false;
            modifiedOut.addAll(mRes.modifiedPositions());
            cursorX += 7;
        }

        PlacementResult sRes = MissionTemplatePlacer.placeWaterSafeRotatedTemplateWithDiff(
                level, stern, MissionTemplatePlacer.transformLocalPos(placeOrigin, cursorX, 0, 0, rot), rot, snapshot, true);
        if (sRes == null) return false;
        modifiedOut.addAll(sRes.modifiedPositions());
        return true;
    }

    private static void dredgeAndClearHullAir(
            ServerLevel level,
            BlockPos origin,
            HullFootprintSpec spec,
            Rotation rot,
            int waterY,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        boolean[][] mask = spec.hullMask();
        for (int lx = 0; lx < spec.length(); lx++) {
            for (int lz = 0; lz < spec.width(); lz++) {
                if (!mask[lx][lz]) continue;
                BlockPos colBase = MissionTemplatePlacer.transformLocalPos(origin, lx, 0, lz, rot);
                if (!level.hasChunkAt(colBase)) continue;
                for (int wy = waterY - 1; wy <= waterY; wy++) {
                    BlockPos wp = new BlockPos(colBase.getX(), wy, colBase.getZ());
                    BlockState cur = level.getBlockState(wp);
                    if (!cur.is(Blocks.WATER) && !cur.isAir()
                            && SubregionWaterMap.isSafeNaturalModifiableBlock(cur, wp, null)) {
                        setSnapshotBlock(level, snapshot, wp, water, allPlaced);
                    }
                }
                for (int ay = 1; ay <= spec.height(); ay++) {
                    BlockPos ap = new BlockPos(colBase.getX(), waterY + ay, colBase.getZ());
                    BlockState cur = level.getBlockState(ap);
                    if (!cur.isAir() && SubregionWaterMap.isSafeNaturalModifiableBlock(cur, ap, null)) {
                        setSnapshotBlock(level, snapshot, ap, air, allPlaced);
                    }
                }
            }
        }
    }

    private static void clearAboveDeckRegion(
            ServerLevel level, BlockPos origin, Rotation rot,
            int x0, int x1, int z0, int z1, int yMin, int yMax,
            MissionSiteSnapshot snapshot, Set<BlockPos> allPlaced
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int lx = x0; lx <= x1; lx++) {
            for (int lz = z0; lz <= z1; lz++) {
                for (int ly = yMin; ly <= yMax; ly++) {
                    BlockPos p = MissionTemplatePlacer.transformLocalPos(origin, lx, ly, lz, rot);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState cur = level.getBlockState(p);
                    if (!cur.isAir() && !cur.is(Blocks.WATER)
                            && SubregionWaterMap.isSafeNaturalModifiableBlock(cur, p, null)) {
                        setSnapshotBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }
    }

    private static void setSnapshotBlock(
            ServerLevel level, MissionSiteSnapshot snapshot, BlockPos pos, BlockState state, Set<BlockPos> allPlaced
    ) {
        BlockPos imm = pos.immutable();
        if (snapshot != null) {
            snapshot.setBlock(level, imm, state, Block.UPDATE_CLIENTS);
        } else {
            level.setBlock(imm, state, Block.UPDATE_CLIENTS);
        }
        allPlaced.add(imm);
    }

    private static void placeProtectedBlock(
            ServerLevel level, MissionSiteSnapshot snapshot, BlockPos pos, BlockState state, Set<BlockPos> allPlaced
    ) {
        if (!level.hasChunkAt(pos)) return;
        BlockState cur = level.getBlockState(pos);
        if (!cur.isAir() && !SubregionWaterMap.isSafeNaturalModifiableBlock(cur, pos, null)) {
            return;
        }
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, pos, state, allPlaced);
    }

    private static void extractTargetsAndChests(
            ServerLevel level,
            Set<BlockPos> modifiedPositions,
            Set<BlockPos> allPlaced,
            List<BlockPos> cratesOut,
            List<BlockPos> chestsOut,
            List<BlockPos> doorsOut,
            ResourceKey<LootTable> lootTable,
            long lootSeed
    ) {
        for (BlockPos p : modifiedPositions) {
            if (!level.hasChunkAt(p)) continue;
            BlockState state = level.getBlockState(p);
            if (!state.isAir() && !state.is(Blocks.WATER) && !isRiverIce(state)) {
                allPlaced.add(p);
            }
            if (chestsOut != null && state.is(Blocks.CHEST) && lootTable != null) {
                ForestMissionStructures.assignChestLootTable(level, p, lootTable, lootSeed ^ (p.asLong() * 0x9E3779B97F4A7C15L));
                if (!chestsOut.contains(p)) {
                    chestsOut.add(p);
                }
            }
            if (cratesOut != null && state.is(WarfrontBlocks.AMMO_RACK.get())) {
                cratesOut.add(p);
            }
            if (doorsOut != null && state.is(Blocks.IRON_DOOR)
                    && state.hasProperty(DoorBlock.HALF)
                    && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
                doorsOut.add(p);
            }
        }
    }

    private static void buildPierCornerPilings(
            ServerLevel level, BlockPos origin, Rotation rot,
            int x0, int x1, int z0, int z1, int startY,
            MissionSiteSnapshot snapshot, Set<BlockPos> allPlaced
    ) {
        BlockState log = Blocks.DARK_OAK_LOG.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        int[][] corners = { { x0, z0 }, { x1, z0 }, { x0, z1 }, { x1, z1 } };
        for (int[] c : corners) {
            BlockPos p = MissionTemplatePlacer.transformLocalPos(origin, c[0], 0, c[1], rot);
            MissionTemplatePlacer.buildTowerFoundationColumn(level, p.getX(), p.getZ(), startY, cobble, log, allPlaced, snapshot);
        }
    }

    private static void buildConnectingWalkway(
            ServerLevel level, BlockPos origin, Rotation rot,
            int x0, int x1, int z0, int z1,
            MissionSiteSnapshot snapshot, Set<BlockPos> allPlaced
    ) {
        BlockState plank = Blocks.SPRUCE_PLANKS.defaultBlockState();
        BlockState trim = Blocks.DARK_OAK_PLANKS.defaultBlockState();
        for (int lx = x0; lx <= x1; lx++) {
            for (int lz = z0; lz <= z1; lz++) {
                BlockPos p = MissionTemplatePlacer.transformLocalPos(origin, lx, 2, lz, rot);
                if (!level.hasChunkAt(p)) continue;
                BlockState fill = (lx == x0 || lx == x1 || lz == z0 || lz == z1) ? trim : plank;
                placeProtectedBlock(level, snapshot, p, fill, allPlaced);
            }
        }
    }

    private static void clearWalkwayEntrance(
            ServerLevel level, BlockPos origin, Rotation rot,
            int x0, int x1, int z0, int z1,
            MissionSiteSnapshot snapshot
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int lx = x0; lx <= x1; lx++) {
            for (int lz = z0; lz <= z1; lz++) {
                for (int ly = 3; ly <= 4; ly++) {
                    BlockPos p = MissionTemplatePlacer.transformLocalPos(origin, lx, ly, lz, rot);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState cur = level.getBlockState(p);
                    if (!cur.isAir() && (cur.getBlock() instanceof net.minecraft.world.level.block.FenceBlock
                            || cur.is(Blocks.LANTERN)
                            || SubregionWaterMap.isSafeNaturalModifiableBlock(cur, p, null))) {
                        if (snapshot != null) {
                            snapshot.setBlock(level, p, air, Block.UPDATE_CLIENTS);
                        } else {
                            level.setBlock(p, air, Block.UPDATE_CLIENTS);
                        }
                    }
                }
            }
        }
    }

    private static Rotation composeRotation(Rotation a, Rotation b) {
        int idx = (a.ordinal() + b.ordinal()) & 3;
        return Rotation.values()[idx];
    }

    private static BlockPos transformSubBoxMinCorner(
            BlockPos compositeOrigin, Rotation compositeRot, int subX, int subZ, int subW, int subD
    ) {
        BlockPos c1 = MissionTemplatePlacer.transformLocalPos(compositeOrigin, subX, 0, subZ, compositeRot);
        BlockPos c2 = MissionTemplatePlacer.transformLocalPos(compositeOrigin, subX + subW - 1, 0, subZ + subD - 1, compositeRot);
        return new BlockPos(Math.min(c1.getX(), c2.getX()), compositeOrigin.getY(), Math.min(c1.getZ(), c2.getZ()));
    }

    public static BoundingBox transformBox(
            BlockPos origin, int lx0, int ly0, int lz0, int lx1, int ly1, int lz1, Rotation rot
    ) {
        BlockPos[] bounds = MissionTemplatePlacer.transformLocalBounds(
                origin, new BlockPos(lx0, ly0, lz0), new BlockPos(lx1, ly1, lz1), rot);
        return BoundingBox.fromCorners(bounds[0], bounds[1]);
    }

    private static boolean isRiverIce(BlockState state) {
        return state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE) || state.is(Blocks.PACKED_ICE);
    }
}
