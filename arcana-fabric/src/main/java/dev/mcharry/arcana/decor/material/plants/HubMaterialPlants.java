package dev.mcharry.arcana.decor.material.plants;

import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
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
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DoubleHighBlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FlowerBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.TallFlowerBlock;
import net.minecraft.world.level.block.state.BlockState;

/** Native 26.3 plants for the audited material scope, not a world replacement policy. */
public final class HubMaterialPlants {
    private static final String MAP = "/arcana/hub-material-plants-map.json";
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final Map<Block, Block> VANILLA_TALL = new IdentityHashMap<>();
    private static final Map<ResourceKey<Item>, ResourceKey<Item>> ITEM_SOURCES = new LinkedHashMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();

    private HubMaterialPlants() {}

    /** Run after HubMaterialBlocks, which owns all the existing plant contents except orange tulip. */
    public static void init() {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub material plants registered twice");
        var declarations = declarations();
        var expected = Set.of(Blocks.ORANGE_TULIP, Blocks.LILAC, Blocks.PEONY, Blocks.ROSE_BUSH,
            Blocks.POTTED_ALLIUM, Blocks.POTTED_AZURE_BLUET, Blocks.POTTED_BLUE_ORCHID, Blocks.POTTED_DANDELION,
            Blocks.POTTED_DEAD_BUSH, Blocks.POTTED_FERN, Blocks.POTTED_ORANGE_TULIP, Blocks.POTTED_OXEYE_DAISY,
            Blocks.POTTED_PINK_TULIP, Blocks.POTTED_POPPY, Blocks.POTTED_RED_TULIP, Blocks.POTTED_WHITE_TULIP);
        if (!expected.equals(Set.copyOf(declarations.values()))) throw new IllegalStateException("Unexpected source in " + MAP);

        Map<Block, Block> contents = new IdentityHashMap<>();
        declarations.forEach((id, source) -> {
            if (BuiltInRegistries.BLOCK.containsKey(id) || BuiltInRegistries.ITEM.containsKey(id)) {
                throw new IllegalStateException("Duplicate Hub material plant " + id);
            }
            if (source instanceof FlowerPotBlock pot) {
                Block plant = pot.getPotted();
                if (source.getClass() != FlowerPotBlock.class || pot.asItem() != Items.AIR
                    || pot.defaultBlockState().hasBlockEntity() || pot.defaultBlockState().isRandomlyTicking()
                    || plant == Blocks.AIR) {
                    throw new IllegalStateException("Unsupported native potted source " + id);
                }
                if (plant != Blocks.ORANGE_TULIP) {
                    Identifier contentId = targetId(BuiltInRegistries.BLOCK.getKey(plant));
                    if (HubMaterialBlocks.sources().get(contentId) != plant) {
                        throw new IllegalStateException("Unregistered Hub material pot content " + contentId);
                    }
                    Block content = BuiltInRegistries.BLOCK.getOptional(contentId).orElseThrow();
                    if (!(content.asItem() instanceof BlockItem item) || item.getBlock() != content || content == plant) {
                        throw new IllegalStateException("Unsupported Hub material pot content " + contentId);
                    }
                    contents.put(plant, content);
                }
            } else if (source == Blocks.ORANGE_TULIP) {
                if (source.getClass() != FlowerBlock.class || source.asItem().getClass() != BlockItem.class) {
                    throw new IllegalStateException("Unsupported native orange tulip " + id);
                }
            } else if (source.getClass() != TallFlowerBlock.class || source.asItem().getClass() != DoubleHighBlockItem.class) {
                throw new IllegalStateException("Unsupported native tall flower " + id);
            }
        });

        declarations.forEach((id, source) -> {
            if (source instanceof FlowerPotBlock) return;
            var properties = properties(id, source);
            Block variant;
            if (source instanceof FlowerBlock flower) {
                variant = new FlowerBlock(flower.getSuspiciousEffects(), properties);
                contents.put(source, variant);
            } else {
                variant = new TallFlowerBlock(properties);
                VANILLA_TALL.put(variant, source);
            }
            register(id, source, variant);
            registerItem(id, source, variant);
        });
        declarations.forEach((id, source) -> {
            if (!(source instanceof FlowerPotBlock pot)) return;
            // Native FlowerPotBlock maps content to its filled pot in the constructor. An Arcana
            // content key is new, so vanilla plants keep their original filled pots. Both use the
            // vanilla empty pot; native unpot, pick-block, and interaction handling need no hook.
            Block content = Objects.requireNonNull(contents.get(pot.getPotted()), "Missing content for " + id);
            register(id, source, new FlowerPotBlock(content, properties(id, source)));
        });
    }

    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    private static Map<Identifier, Block> declarations() {
        try (var input = Objects.requireNonNull(HubMaterialPlants.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            if (!root.keySet().equals(Set.of("sources"))) throw new IllegalStateException("Invalid " + MAP);
            Map<Identifier, Block> result = new LinkedHashMap<>();
            root.getAsJsonObject("sources").entrySet().forEach(entry -> {
                var source = Identifier.parse(entry.getKey());
                var target = Identifier.parse(entry.getValue().getAsString());
                if (!source.getNamespace().equals("minecraft") || !target.equals(targetId(source))) {
                    throw new IllegalStateException("Invalid Hub material plant mapping " + entry);
                }
                result.put(target, BuiltInRegistries.BLOCK.getOptional(source).orElseThrow());
            });
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read " + MAP, error);
        }
    }

    private static Identifier targetId(Identifier source) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + source.getPath());
    }

    private static Block.Properties properties(Identifier id, Block source) {
        var key = ResourceKey.create(Registries.BLOCK, id);
        var loot = ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"));
        return Block.Properties.ofFullCopy(source).setId(key).overrideLootTable(source.getLootTable().map(ignored -> loot));
    }

    private static void register(Identifier id, Block source, Block variant) {
        Registry.register(BuiltInRegistries.BLOCK, id, variant);
        SOURCES.put(id, source);
        var fire = FlammableBlockRegistry.getDefaultInstance();
        var entry = fire.get(source);
        if (entry != null) fire.add(variant, entry);
    }

    private static void registerItem(Identifier id, Block source, Block variant) {
        Item original = source.asItem();
        var key = ResourceKey.create(Registries.ITEM, id);
        var props = new Item.Properties().setId(key).useBlockDescriptionPrefix()
            .requiredFeatures(original.requiredFeatures()).craftRemainder(original.getCraftingRemainder());
        var item = Registry.register(BuiltInRegistries.ITEM, key, original instanceof DoubleHighBlockItem
            ? new DoubleHighBlockItem(variant, props) : new BlockItem(variant, props));
        item.registerBlocks(Item.BY_BLOCK, item);
        ITEMS.add(item);
        ITEM_SOURCES.put(key, BuiltInRegistries.ITEM.getResourceKey(original).orElseThrow());
    }

    /** Only an Arcana tall flower and its exact native source can bridge a mixed pair. */
    public static boolean isMixedTallPair(BlockState neighbor, Object expected) {
        if (!(expected instanceof Block block)) return false;
        Block actual = neighbor.getBlock();
        Block source = VANILLA_TALL.get(actual);
        return (source != null && source == block) || VANILLA_TALL.get(block) == actual;
    }

    public static void copyNativeItemComponents(Map<ResourceKey<?>, DataComponentMap.Builder> pending) {
        ITEM_SOURCES.forEach((target, source) -> {
            var original = Objects.requireNonNull(pending.get(source), "Missing vanilla plant item: " + source);
            var copy = Objects.requireNonNull(pending.get(target), "Missing Arcana plant item: " + target);
            copy.addAll(original.build().filter(type -> type != DataComponents.ITEM_NAME && type != DataComponents.ITEM_MODEL));
        });
    }
}
