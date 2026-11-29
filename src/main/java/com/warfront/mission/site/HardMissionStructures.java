package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.WarfrontBlocks;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * Structure builders for Hard-tier mission objectives (Strongpoint Pillbox, Commander Camp,
 * Heavy Mortar Emplacement, and Broadcast Warhorn Tower).
 */
public final class HardMissionStructures {

    private HardMissionStructures() {
    }

    public record StrongpointResult(
            List<BlockPos> structureBlocks,
            List<BlockPos> shieldRelayPositions,
            BlockPos vaultPos
    ) {}

    /**
     * Builds a heavily fortified WWII-style concrete & deepslate pillbox redoubt (20x20 footprint).
     * Features narrow embrasure firing slits, angled entrance blast chicane, low-profile roof,
     * 2 volatile shield relays (sabotage targets), and 1 central heavy machinery vault (salvage prize).
     */
    public static StrongpointResult buildStrongpointPillbox(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placedBlocks = new ArrayList<>();
        List<BlockPos> shieldRelays = new ArrayList<>();

        BlockState deepslateBricks = Blocks.DEEPSLATE_BRICKS.defaultBlockState();
        BlockState polishedDeepslate = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState cobbledDeepslate = Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        BlockState slab = Blocks.POLISHED_DEEPSLATE_SLAB.defaultBlockState();
        BlockState ironBars = Blocks.IRON_BARS.defaultBlockState();
        BlockState relayBlock = WarfrontBlocks.DEFENSE_SHIELD_RELAY.get().defaultBlockState();
        BlockState vaultBlock = WarfrontBlocks.HEAVY_MACHINERY_VAULT.get().defaultBlockState();

        int baseY = anchor.getY();
        int minX = anchor.getX() - 9;
        int maxX = anchor.getX() + 10;
        int minZ = anchor.getZ() - 9;
        int maxZ = anchor.getZ() + 10;

        // 1. Foundation: Stepped downward foundations and interior clearing
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                boolean isEdge = (x == minX || x == maxX || z == minZ || z == maxZ);

                BlockPos colPos = new BlockPos(x, baseY - 1, z);
                int depth = 0;
                while (depth < 8 && (level.getBlockState(colPos).isAir() || level.getBlockState(colPos).liquid())) {
                    snapshot.setBlock(level, colPos, isEdge ? cobbledDeepslate : polishedDeepslate, 3);
                    placedBlocks.add(colPos.immutable());
                    colPos = colPos.below();
                    depth++;
                }

                for (int yOff = 0; yOff <= 6; yOff++) {
                    BlockPos airPos = new BlockPos(x, baseY + yOff, z);
                    if (!level.getBlockState(airPos).isAir()) {
                        snapshot.setBlock(level, airPos, Blocks.AIR.defaultBlockState(), 3);
                    }
                }

                BlockPos floorPos = new BlockPos(x, baseY, z);
                snapshot.setBlock(level, floorPos, polishedDeepslate, 3);
                placedBlocks.add(floorPos.immutable());
            }
        }

        // 2. Thick Outer Walls & Firing Embrasures
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                boolean isOuterWall = (x == minX || x == maxX || z == minZ || z == maxZ);
                boolean isCorner = (x == minX || x == maxX) && (z == minZ || z == maxZ);

                if (isOuterWall) {
                    for (int yOff = 1; yOff <= 4; yOff++) {
                        BlockPos wallPos = new BlockPos(x, baseY + yOff, z);

                        if (z == maxZ && (x >= anchor.getX() - 1 && x <= anchor.getX() + 1) && yOff <= 3) {
                            continue;
                        }

                        boolean isEmbrasure = (yOff == 2) && !isCorner && (
                                (z == minZ && Math.abs(x - anchor.getX()) % 4 == 2) ||
                                (x == minX && Math.abs(z - anchor.getZ()) % 4 == 2) ||
                                (x == maxX && Math.abs(z - anchor.getZ()) % 4 == 2)
                        );

                        BlockState blockToPlace = isEmbrasure ? ironBars : deepslateBricks;
                        snapshot.setBlock(level, wallPos, blockToPlace, 3);
                        placedBlocks.add(wallPos.immutable());
                    }
                }

                BlockPos roofPos = new BlockPos(x, baseY + 5, z);
                snapshot.setBlock(level, roofPos, deepslateBricks, 3);
                placedBlocks.add(roofPos.immutable());

                if (isOuterWall) {
                    BlockPos parapetPos = new BlockPos(x, baseY + 6, z);
                    snapshot.setBlock(level, parapetPos, slab, 3);
                    placedBlocks.add(parapetPos.immutable());
                }
            }
        }

        // 3. Blast Chicane Baffle Wall inside South Entrance
        for (int x = anchor.getX() - 2; x <= anchor.getX() + 2; x++) {
            for (int yOff = 1; yOff <= 3; yOff++) {
                BlockPos chicanePos = new BlockPos(x, baseY + yOff, maxZ - 2);
                snapshot.setBlock(level, chicanePos, deepslateBricks, 3);
                placedBlocks.add(chicanePos.immutable());
            }
        }

        // 4. Central Vault & Objectives
        BlockPos vaultPos = new BlockPos(anchor.getX(), baseY + 1, anchor.getZ());
        snapshot.setBlock(level, vaultPos, vaultBlock, 3);
        placedBlocks.add(vaultPos.immutable());

        BlockPos relay1 = new BlockPos(anchor.getX() - 4, baseY + 1, anchor.getZ());
        snapshot.setBlock(level, relay1, relayBlock, 3);
        placedBlocks.add(relay1.immutable());
        shieldRelays.add(relay1);

        BlockPos relay2 = new BlockPos(anchor.getX() + 4, baseY + 1, anchor.getZ());
        snapshot.setBlock(level, relay2, relayBlock, 3);
        placedBlocks.add(relay2.immutable());
        shieldRelays.add(relay2);

        snapshot.setBlock(level, vaultPos.above(), Blocks.LANTERN.defaultBlockState(), 3);
        snapshot.setBlock(level, relay1.above(), Blocks.REDSTONE_TORCH.defaultBlockState(), 3);
        snapshot.setBlock(level, relay2.above(), Blocks.REDSTONE_TORCH.defaultBlockState(), 3);

        return new StrongpointResult(placedBlocks, shieldRelays, vaultPos);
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

    /**
     * Places the native NBT Pillager Commander Camp structure template (27x13x31).
     * Placed centered at the anchor with a -2 block vertical offset to bed foundation blocks underground.
     * Populates soldier tent chests and commander double chests while leaving prop barrels empty.
     */
    public static OfficerCampResult buildOfficerCamp(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> structureBlocks = new ArrayList<>();
        List<BlockPos> warDeskPositions = new ArrayList<>();
        List<BlockPos> bodyguardSpawns = new ArrayList<>();
        List<BlockPos> patrolSpawns = new ArrayList<>();

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, COMMANDER_CAMP_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new OfficerCampResult(structureBlocks, anchor, warDeskPositions, anchor, bodyguardSpawns, patrolSpawns);
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        BlockPos origin = new BlockPos(anchor.getX() - halfX, anchor.getY() - 2, anchor.getZ() - halfZ);

        if (!MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, false)) {
            return new OfficerCampResult(structureBlocks, anchor, warDeskPositions, anchor, bodyguardSpawns, patrolSpawns);
        }

        List<BlockPos> soldierChestPositions = new ArrayList<>();
        List<BlockPos> commanderChestPositions = new ArrayList<>();

        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (!state.isAir()) {
                        structureBlocks.add(p.immutable());
                        snapshot.recordOriginalState(p, Blocks.AIR.defaultBlockState());
                        if (state.is(WarfrontBlocks.COMMANDER_WAR_DESK.get())) {
                            warDeskPositions.add(p.immutable());
                        } else if (state.is(Blocks.CHEST)) {
                            if (z >= 20) {
                                commanderChestPositions.add(p.immutable());
                            } else {
                                soldierChestPositions.add(p.immutable());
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
            warDeskMid = origin.offset(13, 2, 24);
        }

        BlockPos commanderSpawn = origin.offset(13, 2, 22);

        bodyguardSpawns.add(origin.offset(10, 2, 23));
        bodyguardSpawns.add(origin.offset(16, 2, 23));

        patrolSpawns.add(origin.offset(13, 2, 6));
        patrolSpawns.add(origin.offset(6, 2, 13));
        patrolSpawns.add(origin.offset(20, 2, 13));
        patrolSpawns.add(origin.offset(13, 2, 15));

        Warfront.LOGGER.info("[Warfront] Placed Commander Camp (size {}x{}x{}) at {}. Located {} war desk blocks.",
                sizeX, sizeY, sizeZ, origin, warDeskPositions.size());

        return new OfficerCampResult(structureBlocks, warDeskMid, warDeskPositions, commanderSpawn, bodyguardSpawns, patrolSpawns);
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
            List<BlockPos> mortarPositions
    ) {}

    private static final ResourceLocation MORTAR_EMPLACEMENT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "universal/pillager_mortar_emplacement");

    /**
     * Places the native NBT Pillager Heavy Mortar Emplacement structure template.
     * Placed centered at the anchor with a -5 block vertical offset to bed foundations underground.
     */
    public static ArtilleryBatteryResult buildArtilleryBattery(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> structureBlocks = new ArrayList<>();
        List<BlockPos> mortarPositions = new ArrayList<>();

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, MORTAR_EMPLACEMENT_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new ArtilleryBatteryResult(structureBlocks, mortarPositions);
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        BlockPos origin = new BlockPos(anchor.getX() - halfX, anchor.getY() - 5, anchor.getZ() - halfZ);

        if (!MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, false)) {
            return new ArtilleryBatteryResult(structureBlocks, mortarPositions);
        }

        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (!state.isAir()) {
                        structureBlocks.add(p.immutable());
                        snapshot.recordOriginalState(p, Blocks.AIR.defaultBlockState());
                        if (state.is(WarfrontBlocks.MORTAR.get())) {
                            mortarPositions.add(p.immutable());
                            for (int yUp = 1; yUp <= 8; yUp++) {
                                BlockPos skyP = p.above(yUp);
                                if (!level.getBlockState(skyP).isAir()) {
                                    snapshot.recordOriginalState(skyP, level.getBlockState(skyP));
                                    snapshot.setBlock(level, skyP, Blocks.AIR.defaultBlockState(), 3);
                                }
                            }
                        }
                    }
                }
            }
        }

        for (int x = 0; x < sizeX; x++) {
            for (int z : new int[]{0, sizeZ - 1}) {
                BlockPos rim = origin.offset(x, sizeY - 1, z);
                BlockPos outer = (z == 0) ? rim.north() : rim.south();
                int groundBelow = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, outer.getX(), outer.getZ());
                if (rim.getY() - groundBelow >= 2) {
                    BlockPos step = outer.atY(rim.getY() - 1);
                    if (level.getBlockState(step).isAir()) {
                        snapshot.recordOriginalState(step, level.getBlockState(step));
                        snapshot.setBlock(level, step, Blocks.COARSE_DIRT.defaultBlockState(), 3);
                        structureBlocks.add(step.immutable());
                    }
                }
            }
        }

        Warfront.LOGGER.info("[Warfront] Placed Mortar Emplacement (size {}x{}x{}) at {}. Located {} active mortar blocks.",
                sizeX, sizeY, sizeZ, origin, mortarPositions.size());

        return new ArtilleryBatteryResult(structureBlocks, mortarPositions);
    }

    private static final ResourceLocation BROADCAST_TOWER_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "universal/pillager_broadcast_tower");

    public record WarHornTowerResult(
            List<BlockPos> structureBlocks,
            List<BlockPos> fuseRelayPositions,
            List<BlockPos> hornBellPositions
    ) {
        public BlockPos fuseRelayPos() {
            return fuseRelayPositions.isEmpty() ? null : fuseRelayPositions.get(0);
        }

        public BlockPos hornBellPos() {
            return hornBellPositions.isEmpty() ? null : hornBellPositions.get(0);
        }
    }

    /**
     * Places the native NBT Pillager Broadcast Warhorn Tower structure template (7x30x7 footprint).
     * Placed directly on the anchor at ground level with 0 vertical offset.
     * Contains 4 Signal Fuse Relays (sabotage targets) and 4 Acoustic Horn Bells (salvage prizes).
     */
    public static WarHornTowerResult buildWarHornTower(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> structureBlocks = new ArrayList<>();
        List<BlockPos> fusePositions = new ArrayList<>();
        List<BlockPos> hornBellPositions = new ArrayList<>();

        Optional<StructureTemplate> templateOpt = MissionTemplatePlacer.loadTemplate(level, BROADCAST_TOWER_TEMPLATE);
        if (templateOpt.isEmpty()) {
            return new WarHornTowerResult(structureBlocks, fusePositions, hornBellPositions);
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        BlockPos origin = new BlockPos(anchor.getX() - halfX, anchor.getY(), anchor.getZ() - halfZ);

        if (!MissionTemplatePlacer.placeUnrotatedTemplate(level, template, origin, snapshot, false)) {
            return new WarHornTowerResult(structureBlocks, fusePositions, hornBellPositions);
        }

        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (!state.isAir()) {
                        structureBlocks.add(p.immutable());
                        snapshot.recordOriginalState(p, Blocks.AIR.defaultBlockState());
                        if (state.is(WarfrontBlocks.SIGNAL_FUSE_RELAY.get())) {
                            fusePositions.add(p.immutable());
                        } else if (state.is(WarfrontBlocks.ACOUSTIC_HORN_BELL.get())) {
                            hornBellPositions.add(p.immutable());
                        }
                    }
                }
            }
        }

        Warfront.LOGGER.info("[Warfront] Placed Warhorn Tower (size {}x{}x{}) at {}. Located {} fuses, {} horn bells.",
                sizeX, sizeY, sizeZ, origin, fusePositions.size(), hornBellPositions.size());

        return new WarHornTowerResult(structureBlocks, fusePositions, hornBellPositions);
    }
}
