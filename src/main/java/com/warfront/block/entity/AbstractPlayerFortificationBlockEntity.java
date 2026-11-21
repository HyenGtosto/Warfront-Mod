package com.warfront.block.entity;

import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Shared base for player-built Warfront defensive turrets (Friendly Mortar, Friendly Ballista).
 * Centralizes inventory/hopper access, conditional fuel burn, chamber voiding,
 * faction ownership, and non-blocking periodic territorial ownership verification.
 */
public abstract class AbstractPlayerFortificationBlockEntity extends AbstractTurretBlockEntity implements MenuProvider, WorldlyContainer {

    public static final int AMMO_SLOTS = 5;
    public static final int TOTAL_SLOTS = 6;
    public static final int FUEL_SLOT = 5;

    private static final int[] SLOTS_TOP = new int[]{0, 1, 2, 3, 4};
    private static final int[] SLOTS_BOTTOM = new int[]{5};
    private static final int[] SLOTS_SIDES = new int[]{0, 1, 2, 3, 4, 5};

    protected final NonNullList<ItemStack> items = NonNullList.withSize(TOTAL_SLOTS, ItemStack.EMPTY);

    protected int burnTimeRemaining = 0;
    protected int currentFuelDuration = 0;
    protected boolean burnPaused = false;

    protected UUID ownerFactionId = null;
    protected boolean deactivated = false;
    private int territoryCheckInterval = 40;

    protected final ContainerData dataAccess = new ContainerData() {
        @Override
        public int get(int index) {
            return switch (index) {
                case 0 -> burnTimeRemaining;
                case 1 -> currentFuelDuration;
                case 2 -> calculateMaxFuelTicks() & 0xFFFF;
                case 3 -> (calculateMaxFuelTicks() >> 16) & 0xFFFF;
                case 4 -> getChamberDataValue();
                case 5 -> burnPaused ? 1 : 0;
                case 6 -> deactivated ? 1 : 0;
                default -> 0;
            };
        }

        @Override
        public void set(int index, int value) {
            switch (index) {
                case 0 -> burnTimeRemaining = value;
                case 1 -> currentFuelDuration = value;
                case 4 -> setChamberDataValue(value);
                case 5 -> burnPaused = (value == 1);
                case 6 -> deactivated = (value == 1);
            }
        }

        @Override
        public int getCount() {
            return 7;
        }
    };

    protected AbstractPlayerFortificationBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, float initialPitch) {
        super(type, pos, state, initialPitch);
    }

    protected abstract int getChamberDataValue();

    protected abstract void setChamberDataValue(int value);

    protected abstract boolean hasChamberedAmmo();

    public abstract void voidChamber();

    public abstract boolean isValidAmmoItem(ItemStack stack);

    /**
     * Verifies territorial control every 40 ticks (2s).
     *
     * @return false if the turret was destroyed due to AI conquest; true otherwise
     */
    protected boolean tickTerritorialVerification(ServerLevel serverLevel) {
        this.territoryCheckInterval++;
        if (this.territoryCheckInterval >= 40) {
            this.territoryCheckInterval = 0;
            if (this.ownerFactionId != null) {
                RegionData.Region reg = RegionData.get(serverLevel).regionAt(this.worldPosition);
                if (reg.owner().isAI()) {
                    clearContent();
                    voidChamber();
                    serverLevel.destroyBlock(this.worldPosition, false);
                    return false;
                }
                boolean shouldBeActive = (reg.owner() == Faction.HUMANITY
                        && reg.playerFactionId() != null
                        && reg.playerFactionId().equals(this.ownerFactionId));
                if (this.deactivated == shouldBeActive) {
                    this.deactivated = !shouldBeActive;
                    setChanged();
                    serverLevel.sendBlockUpdated(this.worldPosition, getBlockState(), getBlockState(), 3);
                }
            }
        }
        return true;
    }

    protected boolean tickConditionalFuelBurn() {
        boolean stateChanged = false;
        boolean hasAmmoOrChamber = hasChamberedAmmo() || hasAmmoInSlots();
        if (hasAmmoOrChamber) {
            this.burnPaused = false;
            if (this.burnTimeRemaining > 0) {
                this.burnTimeRemaining--;
            } else {
                ItemStack fuelStack = this.items.get(FUEL_SLOT);
                if (!fuelStack.isEmpty() && AbstractFurnaceBlockEntity.isFuel(fuelStack)) {
                    int duration = fuelStack.getBurnTime(RecipeType.SMELTING);
                    if (duration > 0) {
                        fuelStack.shrink(1);
                        this.burnTimeRemaining = duration;
                        this.currentFuelDuration = duration;
                        stateChanged = true;
                    }
                }
            }
        } else {
            this.burnPaused = true;
        }
        return stateChanged;
    }

    public UUID getOwnerFactionId() {
        return this.ownerFactionId;
    }

    public void setOwnerFactionId(UUID ownerFactionId) {
        this.ownerFactionId = ownerFactionId;
        setChanged();
    }

    public boolean isDeactivated() {
        return this.deactivated;
    }

    public void setDeactivated(boolean deactivated) {
        this.deactivated = deactivated;
        setChanged();
    }

    public boolean isOperational() {
        if (this.deactivated) {
            return false;
        }
        return this.burnTimeRemaining > 0
                || (!this.items.get(FUEL_SLOT).isEmpty() && (hasChamberedAmmo() || hasAmmoInSlots()));
    }

    public boolean hasAmmoInSlots() {
        for (int i = 0; i < AMMO_SLOTS; i++) {
            if (!this.items.get(i).isEmpty()) return true;
        }
        return false;
    }

    public int calculateMaxFuelTicks() {
        int total = this.burnTimeRemaining;
        ItemStack fuelStack = this.items.get(FUEL_SLOT);
        if (!fuelStack.isEmpty() && AbstractFurnaceBlockEntity.isFuel(fuelStack)) {
            int duration = fuelStack.getBurnTime(RecipeType.SMELTING);
            total += duration * fuelStack.getCount();
        }
        return total;
    }

    // --- Container & Inventory Implementation ---

    @Override
    public int getContainerSize() {
        return TOTAL_SLOTS;
    }

    @Override
    public boolean isEmpty() {
        for (ItemStack stack : this.items) {
            if (!stack.isEmpty()) return false;
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        return this.items.get(slot);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        ItemStack result = ContainerHelper.removeItem(this.items, slot, amount);
        if (!result.isEmpty()) setChanged();
        return result;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return ContainerHelper.takeItem(this.items, slot);
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        this.items.set(slot, stack);
        if (stack.getCount() > getMaxStackSize()) {
            stack.setCount(getMaxStackSize());
        }
        setChanged();
    }

    @Override
    public boolean stillValid(Player player) {
        return Container.stillValidBlockEntity(this, player);
    }

    @Override
    public void clearContent() {
        this.items.clear();
        setChanged();
    }

    @Override
    public int[] getSlotsForFace(Direction side) {
        if (side == Direction.DOWN) return SLOTS_BOTTOM;
        if (side == Direction.UP) return SLOTS_TOP;
        return SLOTS_SIDES;
    }

    @Override
    public boolean canPlaceItemThroughFace(int index, ItemStack stack, @Nullable Direction direction) {
        if (index == FUEL_SLOT) {
            return AbstractFurnaceBlockEntity.isFuel(stack);
        }
        return isValidAmmoItem(stack);
    }

    @Override
    public boolean canTakeItemThroughFace(int index, ItemStack stack, Direction direction) {
        return true;
    }

    // --- Serialization & Sync ---

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, this.items, registries);
        saveAimNbt(tag);
        tag.putInt("BurnTimeRemaining", this.burnTimeRemaining);
        tag.putInt("CurrentFuelDuration", this.currentFuelDuration);
        tag.putBoolean("BurnPaused", this.burnPaused);
        tag.putBoolean("Deactivated", this.deactivated);
        if (this.ownerFactionId != null) {
            tag.putUUID("OwnerFactionId", this.ownerFactionId);
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        this.items.clear();
        ContainerHelper.loadAllItems(tag, this.items, registries);
        loadAimNbt(tag);
        this.burnTimeRemaining = tag.getInt("BurnTimeRemaining");
        this.currentFuelDuration = tag.getInt("CurrentFuelDuration");
        this.burnPaused = tag.getBoolean("BurnPaused");
        this.deactivated = tag.getBoolean("Deactivated");
        this.ownerFactionId = tag.hasUUID("OwnerFactionId") ? tag.getUUID("OwnerFactionId") : null;
    }

    @Override
    protected void writeExtraUpdateTag(CompoundTag tag) {
        tag.putBoolean("Deactivated", this.deactivated);
    }

    @Override
    protected void readExtraUpdateTag(CompoundTag tag) {
        this.deactivated = tag.getBoolean("Deactivated");
    }
}
