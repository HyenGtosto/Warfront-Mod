package com.warfront.client.map;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * Coordinates strategic map frame rendering and delegates terrain texture blitting,
 * tactical map overlays, and side-panel HUD readouts to specialized renderers.
 */
public final class RegionMapRenderer {
    private static final int HEADER_HEIGHT = 24;

    private final MapTerrainTextureBuilder terrainTextureBuilder = new MapTerrainTextureBuilder();
    private final MapOverlayRenderer overlayRenderer = new MapOverlayRenderer();
    private final MapHudPanelRenderer hudPanelRenderer = new MapHudPanelRenderer();

    public void markTextureDirty() {
        this.terrainTextureBuilder.markTextureDirty();
    }

    public void renderBackground(GuiGraphics graphics, int width, int height, float partialTick) {
        graphics.fill(0, 0, width, height, 0x90000000);
    }

    public void renderFrame(GuiGraphics graphics, MapViewport viewport) {
        graphics.fill(viewport.frameLeft(), viewport.frameTop(),
                viewport.frameLeft() + viewport.frameWidth(), viewport.frameTop() + viewport.frameHeight(), 0xEE0B0C0E);
        graphics.fill(viewport.frameLeft(), viewport.frameTop(),
                viewport.frameLeft() + viewport.frameWidth(), viewport.frameTop() + HEADER_HEIGHT, 0xFF1A1C20);
        graphics.fill(viewport.frameLeft(), viewport.frameTop() + HEADER_HEIGHT - 1,
                viewport.frameLeft() + viewport.frameWidth(), viewport.frameTop() + HEADER_HEIGHT, 0xFF7A715D);

        graphics.fill(viewport.frameLeft(), viewport.frameTop(), viewport.frameLeft() + viewport.frameWidth(), viewport.frameTop() + 1, 0xFF7A715D);
        graphics.fill(viewport.frameLeft(), viewport.frameTop() + viewport.frameHeight() - 1, viewport.frameLeft() + viewport.frameWidth(), viewport.frameTop() + viewport.frameHeight(), 0xFF7A715D);
        graphics.fill(viewport.frameLeft(), viewport.frameTop(), viewport.frameLeft() + 1, viewport.frameTop() + viewport.frameHeight(), 0xFF7A715D);
        graphics.fill(viewport.frameLeft() + viewport.frameWidth() - 1, viewport.frameTop(), viewport.frameLeft() + viewport.frameWidth(), viewport.frameTop() + viewport.frameHeight(), 0xFF7A715D);
    }

    public void renderMapView(GuiGraphics graphics, Font font, MapViewport viewport, RegionMapState state, RegionMapCamera camera, int mouseX, int mouseY) {
        if (!state.hasIntel()) {
            int mapLeft = viewport.mapLeft();
            int mapTop = viewport.mapTop();
            int mapSize = viewport.mapSize();

            graphics.fill(mapLeft, mapTop, mapLeft + mapSize, mapTop + mapSize, 0xFF101216);
            graphics.fill(mapLeft, mapTop, mapLeft + mapSize, mapTop + 1, 0xFF7A715D);
            graphics.fill(mapLeft, mapTop + mapSize - 1, mapLeft + mapSize, mapTop + mapSize, 0xFF7A715D);
            graphics.fill(mapLeft, mapTop, mapLeft + 1, mapTop + mapSize, 0xFF7A715D);
            graphics.fill(mapLeft + mapSize - 1, mapTop, mapLeft + mapSize, mapTop + mapSize, 0xFF7A715D);

            Component text = Component.translatable("screen.warfront.cannot_get_intel");
            int textX = mapLeft + (mapSize - font.width(text)) / 2;
            int textY = mapTop + (mapSize - font.lineHeight) / 2;
            graphics.drawString(font, text, textX, textY, 0xFFFF3333, false);

            hudPanelRenderer.renderSelectedRegionInfo(graphics, font, viewport, state, mouseX, mouseY);
            return;
        }

        graphics.enableScissor(viewport.mapLeft(), viewport.mapTop(),
                viewport.mapLeft() + viewport.mapSize(), viewport.mapTop() + viewport.mapSize());
        terrainTextureBuilder.renderChunks(graphics, viewport, state, camera);
        overlayRenderer.renderOverlays(graphics, viewport, state, camera, mouseX, mouseY);
        graphics.disableScissor();

        hudPanelRenderer.renderSelectedRegionInfo(graphics, font, viewport, state, mouseX, mouseY);
    }

    public void renderIntelligenceLogFeed(GuiGraphics graphics, Font font, MapViewport viewport, RegionMapState state) {
        hudPanelRenderer.renderIntelligenceLogFeed(graphics, font, viewport, state);
    }

    public void renderSelectedRegionInfo(GuiGraphics graphics, Font font, MapViewport viewport, RegionMapState state, int mouseX, int mouseY) {
        hudPanelRenderer.renderSelectedRegionInfo(graphics, font, viewport, state, mouseX, mouseY);
    }
}
