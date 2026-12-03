package dev.mcharry.arcana.item;

import dev.mcharry.arcana.combat.Combat;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.equipment.ArmorMaterials;
import net.minecraft.world.item.equipment.ArmorType;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.Level;

final class ItemCatalog {
    private ItemCatalog() {}

    static void register() {
        read("items", row -> {
            String type = row[0];
            String id = row[1];
            String info = row[2];
            Item.Properties properties = new Item.Properties();
            switch (type) {
                case "wand" -> {
                    addLore(properties, id, ".origin", ".wood", ".length", ".core");
                    ArcanaItems.register(id, ArcanaItems.WandItem::new, properties.stacksTo(1));
                }
                case "scroll" -> {
                    addLore(properties, id, ".description");
                    ArcanaItems.register(id, p -> new ScrollItem(info, p), properties.stacksTo(16));
                }
                case "broom" -> {
                    double speed = Double.parseDouble(info);
                    if (!Double.isFinite(speed) || speed <= 0 || speed > 2.6) throw new IllegalArgumentException(id);
                    ArcanaItems.register(id, p -> new BroomItem(speed, p), properties.stacksTo(1));
                }
                case "uniform" -> ArcanaItems.register(id, Item::new, uniform(properties, info, row[3]));
                case "gear", "library" -> ArcanaItems.register(id, Item::new, properties.stacksTo(1));
                default -> throw new IllegalArgumentException("Unknown Arcana item type: " + type);
            }
        });
    }

    static void addLore(Item.Properties properties, String id, String... fields) {
        properties.component(DataComponents.LORE, new ItemLore(java.util.Arrays.stream(fields)
                .map(field -> (Component) Component.translatable("item.arcana." + id + field)).toList()));
    }

    private static Item.Properties uniform(Item.Properties properties, String house, String piece) {
        ArmorType type = switch (piece) {
            case "hat" -> ArmorType.HELMET;
            case "robe" -> ArmorType.CHESTPLATE;
            case "trousers" -> ArmorType.LEGGINGS;
            case "boots" -> ArmorType.BOOTS;
            default -> throw new IllegalArgumentException("Unknown uniform piece: " + piece);
        };
        EquipmentSlot slot = switch (piece) {
            case "hat" -> EquipmentSlot.HEAD;
            case "robe" -> EquipmentSlot.CHEST;
            case "trousers" -> EquipmentSlot.LEGS;
            default -> EquipmentSlot.FEET;
        };
        var equippable = Equippable.builder(slot).setEquipOnInteract(true);
        // With no armor asset, the hat is rendered through the item's head display model.
        if (slot != EquipmentSlot.HEAD) equippable.setAsset(ResourceKey.create(EquipmentAssets.ROOT_ID, ArcanaItems.id("house_" + house)));
        return properties.humanoidArmor(ArmorMaterials.LEATHER, type)
                .component(DataComponents.EQUIPPABLE, equippable.build());
    }

    static void read(String catalog, Consumer<String[]> row) {
        String path = "/data/arcana/native_catalog/" + catalog + ".tsv";
        try (var in = new BufferedReader(new InputStreamReader(Objects.requireNonNull(ItemCatalog.class.getResourceAsStream(path), path), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null;) {
                if (!line.isBlank() && !line.startsWith("#")) row.accept(line.split("\t", -1));
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read " + path, ex);
        }
    }

    static final class BroomItem extends Item {
        final double speed;
        BroomItem(double speed, Properties properties) {
            super(properties);
            this.speed = speed;
        }
    }

    private static final class ScrollItem extends Item {
        private final String spell;
        ScrollItem(String spell, Properties properties) {
            super(properties);
            this.spell = spell;
        }

        @Override
        public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (level.isClientSide()) return InteractionResult.SUCCESS;
            if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResult.PASS;
            if (!Combat.learn(serverPlayer, spell)) {
                serverPlayer.sendSystemMessage(Component.translatable("message.arcana.scroll.unlearned"));
                return InteractionResult.FAIL;
            }
            var stack = player.getItemInHand(hand);
            var name = stack.getHoverName();
            stack.consume(1, player);
            serverPlayer.sendSystemMessage(Component.translatable("message.arcana.scroll.learned", name));
            return InteractionResult.SUCCESS_SERVER;
        }
    }
}
