package dev.mcharry.arcana.net;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.effect.StoneDebris;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

public final class ArcanaNet {
    private static final int MAX_ID = 64;
    private static final int MAX_SPELLS = 128;

    private ArcanaNet() {}

    public static void init() {
        PossessionNet.init();
        var incoming = PayloadTypeRegistry.serverboundPlay();
        incoming.register(Cast.TYPE, Cast.CODEC);
        incoming.register(Basic.TYPE, Basic.CODEC);
        incoming.register(Input.TYPE, Input.CODEC);
        incoming.register(Focus.TYPE, Focus.CODEC);
        incoming.register(RequestState.TYPE, RequestState.CODEC);
        var outgoing = PayloadTypeRegistry.clientboundPlay();
        outgoing.register(State.TYPE, State.CODEC);
        outgoing.register(Qte.TYPE, Qte.CODEC);
        outgoing.register(QteClock.TYPE, QteClock.CODEC);
        outgoing.register(Motion.TYPE, Motion.CODEC);
        outgoing.register(FinisherMotion.TYPE, FinisherMotion.CODEC);
        outgoing.register(StoneShatter.TYPE, StoneShatter.CODEC);
        outgoing.register(Dread.TYPE, Dread.CODEC);

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> Combat.sync(handler.player));
        ServerPlayNetworking.registerGlobalReceiver(Cast.TYPE, (p, c) -> Combat.cast(c.player(), p.spell));
        ServerPlayNetworking.registerGlobalReceiver(Basic.TYPE, (p, c) -> Combat.basic(c.player()));
        ServerPlayNetworking.registerGlobalReceiver(Input.TYPE, (p, c) -> {
            if (p.round >= 0 && p.key >= 0 && p.key < 4 && p.sequence > 0) {
                Combat.qte(c.player(), p.match, p.round, p.key, p.sequence, p.down);
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(Focus.TYPE, (p, c) -> {
            if (p.action >= 0 && p.action <= Focus.HEARTBEAT) Combat.focus(c.player(), p.action);
        });
        ServerPlayNetworking.registerGlobalReceiver(RequestState.TYPE, (p, c) -> Combat.sync(c.player()));
    }

    public static void state(ServerPlayer player, List<String> unlocked, double mana, double maxMana) {
        send(player, new State(List.copyOf(unlocked), mana, maxMana));
    }

    public static void dread(ServerPlayer player, float pressure) { send(player, new Dread(pressure)); }

    public static void qte(ServerPlayer player, long match, int round, int key, int window, float progress, boolean active) {
        send(player, new Qte(match, round, key, window, progress, active));
    }

    public static void qteClock(ServerPlayer player, long match, int round, long remainingNanos) {
        send(player, new QteClock(match, round, remainingNanos));
    }

    public static void motion(LivingEntity caster, String id, int ticks, int combo) {
        broadcastMotion(caster, new Motion(caster.getId(), id, ticks, combo), null);
    }

    public static void finisherMotion(LivingEntity caster, int ticks, int variant) {
        broadcastMotion(caster, new Motion(caster.getId(), "basic", ticks, 3),
                new FinisherMotion(caster.getId(), ticks, variant));
    }

    private static void broadcastMotion(LivingEntity caster, Motion fallback, FinisherMotion finisher) {
        if (!(caster.level() instanceof ServerLevel)) return;
        for (ServerPlayer viewer : PlayerLookup.tracking(caster)) {
            if (viewer != caster) sendMotion(viewer, fallback, finisher);
        }
        if (caster instanceof ServerPlayer player && !player.hasDisconnected()) sendMotion(player, fallback, finisher);
    }

    private static void sendMotion(ServerPlayer viewer, Motion fallback, FinisherMotion finisher) {
        if (finisher != null && ServerPlayNetworking.canSend(viewer, FinisherMotion.TYPE)) {
            ServerPlayNetworking.send(viewer, finisher);
        } else send(viewer, fallback);
    }

    private static void send(ServerPlayer player, CustomPacketPayload packet) {
        if (ServerPlayNetworking.canSend(player, packet.type())) ServerPlayNetworking.send(player, packet);
    }

    public static void stoneShatter(LivingEntity statue, Vec3 feet, StoneDebris size, long seed) {
        var packet = new StoneShatter(feet, size, seed);
        for (ServerPlayer viewer : PlayerLookup.tracking(statue)) {
            if (viewer != statue) send(viewer, packet);
        }
        if (statue instanceof ServerPlayer player && !player.hasDisconnected()) send(player, packet);
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> type(String path) {
        return new CustomPacketPayload.Type<>(Arcana.id(path));
    }

    public record Cast(String spell) implements CustomPacketPayload {
        public static final Type<Cast> TYPE = ArcanaNet.type("cast");
        private static final StreamCodec<FriendlyByteBuf, Cast> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeUtf(p.spell, MAX_ID), buf -> new Cast(buf.readUtf(MAX_ID)));
        @Override public Type<Cast> type() { return TYPE; }
    }

    public record Basic() implements CustomPacketPayload {
        public static final Type<Basic> TYPE = ArcanaNet.type("basic");
        private static final StreamCodec<FriendlyByteBuf, Basic> CODEC = StreamCodec.unit(new Basic());
        @Override public Type<Basic> type() { return TYPE; }
    }

    public record Input(long match, int round, int key, long sequence, boolean down) implements CustomPacketPayload {
        public static final Type<Input> TYPE = ArcanaNet.type("qte_input");
        private static final StreamCodec<FriendlyByteBuf, Input> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeLong(p.match);
            buf.writeVarInt(p.round);
            buf.writeByte(p.key);
            buf.writeVarLong(p.sequence);
            buf.writeBoolean(p.down);
        }, buf -> new Input(buf.readLong(), buf.readVarInt(), buf.readByte(), buf.readVarLong(), buf.readBoolean()));
        @Override public Type<Input> type() { return TYPE; }
    }

    public record Focus(int action) implements CustomPacketPayload {
        public static final int HEARTBEAT = 4;
        public static final Type<Focus> TYPE = ArcanaNet.type("focus");
        private static final StreamCodec<FriendlyByteBuf, Focus> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeByte(p.action), buf -> new Focus(buf.readByte()));
        @Override public Type<Focus> type() { return TYPE; }
    }

    public record RequestState() implements CustomPacketPayload {
        public static final Type<RequestState> TYPE = ArcanaNet.type("request_state");
        private static final StreamCodec<FriendlyByteBuf, RequestState> CODEC = StreamCodec.unit(new RequestState());
        @Override public Type<RequestState> type() { return TYPE; }
    }

    public record Dread(float pressure) implements CustomPacketPayload {
        public static final Type<Dread> TYPE = ArcanaNet.type("dementor_dread");
        private static final StreamCodec<FriendlyByteBuf, Dread> CODEC = StreamCodec.of(
                (buf, packet) -> buf.writeFloat(packet.pressure), buf -> new Dread(buf.readFloat()));
        @Override public Type<Dread> type() { return TYPE; }
    }

    public record State(List<String> unlocked, double mana, double maxMana) implements CustomPacketPayload {
        public static final Type<State> TYPE = ArcanaNet.type("state");
        private static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.unlocked.size());
            for (String id : p.unlocked) buf.writeUtf(id, MAX_ID);
            buf.writeDouble(p.mana);
            buf.writeDouble(p.maxMana);
        }, buf -> {
            int count = buf.readVarInt();
            if (count < 0 || count > MAX_SPELLS) throw new IllegalArgumentException("Invalid spell catalog size: " + count);
            List<String> unlocked = new ArrayList<>(count);
            for (int i = 0; i < count; i++) unlocked.add(buf.readUtf(MAX_ID));
            return new State(List.copyOf(unlocked), buf.readDouble(), buf.readDouble());
        });
        @Override public Type<State> type() { return TYPE; }
    }

    public record Qte(long match, int round, int key, int window, float progress, boolean active) implements CustomPacketPayload {
        public static final Type<Qte> TYPE = ArcanaNet.type("qte");
        private static final StreamCodec<FriendlyByteBuf, Qte> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeLong(p.match);
            buf.writeVarInt(p.round);
            buf.writeByte(p.key);
            buf.writeVarInt(p.window);
            buf.writeFloat(p.progress);
            buf.writeBoolean(p.active);
        }, buf -> new Qte(buf.readLong(), buf.readVarInt(), buf.readByte(), buf.readVarInt(), buf.readFloat(), buf.readBoolean()));
        @Override public Type<Qte> type() { return TYPE; }
    }

    /** Optional companion; never changes the legacy prompt or carries a JVM-specific timestamp. */
    public record QteClock(long match, int round, long remainingNanos) implements CustomPacketPayload {
        public static final Type<QteClock> TYPE = ArcanaNet.type("qte_clock");
        private static final StreamCodec<FriendlyByteBuf, QteClock> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeLong(p.match);
            buf.writeVarInt(p.round);
            buf.writeVarLong(p.remainingNanos);
        }, buf -> new QteClock(buf.readLong(), buf.readVarInt(), buf.readVarLong()));
        @Override public Type<QteClock> type() { return TYPE; }
    }

    public record Motion(int entity, String id, int ticks, int combo) implements CustomPacketPayload {
        public static final Type<Motion> TYPE = ArcanaNet.type("motion");
        private static final StreamCodec<FriendlyByteBuf, Motion> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.entity);
            buf.writeUtf(p.id, MAX_ID);
            buf.writeVarInt(p.ticks);
            buf.writeByte(p.combo);
        }, buf -> new Motion(buf.readVarInt(), buf.readUtf(MAX_ID), buf.readVarInt(), buf.readByte()));
        @Override public Type<Motion> type() { return TYPE; }
    }

    /** Negotiated separately so old clients still receive their unchanged fourth combo gesture. */
    public record FinisherMotion(int entity, int ticks, int variant) implements CustomPacketPayload {
        public static final Type<FinisherMotion> TYPE = ArcanaNet.type("finisher_motion");
        private static final StreamCodec<FriendlyByteBuf, FinisherMotion> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.entity);
            buf.writeByte(p.ticks);
            buf.writeByte(p.variant);
        }, buf -> new FinisherMotion(buf.readVarInt(), buf.readUnsignedByte(), buf.readUnsignedByte()));
        @Override public Type<FinisherMotion> type() { return TYPE; }
    }

    public record StoneShatter(Vec3 feet, StoneDebris size, long seed) implements CustomPacketPayload {
        public static final Type<StoneShatter> TYPE = ArcanaNet.type("stone_shatter");
        private static final StreamCodec<FriendlyByteBuf, StoneShatter> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeDouble(p.feet.x);
            buf.writeDouble(p.feet.y);
            buf.writeDouble(p.feet.z);
            buf.writeFloat(p.size.width());
            buf.writeFloat(p.size.height());
            buf.writeLong(p.seed);
        }, buf -> new StoneShatter(new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()),
                new StoneDebris(buf.readFloat(), buf.readFloat()), buf.readLong()));
        @Override public Type<StoneShatter> type() { return TYPE; }
    }
}
