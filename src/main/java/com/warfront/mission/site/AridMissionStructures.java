package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import com.warfront.mission.site.MissionTemplatePlacer.GenericStructureResult;
import com.warfront.region.terrain.RegionBiomeCache;
import com.warfront.region.terrain.TerrainClassifier;
import com.warfront.region.terrain.TerrainType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Structure builder for Arid Wastes & Canyons (Desert & Badlands) tactical sites.
 * Resolves the authoritative Desert vs. Badlands variant per subregion majority biome.
 */
public final class AridMissionStructures {

    private AridMissionStructures() {
    }

    public enum AridBiomeStyle {
        DESERT,
        BADLANDS
    }

    public static final ResourceKey<LootTable> LOOT_ARID_ROAD_CHECKPOINT_DESERT = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/arid_road_checkpoint_desert"));
    public static final ResourceKey<LootTable> LOOT_ARID_ROAD_CHECKPOINT_BADLANDS = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/arid_road_checkpoint_badlands"));
    public static final ResourceKey<LootTable> LOOT_ARID_WATER_WELLS = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/arid_water_wells_loot"));
    public static final ResourceKey<LootTable> LOOT_ARID_BALLISTA_BATTERY_FOOD = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/arid_ballista_battery_food"));
    public static final ResourceKey<LootTable> LOOT_ARID_BALLISTA_BATTERY_WEAPONS = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/arid_ballista_battery_weapons"));
    public static final ResourceKey<LootTable> LOOT_ARID_BALLISTA_BATTERY_TOWER = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/arid_ballista_battery_tower"));
    public static final ResourceKey<LootTable> LOOT_ARID_EXCAVATION_ORES = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/arid_excavation_ores"));

    private static final ResourceLocation CHECKPOINT_DESERT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_road_checkpoint_desert");
    private static final ResourceLocation CHECKPOINT_BADLANDS_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_road_checkpoint_badlands");
    private static final ResourceLocation WELLS_STABLE_DESERT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_water_wells_stable_desert");
    private static final ResourceLocation WELLS_STABLE_BADLANDS_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_water_wells_stable_badlands");
    private static final ResourceLocation WELLS_PAVILION_DESERT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_water_wells_pavilion_desert");
    private static final ResourceLocation WELLS_PAVILION_BADLANDS_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_water_wells_pavilion_badlands");
    private static final ResourceLocation BALLISTA_BATTERY_DESERT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_ballista_battery_desert");
    private static final ResourceLocation BALLISTA_BATTERY_BADLANDS_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_ballista_battery_badlands");
    private static final ResourceLocation EXCAVATION_SITE_DESERT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_excavation_site_desert");
    private static final ResourceLocation EXCAVATION_SITE_BADLANDS_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_excavation_site_badlands");
    private static final ResourceLocation EXCAVATION_PIT_DESERT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_excavation_pit_desert");
    private static final ResourceLocation EXCAVATION_PIT_BADLANDS_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "arid/arid_excavation_pit_badlands");

    public record ExcavationSiteResult(
            BlockPos anchor,
            AridBiomeStyle style,
            List<BlockPos> rewardChestPositions,
            BlockPos commanderSpawn,
            List<BlockPos> eliteSpawns,
            List<BlockPos> warriorSpawns,
            List<BlockPos> wallMarksmanSpawns,
            List<BlockPos> gateCannoneerSpawns,
            List<BlockPos> gateRapidbowSpawns,
            BlockPos convoyCartPos,
            BlockPos westGateInsidePos,
            BlockPos westGateOutsidePos,
            List<BlockPos> allStructureBlocks
    ) {}

    public record BallistaBatteryResult(
            BlockPos anchor,
            AridBiomeStyle style,
            List<BlockPos> ballistaPositions,
            List<BlockPos> rewardChestPositions,
            List<BlockPos> eliteSpawns,
            BlockPos commanderSpawn,
            List<BlockPos> warriorSpawns,
            List<BlockPos> wallMarksmanSpawns,
            BlockPos gateCannoneerSpawn,
            List<BlockPos> towerBaseWarriorSpawns,
            List<BlockPos> towerUpperMarksmanSpawns,
            List<BlockPos> allStructureBlocks
    ) {}

    public static final int WELLS_HUB_HALF = 6;
    public static final Vec3i WELLS_STABLE_SIZE = new Vec3i(22, 11, 10);
    public static final Vec3i WELLS_PAVILION_SIZE = new Vec3i(13, 16, 13);

    public record WaterWellsLayout(
            BlockPos centerGround,
            Direction stableSlot,
            int stableGroundY,
            Rotation stableRotation,
            BlockPos stableMinCorner,
            BlockPos stablePlaceOrigin,
            Vec3i stableRotatedSize,
            Direction wellSlot,
            int wellGroundY,
            BlockPos wellMinSurface,
            BlockPos wellOrigin
    ) {}

    public record WaterWellsResult(
            BlockPos anchor,
            AridBiomeStyle style,
            WaterWellsLayout layout,
            List<BlockPos> wellDestructibleBlocks,
            List<BlockPos> rewardChestPositions,
            List<BlockPos> wellCornerWarriorSpawns,
            List<BlockPos> stableFrontMarksmanSpawns,
            float stableFacingYaw,
            List<BlockPos> towerRoofScoutCorners,
            BlockPos towerRoofCenter,
            List<BlockPos> camelSpawns,
            List<BlockPos> allStructureBlocks
    ) {}

    public record RoadCheckpointResult(
            BlockPos anchor,
            AridBiomeStyle style,
            List<BlockPos> chestPositions,
            List<BlockPos> roofMarksmanSpawns,
            List<BlockPos> hutWindowMarksmanSpawns,
            List<BlockPos> pathMarksmanSpawns,
            List<BlockPos> groundWarriorSpawns,
            BlockPos westApproachPos,
            BlockPos eastApproachPos,
            List<BlockPos> allStructureBlocks
    ) {}

    public static boolean isBadlandsMissionProfile(TerrainClassifier.SubRegionMissionProfile profile) {
        if (profile == null) {
            return false;
        }
        if (profile.primary() == TerrainType.BADLANDS) {
            return true;
        }
        if (profile.primary() == TerrainType.DESERT) {
            return false;
        }
        return profile.secondary() == TerrainType.BADLANDS;
    }

    public static AridBiomeStyle resolveAridStyle(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            BlockPos anchor
    ) {
        if (level != null) {
            TerrainClassifier.SubRegionMissionProfile profile =
                    TerrainClassifier.getSubRegionMissionProfile(level, regionX, regionZ, subX, subZ);
            if (isBadlandsMissionProfile(profile)) {
                return AridBiomeStyle.BADLANDS;
            }
            if (profile.primary() == TerrainType.DESERT || profile.secondary() == TerrainType.DESERT) {
                return AridBiomeStyle.DESERT;
            }
            if (anchor != null) {
                TerrainType anchorTerrain = TerrainType.fromBiome(
                        RegionBiomeCache.sampleSurfaceBiomeAtBlock(level, anchor.getX(), anchor.getZ()));
                if (anchorTerrain == TerrainType.BADLANDS) {
                    return AridBiomeStyle.BADLANDS;
                }
            }
        }
        return AridBiomeStyle.DESERT;
    }

    public static GenericStructureResult buildDesertRoadCheckpoint(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            BlockPos anchor,
            MissionSiteSnapshot snapshot
    ) {
        RoadCheckpointResult detailed = buildDesertRoadCheckpointDetailed(
                level, regionX, regionZ, subX, subZ, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), List.of());
    }

    /**
     * Builds Mission 4.1 Desert / Badlands Road Checkpoint:
     * - Places 2 identical multi-tiered checkpoint huts facing each other across a striped road corridor.
     * - Selects Desert (sandstone/granite trim) or Badlands (red sandstone/terracotta) from subregion majority biome.
     * - Encloses the road courtyard with flanking checkpoint walls leaving 5-block-wide open passages at both ends.
     * - Grounds perimeter foundations and assigns biome-matched sandstone/red-sandstone/terracotta/cactus chest loot.
     */
    public static RoadCheckpointResult buildDesertRoadCheckpointDetailed(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            BlockPos anchor,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> chestPositions = new ArrayList<>();

        AridBiomeStyle style = resolveAridStyle(level, regionX, regionZ, subX, subZ, anchor);
        ResourceLocation templateId = (style == AridBiomeStyle.BADLANDS)
                ? CHECKPOINT_BADLANDS_TEMPLATE
                : CHECKPOINT_DESERT_TEMPLATE;
        ResourceKey<LootTable> lootTable = (style == AridBiomeStyle.BADLANDS)
                ? LOOT_ARID_ROAD_CHECKPOINT_BADLANDS
                : LOOT_ARID_ROAD_CHECKPOINT_DESERT;

        int bx = anchor.getX();
        int groundY = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState foundationDeep = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_SANDSTONE.defaultBlockState()
                : Blocks.SANDSTONE.defaultBlockState();
        BlockState foundationTop = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_TERRACOTTA.defaultBlockState()
                : Blocks.POLISHED_GRANITE.defaultBlockState();

        // 1. Clear surface cacti, dead bushes, and scrub across the checkpoint footprint
        for (int x = -12; x <= 12; x++) {
            for (int z = -15; z <= 15; z++) {
                for (int y = 0; y <= 18; y++) {
                    BlockPos p = new BlockPos(bx + x, groundY + y, bz + z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState existing = level.getBlockState(p);
                    if (existing.isAir()) continue;
                    if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, templateId);
        if (templateOpt.isEmpty()) {
            return new RoadCheckpointResult(
                    anchor, style, chestPositions,
                    List.of(anchor.offset(1, 9, -9), anchor.offset(-1, 9, 9)),
                    List.of(anchor.offset(1, 5, -9), anchor.offset(-1, 5, 9)),
                    List.of(anchor.offset(-4, 1, -1), anchor.offset(4, 1, 1)),
                    List.of(anchor, anchor.offset(-2, 0, 2), anchor.offset(2, 0, -2)),
                    anchor.offset(-18, 0, 0),
                    anchor.offset(18, 0, 0),
                    new ArrayList<>(allPlaced)
            );
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize(); // 13x10x11 (Desert) / 13x11x11 (Badlands)

        // 2. Place twin identical multi-tiered huts symmetrically facing each other across bz-3..bz+3
        BlockPos northMin = new BlockPos(bx - 6, groundY, bz - 13);
        BlockPos northOrigin = MissionTemplatePlacer.computeOriginForMinCorner(northMin, size, Rotation.NONE);
        BoundingBox northBox = MissionTemplatePlacer.placeRotatedTemplate(
                level, template, northOrigin, Rotation.NONE, snapshot, true);

        BlockPos southMin = new BlockPos(bx - 6, groundY, bz + 3);
        BlockPos southOrigin = MissionTemplatePlacer.computeOriginForMinCorner(southMin, size, Rotation.CLOCKWISE_180);
        BoundingBox southBox = MissionTemplatePlacer.placeRotatedTemplate(
                level, template, southOrigin, Rotation.CLOCKWISE_180, snapshot, true);

        Set<BlockPos> hutBlocks = new LinkedHashSet<>();
        long lootSeedBase = level.getSeed() ^ ((long) bx * 341873128712L) ^ ((long) bz * 132897987541L);
        if (northBox != null) {
            processGuardhouseBox(level, northBox, groundY, foundationDeep, foundationTop, lootTable, lootSeedBase, snapshot, allPlaced, hutBlocks, chestPositions);
        }
        if (southBox != null) {
            processGuardhouseBox(level, southBox, groundY, foundationDeep, foundationTop, lootTable, lootSeedBase, snapshot, allPlaced, hutBlocks, chestPositions);
        }

        // 3. Build concept-art striped road corridor, 1-block courtyard infill, aligned perimeter walls & stair-stepped ends
        buildCheckpointCourtyardAndRoad(level, bx, groundY, bz, style, foundationDeep, snapshot, allPlaced, hutBlocks);

        List<BlockPos> roofMarksmanSpawns = List.of(
                new BlockPos(bx + 1, groundY + 9, bz - 9).immutable(),
                new BlockPos(bx - 1, groundY + 9, bz + 9).immutable()
        );
        List<BlockPos> hutWindowMarksmanSpawns = List.of(
                new BlockPos(bx + 1, groundY + 5, bz - 9).immutable(),
                new BlockPos(bx - 1, groundY + 5, bz + 9).immutable()
        );
        List<BlockPos> pathMarksmanSpawns = List.of(
                new BlockPos(bx - 4, groundY + 1, bz - 1).immutable(),
                new BlockPos(bx + 4, groundY + 1, bz + 1).immutable()
        );
        List<BlockPos> groundWarriorSpawns = List.of(
                new BlockPos(bx, groundY + 1, bz).immutable(),
                new BlockPos(bx - 2, groundY + 1, bz + 2).immutable(),
                new BlockPos(bx + 2, groundY + 1, bz - 2).immutable()
        );
        BlockPos westApproachPos = new BlockPos(bx - 18, groundY + 1, bz).immutable();
        BlockPos eastApproachPos = new BlockPos(bx + 18, groundY + 1, bz).immutable();

        return new RoadCheckpointResult(
                anchor,
                style,
                chestPositions,
                roofMarksmanSpawns,
                hutWindowMarksmanSpawns,
                pathMarksmanSpawns,
                groundWarriorSpawns,
                westApproachPos,
                eastApproachPos,
                new ArrayList<>(allPlaced)
        );
    }

    private static void processGuardhouseBox(
            ServerLevel level,
            BoundingBox box,
            int groundY,
            BlockState foundationDeep,
            BlockState foundationTop,
            ResourceKey<LootTable> lootTable,
            long lootSeedBase,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            Set<BlockPos> hutBlocks,
            List<BlockPos> chestPositions
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int y = box.minY(); y <= box.maxY(); y++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState state = level.getBlockState(p);
                    if (state.isAir()) continue;

                    BlockPos imm = p.immutable();
                    allPlaced.add(imm);
                    hutBlocks.add(imm);
                    if (snapshot != null) {
                        snapshot.recordOriginalState(imm, air);
                    }

                    if (y == groundY) {
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, imm.getX(), imm.getZ(), groundY - 1, foundationDeep, foundationTop, allPlaced, snapshot);
                    }

                    if (state.is(Blocks.CHEST)) {
                        chestPositions.add(imm);
                        ForestMissionStructures.assignChestLootTable(
                                level, imm, lootTable, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                    }
                }
            }
        }
    }

    private static void buildCheckpointCourtyardAndRoad(
            ServerLevel level,
            int bx,
            int groundY,
            int bz,
            AridBiomeStyle style,
            BlockState foundationDeep,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            Set<BlockPos> hutBlocks
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState roadCenter = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.SMOOTH_RED_SANDSTONE.defaultBlockState()
                : Blocks.SMOOTH_SANDSTONE.defaultBlockState();
        BlockState roadDust = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_SANDSTONE.defaultBlockState()
                : Blocks.SANDSTONE.defaultBlockState();
        BlockState roadTrim = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.TERRACOTTA.defaultBlockState()
                : Blocks.CUT_SANDSTONE.defaultBlockState();

        BlockState wallBase = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.CUT_RED_SANDSTONE.defaultBlockState()
                : Blocks.CUT_SANDSTONE.defaultBlockState();
        BlockState wallBody = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_SANDSTONE.defaultBlockState()
                : Blocks.SANDSTONE.defaultBlockState();
        BlockState wallTrim = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_TERRACOTTA.defaultBlockState()
                : Blocks.POLISHED_GRANITE.defaultBlockState();
        BlockState wallCoping = ((style == AridBiomeStyle.BADLANDS)
                ? Blocks.SMOOTH_RED_SANDSTONE_SLAB.defaultBlockState()
                : Blocks.SMOOTH_SANDSTONE_SLAB.defaultBlockState())
                .setValue(SlabBlock.TYPE, SlabType.BOTTOM);

        // 1. Clean open striped road & courtyard apron between the two facing huts (strictly 1-block infill)
        for (int dx = -11; dx <= 11; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                int wx = bx + dx;
                int wz = bz + dz;
                if (!level.hasChunkAt(new BlockPos(wx, groundY, wz))) continue;

                // Clear walk corridor above road/apron without touching any placed hut blocks
                for (int cy = 1; cy <= 3; cy++) {
                    BlockPos up = new BlockPos(wx, groundY + cy, wz);
                    if (!hutBlocks.contains(up) && !level.getBlockState(up).isAir()) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, up, air, allPlaced);
                    }
                }

                BlockPos floorPos = new BlockPos(wx, groundY, wz);
                if (hutBlocks.contains(floorPos)) {
                    continue;
                }

                BlockState floorState;
                if (Math.abs(dz) <= 1) {
                    floorState = (Math.abs(dx + dz) % 5 == 0) ? roadDust : roadCenter;
                } else if (Math.abs(dz) == 2) {
                    floorState = roadTrim;
                } else {
                    floorState = roadDust;
                }

                placeOneBlockInfill(level, wx, groundY, wz, floorState, foundationDeep, snapshot, allPlaced);
            }
        }

        // 1b. Extend 1-block courtyard infill between the houses and the outer North-South walls
        for (int dx = -7; dx <= 7; dx++) {
            for (int dz = -11; dz <= 11; dz++) {
                if (Math.abs(dz) <= 3) {
                    continue;
                }
                int wx = bx + dx;
                int wz = bz + dz;
                BlockPos floorPos = new BlockPos(wx, groundY, wz);
                if (!level.hasChunkAt(floorPos)) continue;
                if (hutBlocks.contains(floorPos) || hutBlocks.contains(new BlockPos(wx, groundY + 1, wz))) {
                    continue;
                }
                for (int cy = 1; cy <= 3; cy++) {
                    BlockPos up = new BlockPos(wx, groundY + cy, wz);
                    if (!hutBlocks.contains(up) && !level.getBlockState(up).isAir()) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, up, air, allPlaced);
                    }
                }
                placeOneBlockInfill(level, wx, groundY, wz, roadDust, foundationDeep, snapshot, allPlaced);
            }
        }

        // 2. Two flanking checkpoint courtyard walls aligned to the back sides of both buildings (dz = +/-12)
        // Keeps 5-block center road passages open (dz = -2..2).
        for (int dz = -12; dz <= -3; dz++) {
            placeCheckpointWallColumn(level, bx - 8, groundY, bz + dz, wallTrim, wallBase, wallBody, wallCoping, foundationDeep, snapshot, allPlaced, hutBlocks);
            placeCheckpointWallColumn(level, bx + 8, groundY, bz + dz, wallTrim, wallBase, wallBody, wallCoping, foundationDeep, snapshot, allPlaced, hutBlocks);
        }
        for (int dz = 3; dz <= 12; dz++) {
            placeCheckpointWallColumn(level, bx - 8, groundY, bz + dz, wallTrim, wallBase, wallBody, wallCoping, foundationDeep, snapshot, allPlaced, hutBlocks);
            placeCheckpointWallColumn(level, bx + 8, groundY, bz + dz, wallTrim, wallBase, wallBody, wallCoping, foundationDeep, snapshot, allPlaced, hutBlocks);
        }
        // West returns along back outer walls (dz = -12 & dz = +12) marching inward until meeting hut blocks
        for (int dx = -7; dx <= -1; dx++) {
            if (hutBlocks.contains(new BlockPos(bx + dx, groundY + 1, bz - 12))) break;
            placeCheckpointWallColumn(level, bx + dx, groundY, bz - 12, wallTrim, wallBase, wallBody, wallCoping, foundationDeep, snapshot, allPlaced, hutBlocks);
        }
        for (int dx = -7; dx <= 0; dx++) {
            if (hutBlocks.contains(new BlockPos(bx + dx, groundY + 1, bz + 12))) break;
            placeCheckpointWallColumn(level, bx + dx, groundY, bz + 12, wallTrim, wallBase, wallBody, wallCoping, foundationDeep, snapshot, allPlaced, hutBlocks);
        }
        // East returns along back outer walls (dz = -12 & dz = +12) marching inward until meeting hut blocks
        for (int dx = 7; dx >= 0; dx--) {
            if (hutBlocks.contains(new BlockPos(bx + dx, groundY + 1, bz - 12))) break;
            placeCheckpointWallColumn(level, bx + dx, groundY, bz - 12, wallTrim, wallBase, wallBody, wallCoping, foundationDeep, snapshot, allPlaced, hutBlocks);
        }
        for (int dx = 7; dx >= 0; dx--) {
            if (hutBlocks.contains(new BlockPos(bx + dx, groundY + 1, bz + 12))) break;
            placeCheckpointWallColumn(level, bx + dx, groundY, bz + 12, wallTrim, wallBase, wallBody, wallCoping, foundationDeep, snapshot, allPlaced, hutBlocks);
        }

        // 3. Adaptive stair-stepped road transitions at both ends (West dx=-11 outward, East dx=+11 outward)
        buildRoadEndStairTransition(level, bx - 11, -1, groundY, bz, style, foundationDeep, snapshot, allPlaced);
        buildRoadEndStairTransition(level, bx + 11, 1, groundY, bz, style, foundationDeep, snapshot, allPlaced);
    }

    private static void placeOneBlockInfill(
            ServerLevel level,
            int wx,
            int groundY,
            int wz,
            BlockState topState,
            BlockState beddingState,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, groundY, wz), topState, allPlaced);
        BlockPos below = new BlockPos(wx, groundY - 1, wz);
        if (level.hasChunkAt(below)) {
            BlockState existingBelow = level.getBlockState(below);
            if (existingBelow.isAir() || existingBelow.liquid() || !existingBelow.blocksMotion()) {
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, below, beddingState, allPlaced);
            }
        }
    }

    private static void buildRoadEndStairTransition(
            ServerLevel level,
            int endX,
            int dirX,
            int groundY,
            int bz,
            AridBiomeStyle style,
            BlockState beddingState,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        int sampleX = endX + dirX;
        int[] samples = new int[5];
        int valid = 0;
        for (int dz = -2; dz <= 2; dz++) {
            int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, sampleX, bz + dz);
            if (surfY != Integer.MIN_VALUE) {
                samples[valid++] = surfY - 1;
            }
        }
        if (valid == 0) {
            return;
        }
        Arrays.sort(samples, 0, valid);
        int nextGroundY = samples[valid / 2];
        int delta = nextGroundY - groundY;
        if (Math.abs(delta) < 2) {
            return;
        }

        int steps = Math.min(3, Math.abs(delta));
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState baseStair = ((style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_SANDSTONE_STAIRS.defaultBlockState()
                : Blocks.SANDSTONE_STAIRS.defaultBlockState())
                .setValue(StairBlock.HALF, Half.BOTTOM);

        if (delta >= 2) {
            Direction stairFacing = (dirX < 0) ? Direction.WEST : Direction.EAST;
            BlockState stairState = baseStair.setValue(StairBlock.FACING, stairFacing);
            for (int step = 1; step <= steps; step++) {
                int stepX = endX + (dirX * step);
                int stepY = groundY + step;
                for (int dz = -2; dz <= 2; dz++) {
                    int wz = bz + dz;
                    if (!level.hasChunkAt(new BlockPos(stepX, stepY, wz))) continue;
                    placeOneBlockInfill(level, stepX, stepY, wz, stairState, beddingState, snapshot, allPlaced);
                    for (int cy = 1; cy <= 3; cy++) {
                        BlockPos up = new BlockPos(stepX, stepY + cy, wz);
                        if (!level.getBlockState(up).isAir()) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, up, air, allPlaced);
                        }
                    }
                }
            }
        } else {
            Direction stairFacing = (dirX < 0) ? Direction.EAST : Direction.WEST;
            BlockState stairState = baseStair.setValue(StairBlock.FACING, stairFacing);
            for (int step = 1; step <= steps; step++) {
                int stepX = endX + (dirX * step);
                int stepY = groundY - step + 1;
                for (int dz = -2; dz <= 2; dz++) {
                    int wz = bz + dz;
                    if (!level.hasChunkAt(new BlockPos(stepX, stepY, wz))) continue;
                    placeOneBlockInfill(level, stepX, stepY, wz, stairState, beddingState, snapshot, allPlaced);
                    for (int cy = 1; cy <= 3; cy++) {
                        BlockPos up = new BlockPos(stepX, stepY + cy, wz);
                        if (!level.getBlockState(up).isAir()) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, up, air, allPlaced);
                        }
                    }
                }
            }
        }
    }

    private static void placeCheckpointWallColumn(
            ServerLevel level,
            int wx,
            int groundY,
            int wz,
            BlockState wallTrim,
            BlockState wallBase,
            BlockState wallBody,
            BlockState wallCoping,
            BlockState foundationDeep,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            Set<BlockPos> hutBlocks
    ) {
        BlockPos basePos = new BlockPos(wx, groundY, wz);
        if (!level.hasChunkAt(basePos) || hutBlocks.contains(basePos) || hutBlocks.contains(new BlockPos(wx, groundY + 1, wz))) {
            return;
        }
        MissionTemplatePlacer.buildTowerFoundationColumn(
                level, wx, wz, groundY - 1, foundationDeep, wallBase, allPlaced, snapshot);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, basePos, wallTrim, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, groundY + 1, wz), wallBase, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, groundY + 2, wz), wallBody, allPlaced);
        MissionTemplatePlacer.placeStructureBlock(level, snapshot, new BlockPos(wx, groundY + 3, wz), wallCoping, allPlaced);
    }

    /**
     * Computes exact rotated origins at each structure's independent natural terrain elevation
     * from {@link MissionSiteAnchorResolver.CrossSitePlacement}: the asymmetrical Camel Stable rotates
     * inward toward the center plaza, while the symmetrical Water Well stays unrotated.
     */
    public static WaterWellsLayout computeWaterWellsLayout(MissionSiteAnchorResolver.CrossSitePlacement placement) {
        BlockPos centerGround = placement.centerGround();
        int cx = centerGround.getX();
        int cz = centerGround.getZ();

        Direction stableSlot = placement.slotA();
        int stableGroundY = placement.groundYA();
        Direction wellSlot = placement.slotB();
        int wellGroundY = placement.groundYB();

        // Camel Stable & Guard Tower native front faces SOUTH
        Rotation stableRot = MissionTemplatePlacer.rotationBetween(Direction.SOUTH, stableSlot.getOpposite());
        Vec3i stableRotSize = MissionTemplatePlacer.rotatedSize(WELLS_STABLE_SIZE, stableRot);
        BlockPos stableMin = MissionTemplatePlacer.computeCrossSlotMinCorner(
                new BlockPos(cx, stableGroundY, cz), stableSlot, stableRotSize.getX(), stableRotSize.getZ(), WELLS_HUB_HALF);
        BlockPos stableOrigin = MissionTemplatePlacer.computeOriginForMinCorner(stableMin, WELLS_STABLE_SIZE, stableRot);

        // Water Well Pavilion (13x16x13) is 4-way symmetrical -> keep unrotated (Rotation.NONE), sunken 3 blocks
        BlockPos wellMinSurface = MissionTemplatePlacer.computeCrossSlotMinCorner(
                new BlockPos(cx, wellGroundY, cz), wellSlot, WELLS_PAVILION_SIZE.getX(), WELLS_PAVILION_SIZE.getZ(), WELLS_HUB_HALF);
        BlockPos wellOrigin = wellMinSurface.below(3);

        return new WaterWellsLayout(
                centerGround,
                stableSlot, stableGroundY, stableRot, stableMin, stableOrigin, stableRotSize,
                wellSlot, wellGroundY, wellMinSurface, wellOrigin
        );
    }

    /**
     * Builds Mission 4.2 Desert / Badlands Water Wells (DESERT_WATER_WELLS):
     * - Places the Camel Stable & Guard Tower (22x11x10, rotated inward) and symmetrical open-arch
     *   Water Well Pavilion (13x16x13, sunken 3 blocks) at their independent terrain elevations.
     * - Paints the biome-matched connecting path strictly over existing terrain (zero stairs/pillars).
     */
    public static WaterWellsResult buildDesertWaterWellsDetailed(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            MissionSiteAnchorResolver.CrossSitePlacement placement,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> protectedBlocks = new LinkedHashSet<>();
        List<BlockPos> wellDestructibleBlocks = new ArrayList<>();

        BlockPos centerGround = placement.centerGround();
        BlockPos anchor = centerGround.above();
        AridBiomeStyle style = resolveAridStyle(level, regionX, regionZ, subX, subZ, anchor);
        ResourceLocation stableTemplateId = (style == AridBiomeStyle.BADLANDS)
                ? WELLS_STABLE_BADLANDS_TEMPLATE
                : WELLS_STABLE_DESERT_TEMPLATE;
        ResourceLocation wellTemplateId = (style == AridBiomeStyle.BADLANDS)
                ? WELLS_PAVILION_BADLANDS_TEMPLATE
                : WELLS_PAVILION_DESERT_TEMPLATE;

        WaterWellsLayout layout = computeWaterWellsLayout(placement);
        int bx = anchor.getX();
        int bz = anchor.getZ();
        int stableGroundY = layout.stableGroundY();
        int wellGroundY = layout.wellGroundY();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState foundationDeep = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_SANDSTONE.defaultBlockState()
                : Blocks.SANDSTONE.defaultBlockState();
        BlockState foundationTop = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_TERRACOTTA.defaultBlockState()
                : Blocks.CUT_SANDSTONE.defaultBlockState();
        BlockState pathPrimary = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.COARSE_DIRT.defaultBlockState()
                : Blocks.PACKED_MUD.defaultBlockState();
        BlockState pathEdge = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_SANDSTONE.defaultBlockState()
                : Blocks.SMOOTH_SANDSTONE.defaultBlockState();
        BlockState pathRare = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.PACKED_MUD.defaultBlockState()
                : Blocks.SANDSTONE.defaultBlockState();

        // 1. Clear ignorable surface cacti, bushes, and scrub across both independent footprints
        clearIgnorableInBox(level, layout.stableMinCorner(),
                layout.stableRotatedSize().getX(), WELLS_STABLE_SIZE.getY() + 2, layout.stableRotatedSize().getZ(),
                snapshot, allPlaced);
        clearIgnorableInBox(level, layout.wellMinSurface(),
                WELLS_PAVILION_SIZE.getX(), WELLS_PAVILION_SIZE.getY(), WELLS_PAVILION_SIZE.getZ(),
                snapshot, allPlaced);

        BlockPos stableOrigin = layout.stablePlaceOrigin();
        Rotation stableRot = layout.stableRotation();
        BlockPos wellOrigin = layout.wellOrigin();
        List<BlockPos> rewardChestPositions = new ArrayList<>();

        Optional<StructureTemplate> stableOpt = MissionTemplatePlacer.loadTemplate(level, stableTemplateId);
        Optional<StructureTemplate> wellOpt = MissionTemplatePlacer.loadTemplate(level, wellTemplateId);

        long lootSeedBase = level.getSeed() ^ ((long) bx * 341873128712L) ^ ((long) bz * 132897987541L);
        if (stableOpt.isPresent()) {
            BoundingBox stableBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, stableOpt.get(), stableOrigin, stableRot, snapshot, true);
            if (stableBox != null) {
                for (int x = stableBox.minX(); x <= stableBox.maxX(); x++) {
                    for (int y = stableBox.minY(); y <= stableBox.maxY(); y++) {
                        for (int z = stableBox.minZ(); z <= stableBox.maxZ(); z++) {
                            BlockPos p = new BlockPos(x, y, z);
                            if (!level.hasChunkAt(p)) continue;
                            BlockState state = level.getBlockState(p);
                            if (state.isAir()) continue;
                            BlockPos imm = p.immutable();
                            allPlaced.add(imm);
                            protectedBlocks.add(imm);
                            if (snapshot != null) {
                                snapshot.recordOriginalState(imm, air);
                            }
                            if (y == stableGroundY) {
                                MissionTemplatePlacer.buildTowerFoundationColumn(
                                        level, imm.getX(), imm.getZ(), stableGroundY - 1, foundationDeep, foundationTop, allPlaced, snapshot);
                            }
                            if (state.is(Blocks.CHEST)) {
                                rewardChestPositions.add(imm);
                                ForestMissionStructures.assignChestLootTable(
                                        level, imm, LOOT_ARID_WATER_WELLS, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                            }
                        }
                    }
                }
            }
        }

        if (wellOpt.isPresent()) {
            BoundingBox wellBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, wellOpt.get(), wellOrigin, Rotation.NONE, snapshot, true);
            if (wellBox != null) {
                for (int x = wellBox.minX(); x <= wellBox.maxX(); x++) {
                    for (int y = wellBox.minY(); y <= wellBox.maxY(); y++) {
                        for (int z = wellBox.minZ(); z <= wellBox.maxZ(); z++) {
                            int localX = x - wellOrigin.getX();
                            int localY = y - wellOrigin.getY();
                            int localZ = z - wellOrigin.getZ();
                            boolean inWellShaftFootprint = (localX >= 4 && localX <= 8 && localZ >= 4 && localZ <= 8);
                            if (localY < 3 && !inWellShaftFootprint) {
                                continue;
                            }
                            BlockPos p = new BlockPos(x, y, z);
                            if (!level.hasChunkAt(p)) continue;
                            BlockState state = level.getBlockState(p);
                            if (state.isAir()) continue;
                            BlockPos imm = p.immutable();
                            allPlaced.add(imm);
                            protectedBlocks.add(imm);
                            if (snapshot != null) {
                                snapshot.recordOriginalState(imm, air);
                            }
                            if (y == wellGroundY && !inWellShaftFootprint) {
                                MissionTemplatePlacer.buildTowerFoundationColumn(
                                        level, imm.getX(), imm.getZ(), wellGroundY - 1, foundationDeep, foundationTop, allPlaced, snapshot);
                            }
                            if (y == wellOrigin.getY() && inWellShaftFootprint) {
                                MissionTemplatePlacer.buildTowerFoundationColumn(
                                        level, imm.getX(), imm.getZ(), wellOrigin.getY() - 1, foundationDeep, foundationDeep, allPlaced, snapshot);
                            }
                            if (y >= wellGroundY && !state.is(Blocks.WATER) && state.getFluidState().isEmpty()) {
                                wellDestructibleBlocks.add(imm);
                            }
                        }
                    }
                }
            }
        }

        // Biome-matched terrain-only path linking center junction to rotated Camel Stable & Water Well arch
        BlockPos stableEntryGround = MissionTemplatePlacer.transformLocalPos(stableOrigin, 9, 0, 9, stableRot);
        BlockPos wellEntryGround = switch (layout.wellSlot()) {
            case NORTH -> wellOrigin.offset(6, 3, 12);
            case SOUTH -> wellOrigin.offset(6, 3, 0);
            case WEST -> wellOrigin.offset(12, 3, 6);
            default -> wellOrigin.offset(0, 3, 6);
        };
        MissionTemplatePlacer.buildCrossConnectingPath(
                level,
                centerGround,
                stableEntryGround,
                wellEntryGround,
                pathPrimary,
                pathEdge,
                pathRare,
                protectedBlocks,
                snapshot,
                allPlaced
        );

        List<BlockPos> wellCornerWarriorSpawns = List.of(
                wellOrigin.offset(2, 5, 2).immutable(),
                wellOrigin.offset(10, 5, 2).immutable(),
                wellOrigin.offset(2, 5, 10).immutable(),
                wellOrigin.offset(10, 5, 10).immutable()
        );
        List<BlockPos> stableFrontMarksmanSpawns = List.of(
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 4, 1, 9, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 9, 1, 9, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 14, 1, 9, stableRot)
        );
        float stableFacingYaw = MissionTemplatePlacer.transformYaw(0.0F, stableRot);

        List<BlockPos> towerRoofScoutCorners = List.of(
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 15, 9, 3, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 17, 9, 3, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 17, 9, 5, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 15, 9, 5, stableRot)
        );
        BlockPos towerRoofCenter = MissionTemplatePlacer.transformLocalPos(stableOrigin, 16, 9, 4, stableRot);
        List<BlockPos> camelSpawns = List.of(
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 3, 1, 4, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 11, 1, 4, stableRot)
        );

        return new WaterWellsResult(
                anchor,
                style,
                layout,
                wellDestructibleBlocks,
                rewardChestPositions,
                wellCornerWarriorSpawns,
                stableFrontMarksmanSpawns,
                stableFacingYaw,
                towerRoofScoutCorners,
                towerRoofCenter,
                camelSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    private static void clearIgnorableInBox(
            ServerLevel level,
            BlockPos minPos,
            int sizeX,
            int sizeY,
            int sizeZ,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int lx = -1; lx <= sizeX; lx++) {
            for (int lz = -1; lz <= sizeZ; lz++) {
                for (int ly = 0; ly <= sizeY; ly++) {
                    BlockPos p = minPos.offset(lx, ly, lz);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState existing = level.getBlockState(p);
                    if (!existing.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }
    }

    /**
     * Builds Mission 4.3 Desert / Badlands Ballista Battery (ARID_BALLISTA_BATTERY):
     * - Places the walled compound with twin asymmetric hollow Ballista towers (31x20x29) using the Desert
     *   (packed mud & pale sandstone) or Badlands (terracotta & red sandstone) template per subregion majority biome.
     * - Assigns food loot to Furnace House chest, valuables & weapons loot to Anvil House chest, and ranged/bolt
     *   loot to both tower upper-floor chests; collects the 2 Pillager Ballistas.
     */
    public static BallistaBatteryResult buildAridBallistaBatteryDetailed(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            BlockPos anchor,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> ballistaPositions = new ArrayList<>();
        List<BlockPos> rewardChestPositions = new ArrayList<>();

        AridBiomeStyle style = resolveAridStyle(level, regionX, regionZ, subX, subZ, anchor);
        ResourceLocation templateId = (style == AridBiomeStyle.BADLANDS)
                ? BALLISTA_BATTERY_BADLANDS_TEMPLATE
                : BALLISTA_BATTERY_DESERT_TEMPLATE;

        int bx = anchor.getX();
        int groundY = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState foundationDeep = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_SANDSTONE.defaultBlockState()
                : Blocks.SANDSTONE.defaultBlockState();
        BlockState foundationTop = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_TERRACOTTA.defaultBlockState()
                : Blocks.PACKED_MUD.defaultBlockState();

        // 1. Clear ignorable surface cacti, bushes, and scrub across the compound footprint
        for (int x = -16; x <= 16; x++) {
            for (int z = -15; z <= 15; z++) {
                for (int y = 0; y <= 21; y++) {
                    BlockPos p = new BlockPos(bx + x, groundY + y, bz + z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState existing = level.getBlockState(p);
                    if (existing.isAir()) continue;
                    if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        BlockPos origin = new BlockPos(bx - 15, groundY, bz - 14);
        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, templateId);
        long lootSeedBase = level.getSeed() ^ ((long) bx * 341873128712L) ^ ((long) bz * 132897987541L);

        if (templateOpt.isPresent()) {
            BoundingBox batteryBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, templateOpt.get(), origin, Rotation.NONE, snapshot, true);
            if (batteryBox != null) {
                for (int x = batteryBox.minX(); x <= batteryBox.maxX(); x++) {
                    for (int y = batteryBox.minY(); y <= batteryBox.maxY(); y++) {
                        for (int z = batteryBox.minZ(); z <= batteryBox.maxZ(); z++) {
                            int localX = x - origin.getX();
                            int localY = y - origin.getY();
                            int localZ = z - origin.getZ();
                            boolean inFortFloor = (localX >= 1 && localX <= 29 && localZ >= 1 && localZ <= 27);
                            if (localY == 0 && !inFortFloor) {
                                continue;
                            }
                            BlockPos p = new BlockPos(x, y, z);
                            if (!level.hasChunkAt(p)) continue;
                            BlockState state = level.getBlockState(p);
                            if (state.isAir()) continue;
                            BlockPos imm = p.immutable();
                            allPlaced.add(imm);
                            if (snapshot != null) {
                                snapshot.recordOriginalState(imm, air);
                            }
                            if (y == groundY) {
                                MissionTemplatePlacer.buildTowerFoundationColumn(
                                        level, imm.getX(), imm.getZ(), groundY - 1, foundationDeep, foundationTop, allPlaced, snapshot);
                            }
                            if (state.is(WarfrontBlocks.PILLAGER_BALLISTA.get())) {
                                ballistaPositions.add(imm);
                            } else if (state.is(Blocks.CHEST)) {
                                rewardChestPositions.add(imm);
                                ResourceKey<LootTable> lootTable;
                                if (localY >= 5) {
                                    lootTable = LOOT_ARID_BALLISTA_BATTERY_TOWER;
                                } else if (localX < 10) {
                                    lootTable = LOOT_ARID_BALLISTA_BATTERY_FOOD;
                                } else {
                                    lootTable = LOOT_ARID_BALLISTA_BATTERY_WEAPONS;
                                }
                                ForestMissionStructures.assignChestLootTable(
                                        level, imm, lootTable, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                            }
                        }
                    }
                }
            }
        }

        List<BlockPos> eliteSpawns = List.of(
                origin.offset(12, 1, 15).immutable(),
                origin.offset(18, 1, 17).immutable()
        );
        BlockPos commanderSpawn = origin.offset(16, 1, 14).immutable();
        List<BlockPos> warriorSpawns = List.of(
                origin.offset(10, 1, 12).immutable(),
                origin.offset(20, 1, 17).immutable(),
                origin.offset(13, 1, 23).immutable(),
                origin.offset(17, 1, 23).immutable()
        );
        List<BlockPos> wallMarksmanSpawns = List.of(
                origin.offset(2, 6, 13).immutable(),
                origin.offset(9, 6, 26).immutable(),
                origin.offset(18, 6, 2).immutable(),
                origin.offset(28, 6, 11).immutable()
        );
        BlockPos gateCannoneerSpawn = origin.offset(15, 6, 26).immutable();
        List<BlockPos> towerBaseWarriorSpawns = List.of(
                origin.offset(4, 1, 4).immutable(),
                origin.offset(26, 1, 24).immutable()
        );
        List<BlockPos> towerUpperMarksmanSpawns = List.of(
                origin.offset(4, 6, 4).immutable(),
                origin.offset(4, 11, 4).immutable(),
                origin.offset(26, 6, 24).immutable()
        );

        return new BallistaBatteryResult(
                anchor,
                style,
                ballistaPositions,
                rewardChestPositions,
                eliteSpawns,
                commanderSpawn,
                warriorSpawns,
                wallMarksmanSpawns,
                gateCannoneerSpawn,
                towerBaseWarriorSpawns,
                towerUpperMarksmanSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    /**
     * Builds Mission 4.4 Desert / Badlands Excavation Dig Site (ARID_EXCAVATION_SITE):
     * - Places the 29x9x27 walled excavation compound with mud buildings, 2 aligned cargo gatehouses,
     *   and ore winch crane, paired with the separate 11x11x11 cylindrical-to-hemispherical ore pit template
     *   directly beneath the courtyard center.
     * - Resolves purely Desert vs. Badlands palettes per subregion majority biome, assigns ore salvage loot
     *   to all discovered chests, and provides stationary convoy bay & West gate exit anchors.
     */
    public static ExcavationSiteResult buildAridExcavationSiteDetailed(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            BlockPos anchor,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> rewardChestPositions = new ArrayList<>();

        AridBiomeStyle style = resolveAridStyle(level, regionX, regionZ, subX, subZ, anchor);
        ResourceLocation surfaceTemplateId = (style == AridBiomeStyle.BADLANDS)
                ? EXCAVATION_SITE_BADLANDS_TEMPLATE
                : EXCAVATION_SITE_DESERT_TEMPLATE;
        ResourceLocation pitTemplateId = (style == AridBiomeStyle.BADLANDS)
                ? EXCAVATION_PIT_BADLANDS_TEMPLATE
                : EXCAVATION_PIT_DESERT_TEMPLATE;

        int bx = anchor.getX();
        int groundY = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState foundationDeep = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_SANDSTONE.defaultBlockState()
                : Blocks.SANDSTONE.defaultBlockState();
        BlockState foundationTop = (style == AridBiomeStyle.BADLANDS)
                ? Blocks.RED_TERRACOTTA.defaultBlockState()
                : Blocks.PACKED_MUD.defaultBlockState();

        // 1. Clear ignorable surface cacti, bushes, and scrub across the compound footprint
        for (int x = -15; x <= 15; x++) {
            for (int z = -14; z <= 14; z++) {
                for (int y = 0; y <= 11; y++) {
                    BlockPos p = new BlockPos(bx + x, groundY + y, bz + z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState existing = level.getBlockState(p);
                    if (existing.isAir()) continue;
                    if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        BlockPos surfaceOrigin = new BlockPos(bx - 14, groundY, bz - 13);
        BlockPos pitOrigin = surfaceOrigin.offset(9, -11, 8);
        Optional<StructureTemplate> surfaceOpt = MissionTemplatePlacer.loadTemplate(level, surfaceTemplateId);
        Optional<StructureTemplate> pitOpt = MissionTemplatePlacer.loadTemplate(level, pitTemplateId);
        long lootSeedBase = level.getSeed() ^ ((long) bx * 341873128712L) ^ ((long) bz * 132897987541L);

        if (surfaceOpt.isPresent()) {
            BoundingBox surfaceBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, surfaceOpt.get(), surfaceOrigin, Rotation.NONE, snapshot, true);
            if (surfaceBox != null) {
                for (int x = surfaceBox.minX(); x <= surfaceBox.maxX(); x++) {
                    for (int y = surfaceBox.minY(); y <= surfaceBox.maxY(); y++) {
                        for (int z = surfaceBox.minZ(); z <= surfaceBox.maxZ(); z++) {
                            int localX = x - surfaceOrigin.getX();
                            int localY = y - surfaceOrigin.getY();
                            int localZ = z - surfaceOrigin.getZ();
                            boolean inFortFloor = (localX >= 0 && localX <= 28 && localZ >= 0 && localZ <= 26);
                            if (localY == 0 && !inFortFloor) {
                                continue;
                            }
                            int dxPit = localX - 14;
                            int dzPit = localZ - 13;
                            boolean inPitOpening = (dxPit * dxPit + dzPit * dzPit) <= 25;

                            BlockPos p = new BlockPos(x, y, z);
                            if (!level.hasChunkAt(p)) continue;
                            BlockState state = level.getBlockState(p);
                            if (state.isAir()) continue;
                            BlockPos imm = p.immutable();
                            allPlaced.add(imm);
                            if (snapshot != null) {
                                snapshot.recordOriginalState(imm, air);
                            }
                            if (y == groundY && !inPitOpening) {
                                MissionTemplatePlacer.buildTowerFoundationColumn(
                                        level, imm.getX(), imm.getZ(), groundY - 1, foundationDeep, foundationTop, allPlaced, snapshot);
                            }
                            if (state.is(Blocks.CHEST)) {
                                rewardChestPositions.add(imm);
                                ForestMissionStructures.assignChestLootTable(
                                        level, imm, LOOT_ARID_EXCAVATION_ORES, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                            }
                        }
                    }
                }
            }
        }

        if (pitOpt.isPresent()) {
            BoundingBox pitBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, pitOpt.get(), pitOrigin, Rotation.NONE, snapshot, true);
            if (pitBox != null) {
                for (int x = pitBox.minX(); x <= pitBox.maxX(); x++) {
                    for (int y = pitBox.minY(); y <= pitBox.maxY(); y++) {
                        for (int z = pitBox.minZ(); z <= pitBox.maxZ(); z++) {
                            int px = x - pitOrigin.getX();
                            int py = y - pitOrigin.getY();
                            int pz = z - pitOrigin.getZ();
                            int dx = px - 5;
                            int dz = pz - 5;
                            int r2 = dx * dx + dz * dz;
                            int dy = Math.max(0, 5 - py);
                            int d3sq = r2 + dy * dy;
                            if ((py >= 5 && r2 > 26) || (py < 5 && d3sq > 26)) {
                                continue;
                            }
                            BlockPos p = new BlockPos(x, y, z);
                            if (!level.hasChunkAt(p)) continue;
                            allPlaced.add(p.immutable());
                        }
                    }
                }
            }
        }

        BlockPos commanderSpawn = surfaceOrigin.offset(21, 1, 5).immutable();
        List<BlockPos> eliteSpawns = List.of(
                surfaceOrigin.offset(10, 1, 19).immutable(),
                surfaceOrigin.offset(19, 1, 18).immutable()
        );
        List<BlockPos> warriorSpawns = List.of(
                surfaceOrigin.offset(12, 1, 8).immutable(),
                surfaceOrigin.offset(17, 1, 8).immutable(),
                surfaceOrigin.offset(12, 1, 20).immutable(),
                surfaceOrigin.offset(17, 1, 21).immutable()
        );
        List<BlockPos> wallMarksmanSpawns = List.of(
                surfaceOrigin.offset(8, 6, 1).immutable(),
                surfaceOrigin.offset(20, 6, 1).immutable(),
                surfaceOrigin.offset(9, 6, 25).immutable(),
                surfaceOrigin.offset(20, 6, 25).immutable(),
                surfaceOrigin.offset(1, 6, 6).immutable(),
                surfaceOrigin.offset(1, 6, 20).immutable(),
                surfaceOrigin.offset(27, 6, 6).immutable(),
                surfaceOrigin.offset(27, 6, 20).immutable()
        );
        List<BlockPos> gateCannoneerSpawns = List.of(
                surfaceOrigin.offset(1, 6, 12).immutable(),
                surfaceOrigin.offset(27, 6, 12).immutable()
        );
        List<BlockPos> gateRapidbowSpawns = List.of(
                surfaceOrigin.offset(1, 6, 14).immutable(),
                surfaceOrigin.offset(27, 6, 14).immutable()
        );

        BlockPos convoyCartPos = surfaceOrigin.offset(5, 1, 18).immutable();
        BlockPos westGateInsidePos = surfaceOrigin.offset(5, 1, 13).immutable();
        BlockPos westGateOutsidePos = surfaceOrigin.offset(-5, 1, 13).immutable();

        return new ExcavationSiteResult(
                anchor,
                style,
                rewardChestPositions,
                commanderSpawn,
                eliteSpawns,
                warriorSpawns,
                wallMarksmanSpawns,
                gateCannoneerSpawns,
                gateRapidbowSpawns,
                convoyCartPos,
                westGateInsidePos,
                westGateOutsidePos,
                new ArrayList<>(allPlaced)
        );
    }
}
