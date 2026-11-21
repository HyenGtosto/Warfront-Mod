package com.warfront.menu;

import com.warfront.block.WarfrontBlocks;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;

public class FriendlyBallistaMenu extends AbstractFortificationMenu {

    public FriendlyBallistaMenu(int containerId, Inventory playerInventory) {
        super(WarfrontMenus.FRIENDLY_BALLISTA_MENU.get(), containerId, playerInventory);
    }

    public FriendlyBallistaMenu(int containerId, Inventory playerInventory, FriendlyByteBuf buf) {
        super(WarfrontMenus.FRIENDLY_BALLISTA_MENU.get(), containerId, playerInventory, buf);
    }

    public FriendlyBallistaMenu(int containerId, Inventory playerInventory, Container container, ContainerData data) {
        super(WarfrontMenus.FRIENDLY_BALLISTA_MENU.get(), containerId, playerInventory, container, data);
    }

    @Override
    protected boolean isValidAmmo(ItemStack stack) {
        return stack.is(WarfrontBlocks.BALLISTA_BOLT_ITEM.get());
    }

    public boolean isBoltChambered() {
        return getRawChamberData() == 1;
    }
}
