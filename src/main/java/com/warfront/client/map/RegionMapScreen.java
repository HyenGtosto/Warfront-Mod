package com.warfront.client.map;

import com.warfront.Warfront;
import com.warfront.client.animation.MapAnimationManager;
import com.warfront.client.notification.StrategicNotificationManager;
import com.warfront.network.RegionDetailsPayload;
import com.warfront.network.RegionMapPayload;
import com.warfront.network.RequestRegionDetailsPayload;
import com.warfront.network.RequestRegionMapPayload;
import com.warfront.region.Faction;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import com.warfront.map.MapViewType;
import com.warfront.network.CloseMapSessionPayload;

public final class RegionMapScreen extends Screen {
    private static final int HEADER_HEIGHT = 24;
    private static final int PANEL_MARGIN = 6;
    private static final int PANEL_GAP = 6;

    private final RegionMapState state;
    private final RegionMapCamera camera;
    private final RegionMapRenderer renderer;
    private final MapAnimationManager animationManager;
    private final StrategicNotificationManager notificationManager;

    private Button launchAttackButton;
    private Button defendAreaButton;
    private Button cancelAttackButton;
    private Button confirmCampaignButton;
    private Button collapseRegionButton;
    private Button mapTabButton;
    private Button logsTabButton;
    private Button factionTabButton;
    private final com.warfront.client.faction.FactionPanel factionPanel;
    private final Button[] subRegionMissionButtons = new Button[4];

    public RegionMapScreen(RegionMapPayload payload) {
        super(Component.translatable("screen.warfront.strategic_map"));
        this.state = new RegionMapState(payload);
        this.camera = new RegionMapCamera(payload.centerChunkX() + 0.5D, payload.centerChunkZ() + 0.5D);
        this.renderer = new RegionMapRenderer();
        this.animationManager = new MapAnimationManager();
        this.notificationManager = new StrategicNotificationManager();
        this.factionPanel = new com.warfront.client.faction.FactionPanel();

        updateActionButtons();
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

    public MapAnimationManager getAnimationManager() {
        return animationManager;
    }

    public StrategicNotificationManager getNotificationManager() {
        return notificationManager;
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

        updateActionButtons();
    }

    public void selectRegion(RegionDetailsPayload payload) {
        state.selectRegion(payload);
        if (state.consumeVisualStateChanged()) {
            renderer.markTextureDirty();
        }
        updateActionButtons();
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
        createActionButtons(viewport);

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
        animationManager.tick(partialTick);
        notificationManager.tick();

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
        renderSubRegionButtonBorders(graphics);
    }

    private void onRegionClicked(double mouseX, double mouseY, MapViewport viewport) {
        if (!state.hasIntel() || !viewport.contains(mouseX, mouseY)) {
            return;
        }
        int chunkX = (int) Math.floor(camera.screenToChunkX(mouseX, viewport));
        int chunkZ = (int) Math.floor(camera.screenToChunkZ(mouseY, viewport));
        com.warfront.region.SubRegionPos subPos = com.warfront.region.SubRegionPos.fromChunk(chunkX, chunkZ);

        SelectedRegion current = state.getSelectedRegion();
        boolean isSameRegion = current != null
                && current.regionX() == subPos.regionX()
                && current.regionZ() == subPos.regionZ();

        if (!isSameRegion) {
            state.clearStagedRegion();
            state.resetSubRegionToggles();
            state.setCampaignConfirmed(false);
            state.setSelectedRegion(null);
            updateActionButtons();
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

    private void createActionButtons(MapViewport viewport) {
        this.clearWidgets();

        int rightLeft = viewport.rightPanelLeft();
        int rightWidth = viewport.rightPanelWidth();
        int top = viewport.mapTop() + 4;
        int btnHeight = Math.clamp((int) (viewport.mapSize() * 0.08D), 16, 22);

        launchAttackButton = addRenderableWidget(Button.builder(Component.translatable("screen.warfront.action.launch_attack"),
                b -> onLaunchAttack())
                .bounds(rightLeft, top, rightWidth, btnHeight)
                .build());
        launchAttackButton.visible = false;

        defendAreaButton = addRenderableWidget(Button.builder(Component.translatable("screen.warfront.action.defend_area"),
                b -> onDefendArea())
                .bounds(rightLeft, top, rightWidth, btnHeight)
                .build());
        defendAreaButton.visible = false;

        // 1×4 vertical stack of square buttons leaving room for Confirm + Collapse/Cancel rows underneath
        int btnGap = 4;
        int availableH = viewport.mapSize() - 4;
        int maxStackBtnH = Math.max(18, (availableH - (btnHeight * 2) - 6 * btnGap) / 4);
        int btnSize = Math.min(rightWidth, maxStackBtnH);

        for (int i = 0; i < 4; i++) {
            int subX = i % 2;
            int subZ = i / 2;
            int btnY = top + i * (btnSize + btnGap);
            int index = i;
            subRegionMissionButtons[i] = addRenderableWidget(new SubRegionMissionButton(
                    rightLeft, btnY, rightWidth, btnSize,
                    Component.literal(String.format("(%d,%d)", subX, subZ)),
                    b -> toggleSubRegionMission(index)));
            subRegionMissionButtons[i].visible = false;
        }

        // Confirm campaign button below the 4 subregion buttons
        int confirmY = top + 4 * (btnSize + btnGap) + btnGap;
        confirmCampaignButton = addRenderableWidget(Button.builder(
                Component.translatable("screen.warfront.action.confirm_campaign"),
                b -> onConfirmCampaign())
                .bounds(rightLeft, confirmY, rightWidth, btnHeight)
                .build());
        confirmCampaignButton.visible = false;

        int cancelY = confirmY + btnHeight + btnGap;
        cancelAttackButton = addRenderableWidget(Button.builder(Component.translatable("screen.warfront.action.cancel_campaign"),
                b -> onCancelAttack())
                .bounds(rightLeft, cancelY, rightWidth, btnHeight)
                .build());
        cancelAttackButton.visible = false;

        collapseRegionButton = addRenderableWidget(Button.builder(Component.translatable("screen.warfront.action.collapse_region"),
                b -> onCollapseRegion())
                .bounds(rightLeft, cancelY, rightWidth, btnHeight)
                .build());
        collapseRegionButton.visible = false;

        int tabY = viewport.frameTop() + 3;
        int tabWidth = Math.clamp((int) (viewport.frameWidth() * 0.12D), 60, 90);
        mapTabButton = addRenderableWidget(Button.builder(Component.translatable("screen.warfront.tab.map_view"), b -> {
            state.setActiveTab(RegionMapState.ActiveTab.MAP_VIEW);
            updateActionButtons();
        }).bounds(viewport.frameLeft() + 6, tabY, tabWidth, 18).build());

        logsTabButton = addRenderableWidget(Button.builder(Component.translatable("screen.warfront.tab.intel"), b -> {
            state.setActiveTab(RegionMapState.ActiveTab.INTELLIGENCE_LOGS);
            updateActionButtons();
        }).bounds(viewport.frameLeft() + 10 + tabWidth, tabY, tabWidth, 18).build());

        int factionTabX = viewport.frameLeft() + viewport.frameWidth() - tabWidth - 6;
        factionTabButton = addRenderableWidget(Button.builder(Component.translatable("screen.warfront.tab.faction"), b -> {
            state.setActiveTab(RegionMapState.ActiveTab.FACTION);
            updateActionButtons();
            PacketDistributor.sendToServer(new com.warfront.network.faction.RequestFactionDataPayload());
        }).bounds(factionTabX, tabY, tabWidth, 18).build());

        updateActionButtons();
    }

    private void toggleSubRegionMission(int index) {
        state.toggleSubRegionMission(index);
        if (subRegionMissionButtons[index] != null) {
            subRegionMissionButtons[index].setMessage(Component.literal(buildSubRegionLabel(index)));
        }
    }

    private boolean isDefense(SelectedRegion sel) {
        if (sel == null) return false;
        String myFaction = com.warfront.client.faction.FactionClientState.get().getFactionName();
        boolean isOwnFaction = !myFaction.isEmpty() && myFaction.equalsIgnoreCase(sel.playerFactionName());

        if (sel.underSiege() && sel.attacker() != Faction.HUMANITY && sel.attacker() != Faction.UNCLAIMED) {
            // Case 1: Territory owned by player's faction
            if (sel.owner() == Faction.HUMANITY && isOwnFaction) {
                return true;
            }
            // Case 2: Territory is UNCLAIMED wilderness under AI siege
            if (sel.owner() == Faction.UNCLAIMED) {
                // If player's faction is already defending it
                if (isOwnFaction) {
                    return true;
                }
                // If uncommitted (no defender yet) and player faction borders the region and player is in faction territory
                if (sel.playerFactionName().isEmpty() && sel.regionReachable() && sel.playerInFactionRegion()) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isAttack(SelectedRegion sel) {
        if (sel == null) return false;
        if (isDefense(sel)) return false;
        if (sel.owner() == Faction.UNCLAIMED) return false;

        String myFaction = com.warfront.client.faction.FactionClientState.get().getFactionName();
        if (myFaction.isEmpty()) return false;

        boolean isAttacker = sel.underSiege() && sel.attacker() == Faction.HUMANITY && myFaction.equalsIgnoreCase(sel.attackerFactionName());
        if (sel.underSiege() && !isAttacker) return false;

        if (sel.owner() == Faction.HUMANITY) {
            return !sel.playerFactionName().isEmpty()
                    && !sel.playerFactionName().equalsIgnoreCase(myFaction);
        }

        return sel.conqueredMask() != 0xF;
    }

    /** Builds the button label for subregion {@code index} using the mission cache when available. */
    private String buildSubRegionLabel(int index) {
        int subX = index % 2;
        int subZ = index / 2;
        SelectedRegion sel = state.getSelectedRegion();
        if (sel != null && sel.isFieldBattle()) {
            return Component.translatable("screen.warfront.subregion.field_label", subX, subZ).getString();
        }
        if (sel != null && sel.hasArmy() && sel.baseType() == com.warfront.region.BaseType.NONE) {
            String armyName = com.warfront.region.army.ClusterArmy.formatArmyDisplayName(
                    sel.owner(), sel.armyOrdinalIndex(), sel.armyEpithetIndex()).getString();
            return String.format("%s\n%s", armyName, Component.translatable("screen.warfront.army_field_battle").getString());
        }
        boolean isDefense = isDefense(sel);
        if (sel != null) {
            int bit = subZ * 2 + subX;
            if (!isDefense && (sel.conqueredMask() & (1 << bit)) != 0) {
                return Component.translatable("screen.warfront.subregion.secured_label", subX, subZ).getString();
            }
            if (!isDefense && (sel.reachableMask() & (1 << bit)) == 0) {
                return Component.translatable("screen.warfront.subregion.blocked_label", subX, subZ).getString();
            }
        }
        com.warfront.mission.SubRegionMission[] missions =
                (sel != null) ? state.getCachedMissions(sel.regionX(), sel.regionZ()) : null;
        String label = (missions != null && index < missions.length)
                ? missions[index].displayLabel()
                : Component.translatable("screen.warfront.subregion.mission_fallback").getString();
        return String.format("(%d,%d)\n%s", subX, subZ, label);
    }

    private void updateActionButtons() {
        boolean isMapView = state.getActiveTab() == RegionMapState.ActiveTab.MAP_VIEW;
        boolean isFaction = state.getActiveTab() == RegionMapState.ActiveTab.FACTION;
        factionPanel.setPanelVisible(isFaction);

        if (mapTabButton != null) mapTabButton.active = (state.getActiveTab() != RegionMapState.ActiveTab.MAP_VIEW);
        if (logsTabButton != null) logsTabButton.active = (state.getActiveTab() != RegionMapState.ActiveTab.INTELLIGENCE_LOGS);
        if (factionTabButton != null) factionTabButton.active = !isFaction;

        SelectedRegion selectedRegion = state.getSelectedRegion();

        if (!state.hasIntel() || !state.getViewType().canLaunchAttacks() || !isMapView || selectedRegion == null || (state.getViewType().hasFogOfWar() && !selectedRegion.isVisited())) {
            if (launchAttackButton != null) { launchAttackButton.visible = false; launchAttackButton.setTooltip(null); }
            if (defendAreaButton != null) defendAreaButton.visible = false;
            if (cancelAttackButton != null) cancelAttackButton.visible = false;
            if (confirmCampaignButton != null) { confirmCampaignButton.visible = false; confirmCampaignButton.setTooltip(null); }
            if (collapseRegionButton != null) { collapseRegionButton.visible = false; collapseRegionButton.setTooltip(null); }
            for (int i = 0; i < 4; i++) {
                if (subRegionMissionButtons[i] != null) subRegionMissionButtons[i].visible = false;
            }
            return;
        }

        boolean inFaction = com.warfront.client.faction.FactionClientState.get().isInFaction();

        if (selectedRegion.isFieldBattle()) {
            if (launchAttackButton != null) { launchAttackButton.visible = false; launchAttackButton.setTooltip(null); }
            if (defendAreaButton != null) defendAreaButton.visible = false;
            if (confirmCampaignButton != null) { confirmCampaignButton.visible = false; confirmCampaignButton.setTooltip(null); }
            if (collapseRegionButton != null) { collapseRegionButton.visible = false; collapseRegionButton.setTooltip(null); }

            if (subRegionMissionButtons[0] != null) {
                subRegionMissionButtons[0].visible = true;
                subRegionMissionButtons[0].active = false;
                subRegionMissionButtons[0].setMessage(Component.translatable("hud.warfront.field_battle"));
            }
            for (int i = 1; i < 4; i++) {
                if (subRegionMissionButtons[i] != null) subRegionMissionButtons[i].visible = false;
            }

            if (cancelAttackButton != null) {
                cancelAttackButton.visible = false;
            }
            return;
        }

        boolean isDefense = isDefense(selectedRegion);
        boolean isAttack = isAttack(selectedRegion);

        String myFaction = com.warfront.client.faction.FactionClientState.get().getFactionName();
        boolean isAttacker = !myFaction.isEmpty() && selectedRegion.attacker() == Faction.HUMANITY && myFaction.equalsIgnoreCase(selectedRegion.attackerFactionName());

        // Protect regions currently in war: rival factions cannot attack or override campaign
        if (selectedRegion.underSiege() && !isDefense && !isAttacker) {
            if (launchAttackButton != null) {
                launchAttackButton.visible = true;
                launchAttackButton.active = false;
                launchAttackButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.region_in_war")));
            }
            if (defendAreaButton != null) defendAreaButton.visible = false;
            if (cancelAttackButton != null) cancelAttackButton.visible = false;
            if (confirmCampaignButton != null) { confirmCampaignButton.visible = false; confirmCampaignButton.setTooltip(null); }
            if (collapseRegionButton != null) { collapseRegionButton.visible = false; collapseRegionButton.setTooltip(null); }
            for (int i = 0; i < 4; i++) {
                if (subRegionMissionButtons[i] != null) subRegionMissionButtons[i].visible = false;
            }
            if (mapTabButton != null) mapTabButton.active = (state.getActiveTab() != RegionMapState.ActiveTab.MAP_VIEW);
            if (logsTabButton != null) logsTabButton.active = (state.getActiveTab() != RegionMapState.ActiveTab.INTELLIGENCE_LOGS);
            return;
        }

        boolean isActivated = isDefense
                || state.isRegionLocallyStaged(selectedRegion.regionX(), selectedRegion.regionZ())
                || selectedRegion.underSiege();

        if (!isActivated) {
            launchAttackButton.visible = isAttack;
            boolean canAttack = inFaction && selectedRegion.regionReachable() && selectedRegion.playerInFactionRegion();
            launchAttackButton.active = canAttack;
            if (!inFaction) {
                launchAttackButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.must_be_in_faction")));
            } else if (!selectedRegion.regionReachable()) {
                launchAttackButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.must_own_bordering")));
            } else if (!selectedRegion.playerInFactionRegion()) {
                launchAttackButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.must_be_in_allied")));
            } else {
                launchAttackButton.setTooltip(null);
            }
            defendAreaButton.visible = false;
            if (cancelAttackButton != null) cancelAttackButton.visible = false;
            if (confirmCampaignButton != null) { confirmCampaignButton.visible = false; confirmCampaignButton.setTooltip(null); }
            if (collapseRegionButton != null) { collapseRegionButton.visible = false; collapseRegionButton.setTooltip(null); }
            for (int i = 0; i < 4; i++) {
                if (subRegionMissionButtons[i] != null) subRegionMissionButtons[i].visible = false;
            }
        } else {
            launchAttackButton.visible = false;
            launchAttackButton.setTooltip(null);
            defendAreaButton.visible = false;

            Faction enemyFaction = isDefense ? selectedRegion.attacker() : selectedRegion.owner();
            if (enemyFaction == null || enemyFaction == Faction.HUMANITY || enemyFaction == Faction.UNCLAIMED) {
                enemyFaction = Faction.PILLAGER_CONQUERORS;
            }

            state.getOrGenerateMissions(
                    selectedRegion.regionX(), selectedRegion.regionZ(),
                    enemyFaction, selectedRegion.baseType(),
                    selectedRegion.resistance(), selectedRegion.stability(),
                    selectedRegion.missionSeed(), selectedRegion.baseSeed(), selectedRegion.baseAnchor(), isDefense);

            boolean isArmyRegion = selectedRegion.hasArmy() && selectedRegion.baseType() == com.warfront.region.BaseType.NONE;

            for (int i = 0; i < 4; i++) {
                if (subRegionMissionButtons[i] != null) {
                    if (isArmyRegion && i > 0) {
                        subRegionMissionButtons[i].visible = false;
                        continue;
                    }
                    int sx = i % 2;
                    int sz = i / 2;
                    int bit = sz * 2 + sx;
                    boolean isConquered = !isDefense && ((selectedRegion.conqueredMask() & (1 << bit)) != 0);
                    boolean reachable = isDefense || ((selectedRegion.reachableMask() & (1 << bit)) != 0);
                    subRegionMissionButtons[i].visible = true;

                    if (isConquered || !reachable) {
                        subRegionMissionButtons[i].active = false;
                        state.setSubRegionMissionToggled(i, false);
                    } else {
                        subRegionMissionButtons[i].active = inFaction;
                    }
                    // Always rebuild the label via the shared helper to keep format consistent
                    subRegionMissionButtons[i].setMessage(Component.literal(buildSubRegionLabel(i)));

                    if (isArmyRegion) {
                        subRegionMissionButtons[i].setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                                Component.translatable("screen.warfront.army_field_battle.desc")));
                    } else {
                        com.warfront.mission.SubRegionMission[] missions = state.getCachedMissions(selectedRegion.regionX(), selectedRegion.regionZ());
                        if (missions != null && i < missions.length && missions[i] != null) {
                            subRegionMissionButtons[i].setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                                    Component.translatable("screen.warfront.subregion.tooltip", sx, sz, missions[i].displayLabel(), missions[i].description())));
                        } else {
                            subRegionMissionButtons[i].setTooltip(null);
                        }
                    }
                }
            }

            int launchableMask = isArmyRegion
                    ? (selectedRegion.underSiege() ? 0 : 0xF)
                    : (isDefense
                        ? (0xF & ~selectedRegion.existingSiegeMask())
                        : (selectedRegion.reachableMask() & ~selectedRegion.conqueredMask() & ~selectedRegion.existingSiegeMask()));

            if (confirmCampaignButton != null) {
                confirmCampaignButton.visible = true;
                boolean canConfirm = inFaction && launchableMask != 0;
                if (!isDefense) {
                    canConfirm = canConfirm && selectedRegion.regionReachable() && selectedRegion.playerInFactionRegion();
                }
                confirmCampaignButton.active = canConfirm;
                if (!inFaction) {
                    confirmCampaignButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.must_be_in_faction")));
                } else if (!isDefense && !selectedRegion.regionReachable()) {
                    confirmCampaignButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.must_own_bordering")));
                } else if (!isDefense && !selectedRegion.playerInFactionRegion()) {
                    confirmCampaignButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.must_be_in_allied")));
                } else if (launchableMask == 0) {
                    confirmCampaignButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.no_remaining_missions")));
                } else {
                    confirmCampaignButton.setTooltip(null);
                }
                if (isDefense) {
                    confirmCampaignButton.setMessage(Component.translatable("screen.warfront.action.confirm_defence"));
                } else {
                    confirmCampaignButton.setMessage(Component.translatable("screen.warfront.action.confirm_attack"));
                }
            }

            boolean showCollapse = !isDefense && isAttacker && selectedRegion.underSiege() && selectedRegion.readyToCollapse();
            if (collapseRegionButton != null) {
                collapseRegionButton.visible = showCollapse;
                collapseRegionButton.active = showCollapse && inFaction;
                collapseRegionButton.setTooltip(showCollapse
                        ? net.minecraft.client.gui.components.Tooltip.create(Component.translatable("screen.warfront.tooltip.collapse_region"))
                        : null);
            }

            if (cancelAttackButton != null) {
                cancelAttackButton.visible = !showCollapse && selectedRegion.underSiege() && isDefense;
                cancelAttackButton.active = inFaction;
                if (isDefense) {
                    cancelAttackButton.setMessage(Component.translatable("screen.warfront.action.cancel_defense"));
                }
            }
        }

        if (mapTabButton != null) mapTabButton.active = (state.getActiveTab() != RegionMapState.ActiveTab.MAP_VIEW);
        if (logsTabButton != null) logsTabButton.active = (state.getActiveTab() != RegionMapState.ActiveTab.INTELLIGENCE_LOGS);
    }

    private void onLaunchAttack() {
        SelectedRegion selectedRegion = state.getSelectedRegion();
        if (selectedRegion != null
                && (state.isDebugMap() || selectedRegion.isVisited())
                && !selectedRegion.underSiege()
                && selectedRegion.regionReachable()
                && selectedRegion.playerInFactionRegion()) {

            String myFaction = com.warfront.client.faction.FactionClientState.get().getFactionName();
            boolean isRivalHumanity = (selectedRegion.owner() == Faction.HUMANITY)
                    && !myFaction.isEmpty()
                    && !selectedRegion.playerFactionName().isEmpty()
                    && !selectedRegion.playerFactionName().equalsIgnoreCase(myFaction);

            if (isRivalHumanity) {
                // Humanity vs Humanity is NOT subregion based! Immediately launch Field Battle!
                PacketDistributor.sendToServer(new com.warfront.network.LaunchAttackPayload(
                        selectedRegion.regionX(), selectedRegion.regionZ(), 0, 0, 0xF));
                state.setCampaignConfirmed(true);
                updateActionButtons();
                renderer.markTextureDirty();
                return;
            }

            if (selectedRegion.owner() != Faction.HUMANITY && selectedRegion.owner() != Faction.UNCLAIMED) {
                state.stageRegionForAttack(selectedRegion.regionX(), selectedRegion.regionZ());
                state.setCampaignConfirmed(false);

                // Generate and cache missions for this region (no-op on repeated clicks)
                state.getOrGenerateMissions(
                        selectedRegion.regionX(), selectedRegion.regionZ(),
                        selectedRegion.owner(), selectedRegion.baseType(),
                        selectedRegion.resistance(), selectedRegion.stability(),
                        selectedRegion.missionSeed(), selectedRegion.baseSeed(), selectedRegion.baseAnchor(), false);

                for (int i = 0; i < 4; i++) {
                    state.setSubRegionMissionToggled(i, false);
                    if (subRegionMissionButtons[i] != null) {
                        subRegionMissionButtons[i].setMessage(Component.literal(buildSubRegionLabel(i)));
                    }
                }
                updateActionButtons();
                renderer.markTextureDirty();
            }
        }
    }

    private void onCollapseRegion() {
        SelectedRegion selectedRegion = state.getSelectedRegion();
        if (selectedRegion == null || !selectedRegion.underSiege() || !selectedRegion.readyToCollapse()) {
            return;
        }
        PacketDistributor.sendToServer(new com.warfront.network.CollapseRegionPayload(
                selectedRegion.regionX(), selectedRegion.regionZ()));
        state.clearStagedRegion();
        state.resetSubRegionToggles();
        state.setCampaignConfirmed(false);
        state.clearConfirmedSubMask(selectedRegion.regionX(), selectedRegion.regionZ());
        if (collapseRegionButton != null) {
            collapseRegionButton.active = false;
        }
        renderer.markTextureDirty();
        PacketDistributor.sendToServer(new RequestRegionDetailsPayload(
                selectedRegion.regionX(), selectedRegion.regionZ(),
                selectedRegion.subX(), selectedRegion.subZ(), state.getViewType()));
    }

    private void onCancelAttack() {
        SelectedRegion selectedRegion = state.getSelectedRegion();
        if (selectedRegion != null && selectedRegion.underSiege()) {
            PacketDistributor.sendToServer(new com.warfront.network.CancelAttackPayload(
                    selectedRegion.regionX(), selectedRegion.regionZ(),
                    selectedRegion.subX(), selectedRegion.subZ(), state.getViewType()));
            state.clearStagedRegion();
            state.setCampaignConfirmed(false);
            state.clearConfirmedSubMask(selectedRegion.regionX(), selectedRegion.regionZ());
            state.resetSubRegionToggles();
            updateActionButtons();
            renderer.markTextureDirty();
        }
    }

    private void onConfirmCampaign() {
        SelectedRegion selectedRegion = state.getSelectedRegion();
        if (selectedRegion == null || !(state.isDebugMap() || selectedRegion.isVisited())) {
            return;
        }

        boolean isDefense = isDefense(selectedRegion);
        boolean isAttack = isAttack(selectedRegion);
        String myFaction = com.warfront.client.faction.FactionClientState.get().getFactionName();
        boolean isAttacker = !myFaction.isEmpty() && selectedRegion.attacker() == Faction.HUMANITY && myFaction.equalsIgnoreCase(selectedRegion.attackerFactionName());

        if (!isDefense && !isAttack && !isAttacker) {
            return;
        }

        if (isAttack && (!selectedRegion.regionReachable() || !selectedRegion.playerInFactionRegion())) {
            return;
        }

        int subMask = 0;
        if (selectedRegion.hasArmy() && selectedRegion.baseType() == com.warfront.region.BaseType.NONE) {
            if (state.isSubRegionMissionToggled(0)) {
                subMask = 0xF;
            }
        } else {
            for (int i = 0; i < 4; i++) {
                int sx = i % 2;
                int sz = i / 2;
                int bit = sz * 2 + sx;
                boolean isConquered = !isDefense && ((selectedRegion.conqueredMask() & (1 << bit)) != 0);
                if (!isConquered && state.isSubRegionMissionToggled(i)) {
                    subMask |= (1 << bit);
                }
            }
        }
        if (subMask == 0) {
            Warfront.LOGGER.warn("No sub-region missions selected! Toggle at least one mission before confirming.");
            return;
        }

        Warfront.LOGGER.info("Confirming campaign on region ({}, {}) with mission mask {}",
                selectedRegion.regionX(), selectedRegion.regionZ(), subMask);
        PacketDistributor.sendToServer(new com.warfront.network.LaunchAttackPayload(
                selectedRegion.regionX(), selectedRegion.regionZ(), selectedRegion.subX(), selectedRegion.subZ(), subMask));

        // Mark confirmed on client state so green borders activate immediately
        state.clearStagedRegion();
        state.setCampaignConfirmed(true);
        state.setConfirmedSubMask(selectedRegion.regionX(), selectedRegion.regionZ(), subMask);
        state.resetSubRegionToggles();

        updateActionButtons();
        renderer.markTextureDirty();

        PacketDistributor.sendToServer(new RequestRegionDetailsPayload(
                selectedRegion.regionX(), selectedRegion.regionZ(),
                selectedRegion.subX(), selectedRegion.subZ(), state.getViewType()));
    }

    private void onDefendArea() {
        SelectedRegion selectedRegion = state.getSelectedRegion();
        if (selectedRegion != null && selectedRegion.underSiege()) {
            state.resetSubRegionToggles();
            updateActionButtons();
        }
    }

    /**
     * Draws a 1px colored border around subregion mission buttons.
     * GREEN for subregions included in confirmed active missions;
     * RED for subregions toggled by the player before confirmation.
     */
    private void renderSubRegionButtonBorders(GuiGraphics graphics) {
        SelectedRegion sel = state.getSelectedRegion();
        if (sel == null) return;
        boolean isActivated = state.isRegionLocallyStaged(sel.regionX(), sel.regionZ()) || sel.underSiege();
        if (!isActivated) return;

        boolean isDefense = isDefense(sel);

        for (int i = 0; i < 4; i++) {
            Button btn = subRegionMissionButtons[i];
            if (btn == null || !btn.visible) continue;

            int sx = i % 2;
            int sz = i / 2;
            int bit = sz * 2 + sx;

            boolean isConquered = !isDefense && ((sel.conqueredMask() & (1 << bit)) != 0);
            if (isConquered) continue;

            boolean isConfirmedActive = (sel.underSiege() && ((sel.existingSiegeMask() & (1 << bit)) != 0))
                    || state.isSubRegionConfirmed(sel.regionX(), sel.regionZ(), i);

            boolean isToggled = state.isSubRegionMissionToggled(i);

            if (isConfirmedActive) {
                // Active confirmed mission objective -> GREEN border
                drawButtonBorder(graphics, btn, 0xFF00BB00);
            } else if (isToggled) {
                // Toggled by player before confirmation -> RED border
                drawButtonBorder(graphics, btn, 0xFFCC0000);
            }
        }
    }

    /** Draws a single-pixel border around a button using absolute screen coordinates. */
    private void drawButtonBorder(GuiGraphics graphics, Button btn, int color) {
        int x = btn.getX();
        int y = btn.getY();
        int w = btn.getWidth();
        int h = btn.getHeight();
        graphics.fill(x,         y,         x + w,     y + 1,     color); // top
        graphics.fill(x,         y + h - 1, x + w,     y + h,     color); // bottom
        graphics.fill(x,         y,         x + 1,     y + h,     color); // left
        graphics.fill(x + w - 1, y,         x + w,     y + h,     color); // right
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
            java.util.List<net.minecraft.util.FormattedCharSequence> lines = font.split(this.getMessage(), this.getWidth() - 4);
            int totalH = lines.size() * font.lineHeight;
            int startY = this.getY() + Math.max(2, (this.getHeight() - totalH) / 2);

            for (int i = 0; i < lines.size(); i++) {
                net.minecraft.util.FormattedCharSequence line = lines.get(i);
                int lw = font.width(line);
                int lx = this.getX() + (this.getWidth() - lw) / 2;
                guiGraphics.drawString(font, line, lx, startY + i * font.lineHeight, textColor, false);
            }
        }
    }
}

