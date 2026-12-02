package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.region.terrain.TerrainType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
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
 * Builder for TUNDRA_HEATING_FURNACE (Hard):
 * Places the single flat 29x18x29 rotated NBT compound on an ice-ignoring flat dry-land anchor,
 * clears overhanging ice spikes/trees, grounds perimeter foundations, populates the fuel and ice chests,
 * and exposes the central furnace block set, interior leash box, patrol rally point, and 12 spawns.
 */
public final class TundraHeatingFurnaceBuilder {

    public static final ResourceLocation TEMPLATE_ID = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "tundra/tundra_heating_furnace");
    public static final Vec3i SIZE = new Vec3i(29, 18, 29);

    public static final ResourceKey<LootTable> LOOT_FURNACE_FUEL = ResourceKey.create(
            Registries.LOOT_TABLE,
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/tundra_heating_furnace_fuel")
    );
    public static final ResourceKey<LootTable> LOOT_FURNACE_ICE = ResourceKey.create(
            Registries.LOOT_TABLE,
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/tundra_heating_furnace_ice")
    );

    private TundraHeatingFurnaceBuilder() {
    }

    public record FurnaceSiteLayout(BlockPos minCorner, Rotation rotation) {

        public BlockPos origin() {
            return MissionTemplatePlacer.computeOriginForMinCorner(minCorner, SIZE, rotation);
        }

        public BlockPos toWorld(int lx, int ly, int lz) {
            return MissionTemplatePlacer.transformLocalPos(origin(), lx, ly, lz, rotation);
        }

        public BoundingBox toWorldBox(int minLx, int minLy, int minLz, int maxLx, int maxLy, int maxLz) {
            BlockPos[] corners = MissionTemplatePlacer.transformLocalBounds(
                    origin(),
                    new BlockPos(minLx, minLy, minLz),
                    new BlockPos(maxLx, maxLy, maxLz),
                    rotation);
            return BoundingBox.fromCorners(corners[0], corners[1]);
        }

        public BoundingBox furnaceCoreBox() {
            return toWorldBox(10, 1, 10, 18, 17, 18);
        }

        public BoundingBox interiorLeashBox() {
            return toWorldBox(2, 0, 2, 26, 8, 26);
        }

        public BlockPos centerAnchor() {
            return toWorld(14, 1, 14);
        }

        public BlockPos patrolRallyPos() {
            return toWorld(14, 1, 21);
        }

        public BlockPos fuelChestPos() {
            return toWorld(5, 1, 6);
        }

        public BlockPos iceChestPos() {
            return toWorld(6, 2, 24);
        }

        public CompoundTag toCompoundTag() {
            CompoundTag tag = new CompoundTag();
            tag.putInt("minX", minCorner.getX());
            tag.putInt("minY", minCorner.getY());
            tag.putInt("minZ", minCorner.getZ());
            tag.putInt("rot", rotation.ordinal());
            return tag;
        }

        public static FurnaceSiteLayout fromCompoundTag(CompoundTag tag) {
            if (tag == null || !tag.contains("minX") || !tag.contains("minY") || !tag.contains("minZ")) {
                return null;
            }
            BlockPos min = new BlockPos(tag.getInt("minX"), tag.getInt("minY"), tag.getInt("minZ"));
            Rotation[] rots = Rotation.values();
            int rotIdx = Math.floorMod(tag.getInt("rot"), rots.length);
            return new FurnaceSiteLayout(min, rots[rotIdx]);
        }
    }

    public record FurnaceBuildResult(
            BlockPos anchor,
            List<BlockPos> furnaceBlocks,
            List<BlockPos> rewardChestPositions,
            List<BlockPos> allStructureBlocks,
            BlockPos commanderSpawn,
            List<BlockPos> ironcladSpawns,
            List<BlockPos> warriorSpawns,
            List<BlockPos> marksmanSpawns,
            List<BlockPos> cannoneerSpawns,
            List<BlockPos> rapidbowSpawns
    ) {}

    public static FurnaceSiteLayout resolveLayout(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long siteSeed,
            Set<TerrainType> preferredTerrains
    ) {
        BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchorIgnoringIce(
                level, regionX, regionZ, subX, subZ, siteSeed,
                SIZE.getX(), SIZE.getZ(), preferredTerrains);
        Rotation[] rots = Rotation.values();
        RandomSource rng = RandomSource.create(siteSeed ^ 0x4B5245534E494B4CL);
        Rotation rot = rots[rng.nextInt(rots.length)];
        // anchor.getY() is stand level (groundTop + 1); template y=0 floor sits flush on natural ground top.
        BlockPos minCorner = new BlockPos(anchor.getX() - 14, anchor.getY() - 1, anchor.getZ() - 14).immutable();
        return new FurnaceSiteLayout(minCorner, rot);
    }

    public static FurnaceBuildResult buildFurnaceSite(
            ServerLevel level,
            FurnaceSiteLayout layout,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> furnaceBlocks = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();

        BlockPos minCorner = layout.minCorner();
        // Clear full footprint sky (y+1..y+23) so Ice Spikes pillars, snow drifts, or trees never overlap.
        MissionTemplatePlacer.clearAirAboveFootprint(level, minCorner, SIZE.getX(), 22, SIZE.getZ(), snapshot);
        // Clear a 3-block entrance approach outside the South mouth so patrols can walk straight in.
        clearLocalBox(level, layout, 11, 1, 29, 17, 6, 31, snapshot);

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, TEMPLATE_ID);
        if (templateOpt.isPresent()) {
            BoundingBox placedBox = MissionTemplatePlacer.placeRotatedTemplate(
                    level, templateOpt.get(), layout.origin(), layout.rotation(), snapshot, true);
            if (placedBox != null) {
                // Ground foundation under the full 29x29 compound footprint
                for (int x = placedBox.minX(); x <= placedBox.maxX(); x++) {
                    for (int z = placedBox.minZ(); z <= placedBox.maxZ(); z++) {
                        MissionTemplatePlacer.buildTowerFoundationColumn(
                                level, x, z, minCorner.getY() - 1,
                                Blocks.COBBLESTONE.defaultBlockState(),
                                Blocks.SNOW_BLOCK.defaultBlockState(),
                                allPlaced, snapshot);
                    }
                }

                BoundingBox coreBox = layout.furnaceCoreBox();
                for (int x = placedBox.minX(); x <= placedBox.maxX(); x++) {
                    for (int y = placedBox.minY(); y <= placedBox.maxY(); y++) {
                        for (int z = placedBox.minZ(); z <= placedBox.maxZ(); z++) {
                            BlockPos pos = new BlockPos(x, y, z);
                            if (!level.hasChunkAt(pos)) continue;
                            BlockState state = level.getBlockState(pos);
                            if (state.isAir()) continue;
                            BlockPos imm = pos.immutable();
                            allPlaced.add(imm);
                            if (snapshot != null) {
                                snapshot.recordOriginalState(imm, Blocks.AIR.defaultBlockState());
                            }
                            if (coreBox.isInside(imm) && !state.is(Blocks.FIRE)) {
                                furnaceBlocks.add(imm);
                            }
                        }
                    }
                }
            }
        }

        long lootSeedBase = level.getSeed() ^ ((long) minCorner.getX() * 341873128712L) ^ ((long) minCorner.getZ() * 132897987541L);
        BlockPos fuelChest = layout.fuelChestPos();
        if (level.hasChunkAt(fuelChest) && level.getBlockState(fuelChest).is(Blocks.CHEST)) {
            chestPositions.add(fuelChest.immutable());
            ForestMissionStructures.assignChestLootTable(
                    level, fuelChest, LOOT_FURNACE_FUEL, lootSeedBase ^ (fuelChest.asLong() * 0x9E3779B97F4A7C15L));
        }
        BlockPos iceChest = layout.iceChestPos();
        if (level.hasChunkAt(iceChest) && level.getBlockState(iceChest).is(Blocks.CHEST)) {
            chestPositions.add(iceChest.immutable());
            ForestMissionStructures.assignChestLootTable(
                    level, iceChest, LOOT_FURNACE_ICE, lootSeedBase ^ (iceChest.asLong() * 0x517CC1B727220A95L));
        }

        BlockPos commanderSpawn = resolveStandPos(level, layout.toWorld(14, 1, 6));
        List<BlockPos> ironcladSpawns = List.of(
                resolveStandPos(level, layout.toWorld(12, 1, 22)),
                resolveStandPos(level, layout.toWorld(16, 1, 22))
        );
        List<BlockPos> warriorSpawns = List.of(
                resolveStandPos(level, layout.toWorld(8, 1, 19)),
                resolveStandPos(level, layout.toWorld(20, 1, 19)),
                resolveStandPos(level, layout.toWorld(20, 1, 9))
        );
        List<BlockPos> marksmanSpawns = List.of(
                resolveStandPos(level, layout.toWorld(22, 1, 14)),
                resolveStandPos(level, layout.toWorld(14, 1, 4))
        );
        List<BlockPos> cannoneerSpawns = List.of(
                resolveStandPos(level, layout.toWorld(22, 1, 7)),
                resolveStandPos(level, layout.toWorld(22, 1, 21))
        );
        List<BlockPos> rapidbowSpawns = List.of(
                resolveStandPos(level, layout.toWorld(8, 1, 22)),
                resolveStandPos(level, layout.toWorld(19, 1, 5))
        );

        return new FurnaceBuildResult(
                layout.centerAnchor(),
                furnaceBlocks,
                chestPositions,
                new ArrayList<>(allPlaced),
                commanderSpawn,
                ironcladSpawns,
                warriorSpawns,
                marksmanSpawns,
                cannoneerSpawns,
                rapidbowSpawns
        );
    }

    private static void clearLocalBox(
            ServerLevel level,
            FurnaceSiteLayout layout,
            int minLx, int minLy, int minLz,
            int maxLx, int maxLy, int maxLz,
            MissionSiteSnapshot snapshot
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BoundingBox box = layout.toWorldBox(minLx, minLy, minLz, maxLx, maxLy, maxLz);
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int y = box.minY(); y <= box.maxY(); y++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(p)) continue;
                    if (!level.getBlockState(p).isAir()) {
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

    private static BlockPos resolveStandPos(ServerLevel level, BlockPos target) {
        if (!level.hasChunkAt(target)) {
            return target;
        }
        for (int dy = 0; dy <= 3; dy++) {
            BlockPos p = target.above(dy);
            if (!level.getBlockState(p).blocksMotion() && !level.getBlockState(p.above()).blocksMotion()) {
                return p.immutable();
            }
        }
        return target.immutable();
    }
}
