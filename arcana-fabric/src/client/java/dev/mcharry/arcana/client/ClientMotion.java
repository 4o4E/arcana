package dev.mcharry.arcana.client;

import java.util.HashMap;
import java.util.Map;

final class ClientMotion {
    private static final Map<Integer, Active> MOTIONS = new HashMap<>();

    private record Active(SpellMotionCatalog.Gesture gesture, int combo, int variant, int start, float partial, int duration) {
        float progress(int tick, float delta) {
            float elapsed = tick - start + delta - partial;
            return elapsed >= duration ? -1 : Math.max(0, elapsed / duration);
        }
    }

    private ClientMotion() {}

    static void receive(int entity, String id, int duration, int combo, int tick, float partial) {
        var gesture = SpellMotionCatalog.gesture(id, combo);
        if (gesture != null && duration > 0) {
            MOTIONS.put(entity, new Active(gesture, combo, -1, tick, partial, duration));
        } else if (duration <= 0) {
            MOTIONS.remove(entity);
        }
    }

    static void receiveFinisher(int entity, int duration, int variant, int tick, float partial) {
        if (!SpellMotionCatalog.isFinisherVariant(variant)) return;
        if (duration == SpellMotionCatalog.FINISHER_TICKS) {
            MOTIONS.put(entity, new Active(null, 3, variant, tick, partial, duration));
        } else if (duration == 0) {
            MOTIONS.computeIfPresent(entity, (key, active) -> active.variant() == variant ? null : active);
        }
    }

    static void clear() { MOTIONS.clear(); }

    static void expire(int tick) {
        MOTIONS.values().removeIf(active -> tick - active.start() > active.duration());
    }

    static float progress(int entity, int tick, float partial) {
        Active active = MOTIONS.get(entity);
        return active == null ? -1 : active.progress(tick, partial);
    }

    static SpellMotionCatalog.Pose sample(int entity, int tick, float partial) {
        Active active = MOTIONS.get(entity);
        if (active == null) return null;
        float t = active.progress(tick, partial);
        if (t < 0) return null;
        return active.variant() < 0 ? active.gesture().sample(t) : SpellMotionCatalog.sampleFinisherHand(active.variant(), t);
    }

    static SpellMotionCatalog.AvatarPose sampleThird(int entity, int tick, float partial) {
        Active active = MOTIONS.get(entity);
        if (active == null) return null;
        float t = active.progress(tick, partial);
        if (t < 0) return null;
        return active.variant() < 0 ? SpellMotionCatalog.sampleThird(active.gesture(), active.combo(), t)
                : SpellMotionCatalog.sampleFinisherThird(active.variant(), t);
    }
}
