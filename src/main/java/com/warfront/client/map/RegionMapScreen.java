package com.warfront.client.map;

import com.mojang.blaze3d.systems.RenderSystem;
import com.warfront.client.faction.FactionPanel;
import com.warfront.map.MapViewType;
import com.warfront.network.CloseMapSessionPayload;
import com.warfront.network.RegionDetailsPayload;
import com.warfront.network.RegionMapPayload;
import com.warfront.network.RequestRegionDetailsPayload;
import com.warfront.network.RequestRegionMapPayload;
import com.warfront.region.SubRegionPos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * Interactive strategic map screen coordinating camera navigation, tab views,
 * region selection requests, and delegation to {@link MapActionPanelController}.
 */
public final class RegionMapScreen extends Screen {
    private static final int HEADER_HEIGHT = 24;
    private static final int PANEL_MARGIN = 6;
    private static final int PANEL_GAP = 6;

    private final RegionMapState state;
    private final RegionMapCamera camera;
    private final RegionMapRenderer renderer;
    private final FactionPanel factionPanel;
    private final MapActionPanelController actionPanelController;

    public RegionMapScreen(RegionMapPayload payload) {
        super(Component.translatable("screen.warfront.strategic_map"));
        this.state = new RegionMapState(payload);
        this.camera = new RegionMapCamera(payload.centerChunkX() + 0.5D, payload.centerChunkZ() + 0.5D);
        this.renderer = new RegionMapRenderer();
        this.factionPanel = new FactionPanel();
        this.actionPanelController = new MapActionPanelController(this.state, this.renderer, this.factionPanel);

        this.actionPanelController.updateActionButtons();
    }

    public MapViewType getViewType() {
        return state.getViewType();
    }

    public boolean isCommandTerminalMap() {
        return state.isCommandTerminalMap();
    }

    public boolean isDebugMap() {
        return state.isDebugMap();
    }

    public RegionMapState getState() {
        return state;
    }

    public RegionMapCamera getCamera() {
        return camera;
    }

    public RegionMapRenderer getRenderer() {
        return renderer;
    }

    public void updateMapData(RegionMapPayload payload) {
        boolean shouldRefreshDetails = state.updateMapData(payload);
        renderer.markTextureDirty();

        if (shouldRefreshDetails && state.getSelectedRegion() != null) {
            SelectedRegion sel = state.getSelectedRegion();
            PacketDistributor.sendToServer(new RequestRegionDetailsPayload(
                    sel.regionX(), sel.regionZ(),
                    sel.subX(), sel.subZ(), state.getViewType()));
        }

        actionPanelController.updateActionButtons();
    }

    public void selectRegion(RegionDetailsPayload payload) {
        state.selectRegion(payload);
        if (state.consumeVisualStateChanged()) {
            renderer.markTextureDirty();
        }
        actionPanelController.updateActionButtons();
    }

    @Override
    public void onClose() {
        PacketDistributor.sendToServer(new CloseMapSessionPayload());
        super.onClose();
    }

    @Override
    protected void init() {
        MapViewport viewport = viewport();
        camera.init(viewport, state.mapChunkDiameter());
        camera.clampView(viewport, state.mapChunkDiameter(), state.getOriginChunkX(), state.getOriginChunkZ());

        this.clearWidgets();
        actionPanelController.createActionButtons(viewport, this::addRenderableWidget);

        int panelLeft = viewport.leftPanelLeft();
        int panelWidth = viewport.frameWidth() - (PANEL_MARGIN * 2);
        int top = viewport.mapTop();
        int height = viewport.mapSize();
        factionPanel.init(panelLeft, top, panelWidth, height, font, this::addRenderableWidget);
        factionPanel.setPanelVisible(state.getActiveTab() == RegionMapState.ActiveTab.FACTION);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderer.renderBackground(graphics, width, height, partialTick);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        RegionMapState.TickAction tickAction = state.tickTimer();
        if (tickAction == RegionMapState.TickAction.REFRESH_ALL && state.getSelectedRegion() != null) {
            SelectedRegion sel = state.getSelectedRegion();
            PacketDistributor.sendToServer(new RequestRegionMapPayload(state.getViewType()));
            PacketDistributor.sendToServer(new RequestRegionDetailsPayload(
                    sel.regionX(), sel.regionZ(),
                    sel.subX(), sel.subZ(), state.getViewType()));
        } else if (tickAction == RegionMapState.TickAction.SYNC_DETAILS && state.getSelectedRegion() != null) {
            SelectedRegion sel = state.getSelectedRegion();
            PacketDistributor.sendToServer(new RequestRegionDetailsPayload(
                    sel.regionX(), sel.regionZ(),
                    sel.subX(), sel.subZ(), state.getViewType()));
        }

        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        MapViewport viewport = viewport();
        camera.clampView(viewport, state.mapChunkDiameter(), state.getOriginChunkX(), state.getOriginChunkZ());

        renderer.renderFrame(graphics, viewport);

        graphics.drawCenteredString(font, title, width / 2, viewport.frameTop() + 6, 0xF4E6C3);

        if (state.getActiveTab() == RegionMapState.ActiveTab.MAP_VIEW) {
            renderer.renderMapView(graphics, font, viewport, state, camera, mouseX, mouseY);
        } else if (state.getActiveTab() == RegionMapState.ActiveTab.INTELLIGENCE_LOGS) {
            renderer.renderIntelligenceLogFeed(graphics, font, viewport, state);
        } else if (state.getActiveTab() == RegionMapState.ActiveTab.FACTION) {
            factionPanel.render(graphics, font, mouseX, mouseY, partialTick);
        }

        for (Renderable renderable : this.renderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }

        if (state.getActiveTab() == RegionMapState.ActiveTab.FACTION) {
            factionPanel.renderPopups(graphics, font, mouseX, mouseY);
        }

        // Draw colored 1px borders on subregion buttons (red=toggled, green=confirmed)
        actionPanelController.renderSubRegionButtonBorders(graphics);
    }

    private void onRegionClicked(double mouseX, double mouseY, MapViewport viewport) {
        if (!state.hasIntel() || !viewport.contains(mouseX, mouseY)) {
            return;
        }
        int chunkX = (int) Math.floor(camera.screenToChunkX(mouseX, viewport));
        int chunkZ = (int) Math.floor(camera.screenToChunkZ(mouseY, viewport));
        SubRegionPos subPos = SubRegionPos.fromChunk(chunkX, chunkZ);

        SelectedRegion current = state.getSelectedRegion();
        boolean isSameRegion = current != null
                && current.regionX() == subPos.regionX()
                && current.regionZ() == subPos.regionZ();

        if (!isSameRegion) {
            state.clearStagedRegion();
            state.resetSubRegionToggles();
            state.setCampaignConfirmed(false);
            state.setSelectedRegion(null);
            actionPanelController.updateActionButtons();
        }
        PacketDistributor.sendToServer(
                new RequestRegionDetailsPayload(subPos.regionX(), subPos.regionZ(), subPos.subX(), subPos.subZ(), state.getViewType()));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (state.getActiveTab() == RegionMapState.ActiveTab.FACTION) {
            if (factionPanel.mouseClicked(mouseX, mouseY, button)) {
                return true;
            }
        }
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (state.getActiveTab() == RegionMapState.ActiveTab.MAP_VIEW && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && viewport().contains(mouseX, mouseY)) {
            if (!state.hasIntel()) {
                return true;
            }
            camera.startPan(mouseX, mouseY);
            onRegionClicked(mouseX, mouseY, viewport());
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (state.getActiveTab() == RegionMapState.ActiveTab.MAP_VIEW && camera.isPanning() && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (!state.hasIntel()) {
                return false;
            }
            return camera.panTo(mouseX, mouseY);
        }
        return false;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            camera.stopPan();
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (state.getActiveTab() == RegionMapState.ActiveTab.FACTION && viewport().contains(mouseX, mouseY)) {
            if (factionPanel.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
                return true;
            }
        }
        if (state.getActiveTab() == RegionMapState.ActiveTab.INTELLIGENCE_LOGS && viewport().contains(mouseX, mouseY)) {
            if (scrollY > 0) state.setLogScrollOffset(state.getLogScrollOffset() + 1);
            else if (scrollY < 0) state.setLogScrollOffset(state.getLogScrollOffset() - 1);
            return true;
        }
        if (state.getActiveTab() == RegionMapState.ActiveTab.MAP_VIEW && viewport().contains(mouseX, mouseY)) {
            if (!state.hasIntel()) {
                return false;
            }
            return camera.handleZoom(mouseX, mouseY, scrollY, viewport(), state.mapChunkDiameter(), state.getOriginChunkX(), state.getOriginChunkZ());
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (state.getActiveTab() == RegionMapState.ActiveTab.FACTION) {
            if (factionPanel.keyPressed(keyCode, scanCode, modifiers)) {
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private MapViewport viewport() {
        int frameLeft = (int) (width * 0.03D);
        int frameTop = (int) (height * 0.03D);
        int frameWidth = Math.max(160, (int) (width * 0.94D));
        int frameHeight = Math.max(120, (int) (height * 0.94D));

        int mapAreaLeft = frameLeft + PANEL_MARGIN;
        int mapAreaTop = frameTop + HEADER_HEIGHT + PANEL_MARGIN;
        int mapAreaWidth = frameWidth - (PANEL_MARGIN * 2);
        int mapAreaHeight = frameHeight - HEADER_HEIGHT - (PANEL_MARGIN * 2);

        int sidePanelWidth = Math.max(95, (int) (mapAreaWidth * 0.23D));
        int centerAvailableW = Math.max(64, mapAreaWidth - (sidePanelWidth * 2) - (PANEL_GAP * 2));
        int mapSize = Math.max(64, Math.min(centerAvailableW, mapAreaHeight));

        int mapLeft = mapAreaLeft + sidePanelWidth + PANEL_GAP + (centerAvailableW - mapSize) / 2;
        int mapTop = mapAreaTop + (mapAreaHeight - mapSize) / 2;

        int leftPanelLeft = mapAreaLeft;
        int rightPanelLeft = mapLeft + mapSize + PANEL_GAP;
        int rightPanelWidth = Math.max(60, mapAreaLeft + mapAreaWidth - rightPanelLeft);

        return new MapViewport(frameLeft, frameTop, frameWidth, frameHeight, mapAreaLeft, leftPanelLeft, sidePanelWidth, rightPanelLeft, rightPanelWidth, mapLeft, mapTop, mapSize);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    public static class SubRegionMissionButton extends Button {
        public SubRegionMissionButton(int x, int y, int width, int height, Component message, OnPress onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
        }

        @Override
        public void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
            Minecraft mc = Minecraft.getInstance();
            guiGraphics.setColor(1.0F, 1.0F, 1.0F, this.alpha);
            RenderSystem.enableBlend();
            RenderSystem.enableDepthTest();
            guiGraphics.blitSprite(SPRITES.get(this.active, this.isHoveredOrFocused()), this.getX(), this.getY(), this.getWidth(), this.getHeight());
            guiGraphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);

            Font font = mc.font;
            int textColor = this.active ? (this.isHoveredOrFocused() ? 0xFFFFA0 : 0xFFFFFF) : 0xA0A0A0;
            List<FormattedCharSequence> lines = font.split(this.getMessage(), this.getWidth() - 4);
            int totalH = lines.size() * font.lineHeight;
            int startY = this.getY() + Math.max(2, (this.getHeight() - totalH) / 2);

            for (int i = 0; i < lines.size(); i++) {
                FormattedCharSequence line = lines.get(i);
                int lw = font.width(line);
                int lx = this.getX() + (this.getWidth() - lw) / 2;
                guiGraphics.drawString(font, line, lx, startY + i * font.lineHeight, textColor, false);
            }
        }
    }
}
