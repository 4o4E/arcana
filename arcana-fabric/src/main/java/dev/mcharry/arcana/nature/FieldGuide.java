package dev.mcharry.arcana.nature;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.effect.SpellEffects;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.WrittenBookItem;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.Level;

/** Entries describe only species registered by the nature modules, never scenery or spell proxies. */
public final class FieldGuide extends WrittenBookItem {
    private static final Map<Identifier, Component> ENTRIES = new LinkedHashMap<>();
    private static final List<String> ACTIVE_BEDS = List.of("mandrake_pot", "devils_snare", "venomous_tentacula",
            "chomping_cabbage_crop", "whomping_willow_knot", "mimbulus_pot", "snargaluff_stump");
    private static Item guide;

    private FieldGuide(Item.Properties properties) { super(properties); }

    public static void init(Runnable registerNature) {
        var previous = Set.copyOf(BuiltInRegistries.ITEM.keySet());
        registerNature.run();
        var items = BuiltInRegistries.ITEM.keySet().stream().filter(id -> id.getNamespace().equals(Arcana.MOD_ID)
                && !previous.contains(id)).sorted(Comparator.comparing(Identifier::getPath)).toList();
        for (var id : items) {
            String path = id.getPath();
            if (path.endsWith("_spawn_egg")) {
                var entity = Arcana.id(path.substring(0, path.length() - "_spawn_egg".length()));
                if (BuiltInRegistries.ENTITY_TYPE.containsKey(entity)) ENTRIES.put(entity,
                        Component.translatable("entity.arcana." + entity.getPath()));
            } else if (path.endsWith("_seedling")) {
                var crop = Arcana.id(path.substring(0, path.length() - "_seedling".length()) + "_crop");
                if (BuiltInRegistries.BLOCK.containsKey(crop)) ENTRIES.put(crop,
                        Component.translatable("block.arcana." + crop.getPath()));
            } else if (ACTIVE_BEDS.contains(path) || path.equals("puffapod_seed")) {
                ENTRIES.put(id, Component.translatable(BuiltInRegistries.ITEM.getValue(id).getDescriptionId()));
            }
        }
        var key = ResourceKey.create(Registries.ITEM, Arcana.id("field_guide"));
        guide = Registry.register(BuiltInRegistries.ITEM, key, new FieldGuide(new Item.Properties().setId(key)
                .stacksTo(1).component(DataComponents.WRITTEN_BOOK_CONTENT, book(CustomData.EMPTY))));
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, ResourceKey.create(Registries.CREATIVE_MODE_TAB,
                Arcana.id("natural_history")), FabricCreativeModeTab.builder().title(Component.translatable("itemGroup.arcana.natural_history"))
                .icon(() -> new ItemStack(guide)).displayItems((parameters, output) -> {
                    output.accept(guide);
                    for (var id : items) output.accept(BuiltInRegistries.ITEM.getValue(id));
                }).build());
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            if (!(entity instanceof LivingEntity) || SpellEffects.isProxy(entity)) return InteractionResult.PASS;
            return survey(player, hand, BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
        });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> survey(player, hand,
                BuiltInRegistries.BLOCK.getKey(level.getBlockState(hit.getBlockPos()).getBlock())));
    }

    public static int speciesCount() { return ENTRIES.size(); }

    static InteractionResult survey(Player player, InteractionHand hand, Identifier id) {
        ItemStack stack = player.getItemInHand(hand);
        if (!stack.is(guide) || !player.isShiftKeyDown() || !ENTRIES.containsKey(id)
                || player.isSpectator() || SpellEffects.actionsLocked(player)) return InteractionResult.PASS;
        if (player instanceof ServerPlayer serverPlayer) {
            boolean fresh = !stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getBooleanOr(id.toString(), false);
            if (fresh) {
                CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putBoolean(id.toString(), true));
                stack.set(DataComponents.WRITTEN_BOOK_CONTENT, book(stack.get(DataComponents.CUSTOM_DATA)));
            }
            serverPlayer.sendOverlayMessage(Component.translatable(fresh ? "arcana.field.noted" : "arcana.field.known", ENTRIES.get(id)));
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (hand == InteractionHand.MAIN_HAND && player.isShiftKeyDown()) {
            var sample = BuiltInRegistries.ITEM.getKey(player.getOffhandItem().getItem());
            if (sample.equals(Arcana.id("puffapod_seed"))) return survey(player, hand, sample);
        }
        if (player instanceof ServerPlayer reader && reader.connection != null) {
            ItemStack stack = reader.getItemInHand(hand);
            var pages = book(stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY), FieldLessons.learned(reader));
            if (!pages.equals(stack.get(DataComponents.WRITTEN_BOOK_CONTENT))) {
                stack.set(DataComponents.WRITTEN_BOOK_CONTENT, pages);
                reader.containerMenu.broadcastChanges();
            }
        }
        return super.use(level, player, hand);
    }

    private static WrittenBookContent book(CustomData data) { return book(data, List.of()); }

    static WrittenBookContent book(CustomData data, List<String> lessons) {
        var seen = data.copyTag();
        int count = (int) ENTRIES.keySet().stream().filter(id -> seen.getBooleanOr(id.toString(), false)).count();
        List<Filterable<Component>> pages = new ArrayList<>();
        pages.add(Filterable.passThrough(Component.translatable("arcana.field.intro", count, ENTRIES.size())));
        pages.add(Filterable.passThrough(Component.translatable("arcana.field.lessons", lessons.size(),
                dev.mcharry.arcana.nature.permit.FieldPermits.species().size())));
        pages.add(Filterable.passThrough(Component.translatable("arcana.field.growing")));
        var entries = List.copyOf(ENTRIES.entrySet());
        for (int i = 0; i < entries.size(); i += 5) {
            var page = Component.translatable("arcana.field.checklist");
            for (var entry : entries.subList(i, Math.min(i + 5, entries.size()))) {
                boolean surveyed = seen.getBooleanOr(entry.getKey().toString(), false);
                boolean learned = lessons.contains(entry.getKey().getPath());
                page.append("\n\n" + (surveyed ? "+" : "-") + (learned ? "* " : "  ")).append(entry.getValue());
            }
            pages.add(Filterable.passThrough(page));
        }
        return new WrittenBookContent(Filterable.passThrough("Arcana Field Guide"), "Arcana", 0, List.copyOf(pages), true);
    }
}
