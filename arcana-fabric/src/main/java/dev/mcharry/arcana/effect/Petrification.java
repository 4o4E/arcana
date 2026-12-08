package dev.mcharry.arcana.effect;

import net.minecraft.world.entity.LivingEntity;

/** Synced visual progress. Zero is free, positive values rise from feet to head. */
public interface Petrification {
    int ANIMATION_TICKS = 24;

    int arcana$stoneProgress();
    void arcana$stoneProgress(int progress);

    static int progress(LivingEntity entity) {
        return ((Petrification) entity).arcana$stoneProgress();
    }

    static void set(LivingEntity entity, int progress) {
        ((Petrification) entity).arcana$stoneProgress(progress);
    }
}
