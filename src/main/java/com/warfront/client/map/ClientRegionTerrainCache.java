package com.warfront.client.map;

import com.warfront.network.RegionMapPayload;
import net.minecraft.world.level.ChunkPos;

import java.util.HashMap;
import java.util.Map;

/**
 * Client-side session cache of 4x4 quart biome indices, chunk elevations, and
 * indexed biome palette entries received via delta {@link RegionMapPayload} snapshots.
 */
public final class ClientRegionTerrainCache {

    private static long cachedSessionId = 0L;
    private static int[] paletteRgb = new int[0];
    private static final Map<Long, RegionMapPayload.RegionTerrainPacketData> TILES = new HashMap<>();

    private ClientRegionTerrainCache() {
    }

    public static void ingest(RegionMapPayload payload) {
        if (payload == null || !payload.hasIntel()) {
            return;
        }
        if (payload.terrainSessionId() != cachedSessionId) {
            TILES.clear();
            cachedSessionId = payload.terrainSessionId();
        }
        if (payload.biomePaletteRgb() != null && payload.biomePaletteRgb().length > 0) {
            paletteRgb = payload.biomePaletteRgb();
        }
        if (payload.terrainTiles() != null) {
            for (RegionMapPayload.RegionTerrainPacketData tile : payload.terrainTiles()) {
                TILES.put(ChunkPos.asLong(tile.regionX(), tile.regionZ()), tile);
            }
        }
    }

    public static RegionMapPayload.RegionTerrainPacketData getTile(int rx, int rz) {
        return TILES.get(ChunkPos.asLong(rx, rz));
    }

    public static int getPaletteEntry(int index) {
        if (index < 0 || index >= paletteRgb.length) {
            return 0x666666;
        }
        return paletteRgb[index];
    }

    public static void clear() {
        TILES.clear();
        paletteRgb = new int[0];
        cachedSessionId = 0L;
    }
}
