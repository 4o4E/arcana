package dev.mcharry.arcana.decor.material.circuit;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.WeightedPressurePlateBlock;
import net.minecraft.world.level.block.state.properties.BlockSetType;

/** Native circuit blocks selected from occupied, changed Hub material states. */
public final class HubMaterialCircuits {
    private static final String MAP = "/arcana/hub-material-circuits-map.json";
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final Map<ResourceKey<Item>, ResourceKey<Item>> ITEM_SOURCES = new LinkedHashMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();
    private static RedstoneWireBlock hubWire;

    private HubMaterialCircuits() {}

    public static void init() {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub material circuits registered twice");
        Map<Block, Function<Block.Properties, Block>> factories = Map.ofEntries(
            Map.entry(Blocks.ACACIA_BUTTON, button(BlockSetType.ACACIA, 30)),
            Map.entry(Blocks.ACACIA_PRESSURE_PLATE, plate(BlockSetType.ACACIA)),
            Map.entry(Blocks.BIRCH_BUTTON, button(BlockSetType.BIRCH, 30)),
            Map.entry(Blocks.BIRCH_PRESSURE_PLATE, plate(BlockSetType.BIRCH)),
            Map.entry(Blocks.CRIMSON_PRESSURE_PLATE, plate(BlockSetType.CRIMSON)),
            Map.entry(Blocks.DARK_OAK_BUTTON, button(BlockSetType.DARK_OAK, 30)),
            Map.entry(Blocks.DARK_OAK_PRESSURE_PLATE, plate(BlockSetType.DARK_OAK)),
            Map.entry(Blocks.HEAVY_WEIGHTED_PRESSURE_PLATE, p -> new WeightedPressurePlateBlock(150, BlockSetType.IRON, p)),
            Map.entry(Blocks.JUNGLE_PRESSURE_PLATE, plate(BlockSetType.JUNGLE)),
            Map.entry(Blocks.LEVER, LeverBlock::new),
            Map.entry(Blocks.LIGHT_WEIGHTED_PRESSURE_PLATE, p -> new WeightedPressurePlateBlock(15, BlockSetType.GOLD, p)),
            Map.entry(Blocks.OAK_BUTTON, button(BlockSetType.OAK, 30)),
            Map.entry(Blocks.OAK_PRESSURE_PLATE, plate(BlockSetType.OAK)),
            Map.entry(Blocks.REDSTONE_LAMP, RedstoneLampBlock::new),
            Map.entry(Blocks.REDSTONE_TORCH, RedstoneTorchBlock::new),
            Map.entry(Blocks.REDSTONE_WALL_TORCH, RedstoneWallTorchBlock::new),
            Map.entry(Blocks.REDSTONE_WIRE, RedstoneWireBlock::new),
            Map.entry(Blocks.REPEATER, RepeaterBlock::new),
            Map.entry(Blocks.SPRUCE_BUTTON, button(BlockSetType.SPRUCE, 30)),
            Map.entry(Blocks.STONE_BUTTON, button(BlockSetType.STONE, 20)),
            Map.entry(Blocks.STONE_PRESSURE_PLATE, plate(BlockSetType.STONE)),
            Map.entry(Blocks.WARPED_PRESSURE_PLATE, plate(BlockSetType.WARPED)));
        var declared = declarations();
        if (!factories.keySet().equals(Set.copyOf(declared.values()))) {
            throw new IllegalStateException("Unexpected source in " + MAP);
        }
        declared.keySet().forEach(id -> {
            if (BuiltInRegistries.BLOCK.containsKey(id) || BuiltInRegistries.ITEM.containsKey(id)) {
                throw new IllegalStateException("Duplicate Hub material circuit " + id);
            }
        });
        Map<Block, Block> variants = new LinkedHashMap<>();
        declared.forEach((id, source) -> variants.put(source, registerBlock(id, source, factories.get(source))));
        hubWire = (RedstoneWireBlock) variants.get(Blocks.REDSTONE_WIRE);
        variants.forEach((source, variant) -> {
            if (source != Blocks.REDSTONE_WALL_TORCH) {
                registerItem(source, variant, variants.get(Blocks.REDSTONE_WALL_TORCH));
            }
        });
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    /** Maps registered Arcana block IDs to their exact vanilla source singleton. */
    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    private static Map<Identifier, Block> declarations() {
        try (var input = Objects.requireNonNull(HubMaterialCircuits.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            var result = new LinkedHashMap<Identifier, Block>();
            JsonParser.parseReader(reader).getAsJsonObject().entrySet().forEach(entry -> {
                var source = Identifier.parse(entry.getKey());
                var target = Identifier.parse(entry.getValue().getAsString());
                if (!source.getNamespace().equals("minecraft") || !target.equals(targetId(source.getPath()))) {
                    throw new IllegalStateException("Invalid Hub material circuit: " + entry);
                }
                result.put(target, BuiltInRegistries.BLOCK.getOptional(source).orElseThrow());
            });
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read " + MAP, error);
        }
    }

    private static Identifier targetId(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path);
    }

    private static Block registerBlock(Identifier id, Block source, Function<Block.Properties, Block> factory) {
        var key = ResourceKey.create(Registries.BLOCK, id);
        // The wall torch shares its loot table with the standing torch, just like vanilla.
        var lootId = source == Blocks.REDSTONE_WALL_TORCH ? targetId("redstone_torch") : id;
        var loot = ResourceKey.create(Registries.LOOT_TABLE, lootId.withPrefix("blocks/"));
        var variant = factory.apply(Block.Properties.ofFullCopy(source).setId(key)
            .overrideLootTable(source.getLootTable().map(ignored -> loot)));
        if (variant.getClass() != source.getClass()) throw new IllegalStateException("Non-native factory for " + id);
        Registry.register(BuiltInRegistries.BLOCK, key, variant);
        SOURCES.put(id, source);
        return variant;
    }

    private static void registerItem(Block source, Block variant, Block wallTorch) {
        var id = BuiltInRegistries.BLOCK.getKey(variant);
        var key = ResourceKey.create(Registries.ITEM, id);
        var original = source.asItem();
        var properties = new Item.Properties().setId(key).requiredFeatures(original.requiredFeatures());
        if (source == Blocks.REDSTONE_WIRE) properties.useItemDescriptionPrefix();
        else properties.useBlockDescriptionPrefix();
        BlockItem item = source == Blocks.REDSTONE_TORCH
            ? new StandingAndWallBlockItem(variant, wallTorch, Direction.DOWN, properties)
            : new BlockItem(variant, properties);
        if (original == Items.AIR || item.getClass() != original.getClass()) {
            throw new IllegalStateException("Unexpected native item for " + id);
        }
        // Fabric's BlockItemTracker also binds the wall block of StandingAndWallBlockItem.
        ITEMS.add(Registry.register(BuiltInRegistries.ITEM, key, item));
        ITEM_SOURCES.put(key, BuiltInRegistries.ITEM.getResourceKey(original).orElseThrow());
    }

    private static Function<Block.Properties, Block> button(BlockSetType type, int ticks) {
        return properties -> new ButtonBlock(type, ticks, properties);
    }

    private static Function<Block.Properties, Block> plate(BlockSetType type) {
        return properties -> new PressurePlateBlock(type, properties);
    }

    public static boolean isPairedWire(Object block) {
        return hubWire != null && (block == Blocks.REDSTONE_WIRE || block == hubWire);
    }

    public static boolean crossesWireIdentity(Block actual, Object expected) {
        return actual != expected && isPairedWire(actual) && isPairedWire(expected);
    }

    public static void copyNativeItemComponents(Map<ResourceKey<?>, DataComponentMap.Builder> pending) {
        ITEM_SOURCES.forEach((target, source) -> {
            var original = Objects.requireNonNull(pending.get(source), "Missing vanilla circuit item: " + source);
            var copy = Objects.requireNonNull(pending.get(target), "Missing Arcana circuit item: " + target);
            copy.addAll(original.build().filter(type -> type != DataComponents.ITEM_NAME && type != DataComponents.ITEM_MODEL));
        });
    }
}
