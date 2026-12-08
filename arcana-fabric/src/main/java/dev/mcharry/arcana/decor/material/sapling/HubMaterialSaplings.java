package dev.mcharry.arcana.decor.material.sapling;

import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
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
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.TreeFeatures;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.random.Weighted;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.grower.TreeGrower;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.Feature;

/** Native 26.3 saplings and pots, with private player-growth features only. */
public final class HubMaterialSaplings {
    private static final String MAP = "/arcana/hub-material-saplings-map.json";
    static final ResourceKey<Feature> BIRCH = feature("birch");
    static final ResourceKey<Feature> BIRCH_BEES = feature("birch_bees_005");
    static final ResourceKey<Feature> SPRUCE = feature("spruce");
    static final ResourceKey<Feature> MEGA_SPRUCE = feature("mega_spruce");
    static final ResourceKey<Feature> MEGA_PINE = feature("mega_pine");
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final Map<ResourceKey<Item>, ResourceKey<Item>> ITEM_SOURCES = new LinkedHashMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();
    private static SaplingBlock arcanaSpruce;

    private HubMaterialSaplings() {}

    /** Run after HubMaterialBlocks, which owns acacia sapling and both species' wood and leaves. */
    public static void init() {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub material saplings registered twice");
        var declarations = declarations();
        var expected = Set.of(Blocks.BIRCH_SAPLING, Blocks.SPRUCE_SAPLING, Blocks.POTTED_ACACIA_SAPLING,
            Blocks.POTTED_BIRCH_SAPLING, Blocks.POTTED_SPRUCE_SAPLING);
        if (!expected.equals(Set.copyOf(declarations.values()))) throw new IllegalStateException("Unexpected source in " + MAP);

        var acacia = ownedMaterial(Blocks.ACACIA_SAPLING);
        for (var wood : List.of(Blocks.BIRCH_LOG, Blocks.BIRCH_LEAVES, Blocks.SPRUCE_LOG, Blocks.SPRUCE_LEAVES)) {
            ownedMaterial(wood);
        }
        ensureUnclaimedPotContent(acacia);
        declarations.forEach((id, source) -> {
            if (BuiltInRegistries.BLOCK.containsKey(id) || BuiltInRegistries.ITEM.containsKey(id)) {
                throw new IllegalStateException("Duplicate Hub material sapling " + id);
            }
            if (source instanceof FlowerPotBlock pot) {
                if (pot.getClass() != FlowerPotBlock.class || pot.asItem() != Items.AIR
                    || pot.defaultBlockState().hasBlockEntity() || pot.defaultBlockState().isRandomlyTicking()) {
                    throw new IllegalStateException("Unsupported native sapling pot " + id);
                }
            } else if (source.getClass() != SaplingBlock.class || source.asItem().getClass() != BlockItem.class) {
                throw new IllegalStateException("Unsupported native sapling " + id);
            }
        });

        Map<Block, Block> contents = new LinkedHashMap<>();
        contents.put(Blocks.ACACIA_SAPLING, acacia);
        declarations.forEach((id, source) -> {
            if (source instanceof FlowerPotBlock) return;
            SaplingBlock sapling = new SaplingBlock(grower(id, source), properties(id, source));
            register(id, source, sapling);
            registerItem(id, source, sapling);
            contents.put(source, sapling);
            if (source == Blocks.SPRUCE_SAPLING) arcanaSpruce = sapling;
        });
        declarations.forEach((id, source) -> {
            if (!(source instanceof FlowerPotBlock pot)) return;
            // The native constructor maps the exact content Block to this pot. Don't register a
            // second pot for an existing key (especially the vanilla content keys).
            Block content = Objects.requireNonNull(contents.get(pot.getPotted()), "Unsupported content for " + id);
            ensureUnclaimedPotContent(content);
            register(id, source, new FlowerPotBlock(content, properties(id, source)));
        });
    }

    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    private static TreeGrower grower(Identifier id, Block source) {
        if (source == Blocks.BIRCH_SAPLING) {
            return new TreeGrower(id.toString(), WeightedList.of(BIRCH), WeightedList.of(), WeightedList.of(BIRCH_BEES), BIRCH);
        }
        if (source == Blocks.SPRUCE_SAPLING) {
            return new TreeGrower(id.toString(), WeightedList.of(SPRUCE),
                WeightedList.of(new Weighted<>(MEGA_SPRUCE, 1), new Weighted<>(MEGA_PINE, 1)), WeightedList.of(), SPRUCE);
        }
        throw new IllegalArgumentException("Unsupported sapling grower " + id);
    }

    private static Block ownedMaterial(Block source) {
        Identifier id = targetId(BuiltInRegistries.BLOCK.getKey(source));
        if (HubMaterialBlocks.sources().get(id) != source) {
            throw new IllegalStateException("Missing pre-existing Hub material owner for " + id);
        }
        Block block = BuiltInRegistries.BLOCK.getOptional(id).orElseThrow();
        if (block == source || block.getClass() != source.getClass() || !(block.asItem() instanceof BlockItem item)
            || item.getBlock() != block) {
            throw new IllegalStateException("Invalid pre-existing Hub material block " + id);
        }
        return block;
    }

    private static void ensureUnclaimedPotContent(Block content) {
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block instanceof FlowerPotBlock pot && pot.getPotted() == content) {
                throw new IllegalStateException("Flower pot content already owned: " + BuiltInRegistries.BLOCK.getKey(content));
            }
        }
    }

    private static Map<Identifier, Block> declarations() {
        try (var input = Objects.requireNonNull(HubMaterialSaplings.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            if (!root.keySet().equals(Set.of("sources"))) throw new IllegalStateException("Invalid " + MAP);
            Map<Identifier, Block> result = new LinkedHashMap<>();
            root.getAsJsonObject("sources").entrySet().forEach(entry -> {
                var source = Identifier.parse(entry.getKey());
                var target = Identifier.parse(entry.getValue().getAsString());
                if (!source.getNamespace().equals("minecraft") || !target.equals(targetId(source))) {
                    throw new IllegalStateException("Invalid Hub material sapling mapping " + entry);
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

    private static ResourceKey<Feature> feature(String name) {
        return ResourceKey.create(Registries.FEATURE, targetId(Identifier.withDefaultNamespace(name)));
    }

    private static Block.Properties properties(Identifier id, Block source) {
        var key = ResourceKey.create(Registries.BLOCK, id);
        var loot = ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"));
        return Block.Properties.ofFullCopy(source).setId(key).overrideLootTable(source.getLootTable().map(ignored -> loot));
    }

    private static void register(Identifier id, Block source, Block block) {
        Registry.register(BuiltInRegistries.BLOCK, id, block);
        SOURCES.put(id, source);
        var fire = FlammableBlockRegistry.getDefaultInstance();
        var entry = fire.get(source);
        if (entry != null) fire.add(block, entry);
    }

    private static void registerItem(Identifier id, Block source, Block variant) {
        Item original = source.asItem();
        var key = ResourceKey.create(Registries.ITEM, id);
        var props = new Item.Properties().setId(key).useBlockDescriptionPrefix()
            .requiredFeatures(original.requiredFeatures()).craftRemainder(original.getCraftingRemainder());
        var item = Registry.register(BuiltInRegistries.ITEM, key, new BlockItem(variant, props));
        item.registerBlocks(Item.BY_BLOCK, item);
        ITEMS.add(item);
        ITEM_SOURCES.put(key, BuiltInRegistries.ITEM.getResourceKey(original).orElseThrow());
    }

    public static boolean isArcanaSpruce(BlockState state) {
        return arcanaSpruce != null && state.getBlock() == arcanaSpruce;
    }

    /** Only called at the individual block comparison inside TreeGrower's 2x2 check. */
    public static boolean isMixedSpruceSapling(BlockState neighbor, Object expected) {
        return arcanaSpruce != null && (expected == Blocks.SPRUCE_SAPLING && isArcanaSpruce(neighbor)
            || expected == arcanaSpruce && neighbor.getBlock() == Blocks.SPRUCE_SAPLING);
    }

    /** Convert an already selected stock mega feature without drawing from RNG again. */
    public static ResourceKey<Feature> privateMegaFeature(ResourceKey<Feature> vanilla) {
        if (vanilla == TreeFeatures.MEGA_SPRUCE) return MEGA_SPRUCE;
        if (vanilla == TreeFeatures.MEGA_PINE) return MEGA_PINE;
        return null;
    }

    public static void copyNativeItemComponents(Map<ResourceKey<?>, DataComponentMap.Builder> pending) {
        ITEM_SOURCES.forEach((target, source) -> {
            var original = Objects.requireNonNull(pending.get(source), "Missing vanilla sapling item: " + source);
            var copy = Objects.requireNonNull(pending.get(target), "Missing Arcana sapling item: " + target);
            copy.addAll(original.build().filter(type -> type != DataComponents.ITEM_NAME && type != DataComponents.ITEM_MODEL));
        });
    }
}
