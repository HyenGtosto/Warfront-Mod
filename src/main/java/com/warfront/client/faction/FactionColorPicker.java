package com.warfront.client.faction;

import net.minecraft.client.gui.GuiGraphics;

import java.util.function.Consumer;

/**
 * Reusable faction emblem color swatch selector and hex input synchronizer.
 */
public final class FactionColorPicker {

    public static final int[] PRESET_COLORS = {
            0x21BCFF, // Humanity Cyan
            0xE63946, // Crimson
            0xFFB703, // Amber Gold
            0x2A9D8F, // Emerald Green
            0x7209B7, // Amethyst Purple
            0xFB8500, // Tiger Orange
            0x1D3557, // Deep Navy
            0x55A630, // Lime
            0xB5179E, // Magenta
            0xEDE0D4  // Ivory White
    };

    private int selectedColor = PRESET_COLORS[0];

    public int getSelectedColor() {
        return selectedColor;
    }

    public void setSelectedColor(int selectedColor) {
        this.selectedColor = selectedColor;
    }

    public void resetToDefault() {
        this.selectedColor = PRESET_COLORS[0];
    }

    public String formatHex() {
        return String.format("%06X", selectedColor);
    }

    public void onHexChanged(String hex) {
        try {
            String clean = hex.replace("#", "").trim();
            if (clean.length() == 6) {
                selectedColor = (int) Long.parseLong(clean, 16);
            }
        } catch (Exception ignored) {
        }
    }

    public void render(GuiGraphics graphics, int formX, int startY) {
        int previewSize = 18;
        graphics.fill(formX, startY, formX + previewSize, startY + previewSize, 0xFF000000 | selectedColor);
        graphics.fill(formX, startY, formX + previewSize, startY + 1, 0xFFFFFFFF);
        graphics.fill(formX, startY + previewSize - 1, formX + previewSize, startY + previewSize, 0xFFFFFFFF);
        graphics.fill(formX, startY, formX + 1, startY + previewSize, 0xFFFFFFFF);
        graphics.fill(formX + previewSize - 1, startY, formX + previewSize, startY + previewSize, 0xFFFFFFFF);

        int swatchStartX = formX + 130;
        int swatchSize = 12;
        int swatchGap = 3;
        for (int i = 0; i < PRESET_COLORS.length; i++) {
            int row = i / 5;
            int col = i % 5;
            int sx = swatchStartX + col * (swatchSize + swatchGap);
            int sy = startY + row * (swatchSize + swatchGap);

            graphics.fill(sx, sy, sx + swatchSize, sy + swatchSize, 0xFF000000 | PRESET_COLORS[i]);
            boolean isCur = (PRESET_COLORS[i] == selectedColor);
            int border = isCur ? 0xFFFFFFFF : 0xFF555555;
            graphics.fill(sx, sy, sx + swatchSize, sy + 1, border);
            graphics.fill(sx, sy + swatchSize - 1, sx + swatchSize, sy + swatchSize, border);
            graphics.fill(sx, sy, sx + 1, sy + swatchSize, border);
            graphics.fill(sx + swatchSize - 1, sy, sx + swatchSize, sy + swatchSize, border);
        }
    }

    public boolean mouseClicked(double mouseX, double mouseY, int formX, int startY, Consumer<String> hexUpdater) {
        int swatchStartX = formX + 130;
        int swatchSize = 12;
        int swatchGap = 3;

        for (int i = 0; i < PRESET_COLORS.length; i++) {
            int row = i / 5;
            int col = i % 5;
            int sx = swatchStartX + col * (swatchSize + swatchGap);
            int sy = startY + row * (swatchSize + swatchGap);
            if (mouseX >= sx && mouseX <= sx + swatchSize && mouseY >= sy && mouseY <= sy + swatchSize) {
                selectedColor = PRESET_COLORS[i];
                if (hexUpdater != null) {
                    hexUpdater.accept(formatHex());
                }
                return true;
            }
        }
        return false;
    }
}
