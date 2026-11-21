package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.map.MapViewType;
import com.warfront.region.RegionData;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record RequestRegionDetailsPayload(int regionX, int regionZ, int subX, int subZ, MapViewType viewType) implements CustomPacketPayload {
    public RequestRegionDetailsPayload(int regionX, int regionZ, int subX, int subZ) {
        this(regionX, regionZ, subX, subZ, MapViewType.COMMAND);
    }

    public boolean isCommandTerminalMap() {
        return viewType == MapViewType.COMMAND;
    }

    public boolean isDebugMap() {
        return viewType == MapViewType.DEBUG;
    }

    public static final Type<RequestRegionDetailsPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "request_region_details"));

    public static final StreamCodec<RegistryFriendlyByteBuf, RequestRegionDetailsPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RequestRegionDetailsPayload::regionX,
            ByteBufCodecs.VAR_INT, RequestRegionDetailsPayload::regionZ,
            ByteBufCodecs.VAR_INT, RequestRegionDetailsPayload::subX,
            ByteBufCodecs.VAR_INT, RequestRegionDetailsPayload::subZ,
            ByteBufCodecs.VAR_INT, p -> p.viewType().id(),
            (rx, rz, sx, sz, id) -> new RequestRegionDetailsPayload(rx, rz, sx, sz, MapViewType.byId(id)));

    public static void handle(RequestRegionDetailsPayload payload, IPayloadContext context) {
        ServerPlayer player = (ServerPlayer) context.player();
        if (player.serverLevel().dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            return;
        }
        MapViewType viewType = payload.viewType();

        if (!viewType.isDebug() && !isInsideMapSnapshot(player, payload.regionX(), payload.regionZ(), viewType.chunkDiameter())) {
            Warfront.LOGGER.warn("Rejected region detail request outside the map snapshot: {}, {}", payload.regionX(), payload.regionZ());
            return;
        }

        RegionData regions = RegionData.get(player.serverLevel());
        boolean isVisited = !viewType.hasFogOfWar() || regions.isRegionVisitedForPlayer(player.serverLevel(), player.getUUID(), payload.regionX(), payload.regionZ());

        if (!isVisited) {
            PacketDistributor.sendToPlayer(player, new RegionDetailsPayload(
                    payload.regionX(), payload.regionZ(), payload.subX(), payload.subZ(),
                    com.warfront.region.Faction.UNCLAIMED.id(), 0.0F, 0.0F, com.warfront.region.BaseType.NONE.id(), false, false));
        } else {
            RegionData.Region region = regions.regionAt(payload.regionX(), payload.regionZ());
            RegionData.SubRegionState subState = regions.subRegionAt(payload.regionX(), payload.regionZ(), payload.subX(), payload.subZ());
            float effectiveResistance = regions.calculateEffectiveResistance(payload.regionX(), payload.regionZ());
            float effectiveStability = regions.calculateEffectiveStability(payload.regionX(), payload.regionZ());

            long remainingTicks = 0L;
            RegionData.SiegeCampaign siege = regions.getActiveSieges().get(net.minecraft.world.level.ChunkPos.asLong(payload.regionX(), payload.regionZ()));
            if (siege != null) {
                long elapsed = player.serverLevel().getGameTime() - siege.startTick();
                remainingTicks = Math.max(0L, siege.durationTicks() - elapsed);
            }

            com.warfront.faction.PlayerFaction pf = com.warfront.faction.PlayerFactionData.get(player.serverLevel()).getFactionByPlayer(player.getUUID());
            java.util.UUID pfId = (pf != null) ? pf.getId() : null;

            RegionData.Region playerRegion = regions.regionAt(player.blockPosition());
            boolean playerInFactionRegion = (pfId != null) && (playerRegion.owner() == com.warfront.region.Faction.HUMANITY) && pfId.equals(playerRegion.playerFactionId());

            int dominoThreshold = regions.calculateDominoThreshold(payload.regionX(), payload.regionZ());
            int reachableMask = regions.computeReachableMask(payload.regionX(), payload.regionZ(), pfId);
            int conqueredMask = regions.computeConqueredMask(payload.regionX(), payload.regionZ(), pfId);
            boolean regionReachable = regions.isRegionReachable(payload.regionX(), payload.regionZ(), pfId);
            int existingSiegeMask = 0;
            if (siege != null) {
                if (siege.attacker() == com.warfront.region.Faction.HUMANITY) {
                    existingSiegeMask = siege.activeSubRegionsMask() & ~conqueredMask;
                } else {
                    existingSiegeMask = com.warfront.mission.ActiveCampaignMissionManager.getActiveSubRegionsMask(payload.regionX(), payload.regionZ());
                }
            }

            int attackerFactionId = (siege != null) ? siege.attacker().id() : com.warfront.region.Faction.UNCLAIMED.id();

            boolean isAwaitingReinf = regions.hasActiveReinforcement(payload.regionX(), payload.regionZ());
            long reinfRemainingTicks = 0L;
            boolean isEncircled = regions.isEncircled(payload.regionX(), payload.regionZ(), region.owner());
            if (isAwaitingReinf) {
                RegionData.ReinforcementState rs = regions.getReinforcement(payload.regionX(), payload.regionZ());
                if (rs != null) {
                    long elapsed = player.serverLevel().getGameTime() - rs.startTick();
                    reinfRemainingTicks = Math.max(0L, rs.durationTicks() - elapsed);
                }
            }

            long missionSeed = regions.calculateMissionSeed(region.x(), region.z());
            net.minecraft.core.BlockPos baseAnchor = region.baseAnchor();

            String playerFactionName = "";
            if (region.playerFactionId() != null) {
                com.warfront.faction.PlayerFaction ownerPf = com.warfront.faction.PlayerFactionData.get(player.serverLevel()).getFactionById(region.playerFactionId());
                if (ownerPf != null) {
                    playerFactionName = ownerPf.getName();
                }
            } else if (siege != null && siege.defenderPlayerFactionId() != null) {
                com.warfront.faction.PlayerFaction defPf = com.warfront.faction.PlayerFactionData.get(player.serverLevel()).getFactionById(siege.defenderPlayerFactionId());
                if (defPf != null) {
                    playerFactionName = defPf.getName();
                }
            }

            String attackerFactionName = "";
            boolean isFieldBattle = false;
            float attackerProgress = 0.0F;
            float defenderProgress = 0.0F;
            if (siege != null) {
                if (siege.attackerPlayerFactionId() != null) {
                    com.warfront.faction.PlayerFaction apf = com.warfront.faction.PlayerFactionData.get(player.serverLevel()).getFactionById(siege.attackerPlayerFactionId());
                    if (apf != null) {
                        attackerFactionName = apf.getName();
                    }
                }
                isFieldBattle = siege.isFieldBattle();
                attackerProgress = siege.attackerProgress();
                defenderProgress = siege.defenderProgress();
            }

            String terrainName = com.warfront.region.terrain.TerrainClassifier.getRegionTerrainName(player.serverLevel(), region.x(), region.z());

            int subTerrainsPacked = 0;
            int subElevationsPacked = 0;
            for (int i = 0; i < 4; i++) {
                int sx = i % 2;
                int sz = i / 2;
                com.warfront.region.terrain.TerrainClassifier.SubRegionTerrainData subData =
                        com.warfront.region.terrain.TerrainClassifier.getSubRegionTerrain(player.serverLevel(), region.x(), region.z(), sx, sz);
                int tOrd = subData.primary().ordinal();
                subTerrainsPacked |= ((tOrd & 0xF) << (i * 4));

                int subCenterCX = (region.x() * 8) + (sx * 4) + 2;
                int subCenterCZ = (region.z() * 8) + (sz * 4) + 2;
                int elev = com.warfront.region.terrain.BiomeElevation.getChunkElevation(
                        player.serverLevel(), subCenterCX, subCenterCZ, player.serverLevel().getBiome(new net.minecraft.core.BlockPos(subCenterCX * 16 + 8, player.serverLevel().getSeaLevel(), subCenterCZ * 16 + 8)));
                subElevationsPacked |= ((Math.clamp(elev, 0, 255) & 0xFF) << (i * 8));
            }

            Warfront.LOGGER.debug("Sending details for sub-region ({}, {}, sub: {}, {})", region.x(), region.z(), payload.subX(), payload.subZ());
            com.warfront.region.army.ClusterArmy stationedArmy = regions.getArmyAt(region.x(), region.z());
            boolean hasArmy = (stationedArmy != null && stationedArmy.faction() == region.owner());
            int armyOrdinal = hasArmy ? stationedArmy.ordinalIndex() : 0;
            int armyEpithet = hasArmy ? stationedArmy.epithetIndex() : 0;
            boolean readyToCollapse = pfId != null
                    && siege != null
                    && siege.attacker() == com.warfront.region.Faction.HUMANITY
                    && (siege.attackerPlayerFactionId() == null || pfId.equals(siege.attackerPlayerFactionId()))
                    && regions.canCollapseRegion(region.x(), region.z());

            PacketDistributor.sendToPlayer(player, new RegionDetailsPayload(
                    region.x(), region.z(), payload.subX(), payload.subZ(),
                    region.owner().id(), effectiveStability, effectiveResistance,
                    region.baseType().id(), (siege != null), true,
                    remainingTicks, dominoThreshold, reachableMask, regionReachable, existingSiegeMask, conqueredMask,
                    attackerFactionId, isAwaitingReinf, reinfRemainingTicks, isEncircled,
                    baseAnchor, missionSeed,
                    com.warfront.mission.MissionProfile.calculateBaseSeed(regions.getWorldSeed(), region.x(), region.z(), baseAnchor),
                    playerFactionName, attackerFactionName, isFieldBattle, attackerProgress, defenderProgress,
                    playerInFactionRegion, terrainName,
                    subTerrainsPacked, subElevationsPacked,
                    hasArmy, armyOrdinal, armyEpithet,
                    readyToCollapse));
        }
    }

    private static boolean isInsideMapSnapshot(ServerPlayer player, int regionX, int regionZ, int diameter) {
        int chunksPerRegion = RegionData.REGION_SIZE_BLOCKS / 16;
        int mapOriginX = player.chunkPosition().x - diameter / 2;
        int mapOriginZ = player.chunkPosition().z - diameter / 2;
        int regionStartX = regionX * chunksPerRegion;
        int regionStartZ = regionZ * chunksPerRegion;
        return regionStartX < mapOriginX + diameter
                && regionStartX + chunksPerRegion > mapOriginX
                && regionStartZ < mapOriginZ + diameter
                && regionStartZ + chunksPerRegion > mapOriginZ;
    }

    @Override
    public Type<RequestRegionDetailsPayload> type() {
        return TYPE;
    }
}
