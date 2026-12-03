package dev.mcharry.arcana.decor.physical;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

public final class HubPhysicalDecorations {
    private static final String MAP = "/arcana/hub-physical-map.json";
    private static final Map<Identifier, BlockState> SOURCES = new TreeMap<>();
    private static final List<BlockItem> ITEMS = new ArrayList<>();

    private HubPhysicalDecorations() {}

    public static void init() {
        var stream = HubPhysicalDecorations.class.getResourceAsStream(MAP);
        if (stream == null) throw new IllegalStateException("Missing " + MAP);
        var definitions = new TreeMap<Identifier, BlockState>();
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            var blocks = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("blocks");
            for (var entry : blocks.entrySet()) {
                var target = entry.getValue().getAsJsonObject();
                var id = Identifier.parse(target.get("name").getAsString());
                if (!id.getNamespace().equals("arcana") || !id.getPath().startsWith("hub_block/")
                        || !target.getAsJsonObject("properties").isEmpty()) {
                    throw new IllegalStateException("Invalid physical Hub target for " + entry.getKey());
                }
                var state = sourceState(target.has("source") ? target.get("source").getAsString() : entry.getKey());
                var previous = definitions.putIfAbsent(id, state);
                if (previous != null && previous != state) {
                    throw new IllegalStateException("Conflicting source states for " + id);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not load " + MAP, e);
        }
        definitions.forEach(HubPhysicalDecorations::register);
    }

    public static List<BlockItem> items() {
        return Collections.unmodifiableList(ITEMS);
    }

    public static Map<Identifier, BlockState> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    private static void register(Identifier id, BlockState source) {
        // Recheck the authoritative registry. A pack definition cannot opt a live
        // block entity, fluid or redstone circuit into the fixed-state registry.
        if (source.isAir() || source.hasBlockEntity() || !source.getFluidState().isEmpty()
                || source.isSignalSource() || source.hasAnalogOutputSignal()) {
            throw new IllegalStateException("Unsafe source for physical Hub block " + id + ": " + source);
        }
        var key = ResourceKey.create(Registries.BLOCK, id);
        var original = source.getBlock();
        var loot = ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"));
        var properties = Block.Properties.ofFullCopy(original).setId(key).overrideLootTable(Optional.of(loot))
                .postProcess((state, level, pos) -> source.getPostProcessPos(level, pos))
                .mapColor(source.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))
                .lightLevel(state -> source.getLightEmission())
                .emissiveRendering(state -> source.emissiveRendering())
                .isRedstoneConductor((state, level, pos) -> source.isRedstoneConductor(level, pos))
                .isValidSpawn((state, level, pos, type) -> source.isValidSpawn(level, pos, type))
                .isSuffocating((state, level, pos) -> source.isSuffocating(level, pos))
                .isViewBlocking((state, level, pos, box) -> source.isViewBlocking(level, pos, box))
                .overrideDescription(original.getDescriptionId());
        var block = Registry.register(BuiltInRegistries.BLOCK, key, HubFixedBlock.create(properties, source));
        var itemKey = ResourceKey.create(Registries.ITEM, id);
        ITEMS.add(Registry.register(BuiltInRegistries.ITEM, itemKey, new HubBlockItem(block, source,
                new Item.Properties().setId(itemKey).useBlockDescriptionPrefix())));
        SOURCES.put(id, source);
    }

    private static final class HubBlockItem extends BlockItem {
        private final BlockState source;
        private final String attributes;

        HubBlockItem(Block block, BlockState source, Properties properties) {
            super(block, properties);
            this.source = source;
            this.attributes = source.getValues().map(value -> value.property().getName() + "=" + value.valueName())
                    .sorted().collect(java.util.stream.Collectors.joining(", "));
        }

        @Override
        public Component getName(ItemStack stack) {
            var name = source.getBlock().getName();
            return attributes.isEmpty() ? Component.translatableWithFallback("item.arcana.hub_block", "Hub: %s", name)
                    : Component.translatableWithFallback("item.arcana.hub_block.state", "Hub: %s (%s)", name, attributes);
        }
    }

    private static BlockState sourceState(String canonical) {
        int bracket = canonical.indexOf('[');
        var id = Identifier.parse(bracket < 0 ? canonical : canonical.substring(0, bracket));
        if (!id.getNamespace().equals("minecraft")) throw new IllegalStateException("Non-vanilla source " + canonical);
        var block = BuiltInRegistries.BLOCK.getOptional(id).orElseThrow(
                () -> new IllegalStateException("Unknown vanilla source " + canonical));
        var state = block.defaultBlockState();
        var values = new TreeMap<String, String>();
        if (bracket >= 0) {
            if (!canonical.endsWith("]")) throw new IllegalStateException("Invalid blockstate " + canonical);
            for (String term : canonical.substring(bracket + 1, canonical.length() - 1).split(",")) {
                int eq = term.indexOf('=');
                if (eq < 1 || values.putIfAbsent(term.substring(0, eq), term.substring(eq + 1)) != null) {
                    throw new IllegalStateException("Invalid blockstate " + canonical);
                }
            }
        }
        if (values.size() != state.getProperties().size()) {
            throw new IllegalStateException("Incomplete source properties in " + canonical);
        }
        for (var property : state.getProperties()) {
            String value = values.get(property.getName());
            if (value == null) throw new IllegalStateException("Missing " + property.getName() + " in " + canonical);
            state = withValue(state, property, value);
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState withValue(BlockState state, Property<T> property, String value) {
        return state.setValue(property, property.getValue(value).orElseThrow(
                () -> new IllegalStateException("Invalid value " + value + " for " + property + " on " + state)));
    }
}
