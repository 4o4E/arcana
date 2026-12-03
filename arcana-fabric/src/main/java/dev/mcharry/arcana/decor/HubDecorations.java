package dev.mcharry.arcana.decor;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.TreeSet;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

public final class HubDecorations {
    public static final EntityType<PlacedItem> PLACED_ITEM = display("placed_item_decoration", PlacedItem::new);
    public static final EntityType<PlacedBlock> PLACED_BLOCK = display("placed_block_decoration", PlacedBlock::new);
    private static final String MAP = "/arcana/hub-decoration-map.json";

    private HubDecorations() {}

    public static void init() {
        var carrier = ResourceKey.create(Registries.ITEM, id("hub_decoration_carrier"));
        Registry.register(BuiltInRegistries.ITEM, carrier, new Item(new Item.Properties().setId(carrier)
                .component(DataComponents.ITEM_MODEL, id("hub/item/hidden"))));

        // Use the converter's generated mapping as the single registry inventory. The
        // proxies have no Item or physical placement path and bake exactly one model state.
        for (Identifier proxy : proxyIds()) {
            var key = ResourceKey.create(Registries.BLOCK, proxy);
            Registry.register(BuiltInRegistries.BLOCK, key, new Block(Block.Properties.of().setId(key)
                    .noCollision().noOcclusion().overrideLootTable(Optional.empty())));
        }
    }

    private static TreeSet<Identifier> proxyIds() {
        var stream = HubDecorations.class.getResourceAsStream(MAP);
        if (stream == null) throw new IllegalStateException("Missing " + MAP);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            var ids = new TreeSet<Identifier>();
            var blocks = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("blocks");
            for (var entry : blocks.entrySet()) {
                var target = entry.getValue().getAsJsonObject();
                Identifier name = Identifier.parse(target.get("name").getAsString());
                if (!name.getNamespace().equals("arcana")) {
                    throw new IllegalStateException("Non-Arcana decoration target for " + entry.getKey());
                }
                if (!name.getPath().startsWith("hub_state/")) continue;
                if (!target.getAsJsonObject("properties").isEmpty()) {
                    throw new IllegalStateException("Unexpected proxy block properties for " + name);
                }
                ids.add(name);
            }
            return ids;
        } catch (IOException e) {
            throw new IllegalStateException("Could not load " + MAP, e);
        }
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", path);
    }

    private static <T extends Entity> EntityType<T> display(String path, EntityType.EntityFactory<T> factory) {
        var key = ResourceKey.create(Registries.ENTITY_TYPE, id(path));
        // Identical dimensions and tracking to the corresponding vanilla Display;
        // persistence, interpolation, synced data, and NBT remain inherited.
        return Registry.register(BuiltInRegistries.ENTITY_TYPE, key, EntityType.Builder.of(factory, MobCategory.MISC)
                .noLootTable().sized(0, 0).clientTrackingRange(10).updateInterval(1).build(key));
    }

    public static final class PlacedItem extends Display.ItemDisplay {
        private PlacedItem(EntityType<?> type, Level level) {
            super(type, level);
        }
    }

    public static final class PlacedBlock extends Display.BlockDisplay {
        private PlacedBlock(EntityType<?> type, Level level) {
            super(type, level);
        }
    }
}
