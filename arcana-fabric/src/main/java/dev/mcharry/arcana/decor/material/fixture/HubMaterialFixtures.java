package dev.mcharry.arcana.decor.material.fixture;

import com.google.gson.JsonParser;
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
import java.util.Optional;
import java.util.Set;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.WebBlock;
import net.minecraft.world.level.block.WoolCarpetBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders;

/** Native fixtures for occupied Hub material sources with static change proof and no existing owner. */
public final class HubMaterialFixtures {
    private static final String MAP = "/arcana/hub-material-fixtures-map.json";
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();
    private static Block cobweb;

    private HubMaterialFixtures() {}

    public static void init() {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub material fixtures registered twice");
        var declared = declarations();
        var expected = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
        Collections.addAll(expected, Blocks.TORCH, Blocks.WALL_TORCH, Blocks.LANTERN, Blocks.COBWEB);
        expected.addAll(Blocks.CARPET.asList());
        expected.remove(Blocks.CARPET.pick(DyeColor.YELLOW)); // Changed overlay, but no occupied state.
        if (!expected.equals(Set.copyOf(declared.values()))) throw new IllegalStateException("Unexpected source in " + MAP);
        for (var id : declared.keySet()) {
            if (BuiltInRegistries.BLOCK.containsKey(id) || BuiltInRegistries.ITEM.containsKey(id)) {
                throw new IllegalStateException("Duplicate Hub material fixture " + id);
            }
        }

        Map<Block, Block> variants = new IdentityHashMap<>();
        declared.forEach((id, source) -> {
            variants.put(source, registerBlock(id, source));
            SOURCES.put(id, source);
        });
        cobweb = variants.get(Blocks.COBWEB);
        var fire = FlammableBlockRegistry.getDefaultInstance();
        declared.forEach((id, source) -> {
            if (source == Blocks.WALL_TORCH) return;
            var variant = variants.get(source);
            registerItem(id, source, variant, variants.get(Blocks.WALL_TORCH));
            if (source instanceof WoolCarpetBlock) fire.add(variant, 60, 20); // Vanilla FireBlock carpet values.
        });
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    /** Registered Arcana IDs keyed to their exact vanilla source singleton. */
    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    public static boolean isFixtureCobweb(BlockState state) {
        return state.getBlock() == cobweb;
    }

    private static Map<Identifier, Block> declarations() {
        try (var in = Objects.requireNonNull(HubMaterialFixtures.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            if (!root.keySet().equals(Set.of("sources"))) throw new IllegalStateException("Invalid " + MAP);
            Map<Identifier, Block> result = new LinkedHashMap<>();
            root.getAsJsonObject("sources").entrySet().forEach(entry -> {
                var source = Identifier.parse(entry.getKey());
                var target = Identifier.parse(entry.getValue().getAsString());
                if (!source.getNamespace().equals("minecraft") || !target.equals(id(source.getPath()))) {
                    throw new IllegalStateException("Invalid Hub material fixture: " + entry);
                }
                result.put(target, BuiltInRegistries.BLOCK.getOptional(source).orElseThrow());
            });
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read " + MAP, error);
        }
    }

    private static Block registerBlock(Identifier id, Block source) {
        var key = ResourceKey.create(Registries.BLOCK, id);
        var drop = (source == Blocks.WALL_TORCH ? id("torch") : id).withPrefix("blocks/");
        var properties = Block.Properties.ofFullCopy(source).setId(key)
            .overrideLootTable(Optional.of(ResourceKey.create(Registries.LOOT_TABLE, drop)));
        Block variant;
        if (source == Blocks.TORCH) variant = new TorchBlock(ParticleTypes.FLAME, properties);
        else if (source == Blocks.WALL_TORCH) {
            variant = new WallTorchBlock(ParticleTypes.FLAME, properties.overrideDescription("block.arcana.hub_material.torch"));
        } else if (source == Blocks.LANTERN) variant = new LanternBlock(properties);
        else if (source == Blocks.COBWEB) variant = new WebBlock(properties);
        else if (source instanceof WoolCarpetBlock carpet) variant = new WoolCarpetBlock(carpet.getColor(), properties);
        else throw new IllegalStateException("No native fixture factory for " + id);
        if (variant.getClass() != source.getClass()) throw new IllegalStateException("Non-native fixture factory for " + id);
        return Registry.register(BuiltInRegistries.BLOCK, key, variant);
    }

    private static void registerItem(Identifier id, Block source, Block variant, Block wallTorch) {
        var key = ResourceKey.create(Registries.ITEM, id);
        var original = source.asItem();
        var props = new Item.Properties().setId(key).useBlockDescriptionPrefix()
            .requiredFeatures(original.requiredFeatures()).craftRemainder(original.getCraftingRemainder());
        if (source instanceof WoolCarpetBlock carpet) {
            props.component(DataComponents.EQUIPPABLE, Equippable.llamaSwag(carpet.getColor()))
                .cookingFuel(ContextIntProviders.COOKING_TIME_WOOL_CARPETS);
        }
        BlockItem item = source == Blocks.TORCH
            ? new StandingAndWallBlockItem(variant, wallTorch, Direction.DOWN, props)
            : new BlockItem(variant, props);
        if (item.getClass() != original.getClass()) throw new IllegalStateException("Non-native fixture item for " + id);
        Registry.register(BuiltInRegistries.ITEM, key, item);
        item.registerBlocks(Item.BY_BLOCK, item);
        ITEMS.add(item);
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path);
    }
}
