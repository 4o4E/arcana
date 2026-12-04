package dev.mcharry.arcana.decor.material.barrier;

import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.material.barrier.mixin.BarrierBlockInvoker;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.block.BarrierBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** The archive changed the barrier particle, not the engine's invisible, solid barrier. */
public final class HubMaterialBarrier {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("arcana", "hub_material/barrier");
    private static final String MAP = "/arcana/hub-material-barrier-map.json";
    private static BarrierBlock barrier;
    private static BlockItem item;

    private HubMaterialBarrier() {}

    public static void init() {
        if (barrier != null || BuiltInRegistries.BLOCK.containsKey(ID) || BuiltInRegistries.ITEM.containsKey(ID)) {
            throw new IllegalStateException("Duplicate Hub material barrier");
        }
        verifyDeclaration();
        var key = ResourceKey.create(Registries.BLOCK, ID);
        var original = Blocks.BARRIER;
        barrier = Registry.register(BuiltInRegistries.BLOCK, key,
            BarrierBlockInvoker.arcana$create(Block.Properties.ofFullCopy(original).setId(key)
                .overrideLootTable(original.getLootTable())));
        var itemKey = ResourceKey.create(Registries.ITEM, ID);
        item = Registry.register(BuiltInRegistries.ITEM, itemKey, new BlockItem(barrier,
            new Item.Properties().setId(itemKey).useBlockDescriptionPrefix().rarity(Rarity.EPIC)
                .requiredFeatures(Items.BARRIER.requiredFeatures())));
        item.registerBlocks(Item.BY_BLOCK, item);

        // Vanilla's barrier is an ordinary BlockItem, listed only when the native operator tab allows it.
        var operatorTab = ResourceKey.create(Registries.CREATIVE_MODE_TAB, Identifier.withDefaultNamespace("op_blocks"));
        CreativeModeTabEvents.modifyOutputEvent(operatorTab).register(output -> {
            if (output.shouldShowOpRestrictedItems()) output.insertAfter(Items.BARRIER, item);
        });
    }

    public static Map<Identifier, Block> sources() {
        return barrier == null ? Map.of() : Map.of(ID, Blocks.BARRIER);
    }

    /** For registrant verification; the item is already added to the permission-gated operator tab. */
    public static List<BlockItem> items() {
        return item == null ? List.of() : List.of(item);
    }

    public static boolean isVariant(BlockState state) {
        return state.getBlock() == barrier;
    }

    public static boolean isVariantItem(Object candidate) {
        return item != null && candidate == item;
    }

    private static void verifyDeclaration() {
        try (var in = Objects.requireNonNull(HubMaterialBarrier.class.getResourceAsStream(MAP), MAP);
             var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            var root = JsonParser.parseReader(reader).getAsJsonObject();
            var sources = root.getAsJsonObject("sources");
            if (!root.keySet().equals(Set.of("sources")) || sources == null
                || !sources.keySet().equals(Set.of("minecraft:barrier"))
                || !ID.toString().equals(sources.get("minecraft:barrier").getAsString())) {
                throw new IllegalStateException("Unexpected Hub barrier declaration in " + MAP);
            }
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read " + MAP, error);
        }
    }
}
