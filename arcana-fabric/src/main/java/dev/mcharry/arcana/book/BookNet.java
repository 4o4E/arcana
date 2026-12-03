package dev.mcharry.arcana.book;

import dev.mcharry.arcana.Arcana;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/** The client sends intentions only; snapshots are produced from the server's combat profile. */
public final class BookNet {
    private static final int MAX_KNOWN = 128;
    private static final Map<ServerGamePacketListenerImpl, Peer> PEERS = new IdentityHashMap<>();

    private BookNet() {}

    static void init() {
        var incoming = PayloadTypeRegistry.serverboundPlay();
        incoming.register(Equip.TYPE, Equip.CODEC);
        incoming.register(Page.TYPE, Page.CODEC);
        incoming.register(Request.TYPE, Request.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Snapshot.TYPE, Snapshot.CODEC);

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> PEERS.remove(handler));
        ServerPlayNetworking.registerGlobalReceiver(Equip.TYPE, (packet, context) -> equip(context.player(), packet));
        ServerPlayNetworking.registerGlobalReceiver(Page.TYPE, (packet, context) -> page(context.player(), packet));
        ServerPlayNetworking.registerGlobalReceiver(Request.TYPE, (packet, context) -> request(context.player()));
    }

    static void sync(ServerPlayer player) {
        Peer peer = peer(player);
        if (peer != null) send(player, peer, SpellBook.view(player), false, false);
    }

    static void open(ServerPlayer player) {
        Peer peer = actionPeer(player);
        if (peer != null) send(player, peer, SpellBook.view(player), true, true);
    }

    private static void request(ServerPlayer player) {
        Peer peer = limitedPeer(player);
        if (peer != null) send(player, peer, SpellBook.view(player), false, true);
    }

    private static void equip(ServerPlayer player, Equip packet) {
        Peer peer = actionPeer(player);
        if (peer == null || !SpellBook.holdingBook(player) || packet.page < 0 || packet.page >= BookProfile.MAX_PAGES
                || packet.slot < 0 || packet.slot >= BookProfile.SLOTS_PER_PAGE) return;
        var view = SpellBook.view(player);
        view.profile().equip(packet.page, packet.slot, packet.spell, view.pageCount(), view.known());
        send(player, peer, view, false, false);
    }

    private static void page(ServerPlayer player, Page packet) {
        Peer peer = actionPeer(player);
        if (peer == null || packet.page < -1 || packet.page >= BookProfile.MAX_PAGES) return;
        var view = SpellBook.view(player);
        view.profile().select(packet.page, view.pageCount());
        send(player, peer, view, false, false);
    }

    private static Peer actionPeer(ServerPlayer player) {
        return player.isAlive() && !player.isSpectator() ? limitedPeer(player) : null;
    }

    private static Peer limitedPeer(ServerPlayer player) {
        Peer peer = peer(player);
        return peer != null && peer.budget.take(player.level().getServer().getTickCount()) ? peer : null;
    }

    private static Peer peer(ServerPlayer player) {
        if (player.connection == null || player.hasDisconnected() || !ServerPlayNetworking.canSend(player, Snapshot.TYPE)) return null;
        return PEERS.computeIfAbsent(player.connection, ignored -> new Peer(player.level().getServer().getTickCount()));
    }

    private static void send(ServerPlayer player, Peer peer, SpellBook.View view, boolean open, boolean force) {
        Snapshot state = view.snapshot(false);
        if (!force && state.equals(peer.last)) return;
        ServerPlayNetworking.send(player, open ? new Snapshot(state.known, state.activePage, state.pageCount, state.slots, true) : state);
        peer.last = state;
    }

    private static final class Peer {
        final Budget budget;
        Snapshot last;
        Peer(int tick) { budget = new Budget(tick); }
    }

    static final class Budget {
        private static final int BURST = 8;
        private static final int REFILL_TICKS = 3;
        private int tokens = BURST;
        private int lastRefill;

        Budget(int tick) { lastRefill = tick; }

        boolean take(int tick) {
            int elapsed = tick - lastRefill;
            if (elapsed >= REFILL_TICKS) {
                int refill = elapsed / REFILL_TICKS;
                tokens = Math.min(BURST, tokens + refill);
                lastRefill += REFILL_TICKS * refill;
            }
            if (tokens == 0) return false;
            tokens--;
            return true;
        }
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> type(String path) {
        return new CustomPacketPayload.Type<>(Arcana.id(path));
    }

    public record Snapshot(List<String> known, int activePage, int pageCount, List<String> slots, boolean open)
            implements CustomPacketPayload {
        public static final Type<Snapshot> TYPE = BookNet.type("book_snapshot");
        static final StreamCodec<FriendlyByteBuf, Snapshot> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.known.size());
            for (String spell : p.known) buf.writeUtf(spell, BookProfile.MAX_ID_LENGTH);
            buf.writeVarInt(p.activePage);
            buf.writeVarInt(p.pageCount);
            for (String spell : p.slots) buf.writeUtf(spell, BookProfile.MAX_ID_LENGTH);
            buf.writeBoolean(p.open);
        }, buf -> {
            int count = buf.readVarInt();
            if (count < 0 || count > MAX_KNOWN) throw new IllegalArgumentException("Invalid known spell count: " + count);
            var known = readSpells(buf, count);
            int activePage = buf.readVarInt();
            int pageCount = buf.readVarInt();
            checkPage(activePage, pageCount);
            var slots = readSpells(buf, pageCount * BookProfile.SLOTS_PER_PAGE);
            return new Snapshot(known, activePage, pageCount, slots, buf.readBoolean());
        });

        public Snapshot {
            checkPage(activePage, pageCount);
            if (known.size() > MAX_KNOWN || slots.size() != pageCount * BookProfile.SLOTS_PER_PAGE)
                throw new IllegalArgumentException("Invalid spellbook snapshot size");
            known = List.copyOf(known);
            slots = List.copyOf(slots);
        }

        private static void checkPage(int activePage, int pageCount) {
            if (!BookProfile.validPageCount(pageCount) || activePage < 0 || activePage >= pageCount)
                throw new IllegalArgumentException("Invalid spellbook active page or page count");
        }

        private static List<String> readSpells(FriendlyByteBuf buf, int length) {
            List<String> ids = new ArrayList<>(length);
            for (int i = 0; i < length; i++) ids.add(buf.readUtf(BookProfile.MAX_ID_LENGTH));
            return ids;
        }

        @Override public Type<Snapshot> type() { return TYPE; }
    }

    public record Equip(int page, int slot, String spell) implements CustomPacketPayload {
        public static final Type<Equip> TYPE = BookNet.type("book_equip");
        static final StreamCodec<FriendlyByteBuf, Equip> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.page);
            buf.writeVarInt(p.slot);
            buf.writeUtf(p.spell, BookProfile.MAX_ID_LENGTH);
        }, buf -> new Equip(buf.readVarInt(), buf.readVarInt(), buf.readUtf(BookProfile.MAX_ID_LENGTH)));
        @Override public Type<Equip> type() { return TYPE; }
    }

    public record Page(int page) implements CustomPacketPayload {
        public static final Type<Page> TYPE = BookNet.type("book_page");
        static final StreamCodec<FriendlyByteBuf, Page> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeVarInt(p.page), buf -> new Page(buf.readVarInt()));
        @Override public Type<Page> type() { return TYPE; }
    }

    public record Request() implements CustomPacketPayload {
        public static final Type<Request> TYPE = BookNet.type("book_request");
        static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.unit(new Request());
        @Override public Type<Request> type() { return TYPE; }
    }
}
