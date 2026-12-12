package dev.mcharry.arcana.effect;

import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.entity.Dementor;
import dev.mcharry.arcana.net.ArcanaNet;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.effect.MobEffects;

/** The crowd increases visual pressure, while the passive drain is shared per victim. */
public final class DementorAura {
    private static final double RANGE = 7;

    private DementorAura() {}

    public static void init() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            int tick = server.getTickCount();
            if (tick % 10 != 0) return;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                float pressure = pressure(player);
                // A client with no fresh nonzero update fades automatically.
                if (pressure == 0) continue;
                ArcanaNet.dread(player, pressure);
                if (tick % 20 != 0) continue;
                SpellEffects.potion(player, MobEffects.WEAKNESS, 50, 0);
                player.setTicksFrozen(Math.max(90, player.getTicksFrozen()));
                Combat.drainMana(player, 3);
                if (tick % 40 == 0) player.playSound(SoundEvents.WARDEN_HEARTBEAT, .62f, .64f);
            }
        });
    }

    static float pressure(ServerPlayer player) {
        if (!SpellEffects.valid(player) || player.isCreative()) return 0;
        var level = player.level();
        double nearest = RANGE;
        int count = 0;
        for (Dementor target : level.getEntitiesOfClass(Dementor.class, player.getBoundingBox().inflate(RANGE), Dementor::emitsDread)) {
            double distance = target.distanceTo(player);
            if (distance >= RANGE || !target.hasLineOfSight(player)) continue;
            nearest = Math.min(distance, nearest);
            count++;
        }
        return count == 0 ? 0 : (float) Math.min(1, .13 + .71 * (1 - nearest / RANGE) + (count - 1) * .068);
    }
}
