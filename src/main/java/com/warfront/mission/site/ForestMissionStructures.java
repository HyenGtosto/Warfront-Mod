package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import com.warfront.mission.site.MissionTemplatePlacer.GenericStructureResult;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Structure builders for Dense Woodland (Forest & Taiga) biome missions.
 */
public final class ForestMissionStructures {

    private ForestMissionStructures() {
    }

    public static final ResourceKey<LootTable> LOOT_HUNTING_STASH_VALUABLES = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/hunting_stash_valuables"));
    public static final ResourceKey<LootTable> LOOT_HUNTING_STASH_ARMAMENT = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/hunting_stash_armament"));
    public static final ResourceKey<LootTable> LOOT_HUNTING_STASH_MATERIALS = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/hunting_stash_materials"));
    public static final ResourceKey<LootTable> LOOT_LOGGING_DEPOT_TIMBER = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/logging_depot_timber"));

    private static final ResourceLocation FOREST_LOGGING_DEPOT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "forest/forest_logging_depot");
    private static final ResourceLocation FOREST_HUNTING_STASH_SHACK_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "forest/forest_hunting_stash_shack");

    public record ForestLoggingDepotResult(
            BlockPos anchor,
            List<BlockPos> woodProcessingPositions,
            List<BlockPos> chestPositions,
            List<BlockPos> woodworkerSpawnPositions,
            List<BlockPos> allStructureBlocks
    ) {}

    public static GenericStructureResult buildForestLoggingDepot(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        ForestLoggingDepotResult detailed = buildForestLoggingDepotDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.woodProcessingPositions());
    }

    /**
     * Builds Mission 2.1 Logging Sawmill (FOREST_LOGGING_DEPOT) from the 21x10x18 NBT template:
     * - Clears tall natural trees/canopy across the surrounding clearing.
     * - Places warfront:forest_logging_depot with stepped foundations under Y=0 ground blocks.
     * - Collects all 5 wood-processing machinery targets (3 Stonecutters + 2 Blast Furnaces)
     *   and assigns warfront:chests/logging_depot_timber to the 3 single reward chests.
     */
    public static ForestLoggingDepotResult buildForestLoggingDepotDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> woodProcessingPositions = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();

        // 1. Active Surrounding Forestry Clearing (trees, canopy, mushrooms, brush)
        for (int x = -15; x <= 15; x++) {
            for (int z = -14; z <= 14; z++) {
                boolean insideCorePad = (x >= -10 && x <= 10 && z >= -9 && z <= 8);
                for (int y = -5; y <= 30; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    BlockState existing = level.getBlockState(p);
                    if (existing.isAir()) continue;

                    if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)
                            || (insideCorePad && y >= 1 && y <= 10)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        // 2. Place native 21x10x18 NBT template
        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, FOREST_LOGGING_DEPOT_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new ForestLoggingDepotResult(anchor, woodProcessingPositions, chestPositions, List.of(), new ArrayList<>(allPlaced));
        }
        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize(); // 21x10x18
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();
        BlockPos origin = new BlockPos(bx - (sizeX / 2), by, bz - (sizeZ / 2));

        MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, true);

        // 3. Record placed blocks, add stepped Y=0 foundations, discover 5 targets + 3 loot-table chests
        long baseSeed = level.getSeed() ^ ((long) bx * 341873128712L) ^ ((long) bz * 132897987541L);
        for (int dx = 0; dx < sizeX; dx++) {
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    BlockState state = level.getBlockState(p);
                    if (state.isAir()) continue;

                    BlockPos imm = p.immutable();
                    allPlaced.add(imm);
                    if (snapshot != null) {
                        snapshot.recordOriginalState(imm, air);
                    }
                    if (dy == 0) {
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, imm.getX(), imm.getZ(), by - 1, cobble, stoneBricks, allPlaced, snapshot);
                    }
                    if (state.is(Blocks.STONECUTTER) || state.is(Blocks.BLAST_FURNACE)) {
                        woodProcessingPositions.add(imm);
                    } else if (state.is(Blocks.CHEST)) {
                        chestPositions.add(imm);
                        assignChestLootTable(level, imm, LOOT_LOGGING_DEPOT_TIMBER, baseSeed ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                    }
                }
            }
        }

        // 4. Seven calibrated initial Warrior guard stations in open floor zones of the 21x10x18 depot
        int[][] rawWarriorSpots = new int[][] {
                { bx - 1, bz - 5 }, // Interior rear beside Blast Furnaces
                { bx + 1, bz - 2 }, // Interior center beside Stonecutter saws
                { bx - 1, bz - 1 }, // Interior workshop front
                { bx - 3, bz + 2 }, // Front bay West entrance
                { bx + 3, bz + 2 }, // Front bay East entrance
                { bx - 5, bz - 3 }, // West yard beside log racks
                { bx + 6, bz + 2 }  // East yard beside East log rack
        };
        List<BlockPos> warriorSpawns = new ArrayList<>();
        for (int[] spot : rawWarriorSpots) {
            int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, spot[0], spot[1]);
            int spawnY = (spot[0] >= bx - 9 && spot[0] <= bx + 9 && spot[1] >= bz - 8 && spot[1] <= bz + 7)
                    ? (by + 1)
                    : ((surfY == Integer.MIN_VALUE) ? (by + 1) : Math.clamp(surfY, by - 2, by + 4));
            warriorSpawns.add(new BlockPos(spot[0], spawnY, spot[1]).immutable());
        }

        return new ForestLoggingDepotResult(
                anchor,
                woodProcessingPositions,
                chestPositions,
                warriorSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    public static void assignChestLootTable(
            ServerLevel level,
            BlockPos chestPos,
            ResourceKey<LootTable> lootTable,
            long seed
    ) {
        if (chestPos != null && level.hasChunkAt(chestPos)
                && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
            chest.clearContent();
            chest.setLootTable(lootTable, seed);
            chest.setChanged();
        }
    }

    public record ForestHuntingStashResult(
            BlockPos anchor,
            int perimeterRadius,
            List<BlockPos> chestPositions,
            List<BlockPos> doorGuardSpawnPositions,
            List<BlockPos> westPatrolSpawnPositions,
            List<BlockPos> eastPatrolSpawnPositions,
            List<BlockPos> allStructureBlocks
    ) {}

    public static GenericStructureResult buildForestHuntingStash(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        ForestHuntingStashResult detailed = buildForestHuntingStashDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.chestPositions());
    }

    /**
     * Places a single unrotated 8x7x8 Woodland Stash shack at anchor (used by /warfront mission structure).
     */
    public static ForestHuntingStashResult buildForestHuntingStashShackSingle(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> chests = new ArrayList<>();
        placeHuntingStashShackInstance(level, anchor.getX(), anchor.getY(), anchor.getZ(),
                Rotation.NONE, 1, snapshot, allPlaced, chests, true);
        return new ForestHuntingStashResult(anchor, 14, chests, List.of(), List.of(), List.of(), new ArrayList<>(allPlaced));
    }

    /**
     * Single-anchor preview overload (used by /warfront mission structure forest_hunting_stash).
     */
    public static ForestHuntingStashResult buildForestHuntingStashDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> previewSpots = List.of(
                snapSpawnToBareTerrain(level, anchor.getX() - 10, anchor.getZ(), anchor.getY()),
                snapSpawnToBareTerrain(level, anchor.getX(), anchor.getZ() - 10, anchor.getY()),
                snapSpawnToBareTerrain(level, anchor.getX() + 10, anchor.getZ(), anchor.getY())
        );
        return buildForestHuntingStashDetailed(level, previewSpots, snapshot);
    }

    /**
     * Builds Mission 2.2 Woodland Stash (FOREST_HUNTING_STASH) dynamically across up to 3 resolved spots:
     * - Places the shared 8x7x8 warfront:forest_hunting_stash_shack NBT independently at each resolved spot,
     *   rotating each shack's canonical South (+Z) doorway toward the camp centroid.
     * - Preserves the 2 decorative item frames in each shack (setIgnoreEntities(false)) while clearing any
     *   stale NBT chest items and assigning data-driven loot tables by theme (valuables / armament / materials).
     * - Connects all 3 entrances dynamically via a Euclidean Minimum Spanning Tree of terrain-following dirt paths.
     */
    public static ForestHuntingStashResult buildForestHuntingStashDetailed(
            ServerLevel level, List<BlockPos> shackAnchors, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> allChests = new ArrayList<>();
        if (shackAnchors == null || shackAnchors.isEmpty()) {
            return new ForestHuntingStashResult(BlockPos.ZERO, 14, allChests, List.of(), List.of(), List.of(), List.of());
        }

        // Compute camp centroid across the independent shack spots
        int sumX = 0, sumY = 0, sumZ = 0;
        for (BlockPos p : shackAnchors) {
            sumX += p.getX();
            sumY += p.getY();
            sumZ += p.getZ();
        }
        int avgX = Math.round((float) sumX / shackAnchors.size());
        int avgY = Math.round((float) sumY / shackAnchors.size());
        int avgZ = Math.round((float) sumZ / shackAnchors.size());
        BlockPos centroid = new BlockPos(avgX, avgY, avgZ).immutable();

        int n = shackAnchors.size();
        int[][] shackBoxes = new int[n][4]; // { minX, maxX, minZ, maxZ }
        int[][] thresholds = new int[n][2]; // { entX, entZ }
        List<BlockPos> doorGuardSpawns = new ArrayList<>();
        double maxDistFromCentroid = 0.0D;

        for (int i = 0; i < n; i++) {
            BlockPos shackPos = shackAnchors.get(i);
            int cx = shackPos.getX();
            int surfaceY = shackPos.getY();
            int cz = shackPos.getZ();

            int dxToCenter = avgX - cx;
            int dzToCenter = avgZ - cz;
            Direction entranceFacing;
            if (dxToCenter == 0 && dzToCenter == 0) {
                entranceFacing = Direction.SOUTH;
            } else if (Math.abs(dxToCenter) >= Math.abs(dzToCenter)) {
                entranceFacing = (dxToCenter >= 0) ? Direction.EAST : Direction.WEST;
            } else {
                entranceFacing = (dzToCenter >= 0) ? Direction.SOUTH : Direction.NORTH;
            }

            Rotation rotation = switch (entranceFacing) {
                case WEST -> Rotation.CLOCKWISE_90;
                case NORTH -> Rotation.CLOCKWISE_180;
                case EAST -> Rotation.COUNTERCLOCKWISE_90;
                default -> Rotation.NONE;
            };

            placeHuntingStashShackInstance(level, cx, surfaceY, cz, rotation, i % 3, snapshot, allPlaced, allChests, false);

            shackBoxes[i] = new int[] { cx - 4, cx + 3, cz - 4, cz + 3 };

            int stepX = entranceFacing.getStepX();
            int stepZ = entranceFacing.getStepZ();
            int outOffsetX = (stepX == 0) ? 0 : (stepX > 0 ? 4 : -5);
            int outOffsetZ = (stepZ == 0) ? 0 : (stepZ > 0 ? 4 : -5);
            thresholds[i] = new int[] { cx + outOffsetX, cz + outOffsetZ };

            // Door guards stand 1 block beyond threshold flanking the doorway perpendicularly
            Direction side = entranceFacing.getClockWise();
            int guardOffsetX = (stepX == 0) ? 0 : (stepX > 0 ? 5 : -6);
            int guardOffsetZ = (stepZ == 0) ? 0 : (stepZ > 0 ? 5 : -6);
            int baseGx = cx + guardOffsetX;
            int baseGz = cz + guardOffsetZ;
            doorGuardSpawns.add(snapSpawnToBareTerrain(level, baseGx - side.getStepX() * 2, baseGz - side.getStepZ() * 2, surfaceY));
            doorGuardSpawns.add(snapSpawnToBareTerrain(level, baseGx + side.getStepX() * 2, baseGz + side.getStepZ() * 2, surfaceY));

            double dist = Math.hypot(cx - avgX, cz - avgZ);
            if (dist > maxDistFromCentroid) {
                maxDistFromCentroid = dist;
            }
        }

        // Dynamic Minimum Spanning Tree (Prim's) connecting all shack entrance thresholds
        if (n >= 2) {
            boolean[] connected = new boolean[n];
            connected[0] = true;
            for (int edgeCount = 0; edgeCount < n - 1; edgeCount++) {
                int bestU = -1;
                int bestV = -1;
                double bestDistSq = Double.MAX_VALUE;
                for (int u = 0; u < n; u++) {
                    if (!connected[u]) continue;
                    for (int v = 0; v < n; v++) {
                        if (connected[v]) continue;
                        double ddx = thresholds[u][0] - thresholds[v][0];
                        double ddz = thresholds[u][1] - thresholds[v][1];
                        double dSq = ddx * ddx + ddz * ddz;
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq;
                            bestU = u;
                            bestV = v;
                        }
                    }
                }
                if (bestU >= 0 && bestV >= 0) {
                    connected[bestV] = true;
                    carveHuntingStashConnectingPath(
                            level,
                            thresholds[bestU][0], thresholds[bestU][1],
                            thresholds[bestV][0], thresholds[bestV][1],
                            shackBoxes, avgY, snapshot, allPlaced
                    );
                }
            }
        }

        int perimeterRadius = Math.clamp((int) Math.round(maxDistFromCentroid) + 6, 14, 24);

        List<BlockPos> westPatrolSpawns = new ArrayList<>();
        int[][] rawWestPatrol = new int[][] {
                { avgX - perimeterRadius, avgZ - 1 },
                { avgX - perimeterRadius - 1, avgZ + 1 },
                { avgX - perimeterRadius + 1, avgZ + 2 }
        };
        for (int[] spot : rawWestPatrol) {
            westPatrolSpawns.add(snapSpawnToBareTerrain(level, spot[0], spot[1], avgY));
        }

        List<BlockPos> eastPatrolSpawns = new ArrayList<>();
        int[][] rawEastPatrol = new int[][] {
                { avgX + perimeterRadius, avgZ - 1 },
                { avgX + perimeterRadius + 1, avgZ + 1 },
                { avgX + perimeterRadius - 1, avgZ + 2 }
        };
        for (int[] spot : rawEastPatrol) {
            eastPatrolSpawns.add(snapSpawnToBareTerrain(level, spot[0], spot[1], avgY));
        }

        return new ForestHuntingStashResult(
                centroid,
                perimeterRadius,
                allChests,
                doorGuardSpawns,
                westPatrolSpawns,
                eastPatrolSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    private static void placeHuntingStashShackInstance(
            ServerLevel level,
            int centerX, int surfaceY, int centerZ,
            Rotation rotation,
            int themeIndex,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            List<BlockPos> chestsOut,
            boolean skipSurroundingTreeClear
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();

        if (!skipSurroundingTreeClear) {
            for (int dx = -6; dx <= 5; dx++) {
                for (int dz = -6; dz <= 5; dz++) {
                    boolean insideShackBox = (dx >= -4 && dx <= 3 && dz >= -4 && dz <= 3);
                    for (int dy = -4; dy <= 28; dy++) {
                        BlockPos p = new BlockPos(centerX + dx, surfaceY + dy, centerZ + dz);
                        BlockState existing = level.getBlockState(p);
                        if (existing.isAir()) continue;
                        if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)
                                || (insideShackBox && dy >= 0 && dy <= 6)) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                        }
                    }
                }
            }
        }

        Optional<StructureTemplate> opt = MissionTemplatePlacer.loadTemplate(level, FOREST_HUNTING_STASH_SHACK_TEMPLATE);
        if (opt.isEmpty()) {
            return;
        }
        StructureTemplate template = opt.get();
        Vec3i size = template.getSize();
        int minX = centerX - 4;
        int baseY = surfaceY - 1;
        int minZ = centerZ - 4;
        BlockPos boxMin = new BlockPos(minX, baseY, minZ);

        MissionTemplatePlacer.recordPreExistingVolume(level, boxMin, size, snapshot);

        BlockPos rotatedOrigin = switch (rotation) {
            case NONE -> boxMin;
            case CLOCKWISE_90 -> boxMin.offset(size.getZ() - 1, 0, 0);
            case CLOCKWISE_180 -> boxMin.offset(size.getX() - 1, 0, size.getZ() - 1);
            case COUNTERCLOCKWISE_90 -> boxMin.offset(0, 0, size.getX() - 1);
        };
        // Preserve the 2 decorative item frames inside the exported shack NBT
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(rotation)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);

        boolean ok = template.placeInWorld(level, rotatedOrigin, BlockPos.ZERO, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!ok) {
            Warfront.LOGGER.error("[Warfront] Failed to place woodland stash shack template at {}", boxMin);
            return;
        }

        ResourceKey<LootTable> lootTable = switch (Math.floorMod(themeIndex, 3)) {
            case 0 -> LOOT_HUNTING_STASH_VALUABLES;
            case 1 -> LOOT_HUNTING_STASH_ARMAMENT;
            default -> LOOT_HUNTING_STASH_MATERIALS;
        };
        long shackSeed = level.getSeed() ^ ((long) centerX * 912931L) ^ ((long) centerZ * 734287L) ^ themeIndex;

        for (int dx = 0; dx < size.getX(); dx++) {
            for (int dy = 0; dy < size.getY(); dy++) {
                for (int dz = 0; dz < size.getZ(); dz++) {
                    BlockPos p = boxMin.offset(dx, dy, dz);
                    BlockState placedState = level.getBlockState(p);
                    if (!placedState.isAir()) {
                        BlockPos imm = p.immutable();
                        allPlaced.add(imm);
                        if (snapshot != null) {
                            snapshot.recordOriginalState(imm, air);
                        }
                        if (dy == 0) {
                            MissionTemplatePlacer.buildTowerFoundationColumn(
                                    level, imm.getX(), imm.getZ(), baseY - 1, cobble, stoneBricks, allPlaced, snapshot);
                        }
                        if (placedState.is(Blocks.CHEST)) {
                            chestsOut.add(imm);
                            assignChestLootTable(level, imm, lootTable, shackSeed ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                        }
                    }
                }
            }
        }
    }

    private static BlockPos snapSpawnToBareTerrain(ServerLevel level, int x, int z, int fallbackY) {
        int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, x, z);
        int clampedY = (y == Integer.MIN_VALUE) ? fallbackY : Math.clamp(y, fallbackY - 6, fallbackY + 6);
        return new BlockPos(x, clampedY, z).immutable();
    }

    private static void carveHuntingStashConnectingPath(
            ServerLevel level,
            int x0, int z0, int x1, int z1,
            int[][] shackBoxes,
            int anchorY,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        int steps = Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0)) * 2 + 2;
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState dirtPath = Blocks.DIRT_PATH.defaultBlockState();
        BlockState coarseDirt = Blocks.COARSE_DIRT.defaultBlockState();
        BlockState mossyCobble = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        Set<Long> visitedCols = new HashSet<>();

        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int cx = (int) Math.round(x0 + (x1 - x0) * t);
            int cz = (int) Math.round(z0 + (z1 - z0) * t);

            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (Math.abs(ox) + Math.abs(oz) > 1) continue;
                    int px = cx + ox;
                    int pz = cz + oz;
                    long key = ChunkPos.asLong(px, pz);
                    if (!visitedCols.add(key)) continue;

                    boolean insideAnyShack = false;
                    for (int[] box : shackBoxes) {
                        if (px >= box[0] && px <= box[1] && pz >= box[2] && pz <= box[3]) {
                            insideAnyShack = true;
                            break;
                        }
                    }
                    if (insideAnyShack) continue;

                    int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, px, pz);
                    if (surfY == Integer.MIN_VALUE || Math.abs(surfY - anchorY) > 10) continue;

                    for (int cy = surfY; cy <= surfY + 5; cy++) {
                        BlockPos abovePos = new BlockPos(px, cy, pz);
                        BlockState st = level.getBlockState(abovePos);
                        if (!st.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(st)) {
                            MissionTemplatePlacer.placeStructureBlock(level, snapshot, abovePos, air, allPlaced);
                        }
                    }

                    BlockPos groundPos = new BlockPos(px, surfY - 1, pz);
                    BlockState ground = level.getBlockState(groundPos);
                    if ((ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.DIRT) || ground.is(Blocks.PODZOL)
                            || ground.is(Blocks.COARSE_DIRT) || ground.is(Blocks.ROOTED_DIRT) || ground.is(Blocks.MYCELIUM))
                            && level.getBlockState(groundPos.above()).isAir()) {
                        int h = Math.abs((px * 73856093) ^ (pz * 19349663));
                        BlockState pathBlock = (h % 10 == 0) ? mossyCobble : ((h % 4 == 0) ? coarseDirt : dirtPath);
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, groundPos, pathBlock, allPlaced);
                    }
                }
            }
        }
    }

    private static final ResourceLocation FOREST_SNIPING_BLIND_TOWER_TEMPLATE = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "forest/forest_sniping_blind_tower");

    public record ForestCanopyBlindsResult(
            BlockPos anchor,
            List<BlockPos> riflemanSpawnPositions,
            List<BlockPos> allStructureBlocks
    ) {}

    public static void buildForestSnipingBlindTowerSingle(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> sniperSpawns = new ArrayList<>();
        placeSingleSnipingBlindTower(level, anchor, snapshot, allPlaced, sniperSpawns);
    }

    public static ForestCanopyBlindsResult buildForestCanopyBlindsDetailed(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();
        List<BlockPos> defaultTowers = List.of(
                new BlockPos(bx - 9, by, bz - 7),
                new BlockPos(bx + 9, by, bz - 5),
                new BlockPos(bx, by, bz + 9)
        );
        return buildForestCanopyBlindsDetailed(level, defaultTowers, snapshot);
    }

    public static ForestCanopyBlindsResult buildForestCanopyBlindsDetailed(ServerLevel level, List<BlockPos> towerSpots, MissionSiteSnapshot snapshot) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> riflemanSpawns = new ArrayList<>();

        if (towerSpots == null || towerSpots.isEmpty()) {
            return new ForestCanopyBlindsResult(BlockPos.ZERO, riflemanSpawns, new ArrayList<>());
        }

        int sumX = 0;
        int sumY = 0;
        int sumZ = 0;
        for (BlockPos spot : towerSpots) {
            sumX += spot.getX();
            sumY += spot.getY();
            sumZ += spot.getZ();
            placeSingleSnipingBlindTower(level, spot, snapshot, allPlaced, riflemanSpawns);
        }

        BlockPos centroidAnchor = new BlockPos(
                sumX / towerSpots.size(),
                sumY / towerSpots.size(),
                sumZ / towerSpots.size()
        );
        return new ForestCanopyBlindsResult(centroidAnchor, riflemanSpawns, new ArrayList<>(allPlaced));
    }

    private static void placeSingleSnipingBlindTower(
            ServerLevel level,
            BlockPos towerCenter,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            List<BlockPos> riflemanSpawns
    ) {
        int cx = towerCenter.getX();
        int surfaceY = towerCenter.getY();
        int cz = towerCenter.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();

        // Clear immediate tree trunks/leaves intersecting the 7x7 tower column and sniper firing lines
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = -8; dz <= 8; dz++) {
                boolean insideTowerFootprint = Math.abs(dx) <= 4 && Math.abs(dz) <= 4;
                int minClearDy = insideTowerFootprint ? -3 : 12;
                int maxClearDy = insideTowerFootprint ? 24 : 21;
                for (int dy = minClearDy; dy <= maxClearDy; dy++) {
                    BlockPos p = new BlockPos(cx + dx, surfaceY + dy, cz + dz);
                    BlockState existing = level.getBlockState(p);
                    if (MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        if (snapshot != null) {
                            snapshot.setBlock(level, p, air, 3);
                        } else {
                            level.setBlock(p, air, 3);
                        }
                    }
                }
            }
        }

        Optional<StructureTemplate> templateOpt = level.getStructureManager().get(FOREST_SNIPING_BLIND_TOWER_TEMPLATE);
        if (templateOpt.isPresent()) {
            StructureTemplate template = templateOpt.get();
            // Template size is 7x22x7; ground footing layer is Y=0 (baseY = surfaceY - 1)
            int baseY = surfaceY - 1;
            BlockPos boxMin = new BlockPos(cx - 3, baseY, cz - 3);
            if (MissionTemplatePlacer.placeUnrotatedTemplate(level, template, boxMin, snapshot, true)) {
                BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
                for (int dx = 0; dx < 7; dx++) {
                    for (int dz = 0; dz < 7; dz++) {
                        for (int dy = 0; dy < 22; dy++) {
                            cursor.set(boxMin.getX() + dx, baseY + dy, boxMin.getZ() + dz);
                            BlockState st = level.getBlockState(cursor);
                            if (!st.isAir()) {
                                BlockPos imm = cursor.immutable();
                                allPlaced.add(imm);
                                if (snapshot != null) {
                                    snapshot.recordOriginalState(imm, air);
                                }
                                if (dy == 0) {
                                    MissionTemplatePlacer.buildTowerFoundationColumn(
                                            level, imm.getX(), imm.getZ(), baseY - 1,
                                            cobble, stoneBricks, allPlaced, snapshot
                                    );
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3 Rifleman sniper spots on the elevated platform (template Y=16 -> world Y = surfaceY + 15)
        int deckStandingY = surfaceY + 15;
        riflemanSpawns.add(new BlockPos(cx - 2, deckStandingY, cz - 1));
        riflemanSpawns.add(new BlockPos(cx + 2, deckStandingY, cz - 1));
        riflemanSpawns.add(new BlockPos(cx, deckStandingY, cz + 2));
    }

    private static final ResourceLocation FOREST_UNDERGROUND_BUNKER_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "forest/forest_underground_bunker");

    public record ForestUndergroundBunkerResult(
            BlockPos anchor,
            List<BlockPos> storageTargetPositions,
            List<BlockPos> legionnaireSpawns,
            List<BlockPos> rapidbowSpawns,
            List<BlockPos> warriorSpawns,
            List<BlockPos> eliteSpawns,
            BlockPos commanderSpawn,
            List<BlockPos> allStructureBlocks
    ) {}

    /**
     * Builds Mission 2.4 Forest Underground Bunker (FOREST_UNDERGROUND_BUNKER) from the 37x17x40 NBT template:
     * - Anchors template Y=10 flush to surface ground (origin = anchor - (18, 11, 20)).
     * - Selectively clears trees/foliage over the South surface entrance bulge and guard yard,
     *   preserving natural woodland canopy over the hidden underground rooms.
     * - Grounds sloped outer edges beneath the surface grass bulge with dirt foundation skirts while
     *   explicitly skipping the stairwell corridor so stairs stay clear.
     * - Dynamically discovers TNT and Ammo Rack targets in the Forward Storage Room.
     */
    public static ForestUndergroundBunkerResult buildForestUndergroundBunkerDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> storageTargets = new ArrayList<>();

        int bx = anchor.getX();
        int surfaceY = anchor.getY();
        int bz = anchor.getZ();
        BlockPos origin = new BlockPos(bx - 18, surfaceY - 11, bz - 20);

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState dirt = Blocks.DIRT.defaultBlockState();

        // 1. Selectively clear foliage/trees only over the South grass bulge & exterior guard yard
        for (int dx = -11; dx <= 11; dx++) {
            for (int dz = 5; dz <= 23; dz++) {
                for (int dy = -4; dy <= 28; dy++) {
                    BlockPos p = new BlockPos(bx + dx, surfaceY + dy, bz + dz);
                    BlockState existing = level.getBlockState(p);
                    if (!existing.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        MissionTemplatePlacer.placeStructureBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        // 2. Place native 37x17x40 NBT template (records pre-existing subterranean earth into snapshot)
        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, FOREST_UNDERGROUND_BUNKER_TEMPLATE);
        if (templateOpt.isPresent()) {
            StructureTemplate template = templateOpt.get();
            MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, true);

            Vec3i size = template.getSize();
            int sizeX = size.getX(); // 37
            int sizeY = size.getY(); // 17
            int sizeZ = size.getZ(); // 40

            for (int dx = 0; dx < sizeX; dx++) {
                for (int dy = 0; dy < sizeY; dy++) {
                    for (int dz = 0; dz < sizeZ; dz++) {
                        BlockPos p = origin.offset(dx, dy, dz);
                        BlockState st = level.getBlockState(p);
                        if (!st.isAir()) {
                            BlockPos imm = p.immutable();
                            allPlaced.add(imm);
                            if (snapshot != null && dy >= 10) {
                                snapshot.recordOriginalState(imm, air);
                            }
                            boolean overStairwell = (dx >= 15 && dx <= 21 && dz >= 21 && dz <= 36);
                            if (dy == 10 && dz >= 24 && !overStairwell && !st.is(Blocks.STONE_BRICK_STAIRS)) {
                                MissionTemplatePlacer.buildTowerFoundationColumn(
                                        level, imm.getX(), imm.getZ(), surfaceY - 2, dirt, dirt, allPlaced, snapshot);
                            }
                            // Dynamically discover TNT & Ammo Rack blocks inside Forward Storage Room (dx=14..22, dz=1..8, dy=1..5)
                            if (dx >= 14 && dx <= 22 && dz >= 1 && dz <= 8 && dy >= 1 && dy <= 5
                                    && (st.is(Blocks.TNT) || st.is(WarfrontBlocks.AMMO_RACK.get()))) {
                                storageTargets.add(imm);
                            }
                        } else if (dy <= 9 && isInsideSubterraneanBunkerVolume(dx, dy, dz)) {
                            // Include carved underground room/stairwell cavities for crater-free post-restart backfill
                            allPlaced.add(p.immutable());
                        }
                    }
                }
            }
        }

        // 3. Exact 11 garrison spawn coordinates verified inside the 37x17x40 rooms (Y=1)
        List<BlockPos> legionnaireSpawns = List.of(
                origin.offset(15, 1, 20),
                origin.offset(21, 1, 20)
        );
        List<BlockPos> rapidbowSpawns = List.of(
                origin.offset(16, 1, 22),
                origin.offset(20, 1, 22)
        );
        List<BlockPos> warriorSpawns = List.of(
                origin.offset(2, 1, 16),
                origin.offset(7, 1, 16),
                origin.offset(3, 1, 18),
                origin.offset(7, 1, 19)
        );
        List<BlockPos> eliteSpawns = List.of(
                origin.offset(29, 1, 15),
                origin.offset(33, 1, 15)
        );
        BlockPos commanderSpawn = origin.offset(31, 1, 24);

        return new ForestUndergroundBunkerResult(
                anchor,
                storageTargets,
                legionnaireSpawns,
                rapidbowSpawns,
                warriorSpawns,
                eliteSpawns,
                commanderSpawn,
                new ArrayList<>(allPlaced)
        );
    }

    private static boolean isInsideSubterraneanBunkerVolume(int dx, int dy, int dz) {
        if (dy >= 1 && dy <= 5) {
            boolean inStorage = (dx >= 14 && dx <= 22 && dz >= 0 && dz <= 10);
            boolean inMiddle = (dx >= 14 && dx <= 22 && dz >= 10 && dz <= 21);
            boolean inLeftWing = (dx >= 0 && dx <= 10 && dz >= 12 && dz <= 26);
            boolean inRightWing = (dx >= 26 && dx <= 36 && dz >= 12 && dz <= 26);
            boolean inHallways = (dx >= 10 && dx <= 26 && dz >= 15 && dz <= 19);
            boolean inBottomLanding = (dx >= 15 && dx <= 21 && dz >= 21 && dz <= 24);
            if (inStorage || inMiddle || inLeftWing || inRightWing || inHallways || inBottomLanding) {
                return true;
            }
        }
        return dx >= 15 && dx <= 21 && dz >= 24 && dz <= 33 && dy >= 1;
    }
}
