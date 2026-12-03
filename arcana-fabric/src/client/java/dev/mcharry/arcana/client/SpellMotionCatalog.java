package dev.mcharry.arcana.client;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Legacy first-person and spell gestures, plus independent third-person basic attacks. */
public final class SpellMotionCatalog {
    public record Spell(String id, int color, Gesture gesture) {
        public String translationKey() { return "key.arcana_client.spell." + id; }
    }

    /** Right-hand coordinates; the renderers mirror lateral, yaw and roll for a left hand. */
    public record Pose(float pitch, float yaw, float roll, float lateral, float rise, float forward) {
        static final Pose IDLE = new Pose(0, 0, 0, 0, 0, 0);

        Pose blend(Pose target, float t) {
            return new Pose(mix(pitch, target.pitch, t), mix(yaw, target.yaw, t), mix(roll, target.roll, t),
                    mix(lateral, target.lateral, t), mix(rise, target.rise, t), mix(forward, target.forward, t));
        }

        Pose mirrored() { return new Pose(pitch, -yaw, -roll, -lateral, rise, forward); }

        private static float mix(float a, float b, float t) { return a + (b - a) * t; }
    }

    public record Gesture(Pose prepare, Pose strike, Pose follow, float release, float settle) {
        Pose sample(float t) {
            t = Math.clamp(t, 0, 1);
            float windup = release * .61f;
            if (t < windup) return Pose.IDLE.blend(prepare, smooth(t / windup));
            if (t < release) return prepare.blend(strike, smooth((t - windup) / (release - windup)));
            if (t < settle) return strike.blend(follow, smooth((t - release) / (settle - release)));
            return follow.blend(Pose.IDLE, smooth((t - settle) / (1 - settle)));
        }

        private static float smooth(float t) { return t * t * (3 - 2 * t); }
    }

    /** Euler degrees for a body or support-arm joint, in canonical right-hand posing. */
    public record Joint(float pitch, float yaw, float roll) {
        private static final Joint IDLE = new Joint(0, 0, 0);

        private Joint blend(Joint next, float t) {
            return new Joint(Pose.mix(pitch, next.pitch, t), Pose.mix(yaw, next.yaw, t), Pose.mix(roll, next.roll, t));
        }

        private Joint mirrored() { return new Joint(pitch, -yaw, -roll); }
    }

    /** A zero wandBlend means the old additive arm pose; rootYaw rotates the whole rendered avatar. */
    public record AvatarPose(Pose wand, Joint support, Joint torso, float wandBlend, float rootYaw) {
        private static final AvatarPose IDLE = legacy(Pose.IDLE);

        public AvatarPose(Pose wand, Joint support, Joint torso, float wandBlend) {
            this(wand, support, torso, wandBlend, 0);
        }

        static AvatarPose legacy(Pose wand) { return new AvatarPose(wand, Joint.IDLE, Joint.IDLE, 0); }

        public AvatarPose mirrored() {
            return new AvatarPose(wand.mirrored(), support.mirrored(), torso.mirrored(), wandBlend, -rootYaw);
        }

        private AvatarPose blend(AvatarPose next, float t) {
            return new AvatarPose(wand.blend(next.wand, t), support.blend(next.support, t), torso.blend(next.torso, t),
                    Pose.mix(wandBlend, next.wandBlend, t), Pose.mix(rootYaw, next.rootYaw, t));
        }
    }

    private record Frame(float time, AvatarPose pose) {}

    private record AvatarTrack(Frame... frames) {
        AvatarPose sample(float t) {
            if (t <= 0 || t >= 1) return AvatarPose.IDLE;
            for (int i = 1; i < frames.length; i++) {
                Frame next = frames[i];
                if (t <= next.time()) {
                    Frame previous = frames[i - 1];
                    if (previous.pose() == next.pose()) return next.pose(); // exact, editable hold
                    return previous.pose().blend(next.pose(), Gesture.smooth((t - previous.time()) / (next.time() - previous.time())));
                }
            }
            return AvatarPose.IDLE;
        }
    }

    private enum Path { THRUST, SLASH, LIFT, DROP, GUARD, FLICK, LOOP, DRAW, POINT }

    public static final Map<String, Spell> SPELLS;
    private static final Gesture[] BASICS = {
            // An upward cut, a reverse sweep, a short thrust, and an overhead finish.
            new Gesture(pose(22, 32, -34, .09f, -.08f, -.02f), pose(-70, -36, 43, -.12f, .12f, .14f),
                    pose(-51, -27, 28, -.09f, .07f, .06f), .49f, .67f),
            new Gesture(pose(-26, -42, 39, -.12f, .03f, -.04f), pose(-35, 56, -49, .15f, .02f, .16f),
                    pose(-23, 40, -32, .11f, -.02f, .05f), .47f, .70f),
            new Gesture(pose(9, 5, 13, .02f, -.04f, -.17f), pose(-72, -5, -6, -.02f, .02f, .39f),
                    pose(-60, 1, 0, 0, .01f, .18f), .43f, .66f),
            new Gesture(pose(-112, 14, -23, .04f, .21f, -.14f), pose(-12, -13, 24, -.05f, -.13f, .29f),
                    pose(14, -11, 19, -.02f, -.15f, .10f), .56f, .77f)
    };

    // Full third-person tracks. Each starts and finishes at vanilla, even when no other combo follows.
    // Coordinates: pitch down->up is decreasing; positive yaw turns the right arm outward.
    private static final AvatarPose CUT_HIGH = key(-114, -54, 19,  -22, 9, -20,   4, -21, 3);
    private static final AvatarPose SWEEP_WIDE = key(-54, 55, 11,  -18, -11, -16,   2, 22, -3);
    // The wand already points forward relative to a lowered arm in the legacy grip.
    // Locking the arm at -90 degrees would end a jab with the tip pointing up.
    private static final AvatarPose POINT_HELD = key(-39, 6, 1,  -17, -5, -9,   7, -4, 0);
    private static final AvatarPose OVERHEAD = key(-157, 11, 7,  -36, 4, -20,   -8, 13, -3);
    private static final AvatarPose DROP_LOW = key(-43, -21, -16,  -24, 7, -20,   9, -13, 4);

    private static final AvatarTrack[] AVATAR_BASICS = {
        // 0: low outside chamber -> diagonal cut across and up -> high stop -> lower.
        track(frame(.25f, key(-34, 41, 21,  -17, -6, -13,   -4, 19, -3)),
              frame(.59f, CUT_HIGH), frame(.72f, CUT_HIGH),
              frame(.86f, key(-73, -23, 6,  -16, 5, -9,   1, -8, 1))),
        // 1: pull across the chest -> almost level reverse sweep -> wide stop -> return.
        track(frame(.29f, key(-56, -49, -13,  -26, 10, -17,   -2, -21, 3)),
              frame(.56f, SWEEP_WIDE), frame(.70f, SWEEP_WIDE),
              frame(.86f, key(-42, 28, 8,  -12, -5, -9,   1, 9, -1))),
        // 2: compact windup -> straight central jab, with a forward weight shift and a clear aim hold.
        track(frame(.32f, key(-78, 24, 11,  -21, 5, -10,   -7, 11, -2)),
              frame(.45f, POINT_HELD), frame(.66f, POINT_HELD),
              frame(.82f, key(-52, 6, 4,  -13, 3, -7,   3, 3, 0))),
        // 3: raise nearly overhead -> pause at the apex -> descending finish -> low stop.
        track(frame(.37f, OVERHEAD), frame(.46f, OVERHEAD),
              frame(.69f, DROP_LOW), frame(.81f, DROP_LOW),
              frame(.91f, key(-30, -11, -8,  -14, 4, -11,   4, -6, 2)))
    };

    static final int SPIN = 0;
    static final int CIRCLE = 1;
    static final int FINISHER_TICKS = 8;
    private static final float FINISHER_RELEASE = .75f; // t+6 on the eight-tick server action.
    private static final float CIRCLE_START = .08f;
    private static final float CIRCLE_END = .64f;
    private static final Gesture SPIN_HAND = new Gesture(pose(-32, -49, 36, -.22f, -.05f, -.14f),
            pose(-57, 3, -7, .01f, .04f, .35f), pose(-38, 6, -15, .06f, .01f, .13f), FINISHER_RELEASE, .88f);
    private static final Pose CIRCLE_STRIKE = pose(-57, -2, 5, -.02f, .04f, .35f);
    private static final AvatarTrack SPIN_AVATAR = track(
            frame(.19f, key(-56, -46, -12,  -28, 18, -27,  -6, -19, 7)),
            frame(.46f, key(-56, -35, -9,   -24, 13, -30,  -4, -10, 6)),
            frame(.63f, key(-49, 26, 17,   -32, -8, -22,   2, 11, -4)),
            frame(FINISHER_RELEASE, POINT_HELD), frame(.83f, POINT_HELD));

    static {
        Map<String, Spell> spells = new LinkedHashMap<>();
        // Path shape, release pitch/yaw/roll (degrees), projection and release time.
        add(spells, "avada_kedavra",     0x44FF59, Path.SLASH,  -78, -28,  37, .34f, .54f);
        add(spells, "crucio",           0xBB1E45, Path.POINT,  -71,   7, -11, .29f, .44f);
        add(spells, "imperio",          0xBE96FA, Path.LOOP,   -59, -18,  35, .20f, .56f);
        add(spells, "stupefy",          0xFA3737, Path.THRUST, -80,  -4,   8, .36f, .41f);
        add(spells, "petrificus_totalus",0xA0B7FB, Path.DROP,  -35,   3, -26, .24f, .51f);
        add(spells, "reducto",          0xF2C654, Path.THRUST, -70,  15,  19, .41f, .55f);
        add(spells, "diffindo",         0xE2F5FF, Path.SLASH,  -38,  50, -51, .16f, .37f);
        add(spells, "confringo",        0xFF731C, Path.DROP,   -58, -23,  32, .42f, .53f);
        add(spells, "levicorpus",       0x856DFF, Path.LIFT,   -99, -16,  24, .24f, .46f);
        add(spells, "liberacorpus",     0xAFE6E7, Path.DROP,   -18,  18,  28, .10f, .45f);
        add(spells, "sectumsempra",     0xB73555, Path.SLASH,  -21, -57,  57, .27f, .49f);
        add(spells, "rictusempra",      0xEFA7F5, Path.FLICK,  -44,  31, -44, .12f, .39f);
        add(spells, "expelliarmus",     0xFD4748, Path.SLASH,  -63,  42,  23, .33f, .47f);
        add(spells, "protego",          0x54AFFF, Path.GUARD,  -68, -34, -51, .08f, .40f);
        add(spells, "expecto_patronum", 0xF4F8FF, Path.LOOP,   -91,  12,  31, .38f, .59f);
        add(spells, "impedimenta",      0x25DDB5, Path.POINT,  -65, -14,  16, .23f, .40f);
        add(spells, "fidelius_charm",   0x6D5BD0, Path.GUARD,  -49,  34,  44, .02f, .56f);
        add(spells, "protego_totalum",  0x39CBFF, Path.GUARD, -101, -17, -62, .16f, .58f);
        add(spells, "alohomora",        0xEAC788, Path.LOOP,   -44,  26, -55, .12f, .48f);
        add(spells, "lumos",            0xFFF1AD, Path.LIFT,  -112,   4,  -9, .06f, .42f);
        add(spells, "nox",              0x5E6079, Path.FLICK,  -15, -23,  51, .03f, .37f);
        add(spells, "accio",            0x93CFFF, Path.DRAW,   -65, -21,  35, .21f, .45f);
        add(spells, "wingardium_leviosa",0x86CEE8,Path.LIFT,  -104,  25, -34, .18f, .57f);
        add(spells, "reparo",           0xE6D178, Path.LOOP,   -48, -23,  45, .23f, .54f);
        add(spells, "scourgify",        0x92D9FF, Path.SLASH,  -39,  36, -41, .09f, .48f);
        add(spells, "aguamenti",        0x41B0FD, Path.POINT,  -56,  11,  -8, .28f, .51f);
        add(spells, "incendio",         0xFF8B33, Path.LIFT,   -85,  33,  49, .36f, .49f);
        add(spells, "legilimens",       0xC18FE0, Path.POINT,  -94, -11,  24, .26f, .56f);
        add(spells, "occlumency",       0x9684E7, Path.GUARD,  -95,  39,  34, .04f, .45f);
        add(spells, "obliviate",        0xCBC8E9, Path.LOOP,   -73, -37, -45, .25f, .55f);
        add(spells, "homenum_revelio",  0xF5D66C, Path.SLASH,  -61,  61, -30, .26f, .56f);
        add(spells, "specialis_revelio",0xE1DF7B, Path.FLICK,  -63,  33, -16, .18f, .47f);
        add(spells, "engorgio",         0xFCA579, Path.LIFT,   -84, -27, -22, .35f, .58f);
        add(spells, "reducio",          0x8DB8FF, Path.DRAW,   -52,  18, -39, .25f, .51f);
        add(spells, "diminuendo",       0x8AB9E4, Path.FLICK,  -32, -29,  25, .17f, .41f);
        add(spells, "avifors",          0xDAFBFF, Path.LIFT,  -115,  34, -43, .16f, .48f);
        add(spells, "draconifors",      0xD95043, Path.LOOP,   -80, -44,  59, .38f, .62f);
        add(spells, "ducklifors",       0xFFE570, Path.FLICK,  -41,  21,  59, .15f, .43f);
        add(spells, "animagus",         0xF2A65E, Path.GUARD,  -52, -46, -30, -.10f,.57f);
        add(spells, "arania_exumai",    0xA9FCF0, Path.THRUST, -54, -26,  37, .38f, .45f);
        add(spells, "cistem_aperio",    0xD9B485, Path.DROP,   -30,  21, -41, .29f, .48f);
        add(spells, "periculum",        0xFF2626, Path.LIFT,  -123, -11,  32, .26f, .46f);
        add(spells, "flipendo",         0x4AF6E4, Path.SLASH,  -67, -45, -48, .36f, .51f);
        add(spells, "accio_broom",      0xE7B16C, Path.DRAW,   -88,  28,  19, .37f, .57f);
        SPELLS = Collections.unmodifiableMap(spells);
    }

    private SpellMotionCatalog() {}

    static Gesture gesture(String id, int combo) {
        if (combo >= 0) return combo < BASICS.length ? BASICS[combo] : null;
        if (combo != -1) return null;
        Spell spell = SPELLS.get(id);
        return spell == null ? null : spell.gesture();
    }

    static AvatarPose sampleThird(Gesture gesture, int combo, float t) {
        return combo < 0 ? AvatarPose.legacy(gesture.sample(t)) : AVATAR_BASICS[combo].sample(t);
    }

    static boolean isFinisherVariant(int variant) { return variant == SPIN || variant == CIRCLE; }

    static Pose sampleFinisherHand(int variant, float t) {
        if (variant == SPIN) return SPIN_HAND.sample(t);
        if (t <= 0 || t >= 1) return Pose.IDLE;
        if (t < CIRCLE_START) return Pose.IDLE.blend(circleHand(0), Gesture.smooth(t / CIRCLE_START));
        if (t < CIRCLE_END) return circleHand(circleAngle(t));
        if (t < FINISHER_RELEASE) return circleHand(0).blend(CIRCLE_STRIKE, easeBetween(t, CIRCLE_END, FINISHER_RELEASE));
        return CIRCLE_STRIKE.blend(Pose.IDLE, easeBetween(t, FINISHER_RELEASE, 1));
    }

    static AvatarPose sampleFinisherThird(int variant, float t) {
        if (variant == SPIN) {
            AvatarPose pose = SPIN_AVATAR.sample(t);
            // Unwrapped by design: interpolate a full revolution instead of the shortest route to 360 == 0.
            float yaw = 360 * Gesture.smooth(Math.clamp(t / FINISHER_RELEASE, 0, 1));
            return new AvatarPose(pose.wand(), pose.support(), pose.torso(), pose.wandBlend(), yaw);
        }
        if (t <= 0 || t >= 1) return AvatarPose.IDLE;
        if (t < CIRCLE_START) return AvatarPose.IDLE.blend(circleAvatar(0), Gesture.smooth(t / CIRCLE_START));
        if (t < CIRCLE_END) return circleAvatar(circleAngle(t));
        if (t < FINISHER_RELEASE) return circleAvatar(0).blend(POINT_HELD, easeBetween(t, CIRCLE_END, FINISHER_RELEASE));
        if (t <= .83f) return POINT_HELD;
        return POINT_HELD.blend(AvatarPose.IDLE, easeBetween(t, .83f, 1));
    }

    private static float easeBetween(float t, float start, float end) { return Gesture.smooth((t - start) / (end - start)); }

    private static double circleAngle(float t) { return (t - CIRCLE_START) / (CIRCLE_END - CIRCLE_START) * Math.TAU; }

    private static Pose circleHand(double angle) {
        float x = (float) Math.cos(angle), y = (float) Math.sin(angle);
        return pose(-46 - 22 * y, 40 * x, -24 * y + 10 * x, .18f * x, .14f * y, .08f);
    }

    private static AvatarPose circleAvatar(double angle) {
        float x = (float) Math.cos(angle), y = (float) Math.sin(angle);
        return key(-64 - 36 * y, 48 * x, -17 * y + 6 * x,
                -27 + 5 * y, -9 * x, -20,  1 - 4 * y, 7 * x, -4 * x);
    }

    private static AvatarPose key(float wandPitch, float wandYaw, float wandRoll,
                                  float supportPitch, float supportYaw, float supportRoll,
                                  float torsoPitch, float torsoYaw, float torsoRoll) {
        return new AvatarPose(pose(wandPitch, wandYaw, wandRoll, 0, 0, 0),
                new Joint(supportPitch, supportYaw, supportRoll), new Joint(torsoPitch, torsoYaw, torsoRoll), 1);
    }

    private static Frame frame(float time, AvatarPose pose) { return new Frame(time, pose); }

    private static AvatarTrack track(Frame... keys) {
        var frames = new Frame[keys.length + 2];
        frames[0] = frame(0, AvatarPose.IDLE);
        for (int i = 0; i < keys.length; i++) {
            if (!(keys[i].time() > frames[i].time() && keys[i].time() < 1)) {
                throw new IllegalArgumentException("Avatar track keys must be in normalized time order");
            }
            frames[i + 1] = keys[i];
        }
        frames[frames.length - 1] = frame(1, AvatarPose.IDLE);
        return new AvatarTrack(frames);
    }

    private static Pose pose(float x, float y, float z, float lateral, float rise, float forward) {
        return new Pose(x, y, z, lateral, rise, forward);
    }

    private static void add(Map<String, Spell> spells, String id, int color, Path path,
                            float x, float y, float z, float reach, float release) {
        float side = Math.clamp(y / 240, -.20f, .20f);
        float sign = y < 0 ? -1 : 1;
        Pose strike = pose(x, y, z, side, (-x - 58) / 290, reach);
        Pose prepare = switch (path) {
            case THRUST -> pose(10, -y * .38f, -z * .42f, -.03f, -.06f, -.17f);
            case SLASH -> pose(x * -.27f, -y * .94f, -z * .72f, -side, -.07f, -.07f);
            case LIFT -> pose(19, -y * .55f, -z * .46f, -side * .45f, -.10f, -.06f);
            case DROP -> pose(-106, y * -.57f, z * -.66f, -.04f, .18f, -.08f);
            case GUARD -> pose(-25, -sign * 42, z * -.58f, -.13f, -.04f, -.13f);
            case FLICK -> pose(-17, y * -.35f, -z * .88f, -.03f, -.04f, -.02f);
            case LOOP -> pose(-64, -y * .70f - sign * 14, -z * .91f, -side, .16f, -.03f);
            case DRAW -> pose(-76, y * -.49f, -z * .55f, -side, .02f, .16f);
            case POINT -> pose(-24, -y * .42f, z * -.48f, .06f, -.05f, -.11f);
        };
        Pose follow = switch (path) {
            case THRUST -> pose(x * .63f, y * .55f, z * .42f, side * .55f, -.02f, reach * .40f);
            case SLASH -> pose(x * .71f, y * 1.06f, z * .88f, side, -.04f, reach * .43f);
            case LIFT -> pose(x * .82f, y * .69f, z * .43f, side * .78f, .13f, reach * .41f);
            case DROP -> pose(x + 24, y * .72f, z * .78f, side * .74f, -.13f, reach * .45f);
            case GUARD -> pose(x * .89f, y * .72f, z * .84f, side * .59f, .04f, reach * .78f);
            case FLICK -> pose(x * .57f, y * -.23f, z * -.38f, -.02f, -.03f, reach * .42f);
            case LOOP -> pose(x * .67f, y * .56f + sign * 19, z * -.47f, side * .80f, .05f, reach * .46f);
            case DRAW -> pose(x * .44f, y * 1.20f, z * .80f, side, .01f, -.19f);
            case POINT -> pose(x * .94f, y * .84f, z * .75f, side * .78f, .01f, reach * .78f);
        };
        float settle = release + (path == Path.POINT || path == Path.GUARD ? .25f : .18f);
        if (spells.put(id, new Spell(id, color, new Gesture(prepare, strike, follow, release, settle))) != null) {
            throw new IllegalStateException("Duplicate gesture: " + id);
        }
    }
}
