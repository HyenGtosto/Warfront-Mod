package com.warfront.client.gui;

import com.warfront.block.WarfrontBlocks;
import com.warfront.menu.FriendlyBallistaMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

public class FriendlyBallistaScreen extends AbstractFortificationScreen<FriendlyBallistaMenu> {

    public FriendlyBallistaScreen(FriendlyBallistaMenu menu, Inventory playerInventory, Component title) {
        super(menu, playerInventory, title);
    }

    @Override
    protected void renderChamberItem(GuiGraphics guiGraphics, int chamberX, int chamberY) {
        if (this.menu.isBoltChambered()) {
            guiGraphics.renderItem(new ItemStack(WarfrontBlocks.BALLISTA_BOLT_ITEM.get()), chamberX, chamberY);
        }
    }

    @Override
    protected String getLangPrefix() {
        return "friendly_ballista";
    }

    @Override
    protected Component getChamberTooltip() {
        return this.menu.isBoltChambered()
                ? Component.translatable("screen.warfront.friendly_ballista.chamber_loaded")
                : Component.translatable("screen.warfront.friendly_ballista.chamber_empty");
    }
}
