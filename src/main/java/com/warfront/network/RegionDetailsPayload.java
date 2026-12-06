package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.region.BaseTier;
import com.warfront.region.Faction;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

public record RegionDetailsPayload(
        RegionIdentity identity,
        SiegeStatus siege,
        FieldBattleStatus fieldBattle,
        ArmyInfo army,
        TerrainInfo terrain
) implements CustomPacketPayload {

    public static RegionDetailsPayload unvisited(int regionX, int regionZ, int subX, int subZ) {
        return new RegionDetailsPayload(
                new RegionIdentity(regionX, regionZ, subX, subZ,
                        Faction.UNCLAIMED.id(), 0.0F, 0.0F, BaseTier.BASE_TIER_0.id(),
                        false, null, 0L, 0L, "", false),
                new SiegeStatus(false, 0L, 3, 0xF, true, 0, 0, 0,
                        Faction.UNCLAIMED.id(), "", false, 0L, false, false),
                new FieldBattleStatus(false, 0.0F, 0.0F),
                new ArmyInfo(false, 0, 0),
                new TerrainInfo("Unknown", 0, 0, 0L)
        );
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
            int baseTierId = ByteBufCodecs.VAR_INT.decode(buf);
            boolean isVisited = ByteBufCodecs.BOOL.decode(buf);
            boolean hasAnchor = buf.readBoolean();
            BlockPos baseAnchor = hasAnchor ? buf.readBlockPos() : null;
            long missionSeed = ByteBufCodecs.VAR_LONG.decode(buf);
            long baseSeed = ByteBufCodecs.VAR_LONG.decode(buf);
            String playerFactionName = ByteBufCodecs.STRING_UTF8.decode(buf);
            boolean playerInFactionRegion = ByteBufCodecs.BOOL.decode(buf);

            boolean underSiege = ByteBufCodecs.BOOL.decode(buf);
            long remainingSiegeTicks = ByteBufCodecs.VAR_LONG.decode(buf);
            int dominoThreshold = ByteBufCodecs.VAR_INT.decode(buf);
            int reachableMask = ByteBufCodecs.VAR_INT.decode(buf);
            boolean regionReachable = ByteBufCodecs.BOOL.decode(buf);
            int existingSiegeMask = ByteBufCodecs.VAR_INT.decode(buf);
            int conqueredMask = ByteBufCodecs.VAR_INT.decode(buf);
            int lostMask = ByteBufCodecs.VAR_INT.decode(buf);
            int attackerFactionId = ByteBufCodecs.VAR_INT.decode(buf);
            String attackerFactionName = ByteBufCodecs.STRING_UTF8.decode(buf);
            boolean isAwaitingReinforcements = ByteBufCodecs.BOOL.decode(buf);
            long reinforcementRemainingTicks = ByteBufCodecs.VAR_LONG.decode(buf);
            boolean isEncircled = ByteBufCodecs.BOOL.decode(buf);
            boolean readyToCollapse = ByteBufCodecs.BOOL.decode(buf);

            boolean isFieldBattle = ByteBufCodecs.BOOL.decode(buf);
            float attackerProgress = ByteBufCodecs.FLOAT.decode(buf);
            float defenderProgress = ByteBufCodecs.FLOAT.decode(buf);

            boolean hasArmy = ByteBufCodecs.BOOL.decode(buf);
            int armyOrdinalIndex = ByteBufCodecs.VAR_INT.decode(buf);
            int armyEpithetIndex = ByteBufCodecs.VAR_INT.decode(buf);

            String terrainName = ByteBufCodecs.STRING_UTF8.decode(buf);
            int subTerrainsPacked = ByteBufCodecs.VAR_INT.decode(buf);
            int subElevationsPacked = ByteBufCodecs.VAR_INT.decode(buf);
            long subMissionProfilesPacked = buf.readLong();

            return new RegionDetailsPayload(
                    new RegionIdentity(rx, rz, sx, sz, factionId, stability, resistance, baseTierId,
                            isVisited, baseAnchor, missionSeed, baseSeed, playerFactionName, playerInFactionRegion),
                    new SiegeStatus(underSiege, remainingSiegeTicks, dominoThreshold, reachableMask, regionReachable,
                            existingSiegeMask, conqueredMask, lostMask, attackerFactionId, attackerFactionName,
                            isAwaitingReinforcements, reinforcementRemainingTicks, isEncircled, readyToCollapse),
                    new FieldBattleStatus(isFieldBattle, attackerProgress, defenderProgress),
                    new ArmyInfo(hasArmy, armyOrdinalIndex, armyEpithetIndex),
                    new TerrainInfo(terrainName, subTerrainsPacked, subElevationsPacked, subMissionProfilesPacked)
            );
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buf, RegionDetailsPayload payload) {
            RegionIdentity id = payload.identity();
            ByteBufCodecs.VAR_INT.encode(buf, id.regionX());
            ByteBufCodecs.VAR_INT.encode(buf, id.regionZ());
            ByteBufCodecs.VAR_INT.encode(buf, id.subX());
            ByteBufCodecs.VAR_INT.encode(buf, id.subZ());
            ByteBufCodecs.VAR_INT.encode(buf, id.factionId());
            ByteBufCodecs.FLOAT.encode(buf, id.stability());
            ByteBufCodecs.FLOAT.encode(buf, id.resistance());
            ByteBufCodecs.VAR_INT.encode(buf, id.baseTierId());
            ByteBufCodecs.BOOL.encode(buf, id.isVisited());
            buf.writeBoolean(id.baseAnchor() != null);
            if (id.baseAnchor() != null) {
                buf.writeBlockPos(id.baseAnchor());
            }
            ByteBufCodecs.VAR_LONG.encode(buf, id.missionSeed());
            ByteBufCodecs.VAR_LONG.encode(buf, id.baseSeed());
            ByteBufCodecs.STRING_UTF8.encode(buf, id.playerFactionName() != null ? id.playerFactionName() : "");
            ByteBufCodecs.BOOL.encode(buf, id.playerInFactionRegion());

            SiegeStatus s = payload.siege();
            ByteBufCodecs.BOOL.encode(buf, s.underSiege());
            ByteBufCodecs.VAR_LONG.encode(buf, s.remainingSiegeTicks());
            ByteBufCodecs.VAR_INT.encode(buf, s.dominoThreshold());
            ByteBufCodecs.VAR_INT.encode(buf, s.reachableMask());
            ByteBufCodecs.BOOL.encode(buf, s.regionReachable());
            ByteBufCodecs.VAR_INT.encode(buf, s.existingSiegeMask());
            ByteBufCodecs.VAR_INT.encode(buf, s.conqueredMask());
            ByteBufCodecs.VAR_INT.encode(buf, s.lostMask());
            ByteBufCodecs.VAR_INT.encode(buf, s.attackerFactionId());
            ByteBufCodecs.STRING_UTF8.encode(buf, s.attackerFactionName() != null ? s.attackerFactionName() : "");
            ByteBufCodecs.BOOL.encode(buf, s.isAwaitingReinforcements());
            ByteBufCodecs.VAR_LONG.encode(buf, s.reinforcementRemainingTicks());
            ByteBufCodecs.BOOL.encode(buf, s.isEncircled());
            ByteBufCodecs.BOOL.encode(buf, s.readyToCollapse());

            FieldBattleStatus fb = payload.fieldBattle();
            ByteBufCodecs.BOOL.encode(buf, fb.isFieldBattle());
            ByteBufCodecs.FLOAT.encode(buf, fb.attackerProgress());
            ByteBufCodecs.FLOAT.encode(buf, fb.defenderProgress());

            ArmyInfo army = payload.army();
            ByteBufCodecs.BOOL.encode(buf, army.hasArmy());
            ByteBufCodecs.VAR_INT.encode(buf, army.armyOrdinalIndex());
            ByteBufCodecs.VAR_INT.encode(buf, army.armyEpithetIndex());

            TerrainInfo terrain = payload.terrain();
            ByteBufCodecs.STRING_UTF8.encode(buf, terrain.terrainName() != null ? terrain.terrainName() : "Plains");
            ByteBufCodecs.VAR_INT.encode(buf, terrain.subTerrainsPacked());
            ByteBufCodecs.VAR_INT.encode(buf, terrain.subElevationsPacked());
            buf.writeLong(terrain.subMissionProfilesPacked());
        }
    };

    @Override
    public Type<RegionDetailsPayload> type() {
        return TYPE;
    }

    public record RegionIdentity(
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            int factionId,
            float stability,
            float resistance,
            int baseTierId,
            boolean isVisited,
            @Nullable BlockPos baseAnchor,
            long missionSeed,
            long baseSeed,
            String playerFactionName,
            boolean playerInFactionRegion
    ) {}

    public record SiegeStatus(
            boolean underSiege,
            long remainingSiegeTicks,
            int dominoThreshold,
            int reachableMask,
            boolean regionReachable,
            int existingSiegeMask,
            int conqueredMask,
            int lostMask,
            int attackerFactionId,
            String attackerFactionName,
            boolean isAwaitingReinforcements,
            long reinforcementRemainingTicks,
            boolean isEncircled,
            boolean readyToCollapse
    ) {}

    public record FieldBattleStatus(
            boolean isFieldBattle,
            float attackerProgress,
            float defenderProgress
    ) {}

    public record ArmyInfo(
            boolean hasArmy,
            int armyOrdinalIndex,
            int armyEpithetIndex
    ) {}

    public record TerrainInfo(
            String terrainName,
            int subTerrainsPacked,
            int subElevationsPacked,
            long subMissionProfilesPacked
    ) {}
}
