package com.warfront.client.map;

import com.warfront.client.faction.FactionClientState;
import com.warfront.region.BaseTier;
import com.warfront.region.Faction;
import com.warfront.region.army.ClusterArmy;
import com.warfront.region.terrain.BiomeElevation;
import com.warfront.region.terrain.TerrainClassifier;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Renders the map's left-side selected region info HUD boxes and the Intelligence Log feed panel.
 */
public final class MapHudPanelRenderer {
    private static final int PANEL_MARGIN = 6;

    public void renderIntelligenceLogFeed(GuiGraphics graphics, Font font, MapViewport viewport, RegionMapState state) {
        int panelLeft = viewport.leftPanelLeft();
        int panelWidth = viewport.frameWidth() - (PANEL_MARGIN * 2);
        int top = viewport.mapTop();
        int height = viewport.mapSize();

        graphics.fill(panelLeft, top, panelLeft + panelWidth, top + height, 0xFF121417);
        graphics.fill(panelLeft, top, panelLeft + panelWidth, top + 1, 0xFF7A715D);
        graphics.fill(panelLeft, top + height - 1, panelLeft + panelWidth, top + height, 0xFF7A715D);
        graphics.fill(panelLeft, top, panelLeft + 1, top + height, 0xFF7A715D);
        graphics.fill(panelLeft + panelWidth - 1, top, panelLeft + panelWidth, top + height, 0xFF7A715D);

        graphics.drawString(font, Component.translatable("screen.warfront.intel_feed_title"), panelLeft + 6, top + 6, 0xFFFFFFFF, false);

        int maxVisibleLines = (height - 24) / 10;
        List<FormattedCharSequence> allWrappedLines = new ArrayList<>();
        List<Component> logMessages = state.getLogMessages();
        for (int i = 0; i < logMessages.size(); i++) {
            allWrappedLines.addAll(font.split(logMessages.get(i), panelWidth - 16));
        }

        int totalLines = allWrappedLines.size();
        int maxScroll = Math.max(0, totalLines - maxVisibleLines);
        int logScrollOffset = Math.clamp(state.getLogScrollOffset(), 0, maxScroll);
        state.setLogScrollOffset(logScrollOffset);

        int endIndex = totalLines - logScrollOffset;
        int startIndex = Math.max(0, endIndex - maxVisibleLines);

        graphics.enableScissor(panelLeft + 4, top + 22, panelLeft + panelWidth - 4, top + height - 4);
        int yOffset = top + 26;
        for (int i = startIndex; i < endIndex; i++) {
            graphics.drawString(font, allWrappedLines.get(i), panelLeft + 10, yOffset, 0xFFFFFFFF, false);
            yOffset += 10;
        }
        graphics.disableScissor();

        if (totalLines > maxVisibleLines) {
            int scrollbarX = panelLeft + panelWidth - 8;
            int scrollbarHeight = height - 32;
            int thumbHeight = Math.max(14, scrollbarHeight * maxVisibleLines / totalLines);
            int thumbY = top + 24 + (scrollbarHeight - thumbHeight) * (maxScroll - logScrollOffset) / Math.max(1, maxScroll);

            graphics.fill(scrollbarX, top + 24, scrollbarX + 3, top + 24 + scrollbarHeight, 0xFF2A2D32);
            graphics.fill(scrollbarX, thumbY, scrollbarX + 3, thumbY + thumbHeight, 0xFFCBB985);
        }
    }

    public void renderSelectedRegionInfo(GuiGraphics graphics, Font font, MapViewport viewport, RegionMapState state, int mouseX, int mouseY) {
        int left = viewport.leftPanelLeft();
        int width = viewport.leftPanelWidth();
        int top = viewport.mapTop();
        int availableHeight = viewport.mapSize();

        int totalBoxes = 5;
        int boxHeight = Math.clamp((availableHeight - 16) / totalBoxes, 32, 42);
        int boxGap = Math.clamp((availableHeight - (boxHeight * totalBoxes)) / (totalBoxes - 1), 2, 6);

        SelectedRegion selectedRegion = state.getSelectedRegion();
        if (selectedRegion == null) {
            renderInfoBox(graphics, font, left, top, width, boxHeight,
                    Component.translatable("screen.warfront.region_coordinates"),
                    Component.literal("--, --"));
            return;
        }

        if (state.getViewType().hasFogOfWar() && !selectedRegion.isVisited()) {
            renderInfoBox(graphics, font, left, top, width, boxHeight,
                    Component.translatable("screen.warfront.region_coordinates"),
                    Component.literal(selectedRegion.regionX() + ", " + selectedRegion.regionZ()));
            renderInfoBox(graphics, font, left, top + (boxHeight + boxGap), width, boxHeight,
                    Component.translatable("screen.warfront.region_owner"),
                    Component.translatable("screen.warfront.undiscovered"));
            renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 2, width, boxHeight,
                    Component.translatable("screen.warfront.terrain"),
                    Component.translatable("screen.warfront.unknown"));
            renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 3, width, boxHeight,
                    Component.translatable("screen.warfront.territory_stats"),
                    Component.translatable("screen.warfront.metric_unknown_resistance"),
                    Component.translatable("screen.warfront.metric_unknown_stability"));
            return;
        }

        Component ownerDisplayName = selectedRegion.owner().displayName();
        if (selectedRegion.playerFactionName() != null && !selectedRegion.playerFactionName().isEmpty()) {
            ownerDisplayName = Component.literal(selectedRegion.playerFactionName());
        } else if (selectedRegion.hasArmy() && selectedRegion.baseTier() == BaseTier.BASE_TIER_0) {
            ownerDisplayName = ClusterArmy.formatArmyDisplayName(
                    selectedRegion.owner(),
                    selectedRegion.armyOrdinalIndex(),
                    selectedRegion.armyEpithetIndex());
        } else if (selectedRegion.baseTier() != BaseTier.BASE_TIER_0) {
            ownerDisplayName = MapBaseDisplayNames.getDisplayName(selectedRegion.owner(), selectedRegion.baseTier());
        }

        renderInfoBox(graphics, font, left, top, width, boxHeight,
                Component.translatable("screen.warfront.region_coordinates"),
                Component.literal(selectedRegion.regionX() + ", " + selectedRegion.regionZ()));
        renderInfoBox(graphics, font, left, top + (boxHeight + boxGap), width, boxHeight,
                Component.translatable("screen.warfront.region_owner"), ownerDisplayName);

        int elevSum = 0;
        int elevCount = 0;
        int minCX = selectedRegion.regionX() * 8;
        int minCZ = selectedRegion.regionZ() * 8;
        for (int cz = minCZ; cz < minCZ + 8; cz++) {
            for (int cx = minCX; cx < minCX + 8; cx++) {
                if (state.hasChunkAt(cx, cz) && state.isChunkVisited(cx, cz)) {
                    int elev = state.getChunkElevation(cx, cz);
                    if (elev > 0) {
                        elevSum += elev;
                        elevCount++;
                    }
                }
            }
        }
        int avgElev = elevCount > 0 ? Math.round((float) elevSum / elevCount) : 68;

        String tName = selectedRegion.terrainName() != null && !selectedRegion.terrainName().isEmpty() ? selectedRegion.terrainName() : "Plains";
        Component localizedTerrain = Component.empty().append("§e").append(TerrainClassifier.getLocalizedTerrainComponent(tName));

        Component categoryComp = BiomeElevation.getElevationCategoryComponent(avgElev);
        Component fullElevComp = Component.translatable("screen.warfront.elevation_readout", avgElev, categoryComp);
        Component midElevComp = Component.translatable("screen.warfront.elevation_readout_mid", avgElev, categoryComp);
        Component shortElevComp = Component.translatable("screen.warfront.elevation_readout_short", avgElev);

        int availW = width - 8;
        Component chosenElevComp;
        if (font.width(fullElevComp) <= availW) {
            chosenElevComp = fullElevComp;
        } else if (font.width(midElevComp) <= availW) {
            chosenElevComp = midElevComp;
        } else {
            chosenElevComp = shortElevComp;
        }

        int terrainBoxY = top + (boxHeight + boxGap) * 2;
        renderInfoBox(graphics, font, left, terrainBoxY, width, boxHeight,
                Component.translatable("screen.warfront.terrain"),
                localizedTerrain,
                chosenElevComp);

        if (mouseX >= left && mouseX <= left + width && mouseY >= terrainBoxY && mouseY <= terrainBoxY + boxHeight) {
            graphics.renderComponentTooltip(font, List.of(localizedTerrain, fullElevComp), mouseX, mouseY);
        }
        renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 3, width, boxHeight,
                Component.translatable("screen.warfront.territory_stats"),
                Component.translatable("screen.warfront.metric_resistance", formatMetric(selectedRegion.resistance())),
                Component.translatable("screen.warfront.metric_stability", formatMetric(selectedRegion.stability())));

        if (selectedRegion.isFieldBattle() || (selectedRegion.hasArmy() && selectedRegion.baseTier() == BaseTier.BASE_TIER_0 && selectedRegion.underSiege())) {
            long totalSeconds = selectedRegion.remainingSiegeTicks() / 20L;
            long mins = totalSeconds / 60L;
            long secs = totalSeconds % 60L;
            renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 4, width, boxHeight,
                    Component.translatable("screen.warfront.infobox.field_battle"),
                    Component.translatable("screen.warfront.infobox.time_left", String.format("§e%02d:%02d", mins, secs)));
        } else if (selectedRegion.remainingSiegeTicks() > 0 || selectedRegion.underSiege()) {
            long totalSeconds = selectedRegion.remainingSiegeTicks() / 20L;
            long mins = totalSeconds / 60L;
            long secs = totalSeconds % 60L;
            String headerKey;
            String timeColor;
            if (selectedRegion.readyToCollapse()) {
                headerKey = "screen.warfront.infobox.collapse_ready";
                timeColor = "§a";
            } else {
                headerKey = (selectedRegion.owner() == Faction.HUMANITY || (selectedRegion.owner() == Faction.UNCLAIMED && !selectedRegion.playerFactionName().isEmpty()))
                        ? "screen.warfront.infobox.defense_time"
                        : (selectedRegion.owner() == Faction.UNCLAIMED ? "screen.warfront.infobox.incursion_time" : "screen.warfront.infobox.attack_time");
                timeColor = "§c";
            }
            boolean isDefenseSiege = selectedRegion.underSiege()
                    && selectedRegion.attacker() != Faction.HUMANITY
                    && selectedRegion.attacker() != Faction.UNCLAIMED
                    && (selectedRegion.owner() == Faction.HUMANITY || selectedRegion.owner() == Faction.UNCLAIMED);
            if (isDefenseSiege) {
                int losses = Integer.bitCount(selectedRegion.lostMask() & 0xF);
                int maxLosses = Math.max(0, 4 - selectedRegion.dominoThreshold());
                renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 4, width, boxHeight,
                        Component.translatable(headerKey),
                        Component.translatable("screen.warfront.infobox.time_left", String.format(timeColor + "%02d:%02d", mins, secs)),
                        Component.translatable("screen.warfront.infobox.defense_loss_quota", losses, maxLosses));
            } else {
                renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 4, width, boxHeight,
                        Component.translatable(headerKey),
                        Component.translatable("screen.warfront.infobox.time_left", String.format(timeColor + "%02d:%02d", mins, secs)));
            }
        } else if (selectedRegion.isAwaitingReinforcements()) {
            if (selectedRegion.isEncircled()) {
                renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 4, width, boxHeight,
                        Component.translatable("screen.warfront.infobox.encircled"),
                        Component.translatable("screen.warfront.infobox.reinforcements_blocked"));
            } else {
                long totalSecs = selectedRegion.reinforcementRemainingTicks() / 20L;
                long mins = totalSecs / 60L;
                long secs = totalSecs % 60L;
                renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 4, width, boxHeight,
                        Component.translatable("screen.warfront.infobox.reinforcing"),
                        Component.translatable("screen.warfront.infobox.arrival",
                                String.format(Locale.ROOT, "%02d:%02d", mins, secs)));
            }
        } else if (selectedRegion.owner() != Faction.HUMANITY && selectedRegion.owner() != Faction.UNCLAIMED) {
            if (selectedRegion.hasArmy() && selectedRegion.baseTier() == BaseTier.BASE_TIER_0) {
                renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 4, width, boxHeight,
                        Component.translatable("screen.warfront.infobox.attack_target"),
                        Component.translatable("screen.warfront.army_field_battle"),
                        Component.translatable("screen.warfront.infobox.field_battle_target"));
            } else {
                Component reqComp = (selectedRegion.baseTier() != BaseTier.BASE_TIER_0)
                        ? Component.translatable("screen.warfront.infobox.req_base", selectedRegion.dominoThreshold())
                        : Component.translatable("screen.warfront.infobox.req_sectors", selectedRegion.dominoThreshold());
                renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 4, width, boxHeight,
                        Component.translatable("screen.warfront.infobox.attack_target"),
                        reqComp);
            }
        } else if (selectedRegion.owner() == Faction.HUMANITY && selectedRegion.playerFactionName() != null && !selectedRegion.playerFactionName().isEmpty()) {
            String myFaction = FactionClientState.get().getFactionName();
            if (myFaction != null && !myFaction.equalsIgnoreCase(selectedRegion.playerFactionName())) {
                renderInfoBox(graphics, font, left, top + (boxHeight + boxGap) * 4, width, boxHeight,
                        Component.translatable("screen.warfront.infobox.rival_territory"),
                        Component.translatable("screen.warfront.infobox.koth"));
            }
        }
    }

    private void renderInfoBox(GuiGraphics graphics, Font font, int left, int top, int width, int height, Component title,
            Component... lines) {
        graphics.fill(left, top, left + width, top + height, 0xFF1A1C20);
        graphics.fill(left, top, left + width, top + 1, 0xFF7A715D);
        graphics.fill(left, top + height - 1, left + width, top + height, 0xFF7A715D);
        graphics.fill(left, top, left + 1, top + height, 0xFF7A715D);
        graphics.fill(left + width - 1, top, left + width, top + height, 0xFF7A715D);
        if (width > 10) {
            graphics.enableScissor(left + 1, top + 1, left + width - 1, top + height - 1);
            graphics.drawString(font, title, left + 4, top + 3, 0xFFE8DFC8, false);
            for (int index = 0; index < lines.length; index++) {
                graphics.drawString(font, lines[index], left + 4, top + 13 + index * 9, 0xFFD0D0D0, false);
            }
            graphics.disableScissor();
        }
    }

    private String formatMetric(float value) {
        return String.format(Locale.ROOT, "%.0f", value);
    }
}
