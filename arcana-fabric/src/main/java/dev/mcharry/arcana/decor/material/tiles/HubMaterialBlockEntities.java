package dev.mcharry.arcana.decor.material.tiles;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityType;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.GameMasterBlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.BeaconBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BrewingStandBlock;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CommandBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.ConduitBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.DropperBlock;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.SpawnerBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.TrappedChestBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders;

/** Local material variants whose block entities remain the original vanilla type and class. */
public final class HubMaterialBlockEntities {
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final Map<Block, Block> VANILLA_BY_VARIANT = new IdentityHashMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();

    private HubMaterialBlockEntities() {}

    public static void init() {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub material tiles registered twice");
        standard(Blocks.BEACON, BlockEntityTypes.BEACON, BeaconBlock::new);
        standard(Blocks.BREWING_STAND, BlockEntityTypes.BREWING_STAND, BrewingStandBlock::new);
        Block chain = register(Blocks.CHAIN_COMMAND_BLOCK, BlockEntityTypes.COMMAND_BLOCK,
                properties -> new CommandBlock(true, properties));
        item(chain, properties -> new GameMasterBlockItem(chain, properties));
        standard(Blocks.CHEST, BlockEntityTypes.CHEST, properties -> new ChestBlock(
                () -> BlockEntityTypes.CHEST, SoundEvents.CHEST_OPEN, SoundEvents.CHEST_CLOSE, properties));
        standard(Blocks.COMPARATOR, BlockEntityTypes.COMPARATOR, ComparatorBlock::new);
        standard(Blocks.CONDUIT, BlockEntityTypes.CONDUIT, ConduitBlock::new);
        standard(Blocks.DISPENSER, BlockEntityTypes.DISPENSER, DispenserBlock::new);
        standard(Blocks.DROPPER, BlockEntityTypes.DROPPER, DropperBlock::new);
        standard(Blocks.ENCHANTING_TABLE, BlockEntityTypes.ENCHANTING_TABLE, EnchantingTableBlock::new);
        standard(Blocks.FURNACE, BlockEntityTypes.FURNACE, FurnaceBlock::new);
        standard(Blocks.HOPPER, BlockEntityTypes.HOPPER, HopperBlock::new);
        standard(Blocks.JUKEBOX, BlockEntityTypes.JUKEBOX, JukeboxBlock::new);
        Block lectern = standard(Blocks.LECTERN, BlockEntityTypes.LECTERN, LecternBlock::new);
        // The lectern is explicitly present in FireBlock's native flammability table.
        FlammableBlockRegistry.getDefaultInstance().add(lectern, 20, 30);
        Block standingSign = register(Blocks.OAK_SIGN, BlockEntityTypes.SIGN,
                properties -> new StandingSignBlock(WoodType.OAK, properties));
        Block wallSign = register(Blocks.OAK_WALL_SIGN, BlockEntityTypes.SIGN,
                properties -> new WallSignBlock(WoodType.OAK, properties));
        item(standingSign, properties -> new StandingAndWallBlockItem(standingSign, wallSign, Direction.DOWN, properties));
        standard(Blocks.SOUL_CAMPFIRE, BlockEntityTypes.CAMPFIRE, properties -> new CampfireBlock(false, 2, properties));
        standard(Blocks.SPAWNER, BlockEntityTypes.MOB_SPAWNER, SpawnerBlock::new);
        standard(Blocks.TRAPPED_CHEST, BlockEntityTypes.TRAPPED_CHEST, TrappedChestBlock::new);
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    /** Arcana registry IDs mapped to the original vanilla blocks. */
    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    /** Internal mixin helper; preserves the expected vanilla block for all non-Arcana states. */
    public static Block vanillaSource(Block block) {
        return VANILLA_BY_VARIANT.getOrDefault(block, block);
    }

    public static boolean matchesVanilla(BlockState state, Object expected) {
        return vanillaSource(state.getBlock()) == expected;
    }

    /** Reuse the exact vanilla cleric/librarian POI holder, not a separate profession or invented POI. */
    public static BlockState nativeWorkstationState(BlockState state) {
        Block source = vanillaSource(state.getBlock());
        if (source != state.getBlock() && (source == Blocks.BREWING_STAND || source == Blocks.LECTERN)) {
            return source.withPropertiesOf(state);
        }
        return state;
    }

    /** The exact two wooden families only; Copper and normal/trapped cross-pairs remain separate. */
    public static boolean sameWoodenChestFamily(Block first, Block second) {
        Block original = vanillaSource(first);
        return (original == Blocks.CHEST || original == Blocks.TRAPPED_CHEST) && original == vanillaSource(second);
    }

    private static Block standard(Block source, BlockEntityType<?> type, Function<Block.Properties, Block> factory) {
        Block block = register(source, type, factory);
        item(block, properties -> new BlockItem(block, properties));
        return block;
    }

    private static Block register(Block source, BlockEntityType<?> type, Function<Block.Properties, Block> factory) {
        Identifier from = BuiltInRegistries.BLOCK.getKey(source);
        if (!"minecraft".equals(from.getNamespace()) || !type.isValid(source.defaultBlockState())) {
            throw new IllegalArgumentException("Unexpected native block entity membership for " + from);
        }
        var id = Identifier.fromNamespaceAndPath("arcana", "hub_material/" + from.getPath());
        var key = ResourceKey.create(Registries.BLOCK, id);
        // This is a material-only variant. Keep the source loot/conditions, including special drops
        // (e.g. soul campfire, spawner, chain command block and standing item from a wall sign).
        var properties = Block.Properties.ofFullCopy(source).setId(key).overrideLootTable(source.getLootTable());
        Block block = Registry.register(BuiltInRegistries.BLOCK, key, factory.apply(properties));
        // Use the actual registry singleton: the original NBT id, handler permissions, ticker and renderer all depend on it.
        ((FabricBlockEntityType) type).addValidBlock(block);
        if (!type.isValid(block.defaultBlockState())) {
            throw new IllegalStateException("Native block entity rejected " + id);
        }
        SOURCES.put(id, source);
        VANILLA_BY_VARIANT.put(block, source);
        return block;
    }

    private static void item(Block block, Function<Item.Properties, BlockItem> factory) {
        var id = BuiltInRegistries.BLOCK.getKey(block);
        var key = ResourceKey.create(Registries.ITEM, id);
        var properties = new Item.Properties().setId(key).useBlockDescriptionPrefix();
        applyNativeItemDefaults(properties, vanillaSource(block));
        // Fabric's BlockItemTracker binds the block(s), including the wall sign, once during registration.
        ITEMS.add(Registry.register(BuiltInRegistries.ITEM, key, factory.apply(properties)));
    }

    private static void applyNativeItemDefaults(Item.Properties properties, Block source) {
        // The main entrypoint runs before vanilla binds the item component maps. Match the explicit
        // vanilla Items registration values, not Item.components() or a new ItemStack at this stage.
        if (source == Blocks.CHEST || source == Blocks.TRAPPED_CHEST || source == Blocks.JUKEBOX || source == Blocks.LECTERN) {
            properties.cookingFuel(ContextIntProviders.COOKING_TIME_WOOD_BLOCKS);
        }
        if (source == Blocks.CHEST || source == Blocks.TRAPPED_CHEST || source == Blocks.BREWING_STAND
                || source == Blocks.DISPENSER || source == Blocks.DROPPER || source == Blocks.FURNACE
                || source == Blocks.HOPPER || source == Blocks.SOUL_CAMPFIRE) {
            properties.component(DataComponents.CONTAINER, ItemContainerContents.EMPTY);
        }
        if (source == Blocks.OAK_SIGN) {
            properties.cookingFuel(ContextIntProviders.COOKING_TIME_WOOD_ITEMS_LARGE).stacksTo(16).signText();
        }
        if (source == Blocks.BEACON) {
            properties.rarity(Rarity.RARE);
        } else if (source == Blocks.CHAIN_COMMAND_BLOCK) {
            properties.rarity(Rarity.EPIC);
        } else if (source == Blocks.CONDUIT) {
            properties.rarity(Rarity.UNCOMMON);
        }
    }
}
