package com.warfront.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.warfront.client.faction.FactionClientState;
import com.warfront.region.Faction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/**
 * Manages dynamic NativeImage terrain texture generation, hillshading relief,
 * faction/province border tinting, siege highlighting, and tile blitting for the strategic map.
 */
public final class MapTerrainTextureBuilder {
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
                        && (sel.conqueredMask() & (1 << bit)) == 0;
            }
        }
        return state.isChunkUnderSiege(chunkX, chunkZ);
    }

    public void renderChunks(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        if (textureNeedsUpdate || mapTextureLocation == null) {
            updateDynamicTexture(state);
        }

        int diameter = state.mapChunkDiameter();
        double visibleChunks = viewport.mapSize() / camera.getChunkTileSize();

        double srcX = camera.getViewCenterX() - state.getOriginChunkX() - visibleChunks / 2.0D;
        double srcY = camera.getViewCenterZ() - state.getOriginChunkZ() - visibleChunks / 2.0D;

        float uOffset = (float) Math.floor(srcX);
        float vOffset = (float) Math.floor(srcY);

        double subPixelX = srcX - uOffset;
        double subPixelY = srcY - vOffset;

        int srcW = (int) Math.ceil(visibleChunks + subPixelX);
        int srcH = (int) Math.ceil(visibleChunks + subPixelY);

        int destX = (int) Math.round(viewport.mapLeft() - subPixelX * camera.getChunkTileSize());
        int destY = (int) Math.round(viewport.mapTop() - subPixelY * camera.getChunkTileSize());
        int destW = (int) Math.round(srcW * camera.getChunkTileSize());
        int destH = (int) Math.round(srcH * camera.getChunkTileSize());

        graphics.blit(mapTextureLocation,
                destX, destY,
                destW, destH,
                uOffset, vOffset,
                srcW, srcH,
                diameter, diameter);
    }

    private void updateDynamicTexture(RegionMapState state) {
        int diameter = state.mapChunkDiameter();
        if (mapTexture == null || mapTexture.getPixels().getWidth() != diameter) {
            mapTexture = new DynamicTexture(diameter, diameter, false);
            mapTextureLocation = Minecraft.getInstance().getTextureManager().register("region_map_texture", mapTexture);
        }

        NativeImage image = mapTexture.getPixels();
        if (image != null) {
            for (int cz = 0; cz < diameter; cz++) {
                for (int cx = 0; cx < diameter; cx++) {
                    int chunkX = state.getOriginChunkX() + cx;
                    int chunkZ = state.getOriginChunkZ() + cz;
                    int colorABGR;
                    if (!state.hasChunkAt(chunkX, chunkZ)) {
                        colorABGR = 0xFF000000;
                    } else if (!state.isChunkVisited(chunkX, chunkZ)) {
                        colorABGR = 0xFF181A1D;
                    } else {
                        int rawColor = state.getChunkRawRgb(chunkX, chunkZ);
                        int br = (rawColor >> 16) & 0xFF;
                        int bg = (rawColor >> 8) & 0xFF;
                        int bb = rawColor & 0xFF;

                        boolean isSiege = isChunkSieged(state, chunkX, chunkZ);
                        int chunkFactionId = state.getChunkFactionId(chunkX, chunkZ);
                        long chunkClusterId = state.getChunkClusterId(chunkX, chunkZ);

                        if (chunkFactionId != Faction.UNCLAIMED.id()) {
                            Faction faction = Faction.byId(chunkFactionId);
                            int fColor = faction.color();
                            if (faction == Faction.HUMANITY && FactionClientState.get().isInFaction()) {
                                fColor = FactionClientState.get().getColor();
                            }
                            int fr = (fColor >> 16) & 0xFF;
                            int fg = (fColor >> 8) & 0xFF;
                            int fb = fColor & 0xFF;

                            br = (br + fr) / 2;
                            bg = (bg + fg) / 2;
                            bb = (bb + fb) / 2;

                            boolean isBorder = (!state.isChunkVisited(chunkX, chunkZ - 1) || state.getChunkFactionId(chunkX, chunkZ - 1) != chunkFactionId)
                                    || (!state.isChunkVisited(chunkX, chunkZ + 1) || state.getChunkFactionId(chunkX, chunkZ + 1) != chunkFactionId)
                                    || (!state.isChunkVisited(chunkX - 1, chunkZ) || state.getChunkFactionId(chunkX - 1, chunkZ) != chunkFactionId)
                                    || (!state.isChunkVisited(chunkX + 1, chunkZ) || state.getChunkFactionId(chunkX + 1, chunkZ) != chunkFactionId);

                            boolean isClusterBorder = (chunkFactionId != Faction.HUMANITY.id()) && !isBorder && (
                                       (state.hasChunkAt(chunkX, chunkZ - 1) && state.getChunkClusterId(chunkX, chunkZ - 1) != chunkClusterId)
                                    || (state.hasChunkAt(chunkX, chunkZ + 1) && state.getChunkClusterId(chunkX, chunkZ + 1) != chunkClusterId)
                                    || (state.hasChunkAt(chunkX - 1, chunkZ) && state.getChunkClusterId(chunkX - 1, chunkZ) != chunkClusterId)
                                    || (state.hasChunkAt(chunkX + 1, chunkZ) && state.getChunkClusterId(chunkX + 1, chunkZ) != chunkClusterId));

                            if (isBorder) {
                                // Preserve underlying terrain landshape readability by blending border tint (65% faction + 35% biome)
                                br = (br + fr * 2) / 3;
                                bg = (bg + fg * 2) / 3;
                                bb = (bb + fb * 2) / 3;
                            } else if (isClusterBorder) {
                                // Distinct bold dark charcoal/slate internal province border tint
                                br = br / 3;
                                bg = bg / 3;
                                bb = bb / 3;
                            }
                        }

                        if (isSiege) {
                            br = Math.min(255, br + 80);
                            bg = bg / 2;
                            bb = bb / 2;

                            boolean isSiegeBorder = !isChunkSieged(state, chunkX, chunkZ - 1)
                                    || !isChunkSieged(state, chunkX, chunkZ + 1)
                                    || !isChunkSieged(state, chunkX - 1, chunkZ)
                                    || !isChunkSieged(state, chunkX + 1, chunkZ);

                            if (isSiegeBorder) {
                                br = (br + 255 * 2) / 3;
                                bg = (bg + 34 * 2) / 3;
                                bb = (bb + 34 * 2) / 3;
                            }
                        }

                        // Cartographic Hillshading / Elevation Relief Shading (Option C)
                        int hCenter = state.getChunkElevation(chunkX, chunkZ);
                        if (hCenter > 0) {
                            int hNorth = state.isChunkVisited(chunkX, chunkZ - 1) ? state.getChunkElevation(chunkX, chunkZ - 1) : hCenter;
                            int hSouth = state.isChunkVisited(chunkX, chunkZ + 1) ? state.getChunkElevation(chunkX, chunkZ + 1) : hCenter;
                            int hWest = state.isChunkVisited(chunkX - 1, chunkZ) ? state.getChunkElevation(chunkX - 1, chunkZ) : hCenter;
                            int hEast = state.isChunkVisited(chunkX + 1, chunkZ) ? state.getChunkElevation(chunkX + 1, chunkZ) : hCenter;

                            // Standard cartographic lighting from Northwest (-x, -z)
                            int slopeX = hEast - hWest;
                            int slopeZ = hSouth - hNorth;
                            int relief = (int) Math.round((-slopeX - slopeZ) * 0.9D);
                            relief = Math.clamp(relief, -26, 26);

                            br = Math.clamp(br + relief, 0, 255);
                            bg = Math.clamp(bg + relief, 0, 255);
                            bb = Math.clamp(bb + relief, 0, 255);
                        }

                        colorABGR = 0xFF000000 | (bb << 16) | (bg << 8) | br;
                    }
                    image.setPixelRGBA(cx, cz, colorABGR);
                }
            }

            mapTexture.upload();
        }
        textureNeedsUpdate = false;
    }
}
