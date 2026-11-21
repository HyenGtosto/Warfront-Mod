package com.warfront.mission.site;

import com.warfront.block.AmmoRackBlock;
import com.warfront.block.WarfrontBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import com.warfront.Warfront;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Procedural lightweight temporary structure generator.
 *
 * Constructs compact, visually authentic field installations (Forward Outposts,
 * Scout Lookout Nests, Supply Props) with stepped downward foundations to ensure
 * zero floating structures on uneven terrain.
 *
 * All block modifications are automatically recorded in {@link MissionSiteSnapshot}
 * for clean, seamless restoration on mission completion or cancellation.
 */
public final class TemporaryStructureBuilder {

    private TemporaryStructureBuilder() {
    }

    /**
     * Places a compact temporary Supply Crate prop (Barrel) with cobblestone/plank base.
     */
    public static BlockPos placeSupplyCrate(ServerLevel level, BlockPos pos, MissionSiteSnapshot snapshot) {
        BlockState barrel = Blocks.BARREL.defaultBlockState();
        snapshot.setBlock(level, pos, barrel, 3);
        return pos;
    }

    // =========================================================================
    // Hard Tier Mission Structures
    // =========================================================================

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
        int maxX = anchor.getX() + 10; // 20x20
        int minZ = anchor.getZ() - 9;
        int maxZ = anchor.getZ() + 10;

        // 1. Foundation: Stepped downward foundations and interior clearing
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                boolean isEdge = (x == minX || x == maxX || z == minZ || z == maxZ);

                // Build foundation down to solid terrain
                BlockPos colPos = new BlockPos(x, baseY - 1, z);
                int depth = 0;
                while (depth < 8 && (level.getBlockState(colPos).isAir() || level.getBlockState(colPos).liquid())) {
                    snapshot.setBlock(level, colPos, isEdge ? cobbledDeepslate : polishedDeepslate, 3);
                    placedBlocks.add(colPos.immutable());
                    colPos = colPos.below();
                    depth++;
                }

                // Clear interior headroom up to Y+6
                for (int yOff = 0; yOff <= 6; yOff++) {
                    BlockPos airPos = new BlockPos(x, baseY + yOff, z);
                    if (!level.getBlockState(airPos).isAir()) {
                        snapshot.setBlock(level, airPos, Blocks.AIR.defaultBlockState(), 3);
                    }
                }

                // Ground floor paving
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

                        // South wall entrance chicane opening at Z == maxZ, X between anchor.getX()-1 and anchor.getX()+1
                        if (z == maxZ && (x >= anchor.getX() - 1 && x <= anchor.getX() + 1) && yOff <= 3) {
                            continue; // Doorway gap
                        }

                        // Embrasures (firing slits) at Y+2 on North, West, East walls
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

                // Low-profile roof at Y+5
                BlockPos roofPos = new BlockPos(x, baseY + 5, z);
                snapshot.setBlock(level, roofPos, deepslateBricks, 3);
                placedBlocks.add(roofPos.immutable());

                // Parapet slabs on roof edges at Y+6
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

        // Shield Relays (Volatile Sabotage Targets) flanking the vault
        BlockPos relay1 = new BlockPos(anchor.getX() - 4, baseY + 1, anchor.getZ());
        snapshot.setBlock(level, relay1, relayBlock, 3);
        placedBlocks.add(relay1.immutable());
        shieldRelays.add(relay1);

        BlockPos relay2 = new BlockPos(anchor.getX() + 4, baseY + 1, anchor.getZ());
        snapshot.setBlock(level, relay2, relayBlock, 3);
        placedBlocks.add(relay2.immutable());
        shieldRelays.add(relay2);

        // Moody bunker lighting
        snapshot.setBlock(level, vaultPos.above(), Blocks.LANTERN.defaultBlockState(), 3);
        snapshot.setBlock(level, relay1.above(), Blocks.REDSTONE_TORCH.defaultBlockState(), 3);
        snapshot.setBlock(level, relay2.above(), Blocks.REDSTONE_TORCH.defaultBlockState(), 3);

        return new StrongpointResult(placedBlocks, shieldRelays, vaultPos);
    }

    private static final ResourceLocation COMMANDER_CAMP_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "pillager_commander_camp");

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

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> templateOpt = manager.get(COMMANDER_CAMP_TEMPLATE);
        if (templateOpt.isEmpty() || templateOpt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Required commander camp template '{}' not found!", COMMANDER_CAMP_TEMPLATE);
            return new OfficerCampResult(structureBlocks, anchor, warDeskPositions, anchor, bodyguardSpawns, patrolSpawns);
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        // 27x13x31 footprint. Center template horizontally around anchor, -2 vertical offset
        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        BlockPos origin = new BlockPos(anchor.getX() - halfX, anchor.getY() - 2, anchor.getZ() - halfZ);

        // Record pre-existing non-air block states across structure volume for clean rollback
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

        // Place template
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);

        boolean placed = template.placeInWorld(level, origin, origin, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place commander camp template at {}", origin);
            return new OfficerCampResult(structureBlocks, anchor, warDeskPositions, anchor, bodyguardSpawns, patrolSpawns);
        }

        // Scan placed volume for all placed blocks, chests, and commander desks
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
                            // Big tent is at local z >= 20; soldier tents are at z < 20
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

        // Populate soldier chests (3 tents) with military supplies
        net.minecraft.util.RandomSource random = level.getRandom();
        for (BlockPos cp : soldierChestPositions) {
            if (level.getBlockEntity(cp) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                populateSoldierChest(chest, random);
            }
        }

        // Populate commander double chests in the big tent with high-value tactical loot
        for (BlockPos cp : commanderChestPositions) {
            if (level.getBlockEntity(cp) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                populateCommanderChest(chest, random);
            }
        }
        // Prop barrels in build are intentionally left empty with no loot

        // Midpoint of War Desk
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

        // Commander spawn pos: inside big tent right in front of tactical war desk
        BlockPos commanderSpawn = origin.offset(13, 2, 22);

        // Bodyguards: flanking inside the big tent
        bodyguardSpawns.add(origin.offset(10, 2, 23));
        bodyguardSpawns.add(origin.offset(16, 2, 23));

        // Outer patrol spawns: near soldier tents & central campfire
        patrolSpawns.add(origin.offset(13, 2, 6));  // North soldier tent
        patrolSpawns.add(origin.offset(6, 2, 13));  // West soldier tent
        patrolSpawns.add(origin.offset(20, 2, 13)); // East soldier tent
        patrolSpawns.add(origin.offset(13, 2, 15)); // Central campfire

        Warfront.LOGGER.info("[Warfront] Placed Commander Camp (size {}x{}x{}) at {}. Located {} war desk blocks.",
                sizeX, sizeY, sizeZ, origin, warDeskPositions.size());

        return new OfficerCampResult(structureBlocks, warDeskMid, warDeskPositions, commanderSpawn, bodyguardSpawns, patrolSpawns);
    }

    private static void populateSoldierChest(net.minecraft.world.level.block.entity.ChestBlockEntity chest, net.minecraft.util.RandomSource random) {
        chest.clearContent();
        chest.setItem(2, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ARROW, 16 + random.nextInt(17)));
        chest.setItem(4, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BREAD, 4 + random.nextInt(5)));
        chest.setItem(11, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_INGOT, 3 + random.nextInt(6)));
        chest.setItem(15, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.EMERALD, 1 + random.nextInt(4)));
        if (random.nextBoolean()) {
            chest.setItem(20, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.CROSSBOW));
        }
    }

    private static void populateCommanderChest(net.minecraft.world.level.block.entity.ChestBlockEntity chest, net.minecraft.util.RandomSource random) {
        chest.clearContent();
        chest.setItem(1, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GOLDEN_APPLE, 1 + random.nextInt(2)));
        chest.setItem(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 1 + random.nextInt(3)));
        chest.setItem(5, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.EMERALD, 5 + random.nextInt(9)));
        chest.setItem(10, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_BLOCK, 1 + random.nextInt(2)));
        chest.setItem(13, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.TNT, 2 + random.nextInt(3)));
        chest.setItem(16, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GUNPOWDER, 6 + random.nextInt(7)));
        chest.setItem(22, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.EXPERIENCE_BOTTLE, 4 + random.nextInt(5)));
        if (random.nextFloat() < 0.7F) {
            chest.setItem(24, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD));
        }
    }

    public record ArtilleryBatteryResult(
            List<BlockPos> structureBlocks,
            List<BlockPos> mortarPositions
    ) {}

    private static final ResourceLocation MORTAR_EMPLACEMENT_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "pillager_mortar_emplacement");

    /**
     * Places the native NBT Pillager Heavy Mortar Emplacement structure template.
     * Placed centered at the anchor with a -5 block vertical offset to bed foundations underground.
     */
    public static ArtilleryBatteryResult buildArtilleryBattery(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> structureBlocks = new ArrayList<>();
        List<BlockPos> mortarPositions = new ArrayList<>();

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> templateOpt = manager.get(MORTAR_EMPLACEMENT_TEMPLATE);
        if (templateOpt.isEmpty() || templateOpt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Required mortar emplacement template '{}' not found!", MORTAR_EMPLACEMENT_TEMPLATE);
            return new ArtilleryBatteryResult(structureBlocks, mortarPositions);
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        // Center template horizontally around anchor, -5 vertical offset so lower chambers sit underground
        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        BlockPos origin = new BlockPos(anchor.getX() - halfX, anchor.getY() - 5, anchor.getZ() - halfZ);

        // Record pre-existing non-air block states across structure volume for clean rollback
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

        // Place template
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);

        boolean placed = template.placeInWorld(level, origin, origin, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place mortar emplacement template at {}", origin);
            return new ArtilleryBatteryResult(structureBlocks, mortarPositions);
        }

        // Scan placed volume for all placed blocks and mortar positions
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
                            // Clear vertical airspace above mortar so firing line is completely clear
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

        // Perimeter walkability: ensure perimeter edges don't form impassable 2+ block vertical dirt walls
        for (int x = 0; x < sizeX; x++) {
            for (int z : new int[]{0, sizeZ - 1}) {
                BlockPos rim = origin.offset(x, sizeY - 1, z);
                BlockPos outer = (z == 0) ? rim.north() : rim.south();
                int groundBelow = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, outer.getX(), outer.getZ());
                if (rim.getY() - groundBelow >= 2) {
                    // Place gentle step down so mobs can traverse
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
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "pillager_broadcast_tower");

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

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> templateOpt = manager.get(BROADCAST_TOWER_TEMPLATE);
        if (templateOpt.isEmpty() || templateOpt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Required broadcast tower template '{}' not found!", BROADCAST_TOWER_TEMPLATE);
            return new WarHornTowerResult(structureBlocks, fusePositions, hornBellPositions);
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        // 7x30x7 footprint. Centered on anchor horizontally, 0 vertical offset
        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        BlockPos origin = new BlockPos(anchor.getX() - halfX, anchor.getY(), anchor.getZ() - halfZ);

        // Record pre-existing non-air block states across structure volume for clean rollback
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

        // Place template
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);

        boolean placed = template.placeInWorld(level, origin, origin, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place broadcast tower template at {}", origin);
            return new WarHornTowerResult(structureBlocks, fusePositions, hornBellPositions);
        }

        // Scan placed volume for all placed blocks, fuses, and acoustic bells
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

    // =========================================================================
    // Biome-Specific Procedural Temporary Structures
    // =========================================================================

    public record GenericStructureResult(
            List<BlockPos> structureBlocks,
            List<BlockPos> targetPositions
    ) {}

    public static void buildFoundationColumn(ServerLevel level, int x, int z, int startY, BlockState state, List<BlockPos> placed, MissionSiteSnapshot snapshot) {
        BlockPos pos = new BlockPos(x, startY, z);
        int depth = 0;
        while (depth < 8 && (level.getBlockState(pos).isAir() || level.getBlockState(pos).liquid())) {
            snapshot.setBlock(level, pos, state, 3);
            placed.add(pos.immutable());
            pos = pos.below();
            depth++;
        }
    }

    // --- 1. Highlands & Peaks (Mountain & Hills) ---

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
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "mountain_lookout_post");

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

        // Updated Scout patrol corners: 1 block outer in each direction (x, z = ±5) at walkway Y = by + 17
        List<BlockPos> balconyCorners = List.of(
                new BlockPos(bx - 5, by + 17, bz - 5),
                new BlockPos(bx + 5, by + 17, bz - 5),
                new BlockPos(bx + 5, by + 17, bz + 5),
                new BlockPos(bx - 5, by + 17, bz + 5)
        );

        // Garrison spawns: slots 0..2 (Marksmen) inside cabin, slot 3 (Warrior) outside South door on inner walkway
        List<BlockPos> interiorSpawns = List.of(
                new BlockPos(bx - 1, by + 17, bz),
                new BlockPos(bx, by + 17, bz),
                new BlockPos(bx, by + 17, bz + 1),
                new BlockPos(bx, by + 17, bz + 4)
        );

        BlockPos rewardChestPos = new BlockPos(bx - 2, by + 17, bz + 2);

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> templateOpt = manager.get(MOUNTAIN_LOOKOUT_POST_TEMPLATE);
        if (templateOpt.isEmpty() || templateOpt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Required mountain lookout post template '{}' not found!", MOUNTAIN_LOOKOUT_POST_TEMPLATE);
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

        // Build stepped downward foundations beneath leg piers (+-4 and their +-1 collars) and central ground pad
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState coarseDirt = Blocks.COARSE_DIRT.defaultBlockState();
        int[][] pillarCorners = {{-4, -4}, {4, -4}, {4, 4}, {-4, 4}};
        for (int[] c : pillarCorners) {
            buildTowerFoundationColumn(level, bx + c[0], bz + c[1], by - 1, cobble, stoneBricks, allPlaced, snapshot);
            buildTowerFoundationColumn(level, bx + c[0] - 1, bz + c[1], by - 1, cobble, stoneBricks, allPlaced, snapshot);
            buildTowerFoundationColumn(level, bx + c[0] + 1, bz + c[1], by - 1, cobble, stoneBricks, allPlaced, snapshot);
            buildTowerFoundationColumn(level, bx + c[0], bz + c[1] - 1, by - 1, cobble, stoneBricks, allPlaced, snapshot);
            buildTowerFoundationColumn(level, bx + c[0], bz + c[1] + 1, by - 1, cobble, stoneBricks, allPlaced, snapshot);
        }
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                buildTowerFoundationColumn(level, bx + x, bz + z, by - 1, cobble, coarseDirt, allPlaced, snapshot);
            }
        }

        // Record pre-existing non-air block states across structure volume for clean rollback
        if (snapshot != null) {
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

        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);

        boolean placed = template.placeInWorld(level, origin, origin, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place mountain lookout post template at {}", origin);
            return new MountainLookoutPostResult(
                    new ArrayList<>(allPlaced),
                    new ArrayList<>(upperHousing),
                    rewardChestPos,
                    balconyCorners,
                    interiorSpawns
            );
        }

        // Scan placed volume for structure blocks, upper housing blocks, and reward chest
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

    private static void buildTowerFoundationColumn(
            ServerLevel level,
            int x, int z,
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

    /**
     * Populates the Summit Observation Post interior chest with Optical Rangefinder Lens
     * alongside thematic mapping and archery supplies.
     */
    public static void populateLookoutPostChest(ChestBlockEntity chest, RandomSource random) {
        chest.clearContent();
        chest.setItem(13, new ItemStack(WarfrontBlocks.OPTICAL_RANGEFINDER_LENS.get(), 1));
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
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "mountain_ridge_camp");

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
        // Perimeter Sentries outside tent walls: West Warrior (wp 6), East Warrior (wp 2), North Scout (wp 0)
        List<BlockPos> perimeterSpots = List.of(
                new BlockPos(bx - 8, by, bz),
                new BlockPos(bx + 8, by, bz),
                new BlockPos(bx, by, bz - 8)
        );

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> templateOpt = manager.get(MOUNTAIN_RIDGE_CAMP_TEMPLATE);
        if (templateOpt.isEmpty() || templateOpt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Required mountain ridge camp template '{}' not found!", MOUNTAIN_RIDGE_CAMP_TEMPLATE);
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

        // Capture pre-existing non-air blocks across template volume for clean rollback
        if (snapshot != null) {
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

        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);

        boolean placed = template.placeInWorld(level, origin, origin, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place mountain ridge camp template at {}", origin);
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
                            buildTowerFoundationColumn(level, immutable.getX(), immutable.getZ(), campBaseY - 1, cobble, coarseDirt, allPlaced, snapshot);
                        }
                        if (state.is(Blocks.CHEST)) {
                            chestPositions.add(immutable);
                            if (level.getBlockEntity(immutable) instanceof ChestBlockEntity chest) {
                                boolean isEastTent = (immutable.getX() - bx) > (immutable.getZ() - bz);
                                if (isEastTent) {
                                    populateRidgeCampWeaponChest(chest, level.getRandom());
                                } else {
                                    populateRidgeCampFoodChest(chest, level.getRandom());
                                }
                            }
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

    public static void populateRidgeCampFoodChest(ChestBlockEntity chest, RandomSource random) {
        chest.clearContent();
        chest.setItem(10, new ItemStack(Items.COOKED_BEEF, 4 + random.nextInt(5)));
        chest.setItem(12, new ItemStack(Items.COOKED_MUTTON, 4 + random.nextInt(5)));
        chest.setItem(14, new ItemStack(Items.BREAD, 5 + random.nextInt(6)));
        chest.setItem(16, new ItemStack(Items.COOKED_SALMON, 3 + random.nextInt(4)));
        chest.setItem(22, new ItemStack(Items.ARROW, 8 + random.nextInt(9)));
        if (random.nextBoolean()) {
            chest.setItem(4, new ItemStack(Items.GOLDEN_APPLE, 1));
        }
    }

    public static void populateRidgeCampWeaponChest(ChestBlockEntity chest, RandomSource random) {
        chest.clearContent();
        chest.setItem(11, new ItemStack(Items.CROSSBOW, 1));
        chest.setItem(13, new ItemStack(Items.BOW, 1));
        chest.setItem(15, new ItemStack(random.nextBoolean() ? Items.IRON_AXE : Items.IRON_SWORD, 1));
        chest.setItem(4, new ItemStack(Items.ARROW, 16 + random.nextInt(17)));
        chest.setItem(21, new ItemStack(Items.IRON_INGOT, 3 + random.nextInt(4)));
        if (random.nextBoolean()) {
            chest.setItem(23, new ItemStack(Items.SHIELD, 1));
        }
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
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "mountain_beacon_bastion");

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

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> templateOpt = manager.get(MOUNTAIN_BEACON_BASTION_TEMPLATE);
        if (templateOpt.isEmpty() || templateOpt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Required mountain beacon bastion template '{}' not found!", MOUNTAIN_BEACON_BASTION_TEMPLATE);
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

        // Capture pre-existing non-air blocks across template volume for clean rollback
        if (snapshot != null) {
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

        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false);

        boolean placed = template.placeInWorld(level, origin, origin, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place mountain beacon bastion template at {}", origin);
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
                            buildTowerFoundationColumn(level, immutable.getX(), immutable.getZ(), by - 1, cobble, stone, allPlaced, snapshot);
                        }
                        if (state.is(Blocks.REDSTONE_BLOCK)) {
                            corePositions.add(immutable);
                        }
                    }
                }
            }
        }

        corePositions.sort(java.util.Comparator.comparingInt(BlockPos::getY));
        BlockPos mechanismCenter = corePositions.isEmpty() ? fallbackMechanismCenter : corePositions.get(0);

        // Dynamic terrain-conforming perimeter fencing around the bastion footprint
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

        Set<Long> visited = new java.util.HashSet<>();
        int steps = 72;
        int postCounter = 0;

        for (int i = 0; i < steps; i++) {
            double theta = (2.0D * Math.PI * i) / steps;
            int dx = (int) Math.round(Math.cos(theta) * radiusX);
            int dz = (int) Math.round(Math.sin(theta) * radiusZ);

            // Keep inside template box clear and leave South gatehouse approach (rel x in [1..5]) open
            if (Math.abs(dx) <= halfX && Math.abs(dz) <= halfZ) continue;
            if (dz > halfZ - 1 && dx >= 1 && dx <= 5) continue;

            long key = (((long) (bx + dx)) << 32) ^ ((bz + dz) & 0xFFFFFFFFL);
            if (!visited.add(key)) continue;

            int worldX = bx + dx;
            int worldZ = bz + dz;
            int surfY = com.warfront.spawn.EnemyEncounterSpawner.findDryLandSurfaceY(level, worldX, worldZ);
            if (surfY == Integer.MIN_VALUE) {
                surfY = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, worldX, worldZ);
            }
            if (surfY < anchor.getY() - 10 || surfY > anchor.getY() + 12) continue;

            // Ground collar support beneath uneven slope step
            for (int depth = 1; depth <= 2; depth++) {
                BlockPos below = new BlockPos(worldX, surfY - depth, worldZ);
                BlockState bState = level.getBlockState(below);
                if (bState.isAir() || !bState.blocksMotion()) {
                    placeBastionBlock(level, snapshot, below, cobble, allPlaced);
                }
            }

            BlockPos postPos = new BlockPos(worldX, surfY, worldZ);
            placeBastionBlock(level, snapshot, postPos, stoneWall, allPlaced);
            if (postCounter % 6 == 0) {
                placeBastionBlock(level, snapshot, postPos.above(), lantern, allPlaced);
            }
            postCounter++;
        }
    }

    private static void placeBastionBlock(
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

    private static final ResourceLocation MOUNTAIN_RIDGE_BATTERY_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "mountain_ridge_battery");

    /**
     * Places the native NBT Mountain Ridge Battery template (15x6x15) at origin.y = anchorY - 2,
     * adds stepped downward foundations under non-air Y=0 base blocks, clears 8-block vertical firing
     * lanes above each mortar, and returns calibrated spawn spots for the 6-mob garrison.
     */
    public static MountainRidgeBatteryResult buildMountainRidgeBatteryDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> mortarPositions = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        // Calibrated spawns for the 15x6x15 exported NBT placed at origin = (bx - 7, by - 2, bz - 7)
        List<BlockPos> cannoneerSpawns = List.of(
                new BlockPos(bx, by, bz - 5),
                new BlockPos(bx, by, bz + 5)
        );
        List<BlockPos> rapidbowSpawns = List.of(
                new BlockPos(bx - 5, by + 1, bz),
                new BlockPos(bx + 5, by + 1, bz)
        );
        List<BlockPos> ironcladSpawns = List.of(
                new BlockPos(bx - 1, by, bz + 7),
                new BlockPos(bx + 1, by, bz + 7)
        );

        StructureTemplateManager manager = level.getStructureManager();
        Optional<StructureTemplate> templateOpt = manager.get(MOUNTAIN_RIDGE_BATTERY_TEMPLATE);
        if (templateOpt.isEmpty() || templateOpt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Required mountain ridge battery template '{}' not found!", MOUNTAIN_RIDGE_BATTERY_TEMPLATE);
            return new MountainRidgeBatteryResult(
                    new ArrayList<>(allPlaced),
                    mortarPositions,
                    cannoneerSpawns,
                    rapidbowSpawns,
                    ironcladSpawns
            );
        }

        StructureTemplate template = templateOpt.get();
        Vec3i size = template.getSize();
        int sizeX = size.getX();
        int sizeY = size.getY();
        int sizeZ = size.getZ();

        int halfX = sizeX / 2;
        int halfZ = sizeZ / 2;
        int baseOriginY = by - 2;
        BlockPos origin = new BlockPos(bx - halfX, baseOriginY, bz - halfZ);

        // Record pre-existing non-air block states across template volume for clean rollback
        if (snapshot != null) {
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

        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(true);

        boolean placed = template.placeInWorld(level, origin, origin, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!placed) {
            Warfront.LOGGER.error("[Warfront] Failed to place mountain ridge battery template at {}", origin);
            return new MountainRidgeBatteryResult(
                    new ArrayList<>(allPlaced),
                    mortarPositions,
                    cannoneerSpawns,
                    rapidbowSpawns,
                    ironcladSpawns
            );
        }

        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState deepslate = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (!state.isAir()) {
                        BlockPos immutable = p.immutable();
                        allPlaced.add(immutable);
                        if (snapshot != null) {
                            snapshot.recordOriginalState(immutable, air);
                        }
                        if (y == 0) {
                            buildTowerFoundationColumn(level, immutable.getX(), immutable.getZ(), baseOriginY - 1, cobble, deepslate, allPlaced, snapshot);
                        }
                        if (state.is(WarfrontBlocks.MORTAR.get())) {
                            mortarPositions.add(immutable);
                            // Clear 8-block vertical firing line above the 3x3 mortar silhouette
                            for (int dx = -1; dx <= 1; dx++) {
                                for (int dz = -1; dz <= 1; dz++) {
                                    for (int yUp = 1; yUp <= 8; yUp++) {
                                        BlockPos skyP = immutable.offset(dx, yUp, dz);
                                        if (!level.getBlockState(skyP).isAir()) {
                                            placeBastionBlock(level, snapshot, skyP, air, allPlaced);
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        return new MountainRidgeBatteryResult(
                new ArrayList<>(allPlaced),
                mortarPositions,
                cannoneerSpawns,
                rapidbowSpawns,
                ironcladSpawns
        );
    }

    // --- 2. Dense Woodlands (Forest & Taiga) ---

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
     * Builds the release-grade Mission 2.1 Logging Sawmill (FOREST_LOGGING_DEPOT) compound:
     * - Actively clears natural forest trunks/canopy across a ~31x30 forestry clearing (recording in snapshot).
     * - Grades a coarse-dirt/podzol logging work yard with stepped foundations and 8 felled spruce tree stumps.
     * - Constructs a 9x9 timber-and-cobblestone sawmill cabin (11x11 with pitched A-frame spruce roof eaves)
     *   featuring a 5-block wide open South workshop bay, king-post gable framing, hanging lanterns,
     *   overhead chain-suspended log hoist, and 3 wall log-feed chutes (West, East, North) actively feeding logs inside.
     * - Installs 6 tracked vanilla wood-processing machinery blocks (4 Stonecutter circular saws, 1 Blast Furnace
     *   steam drive unit, 1 Carpentry Crafting Table) and 2 stocked lumber reward chests.
     * - Builds 3 exterior fenced log holders / stacked timber racks around the work yard.
     */
    public static ForestLoggingDepotResult buildForestLoggingDepotDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> woodProcessingPositions = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY() - 1; // Floor sits flush with bare natural ground (anchor Y = groundTopY + 1)
        int bz = anchor.getZ();

        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState sprucePlanks = Blocks.SPRUCE_PLANKS.defaultBlockState();
        BlockState spruceLogY = Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
        BlockState spruceLogX = Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        BlockState spruceLogZ = Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Z);
        BlockState strippedSpruceY = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
        BlockState strippedSpruceX = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        BlockState spruceFence = Blocks.SPRUCE_FENCE.defaultBlockState();
        BlockState cobbleWall = Blocks.COBBLESTONE_WALL.defaultBlockState();
        BlockState polishedAndesite = Blocks.POLISHED_ANDESITE.defaultBlockState();
        BlockState smoothStone = Blocks.SMOOTH_STONE.defaultBlockState();
        BlockState coarseDirt = Blocks.COARSE_DIRT.defaultBlockState();
        BlockState podzol = Blocks.PODZOL.defaultBlockState();
        BlockState grassBlock = Blocks.GRASS_BLOCK.defaultBlockState();

        // 1. Active Surrounding Forestry Clearing (Clears tall trees/canopy/mushrooms across x in [-15..15], z in [-14..15], y in [-5..30])
        for (int x = -15; x <= 15; x++) {
            for (int z = -14; z <= 15; z++) {
                boolean insideCorePad = (x >= -11 && x <= 11 && z >= -7 && z <= 11);
                for (int y = -5; y <= 30; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    BlockState existing = level.getBlockState(p);
                    if (existing.isAir()) continue;

                    boolean isTreeOrBrush = MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing);
                    if (isTreeOrBrush || (insideCorePad && y >= 1 && y <= 11)) {
                        placeBastionBlock(level, snapshot, p, air, allPlaced);
                    }
                }
            }
        }

        // 2. Work Yard Grading & Stepped Foundations for Cabin + 3 Log Holder Pads + Forecourt
        for (int x = -10; x <= 10; x++) {
            for (int z = -6; z <= 10; z++) {
                boolean isCabinFootprint = (x >= -5 && x <= 5 && z >= -6 && z <= 4);
                boolean isWestHolder1 = (x >= -10 && x <= -6 && z >= 1 && z <= 5);
                boolean isWestHolder2 = (x >= -10 && x <= -6 && z >= -4 && z <= 0);
                boolean isEastHolder3 = (x >= 6 && x <= 10 && z >= -1 && z <= 3);
                boolean isForecourt = (x >= -8 && x <= 8 && z >= 3 && z <= 10);

                if (!isCabinFootprint && !isWestHolder1 && !isWestHolder2 && !isEastHolder3 && !isForecourt) {
                    continue;
                }

                int hash = Math.abs((x * 734287) ^ (z * 912931));
                BlockState yardSurface;
                if (x >= -3 && x <= 3 && z >= -4 && z <= 2) {
                    yardSurface = sprucePlanks; // Cabin interior floor flush at Y=0
                } else if (z == 3 && x >= -2 && x <= 2) {
                    yardSurface = strippedSpruceX; // Front workshop bay threshold sleepers at Y=0
                } else if (x >= -4 && x <= 4 && z >= -5 && z <= 3) {
                    yardSurface = cobble; // Under cabin perimeter walls
                } else if (hash % 5 == 0) {
                    yardSurface = podzol;
                } else if (hash % 4 == 0 && (Math.abs(x) >= 7 || z >= 8)) {
                    yardSurface = grassBlock;
                } else {
                    yardSurface = coarseDirt;
                }

                BlockPos floorPos = new BlockPos(bx + x, by, bz + z);
                placeBastionBlock(level, snapshot, floorPos, yardSurface, allPlaced);
                buildTowerFoundationColumn(level, bx + x, bz + z, by - 1, cobble, stoneBricks, allPlaced, snapshot);
            }
        }

        // 3. Main Sawmill Cabin Walls (x in [-4..4], z in [-5..3], Y = 1..4)
        for (int x = -4; x <= 4; x++) {
            for (int z = -5; z <= 3; z++) {
                boolean isWestWall = (x == -4);
                boolean isEastWall = (x == 4);
                boolean isNorthWall = (z == -5);
                boolean isSouthWall = (z == 3);
                if (!isWestWall && !isEastWall && !isNorthWall && !isSouthWall) {
                    continue;
                }

                // 5-block wide open front workshop bay on the South facade (z = 3, x in [-2..2], Y = 1..3)
                if (isSouthWall && x >= -2 && x <= 2) {
                    placeBastionBlock(level, snapshot, new BlockPos(bx + x, by + 4, bz + z), spruceLogX, allPlaced);
                    continue;
                }

                boolean isCorner = (isWestWall || isEastWall) && (isNorthWall || isSouthWall);
                boolean isNorthPost = isNorthWall && (x == -2 || x == 2);

                // Y = 1: Cobblestone base course around perimeter walls
                placeBastionBlock(level, snapshot, new BlockPos(bx + x, by + 1, bz + z), cobble, allPlaced);

                // Y = 2..3: Wall infill, vertical corner posts, shuttered windows, and log-feed chutes
                for (int y = 2; y <= 3; y++) {
                    BlockPos wallPos = new BlockPos(bx + x, by + y, bz + z);
                    if (isCorner || isNorthPost) {
                        placeBastionBlock(level, snapshot, wallPos, spruceLogY, allPlaced);
                    } else if ((isWestWall || isEastWall) && (z == 1 || z == -1 || z == -3)) {
                        // Side wall openings & log-feed chutes at z = 1, -1, -3
                        if (z == -1 && y == 2) {
                            // Active horizontal log passing straight through the West & East chute openings!
                            placeBastionBlock(level, snapshot, wallPos, spruceLogX, allPlaced);
                        } else if (z == -1 && y == 3) {
                            Direction outward = isWestWall ? Direction.WEST : Direction.EAST;
                            BlockState topFlap = Blocks.SPRUCE_TRAPDOOR.defaultBlockState()
                                    .setValue(TrapDoorBlock.FACING, outward)
                                    .setValue(TrapDoorBlock.HALF, Half.TOP)
                                    .setValue(TrapDoorBlock.OPEN, false);
                            placeBastionBlock(level, snapshot, wallPos, topFlap, allPlaced);
                        } else {
                            // Shuttered sawmill ventilation/window slots at z = 1 and z = -3
                            Direction outward = isWestWall ? Direction.WEST : Direction.EAST;
                            BlockState shutter = Blocks.SPRUCE_TRAPDOOR.defaultBlockState()
                                    .setValue(TrapDoorBlock.FACING, outward)
                                    .setValue(TrapDoorBlock.HALF, y == 3 ? Half.TOP : Half.BOTTOM)
                                    .setValue(TrapDoorBlock.OPEN, true);
                            placeBastionBlock(level, snapshot, wallPos, shutter, allPlaced);
                        }
                    } else if (isNorthWall && (x == -1 || x == 0)) {
                        // North rear 2-block wide timber intake chute
                        if (x == -1 && y == 2) {
                            placeBastionBlock(level, snapshot, wallPos, spruceLogZ, allPlaced);
                        } else if (y == 3) {
                            BlockState flap = Blocks.SPRUCE_TRAPDOOR.defaultBlockState()
                                    .setValue(TrapDoorBlock.FACING, Direction.NORTH)
                                    .setValue(TrapDoorBlock.HALF, Half.TOP)
                                    .setValue(TrapDoorBlock.OPEN, false);
                            placeBastionBlock(level, snapshot, wallPos, flap, allPlaced);
                        }
                    } else {
                        placeBastionBlock(level, snapshot, wallPos, sprucePlanks, allPlaced);
                    }
                }

                // Y = 4: Upper wall plate / header beams
                BlockPos topWallPos = new BlockPos(bx + x, by + 4, bz + z);
                if (isCorner) {
                    placeBastionBlock(level, snapshot, topWallPos, spruceLogY, allPlaced);
                } else if (isSouthWall || isNorthWall) {
                    placeBastionBlock(level, snapshot, topWallPos, spruceLogX, allPlaced);
                } else {
                    placeBastionBlock(level, snapshot, topWallPos, spruceLogZ, allPlaced);
                }
            }
        }

        // Exterior Log-Feed Rollers & Incoming Timber Logs at West (x = -5), East (x = 5), and North (z = -6) Chutes
        // West Chute exterior roller cradle + incoming log
        placeBastionBlock(level, snapshot, new BlockPos(bx - 5, by + 1, bz - 1), cobbleWall, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx - 5, by + 2, bz - 1), spruceLogX, allPlaced);
        // East Chute exterior roller cradle + incoming log
        placeBastionBlock(level, snapshot, new BlockPos(bx + 5, by + 1, bz - 1), cobbleWall, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx + 5, by + 2, bz - 1), spruceLogX, allPlaced);
        // North Chute exterior roller cradle + incoming log
        placeBastionBlock(level, snapshot, new BlockPos(bx - 1, by + 1, bz - 6), cobbleWall, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx - 1, by + 2, bz - 6), spruceLogZ, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx, by + 1, bz - 6), cobbleWall, allPlaced);

        // 4. Pitched A-Frame Gable Roof with 1-Block Eaves Overhang (x in [-5..5], z in [-6..4], Y = 4..9)
        BlockState stairWest = Blocks.SPRUCE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.EAST)
                .setValue(StairBlock.HALF, Half.BOTTOM);
        BlockState stairEast = Blocks.SPRUCE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.WEST)
                .setValue(StairBlock.HALF, Half.BOTTOM);
        BlockState soffitWest = Blocks.SPRUCE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.WEST)
                .setValue(StairBlock.HALF, Half.TOP);
        BlockState soffitEast = Blocks.SPRUCE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.EAST)
                .setValue(StairBlock.HALF, Half.TOP);
        BlockState ridgeSlab = Blocks.SPRUCE_SLAB.defaultBlockState()
                .setValue(SlabBlock.TYPE, SlabType.BOTTOM);

        for (int z = -6; z <= 4; z++) {
            boolean isGableWall = (z == -5 || z == 3);
            boolean isGableEaves = (z == -6 || z == 4);

            // Sloped roof planes from x = -5 (Y=4) up to x = -1 (Y=8) and x = +5 (Y=4) up to x = +1 (Y=8)
            for (int step = 0; step <= 4; step++) {
                int xLeft = -5 + step;
                int xRight = 5 - step;
                int roofY = 4 + step;

                placeBastionBlock(level, snapshot, new BlockPos(bx + xLeft, by + roofY, bz + z), stairWest, allPlaced);
                placeBastionBlock(level, snapshot, new BlockPos(bx + xRight, by + roofY, bz + z), stairEast, allPlaced);

                if (step < 4) {
                    if (isGableEaves || isGableWall) {
                        placeBastionBlock(level, snapshot, new BlockPos(bx + xLeft + 1, by + roofY, bz + z), soffitWest, allPlaced);
                        placeBastionBlock(level, snapshot, new BlockPos(bx + xRight - 1, by + roofY, bz + z), soffitEast, allPlaced);
                    }
                }
            }

            // Ridge beam at x = 0 (Y = 8) and top ridge slab (Y = 9)
            placeBastionBlock(level, snapshot, new BlockPos(bx, by + 8, bz + z), sprucePlanks, allPlaced);
            placeBastionBlock(level, snapshot, new BlockPos(bx, by + 9, bz + z), ridgeSlab, allPlaced);

            // Triangular Gable Wall infill at z = 3 (South Front) and z = -5 (North Back)
            if (isGableWall) {
                for (int y = 5; y <= 7; y++) {
                    int maxSpan = 7 - y; // y=5 -> [-2..2], y=6 -> [-1..1], y=7 -> [0..0]
                    for (int gx = -maxSpan; gx <= maxSpan; gx++) {
                        BlockState gableBlock = (gx == 0) ? strippedSpruceY : sprucePlanks;
                        placeBastionBlock(level, snapshot, new BlockPos(bx + gx, by + y, bz + z), gableBlock, allPlaced);
                    }
                }
            }
        }

        // Interior collar-tie rafter beam & hanging lanterns
        for (int x = -3; x <= 3; x++) {
            placeBastionBlock(level, snapshot, new BlockPos(bx + x, by + 5, bz - 1), spruceLogX, allPlaced);
        }
        BlockState hangingLantern = Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true);
        placeBastionBlock(level, snapshot, new BlockPos(bx, by + 3, bz + 3), hangingLantern, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx, by + 4, bz - 1), hangingLantern, allPlaced);

        // Overhead suspended log hoist in upper-right interior (x = 2, z in [0..1], Y = 3..4)
        BlockState verticalChain = Blocks.CHAIN.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
        placeBastionBlock(level, snapshot, new BlockPos(bx + 2, by + 4, bz), verticalChain, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx + 2, by + 4, bz + 1), verticalChain, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx + 2, by + 3, bz), spruceLogZ, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx + 2, by + 3, bz + 1), spruceLogZ, allPlaced);

        // 5. Interior Wood-Processing Saw-Benches, Chute Feed Tables & 6 Tracked Objective Machinery Blocks
        BlockState sawEast = Blocks.STONECUTTER.defaultBlockState().setValue(net.minecraft.world.level.block.StonecutterBlock.FACING, Direction.EAST);
        BlockState sawSouth = Blocks.STONECUTTER.defaultBlockState().setValue(net.minecraft.world.level.block.StonecutterBlock.FACING, Direction.SOUTH);
        BlockState sawWest = Blocks.STONECUTTER.defaultBlockState().setValue(net.minecraft.world.level.block.StonecutterBlock.FACING, Direction.WEST);
        BlockState blastSouth = Blocks.BLAST_FURNACE.defaultBlockState().setValue(net.minecraft.world.level.block.BlastFurnaceBlock.FACING, Direction.SOUTH);
        BlockState smokerWest = Blocks.SMOKER.defaultBlockState().setValue(net.minecraft.world.level.block.SmokerBlock.FACING, Direction.WEST);

        // West Front Saw-Bench & Steam Drive Assembly (matches front-left opening in concept art)
        placeBastionBlock(level, snapshot, new BlockPos(bx - 3, by + 1, bz + 2), polishedAndesite, allPlaced);
        BlockPos saw1 = new BlockPos(bx - 3, by + 1, bz + 1).immutable();
        placeBastionBlock(level, snapshot, saw1, sawEast, allPlaced);
        woodProcessingPositions.add(saw1);

        placeBastionBlock(level, snapshot, new BlockPos(bx - 2, by + 1, bz + 1), smoothStone, allPlaced);
        BlockPos drive2 = new BlockPos(bx - 2, by + 1, bz).immutable();
        placeBastionBlock(level, snapshot, drive2, blastSouth, allPlaced);
        woodProcessingPositions.add(drive2);

        // West Chute Feed Bench & Circular Rip-Saw
        placeBastionBlock(level, snapshot, new BlockPos(bx - 3, by + 1, bz - 1), sprucePlanks, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx - 3, by + 2, bz - 1), spruceLogX, allPlaced);
        BlockPos saw3 = new BlockPos(bx - 3, by + 1, bz - 2).immutable();
        placeBastionBlock(level, snapshot, saw3, sawSouth, allPlaced);
        woodProcessingPositions.add(saw3);
        placeBastionBlock(level, snapshot, new BlockPos(bx - 3, by + 1, bz - 4), spruceLogY, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx - 3, by + 2, bz - 4), spruceLogY, allPlaced);

        // North Chute Feed Bed & Rear Log-Splitter Saw
        placeBastionBlock(level, snapshot, new BlockPos(bx - 1, by + 1, bz - 4), polishedAndesite, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx - 1, by + 2, bz - 4), spruceLogZ, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx, by + 1, bz - 4), polishedAndesite, allPlaced);
        BlockPos saw4 = new BlockPos(bx - 1, by + 1, bz - 3).immutable();
        placeBastionBlock(level, snapshot, saw4, sawSouth, allPlaced);
        woodProcessingPositions.add(saw4);

        // East Chute Feed Bench, Cross-Cut Saw & Carpentry Finishing Table
        placeBastionBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz - 3), smokerWest, allPlaced);
        BlockPos bench5 = new BlockPos(bx + 2, by + 1, bz - 3).immutable();
        placeBastionBlock(level, snapshot, bench5, Blocks.CRAFTING_TABLE.defaultBlockState(), allPlaced);
        woodProcessingPositions.add(bench5);

        BlockPos saw6 = new BlockPos(bx + 3, by + 1, bz - 2).immutable();
        placeBastionBlock(level, snapshot, saw6, sawWest, allPlaced);
        woodProcessingPositions.add(saw6);

        placeBastionBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz - 1), sprucePlanks, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx + 3, by + 2, bz - 1), spruceLogX, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz), Blocks.FLETCHING_TABLE.defaultBlockState(), allPlaced);

        // 2 Stocked Lumber Reward Chests on the front-right interior bay (x = 2, z = 1..2)
        placeBastionBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz + 1), sprucePlanks, allPlaced);
        placeBastionBlock(level, snapshot, new BlockPos(bx + 3, by + 1, bz + 2), sprucePlanks, allPlaced);
        BlockPos chest1Pos = new BlockPos(bx + 2, by + 1, bz + 1).immutable();
        BlockPos chest2Pos = new BlockPos(bx + 2, by + 1, bz + 2).immutable();
        BlockState chest1State = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.WEST)
                .setValue(ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.LEFT);
        BlockState chest2State = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.WEST)
                .setValue(ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
        placeBastionBlock(level, snapshot, chest1Pos, chest1State, allPlaced);
        placeBastionBlock(level, snapshot, chest2Pos, chest2State, allPlaced);
        chestPositions.add(chest1Pos);
        chestPositions.add(chest2Pos);
        fillLoggingDepotChests(level, chest1Pos, chest2Pos);

        // 6. Three Exterior Fenced Log Holders / Stacked Timber Racks
        // Log Holder #1 (Front-West Rack: x in [-9..-8], z in [2..4], Y = 1..2, AXIS = Z)
        for (int x = -9; x <= -8; x++) {
            for (int z = 2; z <= 4; z++) {
                for (int y = 1; y <= 2; y++) {
                    placeBastionBlock(level, snapshot, new BlockPos(bx + x, by + y, bz + z), spruceLogZ, allPlaced);
                }
            }
        }
        for (int z : new int[]{2, 4}) {
            for (int y = 1; y <= 2; y++) {
                placeBastionBlock(level, snapshot, new BlockPos(bx - 10, by + y, bz + z), spruceFence, allPlaced);
                placeBastionBlock(level, snapshot, new BlockPos(bx - 7, by + y, bz + z), spruceFence, allPlaced);
            }
        }

        // Log Holder #2 (Rear-West Rack: x in [-9..-7], z in [-3..-2], Y = 1..2, AXIS = X)
        for (int x = -9; x <= -7; x++) {
            for (int z = -3; z <= -2; z++) {
                for (int y = 1; y <= 2; y++) {
                    placeBastionBlock(level, snapshot, new BlockPos(bx + x, by + y, bz + z), spruceLogX, allPlaced);
                }
            }
        }
        for (int x : new int[]{-9, -7}) {
            for (int y = 1; y <= 2; y++) {
                placeBastionBlock(level, snapshot, new BlockPos(bx + x, by + y, bz - 4), spruceFence, allPlaced);
                placeBastionBlock(level, snapshot, new BlockPos(bx + x, by + y, bz - 1), spruceFence, allPlaced);
            }
        }

        // Log Holder #3 (East Yard Rack: x in [7..8], z in [0..2], Y = 1..2, AXIS = Z)
        for (int x = 7; x <= 8; x++) {
            for (int z = 0; z <= 2; z++) {
                for (int y = 1; y <= 2; y++) {
                    placeBastionBlock(level, snapshot, new BlockPos(bx + x, by + y, bz + z), spruceLogZ, allPlaced);
                }
            }
        }
        for (int z : new int[]{0, 2}) {
            for (int y = 1; y <= 2; y++) {
                placeBastionBlock(level, snapshot, new BlockPos(bx + 6, by + y, bz + z), spruceFence, allPlaced);
                placeBastionBlock(level, snapshot, new BlockPos(bx + 9, by + y, bz + z), spruceFence, allPlaced);
            }
        }

        // 7. Scattered Felled Tree Stumps Across the Clearing (5 foreground stumps matching concept art + 3 outer clearing stumps)
        int[][] stumpOffsets = {
                {-1, 8}, {1, 6}, {3, 7}, {3, 10}, {5, 8},
                {-8, 8}, {9, -3}, {-7, -6}
        };
        for (int[] offset : stumpOffsets) {
            int sx = bx + offset[0];
            int sz = bz + offset[1];
            int stumpBaseY;
            if (offset[0] >= -8 && offset[0] <= 8 && offset[1] >= 3 && offset[1] <= 10) {
                stumpBaseY = by + 1;
            } else {
                int surf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, sx, sz);
                if (surf == Integer.MIN_VALUE) {
                    surf = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sx, sz);
                }
                stumpBaseY = Math.clamp(surf, by - 4, by + 5);
                BlockPos belowStump = new BlockPos(sx, stumpBaseY - 1, sz);
                if (level.getBlockState(belowStump).isAir()) {
                    placeBastionBlock(level, snapshot, belowStump, coarseDirt, allPlaced);
                }
            }
            placeBastionBlock(level, snapshot, new BlockPos(sx, stumpBaseY, sz), spruceLogY, allPlaced);
        }

        // 8. Seven Calibrated Woodworker Warrior Stations (2 interior, 2 front bay, 3 exterior log holders)
        List<BlockPos> woodworkerSpawns = List.of(
                new BlockPos(bx - 1, by + 1, bz - 1),
                new BlockPos(bx + 1, by + 1, bz - 2),
                new BlockPos(bx - 4, by + 1, bz + 4),
                new BlockPos(bx + 4, by + 1, bz + 4),
                new BlockPos(bx - 6, by + 1, bz + 3),
                new BlockPos(bx - 6, by + 1, bz - 2),
                new BlockPos(bx + 10, by + 1, bz + 1)
        );

        return new ForestLoggingDepotResult(
                anchor,
                woodProcessingPositions,
                chestPositions,
                woodworkerSpawns,
                new ArrayList<>(allPlaced)
        );
    }

    public static void fillLoggingDepotChests(ServerLevel level, BlockPos chest1Pos, BlockPos chest2Pos) {
        if (chest1Pos != null && level.hasChunkAt(chest1Pos) && level.getBlockEntity(chest1Pos) instanceof ChestBlockEntity c1) {
            c1.clearContent();
            c1.setItem(0, new ItemStack(Items.SPRUCE_LOG, 64));
            c1.setItem(1, new ItemStack(Items.SPRUCE_LOG, 64));
            c1.setItem(2, new ItemStack(Items.OAK_LOG, 64));
            c1.setItem(3, new ItemStack(Items.DARK_OAK_LOG, 32));
            c1.setItem(4, new ItemStack(Items.STRIPPED_SPRUCE_LOG, 32));
            c1.setChanged();
        }
        if (chest2Pos != null && level.hasChunkAt(chest2Pos) && level.getBlockEntity(chest2Pos) instanceof ChestBlockEntity c2) {
            c2.clearContent();
            c2.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 64));
            c2.setItem(1, new ItemStack(Items.SPRUCE_PLANKS, 64));
            c2.setItem(2, new ItemStack(Items.OAK_PLANKS, 64));
            c2.setItem(3, new ItemStack(WarfrontBlocks.CURED_SIEGE_TIMBER.get(), 4));
            c2.setItem(4, new ItemStack(Items.IRON_AXE, 1));
            c2.setChanged();
        }
    }

    public record ForestHuntingStashResult(
            BlockPos anchor,
            List<BlockPos> chestPositions,
            List<BlockPos> doorGuardSpawnPositions,
            List<BlockPos> westPatrolSpawnPositions,
            List<BlockPos> eastPatrolSpawnPositions,
            List<BlockPos> allStructureBlocks
    ) {}

    private static final ResourceLocation FOREST_HUNTING_STASH_SHACK_TEMPLATE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "forest_hunting_stash_shack");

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
        return new ForestHuntingStashResult(anchor, chests, List.of(), List.of(), List.of(), new ArrayList<>(allPlaced));
    }

    /**
     * Builds Mission 2.2 Woodland Stash (FOREST_HUNTING_STASH):
     * - Places the shared 8x7x8 (6x6 shack walls, 4x4 interior) vanilla NBT shack template 3 times
     *   independently around the camp anchor (West facing East, North facing South, East facing West),
     *   each seated independently to local bare terrain with stepped stone foundations and localized tree clearing.
     * - Stocks the 4 double chests (8 chest blocks) inside each shack by theme (Valuables, Armament, Build Materials).
     * - Connects all 3 entrances and the South trailhead with organic terrain-following dirt paths.
     */
    public static ForestHuntingStashResult buildForestHuntingStashDetailed(
            ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {

        Set<BlockPos> allPlaced = new LinkedHashSet<>();
        List<BlockPos> allChests = new ArrayList<>();

        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        int[][] shackSpecs = new int[][] {
                { bx - 10, bz, 0 }, // West Shack -> Valuables, COUNTERCLOCKWISE_90 (entrance faces East +X)
                { bx, bz - 10, 1 }, // North Shack -> Armament, NONE (entrance faces South +Z)
                { bx + 10, bz, 2 }  // East Shack -> Build Materials, CLOCKWISE_90 (entrance faces West -X)
        };
        Rotation[] shackRotations = new Rotation[] {
                Rotation.COUNTERCLOCKWISE_90,
                Rotation.NONE,
                Rotation.CLOCKWISE_90
        };

        for (int i = 0; i < shackSpecs.length; i++) {
            int cx = shackSpecs[i][0];
            int cz = shackSpecs[i][1];
            int themeIdx = shackSpecs[i][2];

            int localSurfaceY = resolveLocalMedianSurfaceY(level, cx, cz, by, 3, 3);
            placeHuntingStashShackInstance(
                    level, cx, localSurfaceY, cz,
                    shackRotations[i], themeIdx, snapshot, allPlaced, allChests, false
            );
        }

        // Organic terrain-following dirt paths connecting the 3 entrances -> junction (bx, bz + 1) -> trailhead (bx, bz + 8)
        int[][][] pathSegments = new int[][][] {
                { { bx - 6, bz }, { bx, bz + 1 } },
                { { bx, bz - 6 }, { bx, bz + 1 } },
                { { bx + 6, bz }, { bx, bz + 1 } },
                { { bx, bz + 1 }, { bx, bz + 8 } }
        };
        for (int[][] seg : pathSegments) {
            carveHuntingStashConnectingPath(level, seg[0][0], seg[0][1], seg[1][0], seg[1][1],
                    shackSpecs, by, snapshot, allPlaced);
        }

        // Door Guards: 2 Warriors flanking each shack entrance (6 total)
        List<BlockPos> doorGuardSpawns = new ArrayList<>();
        int[][] rawDoorGuards = new int[][] {
                { bx - 6, bz - 2 }, { bx - 6, bz + 1 },
                { bx - 2, bz - 6 }, { bx + 1, bz - 6 },
                { bx + 5, bz - 2 }, { bx + 5, bz + 1 }
        };
        for (int[] spot : rawDoorGuards) {
            doorGuardSpawns.add(snapSpawnToBareTerrain(level, spot[0], spot[1], by));
        }

        // Opposing Perimeter Patrol Group 1 (West Edge): 3 Marksmen
        List<BlockPos> westPatrolSpawns = new ArrayList<>();
        int[][] rawWestPatrol = new int[][] {
                { bx - 15, bz + 1 }, { bx - 16, bz + 3 }, { bx - 14, bz + 4 }
        };
        for (int[] spot : rawWestPatrol) {
            westPatrolSpawns.add(snapSpawnToBareTerrain(level, spot[0], spot[1], by));
        }

        // Opposing Perimeter Patrol Group 2 (East Edge): 3 Marksmen
        List<BlockPos> eastPatrolSpawns = new ArrayList<>();
        int[][] rawEastPatrol = new int[][] {
                { bx + 15, bz + 1 }, { bx + 16, bz + 3 }, { bx + 14, bz + 4 }
        };
        for (int[] spot : rawEastPatrol) {
            eastPatrolSpawns.add(snapSpawnToBareTerrain(level, spot[0], spot[1], by));
        }

        return new ForestHuntingStashResult(
                anchor,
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

        // Localized tree/canopy/foliage pocket clear around this shack (leaves nearby forest trees intact)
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
                            placeBastionBlock(level, snapshot, p, air, allPlaced);
                        }
                    }
                }
            }
        }

        Optional<StructureTemplate> opt = level.getStructureManager().get(FOREST_HUNTING_STASH_SHACK_TEMPLATE);
        if (opt.isEmpty() || opt.get().getSize().getX() <= 0) {
            Warfront.LOGGER.error("[Warfront] Missing woodland hunting stash shack template '{}'", FOREST_HUNTING_STASH_SHACK_TEMPLATE);
            return;
        }
        StructureTemplate template = opt.get();
        Vec3i size = template.getSize(); // 8x7x8
        int minX = centerX - 4;
        int baseY = surfaceY - 1;
        int minZ = centerZ - 4;
        BlockPos boxMin = new BlockPos(minX, baseY, minZ);

        // Pre-record overwritten natural terrain before template placement
        for (int dx = 0; dx < size.getX(); dx++) {
            for (int dy = 0; dy < size.getY(); dy++) {
                for (int dz = 0; dz < size.getZ(); dz++) {
                    BlockPos p = boxMin.offset(dx, dy, dz);
                    BlockState existing = level.getBlockState(p);
                    if (!existing.isAir()) {
                        BlockPos imm = p.immutable();
                        if (snapshot != null) {
                            snapshot.recordOriginalState(imm, existing);
                        }
                    }
                }
            }
        }

        BlockPos rotatedOrigin = switch (rotation) {
            case NONE -> boxMin;
            case CLOCKWISE_90 -> boxMin.offset(size.getZ() - 1, 0, 0);
            case CLOCKWISE_180 -> boxMin.offset(size.getX() - 1, 0, size.getZ() - 1);
            case COUNTERCLOCKWISE_90 -> boxMin.offset(0, 0, size.getX() - 1);
        };
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(rotation)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(true);

        boolean ok = template.placeInWorld(level, rotatedOrigin, BlockPos.ZERO, settings, level.getRandom(), Block.UPDATE_ALL);
        if (!ok) {
            Warfront.LOGGER.error("[Warfront] Failed to place woodland stash shack template at {}", boxMin);
            return;
        }

        List<BlockPos> localChests = new ArrayList<>();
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
                            buildTowerFoundationColumn(level, imm.getX(), imm.getZ(), baseY - 1, cobble, stoneBricks, allPlaced, snapshot);
                        }
                        if (placedState.is(Blocks.CHEST)) {
                            localChests.add(imm);
                            chestsOut.add(imm);
                        }
                    }
                }
            }
        }
        fillHuntingStashShackChests(level, localChests, themeIndex);
    }

    private static int resolveLocalMedianSurfaceY(ServerLevel level, int cx, int cz, int anchorY, int rx, int rz) {
        int[] ys = new int[9];
        int count = 0;
        for (int dx : new int[]{-rx, 0, rx}) {
            for (int dz : new int[]{-rz, 0, rz}) {
                int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, cx + dx, cz + dz);
                if (y != Integer.MIN_VALUE) {
                    ys[count++] = y;
                }
            }
        }
        if (count == 0) {
            return anchorY;
        }
        java.util.Arrays.sort(ys, 0, count);
        int median = ys[count / 2];
        return Math.clamp(median, anchorY - 3, anchorY + 3);
    }

    private static BlockPos snapSpawnToBareTerrain(ServerLevel level, int x, int z, int fallbackY) {
        int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, x, z);
        int clampedY = (y == Integer.MIN_VALUE) ? fallbackY : Math.clamp(y, fallbackY - 4, fallbackY + 4);
        return new BlockPos(x, clampedY, z).immutable();
    }

    private static void carveHuntingStashConnectingPath(
            ServerLevel level,
            int x0, int z0, int x1, int z1,
            int[][] shackSpecs,
            int anchorY,
            MissionSiteSnapshot snapshot,
            Set<BlockPos> allPlaced
    ) {
        int steps = Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0)) * 2 + 2;
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState dirtPath = Blocks.DIRT_PATH.defaultBlockState();
        BlockState coarseDirt = Blocks.COARSE_DIRT.defaultBlockState();
        BlockState mossyCobble = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        Set<Long> visitedCols = new java.util.HashSet<>();

        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int cx = (int) Math.round(x0 + (x1 - x0) * t);
            int cz = (int) Math.round(z0 + (z1 - z0) * t);

            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (Math.abs(ox) + Math.abs(oz) > 1) continue; // Organic rounded ~2.5-block path width
                    int px = cx + ox;
                    int pz = cz + oz;
                    long key = net.minecraft.world.level.ChunkPos.asLong(px, pz);
                    if (!visitedCols.add(key)) continue;

                    boolean insideAnyShack = false;
                    for (int[] spec : shackSpecs) {
                        int sx = spec[0];
                        int sz = spec[1];
                        if (px >= sx - 4 && px <= sx + 3 && pz >= sz - 4 && pz <= sz + 3) {
                            insideAnyShack = true;
                            break;
                        }
                    }
                    if (insideAnyShack) continue;

                    int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, px, pz);
                    if (surfY == Integer.MIN_VALUE || Math.abs(surfY - anchorY) > 6) continue;

                    // Clear obstructing foliage/trunks directly above the connecting trail
                    for (int cy = surfY; cy <= surfY + 5; cy++) {
                        BlockPos abovePos = new BlockPos(px, cy, pz);
                        BlockState st = level.getBlockState(abovePos);
                        if (!st.isAir() && MissionSiteAnchorResolver.isIgnorableSurfaceFeature(st)) {
                            placeBastionBlock(level, snapshot, abovePos, air, allPlaced);
                        }
                    }

                    BlockPos groundPos = new BlockPos(px, surfY - 1, pz);
                    BlockState ground = level.getBlockState(groundPos);
                    if ((ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.DIRT) || ground.is(Blocks.PODZOL)
                            || ground.is(Blocks.COARSE_DIRT) || ground.is(Blocks.ROOTED_DIRT) || ground.is(Blocks.MYCELIUM))
                            && level.getBlockState(groundPos.above()).isAir()) {
                        int h = Math.abs((px * 73856093) ^ (pz * 19349663));
                        BlockState pathBlock = (h % 10 == 0) ? mossyCobble : ((h % 4 == 0) ? coarseDirt : dirtPath);
                        placeBastionBlock(level, snapshot, groundPos, pathBlock, allPlaced);
                    }
                }
            }
        }
    }

    public static void fillHuntingStashShackChests(ServerLevel level, List<BlockPos> chestPositions, int themeIndex) {
        if (chestPositions == null || chestPositions.isEmpty()) return;
        for (int idx = 0; idx < chestPositions.size(); idx++) {
            BlockPos chestPos = chestPositions.get(idx);
            if (chestPos == null || !level.hasChunkAt(chestPos)
                    || !(level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest)) {
                continue;
            }
            chest.clearContent();
            if (themeIndex == 0) { // Shack 0: Valuables
                chest.setItem(0, new ItemStack(Items.EMERALD, 3 + (idx % 4)));
                chest.setItem(1, new ItemStack(Items.GOLD_INGOT, 2 + (idx % 3)));
                chest.setItem(2, new ItemStack(Items.IRON_INGOT, 4 + (idx % 4)));
                chest.setItem(3, new ItemStack(idx % 2 == 0 ? Items.LAPIS_LAZULI : Items.REDSTONE, 6));
                if (idx % 3 == 0) {
                    chest.setItem(4, new ItemStack(Items.EXPERIENCE_BOTTLE, 3));
                }
                if (idx == 0) {
                    chest.setItem(5, new ItemStack(Items.DIAMOND, 1));
                } else if (idx == 4) {
                    chest.setItem(5, new ItemStack(Items.GOLDEN_APPLE, 1));
                }
            } else if (themeIndex == 1) { // Shack 1: Armament
                chest.setItem(0, new ItemStack(Items.ARROW, 12 + (idx % 3) * 4));
                if (idx % 4 == 0) chest.setItem(1, new ItemStack(Items.CROSSBOW, 1));
                else if (idx % 4 == 1) chest.setItem(1, new ItemStack(Items.BOW, 1));
                else if (idx % 4 == 2) chest.setItem(1, new ItemStack(Items.IRON_SWORD, 1));
                else chest.setItem(1, new ItemStack(Items.IRON_AXE, 1));
                if (idx == 2 || idx == 6) chest.setItem(2, new ItemStack(Items.SHIELD, 1));
                if (idx % 2 == 1) chest.setItem(3, new ItemStack(Items.SPECTRAL_ARROW, 6));
                if (idx == 0 || idx == 4) chest.setItem(4, new ItemStack(WarfrontBlocks.GIANT_BOLT_BUNDLE.get(), 1));
            } else { // Shack 2: Simple Build Materials
                chest.setItem(0, new ItemStack(idx % 2 == 0 ? Items.SPRUCE_LOG : Items.OAK_LOG, 16 + (idx % 3) * 8));
                chest.setItem(1, new ItemStack(Items.SPRUCE_PLANKS, 24));
                chest.setItem(2, new ItemStack(idx % 2 == 0 ? Items.COBBLESTONE : Items.STONE_BRICKS, 24));
                chest.setItem(3, new ItemStack(Items.SPRUCE_FENCE, 8));
                chest.setItem(4, new ItemStack(Items.TORCH, 8));
                if (idx == 0 || idx == 4) chest.setItem(5, new ItemStack(WarfrontBlocks.CURED_SIEGE_TIMBER.get(), 2));
            }
            chest.setChanged();
        }
    }

    public static GenericStructureResult buildForestCanopyBlinds(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState log = Blocks.DARK_OAK_LOG.defaultBlockState();
        BlockState planks = Blocks.DARK_OAK_PLANKS.defaultBlockState();
        BlockState fence = Blocks.DARK_OAK_FENCE.defaultBlockState();
        BlockState core = WarfrontBlocks.MISSION_TARGET_CORE.get().defaultBlockState();

        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, planks, placed, snapshot);
                for (int y = 0; y <= 7; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, planks, 3);
                placed.add(fl);
                if (Math.abs(x) == 5 || Math.abs(z) == 5) {
                    BlockPos p = new BlockPos(bx + x, by + 1, bz + z);
                    snapshot.setBlock(level, p, fence, 3);
                    placed.add(p);
                }
            }
        }

        // Twin watch towers at opposite corners (Y+4)
        int[][] towerOffsets = {{-3, -3}, {3, 3}};
        for (int[] off : towerOffsets) {
            int tx = bx + off[0];
            int tz = bz + off[1];
            for (int y = 1; y <= 4; y++) {
                BlockPos pillar = new BlockPos(tx, by + y, tz);
                snapshot.setBlock(level, pillar, log, 3);
                placed.add(pillar);
            }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos plat = new BlockPos(tx + dx, by + 4, tz + dz);
                    snapshot.setBlock(level, plat, planks, 3);
                    placed.add(plat);
                }
            }
        }

        BlockPos cPos = new BlockPos(bx, by + 1, bz);
        snapshot.setBlock(level, cPos, core, 3);
        placed.add(cPos);
        targets.add(cPos);

        return new GenericStructureResult(placed, targets);
    }

    // --- 3. Wetlands & Murk (Swamp & Jungle) ---

    public static GenericStructureResult buildSwampStrandedBarge(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState log = Blocks.OAK_LOG.defaultBlockState();
        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState ammo = WarfrontBlocks.AMMUNITION_CRATE_TARGET.get().defaultBlockState();

        for (int x = -5; x <= 5; x++) {
            for (int z = -2; z <= 2; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, log, placed, snapshot);
                for (int y = 0; y <= 3; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, (Math.abs(z) == 2 || Math.abs(x) == 5) ? log : planks, 3);
                placed.add(fl);
            }
        }

        BlockPos t1 = new BlockPos(bx - 3, by + 1, bz);
        BlockPos t2 = new BlockPos(bx, by + 1, bz);
        BlockPos t3 = new BlockPos(bx + 3, by + 1, bz);
        snapshot.setBlock(level, t1, ammo, 3);
        snapshot.setBlock(level, t2, ammo, 3);
        snapshot.setBlock(level, t3, ammo, 3);
        placed.add(t1); placed.add(t2); placed.add(t3);
        targets.add(t1); targets.add(t2); targets.add(t3);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildSwampFuelStill(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState ammo = WarfrontBlocks.AMMUNITION_CRATE_TARGET.get().defaultBlockState();

        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, planks, placed, snapshot);
                for (int y = 0; y <= 3; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, planks, 3);
                placed.add(fl);
            }
        }

        BlockPos a1 = new BlockPos(bx - 1, by + 1, bz);
        BlockPos a2 = new BlockPos(bx + 1, by + 1, bz);
        snapshot.setBlock(level, a1, ammo, 3);
        snapshot.setBlock(level, a2, ammo, 3);
        placed.add(a1); placed.add(a2);
        targets.add(a1); targets.add(a2);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildSwampStiltRedoubt(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState log = Blocks.DARK_OAK_LOG.defaultBlockState();
        BlockState planks = Blocks.DARK_OAK_PLANKS.defaultBlockState();
        BlockState fence = Blocks.DARK_OAK_FENCE.defaultBlockState();
        BlockState core = WarfrontBlocks.MISSION_TARGET_CORE.get().defaultBlockState();

        int stiltY = by + 3;
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                boolean isStiltLeg = (Math.abs(x) == 4 || x == 0) && (Math.abs(z) == 4 || z == 0);
                if (isStiltLeg) {
                    buildFoundationColumn(level, bx + x, bz + z, stiltY - 1, log, placed, snapshot);
                    for (int y = 0; y < 3; y++) {
                        BlockPos leg = new BlockPos(bx + x, by + y, bz + z);
                        snapshot.setBlock(level, leg, log, 3);
                        placed.add(leg);
                    }
                }
                for (int y = 3; y <= 7; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos deck = new BlockPos(bx + x, stiltY, bz + z);
                snapshot.setBlock(level, deck, planks, 3);
                placed.add(deck);

                if (Math.abs(x) == 4 || Math.abs(z) == 4) {
                    if (!(z == -4 && Math.abs(x) <= 1)) {
                        BlockPos f = new BlockPos(bx + x, stiltY + 1, bz + z);
                        snapshot.setBlock(level, f, fence, 3);
                        placed.add(f);
                    }
                }
            }
        }

        BlockPos cPos = new BlockPos(bx, stiltY + 1, bz);
        snapshot.setBlock(level, cPos, core, 3);
        placed.add(cPos);
        targets.add(cPos);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildSwampIroncladHold(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState mud = Blocks.MUD_BRICKS.defaultBlockState();
        BlockState ammo = WarfrontBlocks.AMMUNITION_CRATE_TARGET.get().defaultBlockState();

        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, mud, placed, snapshot);
                for (int y = 0; y <= 4; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, mud, 3);
                placed.add(fl);
                if (Math.abs(x) == 4 || Math.abs(z) == 4) {
                    BlockPos berm = new BlockPos(bx + x, by + 1, bz + z);
                    snapshot.setBlock(level, berm, mud, 3);
                    placed.add(berm);
                }
            }
        }

        BlockPos a1 = new BlockPos(bx - 2, by + 1, bz);
        BlockPos a2 = new BlockPos(bx + 2, by + 1, bz);
        snapshot.setBlock(level, a1, ammo, 3);
        snapshot.setBlock(level, a2, ammo, 3);
        placed.add(a1); placed.add(a2);
        targets.add(a1); targets.add(a2);

        return new GenericStructureResult(placed, targets);
    }

    // --- 4. Arid Wastes & Canyons (Desert & Badlands) ---

    public static GenericStructureResult buildDesertRoadCheckpoint(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState sand = Blocks.CUT_SANDSTONE.defaultBlockState();
        BlockState core = WarfrontBlocks.MISSION_TARGET_CORE.get().defaultBlockState();

        for (int x = -4; x <= 4; x++) {
            for (int z = -2; z <= 2; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, sand, placed, snapshot);
                for (int y = 0; y <= 4; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, sand, 3);
                placed.add(fl);
                if (Math.abs(x) == 4 || (Math.abs(x) >= 2 && Math.abs(z) == 2)) {
                    for (int y = 1; y <= 2; y++) {
                        BlockPos w = new BlockPos(bx + x, by + y, bz + z);
                        snapshot.setBlock(level, w, sand, 3);
                        placed.add(w);
                    }
                }
            }
        }

        BlockPos cPos = new BlockPos(bx, by + 1, bz);
        snapshot.setBlock(level, cPos, core, 3);
        placed.add(cPos);
        targets.add(cPos);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildDesertCisternDepot(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState sand = Blocks.SMOOTH_SANDSTONE.defaultBlockState();
        BlockState ammo = WarfrontBlocks.AMMUNITION_CRATE_TARGET.get().defaultBlockState();

        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, sand, placed, snapshot);
                for (int y = 0; y <= 4; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, sand, 3);
                placed.add(fl);
                if (Math.abs(x) == 4 || Math.abs(z) == 4) {
                    if (!(z == -4 && Math.abs(x) <= 1)) {
                        BlockPos w = new BlockPos(bx + x, by + 1, bz + z);
                        snapshot.setBlock(level, w, sand, 3);
                        placed.add(w);
                    }
                }
            }
        }

        BlockPos t1 = new BlockPos(bx - 2, by + 1, bz);
        BlockPos t2 = new BlockPos(bx + 2, by + 1, bz);
        BlockPos t3 = new BlockPos(bx, by + 1, bz + 2);
        snapshot.setBlock(level, t1, ammo, 3);
        snapshot.setBlock(level, t2, ammo, 3);
        snapshot.setBlock(level, t3, ammo, 3);
        placed.add(t1); placed.add(t2); placed.add(t3);
        targets.add(t1); targets.add(t2); targets.add(t3);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildBadlandsMesaBattery(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState redSand = Blocks.CUT_RED_SANDSTONE.defaultBlockState();
        BlockState ballista = WarfrontBlocks.PILLAGER_BALLISTA.get().defaultBlockState();

        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, redSand, placed, snapshot);
                for (int y = 0; y <= 4; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, redSand, 3);
                placed.add(fl);
                if (Math.abs(x) == 4 || Math.abs(z) == 4) {
                    BlockPos parapet = new BlockPos(bx + x, by + 1, bz + z);
                    snapshot.setBlock(level, parapet, redSand, 3);
                    placed.add(parapet);
                }
            }
        }

        BlockPos b1 = new BlockPos(bx - 2, by + 1, bz);
        BlockPos b2 = new BlockPos(bx + 2, by + 1, bz);
        snapshot.setBlock(level, b1, ballista, 3);
        snapshot.setBlock(level, b2, ballista, 3);
        placed.add(b1); placed.add(b2);
        targets.add(b1); targets.add(b2);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildDesertCanyonStrongpoint(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState sand = Blocks.CUT_SANDSTONE.defaultBlockState();
        BlockState desk = WarfrontBlocks.COMMANDER_WAR_DESK.get().defaultBlockState();

        for (int x = -5; x <= 5; x++) {
            for (int z = -4; z <= 4; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, sand, placed, snapshot);
                for (int y = 0; y <= 4; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, sand, 3);
                placed.add(fl);
                if (Math.abs(x) == 5 || Math.abs(z) == 4) {
                    if (!(z == -4 && Math.abs(x) <= 1)) {
                        for (int y = 1; y <= 2; y++) {
                            BlockPos w = new BlockPos(bx + x, by + y, bz + z);
                            snapshot.setBlock(level, w, sand, 3);
                            placed.add(w);
                        }
                    }
                }
            }
        }

        BlockPos dPos = new BlockPos(bx, by + 1, bz);
        snapshot.setBlock(level, dPos, desk, 3);
        placed.add(dPos);
        targets.add(dPos);

        return new GenericStructureResult(placed, targets);
    }

    // --- 5. Open Grasslands (Plains & Savanna) ---

    public static GenericStructureResult buildPlainsScoutPaddock(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState fence = Blocks.OAK_FENCE.defaultBlockState();
        BlockState ammo = WarfrontBlocks.AMMUNITION_CRATE_TARGET.get().defaultBlockState();

        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, Blocks.DIRT.defaultBlockState(), placed, snapshot);
                for (int y = 0; y <= 3; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                if (Math.abs(x) == 4 || Math.abs(z) == 4) {
                    if (!(z == -4 && x == 0)) {
                        BlockPos f = new BlockPos(bx + x, by + 1, bz + z);
                        snapshot.setBlock(level, f, fence, 3);
                        placed.add(f);
                    }
                }
            }
        }

        BlockPos a1 = new BlockPos(bx - 2, by + 1, bz);
        BlockPos a2 = new BlockPos(bx + 2, by + 1, bz);
        snapshot.setBlock(level, a1, ammo, 3);
        snapshot.setBlock(level, a2, ammo, 3);
        placed.add(a1); placed.add(a2);
        targets.add(a1); targets.add(a2);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildPlainsTrenchRedoubt(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState core = WarfrontBlocks.MISSION_TARGET_CORE.get().defaultBlockState();

        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, cobble, placed, snapshot);
                for (int y = 0; y <= 4; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, planks, 3);
                placed.add(fl);

                if (Math.abs(x) == 5 || Math.abs(z) == 5) {
                    BlockPos p = new BlockPos(bx + x, by + 1, bz + z);
                    snapshot.setBlock(level, p, cobble, 3);
                    placed.add(p);
                }
            }
        }

        BlockPos cPos = new BlockPos(bx, by + 1, bz);
        snapshot.setBlock(level, cPos, core, 3);
        placed.add(cPos);
        targets.add(cPos);

        return new GenericStructureResult(placed, targets);
    }

    // --- 6. Glacial Arctic (Tundra) ---

    public static GenericStructureResult buildTundraSupplyCache(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState planks = Blocks.SPRUCE_PLANKS.defaultBlockState();
        BlockState ammo = WarfrontBlocks.AMMUNITION_CRATE_TARGET.get().defaultBlockState();

        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, planks, placed, snapshot);
                for (int y = 0; y <= 3; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, planks, 3);
                placed.add(fl);
            }
        }

        BlockPos a1 = new BlockPos(bx - 1, by + 1, bz);
        BlockPos a2 = new BlockPos(bx + 1, by + 1, bz);
        snapshot.setBlock(level, a1, ammo, 3);
        snapshot.setBlock(level, a2, ammo, 3);
        placed.add(a1); placed.add(a2);
        targets.add(a1); targets.add(a2);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildTundraFrozenWatchpost(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState stone = Blocks.COBBLESTONE.defaultBlockState();
        BlockState log = Blocks.SPRUCE_LOG.defaultBlockState();
        BlockState core = WarfrontBlocks.MISSION_TARGET_CORE.get().defaultBlockState();

        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, stone, placed, snapshot);
                for (int y = 0; y <= 7; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, stone, 3);
                placed.add(fl);
                if (Math.abs(x) == 3 && Math.abs(z) == 3) {
                    for (int y = 1; y <= 5; y++) {
                        BlockPos pillar = new BlockPos(bx + x, by + y, bz + z);
                        snapshot.setBlock(level, pillar, log, 3);
                        placed.add(pillar);
                    }
                }
            }
        }

        BlockPos cPos = new BlockPos(bx, by + 1, bz);
        snapshot.setBlock(level, cPos, core, 3);
        placed.add(cPos);
        targets.add(cPos);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildTundraMortarPit(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState snow = Blocks.SNOW_BLOCK.defaultBlockState();
        BlockState ammo = WarfrontBlocks.AMMUNITION_CRATE_TARGET.get().defaultBlockState();
        BlockState mortar = WarfrontBlocks.MORTAR_CANNON_MOUNT.get().defaultBlockState();

        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, cobble, placed, snapshot);
                for (int y = 0; y <= 4; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, cobble, 3);
                placed.add(fl);
                if (Math.abs(x) == 4 || Math.abs(z) == 4) {
                    BlockPos p = new BlockPos(bx + x, by + 1, bz + z);
                    snapshot.setBlock(level, p, snow, 3);
                    placed.add(p);
                }
            }
        }

        BlockPos mPos = new BlockPos(bx, by + 1, bz);
        BlockPos a1 = new BlockPos(bx - 2, by + 1, bz);
        BlockPos a2 = new BlockPos(bx + 2, by + 1, bz);
        snapshot.setBlock(level, mPos, mortar, 3);
        snapshot.setBlock(level, a1, ammo, 3);
        snapshot.setBlock(level, a2, ammo, 3);
        placed.add(mPos); placed.add(a1); placed.add(a2);
        targets.add(mPos); targets.add(a1); targets.add(a2);

        return new GenericStructureResult(placed, targets);
    }

    public static GenericStructureResult buildTundraGarrisonRedoubt(ServerLevel level, BlockPos anchor, MissionSiteSnapshot snapshot) {
        List<BlockPos> placed = new ArrayList<>();
        List<BlockPos> targets = new ArrayList<>();
        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        BlockState log = Blocks.SPRUCE_LOG.defaultBlockState();
        BlockState stone = Blocks.COBBLESTONE.defaultBlockState();
        BlockState desk = WarfrontBlocks.COMMANDER_WAR_DESK.get().defaultBlockState();

        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                buildFoundationColumn(level, bx + x, bz + z, by - 1, stone, placed, snapshot);
                for (int y = 0; y <= 4; y++) {
                    snapshot.setBlock(level, new BlockPos(bx + x, by + y, bz + z), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockPos fl = new BlockPos(bx + x, by, bz + z);
                snapshot.setBlock(level, fl, stone, 3);
                placed.add(fl);
                if (Math.abs(x) == 5 || Math.abs(z) == 5) {
                    if (!(z == -5 && Math.abs(x) <= 1)) {
                        for (int y = 1; y <= 2; y++) {
                            BlockPos w = new BlockPos(bx + x, by + y, bz + z);
                            snapshot.setBlock(level, w, log, 3);
                            placed.add(w);
                        }
                    }
                }
            }
        }

        BlockPos dPos = new BlockPos(bx, by + 1, bz);
        snapshot.setBlock(level, dPos, desk, 3);
        placed.add(dPos);
        targets.add(dPos);

        return new GenericStructureResult(placed, targets);
    }
}
