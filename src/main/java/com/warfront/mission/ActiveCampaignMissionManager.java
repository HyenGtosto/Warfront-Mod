package com.warfront.mission;

import com.warfront.Warfront;
import com.warfront.region.BaseType;
import com.warfront.region.BiomeCategory;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.network.ActiveMissionHudPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-authoritative mission execution manager.
 *
 * Tracks active campaign progress, manages polymorphic objective state,
 * and interfaces with RegionData for persistent world storage.
 */
public final class ActiveCampaignMissionManager {

    /**
     * Active campaign missions: RegionKey → (SubRegionBit → ActiveSubRegionProgress)
     */
    private static final Map<Long, Map<Integer, ActiveSubRegionProgress>> ACTIVE_CAMPAIGN_MISSIONS = new ConcurrentHashMap<>();

    /**
     * Ticks remaining before active launched missions in a region are failed due to player absence.
     * RegionKey -> countdown ticks (initially 20 * 20 = 400 ticks, i.e. 20 seconds).
     */
    private static final Map<Long, Integer> REGION_ABANDON_COUNTDOWN = new ConcurrentHashMap<>();

    /**
     * Whether active missions in a region have been engaged by a player entering the region.
     * RegionKey -> Boolean
     */
    private static final Map<Long, Boolean> REGION_MISSIONS_ENGAGED = new ConcurrentHashMap<>();

    private ActiveCampaignMissionManager() {
    }

    public static class ActiveSubRegionProgress {
        private final UUID missionInstanceId;
        private final int regionX;
        private final int regionZ;
        private final int subX;
        private final int subZ;
        private final Faction targetFaction;
        private final String targetRoleName;
        private final String displayName;
        private final String objectiveDescription;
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

        public ActiveSubRegionProgress(
                int regionX, int regionZ,
                int subX, int subZ,
                Faction targetFaction,
                String targetRoleName,
                String displayName,
                String objectiveDescription,
                MissionType missionType,
                ObjectiveType objectiveType,
                int targetProgress
        ) {
            this(UUID.randomUUID(), regionX, regionZ, subX, subZ, targetFaction, targetRoleName,
                    displayName, objectiveDescription, missionType, objectiveType,
                    targetProgress, 0, null, 0, false, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }

        public ActiveSubRegionProgress(
                UUID missionInstanceId,
                int regionX, int regionZ,
                int subX, int subZ,
                Faction targetFaction,
                String targetRoleName,
                String displayName,
                String objectiveDescription,
                MissionType missionType,
                ObjectiveType objectiveType,
                int targetProgress,
                int currentProgress,
                BlockPos missionSiteAnchor,
                int phaseIndex,
                boolean completed,
                List<UUID> trackedEntityUuids,
                List<BlockPos> trackedBlockPositions
        ) {
            this(missionInstanceId, regionX, regionZ, subX, subZ, targetFaction, targetRoleName,
                    displayName, objectiveDescription, missionType, objectiveType,
                    targetProgress, currentProgress, missionSiteAnchor, phaseIndex, completed, false,
                    trackedEntityUuids, trackedBlockPositions, new ArrayList<>());
        }

        public ActiveSubRegionProgress(
                UUID missionInstanceId,
                int regionX, int regionZ,
                int subX, int subZ,
                Faction targetFaction,
                String targetRoleName,
                String displayName,
                String objectiveDescription,
                MissionType missionType,
                ObjectiveType objectiveType,
                int targetProgress,
                int currentProgress,
                BlockPos missionSiteAnchor,
                int phaseIndex,
                boolean completed,
                boolean temporaryStructuresBuilt,
                List<UUID> trackedEntityUuids,
                List<BlockPos> trackedBlockPositions
        ) {
            this(missionInstanceId, regionX, regionZ, subX, subZ, targetFaction, targetRoleName,
                    displayName, objectiveDescription, missionType, objectiveType,
                    targetProgress, currentProgress, missionSiteAnchor, phaseIndex, completed, temporaryStructuresBuilt,
                    trackedEntityUuids, trackedBlockPositions, new ArrayList<>());
        }

        public ActiveSubRegionProgress(
                UUID missionInstanceId,
                int regionX, int regionZ,
                int subX, int subZ,
                Faction targetFaction,
                String targetRoleName,
                String displayName,
                String objectiveDescription,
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
            this.displayName = displayName != null ? displayName : "Mission";
            this.objectiveDescription = objectiveDescription != null ? objectiveDescription : "";
            this.missionType = missionType != null ? missionType : MissionType.FORWARD_PATROL;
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
        public String displayName() { return displayName; }
        public String objectiveDescription() { return objectiveDescription; }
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

        public void setMissionSiteAnchor(BlockPos anchor) { this.missionSiteAnchor = anchor; }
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

        public String formatProgressDisplay() {
            if (missionType == MissionType.MOUNTAIN_LOOKOUT_POST) {
                return net.minecraft.network.chat.Component.translatable(
                        "hud.warfront.mission.garrison_eliminated", currentProgress, targetProgress).getString();
            }
            if (missionType == MissionType.MOUNTAIN_RIDGE_CAMP) {
                return net.minecraft.network.chat.Component.translatable(
                        "hud.warfront.mission.enemies_eliminated", currentProgress, targetProgress).getString();
            }
            if (missionType == MissionType.FOREST_LOGGING_DEPOT) {
                return net.minecraft.network.chat.Component.translatable(
                        "hud.warfront.mission.sawmill_blocks_destroyed", currentProgress, targetProgress).getString();
            }
            if (missionType == MissionType.FOREST_HUNTING_STASH) {
                return net.minecraft.network.chat.Component.translatable(
                        "hud.warfront.mission.stash_chests_destroyed", currentProgress, targetProgress).getString();
            }
            if (missionType == MissionType.OUTPOST_DESTROY_BUILDING || objectiveType == ObjectiveType.DESTROY_STRUCTURE) {
                int totalBlocks = trackedBlockPositions.size() + currentProgress;
                int pct = totalBlocks > 0 ? Math.min(100, (currentProgress * 100) / totalBlocks) : 0;
                return pct + "% / 50%";
            }
            if (missionType == MissionType.STRONGPOINT_ASSAULT) {
                int totalBlocks = trackedBlockPositions.size() + currentProgress;
                int pct = totalBlocks > 0 ? Math.min(100, (currentProgress * 100) / totalBlocks) : 0;
                return pct + "% Demolished (or Sabotage Relays)";
            }
            if (missionType == MissionType.ARTILLERY_BATTERY || missionType == MissionType.MOUNTAIN_RIDGE_BATTERY) {
                return currentProgress + " / " + targetProgress + " Mortars Destroyed";
            }
            if (missionType == MissionType.BASE_KILL_COMMANDER) {
                return currentProgress >= targetProgress
                        ? net.minecraft.network.chat.Component.translatable("hud.warfront.mission.commander_neutralized").getString()
                        : net.minecraft.network.chat.Component.translatable("hud.warfront.mission.assassinate_commander").getString();
            }
            if (missionType == MissionType.OFFICER_HUNT || objectiveType == ObjectiveType.ELIMINATE_LEADER) {
                if (phaseIndex == 0) {
                    return "Assassinate Commander";
                } else {
                    return "Survive: " + currentProgress + "s / " + targetProgress + "s";
                }
            }
            if (missionType == MissionType.MOUNTAIN_BEACON_BASTION) {
                return net.minecraft.network.chat.Component.translatable(
                        "hud.warfront.mission.garrison_eliminated", currentProgress, targetProgress).getString();
            }
            if (missionType == MissionType.WAR_HORN_RELAY || missionType == MissionType.CUT_THE_SUPPLY_LINE) {
                if (phaseIndex == 0) {
                    return "Sabotage Fuse: " + currentProgress + "s / " + targetProgress + "s";
                } else {
                    return "Eliminate Battalion: " + currentProgress + " / " + targetProgress;
                }
            }
            if (missionType == MissionType.DEFEAT_INVADING_FORCES) {
                return "Repelled: " + currentProgress + " / " + targetProgress;
            }
            if (missionType == MissionType.HOLD_THE_CHOKEPOINT) {
                int wave = Math.min(3, Math.max(1, phaseIndex));
                return "Integrity: " + currentProgress + "% (Wave " + wave + "/3)";
            }
            return currentProgress + " / " + targetProgress;
        }

        public String formatSecondaryProgressDisplay() {
            if (secondaryTargetProgress <= 0) {
                return "";
            }
            if (missionType == MissionType.MOUNTAIN_LOOKOUT_POST) {
                int totalUpperBlocks = trackedBlockPositions.size() + secondaryCurrentProgress;
                int pct = totalUpperBlocks > 0 ? Math.min(100, (secondaryCurrentProgress * 100) / totalUpperBlocks) : 0;
                return net.minecraft.network.chat.Component.translatable(
                        "hud.warfront.mission.tower_destroyed_pct", pct, 50).getString();
            }
            if (missionType == MissionType.MOUNTAIN_BEACON_BASTION) {
                return net.minecraft.network.chat.Component.translatable(
                        "hud.warfront.mission.beacon_destroyed", secondaryCurrentProgress, secondaryTargetProgress).getString();
            }
            if (missionType == MissionType.FOREST_LOGGING_DEPOT) {
                return net.minecraft.network.chat.Component.translatable(
                        "hud.warfront.mission.woodworkers_eliminated", secondaryCurrentProgress, secondaryTargetProgress).getString();
            }
            return secondaryCurrentProgress + " / " + secondaryTargetProgress;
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
            tag.putString("display_name", displayName);
            tag.putString("obj_desc", objectiveDescription);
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
            String dispName = tag.getString("display_name");
            String objDesc = tag.getString("obj_desc");

            MissionType mType;
            String mTypeStr = tag.getString("mission_type");
            if ("MOUNTAIN_PASS_BARRICADE".equals(mTypeStr)) {
                mType = MissionType.MOUNTAIN_RIDGE_CAMP;
            } else {
                try {
                    mType = MissionType.valueOf(mTypeStr);
                } catch (Exception e) {
                    mType = MissionType.FORWARD_PATROL;
                }
            }

            ObjectiveType oType;
            try {
                oType = ObjectiveType.valueOf(tag.getString("obj_type"));
            } catch (Exception e) {
                oType = mType.defaultObjectiveType();
            }

            int targetProg = tag.getInt("target_progress");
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
                    id, rx, rz, sx, sz, faction, role, dispName, objDesc,
                    mType, oType, targetProg, currProg, anchor, phase, comp, tempBuilt, entities, blocks, structureBlocks
            );
            loaded.setSecondaryTargetProgress(tag.getInt("sec_target_progress"));
            loaded.setSecondaryCurrentProgress(tag.getInt("sec_current_progress"));
            return loaded;
        }
    }

    /**
     * Checks if a subregion has an active, uncompleted mission in the campaign.
     */
    public static boolean hasActiveMission(int regionX, int regionZ, int subX, int subZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions == null || subMissions.isEmpty()) {
            return false;
        }
        int bit = subZ * 2 + subX;
        ActiveSubRegionProgress progress = subMissions.get(bit);
        return progress != null && !progress.isCompleted();
    }

    /**
     * Checks if there are any active, uncompleted campaign missions anywhere in the region.
     */
    public static boolean hasAnyActiveMissionInRegion(int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions == null || subMissions.isEmpty()) {
            return false;
        }
        for (ActiveSubRegionProgress progress : subMissions.values()) {
            if (progress != null && !progress.isCompleted()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Authoritative query: Checks if a specific mission instance is currently active and uncompleted.
     */
    public static boolean isMissionInstanceActive(UUID missionInstanceId, int regionX, int regionZ, int subX, int subZ) {
        if (missionInstanceId == null) {
            return false;
        }
        ActiveSubRegionProgress progress = getActiveProgress(regionX, regionZ, subX, subZ);
        return progress != null && missionInstanceId.equals(progress.missionInstanceId()) && !progress.isCompleted();
    }

    /**
     * Retrieves the active subregion progress if present.
     */
    public static ActiveSubRegionProgress getActiveProgress(int regionX, int regionZ, int subX, int subZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions == null || subMissions.isEmpty()) {
            return null;
        }
        int bit = subZ * 2 + subX;
        return subMissions.get(bit);
    }

    /**
     * Returns an unmodifiable view of all active campaigns for persistence.
     */
    public static Map<Long, Map<Integer, ActiveSubRegionProgress>> getAllActiveMissions() {
        return Collections.unmodifiableMap(ACTIVE_CAMPAIGN_MISSIONS);
    }

    /**
     * Rehydrates campaigns from persistent storage on world load.
     */
    public static void loadCampaigns(Map<Long, Map<Integer, ActiveSubRegionProgress>> loaded) {
        ACTIVE_CAMPAIGN_MISSIONS.clear();
        if (loaded != null) {
            ACTIVE_CAMPAIGN_MISSIONS.putAll(loaded);
        }
        Warfront.LOGGER.info("Loaded {} active campaign region(s) from persistent storage.", ACTIVE_CAMPAIGN_MISSIONS.size());
    }

    /**
     * Initializes active server-side campaign missions when an attack is launched.
     */
    public static void startCampaign(
            ServerLevel level,
            int regionX, int regionZ,
            Faction targetFaction,
            BaseType baseType,
            float resistance, float stability,
            int activeSubRegionsMask) {

        long regionKey = ChunkPos.asLong(regionX, regionZ);
        RegionData regions = (level != null) ? RegionData.get(level) : null;
        long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : 0L;
        RegionData.Region reg = (regions != null) ? regions.regionAt(regionX, regionZ) : null;
        BlockPos baseAnchor = (reg != null) ? reg.baseAnchor() : null;
        boolean isDefense = false;
        if (regions != null) {
            RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
            if (siege != null && siege.attacker() != Faction.HUMANITY) {
                isDefense = true;
            }
        }

        com.warfront.region.terrain.TerrainType[] subTerrains = new com.warfront.region.terrain.TerrainType[4];
        int[] subElevations = new int[4];
        for (int i = 0; i < 4; i++) {
            int sx = i % 2;
            int sz = i / 2;
            com.warfront.region.terrain.TerrainClassifier.SubRegionTerrainData subData =
                    com.warfront.region.terrain.TerrainClassifier.getSubRegionTerrain(level, regionX, regionZ, sx, sz);
            subTerrains[i] = subData.primary();

            int subCenterCX = (regionX * 8) + (sx * 4) + 2;
            int subCenterCZ = (regionZ * 8) + (sz * 4) + 2;
            subElevations[i] = com.warfront.region.terrain.BiomeElevation.getChunkElevation(
                    level, subCenterCX, subCenterCZ, level.getBiome(new BlockPos(subCenterCX * 16 + 8, level.getSeaLevel(), subCenterCZ * 16 + 8)));
        }

        boolean hasArmy = (regions != null) && regions.hasArmyAt(regionX, regionZ);
        long worldSeed = (regions != null) ? regions.getWorldSeed() : ((level != null) ? level.getSeed() : 0L);
        long baseSeed = MissionProfile.calculateBaseSeed(worldSeed, regionX, regionZ, baseAnchor);
        SubRegionMission[] generatedMissions = MissionProfile.generateForRegion(
                regionX, regionZ, targetFaction, baseType, resistance, stability,
                BiomeCategory.STANDARD, subTerrains, subElevations, missionSeed, baseSeed, baseAnchor, isDefense, hasArmy);

        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.computeIfAbsent(regionKey, k -> new HashMap<>());

        if (generatedMissions != null && generatedMissions.length > 0 && generatedMissions[0].type() == MissionType.FIELD_BATTLE) {
            SubRegionMission gen = generatedMissions[0];
            ActiveSubRegionProgress existing = subMissions.get(0);
            if (existing != null && existing.isCompleted()) {
                existing.setCompleted(false);
                existing.setCurrentProgress(0);
                existing.setPhaseIndex(0);
                existing.trackedEntityUuids().clear();
                broadcastHudUpdate(level, regionX, regionZ, -1, -1, existing);
            } else if (existing == null) {
                ActiveSubRegionProgress fieldBattleProgress = new ActiveSubRegionProgress(
                        regionX, regionZ,
                        -1, -1,
                        targetFaction,
                        gen.targetRoleName(),
                        gen.displayName(),
                        gen.description(),
                        gen.type(),
                        gen.objectiveType(),
                        gen.targetCount()
                );
                for (int i = 0; i < 4; i++) {
                    subMissions.put(i, fieldBattleProgress);
                }
            }
        } else {
            for (int i = 0; i < 4; i++) {
                int subX = i % 2;
                int subZ = i / 2;
                int bit = subZ * 2 + subX;

                if ((activeSubRegionsMask & (1 << bit)) != 0) {
                    ActiveSubRegionProgress existing = subMissions.get(bit);
                    if (existing != null) {
                        if (existing.isCompleted()) {
                            // Relaunching a previously failed or completed mission during an ongoing campaign:
                            // Reset progress state in-place while keeping existing missionSiteAnchor,
                            // trackedBlockPositions, and temporaryStructuresBuilt flag intact to prevent height shifts and cratering.
                            existing.setCompleted(false);
                            existing.setCurrentProgress(0);
                            existing.setSecondaryCurrentProgress(0);
                            existing.setPhaseIndex(0);
                            existing.trackedEntityUuids().clear();
                            broadcastHudUpdate(level, regionX, regionZ, subX, subZ, existing);
                        }
                        continue;
                    }
                    SubRegionMission gen = generatedMissions[i];
                    subMissions.put(bit, new ActiveSubRegionProgress(
                            regionX, regionZ,
                            subX, subZ,
                            targetFaction,
                            gen.targetRoleName(),
                            gen.displayName(),
                            gen.description(),
                            gen.type(),
                            gen.objectiveType(),
                            gen.targetCount()
                    ));
                }
            }
        }

        if (regions != null) {
            regions.setDirty();
        }

        REGION_ABANDON_COUNTDOWN.remove(regionKey);
        REGION_MISSIONS_ENGAGED.remove(regionKey);

        Warfront.LOGGER.info("Active server campaign initialized for Region ({}, {}) with {} active subregion missions.",
                regionX, regionZ, subMissions.size());
    }

    /**
     * Ends active campaign progress in a region according to the 3 decay scenarios.
     */
    public static void endCampaignWithScenario(
            ServerLevel level,
            int regionX, int regionZ,
            int heldSectors,
            int dominoThreshold,
            boolean allMandatoryCompleted
    ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        REGION_ABANDON_COUNTDOWN.remove(regionKey);
        REGION_MISSIONS_ENGAGED.remove(regionKey);
        Map<Integer, ActiveSubRegionProgress> removed = ACTIVE_CAMPAIGN_MISSIONS.remove(regionKey);
        if (removed == null || level == null) {
            return;
        }

        long gameTime = level.getGameTime();
        boolean isWarVictory = (heldSectors >= dominoThreshold && allMandatoryCompleted);

        for (ActiveSubRegionProgress progress : removed.values()) {
            boolean wasCompleted = progress.isCompleted();
            progress.setCompleted(true);
            for (UUID uuid : progress.trackedEntityUuids()) {
                net.minecraft.world.entity.Entity e = level.getEntity(uuid);
                if (e != null) {
                    if (e.isAlive()) {
                        com.warfront.spawn.MissionEntityTracker.registerMissionEntity(
                                e, progress.missionInstanceId(), regionX, regionZ, progress.subX(), progress.subZ(), progress.targetFaction());
                    }
                } else {
                    com.warfront.spawn.MissionEntityTracker.registerMissionEntityUuid(
                            uuid, progress.missionInstanceId(), regionX, regionZ, progress.subX(), progress.subZ(), progress.targetFaction(), gameTime);
                }
            }
            MissionHandlerRegistry.getHandler(progress.missionType())
                    .onCleanup(level, regionX, regionZ, progress.subX(), progress.subZ(), progress);

            // Structure decay handling for Scenarios 1, 2, and 3:
            if (progress.temporaryStructuresBuilt()) {
                if (isWarVictory && wasCompleted) {
                    // Scenario 3 (completed subregions): Keep builds until player harvests remaining salvage blocks.
                    com.warfront.mission.site.PendingSalvageManager.registerPostWarStructure(level, progress);
                } else {
                    // Incomplete missions or Scenario 1/2 expiration: Restore and remove immediately.
                    com.warfront.mission.site.MissionSiteSnapshotManager.restoreAndRemove(
                            level, progress.missionInstanceId(), progress.effectiveStructureBlocks(), progress.missionSiteAnchor());
                }
            }
        }

        // Clear any lingering active mission HUD overlays for players inside/near the ended campaign region
        double regCenterX = (regionX * 128.0D) + 64.0D;
        double regCenterZ = (regionZ * 128.0D) + 64.0D;
        double hudClearDistSq = 256.0D * 256.0D;
        ActiveMissionHudPayload emptyHud = ActiveMissionHudPayload.empty();
        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - regCenterX;
            double dz = player.getZ() - regCenterZ;
            if (dx * dx + dz * dz <= hudClearDistSq) {
                player.connection.send(emptyHud);
            }
        }
        com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
    }

    /**
     * Clears active server-side campaign progress for a region (e.g. on cancellation, completion, or expiration).
     */
    public static void clearCampaign(ServerLevel level, int regionX, int regionZ) {
        RegionData regions = (level != null) ? RegionData.get(level) : null;
        if (regions != null) {
            int heldSectors = Integer.bitCount(regions.computeConqueredMask(regionX, regionZ));
            int dominoThreshold = regions.calculateDominoThreshold(regionX, regionZ);
            boolean allMandatoryCompleted = regions.areAllMandatoryBaseMissionsCompleted(regionX, regionZ, Faction.HUMANITY);
            endCampaignWithScenario(level, regionX, regionZ, heldSectors, dominoThreshold, allMandatoryCompleted);
        } else {
            endCampaignWithScenario(level, regionX, regionZ, 0, 4, false);
        }
    }

    /**
     * Returns a 4-bit mask of subregions that currently have active, uncompleted missions in the campaign.
     */
    public static int getActiveSubRegionsMask(int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions == null || subMissions.isEmpty()) {
            return 0;
        }
        int mask = 0;
        for (Map.Entry<Integer, ActiveSubRegionProgress> entry : subMissions.entrySet()) {
            if (!entry.getValue().isCompleted()) {
                mask |= (1 << entry.getKey());
            }
        }
        return mask;
    }

    /**
     * Checks if at least one alive, non-spectator player from the attacking faction is present
     * within the specified subregion (or within 80 blocks of the subregion's anchor).
     * For player attack campaigns, verifies player belongs to siege.attackerPlayerFactionId().
     * For AI attack defense campaigns, verifies player belongs to siege.defenderPlayerFactionId() (or territory owner).
     */
    /**
     * Checks if at least one alive, non-spectator player from the attacking faction is present
     * within the specified region.
     */
    public static boolean isAttackingPlayerPresentInRegion(ServerLevel level, int regionX, int regionZ) {
        return getAttackingPlayerInRegion(level, regionX, regionZ) != null;
    }

    /**
     * Returns an alive, non-spectator player from the attacking faction present within the region, or null.
     */
    public static ServerPlayer getAttackingPlayerInRegion(ServerLevel level, int regionX, int regionZ) {
        if (level == null) return null;
        RegionData regions = RegionData.get(level);
        if (regions == null) return null;

        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        if (siege == null) return null;

        UUID targetFactionId;
        if (siege.attacker() == Faction.HUMANITY) {
            targetFactionId = siege.attackerPlayerFactionId();
        } else {
            targetFactionId = siege.defenderPlayerFactionId();
            if (targetFactionId == null) {
                RegionData.Region reg = regions.regionAt(regionX, regionZ);
                targetFactionId = (reg != null) ? reg.playerFactionId() : null;
            }
        }

        int minX = regionX * RegionData.REGION_SIZE_BLOCKS;
        int maxX = minX + RegionData.REGION_SIZE_BLOCKS;
        int minZ = regionZ * RegionData.REGION_SIZE_BLOCKS;
        int maxZ = minZ + RegionData.REGION_SIZE_BLOCKS;

        com.warfront.faction.PlayerFactionData factionData = com.warfront.faction.PlayerFactionData.get(level);

        for (ServerPlayer player : level.players()) {
            if (!player.isAlive() || player.isSpectator()) continue;
            double px = player.getX();
            double pz = player.getZ();
            if (px >= minX && px < maxX && pz >= minZ && pz < maxZ) {
                if (targetFactionId == null) {
                    return player;
                }
                if (factionData != null) {
                    com.warfront.faction.PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                    if (pf != null && targetFactionId.equals(pf.getId())) {
                        return player;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Checks if a player is physically located within the 3x3 subregions centered on (regionX, regionZ, subX, subZ).
     * Subregion grid: 64x64 blocks. Range extends 1 subregion in all directions (-64 to +128 blocks from origin).
     */
    public static boolean isPlayerIn3x3SubRegionRange(ServerPlayer player, int regionX, int regionZ, int subX, int subZ) {
        if (player == null) return false;
        int playerGlobalSubX = Math.floorDiv(player.getBlockX(), 64);
        int playerGlobalSubZ = Math.floorDiv(player.getBlockZ(), 64);
        int missionGlobalSubX = regionX * 2 + subX;
        int missionGlobalSubZ = regionZ * 2 + subZ;
        return Math.abs(playerGlobalSubX - missionGlobalSubX) <= 1 && Math.abs(playerGlobalSubZ - missionGlobalSubZ) <= 1;
    }

    /**
     * Returns an alive, non-spectator player from the attacking faction present within the 3x3 subregions
     * around the specified subregion mission, or null.
     */
    public static ServerPlayer getAttackingPlayerIn3x3Range(ServerLevel level, int regionX, int regionZ, int subX, int subZ) {
        if (level == null) return null;
        RegionData regions = RegionData.get(level);
        if (regions == null) return null;

        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        if (siege == null) return null;

        UUID targetFactionId;
        if (siege.attacker() == Faction.HUMANITY) {
            targetFactionId = siege.attackerPlayerFactionId();
        } else {
            targetFactionId = siege.defenderPlayerFactionId();
            if (targetFactionId == null) {
                RegionData.Region reg = regions.regionAt(regionX, regionZ);
                targetFactionId = (reg != null) ? reg.playerFactionId() : null;
            }
        }

        com.warfront.faction.PlayerFactionData factionData = com.warfront.faction.PlayerFactionData.get(level);

        for (ServerPlayer player : level.players()) {
            if (!player.isAlive() || player.isSpectator()) continue;
            if (isPlayerIn3x3SubRegionRange(player, regionX, regionZ, subX, subZ)) {
                if (targetFactionId == null) {
                    return player;
                }
                if (factionData != null) {
                    com.warfront.faction.PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                    if (pf != null && targetFactionId.equals(pf.getId())) {
                        return player;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Checks if at least one attacking player is actively engaged in the battle:
     * physically present in the region OR within 3x3 subregion range of any active uncompleted mission.
     */
    public static boolean isAttackingPlayerEngagedInRegion(ServerLevel level, int regionX, int regionZ) {
        if (isAttackingPlayerPresentInRegion(level, regionX, regionZ)) {
            return true;
        }
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions != null) {
            for (ActiveSubRegionProgress p : subMissions.values()) {
                if (p != null && !p.isCompleted()) {
                    if (getAttackingPlayerIn3x3Range(level, regionX, regionZ, p.subX(), p.subZ()) != null) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Checks if a region mission is active and running: player is present in region OR abandon grace countdown is active.
     */
    public static boolean isRegionMissionActiveAndRunning(ServerLevel level, int regionX, int regionZ) {
        if (isAttackingPlayerEngagedInRegion(level, regionX, regionZ)) {
            return true;
        }
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Integer countdown = REGION_ABANDON_COUNTDOWN.get(regionKey);
        return countdown != null && countdown > 0;
    }

    /**
     * Sends action bar countdown notification to attacking faction players.
     */
    public static void notifyAttackingPlayersActionbar(ServerLevel level, int regionX, int regionZ, String message) {
        RegionData regions = RegionData.get(level);
        if (regions == null) return;
        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        if (siege == null) return;

        UUID targetFactionId;
        if (siege.attacker() == Faction.HUMANITY) {
            targetFactionId = siege.attackerPlayerFactionId();
        } else {
            targetFactionId = siege.defenderPlayerFactionId();
            if (targetFactionId == null) {
                RegionData.Region reg = regions.regionAt(regionX, regionZ);
                targetFactionId = (reg != null) ? reg.playerFactionId() : null;
            }
        }

        com.warfront.faction.PlayerFactionData factionData = com.warfront.faction.PlayerFactionData.get(level);
        net.minecraft.network.chat.Component comp = net.minecraft.network.chat.Component.literal(message);

        for (ServerPlayer player : level.players()) {
            if (targetFactionId == null) {
                player.sendSystemMessage(comp, true);
            } else if (factionData != null) {
                com.warfront.faction.PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                if (pf != null && targetFactionId.equals(pf.getId())) {
                    player.sendSystemMessage(comp, true);
                }
            }
        }
    }

    /**
     * Sends system chat message to attacking faction players.
     */
    public static void notifyAttackingPlayers(ServerLevel level, int regionX, int regionZ, String message) {
        RegionData regions = RegionData.get(level);
        if (regions == null) return;
        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        if (siege == null) return;

        UUID targetFactionId;
        if (siege.attacker() == Faction.HUMANITY) {
            targetFactionId = siege.attackerPlayerFactionId();
        } else {
            targetFactionId = siege.defenderPlayerFactionId();
            if (targetFactionId == null) {
                RegionData.Region reg = regions.regionAt(regionX, regionZ);
                targetFactionId = (reg != null) ? reg.playerFactionId() : null;
            }
        }

        com.warfront.faction.PlayerFactionData factionData = com.warfront.faction.PlayerFactionData.get(level);
        net.minecraft.network.chat.Component comp = net.minecraft.network.chat.Component.literal(message);

        for (ServerPlayer player : level.players()) {
            if (targetFactionId == null) {
                player.sendSystemMessage(comp, false);
            } else if (factionData != null) {
                com.warfront.faction.PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                if (pf != null && targetFactionId.equals(pf.getId())) {
                    player.sendSystemMessage(comp, false);
                }
            }
        }
    }

    /**
     * Main authoritative tick loop managing mission engagement, spawning, and 20-second abandon countdown.
     */
    public static void onServerTick(net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) {
        ServerLevel level = event.getServer().overworld();
        if (level == null) {
            return;
        }

        // Periodic salvage verification (Scenario 3 — must run even when no regional campaign remains active)
        com.warfront.mission.site.PendingSalvageManager.tick(level);

        if (ACTIVE_CAMPAIGN_MISSIONS.isEmpty()) {
            return;
        }

        for (Map.Entry<Long, Map<Integer, ActiveSubRegionProgress>> entry : ACTIVE_CAMPAIGN_MISSIONS.entrySet()) {
            long regionKey = entry.getKey();
            Map<Integer, ActiveSubRegionProgress> subMissions = entry.getValue();
            if (subMissions == null || subMissions.isEmpty()) {
                continue;
            }

            boolean hasUncompleted = false;
            for (ActiveSubRegionProgress p : subMissions.values()) {
                if (p != null && !p.isCompleted()) {
                    hasUncompleted = true;
                    break;
                }
            }
            if (!hasUncompleted) {
                REGION_ABANDON_COUNTDOWN.remove(regionKey);
                REGION_MISSIONS_ENGAGED.remove(regionKey);
                continue;
            }

            int rx = ChunkPos.getX(regionKey);
            int rz = ChunkPos.getZ(regionKey);

            boolean playerEngaged = isAttackingPlayerEngagedInRegion(level, rx, rz);

            if (playerEngaged) {
                REGION_MISSIONS_ENGAGED.put(regionKey, true);
                Integer prevCountdown = REGION_ABANDON_COUNTDOWN.remove(regionKey);
                if (prevCountdown != null && prevCountdown < 400) {
                    ServerPlayer pNotice = getAttackingPlayerInRegion(level, rx, rz);
                    if (pNotice == null) {
                        for (ActiveSubRegionProgress p : subMissions.values()) {
                            if (p != null && !p.isCompleted()) {
                                pNotice = getAttackingPlayerIn3x3Range(level, rx, rz, p.subX(), p.subZ());
                                if (pNotice != null) break;
                            }
                        }
                    }
                    if (pNotice != null) {
                        pNotice.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.mission.reentered", rx, rz), true);
                    }
                }

                // 3x3 subregion footprint trigger:
                // Spawns/builds temporary structures and manages mission execution within 3x3 subregion footprint
                for (ActiveSubRegionProgress p : subMissions.values()) {
                    if (p != null && !p.isCompleted()) {
                        ServerPlayer nearbyPlayer = getAttackingPlayerIn3x3Range(level, rx, rz, p.subX(), p.subZ());
                        if (nearbyPlayer != null) {
                            MissionHandlerRegistry.getHandler(p.missionType())
                                    .onPlayerInSubregion(level, rx, rz, p.subX(), p.subZ(), p, nearbyPlayer);
                        }
                    }
                }
            } else {
                // All players have left the region area and 3x3 subregion footprints
                if (REGION_MISSIONS_ENGAGED.getOrDefault(regionKey, false)) {
                    int countdown = REGION_ABANDON_COUNTDOWN.computeIfAbsent(regionKey, k -> 20 * 20); // 400 ticks = 20s
                    countdown--;
                    if (countdown <= 0) {
                        REGION_ABANDON_COUNTDOWN.remove(regionKey);
                        REGION_MISSIONS_ENGAGED.remove(regionKey);

                        List<ActiveSubRegionProgress> toFail = new ArrayList<>();
                        for (ActiveSubRegionProgress p : subMissions.values()) {
                            if (p != null && !p.isCompleted()) {
                                toFail.add(p);
                            }
                        }
                        for (ActiveSubRegionProgress p : toFail) {
                            failMission(level, rx, rz, p.subX(), p.subZ(), p, "Battle area abandoned! All players left the region for 20 seconds.");
                        }

                        notifyAttackingPlayers(level, rx, rz, "§c[Mission Failed] Region (" + rx + ", " + rz + ") missions failed: battle area was abandoned for 20 seconds!");
                    } else {
                        REGION_ABANDON_COUNTDOWN.put(regionKey, countdown);
                        if (countdown % 20 == 0) {
                            int secs = countdown / 20;
                            notifyAttackingPlayersActionbar(level, rx, rz,
                                    "§c§l[MISSION WARNING] §eReturn to Region (" + rx + ", " + rz + ") in §c" + secs + "s§e or operations will fail!");
                        }
                    }
                }
            }
        }
    }

    /**
     * Triggered when a player is present in an active mission subregion to manage in-world mission execution.
     */
    public static void onPlayerInSubregion(ServerLevel level, int regionX, int regionZ, int subX, int subZ, ServerPlayer player) {
        ActiveSubRegionProgress progress = getActiveProgress(regionX, regionZ, subX, subZ);
        if (progress != null && !progress.isCompleted()) {
            if (!isAttackingPlayerEngagedInRegion(level, regionX, regionZ)) {
                return;
            }
            MissionHandlerRegistry.getHandler(progress.missionType())
                    .onPlayerInSubregion(level, regionX, regionZ, subX, subZ, progress, player);
        }
    }

    /**
     * Processes a Warfront enemy entity kill and advances mission progress if applicable.
     */
    public static void onEntityKilled(
            ServerLevel level,
            int originRegionX, int originRegionZ,
            int originSubX, int originSubZ,
            Faction mobFaction,
            String mobRoleName) {
        onEntityKilled(level, originRegionX, originRegionZ, originSubX, originSubZ, mobFaction, mobRoleName, null);
    }

    /**
     * Authoritative mob kill processor passing the exact Mob entity.
     * Accepts kills even if the player used ranged methods from outside the subregion.
     */
    public static void onEntityKilled(
            ServerLevel level,
            int originRegionX, int originRegionZ,
            int originSubX, int originSubZ,
            Faction mobFaction,
            String mobRoleName,
            Mob mob) {

        ActiveSubRegionProgress progress = getActiveProgress(originRegionX, originRegionZ, originSubX, originSubZ);
        if (progress == null || progress.isCompleted()) {
            // Fallback: check other subregions in the same region (e.g. if mob moved across border)
            long regKey = ChunkPos.asLong(originRegionX, originRegionZ);
            Map<Integer, ActiveSubRegionProgress> map = ACTIVE_CAMPAIGN_MISSIONS.get(regKey);
            if (map != null && mob != null) {
                for (ActiveSubRegionProgress candidate : map.values()) {
                    if (candidate != null && !candidate.isCompleted() && candidate.trackedEntityUuids().contains(mob.getUUID())) {
                        progress = candidate;
                        originSubX = candidate.subX();
                        originSubZ = candidate.subZ();
                        break;
                    }
                }
            }
        }

        if (progress != null && !progress.isCompleted()) {
            if (!isRegionMissionActiveAndRunning(level, originRegionX, originRegionZ)) {
                return;
            }
            MissionHandlerRegistry.getHandler(progress.missionType())
                    .onEntityKilled(
                            level,
                            originRegionX, originRegionZ,
                            originSubX, originSubZ,
                            progress,
                            mobFaction,
                            mobRoleName,
                            mob
                    );
        }
    }

    /**
     * Processes a block break event within an active mission subregion.
     */
    public static void onBlockBroken(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            BlockPos pos,
            BlockState state,
            ServerPlayer player) {

        ActiveSubRegionProgress progress = getActiveProgress(regionX, regionZ, subX, subZ);
        if (progress != null && !progress.isCompleted()) {
            if (!isRegionMissionActiveAndRunning(level, regionX, regionZ)) {
                return;
            }
            boolean handled = MissionHandlerRegistry.getHandler(progress.missionType())
                    .onBlockBroken(level, regionX, regionZ, subX, subZ, progress, pos, state, player);
            if (handled) return;
        }

        // Check if any other active mission in this region is tracking this block position
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions != null) {
            for (ActiveSubRegionProgress other : subMissions.values()) {
                if (other != progress && !other.isCompleted() && other.trackedBlockPositions().contains(pos)) {
                    if (!isRegionMissionActiveAndRunning(level, regionX, regionZ)) {
                        return;
                    }
                    MissionHandlerRegistry.getHandler(other.missionType())
                            .onBlockBroken(level, regionX, regionZ, other.subX(), other.subZ(), other, pos, state, player);
                    break;
                }
            }
        }
    }

    /**
     * Unified completion handler: Secures the subregion for Humanity, performs cleanup,
     * logs to RegionData, triggers domino check, and broadcasts HUD/map updates.
     */
    public static void completeMission(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress) {

        if (progress == null || progress.isCompleted()) {
            return;
        }

        progress.setCompleted(true);
        for (UUID uuid : progress.trackedEntityUuids()) {
            net.minecraft.world.entity.Entity e = level.getEntity(uuid);
            if (e != null && e.isAlive()) {
                com.warfront.spawn.MissionEntityTracker.registerMissionEntity(
                        e, progress.missionInstanceId(), regionX, regionZ, subX, subZ, progress.targetFaction());
            }
        }
        MissionHandlerRegistry.getHandler(progress.missionType())
                .onCleanup(level, regionX, regionZ, subX, subZ, progress);

        // Disarm any salvage machinery blocks in the structure for post-capture harvesting (Scenario 2 & 3)
        com.warfront.mission.site.PendingSalvageManager.findRemainingSalvageBlocks(level, progress);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            if (progress.missionType() == MissionType.FIELD_BATTLE) {
                // Unified Field Battle: claim all 4 sub-regions to Humanity, triggering full region capture
                for (int sx = 0; sx <= 1; sx++) {
                    for (int sz = 0; sz <= 1; sz++) {
                        regions.claimSubRegion(level, regionX, regionZ, sx, sz, Faction.HUMANITY, 100.0F);
                    }
                }
                String logMsg = String.format("§aField Battle Decisive Victory! Army in Region (%d, %d) wiped out. Entire region secured.",
                        regionX, regionZ);
                regions.addLog(level, logMsg);
                regions.setDirty();
            } else {
                regions.claimSubRegion(level, regionX, regionZ, subX, subZ, Faction.HUMANITY, 100.0F);

                String logMsg = String.format("§aMission Completed! Sub-region (%d, %d) in Region (%d, %d) secured.",
                        subX, subZ, regionX, regionZ);
                regions.addLog(level, logMsg);
                regions.setDirty();
            }
        }

        Warfront.LOGGER.info("Subregion mission completed: Region ({}, {}) Sub ({}, {}). Captured to HUMANITY.",
                regionX, regionZ, subX, subZ);

        com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    /**
     * Hands off surviving tracked entities from a finished, failed, or ended mission to
     * {@link com.warfront.spawn.MissionEntityTracker} for staggered one-by-one POOF dispersal.
     */
    public static void disperseTrackedEntitiesOnCleanup(ServerLevel level, ActiveSubRegionProgress progress) {
        if (level == null || progress == null) return;
        long gameTime = level.getGameTime();
        for (UUID uuid : progress.trackedEntityUuids()) {
            net.minecraft.world.entity.Entity e = level.getEntity(uuid);
            if (e != null) {
                if (e.isAlive()) {
                    com.warfront.spawn.MissionEntityTracker.markTerminal(
                            e, progress.missionInstanceId(),
                            progress.regionX(), progress.regionZ(),
                            progress.subX(), progress.subZ(),
                            progress.targetFaction());
                } else {
                    com.warfront.spawn.MissionEntityTracker.unregisterMissionMob(uuid);
                }
            } else {
                com.warfront.spawn.MissionEntityTracker.markTerminalUuid(
                        uuid, progress.missionInstanceId(),
                        progress.regionX(), progress.regionZ(),
                        progress.subX(), progress.subZ(),
                        progress.targetFaction(), gameTime);
            }
        }
        progress.trackedEntityUuids().clear();
    }

    /**
     * Unified failure handler: Marks mission as failed, cleans up spawned entities/blocks,
     * logs failure message, clears active subregion bit in the campaign mask, and updates HUD/map.
     */
    public static void failMission(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            String failureReason) {

        if (progress == null || progress.isCompleted()) {
            return;
        }

        progress.setCompleted(true);
        for (UUID uuid : progress.trackedEntityUuids()) {
            net.minecraft.world.entity.Entity e = level.getEntity(uuid);
            if (e != null && e.isAlive()) {
                com.warfront.spawn.MissionEntityTracker.registerMissionEntity(
                        e, progress.missionInstanceId(), regionX, regionZ, subX, subZ, progress.targetFaction());
            }
        }
        MissionHandlerRegistry.getHandler(progress.missionType())
                .onCleanup(level, regionX, regionZ, subX, subZ, progress);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            long regionKey = net.minecraft.world.level.ChunkPos.asLong(regionX, regionZ);
            RegionData.SiegeCampaign siege = regions.getActiveSieges().get(regionKey);
            if (siege != null) {
                int bit = subZ * 2 + subX;
                int newActiveMask = siege.activeSubRegionsMask() & ~(1 << bit);
                regions.getActiveSieges().put(regionKey, siege.withActiveSubRegionsMask(newActiveMask));
            }

            String logMsg = String.format("§cMission Failed! Sub-region (%d, %d) in Region (%d, %d): %s",
                    subX, subZ, regionX, regionZ, failureReason);
            regions.addLog(level, logMsg);
            regions.setDirty();
        }

        Warfront.LOGGER.info("Subregion mission failed: Region ({}, {}) Sub ({}, {}). Reason: {}",
                regionX, regionZ, subX, subZ, failureReason);

        com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    /**
     * Broadcasts an authoritative HUD progress update packet to all players in the level.
     */
    public static void broadcastHudUpdate(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress) {

        if (level == null || progress == null) {
            return;
        }

        RegionData regions = RegionData.get(level);
        RegionData.SiegeCampaign siege = (regions != null) ? regions.getSiege(regionX, regionZ) : null;
        long remainingTicks = 0L;
        if (siege != null) {
            long elapsed = level.getGameTime() - siege.startTick();
            remainingTicks = Math.max(0L, siege.durationTicks() - elapsed);
        }
        boolean isDefense = (siege != null && siege.attacker() != Faction.HUMANITY);

        ActiveMissionHudPayload hudUpdate = ActiveMissionHudPayload.fromProgress(progress, remainingTicks, isDefense);

        int subCenterBlockX;
        int subCenterBlockZ;
        double maxDistSq;
        if (progress.missionType() == MissionType.FIELD_BATTLE || subX < 0 || subZ < 0) {
            subCenterBlockX = (regionX * 128) + 64;
            subCenterBlockZ = (regionZ * 128) + 64;
            maxDistSq = 256.0D * 256.0D;
        } else {
            subCenterBlockX = (regionX * 128) + (subX * 64) + 32;
            subCenterBlockZ = (regionZ * 128) + (subZ * 64) + 32;
            maxDistSq = 192.0D * 192.0D;
        }

        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(subCenterBlockX, player.getY(), subCenterBlockZ) <= maxDistSq) {
                player.connection.send(hudUpdate);
            }
        }
    }
}
