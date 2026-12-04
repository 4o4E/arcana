package dev.mcharry.arcana.combat;

import net.minecraft.server.level.ServerPlayer;

/** Establishes a full mana bar between independent takes, never during a recording. */
public final class PreviewMana {
    private PreviewMana() { }

    public static void refill(ServerPlayer player) {
        var data = CombatData.get(player.level().getServer());
        data.profile(player.getUUID()).mana = CombatData.MAX_MANA;
        data.setDirty();
        Combat.sync(player);
    }
}
