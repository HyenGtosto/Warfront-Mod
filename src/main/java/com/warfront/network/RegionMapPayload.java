package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.map.MapViewType;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public record RegionMapPayload(
        int centerChunkX, int centerChunkZ,
        int originChunkX, int originChunkZ,
        int diameter,
        int[] chunkBiomeColors,
        List<RegionTileData> regions,
        List<RegionMarkerData> markers,
        List<SiegeArrowData> siegeArrows,
        List<ActiveWarData> activeWars,
        List<Component> logMessages,
        boolean isExplicitRequest,
        MapViewType viewType,
        boolean hasIntel
) implements CustomPacketPayload {

    private static final int MAX_DIAMETER = 512;

    public boolean isCommandTerminalMap() {
        return viewType == MapViewType.COMMAND;
    }

    public boolean isDebugMap() {
        return viewType == MapViewType.DEBUG;
    }

    public static final Type<RegionMapPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "region_map"));

    private static final StreamCodec<RegistryFriendlyByteBuf, RegionTileData> TILE_CODEC = new StreamCodec<>() {
        @Override
        public RegionTileData decode(RegistryFriendlyByteBuf buf) {
            int rx = buf.readVarInt();
            int rz = buf.readVarInt();
            boolean visited = buf.readBoolean();
            if (!visited) {
                return new RegionTileData(rx, rz, false, (byte) 0, (byte) 0, (byte) 0, (byte) 0, (byte) 0, 0L);
            }
            return new RegionTileData(
                    rx, rz, true,
                    buf.readByte(), buf.readByte(), buf.readByte(), buf.readByte(),
                    buf.readByte(), buf.readVarLong());
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buf, RegionTileData value) {
            buf.writeVarInt(value.regionX());
            buf.writeVarInt(value.regionZ());
            buf.writeBoolean(value.visited());
            if (value.visited()) {
                buf.writeByte(value.sub00FactionId());
                buf.writeByte(value.sub10FactionId());
                buf.writeByte(value.sub01FactionId());
                buf.writeByte(value.sub11FactionId());
                buf.writeByte(value.activeMissionMask());
                buf.writeVarLong(value.clusterId());
            }
        }
    };

    private static final StreamCodec<RegistryFriendlyByteBuf, List<RegionTileData>> TILES_CODEC = ByteBufCodecs
            .<RegistryFriendlyByteBuf, RegionTileData>list()
            .apply(TILE_CODEC);

    private static final StreamCodec<RegistryFriendlyByteBuf, RegionMarkerData> MARKER_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RegionMarkerData::regionX,
            ByteBufCodecs.VAR_INT, RegionMarkerData::regionZ,
            ByteBufCodecs.VAR_INT, RegionMarkerData::factionId,
            ByteBufCodecs.VAR_INT, RegionMarkerData::baseTierId,
            ByteBufCodecs.BOOL, RegionMarkerData::hasArmy,
            RegionMarkerData::new);

    private static final StreamCodec<RegistryFriendlyByteBuf, List<RegionMarkerData>> MARKERS_CODEC = ByteBufCodecs
            .<RegistryFriendlyByteBuf, RegionMarkerData>list()
            .apply(MARKER_CODEC);

    private static final StreamCodec<RegistryFriendlyByteBuf, SiegeArrowData> ARROW_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, SiegeArrowData::sourceRegionX,
            ByteBufCodecs.VAR_INT, SiegeArrowData::sourceRegionZ,
            ByteBufCodecs.VAR_INT, SiegeArrowData::targetRegionX,
            ByteBufCodecs.VAR_INT, SiegeArrowData::targetRegionZ,
            ByteBufCodecs.BOOL, SiegeArrowData::encircled,
            SiegeArrowData::new);

    private static final StreamCodec<RegistryFriendlyByteBuf, List<SiegeArrowData>> ARROWS_CODEC = ByteBufCodecs
            .<RegistryFriendlyByteBuf, SiegeArrowData>list()
            .apply(ARROW_CODEC);

    private static final StreamCodec<RegistryFriendlyByteBuf, ActiveWarData> WAR_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, ActiveWarData::regionX,
            ByteBufCodecs.VAR_INT, ActiveWarData::regionZ,
            ByteBufCodecs.VAR_INT, ActiveWarData::attackerFactionId,
            ByteBufCodecs.BOOL, ActiveWarData::isDefense,
            ActiveWarData::new);

    private static final StreamCodec<RegistryFriendlyByteBuf, List<ActiveWarData>> WARS_CODEC = ByteBufCodecs
            .<RegistryFriendlyByteBuf, ActiveWarData>list()
            .apply(WAR_CODEC);

    private static final StreamCodec<RegistryFriendlyByteBuf, List<Component>> LOGS_CODEC = ByteBufCodecs
            .<RegistryFriendlyByteBuf, Component>list()
            .apply(ComponentSerialization.TRUSTED_STREAM_CODEC);

    public static final StreamCodec<RegistryFriendlyByteBuf, RegionMapPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public RegionMapPayload decode(RegistryFriendlyByteBuf buf) {
            int centerChunkX = ByteBufCodecs.VAR_INT.decode(buf);
            int centerChunkZ = ByteBufCodecs.VAR_INT.decode(buf);
            int originChunkX = ByteBufCodecs.VAR_INT.decode(buf);
            int originChunkZ = ByteBufCodecs.VAR_INT.decode(buf);
            int diameter = ByteBufCodecs.VAR_INT.decode(buf);
            if (diameter < 0 || diameter > MAX_DIAMETER) {
                throw new IllegalArgumentException("Invalid map diameter: " + diameter);
            }
            boolean hasIntel = ByteBufCodecs.BOOL.decode(buf);
            MapViewType viewType = MapViewType.byId(ByteBufCodecs.VAR_INT.decode(buf));
            boolean isExplicitRequest = ByteBufCodecs.BOOL.decode(buf);

            List<RegionTileData> regions = TILES_CODEC.decode(buf);

            int[] colors;
            if (hasIntel && diameter > 0) {
                colors = new int[diameter * diameter];
                Set<Long> visitedRegionKeys = new HashSet<>(regions.size());
                for (RegionTileData tile : regions) {
                    if (tile.visited()) {
                        visitedRegionKeys.add(ChunkPos.asLong(tile.regionX(), tile.regionZ()));
                    }
                }
                for (int dz = 0; dz < diameter; dz++) {
                    int rz = Math.floorDiv(originChunkZ + dz, 8);
                    for (int dx = 0; dx < diameter; dx++) {
                        int rx = Math.floorDiv(originChunkX + dx, 8);
                        if (visitedRegionKeys.contains(ChunkPos.asLong(rx, rz))) {
                            colors[dz * diameter + dx] = buf.readInt();
                        }
                    }
                }
            } else {
                colors = new int[0];
            }

            List<RegionMarkerData> markers = MARKERS_CODEC.decode(buf);
            List<SiegeArrowData> arrows = ARROWS_CODEC.decode(buf);
            List<ActiveWarData> wars = WARS_CODEC.decode(buf);
            List<Component> logs = LOGS_CODEC.decode(buf);

            return new RegionMapPayload(
                    centerChunkX, centerChunkZ,
                    originChunkX, originChunkZ,
                    diameter, colors, regions,
                    markers, arrows, wars, logs,
                    isExplicitRequest, viewType, hasIntel
            );
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buf, RegionMapPayload payload) {
            ByteBufCodecs.VAR_INT.encode(buf, payload.centerChunkX());
            ByteBufCodecs.VAR_INT.encode(buf, payload.centerChunkZ());
            ByteBufCodecs.VAR_INT.encode(buf, payload.originChunkX());
            ByteBufCodecs.VAR_INT.encode(buf, payload.originChunkZ());
            int diameter = payload.diameter();
            ByteBufCodecs.VAR_INT.encode(buf, diameter);
            ByteBufCodecs.BOOL.encode(buf, payload.hasIntel());
            ByteBufCodecs.VAR_INT.encode(buf, payload.viewType().id());
            ByteBufCodecs.BOOL.encode(buf, payload.isExplicitRequest());

            List<RegionTileData> regions = payload.regions();
            TILES_CODEC.encode(buf, regions);

            if (payload.hasIntel() && diameter > 0) {
                int[] colors = payload.chunkBiomeColors();
                Set<Long> visitedRegionKeys = new HashSet<>(regions.size());
                for (RegionTileData tile : regions) {
                    if (tile.visited()) {
                        visitedRegionKeys.add(ChunkPos.asLong(tile.regionX(), tile.regionZ()));
                    }
                }
                int originX = payload.originChunkX();
                int originZ = payload.originChunkZ();
                for (int dz = 0; dz < diameter; dz++) {
                    int rz = Math.floorDiv(originZ + dz, 8);
                    for (int dx = 0; dx < diameter; dx++) {
                        int rx = Math.floorDiv(originX + dx, 8);
                        if (visitedRegionKeys.contains(ChunkPos.asLong(rx, rz))) {
                            int idx = dz * diameter + dx;
                            buf.writeInt(idx < colors.length ? colors[idx] : 0);
                        }
                    }
                }
            }

            MARKERS_CODEC.encode(buf, payload.markers());
            ARROWS_CODEC.encode(buf, payload.siegeArrows());
            WARS_CODEC.encode(buf, payload.activeWars());
            LOGS_CODEC.encode(buf, payload.logMessages());
        }
    };

    @Override
    public Type<RegionMapPayload> type() {
        return TYPE;
    }

    public record RegionTileData(
            int regionX, int regionZ,
            boolean visited,
            byte sub00FactionId, byte sub10FactionId, byte sub01FactionId, byte sub11FactionId,
            byte activeMissionMask,
            long clusterId
    ) {
        public int subFactionId(int subX, int subZ) {
            int idx = (subZ << 1) | subX;
            return switch (idx) {
                case 0 -> sub00FactionId & 0xFF;
                case 1 -> sub10FactionId & 0xFF;
                case 2 -> sub01FactionId & 0xFF;
                default -> sub11FactionId & 0xFF;
            };
        }

        public boolean isSubUnderSiege(int subX, int subZ) {
            return (activeMissionMask & (1 << ((subZ << 1) | subX))) != 0;
        }
    }

    public record RegionMarkerData(int regionX, int regionZ, int factionId, int baseTierId, boolean hasArmy) {
    }

    public record SiegeArrowData(int sourceRegionX, int sourceRegionZ, int targetRegionX, int targetRegionZ, boolean encircled) {
    }

    public record ActiveWarData(int regionX, int regionZ, int attackerFactionId, boolean isDefense) {
    }
}
