package dev.mcharry.arcana.decor.material.plants;

import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.material.plants.mixin.HubPotAccess;
import dev.mcharry.arcana.decor.material.sapling.HubMaterialSaplings;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FlowerPotBlock;

public final class HubMaterialPots {
    private static final String MAP = "/arcana/hub-material-pots-map.json";
    private static final Map<Identifier, Block> SOURCES = new LinkedHashMap<>();
    private static final Map<Block, Block> FILLED_BY_CONTENT = new IdentityHashMap<>();
    private static final Set<Block> THEMED_FILLED = Collections.newSetFromMap(new IdentityHashMap<>());
    private static FlowerPotBlock empty;
    private static BlockItem item;

    private HubMaterialPots() {}

    public static void init() {
        if (!SOURCES.isEmpty()) throw new IllegalStateException("Hub pots registered twice");
        var vanillaPots = HubPotAccess.arcana$getPottedByContent();
        try (var input = Objects.requireNonNull(HubMaterialPots.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            for (var entry : JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("sources").entrySet()) {
                var sourceId = Identifier.parse(entry.getKey());
                var id = Identifier.parse(entry.getValue().getAsString());
                var source = BuiltInRegistries.BLOCK.getOptional(sourceId).orElseThrow();
                if (!(source instanceof FlowerPotBlock pot) || vanillaPots.get(pot.getPotted()) != pot
                        || !sourceId.getNamespace().equals("minecraft")
                        || !id.equals(Identifier.fromNamespaceAndPath("arcana", "hub_material/" + sourceId.getPath()))) {
                    throw new IllegalStateException("Unexpected vanilla flower pot: " + sourceId);
                }
                var key = ResourceKey.create(Registries.BLOCK, id);
                var loot = ResourceKey.create(Registries.LOOT_TABLE, id.withPrefix("blocks/"));
                var properties = Block.Properties.ofFullCopy(pot).setId(key).overrideLootTable(pot.getLootTable().map(ignored -> loot));
                var content = pot.getPotted();
                FlowerPotBlock themed;
                try {
                    themed = new FlowerPotBlock(content, properties);
                } finally {
                    // The native constructor writes the global content lookup. Keep its vanilla entry.
                    vanillaPots.put(content, pot);
                }
                Registry.register(BuiltInRegistries.BLOCK, key, themed);
                SOURCES.put(id, pot);
                if (pot == Blocks.FLOWER_POT) {
                    empty = themed;
                    var itemKey = ResourceKey.create(Registries.ITEM, id);
                    item = Registry.register(BuiltInRegistries.ITEM, itemKey,
                        new BlockItem(empty, new Item.Properties().setId(itemKey).useBlockDescriptionPrefix()));
                    item.registerBlocks(Item.BY_BLOCK, item);
                }
            }
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read " + MAP, error);
        }
        Objects.requireNonNull(empty, "Missing themed empty flower pot");
        addFilledPots(SOURCES);
        addFilledPots(HubMaterialPlants.sources());
        addFilledPots(HubMaterialSaplings.sources());
    }

    private static void addFilledPots(Map<Identifier, Block> sources) {
        sources.forEach((id, source) -> {
            if (!(source instanceof FlowerPotBlock pot) || pot == Blocks.FLOWER_POT) return;
            var themed = (FlowerPotBlock) BuiltInRegistries.BLOCK.getOptional(id).orElseThrow();
            THEMED_FILLED.add(themed);
            FILLED_BY_CONTENT.put(themed.getPotted(), themed);
        });
    }

    public static Map<Identifier, Block> sources() {
        return Collections.unmodifiableMap(SOURCES);
    }

    public static BlockItem item() {
        return item;
    }

    public static Block filledPot(Block shell, Block content, Block nativeResult) {
        return shell == empty ? FILLED_BY_CONTENT.getOrDefault(content, nativeResult) : nativeResult;
    }

    public static Block emptyPot(Block filled, Block nativeResult) {
        return THEMED_FILLED.contains(filled) ? empty : nativeResult;
    }
}
