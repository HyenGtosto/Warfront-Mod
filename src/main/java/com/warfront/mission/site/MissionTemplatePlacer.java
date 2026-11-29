package com.warfront.mission.site;

import com.warfront.Warfront;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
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
            snapshot.setBlock(level, pos, state, 3);
            placed.add(pos.immutable());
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
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(rotation)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(ignoreEntities);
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
        return box;
    }
}
