package com.warfront.mission.site;

import com.warfront.Warfront;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Structure builder for Open Grasslands (Plains & Savanna) tactical mission sites.
 * Places split Stable (13x10x21) and Wild West Tavern (15x12x18) templates in two
 * terrain-scored cardinal arms at independent ground elevations, facing inward across
 * a natural terrain-painted connecting path.
 */
public final class PlainsMissionStructures {

    private PlainsMissionStructures() {
    }

    public static final ResourceKey<LootTable> LOOT_PLAINS_PADDOCK_STABLE = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/plains_scout_paddock_stable"));
    public static final ResourceKey<LootTable> LOOT_PLAINS_PADDOCK_TAVERN = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/plains_scout_paddock_tavern"));

    private static final ResourceLocation SCOUT_PADDOCK_STABLE_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_scout_paddock_stable");
    private static final ResourceLocation SCOUT_PADDOCK_TAVERN_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "plains/plains_scout_paddock_tavern");

    public static final int PADDOCK_HUB_HALF = 7;
    public static final Vec3i STABLE_TEMPLATE_SIZE = new Vec3i(13, 10, 21);
    public static final Vec3i TAVERN_TEMPLATE_SIZE = new Vec3i(15, 12, 18);

    public record PaddockLayout(
            BlockPos centerGround,
            Direction stableSlot,
            int stableGroundY,
            Rotation stableRotation,
            BlockPos stableMinCorner,
            BlockPos stablePlaceOrigin,
            Vec3i stableRotatedSize,
            Direction tavernSlot,
            int tavernGroundY,
            Rotation tavernRotation,
            BlockPos tavernMinCorner,
            BlockPos tavernPlaceOrigin,
            Vec3i tavernRotatedSize
    ) {}

    public record ScoutPaddockResult(
            BlockPos anchor,
            PaddockLayout layout,
            List<BlockPos> allStructureBlocks,
            List<BlockPos> destructibleBlocks,
            List<BlockPos> rewardChestPositions,
            BlockPos tavernIndoorMin,
            BlockPos tavernIndoorMax,
            BlockPos alchemistHomePos,
            BlockPos tavernDoorOutsidePos,
            BlockPos tavernCenterPos,
            List<BlockPos> scoutSpawns,
            List<BlockPos> warriorSpawns,
            float warriorFacingYaw,
            List<BlockPos> atticAmbushSpawns,
            List<Float> atticAmbushYaws,
            BlockPos atticAmbushTriggerPos,
            List<BlockPos> saddledHorseSpawns,
            float horseFacingYaw,
            List<BlockPos> grazingHorseSpawns,
            BlockPos patrolHubPos
    ) {}

    /**
     * Computes exact rotated origins and min-corners at each structure's independent natural
     * ground elevation from the resolved {@link MissionSiteAnchorResolver.CrossSitePlacement}.
     */
    public static PaddockLayout computeLayout(MissionSiteAnchorResolver.CrossSitePlacement placement) {
        BlockPos centerGround = placement.centerGround();
        int cx = centerGround.getX();
        int cz = centerGround.getZ();

        Direction stableSlot = placement.slotA();
        int stableGroundY = placement.groundYA();
        Direction tavernSlot = placement.slotB();
        int tavernGroundY = placement.groundYB();

        // Stable native front faces EAST; Tavern native front faces SOUTH.
        Rotation stableRot = MissionTemplatePlacer.rotationBetween(Direction.EAST, stableSlot.getOpposite());
        Rotation tavernRot = MissionTemplatePlacer.rotationBetween(Direction.SOUTH, tavernSlot.getOpposite());

        Vec3i stableRotSize = MissionTemplatePlacer.rotatedSize(STABLE_TEMPLATE_SIZE, stableRot);
        Vec3i tavernRotSize = MissionTemplatePlacer.rotatedSize(TAVERN_TEMPLATE_SIZE, tavernRot);

        BlockPos stableMin = MissionTemplatePlacer.computeCrossSlotMinCorner(
                new BlockPos(cx, stableGroundY, cz), stableSlot, stableRotSize.getX(), stableRotSize.getZ(), PADDOCK_HUB_HALF);
        BlockPos tavernMin = MissionTemplatePlacer.computeCrossSlotMinCorner(
                new BlockPos(cx, tavernGroundY, cz), tavernSlot, tavernRotSize.getX(), tavernRotSize.getZ(), PADDOCK_HUB_HALF);

        BlockPos stableOrigin = MissionTemplatePlacer.computeOriginForMinCorner(stableMin, STABLE_TEMPLATE_SIZE, stableRot);
        BlockPos tavernOrigin = MissionTemplatePlacer.computeOriginForMinCorner(tavernMin, TAVERN_TEMPLATE_SIZE, tavernRot);

        return new PaddockLayout(
                centerGround,
                stableSlot, stableGroundY, stableRot, stableMin, stableOrigin, stableRotSize,
                tavernSlot, tavernGroundY, tavernRot, tavernMin, tavernOrigin, tavernRotSize
        );
    }

    /**
     * Places the split Horse Stable and 1-story Wild West Tavern at their independent terrain elevations
     * facing the junction plaza, transforms all spawn & indoor coordinates, assigns both thematic chest
     * loot tables, and paints the connecting path strictly over existing natural terrain blocks.
     */
    public static ScoutPaddockResult buildPlainsScoutPaddockDetailed(
            ServerLevel level,
            MissionSiteAnchorResolver.CrossSitePlacement placement,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> protectedBlocks = new LinkedHashSet<>();
        List<BlockPos> destructibleBlocks = new ArrayList<>();
        List<BlockPos> rewardChestPositions = new ArrayList<>();

        PaddockLayout layout = computeLayout(placement);
        BlockPos centerGround = layout.centerGround();
        BlockPos anchor = centerGround.above();

        BlockPos stableOrigin = layout.stablePlaceOrigin();
        Rotation stableRot = layout.stableRotation();
        BlockPos tavernOrigin = layout.tavernPlaceOrigin();
        Rotation tavernRot = layout.tavernRotation();

        BlockPos[] tavernBounds = MissionTemplatePlacer.transformLocalBounds(
                tavernOrigin, new BlockPos(3, 2, 3), new BlockPos(11, 4, 12), tavernRot);
        BlockPos tavernIndoorMin = tavernBounds[0];
        BlockPos tavernIndoorMax = tavernBounds[1];
        BlockPos alchemistHomePos = MissionTemplatePlacer.transformLocalPos(tavernOrigin, 7, 2, 7, tavernRot);
        BlockPos tavernDoorOutsidePos = MissionTemplatePlacer.transformLocalPos(tavernOrigin, 7, 2, 15, tavernRot);
        BlockPos tavernCenterPos = alchemistHomePos;

        int centerSurf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, centerGround.getX(), centerGround.getZ());
        int centerSpawnY = (centerSurf != Integer.MIN_VALUE) ? centerSurf : (centerGround.getY() + 1);
        BlockPos patrolHubPos = new BlockPos(centerGround.getX(), centerSpawnY, centerGround.getZ()).immutable();

        List<BlockPos> scoutSpawns = List.of(
                patrolHubPos,
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 12, 1, 10, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 12, 1, 15, stableRot),
                MissionTemplatePlacer.transformLocalPos(tavernOrigin, 5, 1, 17, tavernRot),
                MissionTemplatePlacer.transformLocalPos(tavernOrigin, 9, 1, 17, tavernRot)
        );
        List<BlockPos> warriorSpawns = List.of(
                MissionTemplatePlacer.transformLocalPos(tavernOrigin, 4, 2, 14, tavernRot),
                MissionTemplatePlacer.transformLocalPos(tavernOrigin, 10, 2, 14, tavernRot)
        );
        float warriorFacingYaw = MissionTemplatePlacer.transformYaw(0.0F, tavernRot);

        // Two stationary ambush Scouts tucked in the 1-block gaps beside the attic barrels (z=6/7)
        List<BlockPos> atticAmbushSpawns = List.of(
                MissionTemplatePlacer.transformLocalPos(tavernOrigin, 4, 6, 7, tavernRot),
                MissionTemplatePlacer.transformLocalPos(tavernOrigin, 10, 6, 7, tavernRot)
        );
        List<Float> atticAmbushYaws = List.of(
                MissionTemplatePlacer.transformYaw(-90.0F, tavernRot),
                MissionTemplatePlacer.transformYaw(90.0F, tavernRot)
        );
        BlockPos atticAmbushTriggerPos = MissionTemplatePlacer.transformLocalPos(tavernOrigin, 7, 6, 9, tavernRot);

        List<BlockPos> saddledHorseSpawns = List.of(
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 5, 1, 12, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 5, 1, 17, stableRot)
        );
        float horseFacingYaw = MissionTemplatePlacer.transformYaw(-90.0F, stableRot);

        List<BlockPos> grazingHorseSpawns = List.of(
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 5, 1, 4, stableRot),
                MissionTemplatePlacer.transformLocalPos(stableOrigin, 9, 1, 6, stableRot)
        );

        Optional<StructureTemplate> stableOpt = MissionTemplatePlacer.loadTemplate(level, SCOUT_PADDOCK_STABLE_TEMPLATE);
        Optional<StructureTemplate> tavernOpt = MissionTemplatePlacer.loadTemplate(level, SCOUT_PADDOCK_TAVERN_TEMPLATE);

        long lootSeedBase = level.getSeed() ^ ((long) anchor.getX() * 341873128712L) ^ ((long) anchor.getZ() * 132897987541L);
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState dirt = Blocks.DIRT.defaultBlockState();

        if (stableOpt.isPresent()) {
            MissionTemplatePlacer.clearAirAboveFootprint(
                    level, layout.stableMinCorner(),
                    layout.stableRotatedSize().getX(), STABLE_TEMPLATE_SIZE.getY(), layout.stableRotatedSize().getZ(),
                    snapshot);
            BoundingBox stableBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, stableOpt.get(), stableOrigin, stableRot, snapshot, true);
            if (stableBox != null) {
                scanPlacedStructureBox(
                        level, stableBox, layout.stableGroundY(), cobble, dirt,
                        LOOT_PLAINS_PADDOCK_STABLE, lootSeedBase, snapshot,
                        allPlaced, protectedBlocks, destructibleBlocks, rewardChestPositions);
            }
        }

        if (tavernOpt.isPresent()) {
            MissionTemplatePlacer.clearAirAboveFootprint(
                    level, layout.tavernMinCorner(),
                    layout.tavernRotatedSize().getX(), TAVERN_TEMPLATE_SIZE.getY(), layout.tavernRotatedSize().getZ(),
                    snapshot);
            BoundingBox tavernBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, tavernOpt.get(), tavernOrigin, tavernRot, snapshot, true);
            if (tavernBox != null) {
                scanPlacedStructureBox(
                        level, tavernBox, layout.tavernGroundY(), cobble, dirt,
                        LOOT_PLAINS_PADDOCK_TAVERN, lootSeedBase, snapshot,
                        allPlaced, protectedBlocks, destructibleBlocks, rewardChestPositions);
            }
        }

        // Paint path ONLY over existing natural terrain blocks (no stairs or pillars)
        BlockPos stableEntryGround = MissionTemplatePlacer.transformLocalPos(stableOrigin, 12, 0, 14, stableRot);
        BlockPos tavernEntryGround = MissionTemplatePlacer.transformLocalPos(tavernOrigin, 7, 0, 17, tavernRot);
        MissionTemplatePlacer.buildCrossConnectingPath(
                level,
                centerGround,
                stableEntryGround,
                tavernEntryGround,
                Blocks.DIRT_PATH.defaultBlockState(),
                Blocks.COARSE_DIRT.defaultBlockState(),
                Blocks.GRAVEL.defaultBlockState(),
                protectedBlocks,
                snapshot,
                allPlaced
        );

        return new ScoutPaddockResult(
                anchor,
                layout,
                new ArrayList<>(allPlaced),
                destructibleBlocks,
                rewardChestPositions,
                tavernIndoorMin,
                tavernIndoorMax,
                alchemistHomePos,
                tavernDoorOutsidePos,
                tavernCenterPos,
                scoutSpawns,
                warriorSpawns,
                warriorFacingYaw,
                atticAmbushSpawns,
                atticAmbushYaws,
                atticAmbushTriggerPos,
                saddledHorseSpawns,
                horseFacingYaw,
                grazingHorseSpawns,
                patrolHubPos
        );
    }

    private static void scanPlacedStructureBox(
            ServerLevel level,
            BoundingBox box,
            int groundY,
            BlockState cobble,
            BlockState dirt,
            ResourceKey<LootTable> lootTable,
            long lootSeedBase,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            Set<BlockPos> protectedBlocks,
            List<BlockPos> destructibleBlocks,
            List<BlockPos> rewardChestPositions
    ) {
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                for (int y = box.minY(); y <= box.maxY(); y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(pos)) continue;
                    BlockState bs = level.getBlockState(pos);
                    if (bs.isAir()) continue;

                    BlockPos imm = pos.immutable();
                    allPlaced.add(imm);
                    protectedBlocks.add(imm);

                    if (y == groundY) {
                        BlockState foundation = bs.is(Blocks.COBBLESTONE) ? cobble : dirt;
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, x, z, groundY - 1, foundation, foundation, allPlaced, snapshot);
                        continue;
                    }

                    if (bs.is(Blocks.CHEST)) {
                        rewardChestPositions.add(imm);
                        ForestMissionStructures.assignChestLootTable(
                                level, imm, lootTable, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                        continue;
                    }

                    if (isDestructibleStructureBlock(bs)) {
                        destructibleBlocks.add(imm);
                    }
                }
            }
        }
    }

    public static boolean isDestructibleStructureBlock(BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }
        return !state.is(Blocks.WATER)
                && !state.is(Blocks.FIRE)
                && !state.is(Blocks.SOUL_FIRE)
                && !state.is(Blocks.CHEST)
                && !state.is(Blocks.GRASS_BLOCK)
                && !state.is(Blocks.DIRT)
                && !state.is(Blocks.COARSE_DIRT)
                && !state.is(Blocks.DIRT_PATH)
                && !state.is(Blocks.GRAVEL);
    }
}
