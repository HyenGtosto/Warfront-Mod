package com.warfront.mission.biome;

import com.warfront.Warfront;
import com.warfront.entity.ModEntities;
import com.warfront.entity.SupplyWagonExtensionEntity;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.spawn.SubregionPatrolManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Objective handler for WETLAND_SUPPLY_CACHE (Overgrown Supply Cache - Easy).
 * Spawns 3 stationary SupplyWagonExtensionEntity caches across spread dry-land
 * pockets in Swamp & Jungle subregions, concealed in procedural mangrove roots,
 * leaves, moss carpet, and vines, while dynamically routing subregion patrol
 * squads toward whichever active cache is nearest to the player.
 */
public final class WetlandSupplyCacheMissionHandler implements MissionObjectiveHandler {

    private static final WetlandSupplyCacheMissionHandler INSTANCE = new WetlandSupplyCacheMissionHandler();
    private static final int TOTAL_CACHES = 3;
    private static final String CACHE_TAG = "warfront_supply_cache";
    public static final ResourceKey<LootTable> LOOT_WETLAND_SUPPLY_CACHE = ResourceKey.create(
            Registries.LOOT_TABLE,
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "chests/wetland_supply_cache")
    );

    private WetlandSupplyCacheMissionHandler() {
    }

    public static WetlandSupplyCacheMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void onPlayerInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) {
            return;
        }

        UUID instanceId = progress.missionInstanceId();
        boolean isFirstInit = !progress.temporaryStructuresBuilt();
        boolean needsRetryReset = progress.temporaryStructuresBuilt() && progress.phaseIndex() == 0;

        if (!isFirstInit && !needsRetryReset) {
            rehydrateSupplyCaches(level, progress);
            if (level.getGameTime() % 20L == 0L) {
                routePatrolsToNearestCache(level, regionX, regionZ, subX, subZ, progress, player, false);
            }
            return;
        }

        if (needsRetryReset) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
        List<BlockPos> anchors = resolveCachePositions(level, regionX, regionZ, subX, subZ, siteSeed);
        if (anchors.isEmpty()) {
            return;
        }

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        progress.structureBlockPositions().clear();
        progress.trackedBlockPositions().clear();
        progress.trackedEntityUuids().clear();
        progress.setMissionSiteAnchor(anchors.get(0));

        for (int i = 0; i < Math.min(TOTAL_CACHES, anchors.size()); i++) {
            BlockPos anchor = anchors.get(i);
            RandomSource cacheRng = RandomSource.create(siteSeed ^ ((long) i * 104729L));
            int facingIndex = cacheRng.nextInt(4);
            float yaw = facingIndex * 90.0F;

            SupplyWagonExtensionEntity wagon = ModEntities.SUPPLY_WAGON_EXTENSION.get().create(level);
            if (wagon != null) {
                wagon.setStationaryCache(true);
                wagon.setLootTableKey(LOOT_WETLAND_SUPPLY_CACHE);
                wagon.initRandomLoot();
                if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                        level, wagon, instanceId, regionX, regionZ, subX, subZ, progress, anchor)) {
                    configureCacheWagon(wagon);
                    wagon.setYRot(yaw);
                    wagon.setYHeadRot(yaw);
                    wagon.yBodyRot = yaw;
                }
            }

            dressOvergrownFoliage(level, anchor, facingIndex, cacheRng, snapshot, progress.structureBlockPositions());
        }

        progress.setTemporaryStructuresBuilt(true);
        int targetCount = progress.trackedEntityUuids().isEmpty()
                ? TOTAL_CACHES
                : progress.trackedEntityUuids().size();
        progress.setTargetProgress(targetCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);
        progress.setPhaseIndex(1);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);

        routePatrolsToNearestCache(level, regionX, regionZ, subX, subZ, progress, player, true);
    }

    private long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 58271827L) ^ ((long) rz * 918273618L) ^ ((long) sx * 6917L) ^ ((long) sz * 419281L);
    }

    private List<BlockPos> resolveCachePositions(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            long siteSeed
    ) {
        List<BlockPos> anchors = new ArrayList<>(MissionSiteAnchorResolver.resolveMultipleDryLandAnchors(
                level, regionX, regionZ, subX, subZ, siteSeed, TOTAL_CACHES, 5, 5, 16, 40,
                com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(com.warfront.mission.MissionType.WETLAND_SUPPLY_CACHE)
        ));

        if (anchors.size() < TOTAL_CACHES) {
            int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
            int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
            for (int lx = 8; lx <= SubRegionPos.SUBREGION_SIZE_BLOCKS - 8 && anchors.size() < TOTAL_CACHES; lx += 8) {
                for (int lz = 8; lz <= SubRegionPos.SUBREGION_SIZE_BLOCKS - 8 && anchors.size() < TOTAL_CACHES; lz += 8) {
                    int wx = subMinX + lx;
                    int wz = subMinZ + lz;
                    int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
                    if (y == Integer.MIN_VALUE) {
                        continue;
                    }
                    BlockPos candidate = new BlockPos(wx, y, wz);
                    boolean farEnough = true;
                    for (BlockPos existing : anchors) {
                        if (existing.distSqr(candidate) < 100.0D) {
                            farEnough = false;
                            break;
                        }
                    }
                    if (farEnough) {
                        anchors.add(candidate);
                    }
                }
            }
        }

        if (anchors.isEmpty()) {
            BlockPos single = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 5, 5,
                    com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(com.warfront.mission.MissionType.WETLAND_SUPPLY_CACHE)
            );
            if (single != null) {
                anchors.add(single);
            }
        }

        while (!anchors.isEmpty() && anchors.size() < TOTAL_CACHES) {
            anchors.add(anchors.get(anchors.size() - 1));
        }
        return anchors;
    }

    private void configureCacheWagon(SupplyWagonExtensionEntity wagon) {
        wagon.setStationaryCache(true);
        wagon.setLootTableKey(LOOT_WETLAND_SUPPLY_CACHE);
        wagon.addTag(CACHE_TAG);
        wagon.setPersistenceRequired();
        wagon.getPersistentData().putBoolean("preventActiveDespawn", true);
    }

    private void rehydrateSupplyCaches(ServerLevel level, ActiveSubRegionProgress progress) {
        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (entity instanceof SupplyWagonExtensionEntity wagon && wagon.isAlive()) {
                configureCacheWagon(wagon);
            }
        }
    }

    private void dressOvergrownFoliage(
            ServerLevel level,
            BlockPos anchor,
            int facingIndex,
            RandomSource rng,
            MissionSiteSnapshot snapshot,
            List<BlockPos> placedBlocks
    ) {
        Holder<Biome> biome = level.getBiome(anchor);
        BlockState leaves;
        if (biome.is(BiomeTags.IS_JUNGLE)) {
            leaves = Blocks.JUNGLE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        } else if (biome.is(Biomes.MANGROVE_SWAMP)) {
            leaves = Blocks.MANGROVE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        } else {
            leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        }
        BlockState roots = Blocks.MANGROVE_ROOTS.defaultBlockState();
        BlockState muddyRoots = Blocks.MUDDY_MANGROVE_ROOTS.defaultBlockState();
        BlockState mossCarpet = Blocks.MOSS_CARPET.defaultBlockState();

        // Keep one cardinal approach side lower/gapped so the wagon stays discoverable and reachable
        int openDx = switch (facingIndex) {
            case 0 -> 0;
            case 1 -> -1;
            case 2 -> 0;
            default -> 1;
        };
        int openDz = switch (facingIndex) {
            case 0 -> 1;
            case 1 -> 0;
            case 2 -> -1;
            default -> 0;
        };

        int bx = anchor.getX();
        int by = anchor.getY();
        int bz = anchor.getZ();

        // 1. Overgrown roots & flanking foliage hugging perimeter and shoulders
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int cheb = Math.max(Math.abs(dx), Math.abs(dz));
                if (cheb == 0) {
                    continue;
                }
                boolean isCorner = Math.abs(dx) == 2 && Math.abs(dz) == 2;
                boolean isOpenApproach = (dx * openDx + dz * openDz >= 1) && (Math.abs(dx * openDz - dz * openDx) <= 1);
                if (isOpenApproach) {
                    if (cheb == 2 && rng.nextFloat() < 0.65F) {
                        placeSoftBlock(level, new BlockPos(bx + dx, by, bz + dz), mossCarpet, snapshot, placedBlocks);
                    }
                    continue;
                }

                // Base roots & moss carpet
                if (cheb == 2 || isCorner || (Math.abs(dx) == 1 && Math.abs(dz) == 1)) {
                    BlockPos basePos = new BlockPos(bx + dx, by, bz + dz);
                    if (isCorner || rng.nextFloat() < 0.70F) {
                        BlockState rootBlock = rng.nextFloat() < 0.35F ? muddyRoots : roots;
                        placeSoftBlock(level, basePos, rootBlock, snapshot, placedBlocks);
                        if (rng.nextFloat() < 0.55F) {
                            placeSoftBlock(level, basePos.above(), leaves, snapshot, placedBlocks);
                        } else if (rng.nextFloat() < 0.50F) {
                            placeSoftBlock(level, basePos.above(), mossCarpet, snapshot, placedBlocks);
                        }
                    } else if (rng.nextFloat() < 0.70F) {
                        placeSoftBlock(level, basePos, leaves, snapshot, placedBlocks);
                    }
                }

                // Upper shoulder roots/leaves (y + 2)
                if ((cheb == 1 || !isCorner) && rng.nextFloat() < 0.55F) {
                    BlockPos upperPos = new BlockPos(bx + dx, by + 2, bz + dz);
                    placeSoftBlock(level, upperPos, (cheb == 1 && rng.nextFloat() < 0.30F) ? roots : leaves, snapshot, placedBlocks);
                }
            }
        }

        // 2. Draped foliage canopy & top roots directly over wagon roof (y + 3)
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (Math.abs(dx) == 1 && Math.abs(dz) == 1 && rng.nextFloat() < 0.35F) {
                    continue;
                }
                BlockPos roofPos = new BlockPos(bx + dx, by + 3, bz + dz);
                BlockState roofState = (dx == 0 && dz == 0) || rng.nextFloat() < 0.80F ? leaves : roots;
                placeSoftBlock(level, roofPos, roofState, snapshot, placedBlocks);
                if (rng.nextFloat() < 0.45F) {
                    placeSoftBlock(level, roofPos.above(), mossCarpet, snapshot, placedBlocks);
                }
            }
        }

        // 3. Hanging vines around outer canopy faces
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != 2) {
                    continue;
                }
                for (int dy = 1; dy <= 2; dy++) {
                    BlockPos p = new BlockPos(bx + dx, by + dy, bz + dz);
                    if (!level.hasChunkAt(p) || !level.getBlockState(p).isAir() || rng.nextFloat() >= 0.40F) {
                        continue;
                    }
                    BlockState vine = tryBuildAttachedVine(level, p);
                    if (vine != null) {
                        snapshot.setBlock(level, p, vine, 3);
                        placedBlocks.add(p);
                    }
                }
            }
        }
    }

    private void placeSoftBlock(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            MissionSiteSnapshot snapshot,
            List<BlockPos> placedBlocks
    ) {
        if (!level.hasChunkAt(pos)) {
            return;
        }
        BlockState existing = level.getBlockState(pos);
        if (!existing.isAir() && existing.blocksMotion() && !MissionSiteAnchorResolver.isIgnorableSurfaceFeature(existing)) {
            return;
        }
        snapshot.setBlock(level, pos, state, 3);
        placedBlocks.add(pos.immutable());
    }

    private BlockState tryBuildAttachedVine(ServerLevel level, BlockPos pos) {
        BlockState state = Blocks.VINE.defaultBlockState();
        boolean attached = false;
        if (level.getBlockState(pos.north()).isSolidRender(level, pos.north())) {
            state = state.setValue(VineBlock.NORTH, true);
            attached = true;
        } else if (level.getBlockState(pos.south()).isSolidRender(level, pos.south())) {
            state = state.setValue(VineBlock.SOUTH, true);
            attached = true;
        } else if (level.getBlockState(pos.east()).isSolidRender(level, pos.east())) {
            state = state.setValue(VineBlock.EAST, true);
            attached = true;
        } else if (level.getBlockState(pos.west()).isSolidRender(level, pos.west())) {
            state = state.setValue(VineBlock.WEST, true);
            attached = true;
        }
        return attached ? state : null;
    }

    private void routePatrolsToNearestCache(
            ServerLevel level,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            ServerPlayer player,
            boolean ensureAtLeastOneSquad
    ) {
        if (player == null) {
            return;
        }
        BlockPos nearestPos = null;
        double bestDistSq = Double.MAX_VALUE;
        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (entity != null && entity.isAlive()) {
                double distSq = entity.distanceToSqr(player);
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    nearestPos = entity.blockPosition();
                }
            }
        }
        if (nearestPos == null) {
            nearestPos = progress.missionSiteAnchor();
        }
        if (nearestPos != null) {
            SubregionPatrolManager.redirectSubregionSquadsToTarget(
                    level, rx, rz, sx, sz, nearestPos, ensureAtLeastOneSquad
            );
        }
    }

    @Override
    public boolean onEntityKilled(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            Faction mobFaction,
            String mobRoleName,
            Mob mob
    ) {
        if (progress == null || progress.isCompleted() || mob == null) {
            return false;
        }

        if (progress.trackedEntityUuids().remove(mob.getUUID())) {
            progress.incrementProgress();
            level.playSound(null, mob.blockPosition(), SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR, SoundSource.BLOCKS, 1.0F, 0.9F);
            level.sendParticles(ParticleTypes.EXPLOSION, mob.getX(), mob.getY() + 1.0D, mob.getZ(), 4, 0.4D, 0.4D, 0.4D, 0.05D);

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty()) {
                ActiveCampaignMissionManager.notifyAttackingPlayers(
                        level, regionX, regionZ,
                        Component.translatable("chat.warfront.mission.supply_cache_cleared")
                );
                ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean onBlockBroken(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos pos,
            BlockState state,
            ServerPlayer player
    ) {
        return false;
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
