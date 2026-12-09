package com.warfront.mission.biome;

import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.PendingSalvageManager;
import com.warfront.mission.site.RiverMissionStructures;
import com.warfront.mission.site.SubregionWaterMap;
import com.warfront.mission.site.WaterSiteAnchorResolver;
import com.warfront.mission.site.WaterSiteAnchorResolver.ShipyardPlacement;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for RIVER_SHIPYARD (River Hard #2).
 * Dual concurrent objectives:
 * 1) Eliminate all 13 Shipyard defenders across workshop, watchtower, crane, slipway, and storage barge.
 * 2) Destroy >= 50% of the isolated Construction Crane structure blocks.
 */
public final class RiverShipyardMissionHandler extends AbstractRiverMissionHandler {

    private static final RiverShipyardMissionHandler INSTANCE = new RiverShipyardMissionHandler();
    public static final double CRANE_DESTRUCTION_RATIO = 0.50D;

    private final ConcurrentHashMap<UUID, SiteData> siteMap = new ConcurrentHashMap<>();

    private static final class SiteData {
        final List<BlockPos> chestPositions;
        final List<BoundingBox> walkableBoxes;
        final Map<BlockPos, List<ItemStack>> cachedLoot = new LinkedHashMap<>();
        final Set<BlockPos> droppedChests = new LinkedHashSet<>();
        boolean victorious = false;

        SiteData(List<BlockPos> chestPositions, List<BoundingBox> walkableBoxes) {
            this.chestPositions = new ArrayList<>(chestPositions);
            this.walkableBoxes = new ArrayList<>(walkableBoxes);
        }
    }

    private RiverShipyardMissionHandler() {}

    public static RiverShipyardMissionHandler getInstance() { return INSTANCE; }

    @Override
    public void clearAll() { siteMap.clear(); }

    @Override
    public void onPlayerInSubregion(
            ServerLevel level, int rx, int rz, int sx, int sz, ActiveSubRegionProgress progress, ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) return;

        UUID id = progress.missionInstanceId();
        SiteData data = siteMap.get(id);
        long seed = computeSiteSeed(level.getSeed(), rx, rz, sx, sz);

        if (!progress.temporaryStructuresBuilt()) {
            if (!SubregionWaterMap.areAllSubregionChunksLoaded(level, rx, rz, sx, sz)) return;
            SubregionWaterMap map = SubregionWaterMap.capture(level, rx, rz, sx, sz);
            Optional<ShipyardPlacement> opt = WaterSiteAnchorResolver.resolveShipyardPlacement(map, seed);
            if (opt.isEmpty()) {
                handlePlacementFailureFallback(level, map, rx, rz, sx, sz, progress, player, seed);
                return;
            }
            buildWithPlacement(level, rx, rz, sx, sz, progress, opt.get(), false, player);
            return;
        }

        if (data == null) {
            CompoundTag layoutTag = progress.siteLayoutData();
            if (progress.phaseIndex() == 0 && layoutTag != null && layoutTag.contains("sy_min_x")) {
                ShipyardPlacement saved = readSavedPlacement(layoutTag, progress);
                buildWithPlacement(level, rx, rz, sx, sz, progress, saved, true, player);
                return;
            }
            List<BoundingBox> walkable = readWalkableBoxes(progress);
            rehydrateGarrisonLeashes(level, progress, walkable);
            siteMap.put(id, new SiteData(readRewardChests(progress), walkable));
            return;
        }

        if (level.getGameTime() % 10L != 0L) return;

        protectRewardChests(level, data.chestPositions, data.cachedLoot, data.droppedChests);
        boolean changed = false;

        int beforeKills = progress.currentProgress();
        syncGarrisonKills(level, progress);
        if (progress.currentProgress() != beforeKills) changed = true;

        List<BlockPos> brokenCrane = new ArrayList<>();
        for (BlockPos pos : progress.trackedBlockPositions()) {
            if (!level.hasChunkAt(pos)) continue;
            BlockState bs = level.getBlockState(pos);
            if (bs.isAir() || bs.is(Blocks.FIRE) || bs.is(Blocks.SOUL_FIRE) || bs.is(Blocks.WATER)) {
                brokenCrane.add(pos);
            }
        }
        if (!brokenCrane.isEmpty()) {
            progress.trackedBlockPositions().removeAll(brokenCrane);
            progress.addSecondaryProgress(brokenCrane.size());
            changed = true;
        }

        if (changed) {
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();
            if (!checkCompletion(level, rx, rz, sx, sz, progress)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, rx, rz, sx, sz, progress);
            }
        }
    }

    private void buildWithPlacement(
            ServerLevel level, int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress, ShipyardPlacement placement,
            boolean isRetryRepair, ServerPlayer player
    ) {
        UUID id = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }
        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(level, id, rx, rz, sx, sz);

        RiverMissionStructures.ShipyardResult res =
                RiverMissionStructures.buildShipyard(level, placement, snapshot);
        if (res.allStructureBlocks().isEmpty()) {
            com.warfront.Warfront.LOGGER.error(
                    "[Warfront] Aborting RIVER_SHIPYARD placement at ({},{}) Sub ({},{}) due to template load failure.",
                    rx, rz, sx, sz);
            return;
        }
        MissionSiteSnapshotManager.persist(level, snapshot);

        progress.setMissionSiteAnchor(res.anchor());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.craneBlocks());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        saveBaseLayoutData(progress, res.anchor(), placement.rotation(), placement.waterY(),
                res.dryLandBox(), res.walkableBoxes(), res.chestPositions());
        CompoundTag layoutTag = progress.siteLayoutData();
        layoutTag.putInt("sy_min_x", placement.minCorner().getX());
        layoutTag.putInt("sy_min_y", placement.minCorner().getY());
        layoutTag.putInt("sy_min_z", placement.minCorner().getZ());
        layoutTag.putBoolean("sy_shore_mode", placement.shoreMode());
        layoutTag.putInt("sy_barge_slot", placement.bargeSlot());
        progress.setSiteLayoutData(layoutTag);

        progress.trackedEntityUuids().clear();
        spawnRiverGarrison(level, id, rx, rz, sx, sz, progress, res.garrisonSpawns(), res.walkableBoxes());
        progress.setTargetProgress(Math.max(1, progress.trackedEntityUuids().size()));
        progress.setCurrentProgress(0);
        int reqCrane = Math.max(1, (int) Math.ceil(res.craneBlocks().size() * CRANE_DESTRUCTION_RATIO));
        progress.setSecondaryTargetProgress(reqCrane);
        progress.setSecondaryCurrentProgress(0);

        siteMap.put(id, new SiteData(res.chestPositions(), res.walkableBoxes()));
        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.river_shipyard_repaired"), true);
        }
        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, rx, rz, sx, sz, progress);
    }

    private static ShipyardPlacement readSavedPlacement(CompoundTag tag, ActiveSubRegionProgress progress) {
        BlockPos corner = new BlockPos(tag.getInt("sy_min_x"), tag.getInt("sy_min_y"), tag.getInt("sy_min_z"));
        Rotation rot = Rotation.values()[Math.floorMod(tag.getInt("rotation"), 4)];
        return new ShipyardPlacement(
                corner, rot, tag.getInt("water_restore_y"),
                tag.getBoolean("sy_shore_mode"), tag.getInt("sy_barge_slot"),
                PendingSalvageManager.readDryLandBox(progress), 0);
    }

    private boolean checkCompletion(ServerLevel level, int rx, int rz, int sx, int sz, ActiveSubRegionProgress progress) {
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty();
        boolean craneDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress() || progress.trackedBlockPositions().isEmpty();
        if (!garrisonDone || !craneDone) return false;

        SiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null) data.victorious = true;

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, rx, rz, Component.translatable("chat.warfront.mission.river_shipyard_cleared"));
        ActiveCampaignMissionManager.completeMission(level, rx, rz, sx, sz, progress);
        return true;
    }

    @Override
    public boolean onEntityKilled(
            ServerLevel level, int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress, Faction mobFaction, String mobRoleName, Mob mob
    ) {
        if (progress == null || progress.isCompleted() || mob == null) return false;
        if (!progress.trackedEntityUuids().remove(mob.getUUID())) return false;
        if (progress.currentProgress() < progress.targetProgress()) progress.incrementProgress();
        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        if (!checkCompletion(level, rx, rz, sx, sz, progress)) {
            ActiveCampaignMissionManager.broadcastHudUpdate(level, rx, rz, sx, sz, progress);
        }
        return true;
    }

    @Override
    public boolean onBlockBroken(
            ServerLevel level, int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress, BlockPos pos, BlockState state, ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) return false;
        if (progress.trackedBlockPositions().remove(pos)) {
            progress.incrementSecondaryProgress();
            level.playSound(null, pos, SoundEvents.WOOD_BREAK, SoundSource.BLOCKS, 1.0F, 0.9F);
            level.sendParticles(ParticleTypes.CRIT, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 5, 0.25D, 0.25D, 0.25D, 0.03D);
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();
            if (!checkCompletion(level, rx, rz, sx, sz, progress)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, rx, rz, sx, sz, progress);
            }
            return true;
        }
        return false;
    }

    @Override
    public void onCleanup(ServerLevel level, int rx, int rz, int sx, int sz, ActiveSubRegionProgress progress) {
        SiteData data = siteMap.remove(progress.missionInstanceId());
        if (data != null && !data.victorious) clearIncompleteChests(level, data.chestPositions);
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
