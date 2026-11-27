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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public record RegionMapPayload(
        int centerChunkX, int centerChunkZ,
        int originChunkX, int originChunkZ,
        int diameter,
        long terrainSessionId,
        int[] biomePaletteRgb,
        List<RegionTerrainPacketData> terrainTiles,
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
    private static final int MAX_PALETTE_SIZE = 256;
    private static final int MAX_TERRAIN_TILES = 1024;
    private static final int MAX_COMPRESSED_BYTES = 2_000_000;
    private static final int QUART_BIOME_BYTES = 1024;
    private static final int CHUNK_ELEV_BYTES = 64;
    private static final int TILE_BYTE_SIZE = 4 + 4 + QUART_BIOME_BYTES + CHUNK_ELEV_BYTES;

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

            long terrainSessionId = buf.readLong();
            int paletteLen = ByteBufCodecs.VAR_INT.decode(buf);
            if (paletteLen < 0 || paletteLen > MAX_PALETTE_SIZE) {
                throw new IllegalArgumentException("Invalid biome palette size: " + paletteLen);
            }
            int[] biomePaletteRgb = new int[paletteLen];
            for (int i = 0; i < paletteLen; i++) {
                biomePaletteRgb[i] = buf.readInt();
            }

            int tileCount = ByteBufCodecs.VAR_INT.decode(buf);
            if (tileCount < 0 || tileCount > MAX_TERRAIN_TILES) {
                throw new IllegalArgumentException("Invalid terrain tile count: " + tileCount);
            }
            List<RegionTerrainPacketData> terrainTiles;
            if (tileCount == 0) {
                terrainTiles = List.of();
            } else {
                int compressedLen = ByteBufCodecs.VAR_INT.decode(buf);
                if (compressedLen <= 0 || compressedLen > MAX_COMPRESSED_BYTES) {
                    throw new IllegalArgumentException("Invalid compressed terrain payload size: " + compressedLen);
                }
                byte[] compressed = new byte[compressedLen];
                buf.readBytes(compressed);

                byte[] raw = new byte[tileCount * TILE_BYTE_SIZE];
                Inflater inflater = new Inflater();
                try {
                    inflater.setInput(compressed);
                    int total = 0;
                    while (total < raw.length && !inflater.finished()) {
                        int n = inflater.inflate(raw, total, raw.length - total);
                        if (n == 0 && (inflater.needsDictionary() || inflater.needsInput())) {
                            break;
                        }
                        total += n;
                    }
                    if (total != raw.length || !inflater.finished()) {
                        throw new IllegalArgumentException("Corrupt compressed region terrain payload: " + total + "/" + raw.length);
                    }
                } catch (DataFormatException e) {
                    throw new IllegalArgumentException("Failed to decompress region terrain payload", e);
                } finally {
                    inflater.end();
                }

                ByteBuffer bb = ByteBuffer.wrap(raw);
                terrainTiles = new ArrayList<>(tileCount);
                for (int i = 0; i < tileCount; i++) {
                    int rx = bb.getInt();
                    int rz = bb.getInt();
                    byte[] quartBiomes = new byte[QUART_BIOME_BYTES];
                    byte[] chunkElevs = new byte[CHUNK_ELEV_BYTES];
                    bb.get(quartBiomes);
                    bb.get(chunkElevs);
                    terrainTiles.add(new RegionTerrainPacketData(rx, rz, quartBiomes, chunkElevs));
                }
            }

            List<RegionMarkerData> markers = MARKERS_CODEC.decode(buf);
            List<SiegeArrowData> arrows = ARROWS_CODEC.decode(buf);
            List<ActiveWarData> wars = WARS_CODEC.decode(buf);
            List<Component> logs = LOGS_CODEC.decode(buf);

            return new RegionMapPayload(
                    centerChunkX, centerChunkZ,
                    originChunkX, originChunkZ,
                    diameter, terrainSessionId, biomePaletteRgb, terrainTiles, regions,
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

            buf.writeLong(payload.terrainSessionId());
            int[] palette = payload.biomePaletteRgb() != null ? payload.biomePaletteRgb() : new int[0];
            ByteBufCodecs.VAR_INT.encode(buf, palette.length);
            for (int rgb : palette) {
                buf.writeInt(rgb);
            }

            List<RegionTerrainPacketData> terrainTiles = payload.terrainTiles() != null ? payload.terrainTiles() : List.of();
            int tileCount = terrainTiles.size();
            ByteBufCodecs.VAR_INT.encode(buf, tileCount);
            if (tileCount > 0) {
                byte[] raw = new byte[tileCount * TILE_BYTE_SIZE];
                ByteBuffer bb = ByteBuffer.wrap(raw);
                for (RegionTerrainPacketData tile : terrainTiles) {
                    bb.putInt(tile.regionX());
                    bb.putInt(tile.regionZ());
                    byte[] q = tile.quartBiomes();
                    if (q != null && q.length == QUART_BIOME_BYTES) {
                        bb.put(q);
                    } else {
                        bb.put(new byte[QUART_BIOME_BYTES]);
                    }
                    byte[] e = tile.chunkElevations();
                    if (e != null && e.length == CHUNK_ELEV_BYTES) {
                        bb.put(e);
                    } else {
                        bb.put(new byte[CHUNK_ELEV_BYTES]);
                    }
                }
                Deflater deflater = new Deflater(Deflater.BEST_SPEED);
                try {
                    deflater.setInput(raw);
                    deflater.finish();
                    ByteArrayOutputStream baos = new ByteArrayOutputStream(raw.length / 2 + 64);
                    byte[] tmp = new byte[4096];
                    while (!deflater.finished()) {
                        int n = deflater.deflate(tmp);
                        if (n == 0 && deflater.needsInput()) {
                            break;
                        }
                        baos.write(tmp, 0, n);
                    }
                    byte[] compressed = baos.toByteArray();
                    ByteBufCodecs.VAR_INT.encode(buf, compressed.length);
                    buf.writeBytes(compressed);
                } finally {
                    deflater.end();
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

    public record RegionTerrainPacketData(int regionX, int regionZ, byte[] quartBiomes, byte[] chunkElevations) {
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
