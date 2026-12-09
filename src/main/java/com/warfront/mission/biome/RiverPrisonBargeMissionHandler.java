package com.warfront.mission.biome;

import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.RiverMissionStructures;
import com.warfront.mission.site.SubregionWaterMap;
import com.warfront.mission.site.WaterSiteAnchorResolver;
import com.warfront.mission.site.WaterSiteAnchorResolver.BargePlacement;
import com.warfront.mission.site.WaterSiteAnchorResolver.HullFootprintSpec;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.MissionEntityTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.neoforged.neoforge.event.EventHooks;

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
 * Objective handler for RIVER_PRISON_BARGE (River Hard #1).
 * Dual concurrent objectives (Option 2A Lock-Block Breach & Escortless Captive Release):
 * 1) Eliminate all 15 guards across forecastle, main deck, catwalk, armory, and stern command cabin.
 * 2) Break all 3 iron cell doors to free the 3 invulnerable captive villagers (emeralds & gratitude reward).
 */
public final class RiverPrisonBargeMissionHandler extends AbstractRiverMissionHandler {

    private static final RiverPrisonBargeMissionHandler INSTANCE = new RiverPrisonBargeMissionHandler();

    private final ConcurrentHashMap<UUID, SiteData> siteMap = new ConcurrentHashMap<>();

    private static final class SiteData {
        final List<BlockPos> chestPositions;
        final List<BoundingBox> walkableBoxes;
        final List<UUID> prisonerUuids;
        final Map<BlockPos, List<ItemStack>> cachedLoot = new LinkedHashMap<>();
        final Set<BlockPos> droppedChests = new LinkedHashSet<>();
        boolean victorious = false;

        SiteData(List<BlockPos> chestPositions, List<BoundingBox> walkableBoxes, List<UUID> prisonerUuids) {
            this.chestPositions = new ArrayList<>(chestPositions);
            this.walkableBoxes = new ArrayList<>(walkableBoxes);
            this.prisonerUuids = new ArrayList<>(prisonerUuids);
        }
    }

    private RiverPrisonBargeMissionHandler() {}

    public static RiverPrisonBargeMissionHandler getInstance() { return INSTANCE; }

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
            Optional<BargePlacement> opt = WaterSiteAnchorResolver.resolveBargePlacement(
                    map, seed, HullFootprintSpec.prisonBarge(), 0, 0, 0);
            if (opt.isEmpty()) {
                handlePlacementFailureFallback(level, map, rx, rz, sx, sz, progress, player, seed);
                return;
            }
            buildWithPlacement(level, rx, rz, sx, sz, progress, opt.get(), false, player);
            return;
        }

        if (data == null) {
            CompoundTag layoutTag = progress.siteLayoutData();
            if (progress.phaseIndex() == 0 && layoutTag != null && layoutTag.contains("barge_min_x")) {
                BargePlacement saved = RiverFishingVesselMissionHandler.readSavedBargePlacement(layoutTag);
                buildWithPlacement(level, rx, rz, sx, sz, progress, saved, true, player);
                return;
            }
            List<BoundingBox> walkable = readWalkableBoxes(progress);
            rehydrateGarrisonLeashes(level, progress, walkable);
            List<UUID> prisoners = readPrisoners(layoutTag);
            siteMap.put(id, new SiteData(readRewardChests(progress), walkable, prisoners));
            return;
        }

        if (level.getGameTime() % 10L != 0L) return;

        protectRewardChests(level, data.chestPositions, data.cachedLoot, data.droppedChests);
        boolean changed = false;

        int beforeKills = progress.currentProgress();
        syncGarrisonKills(level, progress);
        if (progress.currentProgress() != beforeKills) changed = true;

        List<BlockPos> brokenDoors = new ArrayList<>();
        for (BlockPos doorPos : progress.trackedBlockPositions()) {
            if (level.hasChunkAt(doorPos) && !level.getBlockState(doorPos).is(Blocks.IRON_DOOR)) {
                brokenDoors.add(doorPos);
            }
        }
        if (!brokenDoors.isEmpty()) {
            progress.trackedBlockPositions().removeAll(brokenDoors);
            for (BlockPos dp : brokenDoors) {
                progress.incrementSecondaryProgress();
                onCellDoorBreachedEffects(level, dp);
            }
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
            ActiveSubRegionProgress progress, BargePlacement placement,
            boolean isRetryRepair, ServerPlayer player
    ) {
        UUID id = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            dispersePrisoners(level, progress.siteLayoutData());
        }
        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(level, id, rx, rz, sx, sz);

        RiverMissionStructures.PrisonBargeResult res =
                RiverMissionStructures.buildPrisonBarge(level, placement, snapshot);
        if (res.allStructureBlocks().isEmpty()) {
            com.warfront.Warfront.LOGGER.error(
                    "[Warfront] Aborting RIVER_PRISON_BARGE placement at ({},{}) Sub ({},{}) due to template load failure.",
                    rx, rz, sx, sz);
            return;
        }
        MissionSiteSnapshotManager.persist(level, snapshot);

        progress.setMissionSiteAnchor(res.anchor());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.cellDoorLowerPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        saveBaseLayoutData(progress, res.anchor(), placement.rotation(), placement.waterY(),
                null, res.walkableBoxes(), res.chestPositions());
        CompoundTag layoutTag = progress.siteLayoutData();
        layoutTag.putInt("barge_min_x", placement.minCorner().getX());
        layoutTag.putInt("barge_min_y", placement.minCorner().getY());
        layoutTag.putInt("barge_min_z", placement.minCorner().getZ());

        progress.trackedEntityUuids().clear();
        spawnRiverGarrison(level, id, rx, rz, sx, sz, progress, res.garrisonSpawns(), res.walkableBoxes());
        List<UUID> prisonerUuids = spawnCaptives(level, res.prisonerSpawns(), res.walkableBoxes());

        ListTag pList = new ListTag();
        for (UUID pu : prisonerUuids) {
            CompoundTag pt = new CompoundTag();
            pt.putUUID("uuid", pu);
            pList.add(pt);
        }
        layoutTag.put("prisoner_uuids", pList);
        progress.setSiteLayoutData(layoutTag);

        progress.setTargetProgress(Math.max(1, progress.trackedEntityUuids().size()));
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(Math.max(1, res.cellDoorLowerPositions().size()));
        progress.setSecondaryCurrentProgress(0);

        siteMap.put(id, new SiteData(res.chestPositions(), res.walkableBoxes(), prisonerUuids));
        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.river_prison_barge_repaired"), true);
        }
        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, rx, rz, sx, sz, progress);
    }

    private List<UUID> spawnCaptives(ServerLevel level, List<BlockPos> cellSpots, List<BoundingBox> deckBoxes) {
        List<UUID> ids = new ArrayList<>();
        for (BlockPos spot : cellSpots) {
            Villager villager = EntityType.VILLAGER.create(level);
            if (villager == null) continue;
            villager.moveTo(spot.getX() + 0.5D, spot.getY(), spot.getZ() + 0.5D, 0.0F, 0.0F);
            EventHooks.finalizeMobSpawn(villager, level, level.getCurrentDifficultyAt(spot), MobSpawnType.EVENT, null);
            villager.setPersistenceRequired();
            villager.addTag("warfront_prisoner");
            villager.setInvulnerable(true);
            RiverDeckContainmentHelper.applyDeckContainment(villager, spot, 6.0D, deckBoxes, 0.6D);
            if (level.addFreshEntity(villager)) {
                ids.add(villager.getUUID());
            }
        }
        return ids;
    }

    private static List<UUID> readPrisoners(CompoundTag tag) {
        List<UUID> list = new ArrayList<>();
        if (tag != null && tag.contains("prisoner_uuids", Tag.TAG_LIST)) {
            ListTag pList = tag.getList("prisoner_uuids", Tag.TAG_COMPOUND);
            for (int i = 0; i < pList.size(); i++) {
                CompoundTag pt = pList.getCompound(i);
                if (pt.contains("uuid")) list.add(pt.getUUID("uuid"));
            }
        }
        return list;
    }

    private static void dispersePrisoners(ServerLevel level, CompoundTag layoutTag) {
        for (UUID pu : readPrisoners(layoutTag)) {
            Entity e = level.getEntity(pu);
            if (e != null && e.isAlive()) {
                level.sendParticles(ParticleTypes.POOF, e.getX(), e.getY() + 0.8D, e.getZ(), 8, 0.25D, 0.3D, 0.25D, 0.02D);
                e.discard();
            }
        }
    }

    private void onCellDoorBreachedEffects(ServerLevel level, BlockPos pos) {
        level.playSound(null, pos, SoundEvents.VILLAGER_CELEBRATE, SoundSource.NEUTRAL, 1.0F, 1.05F);
        level.sendParticles(ParticleTypes.HAPPY_VILLAGER, pos.getX() + 0.5D, pos.getY() + 1.0D, pos.getZ() + 0.5D, 14, 0.4D, 0.5D, 0.4D, 0.05D);
        ItemEntity reward = new ItemEntity(level, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                new ItemStack(Items.EMERALD, 3));
        reward.setDefaultPickUpDelay();
        level.addFreshEntity(reward);
    }

    private boolean checkCompletion(ServerLevel level, int rx, int rz, int sx, int sz, ActiveSubRegionProgress progress) {
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty();
        boolean cellsDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress() || progress.trackedBlockPositions().isEmpty();
        if (!garrisonDone || !cellsDone) return false;

        SiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null) data.victorious = true;

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, rx, rz, Component.translatable("chat.warfront.mission.river_prison_barge_cleared"));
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
        // Handle breaking either the tracked lower iron_door pos OR its upper half directly above
        BlockPos matched = progress.trackedBlockPositions().contains(pos)
                ? pos
                : (progress.trackedBlockPositions().contains(pos.below()) ? pos.below() : null);
        if (matched != null && progress.trackedBlockPositions().remove(matched)) {
            progress.incrementSecondaryProgress();
            onCellDoorBreachedEffects(level, matched);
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
        dispersePrisoners(level, progress.siteLayoutData());
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
