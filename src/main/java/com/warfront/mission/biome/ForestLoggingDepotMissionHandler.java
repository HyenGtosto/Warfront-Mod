package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.ForestMissionStructures;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for FOREST_LOGGING_DEPOT (Easy).
 */
public final class ForestLoggingDepotMissionHandler implements MissionObjectiveHandler {

    private static final ForestLoggingDepotMissionHandler INSTANCE = new ForestLoggingDepotMissionHandler();
    private final Map<UUID, LoggingDepotSiteData> loggingDepotSiteMap = new ConcurrentHashMap<>();

    private static final class LoggingDepotSiteData {
        final BlockPos anchor;
        final List<BlockPos> remainingMachinery;
        final int totalMachinery;
        final List<BlockPos> chestPositions;
        final List<BlockPos> allStructureBlocks;
        final Map<BlockPos, List<ItemStack>> cachedChestLoot = new HashMap<>();
        final Set<BlockPos> droppedChests = new LinkedHashSet<>();
        boolean victorious;

        LoggingDepotSiteData(
                BlockPos anchor,
                List<BlockPos> remainingMachinery,
                int totalMachinery,
                List<BlockPos> chestPositions,
                List<BlockPos> allStructureBlocks
        ) {
            this.anchor = anchor;
            this.remainingMachinery = new ArrayList<>(remainingMachinery);
            this.totalMachinery = Math.max(1, totalMachinery);
            this.chestPositions = new ArrayList<>(chestPositions);
            this.allStructureBlocks = new ArrayList<>(allStructureBlocks);
        }
    }

    private ForestLoggingDepotMissionHandler() {}

    public static ForestLoggingDepotMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        loggingDepotSiteMap.clear();
    }

    @Override
    public void onPlayerInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) return;

        UUID instanceId = progress.missionInstanceId();
        LoggingDepotSiteData data = loggingDepotSiteMap.get(instanceId);

        if (data == null) {
            if (!progress.temporaryStructuresBuilt()) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 21, 18,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                if (anchor == null) return;
                buildAndPopulateLoggingDepot(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
                return;
            }

            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = level.getSeed() ^ ((long) regionX * 187236128L) ^ ((long) regionZ * 492817231L) ^ ((long) subX * 8191L) ^ (subZ * 381721L);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, siteSeed, 21, 18,
                        com.warfront.spawn.TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
                if (anchor == null) return;
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateLoggingDepot(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                data = rehydrateLoggingDepotSiteData(level, anchor, progress);
                loggingDepotSiteMap.put(instanceId, data);
            }
            return;
        }

        // Sync or drop protected reward chest contents if broken/burned during combat
        syncOrProtectLoggingDepotChests(level, data);

        // Verify tracked wood-processing machinery blocks remain intact (catches explosions / indirect destruction)
        boolean changed = false;
        var it = data.remainingMachinery.iterator();
        while (it.hasNext()) {
            BlockPos mPos = it.next();
            if (level.hasChunkAt(mPos) && !isWoodProcessingMachinery(level.getBlockState(mPos))) {
                it.remove();
                progress.trackedBlockPositions().remove(mPos);
                changed = true;
            }
        }
        if (changed) {
            progress.setCurrentProgress(Math.min(progress.targetProgress(), data.totalMachinery - data.remainingMachinery.size()));
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (!checkLoggingDepotCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private void buildAndPopulateLoggingDepot(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);
        ForestMissionStructures.ForestLoggingDepotResult res =
                ForestMissionStructures.buildForestLoggingDepotDetailed(level, anchor, snapshot);

        int machineryCount = Math.max(1, res.woodProcessingPositions().size());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.woodProcessingPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        // Primary Objective: Destroy 3 Stonecutters + 2 Blast Furnaces (0 / 5)
        progress.setTargetProgress(machineryCount);
        progress.setCurrentProgress(0);

        // Secondary Objective: Eliminate 15 Any Pillager Warriors / Legionnaires (0 / 15)
        progress.trackedEntityUuids().clear();
        spawnLoggingDepotWoodworkers(level, instanceId, regionX, regionZ, subX, subZ, progress, res.woodworkerSpawnPositions());
        progress.setSecondaryTargetProgress(15);
        progress.setSecondaryCurrentProgress(0);

        LoggingDepotSiteData siteData = new LoggingDepotSiteData(
                anchor,
                res.woodProcessingPositions(),
                machineryCount,
                res.chestPositions(),
                res.allStructureBlocks()
        );
        for (BlockPos chestPos : res.chestPositions()) {
            if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest && chest.getLootTable() == null) {
                siteData.cachedChestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
            }
        }
        loggingDepotSiteMap.put(instanceId, siteData);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.logging_depot_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private LoggingDepotSiteData rehydrateLoggingDepotSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int by = anchor.getY() - 1;
        int bz = anchor.getZ();

        List<BlockPos> remainingMachinery = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());

        // Dynamically scan the 21x10x18 depot volume placed at origin = (bx - 10, by, bz - 9)
        for (int x = -10; x <= 10; x++) {
            for (int z = -9; z <= 8; z++) {
                for (int y = 0; y <= 9; y++) {
                    BlockPos p = new BlockPos(bx + x, by + y, bz + z);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            mergedBlocks.add(imm);
                            if (isWoodProcessingMachinery(bs)) {
                                remainingMachinery.add(imm);
                            } else if (bs.is(Blocks.CHEST)) {
                                chestPositions.add(imm);
                            }
                        }
                    }
                }
            }
        }
        if (remainingMachinery.isEmpty()) {
            for (BlockPos tp : progress.trackedBlockPositions()) {
                if (!level.hasChunkAt(tp) || isWoodProcessingMachinery(level.getBlockState(tp))) {
                    remainingMachinery.add(tp.immutable());
                }
            }
        }
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) continue;
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), 16.0D, 1.05D));
            }
        }

        int totalMachinery = Math.max(5, progress.targetProgress());
        LoggingDepotSiteData siteData = new LoggingDepotSiteData(
                anchor,
                remainingMachinery,
                totalMachinery,
                chestPositions,
                new ArrayList<>(mergedBlocks)
        );
        for (BlockPos chestPos : chestPositions) {
            if (level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest
                    && chest.getLootTable() == null) {
                siteData.cachedChestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
            }
        }
        return siteData;
    }

    private void spawnLoggingDepotWoodworkers(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            List<BlockPos> spawnSpots
    ) {
        for (BlockPos spot : spawnSpots) {
            Mob warrior = ModEntities.PILLAGER_WARRIOR.get().create(level);
            if (warrior != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, warrior, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(warrior);
                warrior.goalSelector.addGoal(1, new MissionPostGuardGoal(warrior, spot, 16.0D, 1.05D));
            }
        }
    }

    private static boolean isWoodProcessingMachinery(BlockState state) {
        return state.is(Blocks.STONECUTTER) || state.is(Blocks.BLAST_FURNACE);
    }

    private static void syncOrProtectLoggingDepotChests(ServerLevel level, LoggingDepotSiteData data) {
        for (BlockPos chestPos : data.chestPositions) {
            if (chestPos == null || !level.hasChunkAt(chestPos)) continue;
            if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                if (chest.getLootTable() == null) {
                    data.cachedChestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
                }
            } else if (data.droppedChests.add(chestPos)) {
                List<ItemStack> cached = data.cachedChestLoot.remove(chestPos);
                BiomeMissionSiteHelper.dropProtectedChestLoot(level, chestPos, cached);
            }
        }
    }

    private boolean checkLoggingDepotCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        LoggingDepotSiteData data = loggingDepotSiteMap.get(progress.missionInstanceId());
        boolean machineryDone = progress.currentProgress() >= progress.targetProgress()
                || (data != null && data.remainingMachinery.isEmpty());
        boolean warriorsDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress();

        if (!machineryDone || !warriorsDone) {
            return false;
        }

        if (data != null) {
            data.victorious = true;
            Set<BlockPos> merged = new LinkedHashSet<>(progress.trackedBlockPositions());
            merged.addAll(data.allStructureBlocks);
            for (BlockPos chestPos : data.chestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos) && level.getBlockState(chestPos).is(Blocks.CHEST)) {
                    merged.add(chestPos.immutable());
                }
            }
            progress.trackedBlockPositions().clear();
            progress.trackedBlockPositions().addAll(merged);
            Set<BlockPos> fullMerged = new LinkedHashSet<>(progress.structureBlockPositions());
            fullMerged.addAll(merged);
            progress.structureBlockPositions().clear();
            progress.structureBlockPositions().addAll(fullMerged);
        }

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.logging_depot_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.logging_depot_neutralized")
            );
        }
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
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
        if (progress == null || progress.isCompleted() || mob == null) return false;
        progress.trackedEntityUuids().remove(mob.getUUID());

        boolean isWarriorOrLegionnaire = mob.getType() == ModEntities.PILLAGER_WARRIOR.get()
                || mob.getType() == ModEntities.PILLAGER_LEGIONNAIRE.get();
        if (!isWarriorOrLegionnaire) {
            return false;
        }

        if (progress.secondaryCurrentProgress() < progress.secondaryTargetProgress()) {
            progress.incrementSecondaryProgress();
        }
        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();

        if (!checkLoggingDepotCompletion(level, regionX, regionZ, subX, subZ, progress, null)) {
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
        return true;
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
        if (progress == null || progress.isCompleted()) return false;

        LoggingDepotSiteData data = loggingDepotSiteMap.get(progress.missionInstanceId());
        if (data != null && data.chestPositions.contains(pos)) {
            if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest) {
                if (chest.getLootTable() != null) {
                    chest.unpackLootTable(player);
                }
                if (!chest.isEmpty()) {
                    List<ItemStack> items = BiomeMissionSiteHelper.snapshotChestItems(level, pos);
                    chest.clearContent();
                    data.cachedChestLoot.remove(pos);
                    data.droppedChests.add(pos);
                    BiomeMissionSiteHelper.dropProtectedChestLoot(level, pos, items);
                }
            }
            return true;
        }

        boolean removedFromData = data != null && data.remainingMachinery.remove(pos);
        boolean removedFromTracked = progress.trackedBlockPositions().remove(pos);
        if (removedFromData || removedFromTracked) {
            level.playSound(null, pos, SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR, SoundSource.BLOCKS, 0.9F, 1.1F);
            level.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 6, 0.2D, 0.2D, 0.2D, 0.02D);

            if (data != null) {
                progress.setCurrentProgress(Math.min(progress.targetProgress(), data.totalMachinery - data.remainingMachinery.size()));
            } else if (progress.currentProgress() < progress.targetProgress()) {
                progress.incrementProgress();
            }

            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();

            if (!checkLoggingDepotCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
        }
        return false;
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        LoggingDepotSiteData depotData = loggingDepotSiteMap.remove(progress.missionInstanceId());
        if (depotData != null && !depotData.victorious) {
            for (BlockPos chestPos : depotData.chestPositions) {
                if (level.hasChunkAt(chestPos) && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
