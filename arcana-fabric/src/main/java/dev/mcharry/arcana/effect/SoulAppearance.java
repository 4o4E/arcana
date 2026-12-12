package dev.mcharry.arcana.effect;

import net.minecraft.world.entity.LivingEntity;

/** Synced soul animation, followed by the lock on the possessed body. */
public interface SoulAppearance {
    int RISE_TICKS = 20;
    int CONTROLLED = -1;

    int arcana$soulPhase();
    void arcana$soulPhase(int phase);

    static int phase(LivingEntity entity) { return ((SoulAppearance) entity).arcana$soulPhase(); }
    static void set(LivingEntity entity, int phase) { ((SoulAppearance) entity).arcana$soulPhase(phase); }
}
