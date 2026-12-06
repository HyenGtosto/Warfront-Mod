package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.BarbedWireBlock;
import com.warfront.block.WarfrontBlocks;
import com.warfront.mission.WeightedMissionSelector;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Structure builders for Hard-tier mission objectives (Strongpoint Pillbox, Commander Camp,
 * Heavy Mortar Emplacement, and Broadcast Warhorn Tower).
 */
public final class HardMissionStructures {

    private HardMissionStructures() {
    }

    private static final ResourceLocation STRONGPOINT_PILLBOX_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "universal/pillager_strongpoint_pillbox");
    public static final ResourceKey<LootTable> STRONGPOINT_CHEST_LOOT = ResourceKey.create(
            Registries.LOOT_TABLE,
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/strongpoint_pillbox_loot")
    );

    public record StrongpointResult(
            List<BlockPos> structureBlocks,
            List<BlockPos> munitionsTargets,
            List<BlockPos> chestPositions,
            List<BlockPos> rapidbowSpawns,
            List<Float> rapidbowYaws,
            List<BlockPos> trenchRangedSpawns,
            BlockPos commanderSpawn,
            BlockPos eliteSpawn,
            List<BlockPos> infantrySpawns,
            Rotation rotation
    ) {}

    private record BiomeTerrainPalette(
            BlockState[] surfaceVariants,
            BlockState[] subVariants,
            BlockState[] pathVariants,
            BlockState retainingBlock
    ) {}

    private static BiomeTerrainPalette resolveBiomeTerrainPalette(ServerLevel level, BlockPos anchor) {
        Holder<Biome> biome = level.getNoiseBiome(anchor.getX() >> 2, anchor.getY() >> 2, anchor.getZ() >> 2);
        String biomePath = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");

        if (biome.is(BiomeTags.IS_BADLANDS)) {
            return new BiomeTerrainPalette(
                    new BlockState[]{
                            Blocks.RED_SAND.defaultBlockState(),
                            Blocks.TERRACOTTA.defaultBlockState(),
                            Blocks.ORANGE_TERRACOTTA.defaultBlockState(),
                            Blocks.COARSE_DIRT.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.TERRACOTTA.defaultBlockState(),
                            Blocks.RED_SANDSTONE.defaultBlockState(),
                            Blocks.ORANGE_TERRACOTTA.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.COARSE_DIRT.defaultBlockState(),
                            Blocks.RED_SANDSTONE.defaultBlockState(),
                            Blocks.TERRACOTTA.defaultBlockState()
                    },
                    Blocks.RED_SANDSTONE.defaultBlockState()
            );
        }
        if (biome.is(BiomeTags.IS_BEACH) || biomePath.contains("desert")) {
            return new BiomeTerrainPalette(
                    new BlockState[]{
                            Blocks.SAND.defaultBlockState(),
                            Blocks.SANDSTONE.defaultBlockState(),
                            Blocks.SMOOTH_SANDSTONE.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.SANDSTONE.defaultBlockState(),
                            Blocks.CUT_SANDSTONE.defaultBlockState(),
                            Blocks.SMOOTH_SANDSTONE.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.SMOOTH_SANDSTONE.defaultBlockState(),
                            Blocks.SANDSTONE.defaultBlockState(),
                            Blocks.COARSE_DIRT.defaultBlockState()
                    },
                    Blocks.SANDSTONE.defaultBlockState()
            );
        }
        if (biomePath.contains("stony_peaks") || biomePath.contains("stony_shore")) {
            return new BiomeTerrainPalette(
                    new BlockState[]{
                            Blocks.STONE.defaultBlockState(),
                            Blocks.ANDESITE.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState(),
                            Blocks.GRAVEL.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.STONE.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState(),
                            Blocks.ANDESITE.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.GRAVEL.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState(),
                            Blocks.ANDESITE.defaultBlockState()
                    },
                    Blocks.COBBLESTONE.defaultBlockState()
            );
        }
        if (biomePath.contains("frozen_peaks")
                || biomePath.contains("jagged_peaks")
                || biomePath.contains("snowy_slopes")
                || biomePath.contains("ice_spikes")
                || biomePath.contains("snowy")
                || biomePath.contains("frozen")
                || biomePath.contains("grove")) {
            return new BiomeTerrainPalette(
                    new BlockState[]{
                            Blocks.SNOW_BLOCK.defaultBlockState(),
                            Blocks.SNOW_BLOCK.defaultBlockState(),
                            Blocks.COARSE_DIRT.defaultBlockState(),
                            Blocks.GRAVEL.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.DIRT.defaultBlockState(),
                            Blocks.COARSE_DIRT.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState(),
                            Blocks.ANDESITE.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.GRAVEL.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState(),
                            Blocks.COARSE_DIRT.defaultBlockState()
                    },
                    Blocks.COBBLESTONE.defaultBlockState()
            );
        }
        if (biomePath.contains("old_growth_pine_taiga") || biomePath.contains("old_growth_spruce_taiga")) {
            return new BiomeTerrainPalette(
                    new BlockState[]{
                            Blocks.PODZOL.defaultBlockState(),
                            Blocks.PODZOL.defaultBlockState(),
                            Blocks.COARSE_DIRT.defaultBlockState(),
                            Blocks.DIRT.defaultBlockState(),
                            Blocks.MOSSY_COBBLESTONE.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.DIRT.defaultBlockState(),
                            Blocks.COARSE_DIRT.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.COARSE_DIRT.defaultBlockState(),
                            Blocks.GRAVEL.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState()
                    },
                    Blocks.COBBLESTONE.defaultBlockState()
            );
        }
        if (biomePath.contains("mushroom_fields")) {
            return new BiomeTerrainPalette(
                    new BlockState[]{
                            Blocks.MYCELIUM.defaultBlockState(),
                            Blocks.MYCELIUM.defaultBlockState(),
                            Blocks.DIRT.defaultBlockState(),
                            Blocks.COARSE_DIRT.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.DIRT.defaultBlockState(),
                            Blocks.COBBLESTONE.defaultBlockState()
                    },
                    new BlockState[]{
                            Blocks.COARSE_DIRT.defaultBlockState(),
                            Blocks.GRAVEL.defaultBlockState()
                    },
                    Blocks.COBBLESTONE.defaultBlockState()
            );
        }
        return new BiomeTerrainPalette(
                new BlockState[]{
                        Blocks.GRASS_BLOCK.defaultBlockState(),
                        Blocks.GRASS_BLOCK.defaultBlockState(),
                        Blocks.GRASS_BLOCK.defaultBlockState(),
                        Blocks.COARSE_DIRT.defaultBlockState(),
                        Blocks.DIRT.defaultBlockState(),
                        Blocks.GRAVEL.defaultBlockState(),
                        Blocks.COBBLESTONE.defaultBlockState()
                },
                new BlockState[]{
                        Blocks.DIRT.defaultBlockState(),
                        Blocks.COARSE_DIRT.defaultBlockState(),
                        Blocks.ROOTED_DIRT.defaultBlockState(),
                        Blocks.COBBLESTONE.defaultBlockState(),
                        Blocks.ANDESITE.defaultBlockState(),
                        Blocks.GRAVEL.defaultBlockState()
                },
                new BlockState[]{
                        Blocks.COARSE_DIRT.defaultBlockState(),
                        Blocks.GRAVEL.defaultBlockState(),
                        Blocks.COBBLESTONE.defaultBlockState()
                },
                Blocks.COBBLESTONE.defaultBlockState()
        );
    }

    private static double hash01(long seed, int x, int z) {
        long h = WeightedMissionSelector.mix64(seed ^ (x * 73856093L) ^ (z * 19349663L));
        return ((h >>> 11) & 0x1FFFFFL) / (double) 0x200000L;
    }

    private static double smoothValueNoise(long seed, double x, double z, double scale) {
        double gx = x / scale;
        double gz = z / scale;
        int ix = (int) Math.floor(gx);
        int iz = (int) Math.floor(gz);
        double fx = gx - ix;
        double fz = gz - iz;
        double ux = fx * fx * (3.0 - 2.0 * fx);
        double uz = fz * fz * (3.0 - 2.0 * fz);
        double v00 = hash01(seed, ix, iz);
        double v10 = hash01(seed, ix + 1, iz);
        double v01 = hash01(seed, ix, iz + 1);
        double v11 = hash01(seed, ix + 1, iz + 1);
        double nx0 = v00 + (v10 - v00) * ux;
        double nx1 = v01 + (v11 - v01) * ux;
        return nx0 + (nx1 - nx0) * uz;
    }

    private static BlockState pickOrganicVariant(BlockState[] pool, long seed, int wx, int wz, double patchScale) {
        if (pool.length == 1) {
            return pool[0];
        }
        double n = smoothValueNoise(seed, wx, wz, patchScale) * 0.65 + hash01(seed ^ 0x5A17L, wx, wz) * 0.35;
        int idx = Math.clamp((int) Math.floor(n * pool.length), 0, pool.length - 1);
        return pool[idx];
    }

    private static int[] rotateOffset(int dx, int dz, Rotation rotation) {
        return switch (rotation) {
            case CLOCKWISE_90 -> new int[]{-dz, dx};
            case CLOCKWISE_180 -> new int[]{-dx, -dz};
            case COUNTERCLOCKWISE_90 -> new int[]{dz, -dx};
            case NONE -> new int[]{dx, dz};
        };
    }

    private static float rotateYaw(float baseYaw, Rotation rotation) {
        return switch (rotation) {
            case CLOCKWISE_90 -> (baseYaw + 90.0F) % 360.0F;
            case CLOCKWISE_180 -> (baseYaw + 180.0F) % 360.0F;
            case COUNTERCLOCKWISE_90 -> (baseYaw + 270.0F) % 360.0F;
            case NONE -> baseYaw;
        };
    }

    private static boolean isInsidePillboxFootprint(int dx, int dz) {
        return Math.abs(dx) <= 7 && Math.abs(dz) <= 7 && !(Math.abs(dx) == 7 && Math.abs(dz) == 7);
    }

    private static boolean isStrongpointApproachSector(int dx, int dz) {
        boolean rearApproach = (dz >= 7 && dz <= 15 && Math.abs(dx) <= 1);
        boolean westFlankBreak = (dx <= -7 && dx >= -15 && (dz == 0 || dz == 1));
        return rearApproach || westFlankBreak;
    }

    private static double strongpointMoundRadius(int dx, int dz, long siteSeed) {
        if (dx == 0 && dz == 0) {
            return 10.25;
        }
        double angle = Math.atan2(dz, dx);
        double p1 = ((WeightedMissionSelector.mix64(siteSeed ^ 0x243F6A88L) >>> 16) & 0xFFFFL) * (Math.PI * 2.0 / 65536.0);
        double p2 = ((WeightedMissionSelector.mix64(siteSeed ^ 0x85A308D3L) >>> 16) & 0xFFFFL) * (Math.PI * 2.0 / 65536.0);
        return 10.25 + 0.40 * Math.sin(3.0 * angle + p1) + 0.25 * Math.cos(5.0 * angle + p2);
    }

    private static boolean isInsideWireRegion(int dx, int dz, long siteSeed) {
        return Math.hypot(dx, dz) <= strongpointMoundRadius(dx, dz, siteSeed) + 3.45;
    }

    private static boolean isMunitionsTarget(BlockState state) {
        return state.is(WarfrontBlocks.AMMO_RACK.get()) || state.is(Blocks.TNT);
    }

    private static void setStrongpointBlock(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allBlocks
    ) {
        BlockPos imm = pos.immutable();
        if (snapshot != null) {
            snapshot.setBlock(level, imm, state, Block.UPDATE_CLIENTS);
        } else {
            level.setBlock(imm, state, Block.UPDATE_CLIENTS);
        }
        if (!state.isAir()) {
            allBlocks.add(imm);
        }
    }

    private static void clearStrongpointBlock(ServerLevel level, BlockPos pos, MissionSiteSnapshot snapshot) {
        BlockState cur = level.getBlockState(pos);
        if (cur.isAir()) {
            return;
        }
        BlockState air = Blocks.AIR.defaultBlockState();
        if (snapshot != null) {
            snapshot.setBlock(level, pos, air, Block.UPDATE_CLIENTS);
        } else {
            level.setBlock(pos, air, Block.UPDATE_CLIENTS);
        }
    }

    /**
     * Builds the reworked 29x29 WW2 Strongpoint Pillbox site:
     * - Circular organic biome-matched mound with varied skirt elevation, depth, and block mix
     * - Rotated 15x7x15 native NBT WW2 pillbox (`universal/pillager_strongpoint_pillbox`)
     * - Circular 1.5-deep fixed-Y trench dug only into existing solid terrain (mixed plank & cobble slabs, no synthetic dirt)
     * - Circular outer barbed wire ring (`warfront:barbed_wire`) hugging natural ground with rear & flank entry breaks
     */
    public static StrongpointResult buildStrongpointPillbox(
            ServerLevel level,
            BlockPos anchor,
            Rotation rotation,
            long siteSeed,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allBlocks = new LinkedHashSet<>();
        List<BlockPos> munitionsTargets = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();
        List<BlockPos> rapidbowSpawns = new ArrayList<>();
        List<Float> rapidbowYaws = new ArrayList<>();
        List<BlockPos> trenchRangedSpawns = new ArrayList<>();
        List<BlockPos> infantrySpawns = new ArrayList<>();

        int ax = anchor.getX();
        int groundY = anchor.getY() - 1;
        int pillboxY = groundY + 2;
        int az = anchor.getZ();

        BiomeTerrainPalette palette = resolveBiomeTerrainPalette(level, anchor);

        // 0. Non-destructive foliage clear over circular footprint (preserves natural hills)
        for (int dx = -15; dx <= 15; dx++) {
            for (int dz = -15; dz <= 15; dz++) {
                if (dx * dx + dz * dz > 15 * 15) {
                    continue;
                }
                int wx = ax + dx;
                int wz = az + dz;
                for (int y = groundY - 2; y <= groundY + 14; y++) {
                    BlockPos p = new BlockPos(wx, y, wz);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(bs)) {
                            clearStrongpointBlock(level, p, snapshot);
                        }
                    }
                }
            }
        }

        // 1. Circular organic biome-matched mound (varied elevation, blend depth, and surface mix)
        Set<Long> moundColumns = new HashSet<>();
        for (int dx = -12; dx <= 12; dx++) {
            for (int dz = -12; dz <= 12; dz++) {
                double dist = Math.hypot(dx, dz);
                double rMound = strongpointMoundRadius(dx, dz, siteSeed);
                boolean insideFootprint = isInsidePillboxFootprint(dx, dz);
                if (!insideFootprint && dist > rMound) {
                    continue;
                }

                int[] off = rotateOffset(dx, dz, rotation);
                int wx = ax + off[0];
                int wz = az + off[1];
                moundColumns.add(BlockPos.asLong(wx, 0, wz));

                int moundTopY;
                boolean isPathTile = false;
                if (insideFootprint) {
                    moundTopY = groundY + 1;
                } else if (dz >= 8 && Math.abs(dx) <= 1) {
                    isPathTile = true;
                    moundTopY = (dz == 8) ? (groundY + 2) : (dz <= 9 ? (groundY + 1) : groundY);
                } else if (dx <= -8 && (dz == 0 || dz == 1)) {
                    isPathTile = true;
                    moundTopY = (dx >= -9) ? (groundY + 1) : groundY;
                } else {
                    double edgeFrac = (rMound - dist) / Math.max(0.5, rMound - 7.0);
                    double elevNoise = smoothValueNoise(siteSeed ^ 0x11A3L, wx, wz, 2.8);
                    boolean nearEmbrasureSlit =
                            (Math.abs(dx) <= 2 && dz < 0 && dist <= 9.5)
                            || (Math.abs(dz) <= 2 && dist <= 9.5);
                    if (!nearEmbrasureSlit && edgeFrac > 0.45 && elevNoise > 0.36) {
                        moundTopY = groundY + 2;
                    } else if (edgeFrac > 0.14 || elevNoise > 0.46) {
                        moundTopY = groundY + 1;
                    } else {
                        moundTopY = groundY;
                    }
                }

                for (int y = moundTopY + 1; y <= groundY + 10; y++) {
                    BlockPos p = new BlockPos(wx, y, wz);
                    if (level.hasChunkAt(p)) {
                        clearStrongpointBlock(level, p, snapshot);
                    }
                }

                int minBlendDepth = 1 + (int) (hash01(siteSeed ^ 0x33B7L, wx, wz) * 3.0);
                for (int depth = 1; depth <= 10; depth++) {
                    BlockPos subPos = new BlockPos(wx, moundTopY - depth, wz);
                    if (!level.hasChunkAt(subPos)) {
                        break;
                    }
                    BlockState existing = level.getBlockState(subPos);
                    if (depth > minBlendDepth && existing.blocksMotion() && existing.getFluidState().isEmpty()) {
                        break;
                    }
                    BlockState fill = (depth <= 2)
                            ? pickOrganicVariant(palette.subVariants(), siteSeed ^ 0x44C9L, wx + depth, wz - depth, 3.2)
                            : palette.retainingBlock();
                    setStrongpointBlock(level, subPos, fill, snapshot, allBlocks);
                }

                BlockState topState = isPathTile
                        ? pickOrganicVariant(palette.pathVariants(), siteSeed ^ 0x22B5L, wx, wz, 2.5)
                        : pickOrganicVariant(palette.surfaceVariants(), siteSeed ^ 0x18D1L, wx, wz, 3.0);
                setStrongpointBlock(level, new BlockPos(wx, moundTopY, wz), topState, snapshot, allBlocks);
            }
        }

        // 2. Place native 15x7x15 WW2 Pillbox NBT template elevated at groundY + 2
        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, STRONGPOINT_PILLBOX_TEMPLATE);
        if (templateOpt.isPresent()) {
            StructureTemplate template = templateOpt.get();
            Vec3i size = template.getSize();
            BlockPos minCorner = new BlockPos(ax - 7, pillboxY, az - 7);
            BlockPos placeOrigin = MissionTemplatePlacer.computeOriginForMinCorner(minCorner, size, rotation);
            BoundingBox box = MissionTemplatePlacer.placeRotatedTemplate(level, template, placeOrigin, rotation, snapshot, false);
            if (box != null) {
                long chestSeed = siteSeed ^ 0x57A091B07L;
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int y = box.minY(); y <= box.maxY(); y++) {
                        for (int z = box.minZ(); z <= box.maxZ(); z++) {
                            BlockPos p = new BlockPos(x, y, z);
                            if (!level.hasChunkAt(p)) continue;
                            BlockState bs = level.getBlockState(p);
                            if (!bs.isAir()) {
                                BlockPos imm = p.immutable();
                                allBlocks.add(imm);
                                if (isMunitionsTarget(bs)) {
                                    munitionsTargets.add(imm);
                                } else if (bs.is(Blocks.CHEST)) {
                                    chestPositions.add(imm);
                                    ForestMissionStructures.assignChestLootTable(level, imm, STRONGPOINT_CHEST_LOOT, chestSeed++);
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Circular 1.5-deep dug-only fixed-Y trench (never creates dirt where space is empty)
        int trenchRimY = groundY;
        int trenchFloorY = groundY - 1;
        BlockState plankSlab = Blocks.SPRUCE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
        BlockState cobbleSlab = Blocks.COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);

        Set<Long> trenchColumns = new HashSet<>();
        record DugTrenchTile(int localDx, int localDz, BlockPos floorPos) {}
        List<DugTrenchTile> dugTrenchTiles = new ArrayList<>();

        for (int dx = -14; dx <= 14; dx++) {
            for (int dz = -14; dz <= 14; dz++) {
                if (isStrongpointApproachSector(dx, dz)) {
                    continue;
                }
                double dist = Math.hypot(dx, dz);
                double rMound = strongpointMoundRadius(dx, dz, siteSeed);
                double rTrench = rMound + 1.65;
                if (dist <= rMound + 0.55 || Math.abs(dist - rTrench) > 0.72) {
                    continue;
                }

                int[] off = rotateOffset(dx, dz, rotation);
                int wx = ax + off[0];
                int wz = az + off[1];
                long colKey = BlockPos.asLong(wx, 0, wz);
                if (moundColumns.contains(colKey)) {
                    continue;
                }

                int bareStandY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
                if (bareStandY == Integer.MIN_VALUE) {
                    continue;
                }
                int naturalGroundY = bareStandY - 1;
                if (naturalGroundY < trenchRimY || naturalGroundY > trenchRimY + 4) {
                    continue;
                }

                BlockPos rimPos = new BlockPos(wx, trenchRimY, wz);
                BlockPos floorPos = new BlockPos(wx, trenchFloorY, wz);
                BlockPos baseSupportPos = new BlockPos(wx, trenchFloorY - 1, wz);
                if (!level.hasChunkAt(rimPos)) {
                    continue;
                }
                BlockState rimState = level.getBlockState(rimPos);
                BlockState floorExisting = level.getBlockState(floorPos);
                BlockState belowState = level.getBlockState(baseSupportPos);
                if (!rimState.blocksMotion() || !rimState.getFluidState().isEmpty()
                        || !floorExisting.blocksMotion() || !floorExisting.getFluidState().isEmpty()
                        || !belowState.blocksMotion() || !belowState.getFluidState().isEmpty()) {
                    continue;
                }

                int clearTopY = Math.max(naturalGroundY + 3, trenchRimY + 4);
                for (int y = trenchRimY; y <= clearTopY; y++) {
                    clearStrongpointBlock(level, new BlockPos(wx, y, wz), snapshot);
                }

                double slabNoise = smoothValueNoise(siteSeed ^ 0x77E1L, wx, wz, 2.6) * 0.65
                        + hash01(siteSeed ^ 0x99F3L, wx, wz) * 0.35;
                BlockState floorSlab = (slabNoise < 0.52) ? plankSlab : cobbleSlab;
                setStrongpointBlock(level, floorPos, floorSlab, snapshot, allBlocks);

                trenchColumns.add(colKey);
                dugTrenchTiles.add(new DugTrenchTile(dx, dz, floorPos.immutable()));
            }
        }

        // 4. Circular outer barbed wire ring outside the trench, hugging natural terrain with 2 entrance breaks
        List<BlockPos> placedWirePositions = new ArrayList<>();
        BlockState defaultWire = WarfrontBlocks.BARBED_WIRE.get().defaultBlockState();
        for (int dx = -15; dx <= 15; dx++) {
            for (int dz = -15; dz <= 15; dz++) {
                if (!isInsideWireRegion(dx, dz, siteSeed) || isStrongpointApproachSector(dx, dz)) {
                    continue;
                }
                boolean touchesOutside = false;
                for (int ox = -1; ox <= 1 && !touchesOutside; ox++) {
                    for (int oz = -1; oz <= 1; oz++) {
                        if (ox == 0 && oz == 0) continue;
                        if (!isInsideWireRegion(dx + ox, dz + oz, siteSeed)) {
                            touchesOutside = true;
                            break;
                        }
                    }
                }
                if (!touchesOutside) {
                    continue;
                }

                int[] off = rotateOffset(dx, dz, rotation);
                int wx = ax + off[0];
                int wz = az + off[1];
                long colKey = BlockPos.asLong(wx, 0, wz);
                if (moundColumns.contains(colKey) || trenchColumns.contains(colKey)) {
                    continue;
                }

                int bareStandY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
                if (bareStandY == Integer.MIN_VALUE || Math.abs((bareStandY - 1) - groundY) > 3) {
                    continue;
                }

                BlockPos supportPos = new BlockPos(wx, bareStandY - 1, wz);
                BlockPos wirePos = new BlockPos(wx, bareStandY, wz);
                if (!level.hasChunkAt(wirePos)) {
                    continue;
                }
                BlockState supportState = level.getBlockState(supportPos);
                BlockState atWire = level.getBlockState(wirePos);
                if (!supportState.blocksMotion() || !supportState.getFluidState().isEmpty()
                        || !MissionSiteAnchorResolver.isIgnorableSurfaceFeature(atWire)) {
                    continue;
                }

                setStrongpointBlock(level, wirePos, defaultWire, snapshot, allBlocks);
                placedWirePositions.add(wirePos.immutable());
            }
        }
        // Resolve connected wire shapes (STRAIGHT, CORNER, END) after all ring pieces exist
        for (BlockPos wirePos : placedWirePositions) {
            BlockState connected = BarbedWireBlock.computeConnectedState(level, wirePos, defaultWire);
            level.setBlock(wirePos, connected, Block.UPDATE_CLIENTS);
        }

        // 5. Compute rotated garrison spawn positions
        int interiorY = pillboxY + 1;

        // 3 Rapidbows directly behind the North, West, and East embrasure openings
        int[][] rapidbowLocal = {{0, -6}, {-6, 0}, {6, 0}};
        float[] rapidbowBaseYaws = {180.0F, 90.0F, 270.0F};
        for (int i = 0; i < rapidbowLocal.length; i++) {
            int[] off = rotateOffset(rapidbowLocal[i][0], rapidbowLocal[i][1], rotation);
            rapidbowSpawns.add(new BlockPos(ax + off[0], interiorY, az + off[1]));
            rapidbowYaws.add(rotateYaw(rapidbowBaseYaws[i], rotation));
        }

        // 3 Trench Ranged defenders placed dynamically onto actually dug trench tiles (or mound skirt fallback)
        int[][] trenchTargetLocal = {{0, -12}, {-12, -3}, {12, 0}};
        for (int[] targetLocal : trenchTargetLocal) {
            BlockPos chosen = null;
            double bestDistSq = Double.MAX_VALUE;
            for (DugTrenchTile tile : dugTrenchTiles) {
                boolean tooClose = false;
                for (BlockPos prev : trenchRangedSpawns) {
                    if (prev.distSqr(tile.floorPos()) < 25.0D) {
                        tooClose = true;
                        break;
                    }
                }
                if (tooClose) {
                    continue;
                }
                double dSq = (tile.localDx() - targetLocal[0]) * (double) (tile.localDx() - targetLocal[0])
                        + (tile.localDz() - targetLocal[1]) * (double) (tile.localDz() - targetLocal[1]);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    chosen = tile.floorPos();
                }
            }
            if (chosen == null) {
                int[] fallbackOff = rotateOffset(
                        Integer.signum(targetLocal[0]) * 9,
                        Integer.signum(targetLocal[1]) * 9,
                        rotation
                );
                int fx = ax + fallbackOff[0];
                int fz = az + fallbackOff[1];
                int standY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, fx, fz);
                chosen = new BlockPos(fx, standY != Integer.MIN_VALUE ? standY : groundY + 2, fz);
            }
            trenchRangedSpawns.add(chosen);
        }

        int[] cmdOff = rotateOffset(0, -1, rotation);
        BlockPos commanderSpawn = new BlockPos(ax + cmdOff[0], interiorY, az + cmdOff[1]);

        int[] eliteOff = rotateOffset(0, 1, rotation);
        BlockPos eliteSpawn = new BlockPos(ax + eliteOff[0], interiorY, az + eliteOff[1]);

        int[][] infantryLocal = {{-2, 4}, {2, 4}, {0, -3}};
        for (int[] il : infantryLocal) {
            int[] off = rotateOffset(il[0], il[1], rotation);
            infantrySpawns.add(new BlockPos(ax + off[0], interiorY, az + off[1]));
        }

        Warfront.LOGGER.info(
                "[Warfront] Built Strongpoint WW2 Pillbox (rot={}, anchor={}, munitions={}, chests={}).",
                rotation, anchor, munitionsTargets.size(), chestPositions.size()
        );

        return new StrongpointResult(
                new ArrayList<>(allBlocks),
                munitionsTargets,
                chestPositions,
                rapidbowSpawns,
                rapidbowYaws,
                trenchRangedSpawns,
                commanderSpawn,
                eliteSpawn,
                infantrySpawns,
                rotation
        );
    }

    private static final ResourceLocation COMMANDER_CAMP_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "universal/pillager_commander_camp");

    public record OfficerCampResult(
            List<BlockPos> structureBlocks,
            BlockPos warDeskPos,
            List<BlockPos> warDeskPositions,
            BlockPos commanderSpawnPos,
            List<BlockPos> bodyguardSpawnPositions,
            List<BlockPos> outerPatrolSpawnPositions
    ) {}

    private static boolean isTrimmedCampCorner(int x, int z, int sizeX, int sizeZ) {
        int ex = Math.min(x, sizeX - 1 - x);
        int ez = Math.min(z, sizeZ - 1 - z);
        return (ex == 0 && ez < 4) || (ez == 0 && ex < 4) || (ex == 1 && ez == 1);
    }

    /**
     * Places the native NBT Pillager Commander Camp structure template (27x12x31).
     * Placed centered at the anchor with template Y=0 flush at groundY (anchor.getY() - 1):
     * - Fills structure_void/empty Y=0 tiles and sloped downward foundations using biome-matched
     *   organic blocks, skipping the 8-block trimmed corners (preserving natural blocks there).
     * - Populates soldier tent chests and commander double chests while leaving prop barrels empty.
     */
    public static OfficerCampResult buildOfficerCamp(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        Set<BlockPos> structureBlocksSet = new LinkedHashSet<>();
        List<BlockPos> warDeskPositions = new ArrayList<>();
        List<BlockPos> bodyguardSpawns = new ArrayList<>();
        List<BlockPos> patrolSpawns = new ArrayList<>();

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, COMMANDER_CAMP_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new OfficerCampResult(new ArrayList<>(structureBlocksSet), anchor, warDeskPositions, anchor, bodyguardSpawns, patrolSpawns);
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        int groundY = anchor.getY() - 1;
        BlockPos origin = new BlockPos(anchor.getX() - halfX, groundY, anchor.getZ() - halfZ);

        // 1. Pre-clear surface foliage/brush over non-trimmed footprint & preserve natural corner columns
        Map<BlockPos, BlockState> savedCornerBlocks = new HashMap<>();
        for (int x = 0; x < sizeX; x++) {
            for (int z = 0; z < sizeZ; z++) {
                if (isTrimmedCampCorner(x, z, sizeX, sizeZ)) {
                    for (int y = 0; y < sizeY; y++) {
                        BlockPos cp = origin.offset(x, y, z);
                        if (level.hasChunkAt(cp)) {
                            savedCornerBlocks.put(cp.immutable(), level.getBlockState(cp));
                        }
                    }
                    continue;
                }
                int wx = origin.getX() + x;
                int wz = origin.getZ() + z;
                for (int y = groundY + 1; y <= groundY + 14; y++) {
                    BlockPos p = new BlockPos(wx, y, wz);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(bs)) {
                            clearStrongpointBlock(level, p, snapshot);
                        }
                    }
                }
            }
        }

        if (!MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, false)) {
            return new OfficerCampResult(new ArrayList<>(structureBlocksSet), anchor, warDeskPositions, anchor, bodyguardSpawns, patrolSpawns);
        }

        // 2. Restore original natural blocks in the 32 trimmed corner columns (corner trim never carves natural blocks)
        for (Map.Entry<BlockPos, BlockState> entry : savedCornerBlocks.entrySet()) {
            BlockPos cp = entry.getKey();
            BlockState origState = entry.getValue();
            if (level.hasChunkAt(cp) && !level.getBlockState(cp).equals(origState)) {
                level.setBlock(cp, origState, Block.UPDATE_CLIENTS);
            }
        }

        // 3. Fill Y=0 void/open floor tiles and downward slope foundations with biome-matched organic blocks
        BiomeTerrainPalette palette = resolveBiomeTerrainPalette(level, anchor);
        long campSeed = WeightedMissionSelector.mix64(anchor.asLong() ^ 0xC4A9B007L);
        for (int x = 0; x < sizeX; x++) {
            for (int z = 0; z < sizeZ; z++) {
                if (isTrimmedCampCorner(x, z, sizeX, sizeZ)) {
                    continue;
                }
                BlockPos y0Pos = origin.offset(x, 0, z);
                if (!level.hasChunkAt(y0Pos)) {
                    continue;
                }
                BlockState y0State = level.getBlockState(y0Pos);
                boolean needsY0SurfaceFill = !y0State.blocksMotion()
                        || !y0State.getFluidState().isEmpty()
                        || MissionSiteAnchorResolver.isIgnorableSurfaceFeature(y0State);

                for (int depth = 1; depth <= 10; depth++) {
                    BlockPos subPos = new BlockPos(y0Pos.getX(), groundY - depth, y0Pos.getZ());
                    if (!level.hasChunkAt(subPos)) {
                        break;
                    }
                    BlockState existing = level.getBlockState(subPos);
                    boolean replaceable = !existing.blocksMotion()
                            || !existing.getFluidState().isEmpty()
                            || existing.is(BlockTags.LEAVES);
                    if (!replaceable) {
                        break;
                    }
                    BlockState fill = (depth <= 2)
                            ? pickOrganicVariant(palette.subVariants(), campSeed ^ 0x44C9L, subPos.getX() + depth, subPos.getZ() - depth, 3.2)
                            : palette.retainingBlock();
                    setStrongpointBlock(level, subPos, fill, snapshot, structureBlocksSet);
                }

                if (needsY0SurfaceFill) {
                    BlockState surf = pickOrganicVariant(palette.surfaceVariants(), campSeed ^ 0x18D1L, y0Pos.getX(), y0Pos.getZ(), 3.0);
                    setStrongpointBlock(level, y0Pos, surf, snapshot, structureBlocksSet);
                }
            }
        }

        List<BlockPos> soldierChestPositions = new ArrayList<>();
        List<BlockPos> commanderChestPositions = new ArrayList<>();

        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    if (isTrimmedCampCorner(x, z, sizeX, sizeZ)) {
                        continue;
                    }
                    BlockPos p = origin.offset(x, y, z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState state = level.getBlockState(p);
                    if (!state.isAir()) {
                        BlockPos imm = p.immutable();
                        structureBlocksSet.add(imm);
                        if (state.is(WarfrontBlocks.COMMANDER_WAR_DESK.get())) {
                            warDeskPositions.add(imm);
                        } else if (state.is(Blocks.CHEST)) {
                            if (z >= 20) {
                                commanderChestPositions.add(imm);
                            } else {
                                soldierChestPositions.add(imm);
                            }
                        }
                    }
                }
            }
        }

        RandomSource random = level.getRandom();
        for (BlockPos cp : soldierChestPositions) {
            if (level.getBlockEntity(cp) instanceof ChestBlockEntity chest) {
                populateSoldierChest(chest, random);
            }
        }

        for (BlockPos cp : commanderChestPositions) {
            if (level.getBlockEntity(cp) instanceof ChestBlockEntity chest) {
                populateCommanderChest(chest, random);
            }
        }

        BlockPos warDeskMid;
        if (!warDeskPositions.isEmpty()) {
            int sumX = 0, sumY = 0, sumZ = 0;
            for (BlockPos p : warDeskPositions) {
                sumX += p.getX();
                sumY += p.getY();
                sumZ += p.getZ();
            }
            warDeskMid = new BlockPos(sumX / warDeskPositions.size(), sumY / warDeskPositions.size(), sumZ / warDeskPositions.size());
        } else {
            warDeskMid = origin.offset(13, 1, 24);
        }

        BlockPos commanderSpawn = origin.offset(13, 1, 22);

        bodyguardSpawns.add(origin.offset(10, 1, 23));
        bodyguardSpawns.add(origin.offset(16, 1, 23));

        patrolSpawns.add(origin.offset(13, 1, 8));
        patrolSpawns.add(origin.offset(8, 1, 13));
        patrolSpawns.add(origin.offset(18, 1, 13));
        patrolSpawns.add(origin.offset(13, 1, 17));

        Warfront.LOGGER.info("[Warfront] Placed Commander Camp (size {}x{}x{}) at {}. Located {} war desk blocks.",
                sizeX, sizeY, sizeZ, origin, warDeskPositions.size());

        return new OfficerCampResult(new ArrayList<>(structureBlocksSet), warDeskMid, warDeskPositions, commanderSpawn, bodyguardSpawns, patrolSpawns);
    }

    private static void populateSoldierChest(ChestBlockEntity chest, RandomSource random) {
        chest.clearContent();
        chest.setItem(2, new ItemStack(Items.ARROW, 16 + random.nextInt(17)));
        chest.setItem(4, new ItemStack(Items.BREAD, 4 + random.nextInt(5)));
        chest.setItem(11, new ItemStack(Items.IRON_INGOT, 3 + random.nextInt(6)));
        chest.setItem(15, new ItemStack(Items.EMERALD, 1 + random.nextInt(4)));
        if (random.nextBoolean()) {
            chest.setItem(20, new ItemStack(Items.CROSSBOW));
        }
    }

    private static void populateCommanderChest(ChestBlockEntity chest, RandomSource random) {
        chest.clearContent();
        chest.setItem(1, new ItemStack(Items.GOLDEN_APPLE, 1 + random.nextInt(2)));
        chest.setItem(3, new ItemStack(Items.DIAMOND, 1 + random.nextInt(3)));
        chest.setItem(5, new ItemStack(Items.EMERALD, 5 + random.nextInt(9)));
        chest.setItem(10, new ItemStack(Items.IRON_BLOCK, 1 + random.nextInt(2)));
        chest.setItem(13, new ItemStack(Items.TNT, 2 + random.nextInt(3)));
        chest.setItem(16, new ItemStack(Items.GUNPOWDER, 6 + random.nextInt(7)));
        chest.setItem(22, new ItemStack(Items.EXPERIENCE_BOTTLE, 4 + random.nextInt(5)));
        if (random.nextFloat() < 0.7F) {
            chest.setItem(24, new ItemStack(Items.SHIELD));
        }
    }

    public record ArtilleryBatteryResult(
            List<BlockPos> structureBlocks,
            List<BlockPos> mortarPositions,
            List<BlockPos> chestPositions,
            List<BlockPos> wallRangedSpawns,
            List<BlockPos> wallCannoneerSpawns,
            List<BlockPos> gateFighterSpawns,
            BlockPos eliteSpawn,
            BlockPos alchemistSpawn,
            Rotation rotation
    ) {}

    private static final ResourceLocation MORTAR_EMPLACEMENT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "universal/pillager_mortar_emplacement");

    /**
     * Places the 21x9x21 enclosed Pillager 4-Mortar Fortress template (`universal/pillager_mortar_emplacement`),
     * flush with ground (`originY = anchor.getY() - 2`), rotated cleanly, with stepped stone/deepslate
     * slope foundations, 3x3x12 clear mortar firing shafts, chest loot assignment, and 10 garrison spawn posts.
     */
    public static ArtilleryBatteryResult buildArtilleryBattery(
            ServerLevel level,
            BlockPos anchor,
            Rotation rotation,
            long siteSeed,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allBlocksSet = new LinkedHashSet<>();
        List<BlockPos> mortarPositions = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();
        List<BlockPos> wallRangedSpawns = new ArrayList<>();
        List<BlockPos> wallCannoneerSpawns = new ArrayList<>();
        List<BlockPos> gateFighterSpawns = new ArrayList<>();

        int ax = anchor.getX();
        int ay = anchor.getY();
        int az = anchor.getZ();

        // 0. Non-destructively clear trees and surface brush over the 23x23 site footprint
        for (int dx = -11; dx <= 11; dx++) {
            for (int dz = -11; dz <= 11; dz++) {
                int wx = ax + dx;
                int wz = az + dz;
                for (int y = ay - 2; y <= ay + 14; y++) {
                    BlockPos p = new BlockPos(wx, y, wz);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(bs)) {
                            clearStrongpointBlock(level, p, snapshot);
                        }
                    }
                }
            }
        }

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, MORTAR_EMPLACEMENT_TEMPLATE);
        if (templateOpt.isPresent()) {
            StructureTemplate template = templateOpt.get();
            Vec3i size = template.getSize();
            BlockPos minCorner = new BlockPos(ax - (size.getX() / 2), ay - 2, az - (size.getZ() / 2));
            BlockPos placeOrigin = MissionTemplatePlacer.computeOriginForMinCorner(minCorner, size, rotation);
            BoundingBox box = MissionTemplatePlacer.placeRotatedTemplate(level, template, placeOrigin, rotation, snapshot, true);
            if (box != null) {
                BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
                BlockState deepslate = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
                BlockState air = Blocks.AIR.defaultBlockState();
                long chestSeed = siteSeed ^ 0xA47111E4L;

                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int y = box.minY(); y <= box.maxY(); y++) {
                        for (int z = box.minZ(); z <= box.maxZ(); z++) {
                            BlockPos p = new BlockPos(x, y, z);
                            if (!level.hasChunkAt(p)) continue;
                            BlockState state = level.getBlockState(p);
                            if (!state.isAir()) {
                                BlockPos imm = p.immutable();
                                allBlocksSet.add(imm);
                                if (y == box.minY()) {
                                    MissionTemplatePlacer.buildTowerFoundationColumn(
                                            level, x, z, box.minY() - 1, deepslate, cobble, allBlocksSet, snapshot);
                                }
                                if (state.is(WarfrontBlocks.MORTAR.get())) {
                                    mortarPositions.add(imm);
                                    for (int mdx = -1; mdx <= 1; mdx++) {
                                        for (int mdz = -1; mdz <= 1; mdz++) {
                                            for (int yUp = 1; yUp <= 12; yUp++) {
                                                BlockPos skyP = imm.offset(mdx, yUp, mdz);
                                                if (level.hasChunkAt(skyP) && !level.getBlockState(skyP).isAir()) {
                                                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, skyP, air, allBlocksSet);
                                                }
                                            }
                                        }
                                    }
                                } else if (state.is(Blocks.CHEST)) {
                                    chestPositions.add(imm);
                                    ForestMissionStructures.assignChestLootTable(level, imm, STRONGPOINT_CHEST_LOOT, chestSeed++);
                                }
                            }
                        }
                    }
                }
            }
        }

        int courtyardStandY = ay;
        int wallStandY = ay + 4;

        int[][] wallRangedLocal = {{0, -9}, {0, 9}, {-9, 0}, {9, 0}};
        for (int[] wl : wallRangedLocal) {
            int[] off = rotateOffset(wl[0], wl[1], rotation);
            wallRangedSpawns.add(new BlockPos(ax + off[0], wallStandY, az + off[1]));
        }

        int[][] wallCannoneerLocal = {{-8, -8}, {8, 8}};
        for (int[] cl : wallCannoneerLocal) {
            int[] off = rotateOffset(cl[0], cl[1], rotation);
            wallCannoneerSpawns.add(new BlockPos(ax + off[0], wallStandY, az + off[1]));
        }

        int[][] gateFighterLocal = {{0, -6}, {0, 6}};
        for (int[] gl : gateFighterLocal) {
            int[] off = rotateOffset(gl[0], gl[1], rotation);
            gateFighterSpawns.add(new BlockPos(ax + off[0], courtyardStandY, az + off[1]));
        }

        int[] eliteOff = rotateOffset(0, -3, rotation);
        BlockPos eliteSpawn = new BlockPos(ax + eliteOff[0], courtyardStandY, az + eliteOff[1]);

        int[] alchemistOff = rotateOffset(0, 3, rotation);
        BlockPos alchemistSpawn = new BlockPos(ax + alchemistOff[0], courtyardStandY, az + alchemistOff[1]);

        Warfront.LOGGER.info(
                "[Warfront] Placed 4-Mortar Fortress (rot={}, anchor={}, mortars={}, chests={}).",
                rotation, anchor, mortarPositions.size(), chestPositions.size()
        );

        return new ArtilleryBatteryResult(
                new ArrayList<>(allBlocksSet),
                mortarPositions,
                chestPositions,
                wallRangedSpawns,
                wallCannoneerSpawns,
                gateFighterSpawns,
                eliteSpawn,
                alchemistSpawn,
                rotation
        );
    }

    private static final ResourceLocation WARHORN_TOWER_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "universal/pillager_warhorn_tower");

    public record WarHornTowerResult(
            List<BlockPos> structureBlocks,
            List<BlockPos> warhornPositions,
            List<BlockPos> rapidbowSpawns,
            List<BlockPos> ironcladSpawns
    ) {}

    private static BlockPos resolveTowerLegStandPos(ServerLevel level, int wx, int wz, int fallbackY) {
        int standY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
        return new BlockPos(wx, standY != Integer.MIN_VALUE ? standY : fallbackY, wz);
    }

    /**
     * Places the extended 7x50x7 Pillager Warhorn Tower (`universal/pillager_warhorn_tower`),
     * adds a 2-block-tall circular iron bars perimeter around the base without replacing terrain,
     * and computes 4 leg-adjacent garrison posts (2 Rapidbows + 2 Ironclads).
     */
    public static WarHornTowerResult buildWarHornTower(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        Set<BlockPos> allBlocksSet = new LinkedHashSet<>();
        List<BlockPos> warhornPositions = new ArrayList<>();
        List<BlockPos> rapidbowSpawns = new ArrayList<>();
        List<BlockPos> ironcladSpawns = new ArrayList<>();

        int ax = anchor.getX();
        int ay = anchor.getY();
        int groundY = ay - 1;
        int az = anchor.getZ();

        // Clear only surface brush/trees in the 7x7 tower column (never replaces solid terrain)
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = 0; dy <= 52; dy++) {
                    BlockPos p = new BlockPos(ax + dx, ay + dy, az + dz);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(bs)) {
                            clearStrongpointBlock(level, p, snapshot);
                        }
                    }
                }
            }
        }

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, WARHORN_TOWER_TEMPLATE);
        if (templateOpt.isPresent()) {
            StructureTemplate template = templateOpt.get();
            Vec3i size = template.getSize();
            int sizeX = size.getX();
            int sizeY = size.getY();
            int sizeZ = size.getZ();

            BlockPos origin = new BlockPos(ax - (sizeX / 2), ay, az - (sizeZ / 2));
            if (MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, true)) {
                for (int x = 0; x < sizeX; x++) {
                    for (int y = 0; y < sizeY; y++) {
                        for (int z = 0; z < sizeZ; z++) {
                            BlockPos p = origin.offset(x, y, z);
                            if (!level.hasChunkAt(p)) continue;
                            BlockState state = level.getBlockState(p);
                            if (!state.isAir()) {
                                BlockPos imm = p.immutable();
                                allBlocksSet.add(imm);
                                if (state.is(WarfrontBlocks.WARHORN.get())) {
                                    warhornPositions.add(imm);
                                }
                                // Extend tower legs down only into empty air/foliage on uneven terrain
                                if (y == 0 && state.is(Blocks.IRON_BARS)) {
                                    for (int d = 1; d <= 6; d++) {
                                        BlockPos subPos = imm.below(d);
                                        if (!level.hasChunkAt(subPos)) break;
                                        BlockState existing = level.getBlockState(subPos);
                                        if (existing.blocksMotion() && existing.getFluidState().isEmpty()) {
                                            break;
                                        }
                                        setStrongpointBlock(level, subPos, Blocks.IRON_BARS.defaultBlockState(), snapshot, allBlocksSet);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2-block-tall iron bars circular perimeter around the tower (R = 8.5, 2 opposite 3-wide gateways, zero terrain edits)
        List<BlockPos> placedPerimeterBars = new ArrayList<>();
        BlockState defaultBars = Blocks.IRON_BARS.defaultBlockState();
        for (int dx = -10; dx <= 10; dx++) {
            for (int dz = -10; dz <= 10; dz++) {
                if (Math.hypot(dx, dz) > 8.5D) {
                    continue;
                }
                boolean touchesOutside = false;
                for (int ox = -1; ox <= 1 && !touchesOutside; ox++) {
                    for (int oz = -1; oz <= 1; oz++) {
                        if (ox == 0 && oz == 0) continue;
                        if (Math.hypot(dx + ox, dz + oz) > 8.5D) {
                            touchesOutside = true;
                            break;
                        }
                    }
                }
                if (!touchesOutside) {
                    continue;
                }
                // Keep North & South 3-wide openings passable for approaching warbands and players
                if (Math.abs(dx) <= 1) {
                    continue;
                }

                int wx = ax + dx;
                int wz = az + dz;
                int bareStandY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
                if (bareStandY == Integer.MIN_VALUE || Math.abs((bareStandY - 1) - groundY) > 4) {
                    continue;
                }

                BlockPos support = new BlockPos(wx, bareStandY - 1, wz);
                if (!level.hasChunkAt(support)) continue;
                BlockState supportState = level.getBlockState(support);
                if (!supportState.blocksMotion() || !supportState.getFluidState().isEmpty()) {
                    continue;
                }

                for (int dy = 0; dy <= 1; dy++) {
                    BlockPos barPos = new BlockPos(wx, bareStandY + dy, wz);
                    BlockState existing = level.getBlockState(barPos);
                    if (existing.isAir() || MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
                        setStrongpointBlock(level, barPos, defaultBars, snapshot, allBlocksSet);
                        placedPerimeterBars.add(barPos.immutable());
                    }
                }
            }
        }

        // Connect adjacent circular perimeter iron bars horizontally
        for (BlockPos barPos : placedPerimeterBars) {
            BlockState north = level.getBlockState(barPos.north());
            BlockState south = level.getBlockState(barPos.south());
            BlockState east = level.getBlockState(barPos.east());
            BlockState west = level.getBlockState(barPos.west());
            BlockState connected = defaultBars
                    .setValue(CrossCollisionBlock.NORTH, north.is(Blocks.IRON_BARS) || north.isFaceSturdy(level, barPos.north(), Direction.SOUTH))
                    .setValue(CrossCollisionBlock.SOUTH, south.is(Blocks.IRON_BARS) || south.isFaceSturdy(level, barPos.south(), Direction.NORTH))
                    .setValue(CrossCollisionBlock.EAST, east.is(Blocks.IRON_BARS) || east.isFaceSturdy(level, barPos.east(), Direction.WEST))
                    .setValue(CrossCollisionBlock.WEST, west.is(Blocks.IRON_BARS) || west.isFaceSturdy(level, barPos.west(), Direction.EAST));
            level.setBlock(barPos, connected, Block.UPDATE_CLIENTS);
        }

        // 2 Rapidbows and 2 Ironclads stationed near the 4 tower legs inside the perimeter
        rapidbowSpawns.add(resolveTowerLegStandPos(level, ax - 3, az - 4, ay));
        rapidbowSpawns.add(resolveTowerLegStandPos(level, ax + 3, az + 4, ay));
        ironcladSpawns.add(resolveTowerLegStandPos(level, ax + 3, az - 4, ay));
        ironcladSpawns.add(resolveTowerLegStandPos(level, ax - 3, az + 4, ay));

        Warfront.LOGGER.info("[Warfront] Placed Warhorn Tower at {}. Located {} warhorns, {} perimeter bars.",
                anchor, warhornPositions.size(), placedPerimeterBars.size());

        return new WarHornTowerResult(
                new ArrayList<>(allBlocksSet),
                warhornPositions,
                rapidbowSpawns,
                ironcladSpawns
        );
    }
}
