package dev.mcharry.arcana.decor.material.utility;

import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.material.utility.mixin.HubFireAccess;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders;

/** Native utilities for occupied Hub sources. The legacy audit is visual evidence, not migration authority. */
public final class HubMaterialUtilities {
    private static final String MAP = "/arcana/hub-material-utility-map.json";
    private static final String PREFIX = "hub_material/";
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();
    private static Block chippedAnvil;
    private static Block anvil;
    private static Block damagedAnvil;
    private static Block fire;
    private static Block ladder;

    private HubMaterialUtilities() {}

    public static void init() {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub material utilities registered twice");
        var declared = declarations();
        if (!Set.copyOf(declared.values()).equals(Set.of(Blocks.ANVIL, Blocks.CHIPPED_ANVIL, Blocks.DAMAGED_ANVIL,
                Blocks.FIRE, Blocks.LADDER, Blocks.RAIL))) {
            throw new IllegalStateException("Unexpected source set in " + MAP);
        }
        for (var id : declared.keySet()) {
            if (BuiltInRegistries.BLOCK.containsKey(id) || BuiltInRegistries.ITEM.containsKey(id)) {
                throw new IllegalStateException("Duplicate Hub material utility " + id);
            }
        }
        declared.forEach((id, source) -> {
            var variant = registerBlock(id, source);
            if (source != Blocks.FIRE) registerItem(id, source, variant);
            if (source == Blocks.ANVIL) anvil = variant;
            if (source == Blocks.CHIPPED_ANVIL) chippedAnvil = variant;
            if (source == Blocks.DAMAGED_ANVIL) damagedAnvil = variant;
            if (source == Blocks.FIRE) fire = variant;
            if (source == Blocks.LADDER) ladder = variant;
            SOURCES.put(id, source);
        });
    }

    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    public static BlockState wearAnvil(BlockState state) {
        if (state.getBlock() == anvil) return chippedAnvil.withPropertiesOf(state);
        if (state.getBlock() == chippedAnvil) return damagedAnvil.withPropertiesOf(state);
        return null;
    }

    public static BlockState retainFire(Block source, BlockState state) {
        return source == fire && state.is(Blocks.FIRE) ? fire.withPropertiesOf(state) : state;
    }

    public static boolean isLadder(BlockState state) {
        return state.getBlock() == ladder;
    }

    public static boolean isMixedLadderPair(BlockState state, Object expected) {
        return (expected == Blocks.LADDER && isLadder(state))
            || (ladder != null && expected == ladder && state.is(Blocks.LADDER));
    }

    private static Map<Identifier, Block> declarations() {
        try (var in = Objects.requireNonNull(HubMaterialUtilities.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            if (!root.keySet().equals(Set.of("sources"))) throw new IllegalStateException("Invalid " + MAP);
            Map<Identifier, Block> result = new LinkedHashMap<>();
            root.getAsJsonObject("sources").entrySet().forEach(entry -> {
                var source = Identifier.parse(entry.getKey());
                var target = Identifier.parse(entry.getValue().getAsString());
                if (!source.getNamespace().equals("minecraft") || !source.toString().equals(entry.getKey())
                        || !target.equals(Identifier.fromNamespaceAndPath("arcana", PREFIX + source.getPath()))) {
                    throw new IllegalStateException("Invalid Hub material utility: " + entry);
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
        var properties = Block.Properties.ofFullCopy(source).setId(key);
        if (source != Blocks.FIRE) {
            properties.overrideLootTable(Optional.of(ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"))));
        }
        Block variant;
        if (source instanceof AnvilBlock) variant = new AnvilBlock(properties);
        else if (source == Blocks.FIRE) {
            variant = new FireBlock(properties);
            var vanilla = (HubFireAccess) source;
            var restored = (HubFireAccess) variant;
            restored.arcana$setIgniteOdds(vanilla.arcana$getIgniteOdds());
            restored.arcana$setBurnOdds(vanilla.arcana$getBurnOdds());
        } else if (source == Blocks.LADDER) variant = new LadderBlock(properties);
        // RailState, carts and dispensers already recognize native BaseRailBlock + the centralized rails tag.
        else if (source == Blocks.RAIL) variant = new RailBlock(properties);
        else throw new IllegalStateException("No native utility factory for " + id);
        if (variant.getClass() != source.getClass()) throw new IllegalStateException("Non-native utility factory for " + id);
        return Registry.register(BuiltInRegistries.BLOCK, key, variant);
    }

    private static void registerItem(Identifier id, Block source, Block variant) {
        var key = ResourceKey.create(Registries.ITEM, id);
        var original = source.asItem();
        var props = new Item.Properties().setId(key).useBlockDescriptionPrefix()
            .requiredFeatures(original.requiredFeatures()).craftRemainder(original.getCraftingRemainder());
        if (source == Blocks.LADDER) props.cookingFuel(ContextIntProviders.COOKING_TIME_WOOD_BLOCKS);
        var item = new BlockItem(variant, props);
        if (item.getClass() != original.getClass()) throw new IllegalStateException("Non-native utility item for " + id);
        Registry.register(BuiltInRegistries.ITEM, key, item);
        item.registerBlocks(Item.BY_BLOCK, item);
        ITEMS.add(item);
    }
}
