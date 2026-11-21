package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.client.map.RegionMapScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record RegionDetailsPayload(
        int regionX, int regionZ, int subX, int subZ,
        int factionId, float stability, float resistance,
        int baseTypeId, boolean underSiege, boolean isVisited,
        long remainingSiegeTicks, int dominoThreshold,
        int reachableMask, boolean regionReachable,
        int existingSiegeMask, int conqueredMask,
        int attackerFactionId,
        boolean isAwaitingReinforcements,
        long reinforcementRemainingTicks,
        boolean isEncircled,
        BlockPos baseAnchor,
        long missionSeed,
        long baseSeed,
        String playerFactionName,
        String attackerFactionName,
        boolean isFieldBattle,
        float attackerProgress,
        float defenderProgress,
        boolean playerInFactionRegion,
        String terrainName,
        int subTerrainsPacked,
        int subElevationsPacked,
        boolean hasArmy,
        int armyOrdinalIndex,
        int armyEpithetIndex,
        boolean readyToCollapse
) implements CustomPacketPayload {

    public RegionDetailsPayload(
            int regionX, int regionZ, int subX, int subZ,
            int factionId, float stability, float resistance,
            int baseTypeId, boolean underSiege, boolean isVisited,
            long remainingSiegeTicks, int dominoThreshold,
            int reachableMask, boolean regionReachable,
            int existingSiegeMask, int conqueredMask,
            int attackerFactionId,
            boolean isAwaitingReinforcements,
            long reinforcementRemainingTicks,
            boolean isEncircled,
            BlockPos baseAnchor,
            long missionSeed,
            long baseSeed,
            String playerFactionName,
            String attackerFactionName,
            boolean isFieldBattle,
            float attackerProgress,
            float defenderProgress,
            boolean playerInFactionRegion,
            String terrainName,
            int subTerrainsPacked,
            int subElevationsPacked,
            boolean hasArmy,
            int armyOrdinalIndex,
            int armyEpithetIndex
    ) {
        this(regionX, regionZ, subX, subZ, factionId, stability, resistance, baseTypeId, underSiege, isVisited, remainingSiegeTicks, dominoThreshold, reachableMask, regionReachable, existingSiegeMask, conqueredMask, attackerFactionId, isAwaitingReinforcements, reinforcementRemainingTicks, isEncircled, baseAnchor, missionSeed, baseSeed, playerFactionName, attackerFactionName, isFieldBattle, attackerProgress, defenderProgress, playerInFactionRegion, terrainName, subTerrainsPacked, subElevationsPacked, hasArmy, armyOrdinalIndex, armyEpithetIndex, false);
    }

    public RegionDetailsPayload(
            int regionX, int regionZ, int subX, int subZ,
            int factionId, float stability, float resistance,
            int baseTypeId, boolean underSiege, boolean isVisited,
            long remainingSiegeTicks, int dominoThreshold,
            int reachableMask, boolean regionReachable,
            int existingSiegeMask, int conqueredMask,
            int attackerFactionId,
            boolean isAwaitingReinforcements,
            long reinforcementRemainingTicks,
            boolean isEncircled,
            BlockPos baseAnchor,
            long missionSeed,
            String playerFactionName,
            String attackerFactionName,
            boolean isFieldBattle,
            float attackerProgress,
            float defenderProgress,
            boolean playerInFactionRegion,
            String terrainName,
            int subTerrainsPacked,
            int subElevationsPacked
    ) {
        this(regionX, regionZ, subX, subZ, factionId, stability, resistance, baseTypeId, underSiege, isVisited, remainingSiegeTicks, dominoThreshold, reachableMask, regionReachable, existingSiegeMask, conqueredMask, attackerFactionId, isAwaitingReinforcements, reinforcementRemainingTicks, isEncircled, baseAnchor, missionSeed, 0L, playerFactionName, attackerFactionName, isFieldBattle, attackerProgress, defenderProgress, playerInFactionRegion, terrainName, subTerrainsPacked, subElevationsPacked, false, 0, 0);
    }

    public RegionDetailsPayload(
            int regionX, int regionZ, int subX, int subZ,
            int factionId, float stability, float resistance,
            int baseTypeId, boolean underSiege, boolean isVisited,
            long remainingSiegeTicks, int dominoThreshold,
            int reachableMask, boolean regionReachable,
            int existingSiegeMask, int conqueredMask,
            int attackerFactionId,
            boolean isAwaitingReinforcements,
            long reinforcementRemainingTicks,
            boolean isEncircled,
            BlockPos baseAnchor,
            long missionSeed,
            String playerFactionName,
            String attackerFactionName,
            boolean isFieldBattle,
            float attackerProgress,
            float defenderProgress,
            boolean playerInFactionRegion,
            String terrainName,
            int subTerrainsPacked,
            int subElevationsPacked,
            boolean hasArmy,
            int armyOrdinalIndex,
            int armyEpithetIndex
    ) {
        this(regionX, regionZ, subX, subZ, factionId, stability, resistance, baseTypeId, underSiege, isVisited, remainingSiegeTicks, dominoThreshold, reachableMask, regionReachable, existingSiegeMask, conqueredMask, attackerFactionId, isAwaitingReinforcements, reinforcementRemainingTicks, isEncircled, baseAnchor, missionSeed, 0L, playerFactionName, attackerFactionName, isFieldBattle, attackerProgress, defenderProgress, playerInFactionRegion, terrainName, subTerrainsPacked, subElevationsPacked, hasArmy, armyOrdinalIndex, armyEpithetIndex);
    }

    public RegionDetailsPayload(int regionX, int regionZ, int subX, int subZ, int factionId, float stability, float resistance, int baseTypeId, boolean underSiege, boolean isVisited) {
        this(regionX, regionZ, subX, subZ, factionId, stability, resistance, baseTypeId, underSiege, isVisited, 0L, 3, 0xF, true, 0, 0, 0, false, 0L, false, null, 0L, "", "", false, 0.0F, 0.0F, false, "Unknown", 0, 0);
    }

    public RegionDetailsPayload(
            int regionX, int regionZ, int subX, int subZ,
            int factionId, float stability, float resistance,
            int baseTypeId, boolean underSiege, boolean isVisited,
            long remainingSiegeTicks, int dominoThreshold,
            int reachableMask, boolean regionReachable,
            int existingSiegeMask, int conqueredMask,
            int attackerFactionId,
            boolean isAwaitingReinforcements,
            long reinforcementRemainingTicks,
            boolean isEncircled,
            BlockPos baseAnchor,
            long missionSeed
    ) {
        this(regionX, regionZ, subX, subZ, factionId, stability, resistance, baseTypeId, underSiege, isVisited, remainingSiegeTicks, dominoThreshold, reachableMask, regionReachable, existingSiegeMask, conqueredMask, attackerFactionId, isAwaitingReinforcements, reinforcementRemainingTicks, isEncircled, baseAnchor, missionSeed, "", "", false, 0.0F, 0.0F, false, "Plains", 0, 0);
    }

    public RegionDetailsPayload(
            int regionX, int regionZ, int subX, int subZ,
            int factionId, float stability, float resistance,
            int baseTypeId, boolean underSiege, boolean isVisited,
            long remainingSiegeTicks, int dominoThreshold,
            int reachableMask, boolean regionReachable,
            int existingSiegeMask, int conqueredMask,
            int attackerFactionId,
            boolean isAwaitingReinforcements,
            long reinforcementRemainingTicks,
            boolean isEncircled,
            BlockPos baseAnchor,
            long missionSeed,
            String playerFactionName,
            String attackerFactionName,
            boolean isFieldBattle,
            float attackerProgress,
            float defenderProgress,
            boolean playerInFactionRegion
    ) {
        this(regionX, regionZ, subX, subZ, factionId, stability, resistance, baseTypeId, underSiege, isVisited, remainingSiegeTicks, dominoThreshold, reachableMask, regionReachable, existingSiegeMask, conqueredMask, attackerFactionId, isAwaitingReinforcements, reinforcementRemainingTicks, isEncircled, baseAnchor, missionSeed, playerFactionName, attackerFactionName, isFieldBattle, attackerProgress, defenderProgress, playerInFactionRegion, "Plains", 0, 0);
    }

    public RegionDetailsPayload(
            int regionX, int regionZ, int subX, int subZ,
            int factionId, float stability, float resistance,
            int baseTypeId, boolean underSiege, boolean isVisited,
            long remainingSiegeTicks, int dominoThreshold,
            int reachableMask, boolean regionReachable,
            int existingSiegeMask, int conqueredMask,
            int attackerFactionId,
            boolean isAwaitingReinforcements,
            long reinforcementRemainingTicks,
            boolean isEncircled,
            BlockPos baseAnchor,
            long missionSeed,
            String playerFactionName,
            String attackerFactionName,
            boolean isFieldBattle,
            float attackerProgress,
            float defenderProgress,
            boolean playerInFactionRegion,
            String terrainName
    ) {
        this(regionX, regionZ, subX, subZ, factionId, stability, resistance, baseTypeId, underSiege, isVisited, remainingSiegeTicks, dominoThreshold, reachableMask, regionReachable, existingSiegeMask, conqueredMask, attackerFactionId, isAwaitingReinforcements, reinforcementRemainingTicks, isEncircled, baseAnchor, missionSeed, playerFactionName, attackerFactionName, isFieldBattle, attackerProgress, defenderProgress, playerInFactionRegion, terrainName, 0, 0);
    }

    public static final Type<RegionDetailsPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "region_details"));

    public static final StreamCodec<RegistryFriendlyByteBuf, RegionDetailsPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public RegionDetailsPayload decode(RegistryFriendlyByteBuf buf) {
            int rx = ByteBufCodecs.VAR_INT.decode(buf);
            int rz = ByteBufCodecs.VAR_INT.decode(buf);
            int sx = ByteBufCodecs.VAR_INT.decode(buf);
            int sz = ByteBufCodecs.VAR_INT.decode(buf);
            int factionId = ByteBufCodecs.VAR_INT.decode(buf);
            float stability = ByteBufCodecs.FLOAT.decode(buf);
            float resistance = ByteBufCodecs.FLOAT.decode(buf);
            int baseTypeId = ByteBufCodecs.VAR_INT.decode(buf);
            boolean underSiege = ByteBufCodecs.BOOL.decode(buf);
            boolean isVisited = ByteBufCodecs.BOOL.decode(buf);
            long remainingSiegeTicks = ByteBufCodecs.VAR_LONG.decode(buf);
            int dominoThreshold = ByteBufCodecs.VAR_INT.decode(buf);
            int reachableMask = ByteBufCodecs.VAR_INT.decode(buf);
            boolean regionReachable = ByteBufCodecs.BOOL.decode(buf);
            int existingSiegeMask = ByteBufCodecs.VAR_INT.decode(buf);
            int conqueredMask = ByteBufCodecs.VAR_INT.decode(buf);
            int attackerFactionId = ByteBufCodecs.VAR_INT.decode(buf);
            boolean isAwaitingReinforcements = ByteBufCodecs.BOOL.decode(buf);
            long reinforcementRemainingTicks = ByteBufCodecs.VAR_LONG.decode(buf);
            boolean isEncircled = ByteBufCodecs.BOOL.decode(buf);

            boolean hasAnchor = buf.readBoolean();
            BlockPos baseAnchor = hasAnchor ? buf.readBlockPos() : null;
            long missionSeed = ByteBufCodecs.VAR_LONG.decode(buf);
            long baseSeed = ByteBufCodecs.VAR_LONG.decode(buf);

            String playerFactionName = ByteBufCodecs.STRING_UTF8.decode(buf);
            String attackerFactionName = ByteBufCodecs.STRING_UTF8.decode(buf);
            boolean isFieldBattle = ByteBufCodecs.BOOL.decode(buf);
            float attackerProgress = ByteBufCodecs.FLOAT.decode(buf);
            float defenderProgress = ByteBufCodecs.FLOAT.decode(buf);
            boolean playerInFactionRegion = ByteBufCodecs.BOOL.decode(buf);
            String terrainName = ByteBufCodecs.STRING_UTF8.decode(buf);
            int subTerrainsPacked = ByteBufCodecs.VAR_INT.decode(buf);
            int subElevationsPacked = ByteBufCodecs.VAR_INT.decode(buf);
            boolean hasArmy = ByteBufCodecs.BOOL.decode(buf);
            int armyOrdinalIndex = ByteBufCodecs.VAR_INT.decode(buf);
            int armyEpithetIndex = ByteBufCodecs.VAR_INT.decode(buf);
            boolean readyToCollapse = ByteBufCodecs.BOOL.decode(buf);

            return new RegionDetailsPayload(
                    rx, rz, sx, sz,
                    factionId, stability, resistance,
                    baseTypeId, underSiege, isVisited,
                    remainingSiegeTicks, dominoThreshold,
                    reachableMask, regionReachable,
                    existingSiegeMask, conqueredMask,
                    attackerFactionId,
                    isAwaitingReinforcements,
                    reinforcementRemainingTicks,
                    isEncircled,
                    baseAnchor,
                    missionSeed,
                    baseSeed,
                    playerFactionName,
                    attackerFactionName,
                    isFieldBattle,
                    attackerProgress,
                    defenderProgress,
                    playerInFactionRegion,
                    terrainName,
                    subTerrainsPacked,
                    subElevationsPacked,
                    hasArmy,
                    armyOrdinalIndex,
                    armyEpithetIndex,
                    readyToCollapse
            );
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buf, RegionDetailsPayload payload) {
            ByteBufCodecs.VAR_INT.encode(buf, payload.regionX());
            ByteBufCodecs.VAR_INT.encode(buf, payload.regionZ());
            ByteBufCodecs.VAR_INT.encode(buf, payload.subX());
            ByteBufCodecs.VAR_INT.encode(buf, payload.subZ());
            ByteBufCodecs.VAR_INT.encode(buf, payload.factionId());
            ByteBufCodecs.FLOAT.encode(buf, payload.stability());
            ByteBufCodecs.FLOAT.encode(buf, payload.resistance());
            ByteBufCodecs.VAR_INT.encode(buf, payload.baseTypeId());
            ByteBufCodecs.BOOL.encode(buf, payload.underSiege());
            ByteBufCodecs.BOOL.encode(buf, payload.isVisited());
            ByteBufCodecs.VAR_LONG.encode(buf, payload.remainingSiegeTicks());
            ByteBufCodecs.VAR_INT.encode(buf, payload.dominoThreshold());
            ByteBufCodecs.VAR_INT.encode(buf, payload.reachableMask());
            ByteBufCodecs.BOOL.encode(buf, payload.regionReachable());
            ByteBufCodecs.VAR_INT.encode(buf, payload.existingSiegeMask());
            ByteBufCodecs.VAR_INT.encode(buf, payload.conqueredMask());
            ByteBufCodecs.VAR_INT.encode(buf, payload.attackerFactionId());
            ByteBufCodecs.BOOL.encode(buf, payload.isAwaitingReinforcements());
            ByteBufCodecs.VAR_LONG.encode(buf, payload.reinforcementRemainingTicks());
            ByteBufCodecs.BOOL.encode(buf, payload.isEncircled());

            buf.writeBoolean(payload.baseAnchor() != null);
            if (payload.baseAnchor() != null) {
                buf.writeBlockPos(payload.baseAnchor());
            }
            ByteBufCodecs.VAR_LONG.encode(buf, payload.missionSeed());
            ByteBufCodecs.VAR_LONG.encode(buf, payload.baseSeed());

            ByteBufCodecs.STRING_UTF8.encode(buf, payload.playerFactionName() != null ? payload.playerFactionName() : "");
            ByteBufCodecs.STRING_UTF8.encode(buf, payload.attackerFactionName() != null ? payload.attackerFactionName() : "");
            ByteBufCodecs.BOOL.encode(buf, payload.isFieldBattle());
            ByteBufCodecs.FLOAT.encode(buf, payload.attackerProgress());
            ByteBufCodecs.FLOAT.encode(buf, payload.defenderProgress());
            ByteBufCodecs.BOOL.encode(buf, payload.playerInFactionRegion());
            ByteBufCodecs.STRING_UTF8.encode(buf, payload.terrainName() != null ? payload.terrainName() : "Plains");
            ByteBufCodecs.VAR_INT.encode(buf, payload.subTerrainsPacked());
            ByteBufCodecs.VAR_INT.encode(buf, payload.subElevationsPacked());
            ByteBufCodecs.BOOL.encode(buf, payload.hasArmy());
            ByteBufCodecs.VAR_INT.encode(buf, payload.armyOrdinalIndex());
            ByteBufCodecs.VAR_INT.encode(buf, payload.armyEpithetIndex());
            ByteBufCodecs.BOOL.encode(buf, payload.readyToCollapse());
        }
    };

    public static void handle(RegionDetailsPayload payload, IPayloadContext context) {
        if (Minecraft.getInstance().screen instanceof RegionMapScreen screen) {
            Warfront.LOGGER.debug("Received details for region {}, {}", payload.regionX(), payload.regionZ());
            screen.selectRegion(payload);
        }
    }

    @Override
    public Type<RegionDetailsPayload> type() {
        return TYPE;
    }
}
