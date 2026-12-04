package dev.mcharry.arcana.decor.extension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SpongeBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WetSpongeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders;

/** Exact native block families for the Hub's second historical art extension. */
public final class HubExtendedBlocks {
    private static final List<BlockItem> ITEMS = new ArrayList<>();
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static Block seaPickle;
    private static Block obsidian;
    private static Block sponge;
    private static Block wetSponge;

    private HubExtendedBlocks() {}

    public static void init() {
        // The native FireBlock uses a separate registry for planks and wooden stairs.
        register(block -> FlammableBlockRegistry.getDefaultInstance().add(block, 5, 20));
    }

    static void register(Consumer<Block> flammableWood) {
        registerPlain(Blocks.CONCRETE.lime());
        registerPlain(Blocks.POLISHED_DIORITE);
        Block acaciaPlanks = register(Blocks.ACACIA_PLANKS, Block::new, true);
        flammableWood.accept(acaciaPlanks);
        registerPlain(Blocks.CUT_RED_SANDSTONE);
        register(Blocks.JUNGLE_BUTTON, properties -> new ButtonBlock(BlockSetType.JUNGLE, 30, properties), true);
        seaPickle = register(Blocks.SEA_PICKLE, SeaPickleBlock::new, false);
        flammableWood.accept(register(Blocks.ACACIA_STAIRS, properties -> new StairBlock(acaciaPlanks.defaultBlockState(), properties), true));
        register(Blocks.SANDSTONE_STAIRS, properties -> new StairBlock(Blocks.SANDSTONE.defaultBlockState(), properties), false);
        obsidian = registerPlain(Blocks.OBSIDIAN);
        sponge = register(Blocks.SPONGE, SpongeBlock::new, false);
        wetSponge = register(Blocks.WET_SPONGE, WetSpongeBlock::new, false);

        flammableWood.accept(register(Blocks.SPRUCE_PLANKS, Block::new, true));
        registerPlain(Blocks.CRACKED_STONE_BRICKS);
        registerPlain(Blocks.CONCRETE.red());
        registerPlain(Blocks.DYED_TERRACOTTA.white());
        flammableWood.accept(register(Blocks.OAK_PLANKS, Block::new, true));
        flammableWood.accept(register(Blocks.JUNGLE_PLANKS, Block::new, true));
        registerPlain(Blocks.DIORITE);
        registerPlain(Blocks.CHISELED_SANDSTONE);
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    /** Arcana registry IDs mapped to the native source blocks. */
    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    // Internal entry points called by handlers woven into Minecraft classes.
    public static Block pickleChild(Block parent) {
        return parent == seaPickle ? seaPickle : Blocks.SEA_PICKLE;
    }

    public static Block absorbedSponge(Block dry) {
        return dry == sponge ? wetSponge : Blocks.WET_SPONGE;
    }

    public static Block evaporatedSponge(Block wet) {
        return wet == wetSponge ? sponge : Blocks.SPONGE;
    }

    public static boolean matchesFurnaceInput(ItemStack stack, Object expected) {
        return stack.getItem() == expected || (expected == Items.WET_SPONGE && wetSponge != null && stack.is(wetSponge.asItem()));
    }

    public static boolean matchesCrystalBase(BlockState state, Object expected) {
        return state.getBlock() == expected || (expected == Blocks.OBSIDIAN && state.getBlock() == obsidian);
    }

    private static Block registerPlain(Block source) {
        return register(source, Block::new, false);
    }

    private static Block register(Block source, Function<Block.Properties, Block> factory, boolean woodFuel) {
        Identifier sourceId = BuiltInRegistries.BLOCK.getKey(source);
        Identifier id = Identifier.fromNamespaceAndPath("arcana", "hub_extended/" + sourceId.getPath());
        var blockKey = ResourceKey.create(Registries.BLOCK, id);
        var lootKey = ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"));
        var properties = Block.Properties.ofFullCopy(source).setId(blockKey).overrideLootTable(Optional.of(lootKey));
        Block block = Registry.register(BuiltInRegistries.BLOCK, blockKey, factory.apply(properties));

        var itemKey = ResourceKey.create(Registries.ITEM, id);
        var itemProperties = new Item.Properties().setId(itemKey).useBlockDescriptionPrefix();
        if (woodFuel) itemProperties.cookingFuel(ContextIntProviders.COOKING_TIME_WOOD_BLOCKS);
        BlockItem item = Registry.register(BuiltInRegistries.ITEM, itemKey, new BlockItem(block, itemProperties));
        item.registerBlocks(Item.BY_BLOCK, item);
        ITEMS.add(item);
        SOURCES.put(id, source);
        return block;
    }
}
