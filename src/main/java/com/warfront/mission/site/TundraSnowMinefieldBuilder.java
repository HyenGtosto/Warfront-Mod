package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.region.terrain.TerrainType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Builder for TUNDRA_SNOW_MINEFIELD (Hard):
 * Places two facing stone/deepslate blockhouses (11x10x11) with interior ladders and a central 7x6x7 hearth,
 * then scripts a 50/50 split of surface (under 1-layer snow) and buried Pillager landmines
 * spaced so no two mines share any 5x5 ground square.
 */
public final class TundraSnowMinefieldBuilder {

    public static final ResourceLocation BLOCKHOUSE_TEMPLATE = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "tundra/tundra_minefield_blockhouse");
    public static final ResourceLocation FIREPLACE_TEMPLATE = ResourceLocation.fromNamespaceAndPath(
            Warfront.MOD_ID, "tundra/tundra_minefield_fireplace");

    public static final Vec3i BLOCKHOUSE_SIZE = new Vec3i(11, 10, 11);
    public static final Vec3i FIREPLACE_SIZE = new Vec3i(7, 6, 7);

    public static final ResourceKey<LootTable> LOOT_MINEFIELD_CHEST = ResourceKey.create(
            Registries.LOOT_TABLE,
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/tundra_snow_minefield")
    );

    private static final int MINE_MIN_RADIUS = 6;
    private static final int MINE_MAX_RADIUS = 25;
    private static final int MINE_EXCLUSION_STEP = 5;

    private TundraSnowMinefieldBuilder() {
    }

    public record MinefieldSiteLayout(
            BlockPos centerAnchor,
            boolean eastWestAxis,
            int groundY1,
            int groundY2,
            int groundYFire
    ) {
        public CompoundTag toCompoundTag() {
            CompoundTag tag = new CompoundTag();
            tag.putInt("cx", centerAnchor.getX());
            tag.putInt("cy", centerAnchor.getY());
            tag.putInt("cz", centerAnchor.getZ());
            tag.putBoolean("ew", eastWestAxis);
            tag.putInt("gy1", groundY1);
            tag.putInt("gy2", groundY2);
            tag.putInt("gyf", groundYFire);
            return tag;
        }

        public static MinefieldSiteLayout fromCompoundTag(CompoundTag tag) {
            if (tag == null || !tag.contains("cx") || !tag.contains("cz")) {
                return null;
            }
            return new MinefieldSiteLayout(
                    new BlockPos(tag.getInt("cx"), tag.getInt("cy"), tag.getInt("cz")),
                    tag.getBoolean("ew"),
                    tag.getInt("gy1"),
                    tag.getInt("gy2"),
                    tag.getInt("gyf")
            );
        }

        public BlockPos blockhouse1Center() {
            return eastWestAxis ? centerAnchor.offset(-10, 0, 0) : centerAnchor.offset(0, 0, -10);
        }

        public BlockPos blockhouse2Center() {
            return eastWestAxis ? centerAnchor.offset(10, 0, 0) : centerAnchor.offset(0, 0, 10);
        }

        public Rotation blockhouse1Rotation() {
            Direction targetFacing = eastWestAxis ? Direction.EAST : Direction.SOUTH;
            return MissionTemplatePlacer.rotationBetween(Direction.SOUTH, targetFacing);
        }

        public Rotation blockhouse2Rotation() {
            Direction targetFacing = eastWestAxis ? Direction.WEST : Direction.NORTH;
            return MissionTemplatePlacer.rotationBetween(Direction.SOUTH, targetFacing);
        }

        public BlockPos blockhouse1MinCorner() {
            BlockPos c = blockhouse1Center();
            return new BlockPos(c.getX() - 5, groundY1 - 1, c.getZ() - 5);
        }

        public BlockPos blockhouse2MinCorner() {
            BlockPos c = blockhouse2Center();
            return new BlockPos(c.getX() - 5, groundY2 - 1, c.getZ() - 5);
        }

        public BlockPos fireplaceMinCorner() {
            return new BlockPos(centerAnchor.getX() - 3, groundYFire - 1, centerAnchor.getZ() - 3);
        }

        public BoundingBox roof1Box() {
            return localRoofBox(blockhouse1MinCorner(), blockhouse1Rotation());
        }

        public BoundingBox roof2Box() {
            return localRoofBox(blockhouse2MinCorner(), blockhouse2Rotation());
        }

        public BoundingBox yardLeashBox() {
            int minY = Math.min(groundY1, Math.min(groundY2, groundYFire)) - 3;
            int maxY = Math.max(groundY1, Math.max(groundY2, groundYFire)) + 7;
            return new BoundingBox(
                    centerAnchor.getX() - 20, minY, centerAnchor.getZ() - 20,
                    centerAnchor.getX() + 20, maxY, centerAnchor.getZ() + 20);
        }

        private static BoundingBox localRoofBox(BlockPos minCorner, Rotation rot) {
            BlockPos origin = MissionTemplatePlacer.computeOriginForMinCorner(minCorner, BLOCKHOUSE_SIZE, rot);
            BlockPos[] corners = MissionTemplatePlacer.transformLocalBounds(
                    origin, new BlockPos(1, 6, 1), new BlockPos(9, 9, 9), rot);
            return BoundingBox.fromCorners(corners[0], corners[1]);
        }
    }

    public record MinefieldBuildResult(
            BlockPos anchor,
            List<BlockPos> rewardChestPositions,
            List<BlockPos> minePositions,
            List<BlockPos> allStructureBlocks,
            BlockPos bh1CommanderSpawn,
            BlockPos bh1EliteSpawn,
            List<BlockPos> bh2WarriorSpawns,
            List<BlockPos> roof1MarksmanSpawns,
            BlockPos roof1CannoneerSpawn,
            List<BlockPos> roof2MarksmanSpawns,
            BlockPos roof2CannoneerSpawn
    ) {}

    public static MinefieldSiteLayout resolveLayout(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long siteSeed,
            Set<TerrainType> preferredTerrains
    ) {
        RandomSource rng = RandomSource.create(siteSeed ^ 0x534E4F574D494E45L);
        boolean eastWest = rng.nextBoolean();
        int width = eastWest ? 31 : 13;
        int length = eastWest ? 13 : 31;

        BlockPos center = MissionSiteAnchorResolver.resolveDryLandAnchorIgnoringIce(
                level, regionX, regionZ, subX, subZ, siteSeed, width, length, preferredTerrains);
        int centerGroundY = center.getY() - 1;

        BlockPos c1 = eastWest ? center.offset(-10, 0, 0) : center.offset(0, 0, -10);
        BlockPos c2 = eastWest ? center.offset(10, 0, 0) : center.offset(0, 0, 10);

        int gy1 = sampleLocalGround(level, c1.getX(), c1.getZ(), centerGroundY);
        int gy2 = sampleLocalGround(level, c2.getX(), c2.getZ(), centerGroundY);
        int gyf = sampleLocalGround(level, center.getX(), center.getZ(), centerGroundY);

        return new MinefieldSiteLayout(new BlockPos(center.getX(), gyf + 1, center.getZ()), eastWest, gy1, gy2, gyf);
    }

    private static int sampleLocalGround(ServerLevel level, int x, int z, int fallbackGroundY) {
        int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, x, z, true);
        if (y == Integer.MIN_VALUE) {
            return fallbackGroundY;
        }
        return Mth.clamp(y - 1, fallbackGroundY - 2, fallbackGroundY + 2);
    }

    public static MinefieldBuildResult buildMinefieldSite(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            MinefieldSiteLayout layout,
            long siteSeed,
            MissionSiteSnapshot snapshot
    ) {
        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> chestPositions = new ArrayList<>();
        List<BlockPos> minePositions = new ArrayList<>();

        BlockPos min1 = layout.blockhouse1MinCorner();
        BlockPos min2 = layout.blockhouse2MinCorner();
        BlockPos minF = layout.fireplaceMinCorner();
        Rotation rot1 = layout.blockhouse1Rotation();
        Rotation rot2 = layout.blockhouse2Rotation();
        Rotation rotF = layout.eastWestAxis() ? Rotation.CLOCKWISE_90 : Rotation.NONE;

        BlockPos origin1 = MissionTemplatePlacer.computeOriginForMinCorner(min1, BLOCKHOUSE_SIZE, rot1);
        BlockPos origin2 = MissionTemplatePlacer.computeOriginForMinCorner(min2, BLOCKHOUSE_SIZE, rot2);
        BlockPos originF = MissionTemplatePlacer.computeOriginForMinCorner(minF, FIREPLACE_SIZE, rotF);

        long lootSeedBase = level.getSeed() ^ ((long) layout.centerAnchor().getX() * 341873128712L)
                ^ ((long) layout.centerAnchor().getZ() * 132897987541L);

        // 1. Place Blockhouse #1 & #2
        Optional<StructureTemplate> bhOpt = MissionTemplatePlacer.loadTemplate(level, BLOCKHOUSE_TEMPLATE);
        if (bhOpt.isPresent()) {
            placeCompoundStructure(level, bhOpt.get(), min1, origin1, BLOCKHOUSE_SIZE, rot1, snapshot, allPlaced, chestPositions, lootSeedBase ^ 11L);
            placeCompoundStructure(level, bhOpt.get(), min2, origin2, BLOCKHOUSE_SIZE, rot2, snapshot, allPlaced, chestPositions, lootSeedBase ^ 29L);
        }

        // 2. Place Central Fireplace
        Optional<StructureTemplate> fpOpt = MissionTemplatePlacer.loadTemplate(level, FIREPLACE_TEMPLATE);
        if (fpOpt.isPresent()) {
            placeCompoundStructure(level, fpOpt.get(), minF, originF, FIREPLACE_SIZE, rotF, snapshot, allPlaced, null, lootSeedBase);
        }

        // 3. Clear open yard corridor between the two blockhouses
        clearYardCorridor(level, layout, snapshot);

        // 4. Script-placed minefield (50% surface under 1 snow layer, 50% buried 1 block below surface)
        placeScriptedMinefield(level, regionX, regionZ, subX, subZ, layout, min1, min2, minF, siteSeed, snapshot, minePositions, allPlaced);

        // 5. Garrison spawn positions
        BlockPos bh1Commander = resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin1, 5, 1, 5, rot1));
        BlockPos bh1Elite = resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin1, 7, 1, 6, rot1));

        List<BlockPos> bh2Warriors = List.of(
                resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin2, 5, 1, 5, rot2)),
                resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin2, 7, 1, 5, rot2)),
                resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin2, 5, 1, 7, rot2))
        );

        List<BlockPos> roof1Marksmen = List.of(
                resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin1, 3, 7, 7, rot1)),
                resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin1, 7, 7, 7, rot1))
        );
        BlockPos roof1Cannoneer = resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin1, 5, 7, 5, rot1));

        List<BlockPos> roof2Marksmen = List.of(
                resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin2, 3, 7, 7, rot2)),
                resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin2, 7, 7, 7, rot2))
        );
        BlockPos roof2Cannoneer = resolveStandPos(level, MissionTemplatePlacer.transformLocalPos(origin2, 5, 7, 5, rot2));

        return new MinefieldBuildResult(
                layout.centerAnchor(),
                chestPositions,
                minePositions,
                new ArrayList<>(allPlaced),
                bh1Commander,
                bh1Elite,
                bh2Warriors,
                roof1Marksmen,
                roof1Cannoneer,
                roof2Marksmen,
                roof2Cannoneer
        );
    }

    private static void placeCompoundStructure(
            ServerLevel level,
            StructureTemplate template,
            BlockPos minCorner,
            BlockPos origin,
            Vec3i size,
            Rotation rot,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced,
            List<BlockPos> chestPositions,
            long lootSeedBase
    ) {
        MissionTemplatePlacer.clearAirAboveFootprint(level, minCorner, size.getX(), size.getY() + 4, size.getZ(), snapshot);
        BoundingBox box = MissionTemplatePlacer.placeRotatedTemplate(level, template, origin, rot, snapshot, true);
        if (box == null) {
            return;
        }
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                MissionTemplatePlacer.buildTowerFoundationColumn(
                        level, x, z, minCorner.getY() - 1,
                        Blocks.COBBLESTONE.defaultBlockState(),
                        Blocks.SNOW_BLOCK.defaultBlockState(),
                        allPlaced, snapshot);
            }
        }
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int y = box.minY(); y <= box.maxY(); y++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState st = level.getBlockState(p);
                    if (st.isAir()) continue;
                    BlockPos imm = p.immutable();
                    allPlaced.add(imm);
                    if (chestPositions != null && st.is(Blocks.CHEST)) {
                        chestPositions.add(imm);
                        ForestMissionStructures.assignChestLootTable(
                                level, imm, LOOT_MINEFIELD_CHEST, lootSeedBase ^ (imm.asLong() * 0x9E3779B97F4A7C15L));
                    }
                }
            }
        }
    }

    private static void clearYardCorridor(
            ServerLevel level,
            MinefieldSiteLayout layout,
            MissionSiteSnapshot snapshot
    ) {
        BlockPos c = layout.centerAnchor();
        int hw = layout.eastWestAxis() ? 4 : 3;
        int hl = layout.eastWestAxis() ? 3 : 4;
        int baseY = Math.min(layout.groundY1(), Math.min(layout.groundY2(), layout.groundYFire()));
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int dx = -hw; dx <= hw; dx++) {
            for (int dz = -hl; dz <= hl; dz++) {
                if (Math.abs(dx) <= 3 && Math.abs(dz) <= 3) continue; // Keep 7x7 fireplace intact
                for (int y = baseY + 1; y <= baseY + 7; y++) {
                    BlockPos p = new BlockPos(c.getX() + dx, y, c.getZ() + dz);
                    if (!level.hasChunkAt(p)) continue;
                    if (!level.getBlockState(p).isAir()) {
                        if (snapshot != null) {
                            snapshot.setBlock(level, p, air, 3);
                        } else {
                            level.setBlock(p, air, 3);
                        }
                    }
                }
            }
        }
    }

    private static void placeScriptedMinefield(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            MinefieldSiteLayout layout,
            BlockPos min1,
            BlockPos min2,
            BlockPos minF,
            long siteSeed,
            MissionSiteSnapshot snapshot,
            List<BlockPos> minePositions,
            Set<BlockPos> allPlaced
    ) {
        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS + 2;
        int subMaxX = subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS - 5;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS + 2;
        int subMaxZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 5;

        BoundingBox ex1 = new BoundingBox(min1.getX() - 2, min1.getY(), min1.getZ() - 2, min1.getX() + 12, min1.getY() + 12, min1.getZ() + 12);
        BoundingBox ex2 = new BoundingBox(min2.getX() - 2, min2.getY(), min2.getZ() - 2, min2.getX() + 12, min2.getY() + 12, min2.getZ() + 12);
        BoundingBox exF = new BoundingBox(minF.getX() - 2, minF.getY(), minF.getZ() - 2, minF.getX() + 8, minF.getY() + 6, minF.getZ() + 8);

        BlockPos center = layout.centerAnchor();
        List<int[]> candidates = new ArrayList<>();
        int minRSq = MINE_MIN_RADIUS * MINE_MIN_RADIUS;
        int maxRSq = MINE_MAX_RADIUS * MINE_MAX_RADIUS;

        for (int dx = -MINE_MAX_RADIUS; dx <= MINE_MAX_RADIUS; dx++) {
            for (int dz = -MINE_MAX_RADIUS; dz <= MINE_MAX_RADIUS; dz++) {
                int rSq = dx * dx + dz * dz;
                if (rSq < minRSq || rSq > maxRSq) continue;
                int wx = center.getX() + dx;
                int wz = center.getZ() + dz;
                if (wx < subMinX || wx > subMaxX || wz < subMinZ || wz > subMaxZ) continue;
                if (inside2D(ex1, wx, wz) || inside2D(ex2, wx, wz) || inside2D(exF, wx, wz)) continue;
                candidates.add(new int[] { wx, wz });
            }
        }

        RandomSource rng = RandomSource.create(siteSeed ^ 0x4D494E45464C44L);
        Collections.shuffle(candidates, new java.util.Random(rng.nextLong()));

        BlockState pillagerMine = WarfrontBlocks.PILLAGER_LANDMINE.get().defaultBlockState();
        BlockState snowLayer1 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1);
        BlockState snowBlock = Blocks.SNOW_BLOCK.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        int placedCount = 0;
        for (int[] coord : candidates) {
            int wx = coord[0];
            int wz = coord[1];
            boolean tooClose = false;
            for (BlockPos existing : minePositions) {
                if (Math.max(Math.abs(wx - existing.getX()), Math.abs(wz - existing.getZ())) < MINE_EXCLUSION_STEP) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose) continue;

            int standY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz, true);
            if (standY == Integer.MIN_VALUE) continue;
            int groundY = standY - 1;

            BlockPos checkPos = new BlockPos(wx, groundY, wz);
            if (!level.hasChunkAt(checkPos)) continue;

            // Alternate 50/50 between surface (with 1 layer of snow above) and 1 block below surface
            boolean surfaceVersion = (placedCount % 2) == 0;
            if (surfaceVersion) {
                BlockPos minePos = new BlockPos(wx, groundY, wz).immutable();
                BlockPos snowPos = minePos.above();
                // Ensure air at snowPos + 1 so entity 2-block headspace isn't choked by grass/snow layers
                BlockPos headPos = snowPos.above();
                if (!level.getBlockState(headPos).isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(level.getBlockState(headPos))) {
                    snapshot.setBlock(level, headPos, air, 3);
                }
                snapshot.setBlock(level, minePos, pillagerMine, 3);
                snapshot.setBlock(level, snowPos, snowLayer1, 3);
                minePositions.add(minePos);
                allPlaced.add(minePos);
                allPlaced.add(snowPos);
            } else {
                BlockPos minePos = new BlockPos(wx, groundY - 1, wz).immutable();
                BlockPos coverPos = minePos.above();
                BlockPos aboveCover = coverPos.above();
                // Ensure the surface block above the buried mine is a full solid block and ground below mine is supported
                BlockPos underMine = minePos.below();
                if (!level.getBlockState(underMine).isCollisionShapeFullBlock(level, underMine)) {
                    snapshot.setBlock(level, underMine, snowBlock, 3);
                    allPlaced.add(underMine.immutable());
                }
                snapshot.setBlock(level, minePos, pillagerMine, 3);
                if (!level.getBlockState(coverPos).isCollisionShapeFullBlock(level, coverPos)) {
                    snapshot.setBlock(level, coverPos, snowBlock, 3);
                    allPlaced.add(coverPos.immutable());
                }
                if (!level.getBlockState(aboveCover).isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(level.getBlockState(aboveCover))) {
                    snapshot.setBlock(level, aboveCover, air, 3);
                }
                minePositions.add(minePos);
                allPlaced.add(minePos);
            }
            placedCount++;
        }
    }

    private static boolean inside2D(BoundingBox box, int x, int z) {
        return x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ();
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
