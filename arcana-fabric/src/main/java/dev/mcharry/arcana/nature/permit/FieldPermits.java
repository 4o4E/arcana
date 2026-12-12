package dev.mcharry.arcana.nature.permit;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.effect.SpellEffects;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;

/** A personal catalogue, not a spawner. Only the unmodified native egg can release the animal. */
public final class FieldPermits {
    static final List<String> DESIGN = List.of(
            "niffler", "bowtruckle", "puffskein", "kneazle", "crup", "diricawl", "mooncalf", "demiguise",
            "hippogriff", "thestral", "unicorn", "phoenix", "occamy", "fwooper", "augurey", "jobberknoll",
            "grindylow", "plimpy", "ramora", "kelpie", "murtlap", "clabbert", "billywig", "glumbumble",
            "acromantula", "basilisk", "dragon", "erumpent", "graphorn", "nundu", "fire_crab", "blast_ended_skrewt",
            "cornish_pixie", "dugbog", "swooping_evil", "imp", "thunderbird", "zouwu", "golden_snidget", "runespoor");
    private static final Set<String> RESTRICTED = Set.of("acromantula", "basilisk", "dragon", "erumpent", "graphorn", "nundu", "fire_crab", "blast_ended_skrewt");
    private static final String SELECTION = "arcana_field_species";
    private FieldPermits() {}
    public static List<String> species() { return DESIGN; }

    public static final Item FIELD_PERMIT = register("field_permit", true);
    public static final Item ADOPTION_VOUCHER = register("adoption_voucher", false);
    public static void init() {} // Registry entries initialize on first class access, like the beast modules.

    private static Item register(String id, boolean catalogue) {
        var key = ResourceKey.create(Registries.ITEM, Arcana.id(id));
        var props = new Item.Properties().setId(key);
        if (catalogue) props.stacksTo(1);
        props.component(DataComponents.LORE, catalogue ? lore("browse", "redeem", "release") : lore("voucher", "release"));
        return Registry.register(BuiltInRegistries.ITEM, key, catalogue ? new Catalogue(props) : new Item(props));
    }

    private static ItemLore lore(String... lines) {
        return new ItemLore(java.util.Arrays.stream(lines).<Component>map(s -> Component.translatable("arcana.permit." + s)).toList());
    }

    record Entry(String id, SpawnEggItem egg, int price) {
        Component label() { return Component.translatable("entity.arcana." + id); }
    }

    // Resolve at use time rather than depending on which module registered first during initialization.
    static List<Entry> catalogue() {
        var entries = new ArrayList<Entry>();
        for (String id : DESIGN) {
            var type = BuiltInRegistries.ENTITY_TYPE.getOptional(Arcana.id(id));
            var item = BuiltInRegistries.ITEM.getOptional(Arcana.id(id + "_spawn_egg"));
            if (type.isEmpty() || !(item.orElse(null) instanceof SpawnEggItem egg)) continue;
            var data = egg.components().get(DataComponents.ENTITY_DATA);
            if (data != null && data.type() == type.get()) entries.add(new Entry(id, egg, RESTRICTED.contains(id) ? 4 : 1));
        }
        return List.copyOf(entries);
    }

    private static final class Catalogue extends Item {
        Catalogue(Properties props) { super(props); }

        @Override public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (hand != InteractionHand.MAIN_HAND || player.isSpectator() || SpellEffects.actionsLocked(player)) return InteractionResult.FAIL;
            if (!(player instanceof ServerPlayer server)) return InteractionResult.SUCCESS;
            ItemStack permit = server.getItemInHand(hand);
            var entries = catalogue();
            if (entries.isEmpty()) { tell(server, "empty"); return InteractionResult.SUCCESS; }
            var saved = permit.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            String id = saved.getStringOr(SELECTION, "");
            boolean spent = saved.getBooleanOr("redeemed", false); // Holding Use must not buy twice.
            int i = -1;
            for (int n = 0; n < entries.size(); n++) if (entries.get(n).id().equals(id)) { i = n; break; }
            if (!player.isShiftKeyDown()) {
                int next = spent && i >= 0 ? i : (i + 1) % entries.size();
                var entry = entries.get(next);
                CustomData.update(DataComponents.CUSTOM_DATA, permit, tag -> { tag.putString(SELECTION, entry.id()); tag.remove("redeemed"); });
                var quote = Component.translatable("arcana.permit.quote", next + 1, entries.size(), entry.label(), entry.price());
                var lines = new ArrayList<>(lore("browse", "redeem", "release").lines());
                lines.add(0, quote);
                if (entry.price() > 1) lines.add(1, Component.translatable("arcana.permit.danger"));
                permit.set(DataComponents.LORE, new ItemLore(lines));
                server.sendOverlayMessage(quote);
                if (entry.price() > 1) server.sendSystemMessage(Component.translatable("arcana.permit.danger"));
            } else if (i < 0 || spent) tell(server, "choose");
            else redeem(server, permit, entries.get(i));
            return InteractionResult.SUCCESS;
        }
    }

    private static void redeem(ServerPlayer player, ItemStack permit, Entry entry) {
        ItemStack payment = player.getOffhandItem();
        if (!payment.is(ADOPTION_VOUCHER) || payment.getCount() < entry.price()) {
            tell(player, "need", entry.price()); return;
        }
        // Neither hand ever receives an egg. Require a free slot before changing either stack;
        // never drop an egg into the world or throw away change on an inventory-full purchase.
        var inventory = player.getInventory();
        int slot = inventory.getFreeSlot();
        if (slot < 0) { tell(player, "full"); return; }
        inventory.setItem(slot, entry.egg().getDefaultInstance());
        payment.shrink(entry.price());
        CustomData.update(DataComponents.CUSTOM_DATA, permit, tag -> tag.putBoolean("redeemed", true));
        tell(player, "delivered", entry.label());
    }

    private static void tell(ServerPlayer player, String message, Object... args) {
        player.sendOverlayMessage(Component.translatable("arcana.permit." + message, args));
    }
}
