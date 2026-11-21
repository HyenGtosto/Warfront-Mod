package com.warfront.client.gui;

import com.warfront.block.entity.LoadedShellType;
import com.warfront.menu.FriendlyMortarMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

public class FriendlyMortarScreen extends AbstractFortificationScreen<FriendlyMortarMenu> {

    public FriendlyMortarScreen(FriendlyMortarMenu menu, Inventory playerInventory, Component title) {
        super(menu, playerInventory, title);
    }

    @Override
    protected void renderChamberItem(GuiGraphics guiGraphics, int chamberX, int chamberY) {
        LoadedShellType shell = this.menu.getLoadedShell();
        if (shell != LoadedShellType.NONE) {
            ItemStack rep = shell.createRepresentativeStack();
            if (!rep.isEmpty()) {
                guiGraphics.renderItem(rep, chamberX, chamberY);
            }
        }
    }

    @Override
    protected String getLangPrefix() {
        return "friendly_mortar";
    }

    @Override
    protected Component getChamberTooltip() {
        LoadedShellType shell = this.menu.getLoadedShell();
        return (shell == LoadedShellType.NONE)
                ? Component.translatable("screen.warfront.friendly_mortar.chamber_empty")
                : Component.translatable("screen.warfront.friendly_mortar.chamber_loaded", shell.getDisplayName());
    }
}
