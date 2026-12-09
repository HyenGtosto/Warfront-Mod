package com.warfront.mission.site;

import com.warfront.Warfront;
import com.warfront.block.SalvageMachineryBlock;
import com.warfront.block.WarfrontBlocks;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages post-war temporary structure persistence and salvage-triggered decay (Scenario 3).
 *
 * When a player faction captures a region, temporary mission structures that contain
 * unharvested salvage blocks remain standing until the player collects all possible loot.
 * Once all salvage blocks are mined/collected, the remaining fortifications decay with POOF particles.
 */
public final class PendingSalvageManager {

    public record PendingSalvageSite(
            UUID missionInstanceId,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            BlockPos anchor,
            Set<BlockPos> salvageBlocks,
            List<BlockPos> trackedStructureBlocks,
            int waterRestoreY,
            BoundingBox dryLandBox
    ) {
        public CompoundTag toTag() {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("instance_id", missionInstanceId);
            tag.putInt("rx", regionX);
            tag.putInt("rz", regionZ);
            tag.putInt("sx", subX);
            tag.putInt("sz", subZ);
            if (anchor != null) {
                tag.putInt("anchor_x", anchor.getX());
                tag.putInt("anchor_y", anchor.getY());
                tag.putInt("anchor_z", anchor.getZ());
            }
            if (waterRestoreY != Integer.MIN_VALUE) {
                tag.putInt("water_restore_y", waterRestoreY);
            }
            if (dryLandBox != null) {
                CompoundTag boxTag = new CompoundTag();
                boxTag.putInt("minX", dryLandBox.minX());
                boxTag.putInt("minY", dryLandBox.minY());
                boxTag.putInt("minZ", dryLandBox.minZ());
                boxTag.putInt("maxX", dryLandBox.maxX());
                boxTag.putInt("maxY", dryLandBox.maxY());
                boxTag.putInt("maxZ", dryLandBox.maxZ());
                tag.put("dry_land_box", boxTag);
            }

            ListTag salvageList = new ListTag();
            for (BlockPos pos : salvageBlocks) {
                CompoundTag bTag = new CompoundTag();
                bTag.putInt("x", pos.getX());
                bTag.putInt("y", pos.getY());
                bTag.putInt("z", pos.getZ());
                salvageList.add(bTag);
            }
            tag.put("salvage_blocks", salvageList);

            ListTag allBlocksList = new ListTag();
            for (BlockPos pos : trackedStructureBlocks) {
                CompoundTag bTag = new CompoundTag();
                bTag.putInt("x", pos.getX());
                bTag.putInt("y", pos.getY());
                bTag.putInt("z", pos.getZ());
                allBlocksList.add(bTag);
            }
            tag.put("tracked_blocks", allBlocksList);

            return tag;
        }

        public static PendingSalvageSite fromTag(CompoundTag tag) {
            if (tag == null) return null;
            UUID id = tag.contains("instance_id") ? tag.getUUID("instance_id") : UUID.randomUUID();
            int rx = tag.getInt("rx");
            int rz = tag.getInt("rz");
            int sx = tag.getInt("sx");
            int sz = tag.getInt("sz");

            BlockPos anc = null;
            if (tag.contains("anchor_x")) {
                anc = new BlockPos(tag.getInt("anchor_x"), tag.getInt("anchor_y"), tag.getInt("anchor_z"));
            }
            int waterRestoreY = tag.contains("water_restore_y") ? tag.getInt("water_restore_y") : Integer.MIN_VALUE;
            BoundingBox dryLandBox = null;
            if (tag.contains("dry_land_box", Tag.TAG_COMPOUND)) {
                CompoundTag b = tag.getCompound("dry_land_box");
                dryLandBox = new BoundingBox(b.getInt("minX"), b.getInt("minY"), b.getInt("minZ"),
                        b.getInt("maxX"), b.getInt("maxY"), b.getInt("maxZ"));
            }

            Set<BlockPos> salvage = Collections.newSetFromMap(new ConcurrentHashMap<>());
            if (tag.contains("salvage_blocks", Tag.TAG_LIST)) {
                ListTag sList = tag.getList("salvage_blocks", Tag.TAG_COMPOUND);
                for (int i = 0; i < sList.size(); i++) {
                    CompoundTag bTag = sList.getCompound(i);
                    salvage.add(new BlockPos(bTag.getInt("x"), bTag.getInt("y"), bTag.getInt("z")));
                }
            }

            List<BlockPos> tracked = new ArrayList<>();
            if (tag.contains("tracked_blocks", Tag.TAG_LIST)) {
                ListTag tList = tag.getList("tracked_blocks", Tag.TAG_COMPOUND);
                for (int i = 0; i < tList.size(); i++) {
                    CompoundTag bTag = tList.getCompound(i);
                    tracked.add(new BlockPos(bTag.getInt("x"), bTag.getInt("y"), bTag.getInt("z")));
                }
            }

            return new PendingSalvageSite(id, rx, rz, sx, sz, anc, salvage, tracked, waterRestoreY, dryLandBox);
        }
    }

    private static final Map<UUID, PendingSalvageSite> PENDING_SITES = new ConcurrentHashMap<>();
    private static final Map<UUID, ActiveSubRegionProgress.HorizontalFootprintCache> PENDING_FOOTPRINTS = new ConcurrentHashMap<>();

    private PendingSalvageManager() {
    }

    public static Map<UUID, PendingSalvageSite> getAllPendingSites() {
        return Collections.unmodifiableMap(PENDING_SITES);
    }

    public static void clearAll() {
        PENDING_SITES.clear();
        PENDING_FOOTPRINTS.clear();
    }

    /**
     * Checks whether (blockX, blockZ) lies inside any persisted post-war salvage structure footprint.
     */
    public static boolean isInsideAnyPendingSalvageFootprint(int blockX, int blockZ) {
        if (PENDING_SITES.isEmpty()) {
            return false;
        }
        int rx = Math.floorDiv(blockX, com.warfront.region.RegionData.REGION_SIZE_BLOCKS);
        int rz = Math.floorDiv(blockZ, com.warfront.region.RegionData.REGION_SIZE_BLOCKS);
        for (PendingSalvageSite site : PENDING_SITES.values()) {
            if (site.regionX() != rx || site.regionZ() != rz) {
                continue;
            }
            List<BlockPos> blocks = site.trackedStructureBlocks();
            if (blocks == null || blocks.isEmpty()) {
                if (site.anchor() != null
                        && Math.abs(blockX - site.anchor().getX()) <= 10
                        && Math.abs(blockZ - site.anchor().getZ()) <= 10) {
                    return true;
                }
                continue;
            }
            ActiveSubRegionProgress.HorizontalFootprintCache cache = PENDING_FOOTPRINTS.compute(
                    site.missionInstanceId(),
                    (id, existing) -> (existing != null && existing.matchesCount(blocks.size()))
                            ? existing
                            : ActiveSubRegionProgress.HorizontalFootprintCache.build(blocks, ActiveSubRegionProgress.STRUCTURE_FOOTPRINT_PADDING)
            );
            if (cache.contains(blockX, blockZ)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if there is an active pending salvage site waiting for loot collection in the given region.
     */
    public static boolean hasPendingSiteForRegion(int regionX, int regionZ) {
        for (PendingSalvageSite site : PENDING_SITES.values()) {
            if (site.regionX() == regionX && site.regionZ() == regionZ) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasPendingSiteForSubregion(int regionX, int regionZ, int subX, int subZ) {
        for (PendingSalvageSite site : PENDING_SITES.values()) {
            if (site.regionX() == regionX && site.regionZ() == regionZ
                    && site.subX() == subX && site.subZ() == subZ) {
                return true;
            }
        }
        return false;
    }

    public static int readWaterRestoreY(ActiveSubRegionProgress progress) {
        if (progress == null || progress.siteLayoutData() == null
                || !progress.siteLayoutData().contains("water_restore_y")) {
            return Integer.MIN_VALUE;
        }
        return progress.siteLayoutData().getInt("water_restore_y");
    }

    public static BoundingBox readDryLandBox(ActiveSubRegionProgress progress) {
        if (progress == null || progress.siteLayoutData() == null
                || !progress.siteLayoutData().contains("dry_land_box", Tag.TAG_COMPOUND)) {
            return null;
        }
        CompoundTag b = progress.siteLayoutData().getCompound("dry_land_box");
        return new BoundingBox(b.getInt("minX"), b.getInt("minY"), b.getInt("minZ"),
                b.getInt("maxX"), b.getInt("maxY"), b.getInt("maxZ"));
    }

    /**
     * Inspects placed blocks in a temporary structure to find remaining salvage/loot blocks.
     * Automatically disarms any locked SalvageMachineryBlocks so they are harvestable post-victory.
     */
    public static Set<BlockPos> findRemainingSalvageBlocks(ServerLevel level, ActiveSubRegionProgress progress) {
        Set<BlockPos> salvage = Collections.newSetFromMap(new ConcurrentHashMap<>());
        if (level == null || progress == null) return salvage;

        for (BlockPos pos : progress.effectiveStructureBlocks()) {
            if (!level.hasChunkAt(pos)) continue;
            if (isSalvageActive(level, pos, true)) {
                salvage.add(pos.immutable());
            }
        }

        return salvage;
    }

    /**
     * Checks whether a tracked block still contains uncollected machinery or chest loot.
     * Empty chests count as harvested even when the container block itself is not broken.
     */
    private static boolean isSalvageActive(ServerLevel level, BlockPos pos, boolean disarmMachinery) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof SalvageMachineryBlock) {
            if (disarmMachinery) {
                SalvageMachineryBlock.disarm(level, pos);
            }
            return true;
        }
        if (state.is(WarfrontBlocks.MORTAR.get()) || state.is(WarfrontBlocks.AMMO_RACK.get())) {
            return true;
        }
        if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST)) {
            net.minecraft.world.level.block.entity.BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity rbe
                    && rbe.getLootTable() != null) {
                return true;
            }
            if (be instanceof Container container && container.isEmpty()) {
                return false;
            }
            return true;
        }
        return false;
    }

    /**
     * Registers a temporary structure for Scenario 3 (War Won).
     * If all salvage blocks have already been harvested (or none existed), the structure decays immediately.
     * Otherwise, the structure remains standing until all remaining salvage blocks are mined or looted.
     */
    public static void registerPostWarStructure(ServerLevel level, ActiveSubRegionProgress progress) {
        if (level == null || progress == null) return;

        List<BlockPos> fullStructure = new ArrayList<>(progress.effectiveStructureBlocks());
        Set<BlockPos> remainingSalvage = findRemainingSalvageBlocks(level, progress);
        int waterRestoreY = readWaterRestoreY(progress);
        BoundingBox dryLandBox = readDryLandBox(progress);
        if (remainingSalvage.isEmpty()) {
            // No salvage blocks to collect -> Decays immediately
            MissionSiteSnapshotManager.restoreAndRemove(
                    level, progress.missionInstanceId(), fullStructure, progress.missionSiteAnchor(), waterRestoreY, dryLandBox);
            Warfront.LOGGER.info("Post-war structure at ({}, {}) Sub ({}, {}) had no remaining salvage blocks; decaying immediately.",
                    progress.regionX(), progress.regionZ(), progress.subX(), progress.subZ());
        } else {
            // Has unharvested salvage blocks -> Remains in world until looted
            PendingSalvageSite site = new PendingSalvageSite(
                    progress.missionInstanceId(),
                    progress.regionX(),
                    progress.regionZ(),
                    progress.subX(),
                    progress.subZ(),
                    progress.missionSiteAnchor(),
                    remainingSalvage,
                    fullStructure,
                    waterRestoreY,
                    dryLandBox
            );
            PENDING_SITES.put(progress.missionInstanceId(), site);
            Warfront.LOGGER.info("Post-war structure at ({}, {}) Sub ({}, {}) registered for salvage tracking with {} unharvested blocks.",
                    progress.regionX(), progress.regionZ(), progress.subX(), progress.subZ(), remainingSalvage.size());
        }
    }

    /**
     * Intercepts broken blocks to advance salvage collection and trigger decay when all loot is collected.
     */
    public static void onBlockBroken(ServerLevel level, BlockPos pos, ServerPlayer player) {
        if (level == null || pos == null || PENDING_SITES.isEmpty()) return;

        List<UUID> completedSites = new ArrayList<>();

        for (PendingSalvageSite site : PENDING_SITES.values()) {
            if (site.salvageBlocks().remove(pos)) {
                if (site.salvageBlocks().isEmpty()) {
                    completedSites.add(site.missionInstanceId());
                } else if (player != null) {
                    player.displayClientMessage(
                            Component.translatable("chat.warfront.salvage.progress", site.salvageBlocks().size()),
                            true
                    );
                }
            }
        }

        for (UUID siteId : completedSites) {
            triggerSiteDecay(level, siteId, player);
        }
    }

    /**
     * Periodic verification (runs on server tick) to catch indirect destruction or emptied chests.
     */
    public static void tick(ServerLevel level) {
        if (level == null || PENDING_SITES.isEmpty() || level.getGameTime() % 20 != 0) return;
        evaluatePendingSites(level, null);
    }

    /**
     * Triggers immediate decay check when a player closes a chest/container after looting the last item.
     */
    public static void onContainerClose(net.neoforged.neoforge.event.entity.player.PlayerContainerEvent.Close event) {
        if (PENDING_SITES.isEmpty()) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        ServerLevel level = player.serverLevel();
        if (level.dimension() != net.minecraft.world.level.Level.OVERWORLD) return;
        evaluatePendingSites(level, player);
    }

    private static void evaluatePendingSites(ServerLevel level, ServerPlayer player) {
        List<UUID> completedSites = new ArrayList<>();

        for (PendingSalvageSite site : PENDING_SITES.values()) {
            site.salvageBlocks().removeIf(pos -> {
                if (!level.hasChunkAt(pos)) return false;
                return !isSalvageActive(level, pos, false);
            });

            if (site.salvageBlocks().isEmpty()) {
                completedSites.add(site.missionInstanceId());
            }
        }

        for (UUID siteId : completedSites) {
            triggerSiteDecay(level, siteId, player);
        }
    }

    private static void triggerSiteDecay(ServerLevel level, UUID siteId, ServerPlayer player) {
        PENDING_FOOTPRINTS.remove(siteId);
        PendingSalvageSite site = PENDING_SITES.remove(siteId);
        if (site == null) return;

        MissionSiteSnapshotManager.restoreAndRemove(
                level, site.missionInstanceId(), site.trackedStructureBlocks(), site.anchor(),
                site.waterRestoreY(), site.dryLandBox());
        com.warfront.region.RegionData regions = com.warfront.region.RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.salvage.decaying",
                    site.subX(), site.subZ()));
        }

        Warfront.LOGGER.info("All salvage loot collected for site {}; triggered gradual demolition.", siteId);
    }

    /**
     * Serializes all pending salvage sites for world save persistence.
     */
    public static ListTag save() {
        ListTag list = new ListTag();
        for (PendingSalvageSite site : PENDING_SITES.values()) {
            list.add(site.toTag());
        }
        return list;
    }

    /**
     * Loads pending salvage sites on world load.
     */
    public static void load(ListTag tag) {
        PENDING_SITES.clear();
        PENDING_FOOTPRINTS.clear();
        if (tag == null) return;
        for (int i = 0; i < tag.size(); i++) {
            PendingSalvageSite site = PendingSalvageSite.fromTag(tag.getCompound(i));
            if (site != null) {
                PENDING_SITES.put(site.missionInstanceId(), site);
            }
        }
        Warfront.LOGGER.info("Loaded {} pending post-war salvage site(s).", PENDING_SITES.size());
    }
}
