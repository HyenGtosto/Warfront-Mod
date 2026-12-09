package com.warfront.region;

import com.warfront.mission.ActiveSubRegionProgress;

import com.warfront.Warfront;
import com.warfront.region.generator.ProceduralRegionGenerator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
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
    public static final long POST_CAPTURE_GRACE_TICKS = 5L * 60L * 20L;

    /**
     * Encodes coordinates into a guaranteed non-zero cluster ID so grid cell (0, 0)
     * never collides with the 0L "unassigned/wildcard" sentinel.
     */
    public static long encodeClusterId(int x, int z) {
        long encoded = ChunkPos.asLong(x, z) ^ 0x9E3779B97F4A7C15L;
        return encoded == 0L ? 1L : encoded;
    }
    private static final String DATA_FILE_ID = "warfront_regions_128_v2";
    private static final String REGIONS_TAG = "regions";
    private static final String SUB_REGIONS_TAG = "sub_regions";
    private static final String SIEGES_TAG = "sieges";
    private static final String LOGS_TAG = "warfront_logs";
    private static final String INTEL_ENTRIES_TAG = "intel_entries";
    private static final int MAX_STORED_INTEL_LOGS = 200;
    private static final int MAX_VISIBLE_INTEL_LOGS = 30;
    private static final String REGION_TAG = "region";
    private static final String SUB_X_TAG = "sub_x";
    private static final String SUB_Z_TAG = "sub_z";
    private static final String FACTION_TAG = "faction";
    private static final String STABILITY_TAG = "stability";
    private static final String RESISTANCE_TAG = "resistance";
    private static final String BASE_TIER_TAG = "base_tier";
    private static final String SIEGE_TAG = "under_siege";
    private static final String DIFFICULTY_TAG = "warfront_difficulty";
    private static final Factory<RegionData> FACTORY = new Factory<>(RegionData::new, RegionData::load);

    private final Map<Long, RegionState> regions = new HashMap<>();
    private final Map<Long, SubRegionState> subRegions = new HashMap<>();
    private final Map<Long, SiegeCampaign> activeSieges = new HashMap<>();
    private final Map<Long, ReinforcementState> activeReinforcements = new HashMap<>();
    private final Map<Faction, Map<Long, Integer>> factionRetaliationWeights = new EnumMap<>(Faction.class);
    private final Map<Long, Long> postCaptureGraceUntil = new HashMap<>();
    public record IntelLogEntry(Component message, Set<UUID> visibleToFactions) {
        public IntelLogEntry {
            message = (message != null) ? message : Component.empty();
            visibleToFactions = (visibleToFactions != null) ? Set.copyOf(visibleToFactions) : Set.of();
        }
    }

    private final List<IntelLogEntry> warfrontLogs = new ArrayList<>();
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
    private WarfrontDifficulty difficulty = WarfrontDifficulty.NORMAL;
    private long worldSeed;
    private transient ServerLevel level;
    private transient boolean logsMigrated = false;
    private static final Set<Long> FAILED_HQ_UPGRADE_ANCHORS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static void clearSessionCaches() {
        FAILED_HQ_UPGRADE_ANCHORS.clear();
    }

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
        data.logsMigrated = true;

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
            BaseTier baseTier = BaseTier.byId(regionTag.getInt(BASE_TIER_TAG));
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
                boolean pendingTierUpgradeCleanup = regionTag.getBoolean("pending_tier_upgrade_cleanup");
                data.regions.put(regionTag.getLong(REGION_TAG), new RegionState(
                        faction,
                        Math.clamp(rawStab, 0.0F, 100.0F),
                        Math.clamp(rawRes, 0.0F, 100.0F),
                        baseTier,
                        clusterId,
                        baseAnchor,
                        basePlaced,
                        playerFactionId,
                        pendingTierUpgradeCleanup));
            } else {
                data.regions.put(regionTag.getLong(REGION_TAG), new RegionState(
                        Faction.UNCLAIMED, 0.0F, 0.0F, BaseTier.BASE_TIER_0, 0L, null, false, null));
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
            int defendedSubRegionsMask = sTag.contains("defended_sub_mask", Tag.TAG_INT)
                    ? (sTag.getInt("defended_sub_mask") & 0xF)
                    : 0;
            int lostSubRegionsMask = sTag.contains("lost_sub_mask", Tag.TAG_INT)
                    ? (sTag.getInt("lost_sub_mask") & 0xF)
                    : 0;
            defendedSubRegionsMask &= ~lostSubRegionsMask;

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
                    isFieldBattle,
                    defendedSubRegionsMask,
                    lostSubRegionsMask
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

        if (tag.contains(INTEL_ENTRIES_TAG, Tag.TAG_LIST)) {
            ListTag intelTag = tag.getList(INTEL_ENTRIES_TAG, Tag.TAG_COMPOUND);
            for (int index = 0; index < intelTag.size(); index++) {
                CompoundTag entryTag = intelTag.getCompound(index);
                String raw = entryTag.getString("msg");
                Component parsed = null;
                if (raw != null && !raw.isEmpty()) {
                    try {
                        parsed = Component.Serializer.fromJson(raw, registries);
                    } catch (Exception ignored) {
                    }
                }
                Set<UUID> factions = new HashSet<>();
                if (entryTag.contains("factions", Tag.TAG_LIST)) {
                    ListTag fList = entryTag.getList("factions", Tag.TAG_STRING);
                    for (int f = 0; f < fList.size(); f++) {
                        try {
                            factions.add(UUID.fromString(fList.getString(f)));
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                data.warfrontLogs.add(new IntelLogEntry(
                        parsed != null ? parsed : Component.literal(raw != null ? raw : ""),
                        factions));
            }
        } else {
            ListTag logsTag = tag.getList(LOGS_TAG, Tag.TAG_STRING);
            for (int index = 0; index < logsTag.size(); index++) {
                String raw = logsTag.getString(index);
                Component parsed = null;
                if (raw != null && !raw.isEmpty()) {
                    try {
                        parsed = Component.Serializer.fromJson(raw, registries);
                    } catch (Exception ignored) {
                    }
                }
                // Legacy untagged entries stay restricted to OP DEBUG view
                data.warfrontLogs.add(new IntelLogEntry(
                        parsed != null ? parsed : Component.literal(raw != null ? raw : ""),
                        Set.of()));
            }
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

        ListTag legacyRetTag = tag.getList("zombie_retaliation", Tag.TAG_COMPOUND);
        if (!legacyRetTag.isEmpty()) {
            Map<Long, Integer> zombieMap = data.factionRetaliationWeights.computeIfAbsent(Faction.UNDEAD_HORDE, k -> new HashMap<>());
            for (int index = 0; index < legacyRetTag.size(); index++) {
                CompoundTag rTag = legacyRetTag.getCompound(index);
                int weight = rTag.getInt("weight");
                if (weight > 0) {
                    zombieMap.put(rTag.getLong("region_id"), weight);
                }
            }
        }

        ListTag factionRetTag = tag.getList("faction_retaliation", Tag.TAG_COMPOUND);
        for (int index = 0; index < factionRetTag.size(); index++) {
            CompoundTag rTag = factionRetTag.getCompound(index);
            Faction f = Faction.byId(rTag.getInt("faction_id"));
            int weight = rTag.getInt("weight");
            if (f != null && f.isAI() && weight > 0) {
                data.factionRetaliationWeights.computeIfAbsent(f, k -> new HashMap<>())
                        .put(rTag.getLong("region_id"), weight);
            }
        }

        ListTag graceTag = tag.getList("post_capture_grace", Tag.TAG_COMPOUND);
        for (int index = 0; index < graceTag.size(); index++) {
            CompoundTag gTag = graceTag.getCompound(index);
            data.postCaptureGraceUntil.put(gTag.getLong("region_id"), gTag.getLong("until_tick"));
        }

        if (tag.contains("active_campaign_missions", Tag.TAG_LIST)) {
            ListTag activeMissionsTag = tag.getList("active_campaign_missions", Tag.TAG_COMPOUND);
            Map<Long, Map<Integer, com.warfront.mission.ActiveSubRegionProgress>> loadedMap = new HashMap<>();
            for (int i = 0; i < activeMissionsTag.size(); i++) {
                CompoundTag regTag = activeMissionsTag.getCompound(i);
                long regKey = regTag.getLong("region_key");
                ListTag subList = regTag.getList("sub_missions", Tag.TAG_COMPOUND);
                Map<Integer, com.warfront.mission.ActiveSubRegionProgress> subMap = new HashMap<>();
                for (int j = 0; j < subList.size(); j++) {
                    com.warfront.mission.ActiveSubRegionProgress p =
                            com.warfront.mission.ActiveSubRegionProgress.fromCompoundTag(subList.getCompound(j));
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
        if (tag.contains(DIFFICULTY_TAG, Tag.TAG_INT)) {
            data.difficulty = WarfrontDifficulty.byId(tag.getInt(DIFFICULTY_TAG));
        }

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
            regionTag.putInt(BASE_TIER_TAG, entry.getValue().baseTier().id());
            regionTag.putLong("cluster_id", entry.getValue().clusterId());
            if (entry.getValue().baseAnchor() != null) {
                regionTag.putInt("base_anchor_x", entry.getValue().baseAnchor().getX());
                regionTag.putInt("base_anchor_y", entry.getValue().baseAnchor().getY());
                regionTag.putInt("base_anchor_z", entry.getValue().baseAnchor().getZ());
            }
            if (entry.getValue().basePlaced()) {
                regionTag.putBoolean("base_placed", true);
            }
            if (entry.getValue().pendingTierUpgradeCleanup()) {
                regionTag.putBoolean("pending_tier_upgrade_cleanup", true);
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
            sTag.putInt("defended_sub_mask", sc.defendedSubRegionsMask() & 0xF);
            sTag.putInt("lost_sub_mask", sc.lostSubRegionsMask() & 0xF);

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

        ListTag intelTag = new ListTag();
        for (IntelLogEntry entry : warfrontLogs) {
            CompoundTag entryTag = new CompoundTag();
            entryTag.putString("msg", Component.Serializer.toJson(entry.message(), registries));
            ListTag fList = new ListTag();
            for (UUID fId : entry.visibleToFactions()) {
                fList.add(StringTag.valueOf(fId.toString()));
            }
            entryTag.put("factions", fList);
            intelTag.add(entryTag);
        }
        tag.put(INTEL_ENTRIES_TAG, intelTag);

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
        for (Map.Entry<Faction, Map<Long, Integer>> factionEntry : factionRetaliationWeights.entrySet()) {
            Faction f = factionEntry.getKey();
            if (f == null || !f.isAI()) continue;
            for (Map.Entry<Long, Integer> entry : factionEntry.getValue().entrySet()) {
                if (entry.getValue() <= 0) continue;
                CompoundTag rTag = new CompoundTag();
                rTag.putInt("faction_id", f.id());
                rTag.putLong("region_id", entry.getKey());
                rTag.putInt("weight", entry.getValue());
                retTag.add(rTag);
            }
        }
        tag.put("faction_retaliation", retTag);

        ListTag graceTag = new ListTag();
        for (Map.Entry<Long, Long> entry : postCaptureGraceUntil.entrySet()) {
            CompoundTag gTag = new CompoundTag();
            gTag.putLong("region_id", entry.getKey());
            gTag.putLong("until_tick", entry.getValue());
            graceTag.add(gTag);
        }
        tag.put("post_capture_grace", graceTag);

        ListTag activeMissionsTag = new ListTag();
        for (Map.Entry<Long, Map<Integer, com.warfront.mission.ActiveSubRegionProgress>> regEntry :
                com.warfront.mission.ActiveCampaignMissionManager.getAllActiveMissions().entrySet()) {
            CompoundTag regTag = new CompoundTag();
            regTag.putLong("region_key", regEntry.getKey());
            ListTag subList = new ListTag();
            for (com.warfront.mission.ActiveSubRegionProgress progress : regEntry.getValue().values()) {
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
        tag.putInt(DIFFICULTY_TAG, difficulty.id());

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

    public WarfrontDifficulty getDifficulty() {
        return difficulty;
    }

    public void setDifficulty(WarfrontDifficulty difficulty) {
        if (difficulty != null && this.difficulty != difficulty) {
            this.difficulty = difficulty;
            setDirty();
        }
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

    // Package-private domain service accessors
    Map<Long, RegionState> regionMap() { return regions; }
    Map<Long, SubRegionState> subRegionMap() { return subRegions; }
    Map<Long, SiegeCampaign> activeSiegeMap() { return activeSieges; }
    Map<Long, ReinforcementState> activeReinforcementMap() { return activeReinforcements; }
    Set<Long> visitedRegionSet() { return visitedRegions; }
    Map<UUID, Set<Long>> playerVisitedRegionMap() { return playerVisitedRegions; }
    Set<Long> initializedHqArmyKeySet() { return initializedHqArmyKeys; }
    ServerLevel boundLevel() { return level; }
    long rawWorldSeedField() { return worldSeed; }
    static Set<Long> failedHqUpgradeAnchors() { return FAILED_HQ_UPGRADE_ANCHORS; }
    RegionState rawOrSavedRegionStateForBaseDet(ServerLevel level, int rx, int rz) {
        return getRawOrSavedRegionStateForBaseDet(level, rx, rz);
    }

    public float calculateArmyStatBoost(int regionX, int regionZ, Faction owner) {
        return RegionBalanceCalculator.calculateArmyStatBoost(this, regionX, regionZ, owner, true);
    }

    public float calculateArmyResistanceBoost(int regionX, int regionZ, Faction owner) {
        return RegionBalanceCalculator.calculateArmyStatBoost(this, regionX, regionZ, owner, true);
    }

    public float calculateArmyStabilityBoost(int regionX, int regionZ, Faction owner) {
        return RegionBalanceCalculator.calculateArmyStatBoost(this, regionX, regionZ, owner, false);
    }

    public boolean isRegionVisited(int regionX, int regionZ) {
        return RegionVisibilityService.isRegionVisited(this, regionX, regionZ);
    }

    public void unlock3x3Around(int centerRegionX, int centerRegionZ) {
        RegionVisibilityService.unlock3x3Around(this, centerRegionX, centerRegionZ);
    }

    public void unlock3x3AroundForPlayer(UUID playerUUID, int centerRegionX, int centerRegionZ) {
        RegionVisibilityService.unlock3x3AroundForPlayer(this, playerUUID, centerRegionX, centerRegionZ);
    }

    public boolean isRegionVisitedForPlayer(ServerLevel level, UUID playerUUID, int regionX, int regionZ) {
        return RegionVisibilityService.isRegionVisitedForPlayer(this, level, playerUUID, regionX, regionZ);
    }

    public void addLog(ServerLevel level, int regionX, int regionZ, Component message) {
        ServerLevel effectiveLevel = (level != null) ? level : this.level;
        Set<UUID> visible = resolveFactionsSeeingRegion(effectiveLevel, regionX, regionZ);
        recordIntelEntry(effectiveLevel, message, visible);
    }

    public void addLog(ServerLevel level, int rx1, int rz1, int rx2, int rz2, Component message) {
        ServerLevel effectiveLevel = (level != null) ? level : this.level;
        Set<UUID> visible = new HashSet<>(resolveFactionsSeeingRegion(effectiveLevel, rx1, rz1));
        visible.addAll(resolveFactionsSeeingRegion(effectiveLevel, rx2, rz2));
        recordIntelEntry(effectiveLevel, message, visible);
    }

    public void addFactionLog(ServerLevel level, UUID factionId, Component message) {
        ServerLevel effectiveLevel = (level != null) ? level : this.level;
        Set<UUID> visible = (factionId != null) ? Set.of(factionId) : Set.of();
        recordIntelEntry(effectiveLevel, message, visible);
    }

    public void addLog(ServerLevel level, Component message) {
        recordIntelEntry(level != null ? level : this.level, message, Set.of());
    }

    private Set<UUID> resolveFactionsSeeingRegion(ServerLevel effectiveLevel, int regionX, int regionZ) {
        if (effectiveLevel == null) {
            return Set.of();
        }
        com.warfront.faction.PlayerFactionData factionData = com.warfront.faction.PlayerFactionData.get(effectiveLevel);
        if (factionData == null) {
            return Set.of();
        }
        Set<UUID> visible = new HashSet<>();
        for (com.warfront.faction.PlayerFaction pf : factionData.getAllFactions()) {
            if (RegionVisibilityService.isRegionVisitedForFaction(this, pf, regionX, regionZ)) {
                visible.add(pf.getId());
            }
        }
        return visible;
    }

    private void recordIntelEntry(ServerLevel effectiveLevel, Component message, Set<UUID> visibleToFactions) {
        if (message != null && !message.getString().isBlank()) {
            warfrontLogs.add(new IntelLogEntry(message, visibleToFactions));
            while (warfrontLogs.size() > MAX_STORED_INTEL_LOGS) {
                warfrontLogs.remove(0);
            }
            if (effectiveLevel != null) {
                WarfrontWorldLogger.logEvent(effectiveLevel, message.getString());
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

    public void addLog(Component message) {
        addLog(null, message);
    }

    public List<Component> getWarfrontLogs() {
        List<Component> result = new ArrayList<>();
        int start = Math.max(0, warfrontLogs.size() - MAX_VISIBLE_INTEL_LOGS);
        for (int i = start; i < warfrontLogs.size(); i++) {
            result.add(warfrontLogs.get(i).message());
        }
        return result;
    }

    public List<Component> getWarfrontLogsForPlayer(ServerLevel level, UUID playerUUID, boolean hasFogOfWar) {
        if (!hasFogOfWar) {
            return getWarfrontLogs();
        }
        if (level == null || playerUUID == null) {
            return List.of();
        }
        com.warfront.faction.PlayerFactionData factionData = com.warfront.faction.PlayerFactionData.get(level);
        com.warfront.faction.PlayerFaction pf = (factionData != null) ? factionData.getFactionByPlayer(playerUUID) : null;
        if (pf == null) {
            return List.of();
        }
        UUID factionId = pf.getId();
        List<Component> filtered = new ArrayList<>();
        for (IntelLogEntry entry : warfrontLogs) {
            if (entry.visibleToFactions().contains(factionId)) {
                filtered.add(entry.message());
            }
        }
        if (filtered.size() > MAX_VISIBLE_INTEL_LOGS) {
            return new ArrayList<>(filtered.subList(filtered.size() - MAX_VISIBLE_INTEL_LOGS, filtered.size()));
        }
        return filtered;
    }

    public List<Region> getRegionsOwnedBy(Faction faction) {
        List<Region> list = new ArrayList<>();
        for (Map.Entry<Long, RegionState> entry : regions.entrySet()) {
            if (entry.getValue().owner() == faction) {
                long key = entry.getKey();
                int rx = ChunkPos.getX(key);
                int rz = ChunkPos.getZ(key);
                RegionState s = entry.getValue();
                list.add(new Region(rx, rz, faction, s.stability(), s.resistance(), s.baseTier(), s.clusterId(), s.baseAnchor(), s.basePlaced(), s.playerFactionId()));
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
                list.add(new Region(rx, rz, s.owner(), s.stability(), s.resistance(), s.baseTier(), s.clusterId(), s.baseAnchor(), s.basePlaced(), s.playerFactionId()));
            }
        }
        return list;
    }

    public void addFactionRetaliation(Faction faction, int regionX, int regionZ, int boost) {
        if (faction == null || !faction.isAI() || boost <= 0) {
            return;
        }
        long key = ChunkPos.asLong(regionX, regionZ);
        Map<Long, Integer> weights = factionRetaliationWeights.computeIfAbsent(faction, k -> new HashMap<>());
        int current = weights.getOrDefault(key, 0);
        weights.put(key, Math.min(10, current + boost));
        setDirty();
    }

    public int getFactionRetaliation(Faction faction, int regionX, int regionZ) {
        if (faction == null || !faction.isAI()) {
            return 0;
        }
        Map<Long, Integer> weights = factionRetaliationWeights.get(faction);
        if (weights == null) {
            return 0;
        }
        return weights.getOrDefault(ChunkPos.asLong(regionX, regionZ), 0);
    }

    public void clearFactionRetaliation(Faction faction, int regionX, int regionZ) {
        if (faction == null) {
            return;
        }
        Map<Long, Integer> weights = factionRetaliationWeights.get(faction);
        if (weights != null && weights.remove(ChunkPos.asLong(regionX, regionZ)) != null) {
            setDirty();
        }
    }

    public void decayFactionRetaliation(Faction faction, long gameTime) {
        if (faction == null || !faction.isAI()) {
            return;
        }
        boolean changed = false;
        java.util.Iterator<Map.Entry<Long, Long>> graceIter = postCaptureGraceUntil.entrySet().iterator();
        while (graceIter.hasNext()) {
            if (graceIter.next().getValue() <= gameTime) {
                graceIter.remove();
                changed = true;
            }
        }
        Map<Long, Integer> weights = factionRetaliationWeights.get(faction);
        if (weights != null && !weights.isEmpty()) {
            java.util.Iterator<Map.Entry<Long, Integer>> iterator = weights.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<Long, Integer> entry = iterator.next();
                if (gameTime < postCaptureGraceUntil.getOrDefault(entry.getKey(), 0L)) {
                    continue;
                }
                int val = entry.getValue() - 1;
                if (val <= 0) {
                    iterator.remove();
                } else {
                    entry.setValue(val);
                }
                changed = true;
            }
        }
        if (changed) {
            setDirty();
        }
    }

    public void setPostCaptureGraceUntil(int regionX, int regionZ, long untilTick) {
        postCaptureGraceUntil.put(ChunkPos.asLong(regionX, regionZ), untilTick);
        setDirty();
    }

    public void clearPostCaptureGrace(int regionX, int regionZ) {
        if (postCaptureGraceUntil.remove(ChunkPos.asLong(regionX, regionZ)) != null) {
            setDirty();
        }
    }

    public boolean isUnderPostCaptureGrace(int regionX, int regionZ, long gameTime) {
        Long until = postCaptureGraceUntil.get(ChunkPos.asLong(regionX, regionZ));
        return until != null && gameTime < until;
    }

    public void addZombieRetaliation(int regionX, int regionZ, int boost) {
        addFactionRetaliation(Faction.UNDEAD_HORDE, regionX, regionZ, boost);
    }

    public int getZombieRetaliation(int regionX, int regionZ) {
        return getFactionRetaliation(Faction.UNDEAD_HORDE, regionX, regionZ);
    }

    public void decayZombieRetaliation() {
        long gameTime = (this.level != null) ? this.level.getGameTime() : Long.MAX_VALUE;
        decayFactionRetaliation(Faction.UNDEAD_HORDE, gameTime);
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
        } else if (state.baseTier() != BaseTier.BASE_TIER_0 && state.baseAnchor() == null) {
            // Lazy migration for legacy saved regions lacking stored base anchor
            BlockPos resolved = ProceduralRegionGenerator.getInstance()
                    .findPhysicalBaseAnchor(this.level, worldSeed, regionX, regionZ, state.baseTier()).orElse(null);
            if (resolved != null) {
                state = new RegionState(state.owner(), state.stability(), state.resistance(), state.baseTier(), state.clusterId(), resolved, state.basePlaced(), state.playerFactionId());
                regions.put(key, state);
                setDirty();
            }
        }
        return new Region(regionX, regionZ, state.owner(), state.stability(), state.resistance(), state.baseTier(), state.clusterId(), state.baseAnchor(), state.basePlaced(), state.playerFactionId());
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
            if (state.basePlaced() && state.baseTier() != BaseTier.BASE_TIER_0 && state.baseAnchor() != null) {
                long key = entry.getKey();
                int rx = ChunkPos.getX(key);
                int rz = ChunkPos.getZ(key);
                list.add(new Region(rx, rz, state.owner(), state.stability(), state.resistance(), state.baseTier(), state.clusterId(), state.baseAnchor(), state.basePlaced(), state.playerFactionId()));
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
            state = new RegionState(reg.owner(), reg.stability(), reg.resistance(), reg.baseTier(), reg.clusterId(), anchorToUse, placed, reg.playerFactionId(), false);
        } else {
            boolean keepCleanup = !placed && state.pendingTierUpgradeCleanup();
            state = new RegionState(state.owner(), state.stability(), state.resistance(), state.baseTier(), state.clusterId(), anchorToUse, placed, state.playerFactionId(), keepCleanup);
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

    public int computeSecuredMask(int regionX, int regionZ, UUID playerFactionId) {
        return RegionTopologyService.computeSecuredMask(this, regionX, regionZ, playerFactionId);
    }

    public int computeSecuredMask(int regionX, int regionZ) {
        return RegionTopologyService.computeSecuredMask(this, regionX, regionZ, null);
    }

    public int computeConqueredMask(int regionX, int regionZ, UUID playerFactionId) {
        return RegionTopologyService.computeSecuredMask(this, regionX, regionZ, playerFactionId);
    }

    public int computeConqueredMask(int regionX, int regionZ) {
        return RegionTopologyService.computeSecuredMask(this, regionX, regionZ, null);
    }

    public boolean isRegionReachable(int regionX, int regionZ, UUID playerFactionId) {
        return RegionTopologyService.isRegionReachable(this, regionX, regionZ, playerFactionId);
    }

    public boolean isRegionReachable(int regionX, int regionZ) {
        return RegionTopologyService.isRegionReachable(this, regionX, regionZ, null);
    }

    public int computeReachableMask(int regionX, int regionZ, UUID playerFactionId) {
        return RegionTopologyService.computeReachableMask(this, regionX, regionZ, playerFactionId);
    }

    public int computeReachableMask(int regionX, int regionZ) {
        return RegionTopologyService.computeReachableMask(this, regionX, regionZ, null);
    }

    public boolean hasFriendlyBorderEdge(int targetRX, int targetRZ, int neighborRX, int neighborRZ, UUID playerFactionId) {
        return RegionTopologyService.hasFriendlyBorderEdge(this, targetRX, targetRZ, neighborRX, neighborRZ, playerFactionId);
    }

    public boolean isPlayerInUnlostFactionSubRegion(BlockPos pos, UUID playerFactionId) {
        return RegionTopologyService.isPlayerInUnlostFactionSubRegion(this, pos, playerFactionId);
    }

    public void setSiege(int regionX, int regionZ, int subX, int subZ, boolean underSiege) {
        RegionCaptureService.setSiege(this, regionX, regionZ, subX, subZ, underSiege);
    }

    public void setRegionSiege(int regionX, int regionZ, boolean underSiege) {
        RegionCaptureService.setRegionSiege(this, regionX, regionZ, underSiege);
    }

    public void setRegionSiegeWithCampaign(int targetX, int targetZ, SiegeCampaign campaign) {
        RegionCaptureService.setRegionSiegeWithCampaign(this, targetX, targetZ, campaign);
    }

    public BaseTier determineBaseTierForConqueredRegion(int regionX, int regionZ, Faction faction) {
        return RegionBalanceCalculator.determineBaseTierForConqueredRegion(this, this.level, regionX, regionZ, faction);
    }

    public BaseTier determineBaseTierForConqueredRegion(ServerLevel level, int regionX, int regionZ, Faction faction) {
        return RegionBalanceCalculator.determineBaseTierForConqueredRegion(this, level, regionX, regionZ, faction);
    }

    public Optional<BlockPos> getPhysicalBaseAnchor(int regionX, int regionZ) {
        return RegionTopologyService.getPhysicalBaseAnchor(this, regionX, regionZ);
    }

    public int getBaseAnchorSubRegionIndex(int regionX, int regionZ) {
        return RegionTopologyService.getBaseAnchorSubRegionIndex(this, regionX, regionZ);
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

    public int calculateDominoThreshold(int regionX, int regionZ) {
        return RegionBalanceCalculator.calculateDominoThreshold(this, regionX, regionZ);
    }

    public long calculateAttackDurationTicks(int targetRX, int targetRZ, List<SourcePos> sources) {
        return RegionBalanceCalculator.calculateAttackDurationTicks(this, targetRX, targetRZ, sources);
    }

    public long calculateDefenseDurationTicks(int targetRX, int targetRZ, boolean encircled, List<SourcePos> sources) {
        return RegionBalanceCalculator.calculateDefenseDurationTicks(this, targetRX, targetRZ, encircled, sources);
    }

    public void claimSubRegion(int regionX, int regionZ, int subX, int subZ, Faction faction, float stability) {
        claimSubRegion(null, regionX, regionZ, subX, subZ, faction, stability, null);
    }

    public void claimSubRegion(ServerLevel level, int regionX, int regionZ, int subX, int subZ, Faction faction, float stability) {
        claimSubRegion(level, regionX, regionZ, subX, subZ, faction, stability, null);
    }

    public void claimSubRegion(ServerLevel level, int regionX, int regionZ, int subX, int subZ, Faction faction, float stability, UUID playerFactionId) {
        RegionCaptureService.claimSubRegion(this, level, regionX, regionZ, subX, subZ, faction, stability, playerFactionId);
    }

    public synchronized boolean canCollapseRegion(int regionX, int regionZ) {
        return RegionCaptureService.canCollapseRegion(this, regionX, regionZ);
    }

    public synchronized void collapseRegionForHumanity(ServerLevel level, int regionX, int regionZ, UUID winningPfId, boolean viaTimeout) {
        RegionCaptureService.collapseRegionForHumanity(this, level, regionX, regionZ, winningPfId, viaTimeout);
    }

    public int computeDefenseFrontierMask(int regionX, int regionZ) {
        return RegionTopologyService.computeDefenseFrontierMask(this, regionX, regionZ);
    }

    public int getDefenseMaxLosses(int regionX, int regionZ) {
        return RegionTopologyService.getDefenseMaxLosses(this, regionX, regionZ);
    }

    public boolean isDefenseWon(int regionX, int regionZ) {
        return RegionTopologyService.isDefenseWon(this, regionX, regionZ);
    }

    public boolean isDefenseLost(int regionX, int regionZ) {
        return RegionTopologyService.isDefenseLost(this, regionX, regionZ);
    }

    public synchronized void failDefenseSubRegion(ServerLevel level, int regionX, int regionZ, int subX, int subZ) {
        RegionCaptureService.failDefenseSubRegion(this, level, regionX, regionZ, subX, subZ);
    }

    public synchronized void concludeDefenseVictory(ServerLevel level, int regionX, int regionZ) {
        RegionCaptureService.concludeDefenseVictory(this, level, regionX, regionZ);
    }

    public synchronized void concludeDefenseDefeat(ServerLevel level, int regionX, int regionZ) {
        RegionCaptureService.concludeDefenseDefeat(this, level, regionX, regionZ);
    }

    public void setOwner(int regionX, int regionZ, Faction faction) {
        RegionCaptureService.setOwner(this, this.level, regionX, regionZ, faction);
    }

    public void setOwner(ServerLevel level, int regionX, int regionZ, Faction faction) {
        RegionCaptureService.setOwner(this, level, regionX, regionZ, faction);
    }

    public void claim(int regionX, int regionZ, Faction faction, float stability, float resistance) {
        RegionCaptureService.claim(this, null, regionX, regionZ, faction, stability, resistance, BaseTier.BASE_TIER_0, null);
    }

    public void claim(int regionX, int regionZ, Faction faction, float stability, float resistance, UUID playerFactionId) {
        RegionCaptureService.claim(this, null, regionX, regionZ, faction, stability, resistance, BaseTier.BASE_TIER_0, playerFactionId);
    }

    public void claim(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier) {
        RegionCaptureService.claim(this, level, regionX, regionZ, faction, stability, resistance, baseTier, null);
    }

    public void claim(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier, UUID playerFactionId) {
        RegionCaptureService.claim(this, level, regionX, regionZ, faction, stability, resistance, baseTier, playerFactionId);
    }

    public void setRegion(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor) {
        RegionCaptureService.setRegion(this, level, regionX, regionZ, faction, stability, resistance, baseTier, clusterId, baseAnchor, null);
    }

    public void setRegion(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor, UUID playerFactionId) {
        RegionCaptureService.setRegion(this, level, regionX, regionZ, faction, stability, resistance, baseTier, clusterId, baseAnchor, playerFactionId);
    }

    public void setRegion(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier, long clusterId) {
        RegionCaptureService.setRegion(this, level, regionX, regionZ, faction, stability, resistance, baseTier, clusterId, (UUID) null);
    }

    public void setRegion(ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier, long clusterId, UUID playerFactionId) {
        RegionCaptureService.setRegion(this, level, regionX, regionZ, faction, stability, resistance, baseTier, clusterId, playerFactionId);
    }

    public int forceApplyEnemyCluster(ServerLevel level, int centerRX, int centerRZ, Faction faction, Map<ChunkPos, BaseTier> layout) {
        return RegionCaptureService.forceApplyEnemyCluster(this, level, centerRX, centerRZ, faction, layout);
    }

    public boolean tryUpgradeBaseTier1ToTier2(ServerLevel level, int ux, int uz) {
        return RegionCaptureService.tryUpgradeBaseTier1ToTier2(this, level, ux, uz);
    }

    public void unclaim(ServerLevel level, int regionX, int regionZ) {
        RegionCaptureService.unclaim(this, level, regionX, regionZ);
    }

    public void revertRegionSubRegionsToOwner(ServerLevel level, int regionX, int regionZ) {
        RegionCaptureService.revertRegionSubRegionsToOwner(this, regionX, regionZ);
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

    public int getMandatoryBaseSubRegionsMask(int regionX, int regionZ, BaseTier baseTier, BlockPos baseAnchor) {
        return RegionTopologyService.getMandatoryBaseSubRegionsMask(regionX, regionZ, baseTier, baseAnchor);
    }

    public boolean areAllMandatoryBaseMissionsCompleted(int regionX, int regionZ, Faction faction) {
        return RegionTopologyService.areAllMandatoryBaseMissionsCompleted(this, regionX, regionZ, faction);
    }

    public boolean areAllMandatoryBaseMissionsSecured(int regionX, int regionZ, Region targetRegion) {
        return RegionTopologyService.areAllMandatoryBaseMissionsSecured(this, regionX, regionZ, targetRegion);
    }

    public void cancelReinforcement(int regionX, int regionZ) {
        RegionCaptureService.cancelReinforcement(this, regionX, regionZ);
    }

    public int countBorderingAllies(int regionX, int regionZ, Faction faction) {
        return RegionTopologyService.countBorderingAllies(this, regionX, regionZ, faction);
    }

    public boolean isEncircled(int regionX, int regionZ, Faction faction) {
        return RegionTopologyService.isEncircled(this, regionX, regionZ, faction);
    }

    public long calculateReinforcementDurationTicks(int regionX, int regionZ, Faction faction, BaseTier baseTier) {
        return RegionBalanceCalculator.calculateReinforcementDurationTicks(this, regionX, regionZ, faction, baseTier);
    }

    public float calculateSurroundingBaseBoost(int centerRX, int centerRZ, Faction faction) {
        return RegionBalanceCalculator.calculateSurroundingBaseBoost(this, centerRX, centerRZ, faction);
    }

    public float calculateEffectiveResistance(int regionX, int regionZ) {
        return RegionBalanceCalculator.calculateEffectiveResistance(this, regionX, regionZ);
    }

    public float calculateEffectiveStability(int regionX, int regionZ) {
        return RegionBalanceCalculator.calculateEffectiveStability(this, regionX, regionZ);
    }

    public long findAdjacentClusterId(int regionX, int regionZ, Faction faction) {
        return RegionTopologyService.findAdjacentClusterId(this, regionX, regionZ, faction);
    }

    public Set<Long> getAllPillagerClusterIds() {
        return RegionTopologyService.getAllClusterIds(this, null, Faction.PILLAGER_CONQUERORS);
    }

    public Set<Long> getAllPillagerClusterIds(ServerLevel level) {
        return RegionTopologyService.getAllClusterIds(this, level, Faction.PILLAGER_CONQUERORS);
    }

    public Set<Long> getAllClusterIds(ServerLevel level, Faction faction) {
        return RegionTopologyService.getAllClusterIds(this, level, faction);
    }

    public void checkAndExecuteGambit(ServerLevel level, int claimedRegionX, int claimedRegionZ) {
        RegionCaptureService.checkAndExecuteGambit(this, level, claimedRegionX, claimedRegionZ);
    }

    public void reevaluateAllActiveSiegeVectors(ServerLevel level) {
        RegionCaptureService.reevaluateAllActiveSiegeVectors(this, level);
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
            boolean isFieldBattle,
            int defendedSubRegionsMask,
            int lostSubRegionsMask
    ) {
        public SiegeCampaign(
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
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, durationTicks,
                    activeSubRegionsMask, attackerClusterId, attackerPlayerFactionId, defenderPlayerFactionId,
                    attackerProgress, defenderProgress, isFieldBattle, 0, 0);
        }

        public SiegeCampaign(Faction attacker, int targetRegionX, int targetRegionZ, List<SourcePos> sources, boolean encircled, long startTick) {
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, 12000L, 0xF, 0L, null, null, 0.0F, 0.0F, false, 0, 0);
        }

        public SiegeCampaign(Faction attacker, int targetRegionX, int targetRegionZ, List<SourcePos> sources, boolean encircled, long startTick, long durationTicks) {
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, durationTicks, 0xF, 0L, null, null, 0.0F, 0.0F, false, 0, 0);
        }

        public SiegeCampaign(Faction attacker, int targetRegionX, int targetRegionZ, List<SourcePos> sources, boolean encircled, long startTick, long durationTicks, int activeSubRegionsMask) {
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, durationTicks, activeSubRegionsMask, 0L, null, null, 0.0F, 0.0F, false, 0, 0);
        }

        public SiegeCampaign(Faction attacker, int targetRegionX, int targetRegionZ, List<SourcePos> sources, boolean encircled, long startTick, long durationTicks, int activeSubRegionsMask, long attackerClusterId) {
            this(attacker, targetRegionX, targetRegionZ, sources, encircled, startTick, durationTicks, activeSubRegionsMask, attackerClusterId, null, null, 0.0F, 0.0F, false, 0, 0);
        }

        public SiegeCampaign withSources(List<SourcePos> newSources) {
            return new SiegeCampaign(
                    attacker, targetRegionX, targetRegionZ,
                    newSources, encircled,
                    startTick, durationTicks, activeSubRegionsMask, attackerClusterId,
                    attackerPlayerFactionId, defenderPlayerFactionId,
                    attackerProgress, defenderProgress, isFieldBattle,
                    defendedSubRegionsMask, lostSubRegionsMask
            );
        }

        public SiegeCampaign withActiveSubRegionsMask(int newActiveMask) {
            return new SiegeCampaign(
                    attacker, targetRegionX, targetRegionZ,
                    sources, encircled,
                    startTick, durationTicks, newActiveMask, attackerClusterId,
                    attackerPlayerFactionId, defenderPlayerFactionId,
                    attackerProgress, defenderProgress, isFieldBattle,
                    defendedSubRegionsMask, lostSubRegionsMask
            );
        }

        public SiegeCampaign withDurationTicks(long newDurationTicks) {
            return new SiegeCampaign(
                    attacker, targetRegionX, targetRegionZ,
                    sources, encircled,
                    startTick, newDurationTicks, activeSubRegionsMask, attackerClusterId,
                    attackerPlayerFactionId, defenderPlayerFactionId,
                    attackerProgress, defenderProgress, isFieldBattle,
                    defendedSubRegionsMask, lostSubRegionsMask
            );
        }

        public SiegeCampaign withDefenseMasks(int newDefendedMask, int newLostMask) {
            int cleanLost = newLostMask & 0xF;
            int cleanDefended = (newDefendedMask & 0xF) & ~cleanLost;
            return new SiegeCampaign(
                    attacker, targetRegionX, targetRegionZ,
                    sources, encircled,
                    startTick, durationTicks, activeSubRegionsMask, attackerClusterId,
                    attackerPlayerFactionId, defenderPlayerFactionId,
                    attackerProgress, defenderProgress, isFieldBattle,
                    cleanDefended, cleanLost
            );
        }
    }

    public record RegionState(Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor, boolean basePlaced, UUID playerFactionId, boolean pendingTierUpgradeCleanup) {
        public RegionState(Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor, boolean basePlaced, UUID playerFactionId) {
            this(owner, stability, resistance, baseTier, clusterId, baseAnchor, basePlaced, playerFactionId, false);
        }

        public RegionState(Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId) {
            this(owner, stability, resistance, baseTier, clusterId, null, false, null, false);
        }

        public RegionState(Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor) {
            this(owner, stability, resistance, baseTier, clusterId, baseAnchor, false, null, false);
        }

        public RegionState(Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor, boolean basePlaced) {
            this(owner, stability, resistance, baseTier, clusterId, baseAnchor, basePlaced, null, false);
        }
    }

    public record SubRegionState(Faction owner, float stability, boolean underSiege, long clusterId, UUID playerFactionId) {
        public SubRegionState(Faction owner, float stability, boolean underSiege, long clusterId) {
            this(owner, stability, underSiege, clusterId, null);
        }
    }

    public record Region(int x, int z, Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor, boolean basePlaced, UUID playerFactionId) {
        public Region(int x, int z, Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId) {
            this(x, z, owner, stability, resistance, baseTier, clusterId, null, false, null);
        }

        public Region(int x, int z, Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor) {
            this(x, z, owner, stability, resistance, baseTier, clusterId, baseAnchor, false, null);
        }

        public Region(int x, int z, Faction owner, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor, boolean basePlaced) {
            this(x, z, owner, stability, resistance, baseTier, clusterId, baseAnchor, basePlaced, null);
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
