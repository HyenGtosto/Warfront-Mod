package com.warfront.mission;

import com.warfront.region.Faction;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Mutable per-subregion campaign mission execution state and NBT serializer.
 */
public class ActiveSubRegionProgress {
    private final UUID missionInstanceId;
    private final int regionX;
    private final int regionZ;
    private final int subX;
    private final int subZ;
    private final Faction targetFaction;
    private final String targetRoleName;
    private final String nameKey;
    private final String descriptionKey;
    private final MissionType missionType;
    private final ObjectiveType objectiveType;
    private int targetProgress;
    private int currentProgress;
    private int secondaryTargetProgress;
    private int secondaryCurrentProgress;
    private BlockPos missionSiteAnchor;
    private int phaseIndex;
    private boolean completed;
    private boolean temporaryStructuresBuilt;
    private final List<UUID> trackedEntityUuids;
    private final List<BlockPos> trackedBlockPositions;
    private final List<BlockPos> structureBlockPositions;
    private CompoundTag siteLayoutData = null;
    private transient HorizontalFootprintCache cachedFootprint = null;

    public static final int STRUCTURE_FOOTPRINT_PADDING = 2;

    /**
     * Lightweight O(1) horizontal footprint index (coarse AABB + padded (x, z) column set)
     * preventing patrol and roamer squads from spawning atop mission structures without
     * blocking open ground between separate multi-structure buildings.
     */
    public static final class HorizontalFootprintCache {
        private final int blockCount;
        private final int minX;
        private final int maxX;
        private final int minZ;
        private final int maxZ;
        private final java.util.Set<Long> paddedColumns;

        private HorizontalFootprintCache(int blockCount, int minX, int maxX, int minZ, int maxZ, java.util.Set<Long> paddedColumns) {
            this.blockCount = blockCount;
            this.minX = minX;
            this.maxX = maxX;
            this.minZ = minZ;
            this.maxZ = maxZ;
            this.paddedColumns = paddedColumns;
        }

        public static HorizontalFootprintCache build(List<BlockPos> blocks, int padding) {
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxZ = Integer.MIN_VALUE;
            java.util.Set<Long> rawColumns = new java.util.HashSet<>(blocks.size());
            for (BlockPos p : blocks) {
                if (p == null) continue;
                int px = p.getX();
                int pz = p.getZ();
                if (px < minX) minX = px;
                if (px > maxX) maxX = px;
                if (pz < minZ) minZ = pz;
                if (pz > maxZ) maxZ = pz;
                rawColumns.add(packColumnKey(px, pz));
            }
            if (rawColumns.isEmpty()) {
                return new HorizontalFootprintCache(blocks.size(), 1, -1, 1, -1, java.util.Set.of());
            }
            java.util.Set<Long> padded = new java.util.HashSet<>(rawColumns.size() * 4);
            for (long colKey : rawColumns) {
                int cx = (int) (colKey >> 32);
                int cz = (int) colKey;
                for (int dx = -padding; dx <= padding; dx++) {
                    for (int dz = -padding; dz <= padding; dz++) {
                        padded.add(packColumnKey(cx + dx, cz + dz));
                    }
                }
            }
            return new HorizontalFootprintCache(blocks.size(), minX - padding, maxX + padding, minZ - padding, maxZ + padding, padded);
        }

        public boolean matchesCount(int count) {
            return this.blockCount == count;
        }

        public boolean contains(int blockX, int blockZ) {
            if (blockX < minX || blockX > maxX || blockZ < minZ || blockZ > maxZ) {
                return false;
            }
            return paddedColumns.contains(packColumnKey(blockX, blockZ));
        }

        private static long packColumnKey(int x, int z) {
            return (((long) x) << 32) | (z & 0xFFFFFFFFL);
        }
    }

    public ActiveSubRegionProgress(
            int regionX, int regionZ,
            int subX, int subZ,
            Faction targetFaction,
            String targetRoleName,
            String nameKey,
            String descriptionKey,
            MissionType missionType,
            ObjectiveType objectiveType,
            int targetProgress
    ) {
        this(UUID.randomUUID(), regionX, regionZ, subX, subZ, targetFaction, targetRoleName,
                nameKey, descriptionKey, missionType, objectiveType,
                targetProgress, 0, null, 0, false, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    public ActiveSubRegionProgress(
            UUID missionInstanceId,
            int regionX, int regionZ,
            int subX, int subZ,
            Faction targetFaction,
            String targetRoleName,
            String nameKey,
            String descriptionKey,
            MissionType missionType,
            ObjectiveType objectiveType,
            int targetProgress,
            int currentProgress,
            BlockPos missionSiteAnchor,
            int phaseIndex,
            boolean completed,
            boolean temporaryStructuresBuilt,
            List<UUID> trackedEntityUuids,
            List<BlockPos> trackedBlockPositions,
            List<BlockPos> structureBlockPositions
    ) {
        this.missionInstanceId = missionInstanceId != null ? missionInstanceId : UUID.randomUUID();
        this.regionX = regionX;
        this.regionZ = regionZ;
        this.subX = subX;
        this.subZ = subZ;
        this.targetFaction = targetFaction != null ? targetFaction : Faction.PILLAGER_CONQUERORS;
        this.targetRoleName = targetRoleName != null ? targetRoleName : "BASIC";
        this.nameKey = (nameKey != null && !nameKey.isEmpty()) ? nameKey : "mission.warfront.eliminate_hostiles.name";
        this.descriptionKey = (descriptionKey != null && !descriptionKey.isEmpty()) ? descriptionKey : "mission.warfront.eliminate_hostiles.desc";
        this.missionType = missionType != null ? missionType : MissionType.ELIMINATE_HOSTILES_EASY;
        this.objectiveType = objectiveType != null ? objectiveType : (missionType != null ? missionType.defaultObjectiveType() : ObjectiveType.ELIMINATE_TARGETS);
        this.targetProgress = targetProgress;
        this.currentProgress = currentProgress;
        this.missionSiteAnchor = missionSiteAnchor;
        this.phaseIndex = phaseIndex;
        this.completed = completed;
        this.temporaryStructuresBuilt = temporaryStructuresBuilt;
        this.trackedEntityUuids = trackedEntityUuids != null ? new ArrayList<>(trackedEntityUuids) : new ArrayList<>();
        this.trackedBlockPositions = trackedBlockPositions != null ? new ArrayList<>(trackedBlockPositions) : new ArrayList<>();
        this.structureBlockPositions = structureBlockPositions != null ? new ArrayList<>(structureBlockPositions) : new ArrayList<>();
    }

    public UUID missionInstanceId() { return missionInstanceId; }
    public int regionX() { return regionX; }
    public int regionZ() { return regionZ; }
    public int subX() { return subX; }
    public int subZ() { return subZ; }
    public Faction targetFaction() { return targetFaction; }
    public String targetRoleName() { return targetRoleName; }
    public String nameKey() { return nameKey; }
    public String descriptionKey() { return descriptionKey; }
    public Component localizedName() { return Component.translatable(nameKey); }
    public Component localizedDescription() { return Component.translatable(descriptionKey); }
    public MissionType missionType() { return missionType; }
    public ObjectiveType objectiveType() { return objectiveType; }
    public int targetProgress() { return targetProgress; }
    public int currentProgress() { return currentProgress; }
    public int secondaryTargetProgress() { return secondaryTargetProgress; }
    public int secondaryCurrentProgress() { return secondaryCurrentProgress; }
    public boolean hasSecondaryObjective() { return secondaryTargetProgress > 0; }
    public BlockPos missionSiteAnchor() { return missionSiteAnchor; }
    public int phaseIndex() { return phaseIndex; }
    public boolean isCompleted() { return completed; }
    public boolean temporaryStructuresBuilt() { return temporaryStructuresBuilt; }
    public List<UUID> trackedEntityUuids() { return trackedEntityUuids; }
    public List<BlockPos> trackedBlockPositions() { return trackedBlockPositions; }
    public List<BlockPos> structureBlockPositions() { return structureBlockPositions; }
    public List<BlockPos> effectiveStructureBlocks() {
        return !structureBlockPositions.isEmpty() ? structureBlockPositions : trackedBlockPositions;
    }

    /**
     * Checks whether the horizontal column (blockX, blockZ) falls within this mission's
     * placed structure footprint (with a 2-block safety margin).
     */
    public boolean containsHorizontalFootprint(int blockX, int blockZ) {
        if (!temporaryStructuresBuilt) {
            return false;
        }
        List<BlockPos> blocks = effectiveStructureBlocks();
        if (blocks.isEmpty()) {
            return missionSiteAnchor != null
                    && Math.abs(blockX - missionSiteAnchor.getX()) <= 10
                    && Math.abs(blockZ - missionSiteAnchor.getZ()) <= 10;
        }
        HorizontalFootprintCache cache = this.cachedFootprint;
        if (cache == null || !cache.matchesCount(blocks.size())) {
            cache = HorizontalFootprintCache.build(blocks, STRUCTURE_FOOTPRINT_PADDING);
            this.cachedFootprint = cache;
        }
        return cache.contains(blockX, blockZ);
    }

    public void setMissionSiteAnchor(BlockPos anchor) { this.missionSiteAnchor = anchor; }
    public CompoundTag siteLayoutData() { return siteLayoutData; }
    public void setSiteLayoutData(CompoundTag data) { this.siteLayoutData = (data != null) ? data.copy() : null; }
    public void setPhaseIndex(int phaseIndex) { this.phaseIndex = phaseIndex; }
    public void setTargetProgress(int targetProgress) { this.targetProgress = targetProgress; }
    public void setSecondaryTargetProgress(int secondaryTargetProgress) { this.secondaryTargetProgress = secondaryTargetProgress; }
    public void setCompleted(boolean completed) { this.completed = completed; }
    public void setTemporaryStructuresBuilt(boolean built) { this.temporaryStructuresBuilt = built; }
    public void setCurrentProgress(int currentProgress) { this.currentProgress = currentProgress; }
    public void setSecondaryCurrentProgress(int secondaryCurrentProgress) { this.secondaryCurrentProgress = secondaryCurrentProgress; }
    public void incrementProgress() { this.currentProgress++; }
    public void incrementSecondaryProgress() { this.secondaryCurrentProgress++; }
    public void addProgress(int amount) { this.currentProgress += amount; }
    public void addSecondaryProgress(int amount) { this.secondaryCurrentProgress += amount; }

    // Backward compatibility getters & setters
    public int requiredKills() { return targetProgress; }
    public int currentKills() { return currentProgress; }
    public void incrementKills() { incrementProgress(); }

    public Component formatProgressDisplay() {
        if (missionType == MissionType.MOUNTAIN_LOOKOUT_POST || missionType == MissionType.MOUNTAIN_BEACON_BASTION) {
            return Component.translatable("hud.warfront.mission.garrison_eliminated", currentProgress, targetProgress);
        }
        if (missionType == MissionType.MOUNTAIN_RIDGE_CAMP) {
            return Component.translatable("hud.warfront.mission.enemies_eliminated", currentProgress, targetProgress);
        }
        if (missionType == MissionType.FOREST_LOGGING_DEPOT) {
            return Component.translatable("hud.warfront.mission.sawmill_blocks_destroyed", currentProgress, targetProgress);
        }
        if (missionType == MissionType.FOREST_HUNTING_STASH) {
            return Component.translatable("hud.warfront.mission.stash_chests_destroyed", currentProgress, targetProgress);
        }
        if (missionType == MissionType.FOREST_CANOPY_BLINDS) {
            return Component.translatable("hud.warfront.mission.riflemen_eliminated", currentProgress, targetProgress);
        }
        if (missionType == MissionType.FOREST_UNDERGROUND_BUNKER
                || missionType == MissionType.STRONGPOINT_ASSAULT
                || missionType == MissionType.ARTILLERY_BATTERY
                || missionType == MissionType.STILT_REDOUBT
                || missionType == MissionType.ARID_BALLISTA_BATTERY
                || missionType == MissionType.PLAINS_BALLISTA_LINE
                || missionType == MissionType.TUNDRA_HEATING_FURNACE
                || missionType == MissionType.TUNDRA_SNOW_MINEFIELD
                || missionType == MissionType.RIVER_FISHING_VESSEL
                || missionType == MissionType.RIVER_CARGO_BARGE
                || missionType == MissionType.RIVER_PRISON_BARGE
                || missionType == MissionType.RIVER_SHIPYARD) {
            return Component.translatable("hud.warfront.mission.garrison_eliminated", currentProgress, targetProgress);
        }
        if (missionType == MissionType.WETLAND_SCOUT_AMBUSH) {
            return Component.translatable("hud.warfront.mission.scouts_eliminated", currentProgress, targetProgress);
        }
        if (missionType == MissionType.TUNDRA_SNIPER_HUNT) {
            return Component.translatable("hud.warfront.mission.arctic_snipers_eliminated", currentProgress, targetProgress);
        }
        if (missionType == MissionType.WETLAND_SUPPLY_CACHE
                || missionType == MissionType.TUNDRA_SUPPLY_CACHE) {
            return Component.translatable("hud.warfront.mission.caches_cleared", currentProgress, targetProgress);
        }
        if (missionType == MissionType.WETLAND_ALCHEMICAL_COMPOUND) {
            return Component.translatable("hud.warfront.mission.alchemists_eliminated", currentProgress, targetProgress);
        }
        if (missionType == MissionType.DESERT_ROAD_CHECKPOINT) {
            if (phaseIndex <= 1) {
                return Component.translatable("hud.warfront.mission.checkpoint_phase1", currentProgress, targetProgress);
            }
            return Component.translatable("hud.warfront.mission.checkpoint_phase2", currentProgress, targetProgress);
        }
        if (missionType == MissionType.ARID_EXCAVATION_SITE) {
            if (phaseIndex <= 1) {
                return Component.translatable("hud.warfront.mission.garrison_eliminated", currentProgress, targetProgress);
            }
            if (phaseIndex == 2) {
                return Component.translatable("hud.warfront.mission.excavation_grace", currentProgress);
            }
            return Component.translatable("hud.warfront.mission.excavation_integrity", currentProgress);
        }
        if (missionType == MissionType.PLAINS_TRENCH_REDOUBT) {
            if (phaseIndex <= 1) {
                return Component.translatable("hud.warfront.mission.garrison_eliminated", currentProgress, targetProgress);
            }
            if (phaseIndex == 2) {
                return Component.translatable("hud.warfront.mission.trench_grace", currentProgress);
            }
            return Component.translatable("hud.warfront.mission.trench_integrity", currentProgress);
        }
        if (missionType == MissionType.DESERT_WATER_WELLS) {
            int totalWellBlocks = trackedBlockPositions.size() + currentProgress;
            int pct = totalWellBlocks > 0 ? Math.min(100, (currentProgress * 100) / totalWellBlocks) : 0;
            return Component.translatable("hud.warfront.mission.water_well_destroyed_pct", pct, 50);
        }
        if (missionType == MissionType.PLAINS_SCOUT_PADDOCK) {
            int totalPaddockBlocks = trackedBlockPositions.size() + currentProgress;
            int pct = totalPaddockBlocks > 0 ? Math.min(100, (currentProgress * 100) / totalPaddockBlocks) : 0;
            return Component.translatable("hud.warfront.mission.paddock_destroyed_pct", pct, 50);
        }
        if (missionType == MissionType.OUTPOST_DESTROY_BUILDING || objectiveType == ObjectiveType.DESTROY_STRUCTURE) {
            int totalBlocks = trackedBlockPositions.size() + currentProgress;
            int pct = totalBlocks > 0 ? Math.min(100, (currentProgress * 100) / totalBlocks) : 0;
            return Component.translatable("hud.warfront.mission.structure_destroyed_pct", pct, 50);
        }
        if (missionType == MissionType.MOUNTAIN_RIDGE_BATTERY) {
            return Component.translatable("hud.warfront.mission.mortars_destroyed", currentProgress, targetProgress);
        }
        if (missionType == MissionType.BASE_KILL_COMMANDER) {
            return currentProgress >= targetProgress
                    ? Component.translatable("hud.warfront.mission.commander_neutralized")
                    : Component.translatable("hud.warfront.mission.assassinate_commander");
        }
        if (missionType == MissionType.OFFICER_HUNT || objectiveType == ObjectiveType.ELIMINATE_LEADER) {
            if (phaseIndex <= 1) {
                return Component.translatable("hud.warfront.mission.assassinate_commander");
            }
            return Component.translatable("hud.warfront.mission.survive_seconds", currentProgress, targetProgress);
        }
        if (missionType == MissionType.WARHORN_TOWER) {
            if (phaseIndex == 0) {
                return Component.translatable("hud.warfront.mission.warhorns_destroyed", currentProgress, targetProgress);
            }
            return Component.translatable("hud.warfront.mission.eliminate_battalion", currentProgress, targetProgress);
        }
        if (missionType == MissionType.DEFEAT_INVADING_FORCES) {
            return Component.translatable("hud.warfront.mission.repelled_count", currentProgress, targetProgress);
        }
        if (missionType == MissionType.HOLD_THE_CHOKEPOINT) {
            return Component.translatable("hud.warfront.mission.defense_integrity", currentProgress);
        }
        return Component.translatable("hud.warfront.mission.progress_ratio", currentProgress, targetProgress);
    }

    public Component formatSecondaryProgressDisplay() {
        if (secondaryTargetProgress <= 0) {
            return Component.empty();
        }
        if (missionType == MissionType.MOUNTAIN_LOOKOUT_POST) {
            int totalUpperBlocks = trackedBlockPositions.size() + secondaryCurrentProgress;
            int pct = totalUpperBlocks > 0 ? Math.min(100, (secondaryCurrentProgress * 100) / totalUpperBlocks) : 0;
            return Component.translatable("hud.warfront.mission.tower_destroyed_pct", pct, 50);
        }
        if (missionType == MissionType.MOUNTAIN_BEACON_BASTION) {
            return Component.translatable("hud.warfront.mission.beacon_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.FOREST_LOGGING_DEPOT) {
            return Component.translatable("hud.warfront.mission.woodworkers_eliminated", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.FOREST_UNDERGROUND_BUNKER) {
            return Component.translatable("hud.warfront.mission.bunker_storage_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.STRONGPOINT_ASSAULT) {
            return Component.translatable("hud.warfront.mission.strongpoint_munitions_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.ARTILLERY_BATTERY) {
            return Component.translatable("hud.warfront.mission.mortars_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.STILT_REDOUBT) {
            int totalBuildingBlocks = trackedBlockPositions.size() + secondaryCurrentProgress;
            int pct = totalBuildingBlocks > 0 ? Math.min(100, (secondaryCurrentProgress * 100) / totalBuildingBlocks) : 0;
            return Component.translatable("hud.warfront.mission.redoubt_destroyed_pct", pct, 35);
        }
        if (missionType == MissionType.TUNDRA_HEATING_FURNACE) {
            int totalFurnaceBlocks = trackedBlockPositions.size() + secondaryCurrentProgress;
            int pct = totalFurnaceBlocks > 0 ? Math.min(100, (secondaryCurrentProgress * 100) / totalFurnaceBlocks) : 0;
            return Component.translatable("hud.warfront.mission.furnace_sabotaged_pct", pct, 35);
        }
        if (missionType == MissionType.RIVER_FISHING_VESSEL) {
            return Component.translatable("hud.warfront.mission.river_crates_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.RIVER_CARGO_BARGE) {
            return Component.translatable("hud.warfront.mission.river_cargo_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.RIVER_PRISON_BARGE) {
            return Component.translatable("hud.warfront.mission.prison_cells_opened", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.RIVER_SHIPYARD) {
            int totalCraneBlocks = trackedBlockPositions.size() + secondaryCurrentProgress;
            int pct = totalCraneBlocks > 0 ? Math.min(100, (secondaryCurrentProgress * 100) / totalCraneBlocks) : 0;
            return Component.translatable("hud.warfront.mission.shipyard_crane_destroyed_pct", pct, 50);
        }
        if (missionType == MissionType.WETLAND_ALCHEMICAL_COMPOUND) {
            return Component.translatable("hud.warfront.mission.alchemy_gear_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.ARID_BALLISTA_BATTERY
                || missionType == MissionType.PLAINS_BALLISTA_LINE) {
            return Component.translatable("hud.warfront.mission.ballistas_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.ARID_EXCAVATION_SITE) {
            return Component.translatable("hud.warfront.mission.excavation_time_remaining", secondaryCurrentProgress);
        }
        if (missionType == MissionType.PLAINS_TRENCH_REDOUBT) {
            if (phaseIndex <= 1) {
                return Component.translatable("hud.warfront.mission.mortars_destroyed", secondaryCurrentProgress, secondaryTargetProgress);
            }
            return Component.translatable("hud.warfront.mission.trench_time_remaining", secondaryCurrentProgress);
        }
        if (missionType == MissionType.DEFEAT_INVADING_FORCES) {
            if (phaseIndex > 0) {
                int secsLeft = Math.max(0, 10 - phaseIndex);
                return Component.translatable("hud.warfront.mission.overrun_countdown",
                        secondaryCurrentProgress, secondaryTargetProgress, secsLeft);
            }
            return Component.translatable("hud.warfront.mission.overrun_count",
                    secondaryCurrentProgress, secondaryTargetProgress);
        }
        if (missionType == MissionType.HOLD_THE_CHOKEPOINT) {
            if (phaseIndex > 10) {
                int nextWave = Math.min(5, Math.max(2, phaseIndex - 10));
                return Component.translatable("hud.warfront.mission.next_wave_grace",
                        nextWave, secondaryCurrentProgress);
            }
            int wave = Math.min(5, Math.max(1, phaseIndex));
            return Component.translatable("hud.warfront.mission.wave_progress",
                    wave, secondaryCurrentProgress, secondaryTargetProgress);
        }
        return Component.translatable("hud.warfront.mission.progress_ratio", secondaryCurrentProgress, secondaryTargetProgress);
    }

    /**
     * Serializes active subregion progress to NBT for world save persistence.
     */
    public CompoundTag toCompoundTag() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("instance_id", missionInstanceId);
        tag.putInt("rx", regionX);
        tag.putInt("rz", regionZ);
        tag.putInt("sx", subX);
        tag.putInt("sz", subZ);
        tag.putInt("faction", targetFaction.id());
        tag.putString("role", targetRoleName);
        tag.putString("name_key", nameKey);
        tag.putString("description_key", descriptionKey);
        tag.putString("mission_type", missionType.name());
        tag.putString("obj_type", objectiveType.name());
        tag.putInt("target_progress", targetProgress);
        tag.putInt("current_progress", currentProgress);
        tag.putInt("sec_target_progress", secondaryTargetProgress);
        tag.putInt("sec_current_progress", secondaryCurrentProgress);
        tag.putInt("phase", phaseIndex);
        tag.putBoolean("completed", completed);
        tag.putBoolean("temporary_structures_built", temporaryStructuresBuilt);

        if (missionSiteAnchor != null) {
            tag.putInt("anchor_x", missionSiteAnchor.getX());
            tag.putInt("anchor_y", missionSiteAnchor.getY());
            tag.putInt("anchor_z", missionSiteAnchor.getZ());
        }
        if (siteLayoutData != null && !siteLayoutData.isEmpty()) {
            tag.put("site_layout_data", siteLayoutData.copy());
        }

        ListTag entitiesTag = new ListTag();
        for (UUID uuid : trackedEntityUuids) {
            CompoundTag uTag = new CompoundTag();
            uTag.putUUID("uuid", uuid);
            entitiesTag.add(uTag);
        }
        tag.put("tracked_entities", entitiesTag);

        ListTag blocksTag = new ListTag();
        for (BlockPos pos : trackedBlockPositions) {
            CompoundTag bTag = new CompoundTag();
            bTag.putInt("x", pos.getX());
            bTag.putInt("y", pos.getY());
            bTag.putInt("z", pos.getZ());
            blocksTag.add(bTag);
        }
        tag.put("tracked_blocks", blocksTag);

        ListTag structureBlocksTag = new ListTag();
        for (BlockPos pos : structureBlockPositions) {
            CompoundTag bTag = new CompoundTag();
            bTag.putInt("x", pos.getX());
            bTag.putInt("y", pos.getY());
            bTag.putInt("z", pos.getZ());
            structureBlocksTag.add(bTag);
        }
        tag.put("structure_blocks", structureBlocksTag);

        return tag;
    }

    /**
     * Rehydrates an active subregion progress from saved NBT.
     */
    public static ActiveSubRegionProgress fromCompoundTag(CompoundTag tag) {
        if (tag == null) return null;
        UUID id = tag.contains("instance_id") ? tag.getUUID("instance_id") : UUID.randomUUID();
        int rx = tag.getInt("rx");
        int rz = tag.getInt("rz");
        int sx = tag.getInt("sx");
        int sz = tag.getInt("sz");
        Faction faction = Faction.byId(tag.getInt("faction"));
        String role = tag.getString("role");
        String nameKey = tag.getString("name_key");
        if ("mission.warfront.kill_count.name".equals(nameKey)) {
            nameKey = "mission.warfront.eliminate_hostiles.name";
        } else if ("mission.warfront.war_horn_relay.name".equals(nameKey)) {
            nameKey = "mission.warfront.warhorn_tower.name";
        } else if ("mission.warfront.tundra_frozen_watchpost.name".equals(nameKey)) {
            nameKey = "mission.warfront.tundra_sniper_hunt.name";
        }
        String descKey = tag.getString("description_key");
        if ("mission.warfront.kill_count.desc".equals(descKey)) {
            descKey = "mission.warfront.eliminate_hostiles.desc";
        } else if ("mission.warfront.war_horn_relay.desc".equals(descKey)) {
            descKey = "mission.warfront.warhorn_tower.desc";
        } else if ("mission.warfront.tundra_frozen_watchpost.desc".equals(descKey)) {
            descKey = "mission.warfront.tundra_sniper_hunt.desc";
        }

        MissionType mType;
        String mTypeStr = tag.getString("mission_type");
        boolean migratedWatchpost = false;
        if ("MOUNTAIN_PASS_BARRICADE".equals(mTypeStr)) {
            mType = MissionType.MOUNTAIN_RIDGE_CAMP;
        } else if ("KILL_COUNT".equals(mTypeStr) || "FORWARD_PATROL".equals(mTypeStr)) {
            mType = MissionType.ELIMINATE_HOSTILES_EASY;
        } else if ("CUT_THE_SUPPLY_LINE".equals(mTypeStr) || "WAR_HORN_RELAY".equals(mTypeStr)) {
            mType = MissionType.WARHORN_TOWER;
        } else if ("TUNDRA_FROZEN_WATCHPOST".equals(mTypeStr)) {
            mType = MissionType.TUNDRA_SNIPER_HUNT;
            migratedWatchpost = true;
        } else {
            try {
                mType = MissionType.valueOf(mTypeStr);
            } catch (Exception e) {
                mType = MissionType.ELIMINATE_HOSTILES_EASY;
            }
        }

        ObjectiveType oType;
        if (migratedWatchpost) {
            oType = ObjectiveType.ELIMINATE_TARGETS;
        } else {
            try {
                oType = ObjectiveType.valueOf(tag.getString("obj_type"));
            } catch (Exception e) {
                oType = mType.defaultObjectiveType();
            }
        }

        int targetProg = tag.getInt("target_progress");
        if (migratedWatchpost && targetProg <= 1) {
            targetProg = 4;
        }
        int currProg = tag.getInt("current_progress");
        int phase = tag.getInt("phase");
        boolean comp = tag.getBoolean("completed");
        boolean tempBuilt = tag.getBoolean("temporary_structures_built");

        BlockPos anchor = null;
        if (tag.contains("anchor_x") && tag.contains("anchor_y") && tag.contains("anchor_z")) {
            anchor = new BlockPos(tag.getInt("anchor_x"), tag.getInt("anchor_y"), tag.getInt("anchor_z"));
        }

        List<UUID> entities = new ArrayList<>();
        if (tag.contains("tracked_entities", Tag.TAG_LIST)) {
            ListTag eList = tag.getList("tracked_entities", Tag.TAG_COMPOUND);
            for (int i = 0; i < eList.size(); i++) {
                CompoundTag uTag = eList.getCompound(i);
                if (uTag.contains("uuid")) {
                    entities.add(uTag.getUUID("uuid"));
                }
            }
        }

        List<BlockPos> blocks = new ArrayList<>();
        if (tag.contains("tracked_blocks", Tag.TAG_LIST)) {
            ListTag bList = tag.getList("tracked_blocks", Tag.TAG_COMPOUND);
            for (int i = 0; i < bList.size(); i++) {
                CompoundTag bTag = bList.getCompound(i);
                blocks.add(new BlockPos(bTag.getInt("x"), bTag.getInt("y"), bTag.getInt("z")));
            }
        }

        List<BlockPos> structureBlocks = new ArrayList<>();
        if (tag.contains("structure_blocks", Tag.TAG_LIST)) {
            ListTag sbList = tag.getList("structure_blocks", Tag.TAG_COMPOUND);
            for (int i = 0; i < sbList.size(); i++) {
                CompoundTag bTag = sbList.getCompound(i);
                structureBlocks.add(new BlockPos(bTag.getInt("x"), bTag.getInt("y"), bTag.getInt("z")));
            }
        }

        ActiveSubRegionProgress loaded = new ActiveSubRegionProgress(
                id, rx, rz, sx, sz, faction, role, nameKey, descKey,
                mType, oType, targetProg, currProg, anchor, phase, comp, tempBuilt, entities, blocks, structureBlocks
        );
        loaded.setSecondaryTargetProgress(tag.getInt("sec_target_progress"));
        loaded.setSecondaryCurrentProgress(tag.getInt("sec_current_progress"));
        if (tag.contains("site_layout_data", Tag.TAG_COMPOUND)) {
            loaded.setSiteLayoutData(tag.getCompound("site_layout_data"));
        }
        return loaded;
    }
}
