package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import com.warfront.mission.site.MissionTemplatePlacer.GenericStructureResult;
import com.warfront.spawn.EnemyEncounterSpawner;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Structure builders for Highland & Peak (Mountain/Hills) biome missions.
 */
public final class MountainMissionStructures {

    private MountainMissionStructures() {
    }

    public record MountainLookoutPostResult(
            List<BlockPos> allStructureBlocks,
            List<BlockPos> upperHousingBlocks,
            BlockPos rewardChestPos,
            List<BlockPos> balconyCornerPositions,
            List<BlockPos> interiorSpawnPositions
    ) {}

    public static GenericStructureResult buildMountainLookoutPost(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        MountainLookoutPostResult detailed = buildMountainLookoutPostDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.upperHousingBlocks());
    }

    private static final ResourceLocation MOUNTAIN_LOOKOUT_POST_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "mountain/mountain_lookout_post");

    /**
     * Places the native NBT Summit Observation Post structure template (13x24x13) with stepped
     * downward foundations under leg columns and the ground entrance pad.
     * Separately tracks upper housing blocks (Y >= anchorY + 16, excluding chests) so the 50%
     * demolition/burn objective strictly evaluates the upper tower cabin, balcony, and roof.
     */
    public static MountainLookoutPostResult buildMountainLookoutPostDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        Set<BlockPos> upperHousing = new LinkedHashSet<>();

        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();
        int upperStartY = by + 16;

        List<BlockPos> balconyCorners = List.of(
                new BlockPos(bx - 5, by + 17, bz - 5),
                new BlockPos(bx + 5, by + 17, bz - 5),
                new BlockPos(bx + 5, by + 17, bz + 5),
                new BlockPos(bx - 5, by + 17, bz + 5)
        );

        List<BlockPos> interiorSpawns = List.of(
                new BlockPos(bx - 1, by + 17, bz),
                new BlockPos(bx, by + 17, bz),
                new BlockPos(bx, by + 17, bz + 1),
                new BlockPos(bx, by + 17, bz + 4)
        );

        BlockPos rewardChestPos = new BlockPos(bx - 2, by + 17, bz + 2);

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, MOUNTAIN_LOOKOUT_POST_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new MountainLookoutPostResult(
                    new ArrayList<>(allPlaced),
                    new ArrayList<>(upperHousing),
                    rewardChestPos,
                    balconyCorners,
                    interiorSpawns
            );
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        BlockPos origin = new BlockPos(bx - halfX, by, bz - halfZ);

        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState coarseDirt = Blocks.COARSE_DIRT.defaultBlockState();
        int[][] pillarCorners = {{-4, -4}, {4, -4}, {4, 4}, {-4, 4}};
        for (int[] c : pillarCorners) {
            MissionTemplatePlacer.buildTowerFoundationColumn(level, bx + c[0], bz + c[1], by - 1, cobble, stoneBricks, allPlaced, snapshot);
            MissionTemplatePlacer.buildTowerFoundationColumn(level, bx + c[0] - 1, bz + c[1], by - 1, cobble, stoneBricks, allPlaced, snapshot);
            MissionTemplatePlacer.buildTowerFoundationColumn(level, bx + c[0] + 1, bz + c[1], by - 1, cobble, stoneBricks, allPlaced, snapshot);
            MissionTemplatePlacer.buildTowerFoundationColumn(level, bx + c[0], bz + c[1] - 1, by - 1, cobble, stoneBricks, allPlaced, snapshot);
            MissionTemplatePlacer.buildTowerFoundationColumn(level, bx + c[0], bz + c[1] + 1, by - 1, cobble, stoneBricks, allPlaced, snapshot);
        }
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                MissionTemplatePlacer.buildTowerFoundationColumn(level, bx + x, bz + z, by - 1, cobble, coarseDirt, allPlaced, snapshot);
            }
        }

        if (!MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, false)) {
            return new MountainLookoutPostResult(
                    new ArrayList<>(allPlaced),
                    new ArrayList<>(upperHousing),
                    rewardChestPos,
                    balconyCorners,
                    interiorSpawns
            );
        }

        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (!state.isAir()) {
                        BlockPos immutable = p.immutable();
                        allPlaced.add(immutable);
                        if (snapshot != null) {
                            snapshot.recordOriginalState(immutable, Blocks.AIR.defaultBlockState());
                        }
                        if (state.is(Blocks.CHEST)) {
                            rewardChestPos = immutable;
                            if (level.getBlockEntity(immutable) instanceof ChestBlockEntity chest) {
                                populateLookoutPostChest(chest, level.getRandom());
                            }
                        } else if (immutable.getY() >= upperStartY) {
                            upperHousing.add(immutable);
                        }
                    }
                }
            }
        }

        return new MountainLookoutPostResult(
                new ArrayList<>(allPlaced),
                new ArrayList<>(upperHousing),
                rewardChestPos,
                balconyCorners,
                interiorSpawns
        );
    }

    /**
     * Populates the Summit Observation Post interior chest with
     * thematic mapping and archery supplies.
     */
    public static void populateLookoutPostChest(ChestBlockEntity chest, RandomSource random) {
        chest.clearContent();
        chest.setItem(11, new ItemStack(Items.SPYGLASS, 1));
        chest.setItem(15, new ItemStack(Items.COMPASS, 1));
        chest.setItem(4, new ItemStack(Items.MAP, 1 + random.nextInt(3)));
        chest.setItem(16, new ItemStack(Items.PAPER, 4 + random.nextInt(5)));
        chest.setItem(20, new ItemStack(Items.BOW, 1));
        chest.setItem(22, new ItemStack(Items.CROSSBOW, 1));
        chest.setItem(10, new ItemStack(Items.ARROW, 16 + random.nextInt(17)));
    }

    public record MountainRidgeCampResult(
            List<BlockPos> allStructureBlocks,
            List<BlockPos> chestPositions,
            List<BlockPos> stationedMarksmanPositions,
            List<BlockPos> stationedWarriorPositions,
            List<BlockPos> perimeterSpawnPositions
    ) {}

    public static GenericStructureResult buildMountainRidgeCamp(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        MountainRidgeCampResult detailed = buildMountainRidgeCampDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.chestPositions());
    }

    private static final ResourceLocation MOUNTAIN_RIDGE_CAMP_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "mountain/mountain_ridge_camp");

    public static final ResourceKey<LootTable> LOOT_RIDGE_CAMP_WEAPONS = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/mountain_ridge_camp_weapons"));
    public static final ResourceKey<LootTable> LOOT_RIDGE_CAMP_FOOD = ResourceKey.create(
            Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/mountain_ridge_camp_food"));

    /**
     * Places the native NBT Highland Ridge Camp structure template (17x9x17) with stepped
     * downward foundations under the Y=0 camp pad, auto-discovers the placed reward chests,
     * and returns verified spawn coordinates for the camp garrison and perimeter sentries.
     */
    public static MountainRidgeCampResult buildMountainRidgeCampDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> chestPositions = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();
        int campBaseY = by - 1;

        List<BlockPos> marksmanSpots = List.of(
                new BlockPos(bx - 3, by, bz - 3),
                new BlockPos(bx + 2, by, bz - 1),
                new BlockPos(bx - 2, by, bz + 2)
        );
        List<BlockPos> warriorSpots = List.of(
                new BlockPos(bx + 1, by, bz - 2),
                new BlockPos(bx - 2, by, bz + 1)
        );
        List<BlockPos> perimeterSpots = List.of(
                new BlockPos(bx - 8, by, bz),
                new BlockPos(bx + 8, by, bz),
                new BlockPos(bx, by, bz - 8)
        );

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, MOUNTAIN_RIDGE_CAMP_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new MountainRidgeCampResult(
                    new ArrayList<>(allPlaced),
                    chestPositions,
                    marksmanSpots,
                    warriorSpots,
                    perimeterSpots
            );
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        BlockPos origin = new BlockPos(bx - (sizeX / 2), campBaseY, bz - (sizeZ / 2));

        if (!MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, false)) {
            return new MountainRidgeCampResult(
                    new ArrayList<>(allPlaced),
                    chestPositions,
                    marksmanSpots,
                    warriorSpots,
                    perimeterSpots
            );
        }

        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState coarseDirt = Blocks.COARSE_DIRT.defaultBlockState();

        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (!state.isAir()) {
                        BlockPos immutable = p.immutable();
                        allPlaced.add(immutable);
                        if (snapshot != null) {
                            snapshot.recordOriginalState(immutable, Blocks.AIR.defaultBlockState());
                        }
                        if (y == 0) {
                            MissionTemplatePlacer.buildTowerFoundationColumn(level, immutable.getX(), immutable.getZ(), campBaseY - 1, cobble, coarseDirt, allPlaced, snapshot);
                        }
                        if (state.is(Blocks.CHEST)) {
                            chestPositions.add(immutable);
                            boolean isEastTent = (immutable.getX() - bx) > (immutable.getZ() - bz);
                            ResourceKey<LootTable> lootTable = isEastTent ? LOOT_RIDGE_CAMP_WEAPONS : LOOT_RIDGE_CAMP_FOOD;
                            ForestMissionStructures.assignChestLootTable(
                                    level, immutable, lootTable, com.warfront.mission.WeightedMissionSelector.mix64(immutable.asLong() ^ level.getSeed()));
                        }
                    }
                }
            }
        }

        return new MountainRidgeCampResult(
                new ArrayList<>(allPlaced),
                chestPositions,
                marksmanSpots,
                warriorSpots,
                perimeterSpots
        );
    }

    public record BeaconBastionResult(
            List<BlockPos> allStructureBlocks,
            List<BlockPos> beaconCorePositions,
            BlockPos beaconMechanismCenter,
            BlockPos commanderSpawnPos,
            List<BlockPos> ironcladSpawnPositions,
            List<BlockPos> rapidbowSpawnPositions,
            List<BlockPos> marksmanSpawnPositions
    ) {}

    public static GenericStructureResult buildSummitBeaconBastion(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        BeaconBastionResult detailed = buildSummitBeaconBastionDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.beaconCorePositions());
    }

    private static final ResourceLocation MOUNTAIN_BEACON_BASTION_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "mountain/mountain_beacon_bastion");

    /**
     * Places the native NBT Summit Signal Beacon bastion structure template (17x27x15)
     * with stepped downward foundations under the Y=0 pad, auto-discovers the 2-tall Redstone Block
     * floodlight core blocks, and wraps terrain-conforming perimeter fencing around the bastion.
     */
    public static BeaconBastionResult buildSummitBeaconBastionDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> corePositions = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockPos fallbackMechanismCenter = new BlockPos(bx + 3, by + 21, bz - 2).immutable();
        BlockPos commanderSpawn = new BlockPos(bx - 4, by + 1, bz - 2);
        List<BlockPos> ironcladSpawns = List.of(
                new BlockPos(bx + 1, by + 1, bz + 7),
                new BlockPos(bx + 5, by + 1, bz + 7)
        );
        List<BlockPos> rapidbowSpawns = List.of(
                new BlockPos(bx, by + 21, bz - 5),
                new BlockPos(bx + 6, by + 21, bz + 1)
        );
        List<BlockPos> marksmanSpawns = List.of(
                new BlockPos(bx + 1, by + 6, bz + 3),
                new BlockPos(bx + 5, by + 6, bz + 3),
                new BlockPos(bx + 6, by + 21, bz - 5)
        );

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, MOUNTAIN_BEACON_BASTION_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new BeaconBastionResult(
                    new ArrayList<>(allPlaced),
                    corePositions,
                    fallbackMechanismCenter,
                    commanderSpawn,
                    ironcladSpawns,
                    rapidbowSpawns,
                    marksmanSpawns
            );
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        BlockPos origin = new BlockPos(bx - halfX, by, bz - halfZ);

        if (!MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, false)) {
            return new BeaconBastionResult(
                    new ArrayList<>(allPlaced),
                    corePositions,
                    fallbackMechanismCenter,
                    commanderSpawn,
                    ironcladSpawns,
                    rapidbowSpawns,
                    marksmanSpawns
            );
        }

        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stone = Blocks.STONE_BRICKS.defaultBlockState();

        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (!state.isAir()) {
                        BlockPos immutable = p.immutable();
                        allPlaced.add(immutable);
                        if (snapshot != null) {
                            snapshot.recordOriginalState(immutable, Blocks.AIR.defaultBlockState());
                        }
                        if (y == 0) {
                            MissionTemplatePlacer.buildTowerFoundationColumn(level, immutable.getX(), immutable.getZ(), by - 1, cobble, stone, allPlaced, snapshot);
                        }
                        if (state.is(Blocks.REDSTONE_BLOCK)) {
                            corePositions.add(immutable);
                        }
                    }
                }
            }
        }

        corePositions.sort(Comparator.comparingInt(BlockPos::getY));
        BlockPos mechanismCenter = corePositions.isEmpty() ? fallbackMechanismCenter : corePositions.get(0);

        buildBeaconPerimeterFences(level, anchor, halfX, halfZ, snapshot, allPlaced);

        return new BeaconBastionResult(
                new ArrayList<>(allPlaced),
                corePositions,
                mechanismCenter,
                commanderSpawn,
                ironcladSpawns,
                rapidbowSpawns,
                marksmanSpawns
        );
    }

    /**
     * Dynamically conforms perimeter stone wall fencing to surrounding mountain slopes
     * around the Signal Beacon bastion, leaving a clear South entrance path.
     */
    public static void buildBeaconPerimeterFences(
            ServerLevel level, BlockPos anchor, int halfX, int halfZ, MissionSiteSnapshot snapshot, Set<BlockPos> allPlaced) {
        int bx = anchor.getX();
        int bz = anchor.getZ();
        int radiusX = halfX + 4;
        int radiusZ = halfZ + 4;
        BlockState stoneWall = Blocks.STONE_BRICK_WALL.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState lantern = Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false);

        Set<Long> visited = new HashSet<>();
        int steps = 72;
        int postCounter = 0;

        for (int i = 0; i < steps; i++) {
            double theta = (2.0D * Math.PI * i) / steps;
            int dx = (int) Math.round(Math.cos(theta) * radiusX);
            int dz = (int) Math.round(Math.sin(theta) * radiusZ);

            if (Math.abs(dx) <= halfX && Math.abs(dz) <= halfZ) continue;
            if (dz > halfZ - 1 && dx >= 1 && dx <= 5) continue;

            long key = (((long) (bx + dx)) << 32) ^ ((bz + dz) & 0xFFFFFFFFL);
            if (!visited.add(key)) continue;

            int worldX = bx + dx;
            int worldZ = bz + dz;
            int surfY = EnemyEncounterSpawner.findDryLandSurfaceY(level, worldX, worldZ);
            if (surfY == Integer.MIN_VALUE) {
                surfY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, worldX, worldZ);
            }
            if (surfY < anchor.getY() - 10 || surfY > anchor.getY() + 12) continue;

            for (int depth = 1; depth <= 2; depth++) {
                BlockPos below = new BlockPos(worldX, surfY - depth, worldZ);
                BlockState bState = level.getBlockState(below);
                if (bState.isAir() || !bState.blocksMotion()) {
                    MissionTemplatePlacer.placeStructureBlock(level, snapshot, below, cobble, allPlaced);
                }
            }

            BlockPos postPos = new BlockPos(worldX, surfY, worldZ);
            MissionTemplatePlacer.placeStructureBlock(level, snapshot, postPos, stoneWall, allPlaced);
            if (postCounter % 6 == 0) {
                MissionTemplatePlacer.placeStructureBlock(level, snapshot, postPos.above(), lantern, allPlaced);
            }
            postCounter++;
        }
    }

    public record MountainRidgeBatteryResult(
            List<BlockPos> allStructureBlocks,
            List<BlockPos> mortarPositions,
            List<BlockPos> cannoneerSpawnPositions,
            List<BlockPos> rapidbowSpawnPositions,
            List<BlockPos> ironcladSpawnPositions
    ) {}

    public static GenericStructureResult buildMountainRidgeBattery(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        MountainRidgeBatteryResult detailed = buildMountainRidgeBatteryDetailed(level, anchor, snapshot);
        return new GenericStructureResult(detailed.allStructureBlocks(), detailed.mortarPositions());
    }

    /**
     * Delegates to {@link MountainRidgeBatteryBuilder} to construct the 3-tower Great Wall mortar line
     * at the supplied center anchor (used by admin structure-block placement & legacy callers).
     */
    public static MountainRidgeBatteryResult buildMountainRidgeBatteryDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        MountainRidgeBatteryBuilder.RidgeWallLayout layout =
                MountainRidgeBatteryBuilder.resolveLayoutAtExactAnchor(level, anchor, false);
        MountainRidgeBatteryBuilder.RidgeBatteryBuildResult res =
                MountainRidgeBatteryBuilder.buildRidgeBattery(level, layout, snapshot);
        return new MountainRidgeBatteryResult(
                res.allStructureBlocks(),
                res.mortarPositions(),
                res.cannoneerSpawns(),
                res.rapidbowSpawns(),
                res.ironcladSpawns()
        );
    }
}
