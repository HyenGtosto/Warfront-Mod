package com.warfront.block;

import com.warfront.Warfront;
import com.warfront.item.MapTerminalItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class WarfrontBlocks {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(Warfront.MOD_ID);
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(Warfront.MOD_ID);
    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, Warfront.MOD_ID);

    public static final DeferredBlock<Block> CLAIM_CORE = BLOCKS.registerSimpleBlock("claim_core",
            BlockBehaviour.Properties.ofFullCopy(Blocks.DIRT));
    public static final DeferredItem<BlockItem> CLAIM_CORE_ITEM = ITEMS.registerSimpleBlockItem("claim_core", CLAIM_CORE);

    public static final DeferredBlock<Block> COMMAND_TERMINAL = BLOCKS.register("command_terminal",
            () -> new CommandTerminalBlock(BlockBehaviour.Properties.ofFullCopy(Blocks.DIRT)));
    public static final DeferredItem<BlockItem> COMMAND_TERMINAL_ITEM = ITEMS.registerSimpleBlockItem("command_terminal", COMMAND_TERMINAL);

    public static final DeferredItem<Item> MAP_TERMINAL = ITEMS.register("map_terminal",
            () -> new MapTerminalItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<Item> TESTING_MAP_TERMINAL = ITEMS.register("testing_map_terminal",
            () -> new com.warfront.item.TestingMapTerminalItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<Item> PILLAGER_ELITE_SPAWN_EGG = ITEMS.register("pillager_elite_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_ELITE, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_WARRIOR_SPAWN_EGG = ITEMS.register("pillager_warrior_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_WARRIOR, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_SCOUT_SPAWN_EGG = ITEMS.register("pillager_scout_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_SCOUT, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_RIFLEMAN_SPAWN_EGG = ITEMS.register("pillager_rifleman_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_RIFLEMAN, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_MARKSMAN_SPAWN_EGG = ITEMS.register("pillager_marksman_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_MARKSMAN, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_COMMANDER_SPAWN_EGG = ITEMS.register("pillager_commander_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_COMMANDER, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_ALCHEMIST_SPAWN_EGG = ITEMS.register("pillager_alchemist_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_ALCHEMIST, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_CANNONEER_SPAWN_EGG = ITEMS.register("pillager_cannoneer_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_CANNONEER, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_RAPIDBOW_SPAWN_EGG = ITEMS.register("pillager_rapidbow_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_RAPIDBOW, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_IRONCLAD_SPAWN_EGG = ITEMS.register("pillager_ironclad_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_IRONCLAD, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    public static final DeferredItem<Item> PILLAGER_LEGIONNAIRE_SPAWN_EGG = ITEMS.register("pillager_legionnaire_spawn_egg",
            () -> new net.neoforged.neoforge.common.DeferredSpawnEggItem(com.warfront.entity.ModEntities.PILLAGER_LEGIONNAIRE, 0xFFFFFF, 0xFFFFFF, new Item.Properties()));

    // --- Reward / Pristine Machinery Blocks & Items ---
    public static final DeferredBlock<Block> SALVAGED_MORTAR_CORE = BLOCKS.registerSimpleBlock("salvaged_mortar_core",
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(5.0F, 1200.0F)
                    .sound(SoundType.NETHERITE_BLOCK)
                    .requiresCorrectToolForDrops());
    public static final DeferredItem<BlockItem> SALVAGED_MORTAR_CORE_ITEM = ITEMS.registerSimpleBlockItem("salvaged_mortar_core", SALVAGED_MORTAR_CORE);

    public static final DeferredBlock<Block> HEAVY_PIVOT_BEARING = BLOCKS.registerSimpleBlock("heavy_pivot_bearing",
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(5.0F, 1200.0F)
                    .sound(SoundType.NETHERITE_BLOCK)
                    .requiresCorrectToolForDrops());
    public static final DeferredItem<BlockItem> HEAVY_PIVOT_BEARING_ITEM = ITEMS.registerSimpleBlockItem("heavy_pivot_bearing", HEAVY_PIVOT_BEARING);

    // --- Biome Tactical Salvage & Specialized Components ---
    public static final DeferredItem<Item> GIANT_BOLT_BUNDLE = ITEMS.register("giant_bolt_bundle",
            () -> new Item(new Item.Properties().stacksTo(16)) {
                @Override
                public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    ItemStack held = player.getItemInHand(hand);
                    if (!level.isClientSide()) {
                        held.shrink(1);
                        ItemStack bolts = new ItemStack(BALLISTA_BOLT_ITEM.get(), 16);
                        if (!player.getInventory().add(bolts)) {
                            player.drop(bolts, false);
                        }
                        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                                SoundEvents.BUNDLE_DROP_CONTENTS, SoundSource.PLAYERS, 1.0F, 1.0F);
                    }
                    return InteractionResultHolder.sidedSuccess(held, level.isClientSide());
                }
            });
    public static final DeferredItem<Item> CRYO_ARTILLERY_SHELL = ITEMS.register("cryo_artillery_shell",
            () -> new Item(new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> PILLAGER_JAVELIN = ITEMS.register("pillager_javelin",
            () -> new com.warfront.item.PillagerJavelinItem(new Item.Properties().stacksTo(4)));

    // --- Zombie Faction Bio-Stims (No recipes yet; tested on Pillager gameplay first) ---
    public static final DeferredItem<Item> COMBAT_STIM = ITEMS.register("combat_stim",
            () -> new com.warfront.item.StimInjectorItem(
                    com.warfront.item.StimInjectorItem.StimType.COMBAT,
                    new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> ACROBATICS_STIM = ITEMS.register("acrobatics_stim",
            () -> new com.warfront.item.StimInjectorItem(
                    com.warfront.item.StimInjectorItem.StimType.ACROBATICS,
                    new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> HEALING_STIM = ITEMS.register("healing_stim",
            () -> new com.warfront.item.StimInjectorItem(
                    com.warfront.item.StimInjectorItem.StimType.HEALING,
                    new Item.Properties().stacksTo(16)));

    // --- Warhorn Tower Objective Block ---
    public static final DeferredBlock<Block> WARHORN = BLOCKS.registerSimpleBlock("warhorn",
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(2.5F, 1.5F)
                    .sound(SoundType.METAL));
    public static final DeferredItem<BlockItem> WARHORN_ITEM = ITEMS.registerSimpleBlockItem("warhorn", WARHORN);

    // --- Salvage Machinery Blocks (Armored during combat, disarmed on victory) ---
    public static final DeferredBlock<Block> COMMANDER_WAR_DESK = BLOCKS.register("commander_war_desk",
            () -> new SalvageMachineryBlock(SalvageMachineryBlock.SalvageType.WAR_DESK));
    public static final DeferredItem<BlockItem> COMMANDER_WAR_DESK_ITEM = ITEMS.registerSimpleBlockItem("commander_war_desk", COMMANDER_WAR_DESK);

    // --- Heavy Emplacements ---
    public static final DeferredBlock<MortarBlock> MORTAR = BLOCKS.register("mortar", MortarBlock::new);
    public static final DeferredItem<BlockItem> MORTAR_ITEM = ITEMS.registerSimpleBlockItem("mortar", MORTAR);

    public static final DeferredBlock<PillagerBallistaBlock> PILLAGER_BALLISTA = BLOCKS.register("pillager_ballista", PillagerBallistaBlock::new);
    public static final DeferredItem<BlockItem> PILLAGER_BALLISTA_ITEM = ITEMS.registerSimpleBlockItem("pillager_ballista", PILLAGER_BALLISTA);

    public static final DeferredBlock<AmmoRackBlock> AMMO_RACK = BLOCKS.register("ammo_rack", () -> new AmmoRackBlock());
    public static final DeferredItem<BlockItem> AMMO_RACK_ITEM = ITEMS.registerSimpleBlockItem("ammo_rack", AMMO_RACK);

    public static final DeferredBlock<FriendlyMortarBlock> FRIENDLY_MORTAR = BLOCKS.register("friendly_mortar", FriendlyMortarBlock::new);
    public static final DeferredItem<BlockItem> FRIENDLY_MORTAR_ITEM = ITEMS.registerSimpleBlockItem("friendly_mortar", FRIENDLY_MORTAR);

    public static final DeferredBlock<FriendlyBallistaBlock> FRIENDLY_BALLISTA = BLOCKS.register("friendly_ballista", FriendlyBallistaBlock::new);
    public static final DeferredItem<BlockItem> FRIENDLY_BALLISTA_ITEM = ITEMS.registerSimpleBlockItem("friendly_ballista", FRIENDLY_BALLISTA);

    public static final DeferredBlock<BarbedWireBlock> BARBED_WIRE = BLOCKS.register("barbed_wire", () -> new BarbedWireBlock());
    public static final DeferredItem<BlockItem> BARBED_WIRE_ITEM = ITEMS.registerSimpleBlockItem("barbed_wire", BARBED_WIRE);

    public static final DeferredBlock<LandmineBlock> LANDMINE = BLOCKS.register("landmine", () -> new LandmineBlock(false));
    public static final DeferredItem<BlockItem> LANDMINE_ITEM = ITEMS.registerSimpleBlockItem("landmine", LANDMINE);

    public static final DeferredBlock<LandmineBlock> PILLAGER_LANDMINE = BLOCKS.register("pillager_landmine", () -> new LandmineBlock(true));
    public static final DeferredItem<BlockItem> PILLAGER_LANDMINE_ITEM = ITEMS.registerSimpleBlockItem("pillager_landmine", PILLAGER_LANDMINE);

    // --- Artillery & Ballista Ammunition ---
    public static final DeferredItem<Item> BALLISTA_BOLT_ITEM = ITEMS.register("ballista_bolt",
            () -> new Item(new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> HE_ARTILLERY_SHELL = ITEMS.register("he_artillery_shell",
            () -> new Item(new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> INCENDIARY_ARTILLERY_SHELL = ITEMS.register("incendiary_artillery_shell",
            () -> new Item(new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> AIRBURST_ARTILLERY_SHELL = ITEMS.register("airburst_artillery_shell",
            () -> new Item(new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> SMOKE_ARTILLERY_SHELL = ITEMS.register("smoke_artillery_shell",
            () -> new Item(new Item.Properties().stacksTo(16)));

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> WARFRONT_TAB = CREATIVE_MODE_TABS.register("warfront",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.warfront"))
                    .icon(() -> new ItemStack(MAP_TERMINAL.get()))
                    .displayItems((params, output) -> {
                        // Core & Command Tools
                        output.accept(CLAIM_CORE_ITEM);
                        output.accept(COMMAND_TERMINAL_ITEM);
                        output.accept(MAP_TERMINAL);
                        output.accept(TESTING_MAP_TERMINAL);

                        // Friendly Emplacements, Weapons & Ammunition
                        output.accept(FRIENDLY_MORTAR_ITEM);
                        output.accept(FRIENDLY_BALLISTA_ITEM);
                        output.accept(BARBED_WIRE_ITEM);
                        output.accept(LANDMINE_ITEM);
                        output.accept(PILLAGER_LANDMINE_ITEM);
                        output.accept(MORTAR_ITEM);
                        output.accept(PILLAGER_BALLISTA_ITEM);
                        output.accept(AMMO_RACK_ITEM);
                        output.accept(BALLISTA_BOLT_ITEM);
                        output.accept(GIANT_BOLT_BUNDLE);
                        output.accept(HE_ARTILLERY_SHELL);
                        output.accept(INCENDIARY_ARTILLERY_SHELL);
                        output.accept(AIRBURST_ARTILLERY_SHELL);
                        output.accept(SMOKE_ARTILLERY_SHELL);
                        output.accept(CRYO_ARTILLERY_SHELL);
                        output.accept(PILLAGER_JAVELIN);

                        // Mission & Salvage Blocks / Items
                        output.accept(WARHORN_ITEM);
                        output.accept(COMMANDER_WAR_DESK_ITEM);
                        output.accept(SALVAGED_MORTAR_CORE_ITEM);
                        output.accept(HEAVY_PIVOT_BEARING_ITEM);

                        // Bio-Stims
                        output.accept(COMBAT_STIM);
                        output.accept(ACROBATICS_STIM);
                        output.accept(HEALING_STIM);

                        // Spawn Eggs
                        output.accept(PILLAGER_ELITE_SPAWN_EGG);
                        output.accept(PILLAGER_WARRIOR_SPAWN_EGG);
                        output.accept(PILLAGER_SCOUT_SPAWN_EGG);
                        output.accept(PILLAGER_RIFLEMAN_SPAWN_EGG);
                        output.accept(PILLAGER_MARKSMAN_SPAWN_EGG);
                        output.accept(PILLAGER_COMMANDER_SPAWN_EGG);
                        output.accept(PILLAGER_ALCHEMIST_SPAWN_EGG);
                        output.accept(PILLAGER_CANNONEER_SPAWN_EGG);
                        output.accept(PILLAGER_RAPIDBOW_SPAWN_EGG);
                        output.accept(PILLAGER_IRONCLAD_SPAWN_EGG);
                        output.accept(PILLAGER_LEGIONNAIRE_SPAWN_EGG);
                    })
                    .build());

    private WarfrontBlocks() {
    }
}
