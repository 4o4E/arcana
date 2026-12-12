package dev.mcharry.arcana.item;

import dev.mcharry.arcana.book.SpellBook;
import dev.mcharry.arcana.entity.TrainingDummy;
import dev.mcharry.arcana.entity.Dementor;
import dev.mcharry.arcana.travel.FlooAtlas;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.minecraft.core.Registry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

public final class ArcanaItems {
    public static final ResourceKey<CreativeModeTab> TAB = ResourceKey.create(Registries.CREATIVE_MODE_TAB, id("items"));
    private static final List<Item> ITEMS = new ArrayList<>();
    private static Item defaultWand;

    private ArcanaItems() {}

    public static void init() {
        if (defaultWand != null) return;
        var wandProperties = new Item.Properties().stacksTo(1);
        ItemCatalog.addLore(wandProperties, "wand", ".origin", ".wood", ".length", ".core");
        defaultWand = register("wand", WandItem::new, wandProperties);
        ItemCatalog.register();
        var atlasProperties = new Item.Properties().stacksTo(1);
        ItemCatalog.addLore(atlasProperties, "floo_atlas", ".description");
        register("floo_atlas", FlooAtlas::new, atlasProperties);
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, TAB, FabricCreativeModeTab.builder()
                .title(Component.translatable("itemGroup.arcana.items"))
                .icon(ArcanaItems::wand)
                .displayItems((parameters, output) -> {
                    ITEMS.forEach(output::accept);
                    output.accept(SpellBook.item());
                    output.accept(TrainingDummy.SPAWN_EGG);
                    output.accept(Dementor.SPAWN_EGG);
                })
                .build());
        ArcanaDecorations.init();
    }

    public static boolean isWand(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getItem() instanceof WandItem;
    }

    public static ItemStack wand() {
        return new ItemStack(defaultWand);
    }

    public static UUID wandOwner(ItemStack stack) {
        return isWand(stack) ? stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY)
                .copyTag().read("arcana_wand_owner", UUIDUtil.CODEC).orElse(null) : null;
    }

    public static void setWandOwner(ItemStack stack, UUID owner) {
        if (!isWand(stack)) return;
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            if (owner == null) tag.remove("arcana_wand_owner");
            else tag.store("arcana_wand_owner", UUIDUtil.CODEC, owner);
        });
    }

    public static boolean isBroom(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getItem() instanceof ItemCatalog.BroomItem;
    }

    public static double broomSpeed(ItemStack stack) {
        return isBroom(stack) ? ((ItemCatalog.BroomItem) stack.getItem()).speed : 0;
    }

    static Item register(String path, Function<Item.Properties, Item> factory, Item.Properties properties) {
        Item item = registerItem(path, factory, properties);
        ITEMS.add(item);
        return item;
    }

    static Item registerItem(String path, Function<Item.Properties, Item> factory, Item.Properties properties) {
        var key = ResourceKey.create(Registries.ITEM, id(path));
        return Registry.register(BuiltInRegistries.ITEM, key, factory.apply(properties.setId(key)));
    }

    static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", path);
    }

    static final class WandItem extends Item {
        WandItem(Item.Properties properties) {
            super(properties);
        }
    }
}
