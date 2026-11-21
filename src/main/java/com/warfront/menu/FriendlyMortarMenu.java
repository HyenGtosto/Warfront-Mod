package com.warfront.menu;

import com.warfront.block.entity.LoadedShellType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;

public class FriendlyMortarMenu extends AbstractFortificationMenu {

    public FriendlyMortarMenu(int containerId, Inventory playerInventory) {
        super(WarfrontMenus.FRIENDLY_MORTAR_MENU.get(), containerId, playerInventory);
    }

    public FriendlyMortarMenu(int containerId, Inventory playerInventory, FriendlyByteBuf buf) {
        super(WarfrontMenus.FRIENDLY_MORTAR_MENU.get(), containerId, playerInventory, buf);
    }

    public FriendlyMortarMenu(int containerId, Inventory playerInventory, Container container, ContainerData data) {
        super(WarfrontMenus.FRIENDLY_MORTAR_MENU.get(), containerId, playerInventory, container, data);
    }

    @Override
    protected boolean isValidAmmo(ItemStack stack) {
        return LoadedShellType.fromItem(stack.getItem()) != LoadedShellType.NONE;
    }

    public LoadedShellType getLoadedShell() {
        return LoadedShellType.fromId(getRawChamberData());
    }
}
