package dev.mcharry.arcana.travel;

import static net.minecraft.commands.Commands.literal;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;

public final class FlooAtlas extends Item {
    static final String RESOURCE = "/data/arcana/native_catalog/floo_atlas.json";
    private static final String KEY = "menu.arcana.floo_atlas.";
    private static final int ROWS = 6;
    private static final int NAVIGATION = 45;
    private static final int HOME = 49;
    private static final int CLOSE = 50;
    private static final int NEXT = 53;
    static final Catalog DESTINATIONS = load();

    public FlooAtlas(Properties properties) {
        super(properties);
    }

    public static void registerCommands() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> {
            for (String alias : List.of("attractions", "jingdian", "景点")) {
                dispatcher.register(literal(alias).requires(source -> source.getEntity() instanceof ServerPlayer)
                        .executes(context -> {
                            open(context.getSource().getPlayerOrException());
                            return 1;
                        }));
            }
        });
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (player instanceof ServerPlayer serverPlayer) {
            open(serverPlayer);
            return InteractionResult.SUCCESS_SERVER;
        }
        return InteractionResult.SUCCESS;
    }

    private static void open(ServerPlayer player) {
        player.openMenu(new SimpleMenuProvider((id, inventory, viewer) -> new AtlasMenu(id, inventory),
                Component.translatable("item.arcana.floo_atlas")));
    }

    private static Catalog load() {
        try (var reader = new InputStreamReader(Objects.requireNonNull(FlooAtlas.class.getResourceAsStream(RESOURCE)),
                StandardCharsets.UTF_8)) {
            Catalog catalog = new Gson().fromJson(reader, Catalog.class);
            var ids = new HashSet<String>();
            if (catalog.pages().size() != 2 || !catalog.home().valid()) throw new IllegalArgumentException(RESOURCE);
            for (var page : catalog.pages()) {
                if (page.isEmpty() || page.size() > NAVIGATION) throw new IllegalArgumentException(RESOURCE);
                for (var destination : page) {
                    if (!ids.add(destination.id()) || destination.name().isBlank() || !destination.location().valid()) {
                        throw new IllegalArgumentException("Invalid Floo Atlas destination " + destination.id());
                    }
                    BuiltInRegistries.ITEM.getOptional(Identifier.parse(destination.icon())).orElseThrow();
                }
            }
            return catalog;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read " + RESOURCE, exception);
        }
    }

    record Catalog(List<List<Destination>> pages, Location home) {}

    record Destination(String id, String name, String icon, Location location) {
        ItemStack display() {
            Item item = BuiltInRegistries.ITEM.getOptional(Identifier.parse(icon)).orElseThrow();
            var stack = FlooAtlas.icon(item, Component.literal(name).withStyle(ChatFormatting.GOLD));
            stack.set(DataComponents.LORE, new ItemLore(List.of(Component.translatable(KEY + "travel"))));
            return stack;
        }
    }

    record Location(String dimension, double x, double y, double z, float yaw, float pitch) {
        boolean valid() {
            return Identifier.tryParse(dimension) != null && Double.isFinite(x) && Double.isFinite(y)
                    && Double.isFinite(z) && Float.isFinite(yaw) && Float.isFinite(pitch);
        }

        void travel(ServerPlayer player) {
            var destination = player.level().getServer().getLevel(
                    ResourceKey.create(Registries.DIMENSION, Identifier.parse(dimension)));
            if (destination == null) {
                player.sendSystemMessage(Component.translatable(KEY + "unavailable"));
                return;
            }
            player.closeContainer();
            if (!player.teleportTo(destination, x, y, z, Set.of(), yaw, pitch, true)) {
                player.sendSystemMessage(Component.translatable(KEY + "unavailable"));
            }
        }
    }

    private static ItemStack icon(Item item, Component label) {
        var stack = new ItemStack(item);
        stack.set(DataComponents.ITEM_NAME, label);
        return stack;
    }

    static final class AtlasMenu extends ChestMenu {
        private final SimpleContainer display;
        private int page;

        AtlasMenu(int id, Inventory inventory) {
            this(id, inventory, new SimpleContainer(ROWS * 9));
        }

        private AtlasMenu(int id, Inventory inventory, SimpleContainer display) {
            super(MenuType.GENERIC_9x6, id, inventory, display, ROWS);
            this.display = display;
            updatePage();
        }

        private void updatePage() {
            var destinations = DESTINATIONS.pages().get(page);
            for (int slot = 0; slot < NAVIGATION; slot++) {
                display.setItem(slot, slot < destinations.size() ? destinations.get(slot).display() : ItemStack.EMPTY);
            }
            for (int slot = NAVIGATION; slot < ROWS * 9; slot++) {
                display.setItem(slot, icon(Items.STAINED_GLASS_PANE.black(), Component.empty()));
            }
            display.setItem(page == 0 ? NEXT : NAVIGATION,
                    icon(Items.ARROW, Component.translatable(KEY + (page == 0 ? "next" : "previous"))));
            display.setItem(48, icon(page == 0 ? Items.BOOK : Items.MAP,
                    Component.translatable(KEY + (page == 0 ? "school" : "world"))));
            display.setItem(HOME, icon(Items.COMPASS, Component.translatable(KEY + "home")));
            display.setItem(CLOSE, icon(Items.BARRIER, Component.translatable(KEY + "close")));
        }

        @Override
        public void clicked(int slot, int button, ContainerInput input, Player player) {
            if (!(player instanceof ServerPlayer serverPlayer) || serverPlayer.containerMenu != this
                    || input != ContainerInput.PICKUP || (button != 0 && button != 1) || !getCarried().isEmpty()) return;
            if ((page == 0 && slot == NEXT) || (page == 1 && slot == NAVIGATION)) {
                page = 1 - page;
                updatePage();
            } else if (slot == CLOSE) {
                serverPlayer.closeContainer();
            } else if (slot == HOME) {
                DESTINATIONS.home().travel(serverPlayer);
            } else {
                var destinations = DESTINATIONS.pages().get(page);
                if (slot >= 0 && slot < destinations.size()) destinations.get(slot).location().travel(serverPlayer);
            }
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slot) {
            return ItemStack.EMPTY;
        }
    }
}
