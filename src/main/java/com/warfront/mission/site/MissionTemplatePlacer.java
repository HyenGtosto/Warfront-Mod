package com.warfront.mission.site;

import com.warfront.Warfront;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * Shared NBT structure template placement, foundation grounding, and snapshot recording utilities
 * for tactical mission sites.
 */
public final class MissionTemplatePlacer {

    private MissionTemplatePlacer() {
    }

    public record GenericStructureResult(
            List<BlockPos> structureBlocks,
            List<BlockPos> targetPositions
    ) {}

    public record PlacementResult(
            BoundingBox box,
            Set<BlockPos> modifiedPositions
    ) {}

    /**
     * Places a compact temporary Supply Crate prop (Barrel).
     */
    public static BlockPos placeSupplyCrate(ServerLevel level, BlockPos pos, MissionSiteSnapshot snapshot) {
        BlockState barrel = Blocks.BARREL.defaultBlockState();
        snapshot.setBlock(level, pos, barrel, 3);
        return pos;
    }

    public static void buildFoundationColumn(
            ServerLevel level,
            int x,
            int z,
            int startY,
            BlockState state,
            List<BlockPos> placed,
            MissionSiteSnapshot snapshot
    ) {
        BlockPos pos = new BlockPos(x, startY, z);
        int depth = 0;
        while (depth < 8 && (level.getBlockState(pos).isAir() || level.getBlockState(pos).liquid())) {
            BlockPos immutable = pos.immutable();
            if (snapshot != null) {
                snapshot.setBlock(level, immutable, state, 3);
            } else {
                level.setBlock(immutable, state, 3);
            }
            placed.add(immutable);
            pos = pos.below();
            depth++;
        }
    }

    public static void buildTowerFoundationColumn(
            ServerLevel level,
            int x,
            int z,
            int startY,
            BlockState deepState,
            BlockState topState,
            Set<BlockPos> placed,
            MissionSiteSnapshot snapshot
    ) {
        BlockPos pos = new BlockPos(x, startY, z);
        int depth = 0;
        while (depth < 14) {
            BlockState existing = level.getBlockState(pos);
            boolean replaceable = existing.isAir() || existing.liquid() || !existing.blocksMotion() || existing.is(BlockTags.LEAVES);
            if (!replaceable) {
                break;
            }
            BlockState fill = (depth == 0) ? topState : deepState;
            BlockPos immutable = pos.immutable();
            if (snapshot != null) {
                snapshot.setBlock(level, immutable, fill, Block.UPDATE_CLIENTS);
            } else {
                level.setBlock(immutable, fill, Block.UPDATE_CLIENTS);
            }
            placed.add(immutable);
            pos = pos.below();
            depth++;
        }
    }

    public static void placeStructureBlock(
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
        if (!state.isAir()) {
            allPlaced.add(imm);
        }
    }

    public static Optional<StructureTemplate> loadTemplate(ServerLevel level, ResourceLocation templateId) {
        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> templateOpt = manager.get(templateId);
        if (templateOpt.isEmpty() || templateOpt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Required structure template '{}' not found!", templateId);
            return Optional.empty();
        }
        return templateOpt;
    }

    public static void recordPreExistingVolume(ServerLevel level, BlockPos origin, Vec3i size, MissionSiteSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();
        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    BlockState existing = level.getBlockState(p);
                    if (!existing.isAir()) {
                        snapshot.recordOriginalState(p, existing);
                    }
                }
            }
        }
    }

    public static boolean placeUnrotatedTemplate(
            ServerLevel level,
            StructureTemplate template,
            BlockPos origin,
            MissionSiteSnapshot snapshot,
            boolean ignoreEntities
    ) {
        return placeRotatedTemplate(level, template, origin, Rotation.NONE, snapshot, ignoreEntities) != null;
    }

    public static BlockPos computeOriginForMinCorner(BlockPos targetMinCorner, Vec3i size, Rotation rotation) {
        return switch (rotation) {
            case NONE -> targetMinCorner;
            case CLOCKWISE_90 -> targetMinCorner.offset(size.getZ() - 1, 0, 0);
            case CLOCKWISE_180 -> targetMinCorner.offset(size.getX() - 1, 0, size.getZ() - 1);
            case COUNTERCLOCKWISE_90 -> targetMinCorner.offset(0, 0, size.getX() - 1);
        };
    }

    public static BoundingBox placeRotatedTemplate(
            ServerLevel level,
            StructureTemplate template,
            BlockPos placeOrigin,
            Rotation rotation,
            MissionSiteSnapshot snapshot,
            boolean ignoreEntities
    ) {
        return placeRotatedTemplate(level, template, placeOrigin, rotation, snapshot, ignoreEntities, true);
    }

    /**
     * Places a rotated structure template with {@code keepLiquids = false}, preserving dry interiors
     * below waterline while leaving {@code structure_void} exterior river water cells untouched.
     */
    public static BoundingBox placeWaterSafeRotatedTemplate(
            ServerLevel level,
            StructureTemplate template,
            BlockPos placeOrigin,
            Rotation rotation,
            MissionSiteSnapshot snapshot,
            boolean ignoreEntities
    ) {
        PlacementResult res = placeWaterSafeRotatedTemplateWithDiff(
                level, template, placeOrigin, rotation, snapshot, ignoreEntities);
        return (res != null) ? res.box() : null;
    }

    /**
     * Places a water-safe rotated template without neighbor cascades and captures ONLY blocks whose
     * {@link BlockState} actually changed into {@code snapshot} (via {@code putIfAbsent}) and {@code modifiedPositions}.
     */
    public static PlacementResult placeWaterSafeRotatedTemplateWithDiff(
            ServerLevel level,
            StructureTemplate template,
            BlockPos placeOrigin,
            Rotation rotation,
            MissionSiteSnapshot snapshot,
            boolean ignoreEntities
    ) {
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(rotation)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(ignoreEntities)
                .setLiquidSettings(LiquidSettings.IGNORE_WATERLOGGING);
        BoundingBox box = template.getBoundingBox(settings, placeOrigin);
        java.util.Map<BlockPos, BlockState> beforeStates = new java.util.HashMap<>();
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int y = box.minY(); y <= box.maxY(); y++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (level.hasChunkAt(p)) {
                        beforeStates.put(p, level.getBlockState(p));
                    }
                }
            }
        }
        boolean placed = template.placeInWorld(
                level, placeOrigin, placeOrigin, settings, level.getRandom(),
                Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place water-safe rotated template ({}) at {}", rotation, placeOrigin);
            return null;
        }
        Set<BlockPos> modified = new java.util.LinkedHashSet<>();
        for (java.util.Map.Entry<BlockPos, BlockState> entry : beforeStates.entrySet()) {
            BlockPos p = entry.getKey();
            BlockState before = entry.getValue();
            BlockState after = level.getBlockState(p);
            if (!after.equals(before)) {
                modified.add(p);
                if (snapshot != null) {
                    snapshot.recordOriginalState(p, before);
                }
            }
        }
        return new PlacementResult(box, modified);
    }

    private static BoundingBox placeRotatedTemplate(
            ServerLevel level,
            StructureTemplate template,
            BlockPos placeOrigin,
            Rotation rotation,
            MissionSiteSnapshot snapshot,
            boolean ignoreEntities,
            boolean keepLiquids
    ) {
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(rotation)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(ignoreEntities)
                .setLiquidSettings(keepLiquids ? LiquidSettings.APPLY_WATERLOGGING : LiquidSettings.IGNORE_WATERLOGGING);
        BoundingBox box = template.getBoundingBox(settings, placeOrigin);
        if (snapshot != null) {
            for (int x = box.minX(); x <= box.maxX(); x++) {
                for (int y = box.minY(); y <= box.maxY(); y++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        BlockPos p = new BlockPos(x, y, z);
                        if (!level.hasChunkAt(p)) continue;
                        BlockState existing = level.getBlockState(p);
                        if (!existing.isAir()) {
                            snapshot.recordOriginalState(p, existing);
                        }
                    }
                }
            }
        }
        boolean placed = template.placeInWorld(level, placeOrigin, placeOrigin, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place rotated structure template ({}) at {}", rotation, placeOrigin);
            return null;
        }
        if (snapshot != null) {
            BlockState air = Blocks.AIR.defaultBlockState();
            for (int x = box.minX(); x <= box.maxX(); x++) {
                for (int y = box.minY(); y <= box.maxY(); y++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        BlockPos p = new BlockPos(x, y, z);
                        if (!level.hasChunkAt(p)) continue;
                        if (!level.getBlockState(p).isAir()) {
                            snapshot.recordOriginalState(p, air);
                        }
                    }
                }
            }
        }
        return box;
    }

    /**
     * Computes the horizontal clockwise {@link Rotation} taking local facing {@code from}
     * to world facing {@code to}.
     */
    public static Rotation rotationBetween(Direction from, Direction to) {
        int steps = Math.floorMod(to.get2DDataValue() - from.get2DDataValue(), 4);
        return switch (steps) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    /**
     * Returns the effective (rotX, Y, rotZ) template dimensions after applying {@code rotation}.
     */
    public static Vec3i rotatedSize(Vec3i size, Rotation rotation) {
        return switch (rotation) {
            case CLOCKWISE_90, COUNTERCLOCKWISE_90 -> new Vec3i(size.getZ(), size.getY(), size.getX());
            default -> size;
        };
    }

    /**
     * Transforms a template-local coordinate {@code (lx, ly, lz)} relative to {@code placeOrigin}
     * using the exact transform used by {@link StructureTemplate#placeInWorld}.
     */
    public static BlockPos transformLocalPos(BlockPos placeOrigin, int lx, int ly, int lz, Rotation rotation) {
        BlockPos offset = StructureTemplate.transform(new BlockPos(lx, ly, lz), Mirror.NONE, rotation, BlockPos.ZERO);
        return placeOrigin.offset(offset).immutable();
    }

    /**
     * Transforms an entity horizontal yaw (degrees) by the structure {@code rotation}.
     */
    public static float transformYaw(float baseYaw, Rotation rotation) {
        float delta = switch (rotation) {
            case NONE -> 0.0F;
            case CLOCKWISE_90 -> 90.0F;
            case CLOCKWISE_180 -> 180.0F;
            case COUNTERCLOCKWISE_90 -> 270.0F;
        };
        return Mth.wrapDegrees(baseYaw + delta);
    }

    /**
     * Transforms a local axis-aligned bounding box [localMin..localMax] into world-space {min, max}.
     */
    public static BlockPos[] transformLocalBounds(BlockPos placeOrigin, BlockPos localMin, BlockPos localMax, Rotation rotation) {
        BlockPos a = transformLocalPos(placeOrigin, localMin.getX(), localMin.getY(), localMin.getZ(), rotation);
        BlockPos b = transformLocalPos(placeOrigin, localMax.getX(), localMax.getY(), localMax.getZ(), rotation);
        BlockPos worldMin = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ())).immutable();
        BlockPos worldMax = new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ())).immutable();
        return new BlockPos[] { worldMin, worldMax };
    }

    /**
     * Deterministically picks 2 distinct cardinal slots (covering all 12 ordered N/E/S/W pairs)
     * around the cross-shaped mission hub.
     */
    public static Direction[] pickTwoDistinctCardinalSlots(long seed) {
        Direction[] cardinals = { Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST };
        RandomSource rng = RandomSource.create(seed ^ 0x517CC1B727220A95L);
        int i = rng.nextInt(4);
        int j = (i + 1 + rng.nextInt(3)) % 4;
        return new Direction[] { cardinals[i], cardinals[j] };
    }

    /**
     * Computes the Northwest min-corner for a rotated structure placed in cardinal {@code slot}
     * just outside the central hub box [-hubHalf .. +hubHalf] on X and Z.
     */
    public static BlockPos computeCrossSlotMinCorner(BlockPos centerGround, Direction slot, int rotW, int rotD, int hubHalf) {
        int cx = centerGround.getX();
        int y = centerGround.getY();
        int cz = centerGround.getZ();
        return switch (slot) {
            case NORTH -> new BlockPos(cx - (rotW / 2), y, cz - hubHalf - rotD);
            case SOUTH -> new BlockPos(cx - (rotW / 2), y, cz + hubHalf + 1);
            case WEST -> new BlockPos(cx - hubHalf - rotW, y, cz - (rotD / 2));
            case EAST -> new BlockPos(cx + hubHalf + 1, y, cz - (rotD / 2));
            default -> centerGround;
        };
    }

    /**
     * Clears pre-existing non-air blocks above ground level within a rotated structure footprint
     * while preserving original terrain/foliage in {@code snapshot}.
     */
    public static void clearAirAboveFootprint(
            ServerLevel level,
            BlockPos minCorner,
            int rotW,
            int height,
            int rotD,
            MissionSiteSnapshot snapshot
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int lx = 0; lx < rotW; lx++) {
            for (int lz = 0; lz < rotD; lz++) {
                for (int ly = 1; ly <= height + 1; ly++) {
                    BlockPos p = minCorner.offset(lx, ly, lz);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState existing = level.getBlockState(p);
                    if (!existing.isAir()) {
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

    /**
     * Paints an organic central junction plaza around {@code centerGround} with connecting path arms
     * reaching {@code entryA} and {@code entryB} by ONLY replacing existing natural ground blocks
     * at their native terrain surface elevation (zero stairs, pillars, or excavation).
     */
    public static void buildCrossConnectingPath(
            ServerLevel level,
            BlockPos centerGround,
            BlockPos entryA,
            BlockPos entryB,
            BlockState primary,
            BlockState edge,
            BlockState rare,
            Set<BlockPos> protectedBlocks,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        int cx = centerGround.getX();
        int cz = centerGround.getZ();

        // Central 7x7 organic plaza (radius ~3) painted onto existing ground terrain
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (Math.abs(dx) == 3 && Math.abs(dz) == 3) {
                    continue;
                }
                boolean isRim = Math.abs(dx) == 3 || Math.abs(dz) == 3;
                stampPathTile(level, cx + dx, cz + dz, isRim, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
            }
        }

        carvePathArm(level, centerGround, entryA, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
        carvePathArm(level, centerGround, entryB, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
    }

    private static void carvePathArm(
            ServerLevel level,
            BlockPos fromGround,
            BlockPos toEntry,
            BlockState primary,
            BlockState edge,
            BlockState rare,
            Set<BlockPos> protectedBlocks,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        if (toEntry == null) return;
        int x = fromGround.getX();
        int z = fromGround.getZ();
        int tx = toEntry.getX();
        int tz = toEntry.getZ();

        // Step along longer axis first, then perpendicular axis so path stays aligned cleanly with center hub
        if (Math.abs(tx - x) >= Math.abs(tz - z)) {
            int stepX = Integer.compare(tx, x);
            while (x != tx) {
                stampWideSegment(level, x, z, true, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
                x += stepX;
            }
            int stepZ = Integer.compare(tz, z);
            while (z != tz) {
                stampWideSegment(level, x, z, false, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
                z += stepZ;
            }
        } else {
            int stepZ = Integer.compare(tz, z);
            while (z != tz) {
                stampWideSegment(level, x, z, false, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
                z += stepZ;
            }
            int stepX = Integer.compare(tx, x);
            while (x != tx) {
                stampWideSegment(level, x, z, true, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
                x += stepX;
            }
        }
        stampWideSegment(level, tx, tz, true, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
    }

    private static void stampWideSegment(
            ServerLevel level,
            int wx,
            int wz,
            boolean movingAlongX,
            BlockState primary,
            BlockState edge,
            BlockState rare,
            Set<BlockPos> protectedBlocks,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        for (int off = -2; off <= 2; off++) {
            int px = movingAlongX ? wx : (wx + off);
            int pz = movingAlongX ? (wz + off) : wz;
            boolean isRim = Math.abs(off) == 2;
            if (isRim && ((Math.abs(px * 13 + pz * 7)) % 3 == 0)) {
                continue;
            }
            stampPathTile(level, px, pz, isRim, primary, edge, rare, protectedBlocks, snapshot, allPlaced);
        }
    }

    private static void stampPathTile(
            ServerLevel level,
            int wx,
            int wz,
            boolean isRim,
            BlockState primary,
            BlockState edge,
            BlockState rare,
            Set<BlockPos> protectedBlocks,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        int bareSurfaceAbove = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
        if (bareSurfaceAbove == Integer.MIN_VALUE) {
            return;
        }
        int surfY = bareSurfaceAbove - 1;
        BlockPos surfPos = new BlockPos(wx, surfY, wz);
        if (!level.hasChunkAt(surfPos)) {
            return;
        }
        if (protectedBlocks.contains(surfPos) || protectedBlocks.contains(surfPos.above())) {
            return;
        }
        BlockState existing = level.getBlockState(surfPos);
        if (!isNaturalReplaceableTerrain(existing)) {
            return;
        }

        // Clear only non-solid surface grass/flowers/snow layers directly atop the painted path block
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int dy = 1; dy <= 2; dy++) {
            BlockPos above = new BlockPos(wx, surfY + dy, wz);
            if (protectedBlocks.contains(above)) break;
            BlockState curAbove = level.getBlockState(above);
            if (!curAbove.isAir() && !curAbove.blocksMotion() && curAbove.getFluidState().isEmpty()) {
                placeStructureBlock(level, snapshot, above, air, allPlaced);
            } else if (!curAbove.isAir()) {
                break;
            }
        }

        int hash = Math.abs(wx * 73856093 ^ wz * 19349663);
        BlockState chosen = isRim
                ? ((hash % 4 == 0) ? rare : edge)
                : ((hash % 9 == 0) ? rare : ((hash % 4 == 0) ? edge : primary));

        placeStructureBlock(level, snapshot, surfPos, chosen, allPlaced);
    }

    private static boolean isNaturalReplaceableTerrain(BlockState state) {
        if (state == null || state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        return state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.TERRACOTTA)
                || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.SANDSTONE)
                || state.is(Blocks.RED_SANDSTONE)
                || state.is(Blocks.CLAY)
                || state.is(Blocks.SNOW_BLOCK)
                || state.is(Blocks.PACKED_MUD)
                || state.is(Blocks.MUD)
                || state.is(Blocks.MYCELIUM)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.ROOTED_DIRT);
    }
}
