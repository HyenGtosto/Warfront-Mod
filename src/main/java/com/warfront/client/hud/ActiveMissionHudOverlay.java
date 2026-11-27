package com.warfront.client.hud;

import com.warfront.network.ActiveMissionHudPayload;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Client-side mini transparent HUD window rendering active mission info,
 * flexible objective description, dynamic progress string, and remaining timer.
 */
public final class ActiveMissionHudOverlay {

    private static ActiveMissionHudPayload currentPayload = null;

    private ActiveMissionHudOverlay() {
    }

    public static void updateHud(ActiveMissionHudPayload payload) {
        currentPayload = payload;
    }

    public static ActiveMissionHudPayload getCurrentPayload() {
        return currentPayload != null ? currentPayload : ActiveMissionHudPayload.empty();
    }

    public static void clear() {
        currentPayload = null;
    }

    public static void render(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {
        if (currentPayload == null || !currentPayload.hasActiveMission()) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.screen != null) {
            return;
        }

        Font font = mc.font;
        int screenWidth = guiGraphics.guiWidth();

        if (currentPayload.isFieldBattle()) {
            renderFieldBattle(guiGraphics, font, screenWidth);
            return;
        }

        int width = 210;
        int x = screenWidth - width - 10;
        int y = 10;
        int innerW = width - 16;

        Component name = currentPayload.missionName();
        if (name == null || name.getString().isEmpty()) {
            name = Component.translatable("hud.warfront.mission.active_operation");
        }
        Component sectorText = (currentPayload.subX() < 0)
                ? Component.translatable("hud.warfront.field_battle.army", currentPayload.regionX(), currentPayload.regionZ())
                : Component.translatable("hud.warfront.mission.sector_region",
                        currentPayload.subX(), currentPayload.subZ(), currentPayload.regionX(), currentPayload.regionZ());

        Component objDesc = currentPayload.objectiveDescription();
        if (objDesc == null || objDesc.getString().isEmpty()) {
            objDesc = Component.translatable("hud.warfront.mission.engage_targets");
        }
        List<FormattedCharSequence> descLines =
                font.split(objDesc.copy().withStyle(ChatFormatting.WHITE), innerW);

        Component progressDisp = currentPayload.progressDisplay();
        if (progressDisp == null || progressDisp.getString().isEmpty()) {
            progressDisp = Component.translatable("hud.warfront.mission.progress_ratio",
                    currentPayload.currentProgress(), currentPayload.targetProgress());
        }
        Component progressText = Component.translatable("hud.warfront.mission.status_line", progressDisp);

        boolean hasSecondary = currentPayload.hasSecondaryObjective();
        Component secProgressText = null;
        if (hasSecondary) {
            Component secDisp = currentPayload.secondaryProgressDisplay();
            if (secDisp == null || secDisp.getString().isEmpty()) {
                secDisp = Component.translatable("hud.warfront.mission.progress_ratio",
                        currentPayload.secondaryCurrentProgress(), currentPayload.secondaryTargetProgress());
            }
            secProgressText = Component.translatable("hud.warfront.mission.status_line", secDisp);
        }

        long totalSec = Math.max(0, currentPayload.remainingTicks() / 20);
        long mins = totalSec / 60;
        long secs = totalSec % 60;
        String formattedTime = String.format(Locale.ROOT, "%02d:%02d", mins, secs);
        Component timeText = Component.translatable("hud.warfront.time_left", formattedTime);

        // Precompute total height dynamically so nothing gets covered
        int contentH = 5
                + font.lineHeight + 2
                + font.lineHeight + 3
                + (descLines.size() * font.lineHeight) + 3
                + font.lineHeight + 2
                + 5 + 4
                + (hasSecondary ? (font.lineHeight + 2 + 5 + 4) : 0)
                + font.lineHeight + 5;
        int height = Math.max(70, contentH);

        // 1. Semi-transparent dark slate background
        guiGraphics.fill(x, y, x + width, y + height, 0x990A0E16);

        // 2. High-tech border
        guiGraphics.fill(x, y, x + width, y + 1, 0xBB335577);
        guiGraphics.fill(x, y + height - 1, x + width, y + height, 0xBB335577);
        guiGraphics.fill(x, y, x + 1, y + height, 0xBB335577);
        guiGraphics.fill(x + width - 1, y, x + width, y + height, 0xBB335577);

        // 3. Left Accent Status Stripe
        int accentColor = currentPayload.isDefense() ? 0xFFFF5533 : 0xFF00DD88;
        guiGraphics.fill(x + 1, y + 1, x + 4, y + height - 1, accentColor);

        int curY = y + 5;

        // 4. Header: Mission Name
        guiGraphics.drawString(font, name.copy().withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD), x + 8, curY, 0xFFFFDD33, false);
        curY += font.lineHeight + 2;

        // 5. Sector and Region Coordinate Line
        guiGraphics.drawString(font, sectorText, x + 8, curY, 0xFFAAAAAA, false);
        curY += font.lineHeight + 3;

        // 6. Objective Description Line (Multi-line wrapped)
        for (FormattedCharSequence line : descLines) {
            guiGraphics.drawString(font, line, x + 8, curY, 0xFFFFFFFF, false);
            curY += font.lineHeight;
        }
        curY += 3;

        // 7. Progress Line
        guiGraphics.drawString(font, progressText, x + 8, curY, 0xFFFFFFFF, false);
        curY += font.lineHeight + 2;

        // 8. Dedicated Progress Bar (full width, never covers track numbers)
        int barX = x + 8;
        int barW = innerW;
        int barH = 5;
        guiGraphics.fill(barX, curY, barX + barW, curY + barH, 0xFF222830);
        float fraction = Math.clamp((float) currentPayload.currentProgress() / Math.max(1, currentPayload.targetProgress()), 0.0f, 1.0f);
        int fillW = (int) (barW * fraction);
        if (fillW > 0) {
            guiGraphics.fill(barX, curY, barX + fillW, curY + barH, accentColor);
        }
        curY += barH + 4;

        if (hasSecondary && secProgressText != null) {
            guiGraphics.drawString(font, secProgressText, x + 8, curY, 0xFFFFFFFF, false);
            curY += font.lineHeight + 2;

            guiGraphics.fill(barX, curY, barX + barW, curY + barH, 0xFF222830);
            float secFraction = Math.clamp((float) currentPayload.secondaryCurrentProgress() / Math.max(1, currentPayload.secondaryTargetProgress()), 0.0f, 1.0f);
            int secFillW = (int) (barW * secFraction);
            if (secFillW > 0) {
                guiGraphics.fill(barX, curY, barX + secFillW, curY + barH, accentColor);
            }
            curY += barH + 4;
        }

        // 9. Remaining Timer Line
        guiGraphics.drawString(font, timeText, x + 8, curY, 0xFFFFCC66, false);
    }

    private static void renderFieldBattle(GuiGraphics guiGraphics, Font font, int screenWidth) {
        int width = 210;
        int height = 75;
        int x = screenWidth - width - 10;
        int y = 10;

        // 1. Semi-transparent dark slate background
        guiGraphics.fill(x, y, x + width, y + height, 0x990A0E16);

        // 2. High-tech border
        guiGraphics.fill(x, y, x + width, y + 1, 0xBB335577);
        guiGraphics.fill(x, y + height - 1, x + width, y + height, 0xBB335577);
        guiGraphics.fill(x, y, x + 1, y + height, 0xBB335577);
        guiGraphics.fill(x + width - 1, y, x + width, y + height, 0xBB335577);

        // 3. Left Accent Status Stripe (Amber for Field Battle)
        guiGraphics.fill(x + 1, y + 1, x + 4, y + height - 1, 0xFFFFAA00);

        // 4. Header: Field battle
        guiGraphics.drawString(font, Component.translatable("hud.warfront.field_battle"), x + 8, y + 4, 0xFFFFDD33, false);

        // 5. Region Coordinate Line
        Component regionText = Component.translatable("hud.warfront.field_battle.region_koth",
                currentPayload.regionX(), currentPayload.regionZ());
        guiGraphics.drawString(font, regionText, x + 8, y + 15, 0xFFAAAAAA, false);

        // 6. Status / Stalemate / Lead Line
        Component status = currentPayload.objectiveDescription();
        if (status == null || status.getString().isEmpty()) {
            status = Component.translatable("hud.warfront.field_battle.contested");
        }
        guiGraphics.drawString(font, status.copy().withStyle(ChatFormatting.WHITE), x + 8, y + 26, 0xFFFFFFFF, false);

        // 7. Attacker Progress Bar
        String attName = currentPayload.attackerFactionName();
        Component attComp = (attName == null || attName.isEmpty())
                ? Component.translatable("hud.warfront.field_battle.attacker")
                : Component.literal(font.plainSubstrByWidth(attName, 65));
        int attPercent = Math.round(currentPayload.attackerProgress());
        Component attLabel = attComp.copy().withStyle(ChatFormatting.RED)
                .append(Component.literal(": " + attPercent + "%").withStyle(ChatFormatting.WHITE));
        guiGraphics.drawString(font, attLabel, x + 8, y + 38, 0xFFFFFFFF, false);

        int barX = x + 125;
        int barW = 75;
        int barH = 5;

        int attBarY = y + 40;
        guiGraphics.fill(barX, attBarY, barX + barW, attBarY + barH, 0xFF222830);
        int attFill = (int) (barW * Math.clamp(currentPayload.attackerProgress() / 100.0f, 0.0f, 1.0f));
        if (attFill > 0) {
            guiGraphics.fill(barX, attBarY, barX + attFill, attBarY + barH, 0xFFFF3333);
        }

        // 8. Defender Progress Bar
        String defName = currentPayload.defenderFactionName();
        Component defComp = (defName == null || defName.isEmpty())
                ? Component.translatable("hud.warfront.field_battle.defender")
                : Component.literal(font.plainSubstrByWidth(defName, 65));
        int defPercent = Math.round(currentPayload.defenderProgress());
        Component defLabel = defComp.copy().withStyle(ChatFormatting.BLUE)
                .append(Component.literal(": " + defPercent + "%").withStyle(ChatFormatting.WHITE));
        guiGraphics.drawString(font, defLabel, x + 8, y + 49, 0xFFFFFFFF, false);

        int defBarY = y + 51;
        guiGraphics.fill(barX, defBarY, barX + barW, defBarY + barH, 0xFF222830);
        int defFill = (int) (barW * Math.clamp(currentPayload.defenderProgress() / 100.0f, 0.0f, 1.0f));
        if (defFill > 0) {
            guiGraphics.fill(barX, defBarY, barX + defFill, defBarY + barH, 0xFF3388FF);
        }

        // 9. Remaining Timer Line
        long totalSec = Math.max(0, currentPayload.remainingTicks() / 20);
        long mins = totalSec / 60;
        long secs = totalSec % 60;
        Component timeText = Component.translatable("hud.warfront.time_left",
                String.format(Locale.ROOT, "%02d:%02d", mins, secs));
        guiGraphics.drawString(font, timeText, x + 8, y + 62, 0xFFFFCC66, false);
    }
}
