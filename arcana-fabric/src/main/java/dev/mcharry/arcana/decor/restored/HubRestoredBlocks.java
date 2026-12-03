package dev.mcharry.arcana.decor.restored;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DropExperienceBlock;
import net.minecraft.world.level.block.PoweredBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders;

/** Hub replacements that retain their vanilla block behavior and full state definitions. */
public final class HubRestoredBlocks {
    private static final List<BlockItem> ITEMS = new ArrayList<>();
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();

    private HubRestoredBlocks() {}

    public static void init() {
        registerTrapdoor(Blocks.OAK_TRAPDOOR, BlockSetType.OAK);
        registerTrapdoor(Blocks.JUNGLE_TRAPDOOR, BlockSetType.JUNGLE);
        registerTrapdoor(Blocks.ACACIA_TRAPDOOR, BlockSetType.ACACIA);
        registerTrapdoor(Blocks.DARK_OAK_TRAPDOOR, BlockSetType.DARK_OAK);
        registerTrapdoor(Blocks.SPRUCE_TRAPDOOR, BlockSetType.SPRUCE);
        registerTrapdoor(Blocks.BIRCH_TRAPDOOR, BlockSetType.BIRCH);
        registerTrapdoor(Blocks.IRON_TRAPDOOR, BlockSetType.IRON);

        register(Blocks.GOLD_BLOCK, Block::new);
        Block coalBlock = register(Blocks.COAL_BLOCK, Block::new);
        // Vanilla FireBlock registers coal separately from its Block.Properties.
        FlammableBlockRegistry.getDefaultInstance().add(coalBlock, 5, 5);
        register(Blocks.IRON_BLOCK, Block::new);
        register(Blocks.DIAMOND_BLOCK, Block::new);
        register(Blocks.EMERALD_BLOCK, Block::new);

        registerOre(Blocks.COAL_ORE, UniformInt.of(0, 2));
        registerOre(Blocks.IRON_ORE, ConstantInt.of(0));
        registerOre(Blocks.GOLD_ORE, ConstantInt.of(0));
        registerOre(Blocks.DIAMOND_ORE, UniformInt.of(3, 7));
        registerOre(Blocks.EMERALD_ORE, UniformInt.of(3, 7));
        registerOre(Blocks.LAPIS_ORE, UniformInt.of(2, 5));
        registerOre(Blocks.NETHER_QUARTZ_ORE, UniformInt.of(2, 5));

        register(Blocks.REDSTONE_BLOCK, PoweredBlock::new);
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    /** Maps registered Arcana block IDs to their vanilla source blocks. */
    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    private static void registerTrapdoor(Block source, BlockSetType type) {
        // ofFullCopy retains lava ignition for wood; the constructor supplies the set's sounds.
        register(source, properties -> new RestoredTrapdoor(type, properties));
    }

    private static void registerOre(Block source, IntProvider experience) {
        register(source, properties -> new DropExperienceBlock(experience, properties));
    }

    private static Block register(Block source, Function<Block.Properties, Block> factory) {
        var sourceId = BuiltInRegistries.BLOCK.getKey(source);
        var id = Identifier.fromNamespaceAndPath("arcana", "hub_restored/" + sourceId.getPath());
        var blockKey = ResourceKey.create(Registries.BLOCK, id);
        var lootKey = ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"));
        var properties = Block.Properties.ofFullCopy(source).setId(blockKey).overrideLootTable(Optional.of(lootKey));
        var block = Registry.register(BuiltInRegistries.BLOCK, blockKey, factory.apply(properties));

        var itemKey = ResourceKey.create(Registries.ITEM, id);
        var itemProperties = new Item.Properties().setId(itemKey).useBlockDescriptionPrefix();
        // Vanilla item components are bound after mod registration. Use the same
        // fuel providers as the vanilla Items registrations instead of reading them here.
        if (source == Blocks.COAL_BLOCK) {
            itemProperties.cookingFuel(ContextIntProviders.COOKING_TIME_COAL_BLOCK);
        } else if (source instanceof TrapDoorBlock && source != Blocks.IRON_TRAPDOOR) {
            itemProperties.cookingFuel(ContextIntProviders.COOKING_TIME_WOOD_BLOCKS);
        }
        ITEMS.add(Registry.register(BuiltInRegistries.ITEM, itemKey, new BlockItem(block, itemProperties)));
        SOURCES.put(id, source);
        return block;
    }

    private static final class RestoredTrapdoor extends TrapDoorBlock {
        private RestoredTrapdoor(BlockSetType type, Properties properties) {
            super(type, properties);
        }
    }
}
