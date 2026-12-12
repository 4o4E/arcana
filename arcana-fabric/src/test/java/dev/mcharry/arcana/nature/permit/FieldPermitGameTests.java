package dev.mcharry.arcana.nature.permit;

import dev.mcharry.arcana.Arcana;
import java.util.HashSet;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.GameType;

public final class FieldPermitGameTests {
    private static void use(ServerPlayer player, boolean confirm) {
        player.setShiftKeyDown(confirm);
        FieldPermits.FIELD_PERMIT.use(player.level(), player, InteractionHand.MAIN_HAND);
    }

    @GameTest public void catalogueMatchesRegisteredDesignEggs(GameTestHelper test) {
        var catalogue = FieldPermits.catalogue();
        test.assertValueEqual(new HashSet<>(FieldPermits.DESIGN).size(), 40, "Exactly forty different design IDs");
        var expected = FieldPermits.DESIGN.stream().filter(id -> BuiltInRegistries.ENTITY_TYPE.containsKey(Arcana.id(id))
                && BuiltInRegistries.ITEM.getOptional(Arcana.id(id + "_spawn_egg")).orElse(null) instanceof SpawnEggItem).toList();
        test.assertValueEqual(expected.size(), 40, "Every designed species has a live registration and an egg");
        test.assertValueEqual(catalogue.stream().filter(e -> e.price() == 4).count(), 8L, "Eight restricted species cost four vouchers");
        test.assertValueEqual(catalogue.stream().map(FieldPermits.Entry::id).toList(), expected, "All and only registered design eggs in order");
        for (var entry : catalogue) test.assertTrue(entry.egg().getDefaultInstance().get(DataComponents.ENTITY_DATA).type()
                == BuiltInRegistries.ENTITY_TYPE.getValue(Arcana.id(entry.id())), "Egg matches " + entry.id());
        test.succeed();
    }

    @GameTest @SuppressWarnings("removal") public void survivalRedemptionIsAtomic(GameTestHelper test) {
        var player = test.makeMockServerPlayerInLevel();
        try {
            player.setGameMode(GameType.SURVIVAL);
            var permit = FieldPermits.FIELD_PERMIT.getDefaultInstance();
            var entry = FieldPermits.catalogue().getFirst();
            player.setItemInHand(InteractionHand.MAIN_HAND, permit);
            var vouchers = new ItemStack(FieldPermits.ADOPTION_VOUCHER, entry.price() + 2);
            player.setItemInHand(InteractionHand.OFF_HAND, vouchers);
            use(player, true);
            test.assertValueEqual(vouchers.getCount(), entry.price() + 2, "Unselected permit cannot charge");
            use(player, false);
            var inventory = player.getInventory();
            for (int i = 0; i < inventory.getNonEquipmentItems().size(); i++) {
                if (inventory.getItem(i).isEmpty()) inventory.setItem(i, Items.STONE.getDefaultInstance());
            }
            use(player, true);
            test.assertValueEqual(vouchers.getCount(), entry.price() + 2, "Full inventory does not charge");
            inventory.setItem(10, ItemStack.EMPTY);
            player.setItemInHand(InteractionHand.OFF_HAND, Items.PAPER.getDefaultInstance());
            use(player, true);
            test.assertTrue(inventory.getItem(10).isEmpty() && player.getOffhandItem().is(Items.PAPER), "Wrong payment is untouched");
            player.setItemInHand(InteractionHand.OFF_HAND, vouchers);
            use(player, true);
            test.assertTrue(inventory.getItem(10).is(entry.egg()) && inventory.getItem(10).getCount() == 1, "One ordinary native egg delivered");
            test.assertValueEqual(vouchers.getCount(), 2, "Exact price charged, change retained");
            inventory.setItem(11, ItemStack.EMPTY);
            use(player, true);
            test.assertTrue(inventory.getItem(11).isEmpty() && vouchers.getCount() == 2, "Repeated confirmation cannot charge or duplicate");
        } finally { test.getLevel().getServer().getPlayerList().remove(player); }
        test.succeed();
    }
}
