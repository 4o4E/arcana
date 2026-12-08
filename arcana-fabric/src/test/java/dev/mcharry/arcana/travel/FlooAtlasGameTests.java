package dev.mcharry.arcana.travel;

import dev.mcharry.arcana.Arcana;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;

public final class FlooAtlasGameTests {
    @GameTest
    @SuppressWarnings("removal")
    public void useAtlasAndNavigateWithoutTakingIcons(GameTestHelper test) {
        var level = test.getLevel();
        var player = test.makeMockServerPlayerInLevel();
        try {
            var item = BuiltInRegistries.ITEM.getOptional(Arcana.id("floo_atlas")).orElseThrow();
            player.setItemInHand(InteractionHand.MAIN_HAND, item.getDefaultInstance());
            test.assertTrue(item.use(level, player, InteractionHand.MAIN_HAND).consumesAction(), "Right-click opens the atlas");
            test.assertTrue(player.containerMenu instanceof FlooAtlas.AtlasMenu, "The actual item opens the attraction menu");
            var menu = (FlooAtlas.AtlasMenu) player.containerMenu;
            test.assertValueEqual(FlooAtlas.DESTINATIONS.pages().stream().map(List::size).toList(), List.of(40, 36),
                    "Both Paper pages cover all destinations");
            test.assertValueEqual(menu.getSlot(0).getItem().getHoverName().getString(), "霍格沃兹礼堂", "First page starts at the Great Hall");
            menu.clicked(53, 0, ContainerInput.PICKUP, player);
            test.assertValueEqual(menu.getSlot(0).getItem().getHoverName().getString(), "女贞路", "Next page opens the wizarding world");
            menu.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
            menu.clicked(0, 0, ContainerInput.SWAP, player);
            test.assertTrue(menu.getCarried().isEmpty() && player.getMainHandItem().is(item), "Menu icons cannot be taken or swapped");
            menu.clicked(45, 1, ContainerInput.PICKUP, player);
            test.assertTrue(menu.getSlot(0).getItem().is(Items.POLISHED_ANDESITE), "Previous page restores the original destination icons");
            menu.clicked(50, 0, ContainerInput.PICKUP, player);
            test.assertTrue(player.containerMenu == player.inventoryMenu, "Close returns to the player's inventory menu");
            var commands = level.getServer().getCommands().getDispatcher().getRoot();
            for (String alias : List.of("attractions", "jingdian", "景点")) {
                test.assertTrue(commands.getChild(alias) != null, "Registered Paper menu alias " + alias);
            }
        } finally {
            level.getServer().getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest
    @SuppressWarnings("removal")
    public void travelUsesTheSavedPositionAndView(GameTestHelper test) {
        var level = test.getLevel();
        var player = test.makeMockServerPlayerInLevel();
        var position = test.absolutePos(new BlockPos(2, 2, 2));
        try {
            var destination = new FlooAtlas.Location(level.dimension().identifier().toString(),
                    position.getX() + 0.59, position.getY(), position.getZ() + 0.1, 44.79f, -0.86f);
            destination.travel(player);
            test.assertValueEqual(player.getX(), destination.x(), "Fractional X is preserved");
            test.assertValueEqual(player.getZ(), destination.z(), "Fractional Z is preserved");
            test.assertValueEqual(player.getYRot(), destination.yaw(), "Saved yaw is applied");
            test.assertValueEqual(player.getXRot(), destination.pitch(), "Saved pitch is applied");
        } finally {
            level.getServer().getPlayerList().remove(player);
        }
        test.succeed();
    }
}
