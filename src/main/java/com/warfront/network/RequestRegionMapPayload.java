package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.map.MapViewType;
import com.warfront.region.RegionData;
import com.warfront.region.terrain.RegionBiomeCache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record RequestRegionMapPayload(MapViewType viewType) implements CustomPacketPayload {
    private static final Map<UUID, MapViewType> ACTIVE_MAP_SESSIONS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_EXPLICIT_REQUEST_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Set<Long>> SENT_TERRAIN_REGIONS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> PLAYER_TERRAIN_SESSION = new ConcurrentHashMap<>();
    private static final long MIN_EXPLICIT_REQUEST_INTERVAL_TICKS = 10L;

    public RequestRegionMapPayload() {
        this(MapViewType.COMMAND);
    }

    public static final Type<RequestRegionMapPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "request_region_map"));

    public static final StreamCodec<RegistryFriendlyByteBuf, RequestRegionMapPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, p -> p.viewType().id(),
            id -> new RequestRegionMapPayload(MapViewType.byId(id)));

    public static void setActiveSession(ServerPlayer player, MapViewType viewType) {
        if (player != null && viewType != null) {
            ACTIVE_MAP_SESSIONS.put(player.getUUID(), viewType);
        }
    }

    public static void clearActiveSession(ServerPlayer player) {
        if (player != null) {
            UUID id = player.getUUID();
            ACTIVE_MAP_SESSIONS.remove(id);
            LAST_EXPLICIT_REQUEST_TICK.remove(id);
        }
    }

    public static void clearPlayerTerrainCache(UUID playerId) {
        if (playerId != null) {
            SENT_TERRAIN_REGIONS.remove(playerId);
            PLAYER_TERRAIN_SESSION.remove(playerId);
        }
    }

    public static void clearSessionsAndRateLimits() {
        ACTIVE_MAP_SESSIONS.clear();
        LAST_EXPLICIT_REQUEST_TICK.clear();
        SENT_TERRAIN_REGIONS.clear();
        PLAYER_TERRAIN_SESSION.clear();
    }

    public static boolean canUseDebugMap(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        if (player.hasPermissions(2) || player.isCreative()) {
            return true;
        }
        return player.getMainHandItem().getItem() instanceof com.warfront.item.TestingMapTerminalItem
                || player.getOffhandItem().getItem() instanceof com.warfront.item.TestingMapTerminalItem;
    }

    public static MapViewType getActiveSession(ServerPlayer player) {
        if (player == null) return null;
        return ACTIVE_MAP_SESSIONS.get(player.getUUID());
    }

    public static void handle(RequestRegionMapPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        if (payload.viewType().isDebug() && !canUseDebugMap(player)) {
            Warfront.LOGGER.warn("Rejected unauthorized DEBUG map snapshot request from {}", player.getName().getString());
            return;
        }
        long now = player.serverLevel().getGameTime();
        Long last = LAST_EXPLICIT_REQUEST_TICK.get(player.getUUID());
        if (last != null && now >= last && now - last < MIN_EXPLICIT_REQUEST_INTERVAL_TICKS) {
            return;
        }
        LAST_EXPLICIT_REQUEST_TICK.put(player.getUUID(), now);
        sendSnapshot(player, payload.viewType(), true);
    }

    public static void sendSnapshot(ServerPlayer player, MapViewType viewType, boolean isExplicitRequest) {
        setActiveSession(player, viewType);
        if (player.serverLevel().dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            ServerLevel overworld = player.server.overworld();
            List<net.minecraft.network.chat.Component> logMessages = (overworld != null)
                    ? RegionData.get(overworld).getWarfrontLogs()
                    : java.util.Collections.emptyList();

            int diameter = viewType.chunkDiameter();
            int centerX = player.chunkPosition().x;
            int centerZ = player.chunkPosition().z;
            PacketDistributor.sendToPlayer(player, new RegionMapPayload(
                    centerX, centerZ,
                    centerX - diameter / 2, centerZ - diameter / 2,
                    0, 0L, new int[0], Collections.emptyList(),
                    java.util.Collections.emptyList(),
                    java.util.Collections.emptyList(),
                    java.util.Collections.emptyList(),
                    java.util.Collections.emptyList(),
                    logMessages,
                    isExplicitRequest,
                    viewType,
                    false
            ));
            return;
        }
        buildAndSendSnapshot(player, viewType, isExplicitRequest);
    }

    private static void buildAndSendSnapshot(ServerPlayer player, MapViewType viewType, boolean isExplicitRequest) {
        long startNano = System.nanoTime();
        ServerLevel level = player.serverLevel();
        RegionData regions = RegionData.get(level);

        int diameter = viewType.chunkDiameter();
        int centerChunkX = player.chunkPosition().x;
        int centerChunkZ = player.chunkPosition().z;
        int originChunkX = centerChunkX - diameter / 2;
        int originChunkZ = centerChunkZ - diameter / 2;

        int minRegionX = Math.floorDiv(originChunkX, 8);
        int maxRegionX = Math.floorDiv(originChunkX + diameter - 1, 8);
        int minRegionZ = Math.floorDiv(originChunkZ, 8);
        int maxRegionZ = Math.floorDiv(originChunkZ + diameter - 1, 8);
        int totalRegions = (maxRegionX - minRegionX + 1) * (maxRegionZ - minRegionZ + 1);

        long sessionId = RegionBiomeCache.getSessionId(level);
        UUID playerId = player.getUUID();
        if (!Long.valueOf(sessionId).equals(PLAYER_TERRAIN_SESSION.get(playerId))) {
            SENT_TERRAIN_REGIONS.put(playerId, ConcurrentHashMap.newKeySet());
            PLAYER_TERRAIN_SESSION.put(playerId, sessionId);
        }
        Set<Long> sentSet = SENT_TERRAIN_REGIONS.computeIfAbsent(playerId, k -> ConcurrentHashMap.newKeySet());

        List<RegionMapPayload.RegionTerrainPacketData> terrainTiles = new ArrayList<>();
        List<RegionMapPayload.RegionTileData> regionTiles = new ArrayList<>(totalRegions);
        List<RegionMapPayload.RegionMarkerData> markers = new ArrayList<>();

        int savedCount = 0;
        int proceduralCount = 0;

        for (int rx = minRegionX; rx <= maxRegionX; rx++) {
            for (int rz = minRegionZ; rz <= maxRegionZ; rz++) {
                RegionData.RegionState state = regions.getSavedRegionState(rx, rz);
                if (state != null) {
                    savedCount++;
                } else {
                    proceduralCount++;
                    state = com.warfront.region.generator.ProceduralRegionGenerator.getInstance().generateRawRegionState(level, level.getSeed(), rx, rz);
                }

                // Fog-of-war rule: DEBUG view is always visited; COMMAND view checks persistent visited state; SCOUT view is local
                boolean isVisited = !viewType.hasFogOfWar() || regions.isRegionVisitedForPlayer(level, playerId, rx, rz);

                RegionData.SubRegionState s00 = regions.subRegionAt(rx, rz, 0, 0);
                RegionData.SubRegionState s10 = regions.subRegionAt(rx, rz, 1, 0);
                RegionData.SubRegionState s01 = regions.subRegionAt(rx, rz, 0, 1);
                RegionData.SubRegionState s11 = regions.subRegionAt(rx, rz, 1, 1);

                byte activeMissionMask = 0;
                if (com.warfront.mission.ActiveCampaignMissionManager.hasActiveMission(rx, rz, 0, 0)) activeMissionMask |= 1;
                if (com.warfront.mission.ActiveCampaignMissionManager.hasActiveMission(rx, rz, 1, 0)) activeMissionMask |= 2;
                if (com.warfront.mission.ActiveCampaignMissionManager.hasActiveMission(rx, rz, 0, 1)) activeMissionMask |= 4;
                if (com.warfront.mission.ActiveCampaignMissionManager.hasActiveMission(rx, rz, 1, 1)) activeMissionMask |= 8;

                long clusterId = state.clusterId();
                if (clusterId == 0L) {
                    if (s00.clusterId() != 0L) clusterId = s00.clusterId();
                    else if (s10.clusterId() != 0L) clusterId = s10.clusterId();
                    else if (s01.clusterId() != 0L) clusterId = s01.clusterId();
                    else if (s11.clusterId() != 0L) clusterId = s11.clusterId();
                }

                regionTiles.add(new RegionMapPayload.RegionTileData(
                        rx, rz, isVisited,
                        (byte) s00.owner().id(),
                        (byte) s10.owner().id(),
                        (byte) s01.owner().id(),
                        (byte) s11.owner().id(),
                        activeMissionMask,
                        clusterId
                ));

                if (isVisited) {
                    boolean hasArmy = regions.hasArmyAt(rx, rz);
                    if (state.baseTier() != com.warfront.region.BaseTier.BASE_TIER_0 || hasArmy) {
                        markers.add(new RegionMapPayload.RegionMarkerData(rx, rz, state.owner().id(), state.baseTier().id(), hasArmy));
                    }
                    long regKey = ChunkPos.asLong(rx, rz);
                    if (!sentSet.contains(regKey)) {
                        RegionBiomeCache.RegionBiomeTile tile = RegionBiomeCache.getOrComputeTile(level, rx, rz);
                        terrainTiles.add(new RegionMapPayload.RegionTerrainPacketData(
                                rx, rz, tile.quartBiomeIndices(), tile.chunkElevations()));
                        sentSet.add(regKey);
                    }
                }
            }
        }

        int[] biomePaletteRgb = RegionBiomeCache.snapshotPaletteRgb();

        List<RegionMapPayload.SiegeArrowData> siegeArrows = new ArrayList<>();
        List<RegionMapPayload.ActiveWarData> activeWars = new ArrayList<>();
        for (RegionData.SiegeCampaign campaign : regions.getActiveSieges().values()) {
            int trx = campaign.targetRegionX();
            int trz = campaign.targetRegionZ();

            boolean warPermitted = !viewType.hasFogOfWar() || regions.isRegionVisitedForPlayer(level, playerId, trx, trz);
            if (warPermitted) {
                RegionData.Region targetReg = regions.regionAt(trx, trz);
                boolean isDefense = (campaign.attacker() != com.warfront.region.Faction.HUMANITY)
                        && (targetReg.owner() == com.warfront.region.Faction.HUMANITY || targetReg.owner() == com.warfront.region.Faction.UNCLAIMED);
                activeWars.add(new RegionMapPayload.ActiveWarData(trx, trz, campaign.attacker().id(), isDefense));
            }

            for (RegionData.SourcePos src : campaign.sources()) {
                // Fog-of-war rule: Siege arrows ONLY included if DEBUG view OR if source or target region is VISITED by player (or player attack)
                boolean arrowPermitted = !viewType.hasFogOfWar() || regions.isRegionVisitedForPlayer(level, playerId, src.x(), src.z()) || regions.isRegionVisitedForPlayer(level, playerId, trx, trz)
                        || (campaign.attacker() == com.warfront.region.Faction.HUMANITY);
                if (arrowPermitted) {
                    siegeArrows.add(new RegionMapPayload.SiegeArrowData(
                            src.x(), src.z(),
                            trx, trz,
                            campaign.encircled()
                    ));
                }
            }
        }

        List<net.minecraft.network.chat.Component> logMessages = regions.getWarfrontLogs();

        long elapsedMs = (System.nanoTime() - startNano) / 1_000_000L;
        Warfront.LOGGER.info("Map Snapshot ({}) built in {} ms: {} total regions ({} saved, {} procedural), {} new terrain tiles",
                viewType.name(), elapsedMs, totalRegions, savedCount, proceduralCount, terrainTiles.size());

        PacketDistributor.sendToPlayer(player, new RegionMapPayload(
                centerChunkX, centerChunkZ, originChunkX, originChunkZ, diameter,
                sessionId, biomePaletteRgb, terrainTiles,
                regionTiles, markers, siegeArrows, activeWars, logMessages, isExplicitRequest, viewType, true));
    }

    /**
     * Broadcasts live updates when strategic events occur (attack starts, ends, timeouts).
     * Sends snapshot tailored strictly to each active player's current MapViewType.
     */
    public static void notifyActiveMapTerminals(ServerLevel level) {
        if (level == null || level.getServer() == null) return;
        for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
            MapViewType activeType = getActiveSession(player);
            if (activeType != null) {
                sendSnapshot(player, activeType, false);
            }
        }
    }

    @Override
    public Type<RequestRegionMapPayload> type() {
        return TYPE;
    }
}
