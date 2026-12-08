package dev.mcharry.arcana.decor.material.surface;

import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.material.surface.mixin.SnowyBlockInvoker;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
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
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FrostedIceBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;

/** Native 26.3 blocks for the separately proven, occupied historical material surfaces. */
public final class HubMaterialSurfaces {
    private static final String MAP = "/arcana/hub-material-surfaces-map.json";
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final Map<Block, Block> VARIANTS = new IdentityHashMap<>();
    private static final Map<Block, Block> VANILLA_BY_VARIANT = new IdentityHashMap<>();
    private static final Map<ResourceKey<Item>, ResourceKey<Item>> ITEM_SOURCES = new LinkedHashMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();

    private HubMaterialSurfaces() {}

    public static void init() {
        register();
        // FireBlock's vanilla bookshelf values, not an inferred generic wood classification.
        FlammableBlockRegistry.getDefaultInstance().add(VARIANTS.get(Blocks.BOOKSHELF), 30, 20);
    }

    static void register() {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub material surfaces registered twice");
        Map<Block, Function<Block.Properties, Block>> factories = Map.ofEntries(
            Map.entry(Blocks.BOOKSHELF, Block::new),
            Map.entry(Blocks.BROWN_MUSHROOM_BLOCK, HugeMushroomBlock::new),
            Map.entry(Blocks.CHISELED_QUARTZ_BLOCK, Block::new),
            Map.entry(Blocks.DEAD_BRAIN_CORAL_BLOCK, Block::new),
            Map.entry(Blocks.DEAD_BUBBLE_CORAL_BLOCK, Block::new),
            Map.entry(Blocks.DEAD_FIRE_CORAL_BLOCK, Block::new),
            Map.entry(Blocks.DEAD_HORN_CORAL_BLOCK, Block::new),
            Map.entry(Blocks.DEAD_TUBE_CORAL_BLOCK, Block::new),
            Map.entry(Blocks.END_STONE, Block::new),
            Map.entry(Blocks.FROSTED_ICE, FrostedIceBlock::new),
            Map.entry(Blocks.GRANITE, Block::new),
            Map.entry(Blocks.ICE, IceBlock::new),
            Map.entry(Blocks.MELON, Block::new),
            Map.entry(Blocks.PACKED_ICE, Block::new),
            Map.entry(Blocks.PODZOL, SnowyBlockInvoker::arcana$create),
            Map.entry(Blocks.POLISHED_GRANITE, Block::new),
            Map.entry(Blocks.RED_MUSHROOM_BLOCK, HugeMushroomBlock::new),
            Map.entry(Blocks.SEA_LANTERN, Block::new),
            Map.entry(Blocks.SMOOTH_QUARTZ, Block::new),
            Map.entry(Blocks.SNOW, SnowLayerBlock::new));
        Map<Identifier, Block> declared = declarations();
        if (!factories.keySet().equals(Set.copyOf(declared.values()))) {
            throw new IllegalStateException("Unexpected source in " + MAP);
        }
        declared.forEach((id, source) -> {
            if (BuiltInRegistries.BLOCK.containsKey(id) || BuiltInRegistries.ITEM.containsKey(id)) {
                throw new IllegalStateException("Duplicate Hub material surface " + id);
            }
        });
        declared.forEach((id, source) -> registerOne(id, source, factories.get(source)));
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    /** Maps the registered Arcana IDs to their exact vanilla source singleton. */
    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    private static Map<Identifier, Block> declarations() {
        try (var input = Objects.requireNonNull(HubMaterialSurfaces.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            if (!root.keySet().equals(Set.of("sources"))) throw new IllegalStateException("Invalid " + MAP);
            Map<Identifier, Block> result = new LinkedHashMap<>();
            root.getAsJsonObject("sources").entrySet().forEach(entry -> {
                var source = Identifier.parse(entry.getKey());
                var target = Identifier.parse(entry.getValue().getAsString());
                if (!source.getNamespace().equals("minecraft")
                    || !target.equals(Identifier.fromNamespaceAndPath("arcana", "hub_material/" + source.getPath()))) {
                    throw new IllegalStateException("Invalid Hub material surface: " + entry);
                }
                result.put(target, BuiltInRegistries.BLOCK.getOptional(source).orElseThrow());
            });
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read " + MAP, error);
        }
    }

    private static void registerOne(Identifier id, Block source, Function<Block.Properties, Block> factory) {
        var blockKey = ResourceKey.create(Registries.BLOCK, id);
        var lootKey = ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"));
        Block variant = factory.apply(Block.Properties.ofFullCopy(source).setId(blockKey)
            .overrideLootTable(source.getLootTable().map(ignored -> lootKey)));
        if (variant.getClass() != source.getClass()) throw new IllegalStateException("Non-native factory for " + id);
        Registry.register(BuiltInRegistries.BLOCK, blockKey, variant);
        SOURCES.put(id, source);
        VARIANTS.put(source, variant);
        VANILLA_BY_VARIANT.put(variant, source);
        if (source == Blocks.FROSTED_ICE) return; // Vanilla frost is transient and has no BlockItem.

        Item original = source.asItem();
        if (original == Items.AIR || original.getClass() != BlockItem.class) {
            throw new IllegalStateException("Unsupported native item for " + id);
        }
        var itemKey = ResourceKey.create(Registries.ITEM, id);
        var props = new Item.Properties().setId(itemKey).useBlockDescriptionPrefix()
            .requiredFeatures(original.requiredFeatures()).craftRemainder(original.getCraftingRemainder());
        var item = Registry.register(BuiltInRegistries.ITEM, itemKey, new BlockItem(variant, props));
        item.registerBlocks(Item.BY_BLOCK, item);
        ITEMS.add(item);
        ITEM_SOURCES.put(itemKey, BuiltInRegistries.ITEM.getResourceKey(original).orElseThrow());
    }

    /** Match equivalent native sources only at the targeted engine call sites. */
    public static boolean sameFamily(BlockState state, Object expected) {
        if (!(expected instanceof Block block)) return false;
        return vanilla(state.getBlock()) == vanilla(block);
    }

    public static boolean isSurfaceOf(BlockState state, Block source) {
        return VANILLA_BY_VARIANT.get(state.getBlock()) == source;
    }

    private static Block vanilla(Block block) {
        return VANILLA_BY_VARIANT.getOrDefault(block, block);
    }

    public static void copyNativeItemComponents(Map<ResourceKey<?>, DataComponentMap.Builder> pending) {
        ITEM_SOURCES.forEach((target, source) -> {
            var original = Objects.requireNonNull(pending.get(source), "Missing vanilla surface item: " + source);
            var copy = Objects.requireNonNull(pending.get(target), "Missing Arcana surface item: " + target);
            copy.addAll(original.build().filter(type -> type != DataComponents.ITEM_NAME && type != DataComponents.ITEM_MODEL));
        });
    }
}
