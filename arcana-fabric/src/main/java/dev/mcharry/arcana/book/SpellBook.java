package dev.mcharry.arcana.book;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.combat.Combat;
import java.util.List;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.permission.v1.PermissionContextOwner;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;

/** Server-owned personal presets; the physical item carries no player data. */
public final class SpellBook {
    private static final Identifier[] PAGE_PERMISSIONS = new Identifier[BookProfile.MAX_PAGES + 1];
    static {
        for (int count = 1; count <= BookProfile.MAX_PAGES; count++) PAGE_PERMISSIONS[count] = Arcana.id("pages." + count);
    }
    private static Item item;

    private SpellBook() {}

    public static void init() {
        if (item != null) return;
        var key = ResourceKey.create(Registries.ITEM, Arcana.id("spellbook"));
        item = Registry.register(BuiltInRegistries.ITEM, key, new BookItem(new Item.Properties().setId(key).stacksTo(1)));
        BookNet.init();
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) ->
                dispatcher.register(literal("arcana").then(literal("pages")
                        .requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
                        .then(argument("player", EntityArgument.player())
                                .then(argument("count", IntegerArgumentType.integer(1, BookProfile.MAX_PAGES))
                                        .executes(context -> {
                                            var target = EntityArgument.getPlayer(context, "player");
                                            var count = IntegerArgumentType.getInteger(context, "count");
                                            var profile = Combat.spellBookProfile(target);
                                            profile.setFallbackPages(count);
                                            sync(target);
                                            context.getSource().sendSuccess(() -> Component.translatable(
                                                    "commands.arcana.pages.set", target.getDisplayName(), count,
                                                    pageCount(target, profile)), true);
                                            return 1;
                                        }))))));
    }

    public static Item item() { return item; }

    public static void sync(ServerPlayer player) { BookNet.sync(player); }

    public static void open(ServerPlayer player) {
        if (holdingBook(player)) BookNet.open(player);
    }

    static boolean holdingBook(ServerPlayer player) { return item != null && player.getMainHandItem().is(item); }

    static View view(ServerPlayer player) {
        List<String> known = Combat.known(player);
        BookProfile profile = Combat.spellBookProfile(player);
        profile.migrate(known);
        return new View(profile, known, pageCount(player, profile));
    }

    private static int pageCount(ServerPlayer player, BookProfile profile) {
        return BookProfile.resolvePages(profile.fallbackPages(), count ->
                ((PermissionContextOwner) player).checkPermission(PAGE_PERMISSIONS[count], false));
    }

    record View(BookProfile profile, List<String> known, int pageCount) {
        BookNet.Snapshot snapshot(boolean open) {
            return new BookNet.Snapshot(known, profile.activePage(pageCount), pageCount,
                    profile.visibleSlots(pageCount, known), open);
        }
    }

    private static final class BookItem extends Item {
        private BookItem(Properties properties) { super(properties); }

        @Override
        public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
            if (level.isClientSide()) return InteractionResult.SUCCESS;
            if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResult.PASS;
            open(serverPlayer);
            return InteractionResult.SUCCESS_SERVER;
        }
    }
}
