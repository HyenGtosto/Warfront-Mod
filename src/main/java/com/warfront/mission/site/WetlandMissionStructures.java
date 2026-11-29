package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.mission.site.MissionTemplatePlacer.GenericStructureResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Structure builder for Wetlands & Murk (Swamp & Jungle) tactical sites.
 */
public final class WetlandMissionStructures {

    private WetlandMissionStructures() {
    }

    public static final ResourceKey<LootTable> LOOT_STILT_REDOUBT_FOOD = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/stilt_redoubt_food"));
    public static final ResourceKey<LootTable> LOOT_STILT_REDOUBT_WEAPONS = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/stilt_redoubt_weapons"));
    public static final ResourceKey<LootTable> LOOT_ALCHEMICAL_COMPOUND = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/alchemical_compound_loot"));

    private static final ResourceLocation STILT_REDOUBT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "wetlands/wetlands_stilt_redoubt");
    private static final ResourceLocation ALCHEMICAL_COMPOUND_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "wetlands/wetlands_alchemical_compound");

    public record AlchemicalCompoundResult(
            BlockPos anchor,
            List<BlockPos> alchemyGearPositions,
            List<BlockPos> chestPositions,
            BlockPos indoorMin,
            BlockPos indoorMax,
            BlockPos doorOutsidePos,
            BlockPos alchemist1Spawn,
            BlockPos alchemist2Spawn,
            BlockPos marksmanLoftSpawn,
            List<BlockPos> allStructureBlocks
    ) {}

    public record StiltRedoubtResult(
            BlockPos anchor,
            List<BlockPos> destructibleBuildingBlocks,
            BlockPos foodChestPos,
            BlockPos weaponsChestPos,
            BlockPos eliteSpawn,
            List<BlockPos> rapidbowSpawns,
            List<BlockPos> warriorSpawns,
            List<BlockPos> cannoneerSpawns,
            List<BlockPos> allStructureBlocks
    ) {}

    public static GenericStructureResult buildStiltRedoubt(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        StiltRedoubtResult detailed = buildStiltRedoubtDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.destructibleBuildingBlocks());
    }

    /**
     * Builds Mission 3.3 Stilt Redoubt (STILT_REDOUBT) from warfront:wetlands_stilt_redoubt (15x10x18):
     * - Clears overhanging jungle/swamp vegetation across the basin.
     * - Carves a snapshotted shallow pond basin around the redoubt (leaving dry South bank access).
     * - Places the native circular elevated stone-brick redoubt + wooden bridge/stairs.
     * - Backfills any stray air cells inside the carved pond or South bank corridor and grounds pillars.
     * - Assigns food & weapon cache loot tables to the 2 interior chests.
     * - Collects destructible building blocks (excluding pond water/bed and reward chests).
     */
    public static StiltRedoubtResult buildStiltRedoubtDetailed(
            ServerLevel level,
            BlockPos anchor,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> buildingBlocks = new LinkedHashSet<>();
        List<BlockPos> pondWaterPositions = new ArrayList<>();

        int bx = anchor.getX();
        int pondWaterY = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState mud = Blocks.MUD.defaultBlockState();
        BlockState clay = Blocks.CLAY.defaultBlockState();
        BlockState mossyCobble = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();

        // 1. Clear overhanging trees, canopy leaves, vines, and brush over the basin
        for (int x = -13; x <= 13; x++) {
            for (int z = -13; z <= 16; z++) {
                for (int y = -2; y <= 28; y++) {
                    BlockPos p = new BlockPos(bx + x, pondWaterY + y, bz + z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState existing = level.getBlockState(p);
                    if (existing.isAir()) continue;
                    if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        // 2. Experimental carved pond around the circular redoubt (fully snapshotted for post-mission restore)
        long pondSeed = level.getSeed() ^ ((long) bx * 141873128L) ^ ((long) bz * 732897987L);
        for (int dx = -11; dx <= 11; dx++) {
            for (int dz = -11; dz <= 11; dz++) {
                // Keep South bank abutment dry where bridge connects
                if (dz >= 9 && Math.abs(dx) <= 3) {
                    continue;
                }
                double angle = Math.atan2(dz, dx);
                double edgeRadius = 9.8D + 0.9D * Math.sin(angle * 3.0D + (pondSeed & 7)) + 0.6D * Math.cos(angle * 2.0D);
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist > edgeRadius) {
                    continue;
                }

                boolean deepCore = dist <= edgeRadius - 1.5D;
                int bedDepth = deepCore ? 2 : 1;
                BlockPos bedPos = new BlockPos(bx + dx, pondWaterY - bedDepth, bz + dz);
                if (level.hasChunkAt(bedPos)) {
                    BlockState bedBlock = ((Math.abs(dx * 31 + dz * 17) % 5) == 0) ? clay : mud;
                    setSnapshotBlock(level, snapshot, bedPos, bedBlock, allPlaced);
                }

                for (int depth = 0; depth < bedDepth; depth++) {
                    BlockPos waterPos = new BlockPos(bx + dx, pondWaterY - depth, bz + dz);
                    if (level.hasChunkAt(waterPos)) {
                        BlockPos immWater = waterPos.immutable();
                        setSnapshotBlock(level, snapshot, immWater, water, allPlaced);
                        pondWaterPositions.add(immWater);
                    }
                }

                // Clear air above pond water so shoreline banks don't overhang the pond
                for (int clearY = 1; clearY <= 12; clearY++) {
                    BlockPos airPos = new BlockPos(bx + dx, pondWaterY + clearY, bz + dz);
                    if (level.hasChunkAt(airPos) && !level.getBlockState(airPos).isAir()) {
                        setSnapshotBlock(level, snapshot, airPos, air, allPlaced);
                    }
                }

                // Scatter lily pads outside the redoubt shadow (r^2 > 56)
                int r2 = dx * dx + dz * dz;
                if (r2 > 58 && (Math.abs(dx * 13 + dz * 29 + (int) pondSeed) % 19) == 0) {
                    BlockPos lilyPos = new BlockPos(bx + dx, pondWaterY + 1, bz + dz);
                    if (level.hasChunkAt(lilyPos) && level.getBlockState(lilyPos).isAir()) {
                        setSnapshotBlock(level, snapshot, lilyPos, Blocks.LILY_PAD.defaultBlockState(), allPlaced);
                    }
                }
            }
        }

        // Ensure smooth dry bridge bank corridor at South approach (dx in -2..2, dz in 9..13) before template placement
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = 9; dz <= 13; dz++) {
                BlockPos groundPos = new BlockPos(bx + dx, pondWaterY, bz + dz);
                if (level.hasChunkAt(groundPos)) {
                    BlockState existing = level.getBlockState(groundPos);
                    if (existing.isAir() || existing.liquid()) {
                        setSnapshotBlock(level, snapshot, groundPos, Blocks.GRASS_BLOCK.defaultBlockState(), allPlaced);
                    }
                }
                for (int clearY = 1; clearY <= 6; clearY++) {
                    BlockPos up = new BlockPos(bx + dx, pondWaterY + clearY, bz + dz);
                    if (level.hasChunkAt(up) && !level.getBlockState(up).isAir()) {
                        setSnapshotBlock(level, snapshot, up, air, allPlaced);
                    }
                }
            }
        }

        // 3. Place native warfront:wetlands_stilt_redoubt NBT template (15x10x18)
        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, STILT_REDOUBT_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new StiltRedoubtResult(anchor, List.of(), null, null, anchor, List.of(), List.of(), List.of(), new ArrayList<>(allPlaced));
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize(); // 15x10x18
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();
        BlockPos origin = new BlockPos(bx - (sizeX / 2), pondWaterY, bz - 7);

        MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, true);

        // Backfill any pond water or South dry bank cells replaced by stray NBT air near z=14..17 without clearing air above
        for (BlockPos waterPos : pondWaterPositions) {
            if (level.hasChunkAt(waterPos) && level.getBlockState(waterPos).isAir()) {
                setSnapshotBlock(level, snapshot, waterPos, water, allPlaced);
            }
        }
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = 9; dz <= 13; dz++) {
                BlockPos groundPos = new BlockPos(bx + dx, pondWaterY, bz + dz);
                if (level.hasChunkAt(groundPos)) {
                    BlockState existing = level.getBlockState(groundPos);
                    if (existing.isAir() || existing.liquid()) {
                        setSnapshotBlock(level, snapshot, groundPos, Blocks.GRASS_BLOCK.defaultBlockState(), allPlaced);
                    }
                }
            }
        }

        // 4. Discover placed building blocks, ground pillars, and assign chest loot tables
        BlockPos foodChestPos = null;
        BlockPos weaponsChestPos = null;
        long lootSeedBase = level.getSeed() ^ ((long) bx * 341873128712L) ^ ((long) bz * 132897987541L);

        for (int dx = 0; dx < sizeX; dx++) {
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState state = level.getBlockState(p);
                    if (state.isAir() || state.is(Blocks.WATER) || state.is(Blocks.LILY_PAD)) {
                        continue;
                    }

                    BlockPos imm = p.immutable();
                    allPlaced.add(imm);
                    if (snapshot != null) {
                        snapshot.recordOriginalState(imm, air);
                    }

                    if (dy == 0) {
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, imm.getX(), imm.getZ(), pondWaterY - 1, mossyCobble, stoneBricks, allPlaced, snapshot);
                    }

                    if (state.is(Blocks.CHEST)) {
                        if (imm.getX() < bx) {
                            foodChestPos = imm;
                            ForestMissionStructures.assignChestLootTable(
                                    level, imm, LOOT_STILT_REDOUBT_FOOD, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                        } else {
                            weaponsChestPos = imm;
                            ForestMissionStructures.assignChestLootTable(
                                    level, imm, LOOT_STILT_REDOUBT_WEAPONS, lootSeedBase ^ (imm.asLong() * 0xBF58476D1CE4E5B9L));
                        }
                    } else {
                        buildingBlocks.add(imm);
                    }
                }
            }
        }

        // 5. Calibrated 10-Mob Interior & Roof Garrison (0 outside)
        BlockPos eliteSpawn = origin.offset(7, 3, 12).immutable();
        List<BlockPos> rapidbowSpawns = List.of(
                origin.offset(2, 3, 7).immutable(),   // West window
                origin.offset(12, 3, 7).immutable(),  // East window
                origin.offset(4, 3, 3).immutable(),   // Northwest window
                origin.offset(10, 3, 3).immutable()   // Northeast window
        );
        List<BlockPos> warriorSpawns = List.of(
                origin.offset(5, 3, 8).immutable(),
                origin.offset(9, 3, 8).immutable(),
                origin.offset(7, 3, 6).immutable()
        );
        List<BlockPos> cannoneerSpawns = List.of(
                origin.offset(4, 8, 9).immutable(),
                origin.offset(10, 8, 5).immutable()
        );

        return new StiltRedoubtResult(
                anchor,
                new ArrayList<>(buildingBlocks),
                foodChestPos,
                weaponsChestPos,
                eliteSpawn,
                rapidbowSpawns,
                warriorSpawns,
                cannoneerSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    /**
     * Builds Mission 3.4 Alchemical Brewing Compound (WETLAND_ALCHEMICAL_COMPOUND)
     * from warfront:wetlands_alchemical_compound (17x15x14):
     * - Tightly clears surface trees only across the building footprint + 1-2 block margin
     *   so natural swamp and jungle trees sit right next to the compound walls.
     * - Places the two-story timber & mossy stone compound with ground lab & loft gallery.
     * - Grounds Y=0 foundation columns, assigns alchemical loot tables to double chests,
     *   and collects all cauldrons & brewing stands as destructible objective targets.
     */
    public static AlchemicalCompoundResult buildAlchemicalCompoundDetailed(
            ServerLevel level,
            BlockPos anchor,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> alchemyGearPositions = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState mossyCobble = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();

        // 1. Minimal footprint-tight tree clearing so surrounding jungle/swamp canopy hugs the walls
        for (int x = -9; x <= 9; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = 0; y <= 24; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState existing = level.getBlockState(p);
                    if (existing.isAir()) continue;
                    if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        BlockPos origin = new BlockPos(bx - 8, by, bz - 7);
        BlockPos indoorMin = origin.offset(2, 1, 2).immutable();
        BlockPos indoorMax = origin.offset(14, 1, 10).immutable();
        BlockPos doorOutsidePos = origin.offset(4, 1, 13).immutable();
        BlockPos alchemist1Spawn = origin.offset(10, 1, 5).immutable();
        BlockPos alchemist2Spawn = origin.offset(5, 1, 10).immutable();
        BlockPos marksmanLoftSpawn = origin.offset(8, 6, 6).immutable();

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, ALCHEMICAL_COMPOUND_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new AlchemicalCompoundResult(
                    anchor, alchemyGearPositions, chestPositions,
                    indoorMin, indoorMax, doorOutsidePos,
                    alchemist1Spawn, alchemist2Spawn, marksmanLoftSpawn,
                    new ArrayList<>(allPlaced)
            );
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize(); // 17x15x14
        MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, true);

        long lootSeedBase = level.getSeed() ^ ((long) bx * 341873128712L) ^ ((long) bz * 132897987541L);
        for (int dx = 0; dx < size.getX(); dx++) {
            for (int dy = 0; dy < size.getY(); dy++) {
                for (int dz = 0; dz < size.getZ(); dz++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState state = level.getBlockState(p);
                    if (state.isAir()) continue;

                    BlockPos imm = p.immutable();
                    allPlaced.add(imm);
                    if (snapshot != null) {
                        snapshot.recordOriginalState(imm, air);
                    }

                    if (dy == 0) {
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, imm.getX(), imm.getZ(), by - 1, mossyCobble, stoneBricks, allPlaced, snapshot);
                    }

                    if (state.is(Blocks.WATER_CAULDRON) || state.is(Blocks.CAULDRON) || state.is(Blocks.BREWING_STAND)) {
                        alchemyGearPositions.add(imm);
                    } else if (state.is(Blocks.CHEST)) {
                        chestPositions.add(imm);
                        ForestMissionStructures.assignChestLootTable(
                                level, imm, LOOT_ALCHEMICAL_COMPOUND, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                    }
                }
            }
        }

        return new AlchemicalCompoundResult(
                anchor,
                alchemyGearPositions,
                chestPositions,
                indoorMin,
                indoorMax,
                doorOutsidePos,
                alchemist1Spawn,
                alchemist2Spawn,
                marksmanLoftSpawn,
                new ArrayList<>(allPlaced)
        );
    }

    private static void setSnapshotBlock(
            ServerLevel level,
            MissionSiteSnapshot snapshot,
            BlockPos pos,
            BlockState state,
            Set<BlockPos> allPlaced
    ) {
        BlockPos imm = pos.immutable();
        if (snapshot != null) {
            snapshot.setBlock(level, imm, state, Block.UPDATE_ALL);
        } else {
            level.setBlock(imm, state, Block.UPDATE_ALL);
        }
        allPlaced.add(imm);
    }
}
