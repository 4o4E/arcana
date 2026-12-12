package dev.mcharry.arcana.net;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.effect.SpellEffects;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

public final class PossessionNet {
    private PossessionNet() {}

    public static void init() {
        PayloadTypeRegistry.clientboundPlay().register(View.TYPE, View.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Control.TYPE, Control.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Control.TYPE, (packet, context) ->
                SpellEffects.possessionInput(context.player(), packet));
    }

    public static void view(ServerPlayer player, long session, int target, boolean ready) {
        if (player.connection != null && !player.hasDisconnected() && ServerPlayNetworking.canSend(player, View.TYPE)) {
            ServerPlayNetworking.send(player, new View(session, target, ready));
        }
    }

    public record View(long session, int target, boolean ready) implements CustomPacketPayload {
        public static final Type<View> TYPE = new Type<>(Arcana.id("possession_view"));
        private static final StreamCodec<FriendlyByteBuf, View> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeLong(p.session);
            buf.writeVarInt(p.target);
            buf.writeBoolean(p.ready);
        }, buf -> new View(buf.readLong(), buf.readVarInt(), buf.readBoolean()));
        @Override public Type<View> type() { return TYPE; }
    }

    public record Control(long session, int buttons, float yaw, float pitch) implements CustomPacketPayload {
        public static final int FORWARD = 1, BACK = 2, LEFT = 4, RIGHT = 8, JUMP = 16, SNEAK = 32, SPRINT = 64;
        public static final int ATTACK = 128, USE = 256, EXIT = 512, HOLD_USE = 1024, ALL = 2047;
        public static final Type<Control> TYPE = new Type<>(Arcana.id("possession_control"));

        public boolean valid() {
            return (buttons & ~ALL) == 0 && Float.isFinite(yaw) && Float.isFinite(pitch);
        }
        private static final StreamCodec<FriendlyByteBuf, Control> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeLong(p.session);
            buf.writeShort(p.buttons);
            buf.writeFloat(p.yaw);
            buf.writeFloat(p.pitch);
        }, buf -> new Control(buf.readLong(), buf.readUnsignedShort(), buf.readFloat(), buf.readFloat()));
        @Override public Type<Control> type() { return TYPE; }
    }
}
