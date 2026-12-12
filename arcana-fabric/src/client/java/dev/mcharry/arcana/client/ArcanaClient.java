package dev.mcharry.arcana.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.book.BookNet;
import dev.mcharry.arcana.client.book.SpellBookScreen;
import dev.mcharry.arcana.client.book.SpellKeyBindings;
import dev.mcharry.arcana.client.book.WheelPage;
import dev.mcharry.arcana.client.decor.HubDecorClient;
import dev.mcharry.arcana.client.decor.material.HubArchivePack;
import dev.mcharry.arcana.client.decor.material.spawnerdecor.HubSpawnerDecorationsClient;
import dev.mcharry.arcana.client.decor.physical.HubPhysicalDecorClient;
import dev.mcharry.arcana.client.entity.TrainingDummyRenderer;
import dev.mcharry.arcana.client.entity.DementorRenderer;
import dev.mcharry.arcana.client.entity.PatronusRenderer;
import dev.mcharry.arcana.client.entity.PatronusWaveRenderer;
import dev.mcharry.arcana.client.entity.PatronusShieldRenderer;
import dev.mcharry.arcana.client.effect.DementorDread;
import dev.mcharry.arcana.client.effect.PetrifiedView;
import dev.mcharry.arcana.client.effect.PossessionView;
import dev.mcharry.arcana.client.effect.StoneFragmentParticle;
import dev.mcharry.arcana.client.effect.StoneMaterial;
import dev.mcharry.arcana.entity.DecorationInteraction;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.net.ArcanaNet;
import java.util.List;
import java.util.Set;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.NoopRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public final class ArcanaClient implements ClientModInitializer {
    private static KeyMapping wheelKey;
    private static KeyMapping pageKey;
    private static SpellKeyBindings spellKeys;
    private static Set<String> unlocked = Set.of();
    private static ArcanaNet.State state;
    private static BookNet.Snapshot book;
    private static final ClashPrompt CLASH = new ClashPrompt();
    private static int tick;
    private static InputConstants.Key focusKey;
    private static ClientLevel level;

    @Override
    public void onInitializeClient() {
        HubArchivePack.register();
        StoneMaterial.init();
        ClientPlayNetworking.registerGlobalReceiver(ArcanaNet.StoneShatter.TYPE,
                (payload, context) -> StoneFragmentParticle.burst(context.client(), payload));
        ClientPlayNetworking.registerGlobalReceiver(ArcanaNet.Dread.TYPE, (payload, context) -> {
            changeLevel(context.client().level);
            DementorDread.receive(payload.pressure());
        });
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("arcana_client", "spells"));
        PossessionView.init(category);
        wheelKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.arcana_client.wheel", InputConstants.KEY_R, category));
        pageKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.arcana_client.next_page", InputConstants.KEY_J, category));
        // Options.save drops mappings we no longer register. Read legacy entries before the first save.
        var loader = FabricLoader.getInstance();
        spellKeys = new SpellKeyBindings(loader.getConfigDir(), loader.getGameDir().resolve("options.txt"));
        ClientPlayNetworking.registerGlobalReceiver(ArcanaNet.State.TYPE, (payload, context) -> {
            state = payload;
            unlocked = Set.copyOf(payload.unlocked());
        });
        ClientPlayNetworking.registerGlobalReceiver(BookNet.Snapshot.TYPE, (payload, context) -> {
            Minecraft client = context.client();
            book = payload;
            unlocked = Set.copyOf(payload.known());
            if (client.gui.screen() instanceof SpellBookScreen screen) {
                screen.update(payload);
            } else if (payload.open()) {
                stopFocus();
                client.gui.setScreen(new SpellBookScreen(payload, spellKeys, key -> spellControlConflict(client, key),
                        ArcanaClient::send));
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(ArcanaNet.Qte.TYPE, (payload, context) -> {
            Minecraft client = context.client();
            CLASH.update(payload.match(), payload.round(), payload.key(), payload.window(), payload.progress(),
                    payload.active(), now(client));
            if (CLASH.active()) {
                stopFocus();
                cancelWheel(client);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(ArcanaNet.QteClock.TYPE, (payload, context) ->
                CLASH.syncClock(payload.match(), payload.round(), payload.remainingNanos()));
        ClientPlayNetworking.registerGlobalReceiver(ArcanaNet.Motion.TYPE, (payload, context) -> {
            changeLevel(context.client().level);
            ClientMotion.receive(payload.entity(), payload.id(), payload.ticks(), payload.combo(),
                    tick, partialTick(context.client()));
        });
        ClientPlayNetworking.registerGlobalReceiver(ArcanaNet.FinisherMotion.TYPE, (payload, context) -> {
            changeLevel(context.client().level);
            ClientMotion.receiveFinisher(payload.entity(), payload.ticks(), payload.variant(), tick, partialTick(context.client()));
        });
        ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> send(new ArcanaNet.RequestState()));
        ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> {
            PetrifiedView.reset(client);
            PossessionView.reset(client);
            level = null;
            state = null;
            book = null;
            CLASH.clear();
            tick = 0;
            unlocked = Set.of();
            focusKey = null;
            ClientMotion.clear();
            DementorDread.reset();
        });
        ClientTickEvents.END_CLIENT_TICK.register(ArcanaClient::tick);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("arcana", "status"),
                (graphics, delta) -> {
                    Minecraft client = Minecraft.getInstance();
                    if (client.gui.screen() == null && client.gui.overlay() == null) {
                        if (client.player != null && client.player.isAlive()) DementorDread.draw(graphics, partialTick(client));
                        ArcanaHud.draw(client, graphics, state, CLASH);
                    }
                });
        TrainingDummyRenderer.init();
        PatronusRenderer.init();
        PatronusWaveRenderer.init();
        PatronusShieldRenderer.init();
        DementorRenderer.init();
        dev.mcharry.arcana.client.beast.wood.WoodBeastClient.init();
        dev.mcharry.arcana.client.beast.sky.SkyBeastClient.init();
        dev.mcharry.arcana.client.beast.marsh.MarshBeastClient.init();
        dev.mcharry.arcana.client.beast.reserve.ReserveBeastClient.init();
        dev.mcharry.arcana.client.beast.bird.FieldBirdClient.init();
        dev.mcharry.arcana.client.beast.trail.TrailBeastClient.init();
        dev.mcharry.arcana.client.beast.coast.CoastBeastClient.init();
        dev.mcharry.arcana.client.beast.den.DenBeastClient.init();
        dev.mcharry.arcana.client.beast.aerie.AerieBeastClient.init();
        dev.mcharry.arcana.client.beast.classroom.ClassroomBeastClient.init();
        dev.mcharry.arcana.client.beast.vale.ValeBeastClient.init();
        dev.mcharry.arcana.client.beast.lake.LakeBeastClient.init();
        HubDecorClient.init();
        HubPhysicalDecorClient.init();
        HubSpawnerDecorationsClient.init();
        EntityRendererRegistry.register(DecorationInteraction.TYPE, NoopRenderer::new);
    }

    private static void tick(Minecraft client) {
        PetrifiedView.tick(client);
        PossessionView.tick(client);
        changeLevel(client.level);
        if (client.level != null && !client.isPaused()) {
            tick++;
            DementorDread.tick();
        }
        ClientMotion.expire(tick);
        if (focusKey != null && (!worldInput(client) || !holdingWand(client) || clashActive(client))) stopFocus();
        if (focusKey != null && tick % 5 == 0 && !client.isPaused()) send(new ArcanaNet.Focus(ArcanaNet.Focus.HEARTBEAT));
        if (client.gui.screen() instanceof SpellWheelScreen wheel
                && (!client.isWindowActive() || client.gui.overlay() != null || !holdingWand(client) || clashActive(client))) {
            wheel.onClose();
        }
        if (client.gui.screen() instanceof SpellBookScreen screen && (client.player == null || !client.player.isAlive())) {
            screen.onClose();
        }
    }

    private static void changeLevel(ClientLevel current) {
        if (level != current) {
            level = current;
            ClientMotion.clear();
            DementorDread.reset();
        }
    }

    private static float partialTick(Minecraft client) {
        return client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
    }

    private static float now(Minecraft client) {
        return tick + partialTick(client);
    }

    static boolean clashActive(Minecraft client) {
        // An active packet can carry progress without a new prompt; the server clears the clash explicitly.
        return CLASH.active() && client.player != null && client.player.isAlive();
    }

    public static SpellMotionCatalog.Pose motion(int entityId, float partialTick) {
        return Minecraft.getInstance().level == level ? ClientMotion.sample(entityId, tick, partialTick) : null;
    }

    public static SpellMotionCatalog.AvatarPose motionThird(int entityId, float partialTick) {
        return Minecraft.getInstance().level == level ? ClientMotion.sampleThird(entityId, tick, partialTick) : null;
    }

    /** Progress of the last server-authorized action, or -1 if the entity is idle. */
    public static float actionProgress(int entityId, float partialTick) {
        return Minecraft.getInstance().level == level ? ClientMotion.progress(entityId, tick, partialTick) : -1;
    }

    /** Last server-authoritative spellbook snapshot, or null before the connection has synchronized. */
    public static BookNet.Snapshot bookSnapshot() { return book; }

    public static boolean holdingWand(Minecraft client) {
        return client.player != null && client.player.isAlive() && !client.player.isSpectator()
                && ArcanaItems.isWand(client.player.getMainHandItem());
    }

    public static boolean worldInput(Minecraft client) {
        return client.gui.screen() == null && client.gui.overlay() == null && client.isWindowActive()
                && !PossessionView.blocksActions(client);
    }

    static Component spellKeyLabel(String id) {
        Minecraft client = Minecraft.getInstance();
        var key = spellKeys.key(id);
        return key != null && spellControlConflict(client, key) == null ? key.getDisplayName() : null;
    }

    public static boolean keyboard(Minecraft client, long window, int action, KeyEvent event) {
        if (window == 0 || window != client.getWindow().handle()) return false;
        int direction = direction(event.key());
        if (direction >= 0 && clashActive(client)) {
            if (action == InputConstants.RELEASE) clashEdge(direction, false);
            else if (worldInput(client)) {
                if (action == InputConstants.PRESS) clashEdge(direction, true);
                return true;
            }
        }
        return rawInput(client, InputConstants.getKey(event), action);
    }

    public static boolean mouse(Minecraft client, long window, int action, MouseButtonInfo button) {
        if (window == 0 || window != client.getWindow().handle()) return false;
        return rawInput(client, InputConstants.Type.MOUSE.getOrCreate(button.button()), action);
    }

    private static boolean rawInput(Minecraft client, InputConstants.Key key, int action) {
        if (client.gui.screen() instanceof SpellWheelScreen wheel && key.equals(wheel.trigger())) {
            if (action == InputConstants.RELEASE) wheel.release();
            return true;
        }
        if (action == InputConstants.RELEASE && key.equals(focusKey)) stopFocus();
        if (client.gui.screen() instanceof SpellBookScreen screen && client.gui.overlay() == null) {
            return screen.rawInput(key, action);
        }
        if (action == InputConstants.RELEASE || !worldInput(client)) return false;
        return gameplay(client, key, action == InputConstants.PRESS);
    }

    private static void clashEdge(int direction, boolean down) {
        var edge = CLASH.edge(direction, down);
        if (edge != null) send(new ArcanaNet.Input(edge.match(), edge.round(), edge.key(), edge.sequence(), edge.down()));
    }

    private static boolean gameplay(Minecraft client, InputConstants.Key key, boolean press) {
        boolean clashing = clashActive(client);
        if (!clashing && pageKey.matches(key) && client.player != null && client.player.isAlive()
                && !client.player.isSpectator() && book != null && book.pageCount() > 1
                && mappingConflict(client, key, pageKey) == null && ClientPlayNetworking.canSend(BookNet.Page.TYPE)) {
            if (press) send(new BookNet.Page(-1));
            return true;
        }
        if (!holdingWand(client) || !ClientPlayNetworking.canSend(ArcanaNet.Cast.TYPE)) return false;
        if (!clashing) {
            if (wheelKey.matches(key) && mappingConflict(client, key, wheelKey) == null) {
                if (press) {
                    stopFocus();
                    int page = book == null ? 0 : book.activePage();
                    List<String> slots = WheelPage.slots(book == null ? List.of() : book.slots(), page);
                    client.gui.setScreen(new SpellWheelScreen(key, slots, page + 1, book == null ? 1 : book.pageCount()));
                }
                return true;
            }
            String spell = spellKeys.spell(key);
            if (spell != null && unlocked.contains(spell) && spellControlConflict(client, key) == null) {
                if (press) cast(client, spell);
                return true;
            }
        }
        if (client.options.keyAttack.matches(key)) {
            if (press && !clashing) send(new ArcanaNet.Basic());
            return true;
        }
        if (client.options.keyUse.matches(key)) {
            if (press && !clashing && focusKey == null && send(new ArcanaNet.Focus(0))) focusKey = key;
            return true;
        }
        return false;
    }

    private static Component spellControlConflict(Minecraft client, InputConstants.Key key) {
        if (key.equals(InputConstants.UNKNOWN)) return Component.translatable("arcana_client.book.unsupported");
        Component existing = mappingConflict(client, key, null);
        if (existing != null) return existing;
        if (key.getType() == InputConstants.Type.KEYBOARD) {
            switch (key.getValue()) {
                case InputConstants.KEY_ESCAPE, InputConstants.KEY_F1, InputConstants.KEY_F2, InputConstants.KEY_F3,
                        InputConstants.KEY_F11, InputConstants.KEY_G, InputConstants.KEY_V -> {
                    return Component.translatable("arcana_client.book.reserved");
                }
            }
        }
        return null;
    }

    private static Component mappingConflict(Minecraft client, InputConstants.Key key, KeyMapping ignored) {
        for (KeyMapping mapping : client.options.keyMappings) {
            if (mapping != ignored && mapping.matches(key)) return Component.translatable(mapping.getName());
        }
        return null;
    }

    public static boolean scroll(Minecraft client, long window, double vertical) {
        if (window == 0 || window != client.getWindow().handle() || vertical == 0 || focusKey == null
                || !worldInput(client) || !holdingWand(client) || clashActive(client)) return false;
        return send(new ArcanaNet.Focus(vertical > 0 ? 2 : 3));
    }

    static int direction(int key) {
        return switch (key) {
            case InputConstants.KEY_UP -> 0;
            case InputConstants.KEY_RIGHT -> 1;
            case InputConstants.KEY_DOWN -> 2;
            case InputConstants.KEY_LEFT -> 3;
            default -> -1;
        };
    }

    static void cast(Minecraft client, String spell) {
        if (!clashActive(client) && holdingWand(client) && unlocked.contains(spell)) send(new ArcanaNet.Cast(spell));
    }

    private static void cancelWheel(Minecraft client) {
        if (client.gui.screen() instanceof SpellWheelScreen wheel) wheel.onClose();
    }

    private static void stopFocus() {
        if (focusKey != null) {
            focusKey = null;
            send(new ArcanaNet.Focus(1));
        }
    }

    private static boolean send(CustomPacketPayload packet) {
        if (!ClientPlayNetworking.canSend(packet.type())) return false;
        ClientPlayNetworking.send(packet);
        return true;
    }
}
