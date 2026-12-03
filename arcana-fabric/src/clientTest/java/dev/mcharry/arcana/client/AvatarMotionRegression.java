package dev.mcharry.arcana.client;

/** Dependency-free checks for the visual-only avatar tracks and their unchanged legacy counterpart. */
public final class AvatarMotionRegression {
    private static final float[] HOLD_START = {.59f, .56f, .45f, .69f};
    private static final float[] HOLD_END = {.72f, .70f, .66f, .81f};
    private static final float[] FP_RELEASE = {.49f, .47f, .43f, .56f};
    private static final SpellMotionCatalog.Pose[] FP_STRIKE = {
            new SpellMotionCatalog.Pose(-70, -36, 43, -.12f, .12f, .14f),
            new SpellMotionCatalog.Pose(-35, 56, -49, .15f, .02f, .16f),
            new SpellMotionCatalog.Pose(-72, -5, -6, -.02f, .02f, .39f),
            new SpellMotionCatalog.Pose(-12, -13, 24, -.05f, -.13f, .29f)
    };

    public static void main(String[] args) {
        var idle = SpellMotionCatalog.AvatarPose.legacy(SpellMotionCatalog.Pose.IDLE);
        for (int combo = 0; combo < 4; combo++) {
            var gesture = SpellMotionCatalog.gesture("basic", combo);
            check(gesture.sample(FP_RELEASE[combo]).equals(FP_STRIKE[combo]), "legacy FP release " + combo);
            check(third(combo, 0).equals(idle) && third(combo, 1).equals(idle), "full track starts and ends neutral");
            var hold = third(combo, HOLD_START[combo]);
            check(hold.equals(third(combo, (HOLD_START[combo] + HOLD_END[combo]) / 2))
                    && hold.equals(third(combo, HOLD_END[combo])), "distinct impact hold " + combo);
            check(hold.wandBlend() == 1 && hold.support().pitch() != 0 && hold.torso().yaw() != 0,
                    "main arm, counter-arm, and torso are all authored");
            var mirrored = hold.mirrored();
            check(mirrored.wand().pitch() == hold.wand().pitch() && mirrored.wand().yaw() == -hold.wand().yaw()
                    && mirrored.wand().roll() == -hold.wand().roll() && mirrored.support().yaw() == -hold.support().yaw()
                    && mirrored.torso().roll() == -hold.torso().roll() && mirrored.mirrored().equals(hold),
                    "mirror retains pitch and flips lateral axes on all joints");
            check(third(combo, .01f).wandBlend() < .02f && third(combo, .99f).wandBlend() < .04f,
                    "short fades at both ends");
        }
        check(third(0, .25f).wand().yaw() > 30 && third(0, .64f).wand().yaw() < -35
                && third(0, .64f).wand().pitch() < -110, "combo 0 cuts outside to high across");
        check(third(1, .29f).wand().yaw() < -35 && third(1, .62f).wand().yaw() > 45,
                "combo 1 reverses the sweep");
        var jab = third(2, .55f);
        check(Math.abs(jab.wand().yaw() + jab.torso().yaw()) < 5
                && jab.torso().pitch() > 0 && jab.wand().pitch() + jab.torso().pitch() > -44,
                "combo 2 holds a forward central thrust in the legacy grip");
        check(third(3, .39f).equals(third(3, .44f)) && third(3, .39f).wand().pitch() < -150
                && third(3, .75f).wand().pitch() > -55, "combo 3 stalls overhead before chopping down");

        for (var spell : SpellMotionCatalog.SPELLS.values()) {
            for (float t : new float[] {0, .2f, .5f, .8f, 1}) {
                check(SpellMotionCatalog.sampleThird(spell.gesture(), -1, t)
                        .equals(SpellMotionCatalog.AvatarPose.legacy(spell.gesture().sample(t))),
                        "third person preserves legacy cast for " + spell.id());
            }
        }

        ClientMotion.receive(8, "basic", 10, 0, 10, .5f);
        check(ClientMotion.sampleThird(8, 16, .5f).equals(third(0, .6f)), "third person follows the shared motion clock");
        check(ClientMotion.sample(8, 16, .5f).equals(SpellMotionCatalog.gesture("basic", 0).sample(.6f)), "FP path unchanged");
        check(ClientMotion.sampleThird(9, 16, .5f) == null, "motion stays scoped to the caster");
        check(ClientMotion.sampleThird(8, 20, .5f) == null, "third-person path ends at the packet deadline");
        ClientMotion.receive(8, "basic", 10, 3, 22, .25f);
        check(ClientMotion.sampleThird(8, 26, .25f).equals(third(3, .4f)), "new combo replaces the last track");
        ClientMotion.receive(8, "basic", 0, 3, 26, .5f);
        check(ClientMotion.sampleThird(8, 26, .5f) == null, "a stop clears both view paths");
        ClientMotion.clear();
        finishers(idle);
        System.out.println("Arcana avatar tracks, finishers, mirrored joints, and legacy gestures verified");
    }

    private static void finishers(SpellMotionCatalog.AvatarPose idle) {
        int spin = SpellMotionCatalog.SPIN, circle = SpellMotionCatalog.CIRCLE;
        check(finisher(spin, 0).equals(idle) && finisher(circle, 0).equals(idle), "both finishers start at idle");
        float previous = -1;
        for (int tick = 0; tick <= 6; tick++) {
            var pose = finisher(spin, tick / 8f);
            check(pose.rootYaw() > previous && pose.mirrored().rootYaw() == -pose.rootYaw(),
                    "spin turns monotonically through intermediate angles and mirrors the entire model");
            previous = pose.rootYaw();
        }
        check(previous == 360 && finisher(spin, .375f).rootYaw() == 180
                && finisher(spin, 1).wandBlend() == 0, "spin completes a full root turn at release and then recovers");
        check(finisher(circle, .08f).wand().yaw() > 40 && finisher(circle, .22f).wand().pitch() < -90
                && finisher(circle, .36f).wand().yaw() < -40 && finisher(circle, .50f).wand().pitch() > -35
                && finisher(circle, .64f).equals(finisher(circle, .08f)), "circle traces four distinct quadrants and closes");
        for (int tick = 0; tick <= 8; tick++) {
            check(finisher(circle, tick / 8f).rootYaw() == 0, "the circling arm does not turn the avatar's root");
        }
        check(finisher(spin, .75f).wand().equals(finisher(circle, .75f).wand())
                && finisher(circle, 1).equals(idle), "both aim forward at t+6 and settle by t+8");
        var circleHand = SpellMotionCatalog.sampleFinisherHand(circle, .22f);
        check(circleHand.rise() > .13f && SpellMotionCatalog.sampleFinisherHand(circle, .50f).rise() < -.13f
                && !circleHand.equals(SpellMotionCatalog.sampleFinisherHand(spin, .22f)), "first-person hand tracks are distinct");

        ClientMotion.receiveFinisher(6, 8, spin, 30, .25f);
        ClientMotion.receiveFinisher(7, 8, circle, 30, .25f);
        check(ClientMotion.sampleThird(6, 33, .25f).equals(finisher(spin, .375f))
                && ClientMotion.sampleThird(7, 33, .25f).equals(finisher(circle, .375f)), "variant travels with the individual caster");
        for (int entity : new int[] {6, 7}) {
            check(ClientMotion.progress(entity, 36, .25f) == .75f, "release uses the shared eight-tick action clock");
            check(ClientMotion.sampleThird(entity, 38, .24f) != null && ClientMotion.sample(entity, 38, .25f) == null
                    && ClientMotion.sampleThird(entity, 38, .25f) == null, "neither track overstays the eighth tick");
        }
        ClientMotion.receiveFinisher(6, 0, spin, 34, .25f);
        check(ClientMotion.sampleThird(6, 34, .25f) == null && ClientMotion.sample(6, 34, .25f) == null,
                "cancellation clears both views of the finisher only");
        ClientMotion.receive(7, "avada_kedavra", 20, -1, 38, .25f);
        ClientMotion.receiveFinisher(7, 0, circle, 38, .25f);
        ClientMotion.receiveFinisher(7, 10, spin, 38, .25f);
        ClientMotion.receiveFinisher(7, 8, 2, 38, .25f);
        check(ClientMotion.progress(7, 55, .25f) == .85f, "late stops and invalid finishers never truncate a regular cast");
        ClientMotion.clear();
    }

    private static SpellMotionCatalog.AvatarPose finisher(int variant, float t) {
        return SpellMotionCatalog.sampleFinisherThird(variant, t);
    }

    private static SpellMotionCatalog.AvatarPose third(int combo, float t) {
        return SpellMotionCatalog.sampleThird(SpellMotionCatalog.gesture("basic", combo), combo, t);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
