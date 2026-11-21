package com.warfront.region;

import com.warfront.Warfront;
import com.warfront.region.generator.ProceduralRegionGenerator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

public final class RegionData extends SavedData {
    public static final int REGION_SIZE_BLOCKS = 128;
    private static final String DATA_FILE_ID = "warfront_regions_128_v2";
    private static final String REGIONS_TAG = "regions";
    private static final String SUB_REGIONS_TAG = "sub_regions";
    private static final String SIEGES_TAG = "sieges";
    private static final String LOGS_TAG = "warfront_logs";
    private static final String REGION_TAG = "region";
    private static final String SUB_X_TAG = "sub_x";
    private static final String SUB_Z_TAG = "sub_z";
    private static final String FACTION_TAG = "faction";
    private static final String STABILITY_TAG = "stability";
    private static final String RESISTANCE_TAG = "resistance";
    private static final String BASE_TYPE_TAG = "base_type";
    private static final String SIEGE_TAG = "under_siege";
    private static final Factory<RegionData> FACTORY = new Factory<>(RegionData::new, RegionData::load);

    private final Map<Long, RegionState> regions = new HashMap<>();
    private final Map<Long, SubRegionState> subRegions = new HashMap<>();
    private final Map<Long, SiegeCampaign> activeSieges = new HashMap<>();
    private final Map<Long, ReinforcementState> activeReinforcements = new HashMap<>();
    private final Map<Long, Integer> zombieRetaliationWeights = new HashMap<>();
    private final List<String> warfrontLogs = new ArrayList<>();
    private final java.util.Set<Long> visitedRegions = new java.util.HashSet<>();
    private final Map<UUID, Set<Long>> playerVisitedRegions = new HashMap<>();
    private final Map<Long, com.warfront.region.bridge.SubregionBridge> subregionBridges = new HashMap<>();
    private final java.util.Set<Long> evaluatedBridgeSubregions = new java.util.HashSet<>();
    private final Map<Long, com.warfront.region.army.ClusterArmy> clusterArmiesByHq = new HashMap<>();
    private final Map<Long, com.warfront.region.army.ClusterArmy> clusterArmiesByPos = new HashMap<>();
    private final Set<Long> initializedHqArmyKeys = new HashSet<>();
    private UUID worldOwnerUuid = null;
    private int lastOwnerChunkX = Integer.MIN_VALUE;
    private int lastOwnerChunkZ = Integer.MIN_VALUE;
    private long worldSeed;
    private transient ServerLevel level;
    private transient boolean logsMigrated = false;

    public void updateOwnerLocation(ServerPlayer player) {
        if (player == null || player.level().dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            return;
        }
        boolean isSingleplayerOwner = player.getServer() != null && player.getServer().isSingleplayerOwner(player.getGameProfile());
        if (worldOwnerUuid == null || isSingleplayerOwner) {
            worldOwnerUuid = player.getUUID();
        }
        if (player.getUUID().equals(worldOwnerUuid)) {
            int cx = player.chunkPosition().x;
            int cz = player.chunkPosition().z;
            if (cx != lastOwnerChunkX || cz != lastOwnerChunkZ) {
                lastOwnerChunkX = cx;
                lastOwnerChunkZ = cz;
                setDirty();
            }
        }
    }

    public ChunkPos resolveOwnerCenterChunk(ServerLevel overworld) {
        if (lastOwnerChunkX != Integer.MIN_VALUE && lastOwnerChunkZ != Integer.MIN_VALUE) {
            return new ChunkPos(lastOwnerChunkX, lastOwnerChunkZ);
        }
        if (overworld != null && overworld.getServer() != null) {
            try {
                CompoundTag playerTag = overworld.getServer().getWorldData().getLoadedPlayerTag();
                if (playerTag != null && playerTag.contains("Pos", Tag.TAG_LIST)) {
                    ListTag posList = playerTag.getList("Pos", Tag.TAG_DOUBLE);
                    if (posList.size() >= 3) {
                        int bx = net.minecraft.util.Mth.floor(posList.getDouble(0));
                        int bz = net.minecraft.util.Mth.floor(posList.getDouble(2));
                        return new ChunkPos(bx >> 4, bz >> 4);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        List<Region> humanity = getRegionsOwnedBy(Faction.HUMANITY);
        if (!humanity.isEmpty()) {
            Region first = humanity.get(0);
            return new ChunkPos(first.x() * 8 + 4, first.z() * 8 + 4);
        }
        if (overworld != null) {
            return new ChunkPos(overworld.getSharedSpawnPos());
        }
        return new ChunkPos(0, 0);
    }

    public static RegionData get(ServerLevel level) {
        ServerLevel overworld = (level != null && level.getServer() != null) ? level.getServer().overworld() : level;
        if (overworld == null) {
            overworld = level;
        }
        RegionData data = overworld.getDataStorage().computeIfAbsent(FACTORY, DATA_FILE_ID);
        if (data.level != overworld || data.worldSeed != overworld.getSeed()) {
            com.warfront.region.generator.ProceduralRegionGenerator.getInstance().clearAllCaches();
        }
        data.worldSeed = overworld.getSeed();
        data.level = overworld;

        if (!data.logsMigrated) {
            data.logsMigrated = true;
            if (data.warfrontLogs.isEmpty()) {
                List<String> diskLogs = WarfrontWorldLogger.readLogs(overworld);
                for (String diskLog : diskLogs) {
                    if (!data.warfrontLogs.contains(diskLog)) {
                        data.warfrontLogs.add(diskLog);
                    }
                }
                while (data.warfrontLogs.size() > 50) {
                    data.warfrontLogs.remove(0);
                }
            }
        }

        return data;
    }

    public ServerLevel getLevel() {
        return level;
    }

    private static RegionData load(CompoundTag tag, HolderLookup.Provider registries) {
        RegionData data = new RegionData();

        ListTag regionsTag = tag.getList(REGIONS_TAG, Tag.TAG_COMPOUND);
        for (int index = 0; index < regionsTag.size(); index++) {
            CompoundTag regionTag = regionsTag.getCompound(index);
            Faction faction = Faction.byId(regionTag.getInt(FACTION_TAG));
            BaseType baseType = BaseType.byId(regionTag.getInt(BASE_TYPE_TAG));
            long clusterId = regionTag.contains("cluster_id", Tag.TAG_LONG) ? regionTag.getLong("cluster_id") : 0L;
            BlockPos baseAnchor = null;
            if (regionTag.contains("base_anchor_x", Tag.TAG_INT) &&
                regionTag.contains("base_anchor_y", Tag.TAG_INT) &&
                regionTag.contains("base_anchor_z", Tag.TAG_INT)) {
                baseAnchor = new BlockPos(
                        regionTag.getInt("base_anchor_x"),
                        regionTag.getInt("base_anchor_y"),
                        regionTag.getInt("base_anchor_z"));
            }
            UUID playerFactionId = regionTag.hasUUID("player_faction_id") ? regionTag.getUUID("player_faction_id") : null;

            if (faction != Faction.UNCLAIMED) {
                float rawStab = regionTag.getFloat(STABILITY_TAG);
                float rawRes = regionTag.getFloat(RESISTANCE_TAG);

                // Auto-migrate legacy 0.0-1.0 scale to 0.0-100.0 scale
                if (rawStab > 0.0F && rawStab <= 1.0F) rawStab *= 100.0F;
                if (rawRes > 0.0F && rawRes <= 1.0F) rawRes *= 100.0F;

                boolean basePlaced = regionTag.getBoolean("base_placed");
                data.regions.put(regionTag.getLong(REGION_TAG), new RegionState(
                        faction,
                        Math.clamp(rawStab, 0.0F, 100.0F),
                        Math.clamp(rawRes, 0.0F, 100.0F),
                        baseType,
                        clusterId,
                        baseAnchor,
                        basePlaced,
                        playerFactionId));
            } else {
                data.regions.put(regionTag.getLong(REGION_TAG), new RegionState(
                        Faction.UNCLAIMED, 0.0F, 0.0F, BaseType.NONE, 0L, null, false, null));
            }
        }

        ListTag subRegionsTag = tag.getList(SUB_REGIONS_TAG, Tag.TAG_COMPOUND);
        for (int index = 0; index < subRegionsTag.size(); index++) {
            CompoundTag subTag = subRegionsTag.getCompound(index);
            long regionId = subTag.getLong(REGION_TAG);
            int subX = subTag.getInt(SUB_X_TAG);
            int subZ = subTag.getInt(SUB_Z_TAG);
            Faction faction = Faction.byId(subTag.getInt(FACTION_TAG));
            float rawStab = subTag.getFloat(STABILITY_TAG);
            long clusterId = subTag.contains("cluster_id", Tag.TAG_LONG) ? subTag.getLong("cluster_id") : 0L;
            UUID playerFactionId = subTag.hasUUID("player_faction_id") ? subTag.getUUID("player_faction_id") : null;

            if (rawStab > 0.0F && rawStab <= 1.0F) rawStab *= 100.0F;

            float stability = Math.clamp(rawStab, 0.0F, 100.0F);
            boolean underSiege = subTag.getBoolean(SIEGE_TAG);

            long subKey = subRegionKeyFromRegionId(regionId, subX, subZ);
            data.subRegions.put(subKey, new SubRegionState(faction, stability, underSiege, clusterId, playerFactionId));
        }

        ListTag siegesTag = tag.getList(SIEGES_TAG, Tag.TAG_COMPOUND);
        for (int index = 0; index < siegesTag.size(); index++) {
            CompoundTag sTag = siegesTag.getCompound(index);
            long targetId = sTag.getLong("target_id");
            Faction attacker = Faction.byId(sTag.getInt("attacker_id"));
            ListTag sourcesTag = sTag.getList("sources", Tag.TAG_COMPOUND);
            List<SourcePos> sources = new ArrayList<>();
            for (int sIndex = 0; sIndex < sourcesTag.size(); sIndex++) {
                CompoundTag srcTag = sourcesTag.getCompound(sIndex);
                sources.add(new SourcePos(srcTag.getInt("src_x"), srcTag.getInt("src_z")));
            }

            long durationTicks;
            if (sTag.contains("duration_ticks", Tag.TAG_LONG)) {
                durationTicks = sTag.getLong("duration_ticks");
            } else {
                durationTicks = 12000L; // 10 minutes fallback baseline
            }

            int activeSubRegionsMask = sTag.contains("active_sub_regions_mask", Tag.TAG_INT)
                    ? sTag.getInt("active_sub_regions_mask")
                    : 0xF;

            long attackerClusterId = sTag.contains("attacker_cluster_id", Tag.TAG_LONG)
                    ? sTag.getLong("attacker_cluster_id")
                    : 0L;

            UUID attackerPlayerFactionId = sTag.hasUUID("attacker_pf_id") ? sTag.getUUID("attacker_pf_id") : null;
            UUID defenderPlayerFactionId = sTag.hasUUID("defender_pf_id") ? sTag.getUUID("defender_pf_id") : null;
            float attackerProgress = sTag.getFloat("attacker_progress");
            float defenderProgress = sTag.getFloat("defender_progress");
            boolean isFieldBattle = sTag.getBoolean("is_field_battle");

            data.activeSieges.put(targetId, new SiegeCampaign(
                    attacker,
                    sTag.getInt("tgt_rx"), sTag.getInt("tgt_rz"),
                    sources,
                    sTag.getBoolean("encircled"),
                    sTag.getLong("start_tick"),
                    durationTicks,
                    activeSubRegionsMask,
                    attackerClusterId,
                    attackerPlayerFactionId,
                    defenderPlayerFactionId,
                    attackerProgress,
                    defenderProgress,
                    isFieldBattle
            ));
        }

        ListTag reinfTag = tag.getList("reinforcements", Tag.TAG_COMPOUND);
        for (int index = 0; index < reinfTag.size(); index++) {
            CompoundTag rTag = reinfTag.getCompound(index);
            long regId = rTag.getLong("region_id");
            long salt = rTag.contains("salt", Tag.TAG_LONG) ? rTag.getLong("salt") :
                    ((rTag.getLong("start_tick") * 31L) ^ ((long) rTag.getInt("rx") * 10007L) ^ ((long) rTag.getInt("rz") * 20011L) ^ 0xFEEDFACECAFEL);
            data.activeReinforcements.put(regId, new ReinforcementState(
                    rTag.getInt("rx"),
                    rTag.getInt("rz"),
                    Faction.byId(rTag.getInt("owner_id")),
                    rTag.getFloat("orig_stab"),
                    rTag.getFloat("orig_res"),
                    rTag.getLong("start_tick"),
                    rTag.getLong("duration_ticks"),
                    salt
            ));
        }

        ListTag logsTag = tag.getList(LOGS_TAG, Tag.TAG_STRING);
        for (int index = 0; index < logsTag.size(); index++) {
            data.warfrontLogs.add(logsTag.getString(index));
        }

        ListTag visitedTag = tag.getList("visited_regions", Tag.TAG_LONG);
        for (int index = 0; index < visitedTag.size(); index++) {
            if (visitedTag.get(index) instanceof net.minecraft.nbt.LongTag longTag) {
                data.visitedRegions.add(longTag.getAsLong());
            }
        }

        if (tag.contains("player_visited_regions", Tag.TAG_LIST)) {
            ListTag pVisitedList = tag.getList("player_visited_regions", Tag.TAG_COMPOUND);
            for (int i = 0; i < pVisitedList.size(); i++) {
                CompoundTag pTag = pVisitedList.getCompound(i);
                if (pTag.hasUUID("player_uuid")) {
                    UUID pUuid = pTag.getUUID("player_uuid");
                    Set<Long> set = new HashSet<>();
                    ListTag keysTag = pTag.getList("regions", Tag.TAG_LONG);
                    for (int j = 0; j < keysTag.size(); j++) {
                        if (keysTag.get(j) instanceof net.minecraft.nbt.LongTag lTag) {
                            set.add(lTag.getAsLong());
                        }
                    }
                    data.playerVisitedRegions.put(pUuid, set);
                }
            }
        }

        ListTag retTag = tag.getList("zombie_retaliation", Tag.TAG_COMPOUND);
        for (int index = 0; index < retTag.size(); index++) {
            CompoundTag rTag = retTag.getCompound(index);
            data.zombieRetaliationWeights.put(rTag.getLong("region_id"), rTag.getInt("weight"));
        }

        if (tag.contains("active_campaign_missions", Tag.TAG_LIST)) {
            ListTag activeMissionsTag = tag.getList("active_campaign_missions", Tag.TAG_COMPOUND);
            Map<Long, Map<Integer, com.warfront.mission.ActiveCampaignMissionManager.ActiveSubRegionProgress>> loadedMap = new HashMap<>();
            for (int i = 0; i < activeMissionsTag.size(); i++) {
                CompoundTag regTag = activeMissionsTag.getCompound(i);
                long regKey = regTag.getLong("region_key");
                ListTag subList = regTag.getList("sub_missions", Tag.TAG_COMPOUND);
                Map<Integer, com.warfront.mission.ActiveCampaignMissionManager.ActiveSubRegionProgress> subMap = new HashMap<>();
                for (int j = 0; j < subList.size(); j++) {
                    com.warfront.mission.ActiveCampaignMissionManager.ActiveSubRegionProgress p =
                            com.warfront.mission.ActiveCampaignMissionManager.ActiveSubRegionProgress.fromCompoundTag(subList.getCompound(j));
                    if (p != null) {
                        int bit = p.subZ() * 2 + p.subX();
                        subMap.put(bit, p);
                    }
                }
                if (!subMap.isEmpty()) {
                    loadedMap.put(regKey, subMap);
                }
            }
            com.warfront.mission.ActiveCampaignMissionManager.loadCampaigns(loadedMap);
        }

        if (tag.contains("pending_salvage_sites", Tag.TAG_LIST)) {
            com.warfront.mission.site.PendingSalvageManager.load(tag.getList("pending_salvage_sites", Tag.TAG_COMPOUND));
        }

        if (tag.contains("player_constructions", Tag.TAG_COMPOUND)) {
            com.warfront.claim.PlayerConstructionTracker.getInstance().load(tag.getCompound("player_constructions"));
        }

        if (tag.contains("subregion_bridges", Tag.TAG_LIST)) {
            ListTag bridgesTag = tag.getList("subregion_bridges", Tag.TAG_COMPOUND);
            for (int i = 0; i < bridgesTag.size(); i++) {
                CompoundTag bTag = bridgesTag.getCompound(i);
                try {
                    com.warfront.region.bridge.SubregionBridge bridge = com.warfront.region.bridge.SubregionBridge.fromCompoundTag(bTag);
                    data.subregionBridges.put(bridge.subKey(), bridge);
                    data.evaluatedBridgeSubregions.add(bridge.subKey());
                } catch (Exception e) {
                    Warfront.LOGGER.warn("[Warfront] Failed to deserialize bridge tag: {}", bTag, e);
                }
            }
        }

        if (tag.contains("evaluated_bridge_subregions", Tag.TAG_LONG_ARRAY)) {
            long[] evalArray = tag.getLongArray("evaluated_bridge_subregions");
            for (long k : evalArray) {
                data.evaluatedBridgeSubregions.add(k);
            }
        }

        if (tag.contains("cluster_armies", Tag.TAG_LIST)) {
            ListTag armiesTag = tag.getList("cluster_armies", Tag.TAG_COMPOUND);
            for (int i = 0; i < armiesTag.size(); i++) {
                try {
                    com.warfront.region.army.ClusterArmy army = com.warfront.region.army.ClusterArmy.fromCompoundTag(armiesTag.getCompound(i));
                    data.clusterArmiesByHq.put(army.parentHqKey(), army);
                    data.clusterArmiesByPos.put(army.currentRegionKey(), army);
                    data.initializedHqArmyKeys.add(army.parentHqKey());
                } catch (Exception e) {
                    Warfront.LOGGER.warn("[Warfront] Failed to deserialize cluster army tag", e);
                }
            }
        }

        if (tag.contains("initialized_hq_army_keys", Tag.TAG_LONG_ARRAY)) {
            long[] initHqArray = tag.getLongArray("initialized_hq_army_keys");
            for (long k : initHqArray) {
                data.initializedHqArmyKeys.add(k);
            }
        }

        if (tag.hasUUID("world_owner_uuid")) {
            data.worldOwnerUuid = tag.getUUID("world_owner_uuid");
        }
        if (tag.contains("last_owner_chunk_x", Tag.TAG_INT) && tag.contains("last_owner_chunk_z", Tag.TAG_INT)) {
            data.lastOwnerChunkX = tag.getInt("last_owner_chunk_x");
            data.lastOwnerChunkZ = tag.getInt("last_owner_chunk_z");
        }

        data.migrateLegacyClusterIds();

        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag regionsTag = new ListTag();
        for (Map.Entry<Long, RegionState> entry : regions.entrySet()) {
            CompoundTag regionTag = new CompoundTag();
            regionTag.putLong(REGION_TAG, entry.getKey());
            regionTag.putInt(FACTION_TAG, entry.getValue().owner().id());
            regionTag.putFloat(STABILITY_TAG, entry.getValue().stability());
            regionTag.putFloat(RESISTANCE_TAG, entry.getValue().resistance());
            regionTag.putInt(BASE_TYPE_TAG, entry.getValue().baseType().id());
            regionTag.putLong("cluster_id", entry.getValue().clusterId());
            if (entry.getValue().baseAnchor() != null) {
                regionTag.putInt("base_anchor_x", entry.getValue().baseAnchor().getX());
                regionTag.putInt("base_anchor_y", entry.getValue().baseAnchor().getY());
                regionTag.putInt("base_anchor_z", entry.getValue().baseAnchor().getZ());
            }
            if (entry.getValue().basePlaced()) {
                regionTag.putBoolean("base_placed", true);
            }
            if (entry.getValue().playerFactionId() != null) {
                regionTag.putUUID("player_faction_id", entry.getValue().playerFactionId());
            }
            regionsTag.add(regionTag);
        }
        tag.put(REGIONS_TAG, regionsTag);

        ListTag subRegionsTag = new ListTag();
        for (Map.Entry<Long, SubRegionState> entry : subRegions.entrySet()) {
            CompoundTag subTag = new CompoundTag();
            long subKey = entry.getKey();
            long regionId = subKey >> 2;
            int subX = (int) (subKey & 1);
            int subZ = (int) ((subKey >> 1) & 1);

            subTag.putLong(REGION_TAG, regionId);
            subTag.putInt(SUB_X_TAG, subX);
            subTag.putInt(SUB_Z_TAG, subZ);
            subTag.putInt(FACTION_TAG, entry.getValue().owner().id());
            subTag.putFloat(STABILITY_TAG, entry.getValue().stability());
            subTag.putBoolean(SIEGE_TAG, entry.getValue().underSiege());
            subTag.putLong("cluster_id", entry.getValue().clusterId());
            if (entry.getValue().playerFactionId() != null) {
                subTag.putUUID("player_faction_id", entry.getValue().playerFactionId());
            }
            subRegionsTag.add(subTag);
        }
        tag.put(SUB_REGIONS_TAG, subRegionsTag);

        ListTag siegesTag = new ListTag();
        for (Map.Entry<Long, SiegeCampaign> entry : activeSieges.entrySet()) {
            CompoundTag sTag = new CompoundTag();
            SiegeCampaign sc = entry.getValue();
            sTag.putLong("target_id", entry.getKey());
            sTag.putInt("attacker_id", sc.attacker().id());
            sTag.putInt("tgt_rx", sc.targetRegionX());
            sTag.putInt("tgt_rz", sc.targetRegionZ());
            sTag.putBoolean("encircled", sc.encircled());
            sTag.putLong("start_tick", sc.startTick());
            sTag.putLong("duration_ticks", sc.durationTicks());
            sTag.putInt("active_sub_regions_mask", sc.activeSubRegionsMask());
            sTag.putLong("attacker_cluster_id", sc.attackerClusterId());
            if (sc.attackerPlayerFactionId() != null) {
                sTag.putUUID("attacker_pf_id", sc.attackerPlayerFactionId());
            }
            if (sc.defenderPlayerFactionId() != null) {
                sTag.putUUID("defender_pf_id", sc.defenderPlayerFactionId());
            }
            sTag.putFloat("attacker_progress", sc.attackerProgress());
            sTag.putFloat("defender_progress", sc.defenderProgress());
            sTag.putBoolean("is_field_battle", sc.isFieldBattle());

            ListTag sourcesTag = new ListTag();
            for (SourcePos src : sc.sources()) {
                CompoundTag srcTag = new CompoundTag();
                srcTag.putInt("src_x", src.x());
                srcTag.putInt("src_z", src.z());
                sourcesTag.add(srcTag);
            }
            sTag.put("sources", sourcesTag);

            siegesTag.add(sTag);
        }
        tag.put(SIEGES_TAG, siegesTag);

        ListTag reinfTag = new ListTag();
        for (Map.Entry<Long, ReinforcementState> entry : activeReinforcements.entrySet()) {
            CompoundTag rTag = new CompoundTag();
            ReinforcementState rs = entry.getValue();
            rTag.putLong("region_id", entry.getKey());
            rTag.putInt("rx", rs.regionX());
            rTag.putInt("rz", rs.regionZ());
            rTag.putInt("owner_id", rs.owner().id());
            rTag.putFloat("orig_stab", rs.originalStability());
            rTag.putFloat("orig_res", rs.originalResistance());
            rTag.putLong("start_tick", rs.startTick());
            rTag.putLong("duration_ticks", rs.durationTicks());
            rTag.putLong("salt", rs.salt());
            reinfTag.add(rTag);
        }
        tag.put("reinforcements", reinfTag);

        ListTag logsTag = new ListTag();
        for (String logMsg : warfrontLogs) {
            logsTag.add(StringTag.valueOf(logMsg));
        }
        tag.put(LOGS_TAG, logsTag);

        ListTag visitedTag = new ListTag();
        for (long key : visitedRegions) {
            visitedTag.add(net.minecraft.nbt.LongTag.valueOf(key));
        }
        tag.put("visited_regions", visitedTag);

        ListTag playerVisitedTag = new ListTag();
        for (Map.Entry<UUID, Set<Long>> entry : playerVisitedRegions.entrySet()) {
            CompoundTag pTag = new CompoundTag();
            pTag.putUUID("player_uuid", entry.getKey());
            ListTag keysTag = new ListTag();
            for (long key : entry.getValue()) {
                keysTag.add(net.minecraft.nbt.LongTag.valueOf(key));
            }
            pTag.put("regions", keysTag);
            playerVisitedTag.add(pTag);
        }
        tag.put("player_visited_regions", playerVisitedTag);

        ListTag retTag = new ListTag();
        for (Map.Entry<Long, Integer> entry : zombieRetaliationWeights.entrySet()) {
            CompoundTag rTag = new CompoundTag();
            rTag.putLong("region_id", entry.getKey());
            rTag.putInt("weight", entry.getValue());
            retTag.add(rTag);
        }
        tag.put("zombie_retaliation", retTag);

        ListTag activeMissionsTag = new ListTag();
        for (Map.Entry<Long, Map<Integer, com.warfront.mission.ActiveCampaignMissionManager.ActiveSubRegionProgress>> regEntry :
                com.warfront.mission.ActiveCampaignMissionManager.getAllActiveMissions().entrySet()) {
            CompoundTag regTag = new CompoundTag();
            regTag.putLong("region_key", regEntry.getKey());
            ListTag subList = new ListTag();
            for (com.warfront.mission.ActiveCampaignMissionManager.ActiveSubRegionProgress progress : regEntry.getValue().values()) {
                subList.add(progress.toCompoundTag());
            }
            regTag.put("sub_missions", subList);
            activeMissionsTag.add(regTag);
        }
        tag.put("active_campaign_missions", activeMissionsTag);

        tag.put("pending_salvage_sites", com.warfront.mission.site.PendingSalvageManager.save());

        tag.put("player_constructions", com.warfront.claim.PlayerConstructionTracker.getInstance().save(new CompoundTag()));

        ListTag bridgesTag = new ListTag();
        for (com.warfront.region.bridge.SubregionBridge bridge : subregionBridges.values()) {
            bridgesTag.add(bridge.toCompoundTag());
        }
        tag.put("subregion_bridges", bridgesTag);

        long[] evalArray = evaluatedBridgeSubregions.stream().mapToLong(Long::longValue).toArray();
        tag.putLongArray("evaluated_bridge_subregions", evalArray);

        ListTag armiesTag = new ListTag();
        for (com.warfront.region.army.ClusterArmy army : clusterArmiesByHq.values()) {
            armiesTag.add(army.toCompoundTag());
        }
        tag.put("cluster_armies", armiesTag);

        long[] initHqArray = initializedHqArmyKeys.stream().mapToLong(Long::longValue).toArray();
        tag.putLongArray("initialized_hq_army_keys", initHqArray);

        if (worldOwnerUuid != null) {
            tag.putUUID("world_owner_uuid", worldOwnerUuid);
        }
        if (lastOwnerChunkX != Integer.MIN_VALUE && lastOwnerChunkZ != Integer.MIN_VALUE) {
            tag.putInt("last_owner_chunk_x", lastOwnerChunkX);
            tag.putInt("last_owner_chunk_z", lastOwnerChunkZ);
        }

        return tag;
    }

    public com.warfront.region.bridge.SubregionBridge getSubregionBridge(long subKey) {
        return subregionBridges.get(subKey);
    }

    public boolean hasEvaluatedBridge(long subKey) {
        return evaluatedBridgeSubregions.contains(subKey);
    }

    public void recordBridge(com.warfront.region.bridge.SubregionBridge bridge) {
        if (bridge != null) {
            subregionBridges.put(bridge.subKey(), bridge);
            evaluatedBridgeSubregions.add(bridge.subKey());
            setDirty();
        }
    }

    public void recordNoBridge(long subKey) {
        evaluatedBridgeSubregions.add(subKey);
        setDirty();
    }

    public boolean isHqArmyInitialized(long hqKey) {
        return initializedHqArmyKeys.contains(hqKey);
    }

    public void markHqArmyInitialized(long hqKey) {
        if (initializedHqArmyKeys.add(hqKey)) {
            setDirty();
        }
    }

    public com.warfront.region.army.ClusterArmy getArmyAt(int regionX, int regionZ) {
        return clusterArmiesByPos.get(ChunkPos.asLong(regionX, regionZ));
    }

    public boolean hasArmyAt(int regionX, int regionZ) {
        return clusterArmiesByPos.containsKey(ChunkPos.asLong(regionX, regionZ));
    }

    public com.warfront.region.army.ClusterArmy getArmyByHq(long hqKey) {
        return clusterArmiesByHq.get(hqKey);
    }

    public java.util.Collection<com.warfront.region.army.ClusterArmy> getAllClusterArmies() {
        return clusterArmiesByHq.values();
    }

    public void putClusterArmy(com.warfront.region.army.ClusterArmy army) {
        if (army == null) return;
        com.warfront.region.army.ClusterArmy old = clusterArmiesByHq.put(army.parentHqKey(), army);
        if (old != null) {
            clusterArmiesByPos.remove(old.currentRegionKey());
        }
        clusterArmiesByPos.put(army.currentRegionKey(), army);
        initializedHqArmyKeys.add(army.parentHqKey());
        setDirty();
    }

    public void removeClusterArmy(long parentHqKey) {
        com.warfront.region.army.ClusterArmy removed = clusterArmiesByHq.remove(parentHqKey);
        if (removed != null) {
            clusterArmiesByPos.remove(removed.currentRegionKey());
            setDirty();
        }
    }

    public float calculateArmyStatBoost(int regionX, int regionZ, Faction owner) {
        if (owner == null || !owner.isAI()) {
            return 0.0F;
        }
        com.warfront.region.army.ClusterArmy army = getArmyAt(regionX, regionZ);
        if (army == null || army.faction() != owner) {
            return 0.0F;
        }
        if (!army.hqDestroyed()) {
            RegionState hqState = getRawOrSavedRegionState(army.parentHqX(), army.parentHqZ());
            if (hqState.owner() != owner || hqState.baseType() != BaseType.HEADQUARTERS) {
                com.warfront.region.army.ClusterArmy updated = army.withHqDestroyed(true);
                putClusterArmy(updated);
                return updated.getStatBoost();
            }
        }
        return army.getStatBoost();
    }

    public boolean isRegionVisited(int regionX, int regionZ) {
        return visitedRegions.contains(ChunkPos.asLong(regionX, regionZ));
    }

    public void unlock3x3Around(int centerRegionX, int centerRegionZ) {
        boolean changed = false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long key = ChunkPos.asLong(centerRegionX + dx, centerRegionZ + dz);
                if (visitedRegions.add(key)) {
                    changed = true;
                }
            }
        }
        if (changed) {
            setDirty();
        }
    }

    public void unlock3x3AroundForPlayer(UUID playerUUID, int centerRegionX, int centerRegionZ) {
        if (playerUUID == null) {
            unlock3x3Around(centerRegionX, centerRegionZ);
            return;
        }
        boolean changed = false;
        Set<Long> set = playerVisitedRegions.computeIfAbsent(playerUUID, k -> new HashSet<>());
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long key = ChunkPos.asLong(centerRegionX + dx, centerRegionZ + dz);
                if (set.add(key)) {
                    changed = true;
                }
                visitedRegions.add(key);
            }
        }
        if (changed) {
            setDirty();
        }
    }

    public boolean isRegionVisitedForPlayer(ServerLevel level, UUID playerUUID, int regionX, int regionZ) {
        long key = ChunkPos.asLong(regionX, regionZ);
        if (playerUUID == null) {
            return visitedRegions.contains(key);
        }
        Set<Long> playerSet = playerVisitedRegions.get(playerUUID);
        if (playerSet != null && playerSet.contains(key)) {
            return true;
        }
        if (level != null) {
            com.warfront.faction.PlayerFaction pf = com.warfront.faction.PlayerFactionData.get(level).getFactionByPlayer(playerUUID);
            if (pf != null) {
                for (UUID memberUUID : pf.getMembers().keySet()) {
                    if (memberUUID.equals(playerUUID)) continue;
                    Set<Long> memberSet = playerVisitedRegions.get(memberUUID);
                    if (memberSet != null && memberSet.contains(key)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public void addLog(ServerLevel level, String message) {
        if (message != null && !message.isBlank()) {
            warfrontLogs.add(message);
            while (warfrontLogs.size() > 30) {
                warfrontLogs.remove(0);
            }
            if (level != null) {
                WarfrontWorldLogger.logEvent(level, message);
            }
            setDirty();
        }
    }

    public static void broadcastTitle(ServerLevel level, Component title, Component subtitle) {
        if (level == null || level.getServer() == null) return;
        net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket animPacket =
                new net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket(5, 30, 5); // 30 ticks = 1.5 seconds
        net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket titlePacket =
                new net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket(title);
        net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket subtitlePacket =
                (subtitle != null) ? new net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket(subtitle) : null;

        for (net.minecraft.server.level.ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
            if (player.level() == level) {
                player.connection.send(animPacket);
                player.connection.send(titlePacket);
                if (subtitlePacket != null) {
                    player.connection.send(subtitlePacket);
                }
            }
        }
    }

    public void addLog(String message) {
        addLog(null, message);
    }

    public List<String> getWarfrontLogs() {
        return new ArrayList<>(warfrontLogs);
    }

    public List<Region> getRegionsOwnedBy(Faction faction) {
        List<Region> list = new ArrayList<>();
        for (Map.Entry<Long, RegionState> entry : regions.entrySet()) {
            if (entry.getValue().owner() == faction) {
                long key = entry.getKey();
                int rx = ChunkPos.getX(key);
                int rz = ChunkPos.getZ(key);
                RegionState s = entry.getValue();
                list.add(new Region(rx, rz, faction, s.stability(), s.resistance(), s.baseType(), s.clusterId(), s.baseAnchor(), s.basePlaced(), s.playerFactionId()));
            }
        }
        return list;
    }

    public List<Region> getRegionsOwnedBy(UUID playerFactionId) {
        List<Region> list = new ArrayList<>();
        if (playerFactionId == null) return list;
        for (Map.Entry<Long, RegionState> entry : regions.entrySet()) {
            if (playerFactionId.equals(entry.getValue().playerFactionId())) {
                long key = entry.getKey();
                int rx = ChunkPos.getX(key);
                int rz = ChunkPos.getZ(key);
                RegionState s = entry.getValue();
                list.add(new Region(rx, rz, s.owner(), s.stability(), s.resistance(), s.baseType(), s.clusterId(), s.baseAnchor(), s.basePlaced(), s.playerFactionId()));
            }
        }
        return list;
    }

    public void addZombieRetaliation(int regionX, int regionZ, int boost) {
        long key = ChunkPos.asLong(regionX, regionZ);
        int current = zombieRetaliationWeights.getOrDefault(key, 0);
        zombieRetaliationWeights.put(key, Math.min(10, current + boost));
        setDirty();
    }

    public int getZombieRetaliation(int regionX, int regionZ) {
        return zombieRetaliationWeights.getOrDefault(ChunkPos.asLong(regionX, regionZ), 0);
    }

    public void decayZombieRetaliation() {
        if (zombieRetaliationWeights.isEmpty()) return;
        boolean changed = false;
        java.util.Iterator<Map.Entry<Long, Integer>> iterator = zombieRetaliationWeights.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, Integer> entry = iterator.next();
            int val = entry.getValue() - 1;
            if (val <= 0) {
                iterator.remove();
            } else {
                entry.setValue(val);
            }
            changed = true;
        }
        if (changed) {
            setDirty();
        }
    }

    public Map<Long, SiegeCampaign> getActiveSieges() {
        return activeSieges;
    }

    public SiegeCampaign getSiege(int regionX, int regionZ) {
        return activeSieges.get(ChunkPos.asLong(regionX, regionZ));
    }

    public Region regionAt(BlockPos position) {
        return regionAt(Math.floorDiv(position.getX(), REGION_SIZE_BLOCKS), Math.floorDiv(position.getZ(), REGION_SIZE_BLOCKS));
    }

    public RegionState getSavedRegionState(int regionX, int regionZ) {
        return regions.get(ChunkPos.asLong(regionX, regionZ));
    }

    public Region regionAt(int regionX, int regionZ) {
        long key = ChunkPos.asLong(regionX, regionZ);
        RegionState state = regions.get(key);
        if (state == null) {
            state = ProceduralRegionGenerator.getInstance().generateRegion(this.level, worldSeed, regionX, regionZ);
        } else if (state.baseType() != BaseType.NONE && state.baseAnchor() == null) {
            // Lazy migration for legacy saved regions lacking stored base anchor
            BlockPos resolved = ProceduralRegionGenerator.getInstance()
                    .findPhysicalBaseAnchor(this.level, worldSeed, regionX, regionZ, state.baseType()).orElse(null);
            if (resolved != null) {
                state = new RegionState(state.owner(), state.stability(), state.resistance(), state.baseType(), state.clusterId(), resolved, state.basePlaced(), state.playerFactionId());
                regions.put(key, state);
                setDirty();
            }
        }
        return new Region(regionX, regionZ, state.owner(), state.stability(), state.resistance(), state.baseType(), state.clusterId(), state.baseAnchor(), state.basePlaced(), state.playerFactionId());
    }

    public boolean isBasePlaced(int regionX, int regionZ) {
        long key = ChunkPos.asLong(regionX, regionZ);
        RegionState state = regions.get(key);
        return state != null && state.basePlaced();
    }

    /**
     * Returns a list of all regions where a persistent base structure has been placed in the world.
     */
    public List<Region> getAllPlacedBaseRegions() {
        List<Region> list = new ArrayList<>();
        for (Map.Entry<Long, RegionState> entry : regions.entrySet()) {
            RegionState state = entry.getValue();
            if (state.basePlaced() && state.baseType() != BaseType.NONE && state.baseAnchor() != null) {
                long key = entry.getKey();
                int rx = ChunkPos.getX(key);
                int rz = ChunkPos.getZ(key);
                list.add(new Region(rx, rz, state.owner(), state.stability(), state.resistance(), state.baseType(), state.clusterId(), state.baseAnchor(), state.basePlaced(), state.playerFactionId()));
            }
        }
        return list;
    }

    public void markBasePlaced(int regionX, int regionZ) {
        setBasePlaced(regionX, regionZ, true, null);
    }

    public void markBasePlaced(int regionX, int regionZ, BlockPos actualAnchor) {
        setBasePlaced(regionX, regionZ, true, actualAnchor);
    }

    public void setBasePlaced(int regionX, int regionZ, boolean placed) {
        setBasePlaced(regionX, regionZ, placed, null);
    }

    public void setBasePlaced(int regionX, int regionZ, boolean placed, BlockPos actualAnchor) {
        long key = ChunkPos.asLong(regionX, regionZ);
        RegionState state = regions.get(key);
        BlockPos anchorToUse = actualAnchor != null ? actualAnchor : (state != null ? state.baseAnchor() : null);
        if (state == null) {
            Region reg = regionAt(regionX, regionZ);
            if (anchorToUse == null) anchorToUse = reg.baseAnchor();
            state = new RegionState(reg.owner(), reg.stability(), reg.resistance(), reg.baseType(), reg.clusterId(), anchorToUse, placed, reg.playerFactionId());
        } else {
            state = new RegionState(state.owner(), state.stability(), state.resistance(), state.baseType(), state.clusterId(), anchorToUse, placed, state.playerFactionId());
        }
        regions.put(key, state);
        setDirty();
    }

    public SubRegionState subRegionAt(BlockPos position) {
        int chunkX = Math.floorDiv(position.getX(), 16);
        int chunkZ = Math.floorDiv(position.getZ(), 16);
        SubRegionPos pos = SubRegionPos.fromChunk(chunkX, chunkZ);
        return subRegionAt(pos.regionX(), pos.regionZ(), pos.subX(), pos.subZ());
    }

    public SubRegionState subRegionAt(int regionX, int regionZ, int subX, int subZ) {
        long key = subRegionKey(regionX, regionZ, subX, subZ);
        SubRegionState saved = subRegions.get(key);
        if (saved != null) {
            return saved;
        }

        // Fallback to base region state without calculating strength
        RegionState state = getSavedRegionState(regionX, regionZ);
        if (state == null) {
            ServerLevel targetLevel = (this.level != null) ? this.level : null;
            long seed = (targetLevel != null) ? targetLevel.getSeed() : 0L;
            state = com.warfront.region.generator.ProceduralRegionGenerator.getInstance().generateRawRegionState(targetLevel, seed, regionX, regionZ);
        }
        return new SubRegionState(state.owner(), state.stability(), false, state.clusterId(), state.playerFactionId());
    }

    /**
     * Returns a 4-bit mask (bit = sz*2+sx) where each bit is set if the
     * sub-region is SECURED (owned by HUMANITY in enemy territory, or not under siege in friendly territory).
     */
    public int computeSecuredMask(int regionX, int regionZ, UUID playerFactionId) {
        int mask = 0;
        Region region = regionAt(regionX, regionZ);
        SiegeCampaign siege = getActiveSieges().get(ChunkPos.asLong(regionX, regionZ));
        boolean isDefenseSiege = (siege != null && siege.attacker() != Faction.HUMANITY);

        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                SubRegionState subState = subRegionAt(regionX, regionZ, sx, sz);
                if (region.owner() == Faction.HUMANITY) {
                    if (!isDefenseSiege) {
                        mask |= (1 << bit);
                    }
                } else {
                    if (subState.owner() == Faction.HUMANITY && (playerFactionId == null || playerFactionId.equals(subState.playerFactionId()))) {
                        mask |= (1 << bit);
                    }
                }
            }
        }
        return mask;
    }

    public int computeSecuredMask(int regionX, int regionZ) {
        return computeSecuredMask(regionX, regionZ, null);
    }

    public int computeConqueredMask(int regionX, int regionZ, UUID playerFactionId) {
        return computeSecuredMask(regionX, regionZ, playerFactionId);
    }

    public int computeConqueredMask(int regionX, int regionZ) {
        return computeSecuredMask(regionX, regionZ, null);
    }

    /**
     * A region is reachable by playerFactionId if:
     * 1. It is owned by playerFactionId (defendable if under siege, or friendly).
     * 2. It is already under siege with playerFactionId as the active attacker.
     * 3. At least one of its 4 cardinal neighboring regions (N/S/E/W) is owned by playerFactionId.
     */
    public boolean isRegionReachable(int regionX, int regionZ, UUID playerFactionId) {
        if (playerFactionId == null) {
            return false;
        }
        Region region = regionAt(regionX, regionZ);
        if (region.owner() == Faction.HUMANITY && playerFactionId.equals(region.playerFactionId())) {
            return true;
        }
        SiegeCampaign activeSiege = activeSieges.get(ChunkPos.asLong(regionX, regionZ));
        if (activeSiege != null && playerFactionId.equals(activeSiege.attackerPlayerFactionId())) {
            return true;
        }
        if (activeSiege != null && playerFactionId.equals(activeSiege.defenderPlayerFactionId())) {
            return true;
        }
        int[] dx = {0,  0, -1, 1};
        int[] dz = {-1, 1,  0, 0};
        for (int i = 0; i < 4; i++) {
            Region neighbor = regionAt(regionX + dx[i], regionZ + dz[i]);
            if (neighbor.owner() == Faction.HUMANITY && playerFactionId.equals(neighbor.playerFactionId())) {
                return true;
            }
        }
        return false;
    }

    public boolean isRegionReachable(int regionX, int regionZ) {
        return isRegionReachable(regionX, regionZ, (UUID) null);
    }

    /**
     * Returns a 4-bit mask (bit = sz*2+sx) where each bit is set if the
     * corresponding sub-region of (regionX, regionZ) is reachable.
     */
    public int computeReachableMask(int regionX, int regionZ, UUID playerFactionId) {
        Region region = regionAt(regionX, regionZ);
        int securedMask = computeSecuredMask(regionX, regionZ, playerFactionId);

        if (region.owner() == Faction.HUMANITY && (playerFactionId == null || playerFactionId.equals(region.playerFactionId()))) {
            // Defense mission: all sub-regions under siege (not yet secured) are reachable at all times
            return 0xF & ~securedMask;
        }

        SiegeCampaign activeSiege = activeSieges.get(ChunkPos.asLong(regionX, regionZ));
        if (region.owner() == Faction.UNCLAIMED && activeSiege != null && activeSiege.attacker() != Faction.HUMANITY) {
            if (activeSiege.defenderPlayerFactionId() == null || (playerFactionId != null && playerFactionId.equals(activeSiege.defenderPlayerFactionId()))) {
                // Wilderness Incursion Defense: defenders can contest any sector under siege
                return 0xF & ~securedMask;
            }
        }

        // Attack mission: Pre-fetch external and internal neighbor ownership
        boolean westFriendly  = isNeighborFriendly(regionX - 1, regionZ, playerFactionId);
        boolean eastFriendly  = isNeighborFriendly(regionX + 1, regionZ, playerFactionId);
        boolean northFriendly = isNeighborFriendly(regionX, regionZ - 1, playerFactionId);
        boolean southFriendly = isNeighborFriendly(regionX, regionZ + 1, playerFactionId);

        boolean s00Friendly = isSubFriendly(regionX, regionZ, 0, 0, playerFactionId);
        boolean s10Friendly = isSubFriendly(regionX, regionZ, 1, 0, playerFactionId);
        boolean s01Friendly = isSubFriendly(regionX, regionZ, 0, 1, playerFactionId);
        boolean s11Friendly = isSubFriendly(regionX, regionZ, 1, 1, playerFactionId);

        int mask = 0;

        // Sub(0,0) bit 0: external=west,north  internal=Sub(1,0),Sub(0,1)
        if ((securedMask & (1 << 0)) == 0 && (westFriendly || northFriendly || s10Friendly || s01Friendly)) mask |= (1 << 0);
        // Sub(1,0) bit 1: external=east,north  internal=Sub(0,0),Sub(1,1)
        if ((securedMask & (1 << 1)) == 0 && (eastFriendly || northFriendly || s00Friendly || s11Friendly)) mask |= (1 << 1);
        // Sub(0,1) bit 2: external=west,south  internal=Sub(0,0),Sub(1,1)
        if ((securedMask & (1 << 2)) == 0 && (westFriendly || southFriendly || s00Friendly || s11Friendly)) mask |= (1 << 2);
        // Sub(1,1) bit 3: external=east,south  internal=Sub(1,0),Sub(0,1)
        if ((securedMask & (1 << 3)) == 0 && (eastFriendly || southFriendly || s10Friendly || s01Friendly)) mask |= (1 << 3);

        return mask;
    }

    private boolean isNeighborFriendly(int rx, int rz, UUID playerFactionId) {
        if (playerFactionId == null) return false;
        Region r = regionAt(rx, rz);
        return r.owner() == Faction.HUMANITY && playerFactionId.equals(r.playerFactionId());
    }

    private boolean isSubFriendly(int rx, int rz, int sx, int sz, UUID playerFactionId) {
        if (playerFactionId == null) return false;
        SubRegionState s = subRegionAt(rx, rz, sx, sz);
        return s.owner() == Faction.HUMANITY && playerFactionId.equals(s.playerFactionId());
    }

    public int computeReachableMask(int regionX, int regionZ) {
        return computeReachableMask(regionX, regionZ, null);
    }

    public void setSiege(int regionX, int regionZ, int subX, int subZ, boolean underSiege) {
        long key = subRegionKey(regionX, regionZ, subX, subZ);
        SubRegionState current = subRegionAt(regionX, regionZ, subX, subZ);
        subRegions.put(key, new SubRegionState(current.owner(), current.stability(), underSiege, current.clusterId()));
        setDirty();
    }

    public void setRegionSiege(int regionX, int regionZ, boolean underSiege) {
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                SubRegionState current = subRegionAt(regionX, regionZ, sx, sz);
                subRegions.put(subRegionKey(regionX, regionZ, sx, sz), new SubRegionState(current.owner(), current.stability(), underSiege, current.clusterId()));
            }
        }
        if (!underSiege) {
            activeSieges.remove(ChunkPos.asLong(regionX, regionZ));
        }
        setDirty();
    }

    public void setRegionSiegeWithCampaign(int targetX, int targetZ, SiegeCampaign campaign) {
        int mask = campaign.activeSubRegionsMask();
        RegionState targetRegion = getSavedRegionState(targetX, targetZ);
        if (targetRegion == null) {
            ServerLevel targetLevel = (this.level != null) ? this.level : null;
            long seed = (targetLevel != null) ? targetLevel.getSeed() : 0L;
            targetRegion = com.warfront.region.generator.ProceduralRegionGenerator.getInstance().generateRawRegionState(targetLevel, seed, targetX, targetZ);
        }
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                boolean isSubActive = (mask & (1 << bit)) != 0;
                SubRegionState current = subRegionAt(targetX, targetZ, sx, sz);
                // For Attack: never re-siege sub-regions already owned by HUMANITY
                // For Defense: set underSiege = true for active defense targets
                boolean siegeFlag;
                if (targetRegion.owner() == Faction.HUMANITY) {
                    siegeFlag = isSubActive || current.underSiege();
                } else {
                    siegeFlag = isSubActive && current.owner() != Faction.HUMANITY;
                }
                setSiege(targetX, targetZ, sx, sz, siegeFlag);
            }
        }
        activeSieges.put(ChunkPos.asLong(targetX, targetZ), campaign);
        setDirty();
    }

    public BaseType determineBaseTypeForConqueredRegion(int regionX, int regionZ, Faction faction) {
        return determineBaseTypeForConqueredRegion(this.level, regionX, regionZ, faction);
    }

    public BaseType determineBaseTypeForConqueredRegion(ServerLevel level, int regionX, int regionZ, Faction faction) {
        if (faction == Faction.UNCLAIMED) {
            return BaseType.NONE;
        }

        long startNano = System.nanoTime();
        ServerLevel targetLevel = (level != null) ? level : this.level;
        RegionState currentRegion = getRawOrSavedRegionStateForBaseDet(targetLevel, regionX, regionZ);
        long targetClusterId = currentRegion.clusterId();

        // Count nearby same-cluster regions owned by the conquering faction (MD <= 2)
        int sameClusterRegionCount = 0;
        boolean hasNearbyBaseInCluster = false;
        int radius = 2;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (Math.abs(dx) + Math.abs(dz) > radius) continue;

                int nx = regionX + dx;
                int nz = regionZ + dz;
                RegionState neighbor = getRawOrSavedRegionStateForBaseDet(targetLevel, nx, nz);

                if (neighbor.owner() == faction && (targetClusterId == 0L || neighbor.clusterId() == targetClusterId)) {
                    sameClusterRegionCount++;
                    if (dx != 0 || dz != 0) {
                        if (neighbor.baseType() == BaseType.OUTPOST || neighbor.baseType() == BaseType.HEADQUARTERS || neighbor.baseType() == BaseType.MEGA_BASE) {
                            hasNearbyBaseInCluster = true;
                        }
                    }
                }
            }
        }

        long elapsedMs = (System.nanoTime() - startNano) / 1_000_000L;
        com.warfront.Warfront.LOGGER.info("[PERF AI] Conquered base determination for Region ({}, {}) completed in {} ms (13 neighbor raw states evaluated, 0 strength calculations)",
                regionX, regionZ, elapsedMs);

        // Qualifies for an OUTPOST if cluster has established territory (>= 3 regions), no adjacent base in range,
        // and a suitable outpost anchor can be placed on dry land.
        if (sameClusterRegionCount >= 3 && !hasNearbyBaseInCluster) {
            long seed = (targetLevel != null) ? targetLevel.getSeed() : 0L;
            if (targetLevel == null || ProceduralRegionGenerator.getInstance()
                    .resolveBasePlacement(targetLevel, seed, regionX, regionZ, BaseType.OUTPOST).baseType() == BaseType.OUTPOST) {
                return BaseType.OUTPOST;
            }
        }

        return BaseType.NONE;
    }

    /**
     * Retrieves the authoritative physical base anchor (exact surface block position) for a region.
     * Returns Optional.empty() if the region has BaseType.NONE.
     * If the region has a physical base (BaseType != NONE), the stored anchor in RegionState is the invariant source of truth.
     * If unexpectedly missing, logs a critical error and returns Optional.empty() (never guesses or falls back to center).
     */
    public Optional<BlockPos> getPhysicalBaseAnchor(int regionX, int regionZ) {
        Region region = regionAt(regionX, regionZ);
        if (region == null || region.baseType() == BaseType.NONE) {
            return Optional.empty();
        }
        BlockPos anchor = region.baseAnchor();
        if (anchor != null) {
            return Optional.of(anchor);
        }

        // If the anchor is missing for a region with an active base tier, log an explicit invariant failure!
        com.warfront.Warfront.LOGGER.error("[BASE ANCHOR INVARIANT FAILURE] Region ({}, {}) has base type {} but no valid physical base anchor is stored in RegionState!",
                regionX, regionZ, region.baseType());
        return Optional.empty();
    }

    /**
     * Determines which subregion (0..3) contains the base anchor, or -1 if no base anchor exists.
     * Subregion index formula: (subZ << 1) | subX.
     */
    public int getBaseAnchorSubRegionIndex(int regionX, int regionZ) {
        Optional<BlockPos> anchorOpt = getPhysicalBaseAnchor(regionX, regionZ);
        if (anchorOpt.isEmpty()) {
            return -1;
        }
        BlockPos anchor = anchorOpt.get();
        int minX = regionX * REGION_SIZE_BLOCKS;
        int minZ = regionZ * REGION_SIZE_BLOCKS;
        int sx = (anchor.getX() - minX >= 64) ? 1 : 0;
        int sz = (anchor.getZ() - minZ >= 64) ? 1 : 0;
        return (sz << 1) | sx;
    }

    public RegionState getRawOrSavedRegionState(int rx, int rz) {
        return getRawOrSavedRegionStateForBaseDet(this.level, rx, rz);
    }

    private RegionState getRawOrSavedRegionStateForBaseDet(ServerLevel level, int rx, int rz) {
        RegionState saved = getSavedRegionState(rx, rz);
        if (saved != null) return saved;
        ServerLevel targetLevel = (level != null) ? level : this.level;
        long seed = (targetLevel != null) ? targetLevel.getSeed() : 0L;
        return com.warfront.region.generator.ProceduralRegionGenerator.getInstance().generateRawRegionState(targetLevel, seed, rx, rz);
    }

    /**
     * Calculates the domino collapse threshold for a region.
     *
     * Attack (Enemy owner): Based on enemy region effective stability (1–4 sectors needed to conquer).
     * Defense (Humanity owner / defending region): Based on AI attack strength and source vectors (1–4 sectors needed to repel).
     */
    public int calculateDominoThreshold(int regionX, int regionZ) {
        Region region = regionAt(regionX, regionZ);
        SiegeCampaign siege = getSiege(regionX, regionZ);

        if (region.owner() == Faction.HUMANITY || (siege != null && siege.attacker() != Faction.HUMANITY)) {
            // Defense calculation: based on AI attack strength
            if (siege == null) {
                return 2;
            }
            boolean armyAttacking = false;
            boolean intactArmyAttacking = false;
            if (siege.sources() != null) {
                for (SourcePos src : siege.sources()) {
                    com.warfront.region.army.ClusterArmy srcArmy = getArmyAt(src.x(), src.z());
                    if (srcArmy != null && srcArmy.faction() == siege.attacker()) {
                        armyAttacking = true;
                        if (!srcArmy.hqDestroyed()) {
                            intactArmyAttacking = true;
                        }
                    }
                }
            }
            if (siege.encircled() || (siege.sources() != null && siege.sources().size() >= 3)) {
                return 4; // Overwhelming multi-axis offensive or full encirclement
            } else if (siege.sources() != null && siege.sources().size() == 2) {
                return armyAttacking ? 4 : 3; // 2-source flank attack escalated to 4 sectors if spearheaded by an army
            } else {
                // 1-source frontal assault: evaluate attacker resistance + army offensive power
                float attackerRes = 50.0F;
                if (siege.sources() != null && !siege.sources().isEmpty()) {
                    SourcePos src = siege.sources().get(0);
                    attackerRes = calculateEffectiveResistance(src.x(), src.z());
                }
                int baseThreshold = (attackerRes >= 65.0F) ? 3 :
                                    (attackerRes >= 40.0F) ? 2 : 1;
                if (intactArmyAttacking && attackerRes >= 75.0F) {
                    return 4;
                }
                if (armyAttacking) {
                    return Math.max(3, baseThreshold);
                }
                return baseThreshold;
            }
        } else {
            // Attack calculation: based on enemy stability
            float effectiveStability = calculateEffectiveStability(regionX, regionZ);
            return (effectiveStability <= 35.0F) ? 1 :
                   (effectiveStability <= 55.0F) ? 2 :
                   (effectiveStability <= 78.0F) ? 3 : 4;
        }
    }

    /**
     * Calculates the attack campaign duration for Humanity attacking an enemy region.
     * Set to flat 10 minutes (12,000 ticks) for player attacks.
     */
    public long calculateAttackDurationTicks(int targetRX, int targetRZ) {
        return 10L * 60L * 20L; // 10 minutes (12,000 ticks) flat
    }

    /**
     * Calculates the defense campaign duration when an AI faction attacks Humanity territory.
     * Base duration is 20 minutes (24,000 ticks) with a strict 10-minute floor (12,000 ticks).
     * High enemy resistance and flank attacks (multi-source / encircled) reduce the defense timer.
     */
    public long calculateDefenseDurationTicks(int targetRX, int targetRZ, boolean encircled, List<SourcePos> sources) {
        if (com.warfront.ai.AIAttackManager.isTurboMode()) {
            return 200L; // 10 seconds in turbo mode
        }
        long baseDefenseTicks = 20L * 60L * 20L; // 20 minutes = 24,000 ticks

        // Calculate average resistance of attacking source regions & check for attacking Field Armies
        float totalRes = 0.0F;
        int count = 0;
        boolean hasAttackingArmy = false;
        if (sources != null) {
            for (SourcePos src : sources) {
                totalRes += calculateEffectiveResistance(src.x(), src.z());
                count++;
                if (hasArmyAt(src.x(), src.z())) {
                    hasAttackingArmy = true;
                }
            }
        }
        float avgAttackerRes = (count > 0) ? (totalRes / count) : 50.0F;

        double resFactor = 1.0D - (0.25D * (avgAttackerRes / 100.0D));
        boolean isFlank = (sources != null && sources.size() > 1) || encircled;
        double flankFactor = isFlank ? 0.75D : 1.0D;
        double armyOffenseFactor = hasAttackingArmy ? 0.80D : 1.0D;

        long computedTicks = Math.round(baseDefenseTicks * resFactor * flankFactor * armyOffenseFactor);

        // Enforce strict 10-minute floor (12,000 ticks / 600 seconds)
        return Math.max(12000L, computedTicks);
    }

    public void claimSubRegion(int regionX, int regionZ, int subX, int subZ, Faction faction, float stability) {
        claimSubRegion(null, regionX, regionZ, subX, subZ, faction, stability, null);
    }

    public void claimSubRegion(ServerLevel level, int regionX, int regionZ, int subX, int subZ, Faction faction, float stability) {
        claimSubRegion(level, regionX, regionZ, subX, subZ, faction, stability, null);
    }

    public void claimSubRegion(ServerLevel level, int regionX, int regionZ, int subX, int subZ, Faction faction, float stability, UUID playerFactionId) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign activeCampaign = activeSieges.get(regionKey);
        if (activeCampaign != null && activeCampaign.attacker() == faction) {
            int bit = subZ * 2 + subX;
            boolean isMissionActive = (activeCampaign.activeSubRegionsMask() & (1 << bit)) != 0;
            if (!isMissionActive) {
                return;
            }
        }

        UUID effectivePfId = playerFactionId;
        if (effectivePfId == null && activeCampaign != null) {
            if (activeCampaign.attacker() == faction) {
                effectivePfId = activeCampaign.attackerPlayerFactionId();
            } else if (faction == Faction.HUMANITY) {
                effectivePfId = activeCampaign.defenderPlayerFactionId();
            }
        }

        long key = subRegionKey(regionX, regionZ, subX, subZ);
        SubRegionState prevSubState = subRegionAt(regionX, regionZ, subX, subZ);
        if (faction == Faction.HUMANITY && prevSubState.owner() == Faction.ZOMBIE_HORDE) {
            addZombieRetaliation(regionX, regionZ, 2);
        }
        long subClusterId = (faction == Faction.HUMANITY) ? 0L : prevSubState.clusterId();
        if (subClusterId == 0L && faction.isAI()) {
            if (activeCampaign != null && activeCampaign.attackerClusterId() != 0L) {
                subClusterId = activeCampaign.attackerClusterId();
            } else {
                subClusterId = findAdjacentClusterId(regionX, regionZ, faction);
            }
        }
        subRegions.put(key, new SubRegionState(faction, (faction == Faction.HUMANITY) ? 20.0F : stability, false, subClusterId, effectivePfId));
        if (faction == Faction.HUMANITY && level != null) {
            com.warfront.spawn.SubregionPatrolManager.onSubregionCaptured(level, regionX, regionZ, subX, subZ);
        }

        int dominoThreshold = calculateDominoThreshold(regionX, regionZ);
        Region targetRegion = regionAt(regionX, regionZ);

        boolean isDefenseWar = faction == Faction.HUMANITY && activeCampaign != null && activeCampaign.attacker() != Faction.HUMANITY
                && (targetRegion.owner() == Faction.HUMANITY || (targetRegion.owner() == Faction.UNCLAIMED && activeCampaign.defenderPlayerFactionId() != null));

        if (isDefenseWar) {
            // DEFENSE RESOLUTION: Count how many sub-regions in this region are SECURED (not under siege)
            int securedCount = 0;
            for (int sx = 0; sx <= 1; sx++) {
                for (int sz = 0; sz <= 1; sz++) {
                    if (!subRegionAt(regionX, regionZ, sx, sz).underSiege()) {
                        securedCount++;
                    }
                }
            }

            boolean allMandatorySecured = areAllMandatoryBaseMissionsSecured(regionX, regionZ, targetRegion);

            if (securedCount >= dominoThreshold && allMandatorySecured) {
                // Defense threshold reached and all base points secured -> DEFENSE SUCCESSFUL!
                UUID winningDefenderPfId = activeCampaign.defenderPlayerFactionId() != null ? activeCampaign.defenderPlayerFactionId() : targetRegion.playerFactionId();
                String defName = "Humanity";
                if (level != null && winningDefenderPfId != null) {
                    com.warfront.faction.PlayerFaction pf = com.warfront.faction.PlayerFactionData.get(level).getFactionById(winningDefenderPfId);
                    if (pf != null) defName = pf.getName();
                }

                if (targetRegion.owner() == Faction.UNCLAIMED && winningDefenderPfId != null) {
                    claim(level, regionX, regionZ, Faction.HUMANITY, 20.0F, 20.0F, BaseType.NONE, winningDefenderPfId);
                    addLog(level, String.format("§aWilderness incursion repelled: Region (%d, %d) claimed by %s!", regionX, regionZ, defName));
                    broadcastTitle(level, Component.translatable("title.warfront.wilderness_secured"), Component.translatable("subtitle.warfront.wilderness_secured", regionX, regionZ, defName));
                    Warfront.LOGGER.info("Wilderness incursion repelled: Region ({}, {}) claimed by {}.", regionX, regionZ, defName);
                } else {
                    setRegionSiege(regionX, regionZ, false);
                    activeSieges.remove(regionKey);
                    addLog(level, String.format("§aDefense successful: Region (%d, %d) secured by %s.", regionX, regionZ, defName));
                    broadcastTitle(level, Component.translatable("title.warfront.defense_successful"), Component.translatable("subtitle.warfront.defense_successful", regionX, regionZ, defName));
                    Warfront.LOGGER.info("Defense successful: Region ({}, {}), siege cleared by {}.", regionX, regionZ, defName);
                }
                if (level != null) {
                    com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
                }
            }
        } else {
            // ATTACK RESOLUTION: Count sub-regions owned by attacking faction
            int matchingCount = 0;
            for (int sx = 0; sx <= 1; sx++) {
                for (int sz = 0; sz <= 1; sz++) {
                    if (subRegionAt(regionX, regionZ, sx, sz).owner() == faction) {
                        matchingCount++;
                    }
                }
            }

            boolean allMandatoryCompleted = areAllMandatoryBaseMissionsCompleted(regionX, regionZ, faction);
            boolean isArmyFieldRegion = (getArmyAt(regionX, regionZ) != null && targetRegion.baseType() == BaseType.NONE);
            boolean deferToPlayerCollapse = (faction == Faction.HUMANITY)
                    && (activeCampaign != null)
                    && (activeCampaign.attacker() == Faction.HUMANITY)
                    && !activeCampaign.isFieldBattle()
                    && !isArmyFieldRegion;

            if (matchingCount >= dominoThreshold && allMandatoryCompleted && !deferToPlayerCollapse) {
                // AI capture or auto-resolving campaign -> FULL REGION CAPTURE!
                long clusterId = 0L;
                SiegeCampaign campaign = activeSieges.get(regionKey);
                if (campaign != null && campaign.attackerClusterId() != 0L) {
                    clusterId = campaign.attackerClusterId();
                } else if (faction.isAI()) {
                    clusterId = findAdjacentClusterId(regionX, regionZ, faction);
                    if (clusterId == 0L) {
                        clusterId = ChunkPos.asLong(regionX, regionZ);
                    }
                }
                float subStab = (faction == Faction.HUMANITY) ? 20.0F : 100.0F;
                for (int sx = 0; sx <= 1; sx++) {
                    for (int sz = 0; sz <= 1; sz++) {
                        subRegions.put(subRegionKey(regionX, regionZ, sx, sz), new SubRegionState(faction, subStab, false, clusterId, effectivePfId));
                    }
                }
                BaseType baseType = determineBaseTypeForConqueredRegion(level, regionX, regionZ, faction);
                float initialStab = 20.0F;
                float initialRes = 20.0F;
                if (faction != Faction.HUMANITY) {
                    com.warfront.region.strength.RegionalStrengthCalculator.RegionalStrength strength =
                            com.warfront.region.strength.RegionalStrengthCalculator.calculateInitialStrength(level, regionX, regionZ, faction, baseType, clusterId, worldSeed);
                    initialStab = strength.stability();
                    initialRes = strength.resistance();
                }
                setRegion(level, regionX, regionZ, faction, initialStab, initialRes, baseType, clusterId, effectivePfId);
                activeSieges.remove(regionKey);
                com.warfront.mission.ActiveCampaignMissionManager.clearCampaign(level, regionX, regionZ);
                if (faction == Faction.HUMANITY) {
                    if (level != null) {
                        com.warfront.region.base.garrison.BaseGarrisonManager.cleanupGarrisonOnConquest(level, regionX, regionZ);
                    }
                    String attName = "Humanity";
                    if (level != null && effectivePfId != null) {
                        com.warfront.faction.PlayerFaction pf = com.warfront.faction.PlayerFactionData.get(level).getFactionById(effectivePfId);
                        if (pf != null) attName = pf.getName();
                    }
                    if (targetRegion.baseType() == BaseType.MEGA_BASE) {
                        addLog(level, String.format("§6§l[INTEL] CITADEL BREACHED: Mega Base at (%d, %d) conquered by %s! Central command aura destroyed.", regionX, regionZ, attName));
                    } else if (targetRegion.baseType() == BaseType.HEADQUARTERS) {
                        addLog(level, String.format("§e[Intel] Headquarters neutralized at (%d, %d) by %s! Regional command aura collapsed (-15%% Resistance/Stability in cardinal sectors).", regionX, regionZ, attName));
                    } else if (targetRegion.baseType() == BaseType.OUTPOST) {
                        addLog(level, String.format("§e[Intel] Outpost demolished at (%d, %d) by %s! Forward garrison aura collapsed (-10%% Resistance/Stability in 3x3).", regionX, regionZ, attName));
                    }
                    addLog(level, String.format("§aRegion conquered: Region (%d, %d) captured by %s.", regionX, regionZ, attName));
                    broadcastTitle(level, Component.translatable("title.warfront.attack_successful"), Component.translatable("subtitle.warfront.attack_successful", regionX, regionZ, attName));
                }
                if (level != null) {
                    com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
                }
            } else {
                // Region stays in active war until player clicks "Collapse Region" or war timer expires.
                if (activeCampaign != null) {
                    int bit = subZ * 2 + subX;
                    int newActiveMask = activeCampaign.activeSubRegionsMask() & ~(1 << bit);
                    activeSieges.put(regionKey, activeCampaign.withActiveSubRegionsMask(newActiveMask));
                }

                if (matchingCount >= dominoThreshold && allMandatoryCompleted) {
                    addLog(level, String.format("§aCollapse ready: Region (%d, %d) quota met (%d/%d). Use 'Collapse Region' on the map or continue operations until war timeout.",
                            regionX, regionZ, matchingCount, dominoThreshold));
                } else if (matchingCount >= dominoThreshold && !allMandatoryCompleted) {
                    Warfront.LOGGER.info("Domino collapse held for Region ({}, {}): Mandatory base missions must be completed first.", regionX, regionZ);
                    addLog(level, String.format("§eDomino collapse pending: Region (%d, %d) base strongholds must be neutralized first.", regionX, regionZ));
                } else {
                    addLog(level, String.format("§aSubregion secured: Region (%d, %d). %d/%d sectors secured. Regional war remains active.", regionX, regionZ, matchingCount, dominoThreshold));
                }
                if (level != null) {
                    com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
                }
            }
        }

        setDirty();
    }

    /**
     * Checks whether an active Humanity offensive subregion campaign has fulfilled both
     * domino quota and mandatory base strongholds, making it eligible for player collapse.
     */
    public synchronized boolean canCollapseRegion(int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign siege = activeSieges.get(regionKey);
        if (siege == null || siege.attacker() != Faction.HUMANITY || siege.isFieldBattle()) {
            return false;
        }
        Region targetRegion = regionAt(regionX, regionZ);
        if (!targetRegion.owner().isAI()) {
            return false;
        }
        com.warfront.region.army.ClusterArmy army = getArmyAt(regionX, regionZ);
        if (army != null && army.faction() == targetRegion.owner() && targetRegion.baseType() == BaseType.NONE) {
            return false;
        }
        int dominoThreshold = calculateDominoThreshold(regionX, regionZ);
        int heldSectors = 0;
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                if (subRegionAt(regionX, regionZ, sx, sz).owner() == Faction.HUMANITY) {
                    heldSectors++;
                }
            }
        }
        return heldSectors >= dominoThreshold && areAllMandatoryBaseMissionsCompleted(regionX, regionZ, Faction.HUMANITY);
    }

    /**
     * Concludes an active Humanity offensive campaign with full region capture and cleanup.
     * Shared authoritatively by manual "Collapse Region" button actions and war-timer expiration victory.
     */
    public synchronized void collapseRegionForHumanity(ServerLevel level, int regionX, int regionZ, UUID winningPfId, boolean viaTimeout) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Region targetRegion = regionAt(regionX, regionZ);
        BaseType prevBaseType = targetRegion.baseType();
        int dominoThreshold = calculateDominoThreshold(regionX, regionZ);
        int heldSectors = Math.max(dominoThreshold, Integer.bitCount(computeConqueredMask(regionX, regionZ, winningPfId)));

        activeSieges.remove(regionKey);
        setRegion(level, regionX, regionZ, Faction.HUMANITY, 20.0F, 20.0F, BaseType.NONE, 0L, winningPfId);
        com.warfront.mission.ActiveCampaignMissionManager.endCampaignWithScenario(level, regionX, regionZ, heldSectors, dominoThreshold, true);

        if (level != null) {
            com.warfront.region.base.garrison.BaseGarrisonManager.cleanupGarrisonOnConquest(level, regionX, regionZ);
        }

        String attName = "Humanity";
        if (level != null && winningPfId != null) {
            com.warfront.faction.PlayerFaction pf = com.warfront.faction.PlayerFactionData.get(level).getFactionById(winningPfId);
            if (pf != null) {
                attName = pf.getName();
            }
        }

        if (prevBaseType == BaseType.MEGA_BASE) {
            addLog(level, String.format("§6§l[INTEL] CITADEL BREACHED: Mega Base at (%d, %d) conquered by %s! Central command aura destroyed.", regionX, regionZ, attName));
        } else if (prevBaseType == BaseType.HEADQUARTERS) {
            addLog(level, String.format("§e[Intel] Headquarters neutralized at (%d, %d) by %s! Regional command aura collapsed (-15%% Resistance/Stability in cardinal sectors).", regionX, regionZ, attName));
        } else if (prevBaseType == BaseType.OUTPOST) {
            addLog(level, String.format("§e[Intel] Outpost demolished at (%d, %d) by %s! Forward garrison aura collapsed (-10%% Resistance/Stability in 3x3).", regionX, regionZ, attName));
        }

        if (viaTimeout) {
            addLog(level, String.format("§aCampaign victory: Region (%d, %d) captured by %s!", regionX, regionZ, attName));
            Warfront.LOGGER.info("Campaign expired with victory: Region ({}, {}) captured by {}.", regionX, regionZ, attName);
        } else {
            addLog(level, String.format("§aRegion collapsed: Region (%d, %d) captured by %s.", regionX, regionZ, attName));
            Warfront.LOGGER.info("Region collapsed manually: Region ({}, {}) captured by {}.", regionX, regionZ, attName);
        }

        broadcastTitle(level, Component.translatable("title.warfront.attack_successful"), Component.translatable("subtitle.warfront.attack_successful", regionX, regionZ, attName));
        if (level != null) {
            com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
        setDirty();
    }

    public void setOwner(int regionX, int regionZ, Faction faction) {
        setOwner(this.level, regionX, regionZ, faction);
    }

    public void setOwner(ServerLevel level, int regionX, int regionZ, Faction faction) {
        ServerLevel effectiveLevel = (level != null) ? level : this.level;
        long clusterId = 0L;
        if (faction.isAI()) {
            clusterId = findAdjacentClusterId(regionX, regionZ, faction);
            if (clusterId == 0L) {
                clusterId = ChunkPos.asLong(regionX, regionZ);
            }
        }
        float stability = 20.0F;
        float resistance = 20.0F;
        if (faction != Faction.HUMANITY) {
            com.warfront.region.strength.RegionalStrengthCalculator.RegionalStrength strength =
                    com.warfront.region.strength.RegionalStrengthCalculator.calculateInitialStrength(effectiveLevel, regionX, regionZ, faction, BaseType.NONE, clusterId, worldSeed);
            stability = strength.stability();
            resistance = strength.resistance();
        }
        setRegion(effectiveLevel, regionX, regionZ, faction, stability, resistance, BaseType.NONE, clusterId);
    }

    public void claim(int regionX, int regionZ, Faction faction, float stability, float resistance) {
        claim(null, regionX, regionZ, faction, stability, resistance, BaseType.NONE, null);
    }

    public void claim(int regionX, int regionZ, Faction faction, float stability, float resistance, UUID playerFactionId) {
        claim(null, regionX, regionZ, faction, stability, resistance, BaseType.NONE, playerFactionId);
    }

    public void claim(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseType baseType) {
        claim(level, regionX, regionZ, faction, stability, resistance, baseType, null);
    }

    public void claim(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseType baseType, UUID playerFactionId) {
        long clusterId = 0L;
        long regionId = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign campaign = activeSieges.get(regionId);
        if (campaign != null && campaign.attackerClusterId() != 0L) {
            clusterId = campaign.attackerClusterId();
        } else if (faction.isAI()) {
            clusterId = findAdjacentClusterId(regionX, regionZ, faction);
            if (clusterId == 0L) {
                clusterId = ChunkPos.asLong(regionX, regionZ);
            }
        }
        if (stability <= 0.0F && resistance <= 0.0F) {
            com.warfront.region.strength.RegionalStrengthCalculator.RegionalStrength strength =
                    com.warfront.region.strength.RegionalStrengthCalculator.calculateInitialStrength(level != null ? level : this.level, regionX, regionZ, faction, baseType, clusterId, worldSeed);
            stability = strength.stability();
            resistance = strength.resistance();
        }
        setRegion(level, regionX, regionZ, faction, stability, resistance, baseType, clusterId, playerFactionId);
    }

    public void setRegion(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseType baseType, long clusterId, BlockPos baseAnchor) {
        setRegion(level, regionX, regionZ, faction, stability, resistance, baseType, clusterId, baseAnchor, null);
    }

    public void setRegion(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseType baseType, long clusterId, BlockPos baseAnchor, UUID playerFactionId) {
        long regionId = ChunkPos.asLong(regionX, regionZ);
        ServerLevel effectiveLevel = (level != null) ? level : this.level;
        SiegeCampaign existingSiege = activeSieges.remove(regionId);
        if (existingSiege != null && effectiveLevel != null) {
            setRegionSiege(regionX, regionZ, false);
            com.warfront.mission.ActiveCampaignMissionManager.clearCampaign(effectiveLevel, regionX, regionZ);
            if (existingSiege.isFieldBattle()) {
                com.warfront.mission.FieldBattleManager.clearHudForFieldBattle(effectiveLevel, regionX, regionZ, existingSiege.attackerPlayerFactionId(), existingSiege.defenderPlayerFactionId());
            }
        }

        long finalClusterId = (faction == Faction.HUMANITY) ? 0L : clusterId;
        RegionState existing = regions.get(regionId);
        Faction oldFaction = (existing != null) ? existing.owner() : Faction.UNCLAIMED;
        UUID oldPlayerFactionId = (existing != null) ? existing.playerFactionId() : null;
        boolean basePlaced = (existing != null && existing.baseType() == baseType) && existing.basePlaced();
        float finalStability = (faction == Faction.HUMANITY) ? 20.0F : Math.clamp(stability, 0.0F, 100.0F);
        float finalResistance = (faction == Faction.HUMANITY) ? 20.0F : Math.clamp(resistance, 0.0F, 100.0F);
        regions.put(regionId, new RegionState(
                faction,
                finalStability,
                finalResistance,
                baseType,
                finalClusterId,
                baseAnchor,
                basePlaced,
                playerFactionId));
        ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(regionX, regionZ);
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                subRegions.put(subRegionKey(regionX, regionZ, sx, sz), new SubRegionState(faction, finalStability, false, finalClusterId, playerFactionId));
            }
        }

        // Army Lifecycle: handle HQ decapitation (parent HQ lost) and stationed army elimination/evacuation
        com.warfront.region.army.ClusterArmy linkedArmy = clusterArmiesByHq.get(regionId);
        if (linkedArmy != null && (faction != linkedArmy.faction() || baseType != BaseType.HEADQUARTERS)) {
            if (!linkedArmy.hqDestroyed()) {
                com.warfront.region.army.ClusterArmy decapitated = linkedArmy.withHqDestroyed(true);
                putClusterArmy(decapitated);
                ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(decapitated.currentRegionX(), decapitated.currentRegionZ());
            }
        }
        com.warfront.region.army.ClusterArmy stationedArmy = clusterArmiesByPos.get(regionId);
        if (stationedArmy != null) {
            if (faction != stationedArmy.faction()) {
                removeClusterArmy(stationedArmy.parentHqKey());
            } else if (baseType != BaseType.NONE && effectiveLevel != null) {
                com.warfront.region.army.ClusterArmyManager.tickClusterArmies(effectiveLevel, this, new java.util.Random());
            }
        }

        // Non-recursive depth-1 cardinal neighbor cohesion refresh & 8/8 surrounded Outpost-to-HQ upgrade check
        refreshCardinalNeighborCohesion(effectiveLevel, regionX, regionZ);
        if (faction != null && faction.isAI()) {
            evaluateAndUpgradeSurroundingOutposts(effectiveLevel, regionX, regionZ, faction);
        }

        if (effectiveLevel != null) {
            com.warfront.claim.PlayerConstructionTracker.getInstance().onRegionOwnershipChanged(
                    effectiveLevel, regionX, regionZ, oldFaction, oldPlayerFactionId, faction, playerFactionId);
        }

        // Gambit Mechanic: Triggered ONLY on FULL REGION CAPTURE for Humanity!
        if (faction == Faction.HUMANITY && effectiveLevel != null) {
            checkAndExecuteGambit(effectiveLevel, regionX, regionZ);
            com.warfront.spawn.SubregionPatrolManager.onRegionCaptured(effectiveLevel, regionX, regionZ);

            // Scenario 4: Player won the war on region -> remaining enemy base structure blocks decay
            if (existing != null && existing.baseAnchor() != null) {
                Region regView = new Region(regionX, regionZ, existing.owner(), existing.stability(), existing.resistance(), existing.baseType(), existing.clusterId(), existing.baseAnchor(), existing.basePlaced(), existing.playerFactionId());
                com.warfront.region.base.PersistentBaseProtectionManager.decayBaseRemainsIfPresent(effectiveLevel, regionX, regionZ, regView, existing.baseAnchor(), this);
            }
        }

        if (effectiveLevel != null) {
            reevaluateAllActiveSiegeVectors(effectiveLevel);
            com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(effectiveLevel);
        }

        setDirty();
    }

    public void setRegion(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseType baseType, long clusterId) {
        setRegion(level, regionX, regionZ, faction, stability, resistance, baseType, clusterId, (UUID) null);
    }

    public void setRegion(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseType baseType, long clusterId, UUID playerFactionId) {
        BlockPos anchor = null;
        if (baseType != BaseType.NONE) {
            Region existing = regionAt(regionX, regionZ);
            if (existing != null && existing.baseAnchor() != null && existing.baseType() == baseType) {
                anchor = existing.baseAnchor();
            } else {
                long seed = (level != null) ? level.getSeed() : (this.level != null ? this.level.getSeed() : this.worldSeed);
                ServerLevel targetLevel = (level != null) ? level : this.level;
                anchor = ProceduralRegionGenerator.getInstance().findPhysicalBaseAnchor(targetLevel, seed, regionX, regionZ, baseType).orElse(null);
            }
        }
        setRegion(level, regionX, regionZ, faction, stability, resistance, baseType, clusterId, anchor, playerFactionId);
    }

    /**
     * Force-overwrites a cluster of regions with the specified AI faction and base types,
     * cleaning up prior garrisons/caches, resolving forced fallback anchors if needed,
     * refreshing post-pass cardinal cohesion across all cluster members, and initializing HQ armies.
     */
    public int forceApplyEnemyCluster(ServerLevel level, int centerRX, int centerRZ, Faction faction, Map<ChunkPos, BaseType> layout) {
        ServerLevel effectiveLevel = (level != null) ? level : this.level;
        if (effectiveLevel == null || faction == null || !faction.isAI() || layout == null || layout.isEmpty()) {
            return 0;
        }

        long seed = effectiveLevel.getSeed();
        long clusterId = ChunkPos.asLong(centerRX, centerRZ);

        for (Map.Entry<ChunkPos, BaseType> entry : layout.entrySet()) {
            int rx = entry.getKey().x;
            int rz = entry.getKey().z;
            BaseType baseType = entry.getValue();
            long regionId = ChunkPos.asLong(rx, rz);

            RegionState existing = regions.get(regionId);
            if (existing != null) {
                com.warfront.region.base.garrison.BaseGarrisonManager.cleanupGarrisonOnConquest(effectiveLevel, rx, rz);
                if (existing.basePlaced() && existing.baseType() == BaseType.OUTPOST && existing.baseAnchor() != null) {
                    com.warfront.region.base.PersistentBaseProtectionManager.instantDemolishOutpostForUpgrade(
                            effectiveLevel, rx, rz, existing.owner(), existing.baseAnchor());
                } else {
                    com.warfront.region.base.PersistentBaseProtectionManager.invalidateBaseCache(rx, rz);
                }
            } else {
                com.warfront.region.base.PersistentBaseProtectionManager.invalidateBaseCache(rx, rz);
            }

            initializedHqArmyKeys.remove(regionId);
            removeClusterArmy(regionId);

            BlockPos anchor = null;
            if (baseType != BaseType.NONE) {
                anchor = ProceduralRegionGenerator.getInstance()
                        .findPhysicalBaseAnchor(effectiveLevel, seed, rx, rz, baseType)
                        .orElseGet(() -> resolveForcedFallbackAnchor(effectiveLevel, rx, rz, baseType));
            }

            setRegion(effectiveLevel, rx, rz, faction, 20.0F, 20.0F, baseType, clusterId, anchor, null);
            // Force-reset basePlaced so re-spawning or switching factions always builds a fresh base
            setBasePlaced(rx, rz, false, anchor);
        }

        // Second pass: recalculate strength/cohesion now that all cluster regions are written
        for (Map.Entry<ChunkPos, BaseType> entry : layout.entrySet()) {
            int rx = entry.getKey().x;
            int rz = entry.getKey().z;
            long regionId = ChunkPos.asLong(rx, rz);
            RegionState current = regions.get(regionId);
            if (current == null || current.owner() != faction) {
                continue;
            }

            com.warfront.region.strength.RegionalStrengthCalculator.RegionalStrength recalculated =
                    com.warfront.region.strength.RegionalStrengthCalculator.calculateInitialStrength(
                            effectiveLevel, rx, rz, faction, current.baseType(), current.clusterId(), seed);
            float stab = Math.clamp(recalculated.stability(), 0.0F, 100.0F);
            float res = Math.clamp(recalculated.resistance(), 0.0F, 100.0F);

            RegionState updated = new RegionState(
                    current.owner(), stab, res, current.baseType(), current.clusterId(),
                    current.baseAnchor(), current.basePlaced(), current.playerFactionId());
            regions.put(regionId, updated);
            for (int sx = 0; sx <= 1; sx++) {
                for (int sz = 0; sz <= 1; sz++) {
                    subRegions.put(subRegionKey(rx, rz, sx, sz),
                            new SubRegionState(faction, stab, false, current.clusterId(), null));
                }
            }
            ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(rx, rz);
        }

        // Third pass: initialize mobile field armies for any HEADQUARTERS in the cluster
        for (Map.Entry<ChunkPos, BaseType> entry : layout.entrySet()) {
            int rx = entry.getKey().x;
            int rz = entry.getKey().z;
            long regionId = ChunkPos.asLong(rx, rz);
            RegionState current = regions.get(regionId);
            if (current != null && current.owner() == faction && current.baseType() == BaseType.HEADQUARTERS) {
                com.warfront.region.army.ClusterArmyManager.ensureHqArmyInitialized(effectiveLevel, this, rx, rz, current);
            }
        }

        com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(effectiveLevel);
        setDirty();
        return layout.size();
    }

    private static BlockPos resolveForcedFallbackAnchor(ServerLevel level, int rx, int rz, BaseType baseType) {
        int startX = rx * REGION_SIZE_BLOCKS;
        int startZ = rz * REGION_SIZE_BLOCKS;
        int ox;
        int oz;
        switch (baseType) {
            case OUTPOST -> {
                ox = 32;
                oz = 32;
            }
            case HEADQUARTERS -> {
                // Must sit on a cardinal half-center so HQ orientation & occupied subregion masks stay valid
                ox = 96;
                oz = 64;
            }
            case MEGA_BASE -> {
                ox = 64;
                oz = 64;
            }
            default -> {
                ox = 64;
                oz = 64;
            }
        }
        int x = startX + ox;
        int z = startZ + oz;
        int surfaceY = level.hasChunk(x >> 4, z >> 4)
                ? level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)
                : ProceduralRegionGenerator.getSurfaceHeightAt(level, x, z);
        int clampedY = Math.clamp(surfaceY, level.getMinBuildHeight() + 10, level.getMaxBuildHeight() - 35);
        return new BlockPos(x, clampedY, z);
    }

    /**
     * Strictly non-recursive, depth-1 update of stored cardinal-neighbor cohesion for the 4 direct
     * cardinal neighbors of (centerRX, centerRZ).
     * Never calls setRegion or triggers cascading neighbor updates.
     */
    private void refreshCardinalNeighborCohesion(ServerLevel level, int centerRX, int centerRZ) {
        ServerLevel effectiveLevel = (level != null) ? level : this.level;
        long seed = (effectiveLevel != null) ? effectiveLevel.getSeed() : this.worldSeed;
        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };

        for (int[] offset : cardinalOffsets) {
            int nx = centerRX + offset[0];
            int nz = centerRZ + offset[1];
            long nKey = ChunkPos.asLong(nx, nz);
            RegionState nState = regions.get(nKey);
            if (nState == null || nState.owner() == null || !nState.owner().isAI()) {
                continue;
            }

            com.warfront.region.strength.RegionalStrengthCalculator.RegionalStrength recalculated =
                    com.warfront.region.strength.RegionalStrengthCalculator.calculateInitialStrength(
                            effectiveLevel, nx, nz, nState.owner(), nState.baseType(), nState.clusterId(), seed);

            // Preserve any war-timeout hardening above baseline while applying new cardinal cohesion
            float newStab = Math.clamp(Math.max(nState.stability(), recalculated.stability()), 0.0F, 100.0F);
            float newRes = Math.clamp(Math.max(nState.resistance(), recalculated.resistance()), 0.0F, 100.0F);

            if (Math.abs(newStab - nState.stability()) > 0.001F || Math.abs(newRes - nState.resistance()) > 0.001F) {
                regions.put(nKey, new RegionState(
                        nState.owner(),
                        newStab,
                        newRes,
                        nState.baseType(),
                        nState.clusterId(),
                        nState.baseAnchor(),
                        nState.basePlaced(),
                        nState.playerFactionId()));
                ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(nx, nz);

                if (!activeSieges.containsKey(nKey)) {
                    for (int sx = 0; sx <= 1; sx++) {
                        for (int sz = 0; sz <= 1; sz++) {
                            long subKey = subRegionKey(nx, nz, sx, sz);
                            SubRegionState curSub = subRegions.get(subKey);
                            if (curSub != null && curSub.owner() == nState.owner() && !curSub.underSiege()) {
                                subRegions.put(subKey, new SubRegionState(
                                        curSub.owner(), newStab, false, curSub.clusterId(), curSub.playerFactionId()));
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Scans the 3x3 neighborhood around a newly captured AI region for any Outposts that are now
     * 100% surrounded (all 8 of 8 neighbors owned by the same faction) and upgrades them to HEADQUARTERS.
     * Strictly non-recursive: never calls setRegion.
     */
    private void evaluateAndUpgradeSurroundingOutposts(ServerLevel level, int centerRX, int centerRZ, Faction faction) {
        if (faction == null || !faction.isAI()) {
            return;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                tryUpgradeOutpostToHeadquarters(level, centerRX + dx, centerRZ + dz);
            }
        }
    }

    /**
     * Evaluates whether the region at (ux, uz) is an AI-owned BaseType.OUTPOST with all 8 surrounding
     * neighbors in its 3x3 grid owned by the same faction and not under siege.
     * If eligible and a valid 52x93 HEADQUARTERS terrain anchor exists, upgrades the region to HEADQUARTERS
     * via direct map mutation (zero recursion).
     */
    public boolean tryUpgradeOutpostToHeadquarters(ServerLevel level, int ux, int uz) {
        ServerLevel effectiveLevel = (level != null) ? level : this.level;
        RegionState state = getRawOrSavedRegionStateForBaseDet(effectiveLevel, ux, uz);
        if (state == null || state.owner() == null || !state.owner().isAI() || state.baseType() != BaseType.OUTPOST) {
            return false;
        }

        long uKey = ChunkPos.asLong(ux, uz);
        if (activeSieges.containsKey(uKey)) {
            return false;
        }

        Faction owner = state.owner();

        // Require all 8 of 8 surrounding neighbors in the 3x3 box to be owned by the same faction and not under siege
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int nx = ux + dx;
                int nz = uz + dz;
                if (activeSieges.containsKey(ChunkPos.asLong(nx, nz))) {
                    return false;
                }
                RegionState neighbor = getRawOrSavedRegionStateForBaseDet(effectiveLevel, nx, nz);
                if (neighbor == null || neighbor.owner() != owner) {
                    return false;
                }
            }
        }

        // If the Outpost structure was already placed in the physical world, wait until no player is inside the region
        if (state.basePlaced() && effectiveLevel != null) {
            for (net.minecraft.server.level.ServerPlayer player : effectiveLevel.players()) {
                int prx = Math.floorDiv(player.getBlockX(), REGION_SIZE_BLOCKS);
                int prz = Math.floorDiv(player.getBlockZ(), REGION_SIZE_BLOCKS);
                if (prx == ux && prz == uz) {
                    return false;
                }
            }
        }

        long seed = (effectiveLevel != null) ? effectiveLevel.getSeed() : this.worldSeed;
        Optional<BlockPos> hqAnchorOpt = ProceduralRegionGenerator.getInstance()
                .findPhysicalBaseAnchor(effectiveLevel, seed, ux, uz, BaseType.HEADQUARTERS);
        if (hqAnchorOpt.isEmpty()) {
            // Strict Tier Preservation: terrain cannot fit 52x93 HQ footprint -> keep as OUTPOST
            return false;
        }
        BlockPos hqAnchor = hqAnchorOpt.get();

        // If the old Outpost was physically placed, synchronously clear its blueprint and garrison
        if (state.basePlaced() && effectiveLevel != null) {
            com.warfront.region.base.PersistentBaseProtectionManager.instantDemolishOutpostForUpgrade(
                    effectiveLevel, ux, uz, owner, state.baseAnchor());
        } else {
            com.warfront.region.base.PersistentBaseProtectionManager.invalidateBaseCache(ux, uz);
        }

        long clusterId = state.clusterId();
        if (clusterId == 0L) {
            clusterId = findAdjacentClusterId(ux, uz, owner);
            if (clusterId == 0L) {
                clusterId = uKey;
            }
        }

        com.warfront.region.strength.RegionalStrengthCalculator.RegionalStrength hqStrength =
                com.warfront.region.strength.RegionalStrengthCalculator.calculateInitialStrength(
                        effectiveLevel, ux, uz, owner, BaseType.HEADQUARTERS, clusterId, seed);

        float finalStab = Math.clamp(Math.max(state.stability(), hqStrength.stability()), 0.0F, 100.0F);
        float finalRes = Math.clamp(Math.max(state.resistance(), hqStrength.resistance()), 0.0F, 100.0F);

        RegionState newHqState = new RegionState(
                owner,
                finalStab,
                finalRes,
                BaseType.HEADQUARTERS,
                clusterId,
                hqAnchor,
                false,
                null);
        regions.put(uKey, newHqState);
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                subRegions.put(subRegionKey(ux, uz, sx, sz), new SubRegionState(owner, finalStab, false, clusterId, null));
            }
        }
        // Spawn a new linked Field Army for the promoted Headquarters
        initializedHqArmyKeys.remove(uKey);
        com.warfront.region.army.ClusterArmyManager.ensureHqArmyInitialized(effectiveLevel, this, ux, uz, newHqState);

        ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(ux, uz);
        setDirty();

        addLog(effectiveLevel, String.format("§c[Intel] Enemy Outpost at (%d, %d) has fortified into a Military Headquarters!", ux, uz));
        Warfront.LOGGER.info("[Warfront] Upgraded fully surrounded {} Outpost at Region ({}, {}) to HEADQUARTERS (anchor: {}, Res: {}, Stab: {}).",
                owner.displayName().getString(), ux, uz, hqAnchor, finalRes, finalStab);
        return true;
    }

    public void unclaim(ServerLevel level, int regionX, int regionZ) {
        long regionId = ChunkPos.asLong(regionX, regionZ);
        activeSieges.remove(regionId);
        regions.put(regionId, new RegionState(Faction.UNCLAIMED, 0.0F, 0.0F, BaseType.NONE, 0L, null, false, null));
        ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(regionX, regionZ);
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                subRegions.put(subRegionKey(regionX, regionZ, sx, sz), new SubRegionState(Faction.UNCLAIMED, 0.0F, false, 0L, null));
            }
        }
        if (level != null) {
            reevaluateAllActiveSiegeVectors(level);
        }
        setDirty();
    }

    /**
     * Reverts all 4 subregions of a region back to its current regional owner and stats.
     */
    public void revertRegionSubRegionsToOwner(ServerLevel level, int regionX, int regionZ) {
        Region region = regionAt(regionX, regionZ);
        long clusterId = (region.owner() == Faction.HUMANITY) ? 0L : region.clusterId();
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                subRegions.put(subRegionKey(regionX, regionZ, sx, sz),
                        new SubRegionState(region.owner(), region.stability(), false, clusterId, region.playerFactionId()));
            }
        }
        setDirty();
    }

    public Map<Long, ReinforcementState> getActiveReinforcements() {
        return activeReinforcements;
    }

    public boolean hasActiveReinforcement(int regionX, int regionZ) {
        return activeReinforcements.containsKey(ChunkPos.asLong(regionX, regionZ));
    }

    public ReinforcementState getReinforcement(int regionX, int regionZ) {
        return activeReinforcements.get(ChunkPos.asLong(regionX, regionZ));
    }

    public void startReinforcement(int regionX, int regionZ, Faction owner, float origStab, float origRes, long durationTicks, long startTick) {
        long key = ChunkPos.asLong(regionX, regionZ);
        long salt = (startTick * 31L) ^ ((long) regionX * 10007L) ^ ((long) regionZ * 20011L) ^ 0xFEEDFACECAFEL;
        activeReinforcements.put(key, new ReinforcementState(regionX, regionZ, owner, origStab, origRes, startTick, durationTicks, salt));
        setDirty();
    }

    /**
     * Returns the authoritative raw world seed for unsalted worldgen & base structure contracts.
     */
    public long getWorldSeed() {
        return (level != null) ? level.getSeed() : worldSeed;
    }

    /**
     * Calculates the deterministic mission seed for a region, factoring in world seed,
     * regional coordinates, and an active reinforcement salt if in a post-war reinforcement state.
     */
    public long calculateMissionSeed(int regionX, int regionZ) {
        long seed = getWorldSeed();
        long salt = 0L;
        ReinforcementState reinf = activeReinforcements.get(ChunkPos.asLong(regionX, regionZ));
        if (reinf != null) {
            salt = reinf.salt();
        }
        return seed ^ ((long) regionX * 73856093L) ^ ((long) regionZ * 19349663L) ^ salt;
    }

    /**
     * Retrieves the subregion mask of mandatory base missions that must be completed
     * before domino collapse can trigger.
     */
    public int getMandatoryBaseSubRegionsMask(int regionX, int regionZ, BaseType baseType, BlockPos baseAnchor) {
        return com.warfront.mission.MissionProfile.getOccupiedBaseSubRegionsMask(regionX, regionZ, baseType, baseAnchor);
    }

    /**
     * Checks if all mandatory base missions for the region have been captured by the specified faction.
     */
    public boolean areAllMandatoryBaseMissionsCompleted(int regionX, int regionZ, Faction faction) {
        Region targetRegion = regionAt(regionX, regionZ);
        if (targetRegion.baseType() == BaseType.NONE) {
            return true;
        }
        BlockPos anchor = targetRegion.baseAnchor();
        if (anchor == null) {
            return true;
        }
        int mandatoryMask = getMandatoryBaseSubRegionsMask(regionX, regionZ, targetRegion.baseType(), anchor);
        if (mandatoryMask == 0) {
            return true;
        }
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                if ((mandatoryMask & (1 << bit)) != 0) {
                    if (subRegionAt(regionX, regionZ, sx, sz).owner() != faction) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Checks if all mandatory base missions for the region are secured (not under siege) for defense resolution.
     */
    public boolean areAllMandatoryBaseMissionsSecured(int regionX, int regionZ, Region targetRegion) {
        if (targetRegion.baseType() == BaseType.NONE) {
            return true;
        }
        BlockPos anchor = targetRegion.baseAnchor();
        if (anchor == null) {
            return true;
        }
        int mandatoryMask = getMandatoryBaseSubRegionsMask(regionX, regionZ, targetRegion.baseType(), anchor);
        if (mandatoryMask == 0) {
            return true;
        }
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                if ((mandatoryMask & (1 << bit)) != 0) {
                    if (subRegionAt(regionX, regionZ, sx, sz).underSiege()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    public void cancelReinforcement(int regionX, int regionZ) {
        long key = ChunkPos.asLong(regionX, regionZ);
        if (activeReinforcements.remove(key) != null) {
            setDirty();
        }
    }

    public int countBorderingAllies(int regionX, int regionZ, Faction faction) {
        if (faction == Faction.UNCLAIMED) {
            return 0;
        }
        int allies = 0;
        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        for (int[] offset : cardinalOffsets) {
            int nx = regionX + offset[0];
            int nz = regionZ + offset[1];
            RegionState neighbor = getRawOrSavedRegionState(nx, nz);
            if (neighbor.owner() == faction) {
                allies++;
            }
        }
        return allies;
    }

    public boolean isEncircled(int regionX, int regionZ, Faction faction) {
        return countBorderingAllies(regionX, regionZ, faction) == 0;
    }

    public long calculateReinforcementDurationTicks(int regionX, int regionZ, Faction faction, BaseType baseType) {
        if (com.warfront.ai.AIAttackManager.isTurboMode()) {
            return 400L; // 20 seconds in turbo mode
        }
        long baseTicks = 6L * 60L * 20L; // 6 minutes = 7,200 ticks
        int borderingAllies = countBorderingAllies(regionX, regionZ, faction);
        long allyReduction = borderingAllies * (60L * 20L); // -1 minute per ally

        long baseTypeReduction = switch (baseType) {
            case MEGA_BASE -> 60L * 20L; // -1 minute for Mega Base
            case HEADQUARTERS -> 30L * 20L; // -30 seconds for Headquarters
            default -> 0L;
        };

        long finalTicks = baseTicks - allyReduction - baseTypeReduction;
        return Math.max(20L * 30L, finalTicks); // Minimum floor: 30 seconds
    }

    public float calculateSurroundingBaseBoost(int centerRX, int centerRZ, Faction faction) {
        if (faction == Faction.UNCLAIMED || faction == Faction.HUMANITY) {
            return 0.0F;
        }

        float totalBoost = 0.0F;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue; // Skip self

                boolean isCardinal = (dx == 0 || dz == 0); // Manhattan distance == 1
                RegionState neighbor = getRawOrSavedRegionState(centerRX + dx, centerRZ + dz);

                if (neighbor.owner() == faction) {
                    switch (neighbor.baseType()) {
                        case MEGA_BASE -> {
                            if (isCardinal) {
                                totalBoost += 20.0F; // Cardinal neighbors only (corners excluded)
                            }
                        }
                        case HEADQUARTERS -> {
                            if (isCardinal) {
                                totalBoost += 15.0F; // Cardinal neighbors only (corners excluded)
                            }
                        }
                        case OUTPOST -> {
                            totalBoost += 10.0F; // Outposts retain full 3x3 (corners included)
                        }
                        default -> {}
                    }
                }
            }
        }
        return totalBoost;
    }

    public float calculateEffectiveResistance(int regionX, int regionZ) {
        Region region = regionAt(regionX, regionZ);
        if (region.owner() == Faction.UNCLAIMED) {
            return 0.0F;
        }
        float baseValue = region.resistance();
        float boost = calculateSurroundingBaseBoost(regionX, regionZ, region.owner());
        float armyBoost = calculateArmyStatBoost(regionX, regionZ, region.owner());
        float fortificationBoost = 0.0F;
        if (region.owner() == Faction.HUMANITY && this.level != null) {
            int operationalMortars = com.warfront.claim.PlayerConstructionTracker.getInstance()
                    .getOperationalFriendlyMortarCount(this.level, regionX, regionZ);
            fortificationBoost = Math.min(4, operationalMortars) * 5.0F;
        }
        return Math.clamp(baseValue + boost + armyBoost + fortificationBoost, 0.0F, 100.0F);
    }

    public float calculateEffectiveStability(int regionX, int regionZ) {
        Region region = regionAt(regionX, regionZ);
        if (region.owner() == Faction.UNCLAIMED) {
            return 0.0F;
        }
        float baseValue = region.stability();
        float boost = calculateSurroundingBaseBoost(regionX, regionZ, region.owner());
        float armyBoost = calculateArmyStatBoost(regionX, regionZ, region.owner());
        float fortificationBoost = 0.0F;
        if (region.owner() == Faction.HUMANITY && this.level != null) {
            int operationalMortars = com.warfront.claim.PlayerConstructionTracker.getInstance()
                    .getOperationalFriendlyMortarCount(this.level, regionX, regionZ);
            fortificationBoost = Math.min(4, operationalMortars) * 5.0F;
        }
        return Math.clamp(baseValue + boost + armyBoost + fortificationBoost, 0.0F, 100.0F);
    }

    public long findAdjacentClusterId(int regionX, int regionZ, Faction faction) {
        int[][] offsets = new int[][] {
            { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 },
            { -1, -1 }, { -1, 1 }, { 1, -1 }, { 1, 1 }
        };
        for (int[] off : offsets) {
            RegionState reg = getRawOrSavedRegionState(regionX + off[0], regionZ + off[1]);
            if (reg.owner() == faction && reg.clusterId() != 0L) {
                return reg.clusterId();
            }
        }
        return 0L;
    }

    public Set<Long> getAllPillagerClusterIds() {
        return getAllClusterIds(null, Faction.PILLAGER_CONQUERORS);
    }

    public Set<Long> getAllPillagerClusterIds(ServerLevel level) {
        return getAllClusterIds(level, Faction.PILLAGER_CONQUERORS);
    }

    public Set<Long> getAllClusterIds(ServerLevel level, Faction faction) {
        Set<Long> set = new HashSet<>();
        ServerLevel targetLevel = (level != null) ? level : this.level;
        // 1. Scan stored regions in HashMap
        for (Map.Entry<Long, RegionState> entry : new ArrayList<>(regions.entrySet())) {
            RegionState state = entry.getValue();
            if (state.owner() == faction && state.clusterId() != 0L) {
                set.add(state.clusterId());
                if (state.baseType() == BaseType.HEADQUARTERS) {
                    int rx = ChunkPos.getX(entry.getKey());
                    int rz = ChunkPos.getZ(entry.getKey());
                    com.warfront.region.army.ClusterArmyManager.ensureHqArmyInitialized(targetLevel, this, rx, rz, state);
                }
            }
        }

        // 2. Scan procedural regions around active players & perimeter Humanity regions (deduplicated & using O(1) raw state)
        List<Region> humanityRegions = getRegionsOwnedBy(Faction.HUMANITY);
        Set<Long> humanityKeys = new HashSet<>();
        for (Region hr : humanityRegions) {
            humanityKeys.add(ChunkPos.asLong(hr.x(), hr.z()));
        }

        List<ChunkPos> scanOrigins = new ArrayList<>();
        Set<Long> originKeys = new HashSet<>();

        if (level != null && level.getServer() != null) {
            for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
                if (player.level() == level) {
                    int prx = Math.floorDiv(player.chunkPosition().x, 8);
                    int prz = Math.floorDiv(player.chunkPosition().z, 8);
                    if (originKeys.add(ChunkPos.asLong(prx, prz))) {
                        scanOrigins.add(new ChunkPos(prx, prz));
                    }
                }
            }
        }
        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        for (Region hr : humanityRegions) {
            boolean isPerimeter = false;
            for (int[] off : cardinalOffsets) {
                if (!humanityKeys.contains(ChunkPos.asLong(hr.x() + off[0], hr.z() + off[1]))) {
                    isPerimeter = true;
                    break;
                }
            }
            if (isPerimeter && originKeys.add(ChunkPos.asLong(hr.x(), hr.z()))) {
                scanOrigins.add(new ChunkPos(hr.x(), hr.z()));
            }
        }

        int scanRadius = 15;
        Set<Long> scannedCoords = new HashSet<>();
        for (ChunkPos origin : scanOrigins) {
            for (int rx = origin.x - scanRadius; rx <= origin.x + scanRadius; rx++) {
                for (int rz = origin.z - scanRadius; rz <= origin.z + scanRadius; rz++) {
                    if (scannedCoords.add(ChunkPos.asLong(rx, rz))) {
                        RegionState reg = getRawOrSavedRegionStateForBaseDet(targetLevel, rx, rz);
                        if (reg.owner() == faction && reg.clusterId() != 0L) {
                            set.add(reg.clusterId());
                            if (reg.baseType() == BaseType.HEADQUARTERS) {
                                com.warfront.region.army.ClusterArmyManager.ensureHqArmyInitialized(targetLevel, this, rx, rz, reg);
                            }
                        }
                    }
                }
            }
        }

        return set;
    }

    private void migrateLegacyClusterIds() {
        boolean changed = false;
        Set<Long> visited = new HashSet<>();

        for (Map.Entry<Long, RegionState> entry : regions.entrySet()) {
            long regionId = entry.getKey();
            RegionState state = entry.getValue();

            if (state.owner() == Faction.PILLAGER_CONQUERORS && state.clusterId() == 0L && !visited.contains(regionId)) {
                long newClusterId = regionId;
                Queue<Long> queue = new ArrayDeque<>();
                queue.add(regionId);
                visited.add(regionId);

                int[][] offsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
                while (!queue.isEmpty()) {
                    long currKey = queue.poll();
                    RegionState currState = regions.get(currKey);

                    if (currState != null && currState.owner() == Faction.PILLAGER_CONQUERORS) {
                        regions.put(currKey, new RegionState(currState.owner(), currState.stability(), currState.resistance(), currState.baseType(), newClusterId, currState.baseAnchor(), currState.basePlaced()));
                        for (int sx = 0; sx <= 1; sx++) {
                            for (int sz = 0; sz <= 1; sz++) {
                                long subKey = subRegionKeyFromRegionId(currKey, sx, sz);
                                SubRegionState subState = subRegions.get(subKey);
                                if (subState != null) {
                                    subRegions.put(subKey, new SubRegionState(subState.owner(), subState.stability(), subState.underSiege(), newClusterId));
                                }
                            }
                        }

                        int rx = ChunkPos.getX(currKey);
                        int rz = ChunkPos.getZ(currKey);
                        for (int[] off : offsets) {
                            long nKey = ChunkPos.asLong(rx + off[0], rz + off[1]);
                            if (!visited.contains(nKey)) {
                                RegionState nState = regions.get(nKey);
                                if (nState != null && nState.owner() == Faction.PILLAGER_CONQUERORS && nState.clusterId() == 0L) {
                                    visited.add(nKey);
                                    queue.add(nKey);
                                }
                            }
                        }
                    }
                }
                changed = true;
            }
        }

        if (changed) {
            setDirty();
        }
    }

    public void checkAndExecuteGambit(ServerLevel level, int claimedRegionX, int claimedRegionZ) {
        List<Long> resolvedTargetIds = new ArrayList<>();

        for (Map.Entry<Long, SiegeCampaign> entry : activeSieges.entrySet()) {
            SiegeCampaign campaign = entry.getValue();
            if (campaign.attacker() != Faction.HUMANITY) {
                for (SourcePos src : campaign.sources()) {
                    if (src.x() == claimedRegionX && src.z() == claimedRegionZ) {
                        resolvedTargetIds.add(entry.getKey());
                        break;
                    }
                }
            }
        }

        if (!resolvedTargetIds.isEmpty()) {
            for (long targetId : resolvedTargetIds) {
                SiegeCampaign campaign = activeSieges.get(targetId);
                if (campaign != null) {
                    int targetX = campaign.targetRegionX();
                    int targetZ = campaign.targetRegionZ();

                    // Cancel the AI siege on target region & clear underSiege status -> Defense Auto-Won!
                    setRegionSiege(targetX, targetZ, false);

                    String logMsg = String.format("§aStaging region captured: Region (%d, %d). Siege defense cleared for Region (%d, %d).",
                            claimedRegionX, claimedRegionZ, targetX, targetZ);
                    addLog(logMsg);

                    com.warfront.Warfront.LOGGER.info("Staging region captured: Region ({}, {}). Siege defense cleared for Region ({}, {}).",
                            claimedRegionX, claimedRegionZ, targetX, targetZ);
                }
            }
            com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
    }

    /**
     * Dynamically re-evaluates all active siege campaigns and their staging sources.
     * If an attacking faction loses staging regions, flank assaults step down to standard attacks.
     * If 0 bordering staging regions remain, the attack collapses and cancels cleanly.
     */
    public void reevaluateAllActiveSiegeVectors(ServerLevel level) {
        if (level == null || activeSieges.isEmpty()) {
            return;
        }

        List<Long> siegesToCancel = new ArrayList<>();
        Map<Long, SiegeCampaign> updatedSieges = new HashMap<>();

        for (Map.Entry<Long, SiegeCampaign> entry : activeSieges.entrySet()) {
            SiegeCampaign campaign = entry.getValue();
            int trx = campaign.targetRegionX();
            int trz = campaign.targetRegionZ();

            if (campaign.attacker() == Faction.HUMANITY) {
                UUID attackerPfId = campaign.attackerPlayerFactionId();

                List<SourcePos> currentValidSources = new ArrayList<>();
                int[][] offsets = { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
                for (int[] off : offsets) {
                    int nx = trx + off[0];
                    int nz = trz + off[1];
                    Region neighbor = regionAt(nx, nz);
                    if (neighbor.owner() == Faction.HUMANITY && (attackerPfId == null || attackerPfId.equals(neighbor.playerFactionId()))) {
                        currentValidSources.add(new SourcePos(nx, nz));
                    }
                }

                if (currentValidSources.isEmpty()) {
                    siegesToCancel.add(entry.getKey());
                } else {
                    boolean changed = currentValidSources.size() != campaign.sources().size();
                    if (!changed) {
                        for (SourcePos s : currentValidSources) {
                            if (!campaign.sources().contains(s)) {
                                changed = true;
                                break;
                            }
                        }
                    }
                    if (changed) {
                        updatedSieges.put(entry.getKey(), campaign.withSources(currentValidSources));
                    }
                }
            } else {
                // AI Attacker: check if sources are still owned by this AI faction
                List<SourcePos> currentValidSources = new ArrayList<>();
                for (SourcePos s : campaign.sources()) {
                    Region srcReg = regionAt(s.x(), s.z());
                    if (srcReg.owner() == campaign.attacker()) {
                        currentValidSources.add(s);
                    }
                }
                if (currentValidSources.isEmpty()) {
                    siegesToCancel.add(entry.getKey());
                } else if (currentValidSources.size() != campaign.sources().size()) {
                    updatedSieges.put(entry.getKey(), campaign.withSources(currentValidSources));
                }
            }
        }

        boolean anyChanges = false;
        for (long key : siegesToCancel) {
            SiegeCampaign campaign = activeSieges.remove(key);
            if (campaign != null) {
                int trx = campaign.targetRegionX();
                int trz = campaign.targetRegionZ();
                setRegionSiege(trx, trz, false);
                com.warfront.mission.ActiveCampaignMissionManager.clearCampaign(level, trx, trz);
                revertRegionSubRegionsToOwner(level, trx, trz);
                if (campaign.isFieldBattle()) {
                    com.warfront.mission.FieldBattleManager.clearHudForFieldBattle(level, trx, trz, campaign.attackerPlayerFactionId(), campaign.defenderPlayerFactionId());
                }
                addLog(level, String.format("§cAttack on Region (%d, %d) collapsed due to loss of staging territory!", trx, trz));
                anyChanges = true;
            }
        }

        for (Map.Entry<Long, SiegeCampaign> update : updatedSieges.entrySet()) {
            activeSieges.put(update.getKey(), update.getValue());
            anyChanges = true;
        }

        if (anyChanges) {
            setDirty();
            com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
    }

    public static long subRegionKey(int regionX, int regionZ, int subX, int subZ) {
        long regionId = ChunkPos.asLong(regionX, regionZ);
        return subRegionKeyFromRegionId(regionId, subX, subZ);
    }

    public static long subRegionKeyFromRegionId(long regionId, int subX, int subZ) {
        return (regionId << 2) | ((subZ & 1) << 1) | (subX & 1);
    }

    public record SourcePos(int x, int z) {
    }

    public record SiegeCampaign(
            Faction attacker,
            int targetRegionX, int targetRegionZ,
            List<SourcePos> sources,
            boolean encircled,
            long startTick,
            long durationTicks,
            int activeSubRegionsMask,
            long attackerClusterId,
            UUID attackerPlayerFactionId,
            UUID defenderPlayerFactionId,
            float attackerProgress,
            float defenderProgress,
            boolean isFieldBattle
    ) {
        public SiegeCampaign(Faction attacker, int targetRegionX, int targetRegionZ, List<SourcePos> sources, boolean encircled, long startTick) {
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, 12000L, 0xF, 0L, null, null, 0.0F, 0.0F, false);
        }

        public SiegeCampaign(Faction attacker, int targetRegionX, int targetRegionZ, List<SourcePos> sources, boolean encircled, long startTick, long durationTicks) {
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, durationTicks, 0xF, 0L, null, null, 0.0F, 0.0F, false);
        }

        public SiegeCampaign(Faction attacker, int targetRegionX, int targetRegionZ, List<SourcePos> sources, boolean encircled, long startTick, long durationTicks, int activeSubRegionsMask) {
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, durationTicks, activeSubRegionsMask, 0L, null, null, 0.0F, 0.0F, false);
        }

        public SiegeCampaign(Faction attacker, int targetRegionX, int targetRegionZ, List<SourcePos> sources, boolean encircled, long startTick, long durationTicks, int activeSubRegionsMask, long attackerClusterId) {
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, durationTicks, activeSubRegionsMask, attackerClusterId, null, null, 0.0F, 0.0F, false);
        }

        public SiegeCampaign withSources(List<SourcePos> newSources) {
            return new SiegeCampaign(
                    attacker, targetRegionX, targetRegionZ,
                    newSources, encircled,
                    startTick, durationTicks, activeSubRegionsMask, attackerClusterId,
                    attackerPlayerFactionId, defenderPlayerFactionId,
                    attackerProgress, defenderProgress, isFieldBattle
            );
        }

        public SiegeCampaign withActiveSubRegionsMask(int newActiveMask) {
            return new SiegeCampaign(
                    attacker, targetRegionX, targetRegionZ,
                    sources, encircled,
                    startTick, durationTicks, newActiveMask, attackerClusterId,
                    attackerPlayerFactionId, defenderPlayerFactionId,
                    attackerProgress, defenderProgress, isFieldBattle
            );
        }

        public SiegeCampaign withDurationTicks(long newDurationTicks) {
            return new SiegeCampaign(
                    attacker, targetRegionX, targetRegionZ,
                    sources, encircled,
                    startTick, newDurationTicks, activeSubRegionsMask, attackerClusterId,
                    attackerPlayerFactionId, defenderPlayerFactionId,
                    attackerProgress, defenderProgress, isFieldBattle
            );
        }
    }

    public record RegionState(Faction owner, float stability, float resistance, BaseType baseType, long clusterId, BlockPos baseAnchor, boolean basePlaced, UUID playerFactionId) {
        public RegionState(Faction owner, float stability, float resistance, BaseType baseType, long clusterId) {
            this(owner, stability, resistance, baseType, clusterId, null, false, null);
        }

        public RegionState(Faction owner, float stability, float resistance, BaseType baseType, long clusterId, BlockPos baseAnchor) {
            this(owner, stability, resistance, baseType, clusterId, baseAnchor, false, null);
        }

        public RegionState(Faction owner, float stability, float resistance, BaseType baseType, long clusterId, BlockPos baseAnchor, boolean basePlaced) {
            this(owner, stability, resistance, baseType, clusterId, baseAnchor, basePlaced, null);
        }
    }

    public record SubRegionState(Faction owner, float stability, boolean underSiege, long clusterId, UUID playerFactionId) {
        public SubRegionState(Faction owner, float stability, boolean underSiege, long clusterId) {
            this(owner, stability, underSiege, clusterId, null);
        }
    }

    public record Region(int x, int z, Faction owner, float stability, float resistance, BaseType baseType, long clusterId, BlockPos baseAnchor, boolean basePlaced, UUID playerFactionId) {
        public Region(int x, int z, Faction owner, float stability, float resistance, BaseType baseType, long clusterId) {
            this(x, z, owner, stability, resistance, baseType, clusterId, null, false, null);
        }

        public Region(int x, int z, Faction owner, float stability, float resistance, BaseType baseType, long clusterId, BlockPos baseAnchor) {
            this(x, z, owner, stability, resistance, baseType, clusterId, baseAnchor, false, null);
        }

        public Region(int x, int z, Faction owner, float stability, float resistance, BaseType baseType, long clusterId, BlockPos baseAnchor, boolean basePlaced) {
            this(x, z, owner, stability, resistance, baseType, clusterId, baseAnchor, basePlaced, null);
        }
    }

    public record ReinforcementState(
            int regionX, int regionZ,
            Faction owner,
            float originalStability,
            float originalResistance,
            long startTick,
            long durationTicks,
            long salt
    ) {
        public ReinforcementState(
                int regionX, int regionZ,
                Faction owner,
                float originalStability,
                float originalResistance,
                long startTick,
                long durationTicks
        ) {
            this(regionX, regionZ, owner, originalStability, originalResistance, startTick, durationTicks,
                    (startTick * 31L) ^ ((long) regionX * 10007L) ^ ((long) regionZ * 20011L) ^ 0xFEEDFACECAFEL);
        }
    }
}
