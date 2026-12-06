package com.warfront.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.warfront.client.faction.FactionClientState;
import com.warfront.network.RegionMapPayload;
import com.warfront.region.Faction;
import com.warfront.region.terrain.RegionBiomeCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/**
 * Manages dynamic NativeImage terrain texture generation at full 4x4 quart resolution
 * (16 texels per chunk), smooth bilinear sub-chunk hillshading relief, shoreline rims,
 * faction/province border tinting, siege highlighting, and tile blitting for the strategic map.
 */
public final class MapTerrainTextureBuilder {
    public static final int TEXELS_PER_CHUNK = 4;

    private static DynamicTexture mapTexture;
    private static ResourceLocation mapTextureLocation;
    private boolean textureNeedsUpdate = true;

    public void markTextureDirty() {
        this.textureNeedsUpdate = true;
    }

    public boolean isChunkSieged(RegionMapState state, int chunkX, int chunkZ) {
        if (!state.hasChunkAt(chunkX, chunkZ)) return false;
        if (state.getSelectedRegion() != null) {
            SelectedRegion sel = state.getSelectedRegion();
            int rx = Math.floorDiv(chunkX, 8);
            int rz = Math.floorDiv(chunkZ, 8);
            if (sel.regionX() == rx && sel.regionZ() == rz) {
                if (!sel.underSiege()) {
                    return false;
                }
                int subX = Math.floorMod(chunkX, 8) >= 4 ? 1 : 0;
                int subZ = Math.floorMod(chunkZ, 8) >= 4 ? 1 : 0;
                int bit = subZ * 2 + subX;
                return (state.isChunkUnderSiege(chunkX, chunkZ) || state.isSubRegionConfirmed(rx, rz, bit))
                        && ((sel.conqueredMask() | sel.lostMask()) & (1 << bit)) == 0;
            }
        }
        return state.isChunkUnderSiege(chunkX, chunkZ);
    }

    public void renderChunks(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        if (textureNeedsUpdate || mapTextureLocation == null) {
            updateDynamicTexture(state);
        }

        int diameter = state.mapChunkDiameter();
        int texDim = diameter * TEXELS_PER_CHUNK;
        double visibleChunks = viewport.mapSize() / camera.getChunkTileSize();

        double srcXTexels = (camera.getViewCenterX() - state.getOriginChunkX() - visibleChunks / 2.0D) * TEXELS_PER_CHUNK;
        double srcYTexels = (camera.getViewCenterZ() - state.getOriginChunkZ() - visibleChunks / 2.0D) * TEXELS_PER_CHUNK;
        double visibleTexels = visibleChunks * TEXELS_PER_CHUNK;
        double texelSize = camera.getChunkTileSize() / TEXELS_PER_CHUNK;

        float uOffset = (float) Math.floor(srcXTexels);
        float vOffset = (float) Math.floor(srcYTexels);

        double subPixelX = srcXTexels - uOffset;
        double subPixelY = srcYTexels - vOffset;

        int srcW = (int) Math.ceil(visibleTexels + subPixelX);
        int srcH = (int) Math.ceil(visibleTexels + subPixelY);

        int destX = (int) Math.round(viewport.mapLeft() - subPixelX * texelSize);
        int destY = (int) Math.round(viewport.mapTop() - subPixelY * texelSize);
        int destW = (int) Math.round(srcW * texelSize);
        int destH = (int) Math.round(srcH * texelSize);

        graphics.blit(mapTextureLocation,
                destX, destY,
                destW, destH,
                uOffset, vOffset,
                srcW, srcH,
                texDim, texDim);
    }

    private void updateDynamicTexture(RegionMapState state) {
        int diameter = state.mapChunkDiameter();
        int texDim = diameter * TEXELS_PER_CHUNK;
        if (texDim <= 0) {
            textureNeedsUpdate = false;
            return;
        }
        if (mapTexture == null || mapTexture.getPixels() == null || mapTexture.getPixels().getWidth() != texDim) {
            mapTexture = new DynamicTexture(texDim, texDim, false);
            mapTextureLocation = Minecraft.getInstance().getTextureManager().register("region_map_texture", mapTexture);
        }

        NativeImage image = mapTexture.getPixels();
        if (image != null) {
            int originCX = state.getOriginChunkX();
            int originCZ = state.getOriginChunkZ();
            int stride = diameter + 2;
            float[] elevGrid = new float[stride * stride];
            for (int gz = 0; gz < stride; gz++) {
                int chunkZ = originCZ + gz - 1;
                int row = gz * stride;
                for (int gx = 0; gx < stride; gx++) {
                    int elev = state.getChunkElevation(originCX + gx - 1, chunkZ);
                    elevGrid[row + gx] = elev > 0 ? elev : -1.0f;
                }
            }

            boolean playerInFaction = FactionClientState.get().isInFaction();
            int playerFactionColor = playerInFaction ? FactionClientState.get().getColor() : 0;

            for (int cz = 0; cz < diameter; cz++) {
                int chunkZ = originCZ + cz;
                int rz = Math.floorDiv(chunkZ, 8);
                int localCZ = Math.floorMod(chunkZ, 8);
                int qzBase = localCZ << 2;

                for (int cx = 0; cx < diameter; cx++) {
                    int chunkX = originCX + cx;
                    int txBase = cx << 2;
                    int tzBase = cz << 2;

                    if (!state.hasChunkAt(chunkX, chunkZ)) {
                        fillChunkTexels(image, txBase, tzBase, 0xFF000000);
                        continue;
                    }
                    if (!state.isChunkVisited(chunkX, chunkZ)) {
                        fillChunkTexels(image, txBase, tzBase, 0xFF181A1D);
                        continue;
                    }

                    int rx = Math.floorDiv(chunkX, 8);
                    int localCX = Math.floorMod(chunkX, 8);
                    int qxBase = localCX << 2;
                    RegionMapPayload.RegionTerrainPacketData tile = state.getRegionTerrainTile(rx, rz);

                    int chunkFactionId = state.getChunkFactionId(chunkX, chunkZ);
                    long chunkClusterId = state.getChunkClusterId(chunkX, chunkZ);
                    boolean isClaimed = chunkFactionId != Faction.UNCLAIMED.id();

                    int fr = 0;
                    int fg = 0;
                    int fb = 0;
                    boolean borderN = false;
                    boolean borderS = false;
                    boolean borderW = false;
                    boolean borderE = false;
                    boolean clusterBorderN = false;
                    boolean clusterBorderS = false;
                    boolean clusterBorderW = false;
                    boolean clusterBorderE = false;

                    if (isClaimed) {
                        Faction faction = Faction.byId(chunkFactionId);
                        int fColor = (faction == Faction.HUMANITY && playerInFaction) ? playerFactionColor : faction.color();
                        fr = (fColor >> 16) & 0xFF;
                        fg = (fColor >> 8) & 0xFF;
                        fb = fColor & 0xFF;

                        borderN = !state.isChunkVisited(chunkX, chunkZ - 1) || state.getChunkFactionId(chunkX, chunkZ - 1) != chunkFactionId;
                        borderS = !state.isChunkVisited(chunkX, chunkZ + 1) || state.getChunkFactionId(chunkX, chunkZ + 1) != chunkFactionId;
                        borderW = !state.isChunkVisited(chunkX - 1, chunkZ) || state.getChunkFactionId(chunkX - 1, chunkZ) != chunkFactionId;
                        borderE = !state.isChunkVisited(chunkX + 1, chunkZ) || state.getChunkFactionId(chunkX + 1, chunkZ) != chunkFactionId;

                        if (chunkFactionId != Faction.HUMANITY.id()) {
                            clusterBorderN = !borderN && state.hasChunkAt(chunkX, chunkZ - 1) && state.getChunkClusterId(chunkX, chunkZ - 1) != chunkClusterId;
                            clusterBorderS = !borderS && state.hasChunkAt(chunkX, chunkZ + 1) && state.getChunkClusterId(chunkX, chunkZ + 1) != chunkClusterId;
                            clusterBorderW = !borderW && state.hasChunkAt(chunkX - 1, chunkZ) && state.getChunkClusterId(chunkX - 1, chunkZ) != chunkClusterId;
                            clusterBorderE = !borderE && state.hasChunkAt(chunkX + 1, chunkZ) && state.getChunkClusterId(chunkX + 1, chunkZ) != chunkClusterId;
                        }
                    }

                    boolean isSiege = isChunkSieged(state, chunkX, chunkZ);
                    boolean siegeBorderN = isSiege && !isChunkSieged(state, chunkX, chunkZ - 1);
                    boolean siegeBorderS = isSiege && !isChunkSieged(state, chunkX, chunkZ + 1);
                    boolean siegeBorderW = isSiege && !isChunkSieged(state, chunkX - 1, chunkZ);
                    boolean siegeBorderE = isSiege && !isChunkSieged(state, chunkX + 1, chunkZ);

                    float hCenter = elevGrid[(cz + 1) * stride + (cx + 1)];

                    for (int subQZ = 0; subQZ < TEXELS_PER_CHUNK; subQZ++) {
                        int localQZ = qzBase | subQZ;
                        int worldQZ = (chunkZ << 2) | subQZ;
                        for (int subQX = 0; subQX < TEXELS_PER_CHUNK; subQX++) {
                            int localQX = qxBase | subQX;
                            int worldQX = (chunkX << 2) | subQX;

                            int entry = state.getQuartPaletteEntry(tile, localQX, localQZ);
                            int br = (entry >> 16) & 0xFF;
                            int bg = (entry >> 8) & 0xFF;
                            int bb = entry & 0xFF;
                            boolean isWater = (entry & RegionBiomeCache.WATER_COLOR_FLAG) != 0;

                            // Subtle 1-texel shoreline / riverbank rim
                            int nEntry = getNeighborQuartEntry(state, tile, localQX, localQZ - 1, worldQX, worldQZ - 1);
                            int sEntry = getNeighborQuartEntry(state, tile, localQX, localQZ + 1, worldQX, worldQZ + 1);
                            int wEntry = getNeighborQuartEntry(state, tile, localQX - 1, localQZ, worldQX - 1, worldQZ);
                            int eEntry = getNeighborQuartEntry(state, tile, localQX + 1, localQZ, worldQX + 1, worldQZ);
                            if (isWater) {
                                if (isVisitedLand(nEntry) || isVisitedLand(sEntry) || isVisitedLand(wEntry) || isVisitedLand(eEntry)) {
                                    br = Math.min(255, br + 10);
                                    bg = Math.min(255, bg + 10);
                                    bb = Math.min(255, bb + 10);
                                }
                            } else {
                                if (isVisitedWater(nEntry) || isVisitedWater(sEntry) || isVisitedWater(wEntry) || isVisitedWater(eEntry)) {
                                    br = Math.max(0, br - 8);
                                    bg = Math.max(0, bg - 8);
                                    bb = Math.max(0, bb - 8);
                                }
                            }

                            if (isClaimed) {
                                br = (br + fr) / 2;
                                bg = (bg + fg) / 2;
                                bb = (bb + fb) / 2;

                                boolean isTexelBorder = (borderN && subQZ <= 1)
                                        || (borderS && subQZ >= 2)
                                        || (borderW && subQX <= 1)
                                        || (borderE && subQX >= 2);
                                boolean isTexelClusterBorder = !isTexelBorder && (
                                           (clusterBorderN && subQZ == 0)
                                        || (clusterBorderS && subQZ == 3)
                                        || (clusterBorderW && subQX == 0)
                                        || (clusterBorderE && subQX == 3));

                                if (isTexelBorder) {
                                    br = (br + fr * 2) / 3;
                                    bg = (bg + fg * 2) / 3;
                                    bb = (bb + fb * 2) / 3;
                                } else if (isTexelClusterBorder) {
                                    br /= 3;
                                    bg /= 3;
                                    bb /= 3;
                                }
                            }

                            if (isSiege) {
                                br = Math.min(255, br + 80);
                                bg /= 2;
                                bb /= 2;

                                boolean isTexelSiegeBorder = (siegeBorderN && subQZ <= 1)
                                        || (siegeBorderS && subQZ >= 2)
                                        || (siegeBorderW && subQX <= 1)
                                        || (siegeBorderE && subQX >= 2);
                                if (isTexelSiegeBorder) {
                                    br = (br + 255 * 2) / 3;
                                    bg = (bg + 34 * 2) / 3;
                                    bb = (bb + 34 * 2) / 3;
                                }
                            }

                            // Smooth bilinear sub-chunk NW cartographic hillshading
                            if (hCenter > 0.0f) {
                                float pCx = cx + (subQX + 0.5f) / 4.0f;
                                float pCz = cz + (subQZ + 0.5f) / 4.0f;
                                float hE = evalBilinearElev(elevGrid, stride, pCx + 0.25f, pCz, hCenter);
                                float hW = evalBilinearElev(elevGrid, stride, pCx - 0.25f, pCz, hCenter);
                                float hS = evalBilinearElev(elevGrid, stride, pCx, pCz + 0.25f, hCenter);
                                float hN = evalBilinearElev(elevGrid, stride, pCx, pCz - 0.25f, hCenter);

                                int relief = Math.clamp(Math.round((-(hE - hW) - (hS - hN)) * 3.0f), -24, 24);
                                br = Math.clamp(br + relief, 0, 255);
                                bg = Math.clamp(bg + relief, 0, 255);
                                bb = Math.clamp(bb + relief, 0, 255);
                            }

                            int colorABGR = 0xFF000000 | (bb << 16) | (bg << 8) | br;
                            image.setPixelRGBA(txBase | subQX, tzBase | subQZ, colorABGR);
                        }
                    }
                }
            }

            mapTexture.upload();
        }
        textureNeedsUpdate = false;
    }

    private static void fillChunkTexels(NativeImage image, int txBase, int tzBase, int colorABGR) {
        for (int dz = 0; dz < TEXELS_PER_CHUNK; dz++) {
            for (int dx = 0; dx < TEXELS_PER_CHUNK; dx++) {
                image.setPixelRGBA(txBase | dx, tzBase | dz, colorABGR);
            }
        }
    }

    private static int getNeighborQuartEntry(
            RegionMapState state,
            RegionMapPayload.RegionTerrainPacketData localTile,
            int nLocalQX, int nLocalQZ,
            int worldQX, int worldQZ
    ) {
        if (nLocalQX >= 0 && nLocalQX < 32 && nLocalQZ >= 0 && nLocalQZ < 32) {
            return state.getQuartPaletteEntry(localTile, nLocalQX, nLocalQZ);
        }
        return state.getQuartPaletteEntryWorld(worldQX, worldQZ);
    }

    private static boolean isVisitedLand(int entry) {
        return entry != -1 && (entry & RegionBiomeCache.WATER_COLOR_FLAG) == 0;
    }

    private static boolean isVisitedWater(int entry) {
        return entry != -1 && (entry & RegionBiomeCache.WATER_COLOR_FLAG) != 0;
    }

    private static float evalBilinearElev(float[] elevGrid, int stride, float sampleCX, float sampleCZ, float fallbackH) {
        float u = sampleCX + 0.5f;
        float v = sampleCZ + 0.5f;
        int x0 = Math.clamp((int) Math.floor(u), 0, stride - 2);
        int z0 = Math.clamp((int) Math.floor(v), 0, stride - 2);
        float tx = Math.clamp(u - x0, 0.0f, 1.0f);
        float tz = Math.clamp(v - z0, 0.0f, 1.0f);

        int idx = z0 * stride + x0;
        float h00 = elevGrid[idx];
        float h10 = elevGrid[idx + 1];
        float h01 = elevGrid[idx + stride];
        float h11 = elevGrid[idx + stride + 1];

        if (h00 < 0.0f) h00 = fallbackH;
        if (h10 < 0.0f) h10 = fallbackH;
        if (h01 < 0.0f) h01 = fallbackH;
        if (h11 < 0.0f) h11 = fallbackH;

        float h0 = h00 + (h10 - h00) * tx;
        float h1 = h01 + (h11 - h01) * tx;
        return h0 + (h1 - h0) * tz;
    }
}
