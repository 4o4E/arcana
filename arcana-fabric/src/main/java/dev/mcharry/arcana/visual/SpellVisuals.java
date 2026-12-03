package dev.mcharry.arcana.visual;

import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.visual.BeamDisplays.FlashRay;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.Vec3;

import static dev.mcharry.arcana.visual.BeamDisplays.Model.ARC;
import static dev.mcharry.arcana.visual.BeamDisplays.Model.BRANCH;
import static dev.mcharry.arcana.visual.BeamDisplays.Model.PULSE;
import static dev.mcharry.arcana.visual.BeamDisplays.Model.STRAND;

/** Paper Arcana's beam geometry and cues, shared by dedicated and integrated servers. */
public final class SpellVisuals {
    private static final int SILVER = 0xBFE6FF;
    private static final int AMBER = 0xFF9F47;
    private static final Map<ServerLevel, WorldFx> WORLDS = new IdentityHashMap<>();
    private static Item beamItem;

    private SpellVisuals() {}

    public static void init() {
        if (beamItem != null) return;
        var itemId = Identifier.fromNamespaceAndPath("arcana", "spell_beam");
        var key = ResourceKey.create(Registries.ITEM, itemId);
        // No creative tab registration: this item only travels inside the display entity's synchronized data.
        beamItem = Registry.register(BuiltInRegistries.ITEM, key, new Item(new Item.Properties().setId(key)));
        for (Cue cue : Cue.values()) Registry.register(BuiltInRegistries.SOUND_EVENT, cue.event.location(), cue.event);
        ServerTickEvents.END_LEVEL_TICK.register(level -> {
            WorldFx fx = WORLDS.get(level);
            if (fx != null) {
                fx.beams.tick();
                long now = level.getGameTime();
                fx.bolts.values().removeIf(track -> now - track.tick > 2);
            }
        });
        ServerLevelEvents.UNLOAD.register((server, level) -> {
            WorldFx fx = WORLDS.remove(level);
            if (fx != null) fx.beams.close();
        });
    }

    private static WorldFx world(ServerLevel level) {
        return WORLDS.computeIfAbsent(level, key -> new WorldFx(new BeamDisplays(key, beamItem)));
    }

    public static Vec3 handOffset(LivingEntity caster, Vec3 facing) {
        Vec3 right = Frame.from(facing).cross.scale(caster.getMainArm() == HumanoidArm.LEFT ? .29 : -.29);
        return right.add(0, -.26, 0);
    }

    public static Vec3 muzzle(LivingEntity caster) {
        Vec3 aim = caster.getLookAngle();
        return caster.getEyePosition().add(handOffset(caster, aim)).add(aim.scale(.53));
    }

    public static void chant(LivingEntity caster, String spell, double progress) {
        if (!(caster.level() instanceof ServerLevel level) || !Double.isFinite(progress)) return;
        progress = Math.clamp(progress, 0, 1);
        int color = color(spell);
        BeamDisplays beams = world(level).beams;
        Vec3 tip = muzzle(caster);
        Vec3 facing = caster.getLookAngle();
        Frame frame = Frame.from(facing);
        Vec3 core = tip.add(facing.scale(.36 + progress * .68));
        var rays = new ArrayList<BeamDisplays.Ray>(4);
        rays.add(new BeamDisplays.Ray(tip, core));
        for (int i = 0; i < 3; i++) {
            double angle = progress * Math.PI * 3.6 + i * Math.PI * 2 / 3;
            rays.add(new BeamDisplays.Ray(edge(tip, frame, .12, angle), edge(core, frame, .28 + progress * .15, angle + .55)));
        }
        UUID key = caster.getUUID();
        beams.spokes(new Chant(key, false), rays, color, .168f, PULSE, 4);

        double bodyScale = Math.clamp(caster.getBbWidth() / .6, .9, 1.6);
        Vec3 shoulders = caster.position().add(0, caster.getBbHeight() * .73, 0);
        Vec3 orbit = shoulders.lerp(tip, progress * progress * .52);
        double radius = (.97 + .24 * Math.sin(progress * Math.PI) - .28 * progress) * bodyScale;
        double phase = Math.toRadians(-caster.getYRot()) + progress * Math.PI * 1.35;
        var arcs = new ArrayList<BeamDisplays.Ray>(6);
        for (int arm = 0; arm < 2; arm++) {
            Vec3 previous = null;
            for (int step = 0; step <= 3; step++) {
                double angle = phase + arm * Math.PI + step * .69;
                double height = (step - 1.5) * .18 + .22 * Math.sin(angle);
                Vec3 point = orbit.add(Math.cos(angle) * radius, height * bodyScale, Math.sin(angle) * radius);
                if (previous != null) arcs.add(new BeamDisplays.Ray(previous, point));
                previous = point;
            }
        }
        beams.spokes(new Chant(key, true), arcs, color, .123f, ARC, 4);
    }

    public static void endChant(LivingEntity caster) {
        if (!(caster.level() instanceof ServerLevel level)) return;
        WorldFx fx = WORLDS.get(level);
        if (fx == null) return;
        fx.beams.remove(new Chant(caster.getUUID(), false));
        fx.beams.remove(new Chant(caster.getUUID(), true));
    }

    public static void cast(LivingEntity caster, String spell) {
        if (!(caster.level() instanceof ServerLevel level)) return;
        Vec3 tip = muzzle(caster);
        Shape shape = Shape.of(spell);
        line(world(level).beams, new Object(), tip, tip.add(caster.getLookAngle().scale(.49 + shape.size * .27)),
                color(spell), .093f * shape.size, PULSE, 2);
        sound(level, tip, switch (shape) {
            case VERDANT, CURSE -> Cue.CURSE;
            case WARD -> Cue.WARD;
            case SILVER -> Cue.SPIRIT;
            case EMBER, SURGE, WATER -> Cue.SURGE;
            default -> Cue.CAST;
        }, shape == Shape.SPARK ? .38f : .62f, 1);
    }

    /** Convenience overload: continuity follows matching end/start samples of the same spell. */
    public static void bolt(ServerLevel level, String spell, Vec3 prev, Vec3 pos, int age) {
        double step = prev.distanceTo(pos);
        if (!Double.isFinite(step) || step < .00001) return;
        WorldFx fx = world(level);
        BoltTrack track = fx.bolts.remove(new BoltSample(spell, prev, age - 1));
        if (track == null) track = new BoltTrack(new Object(), step * Math.max(0, age), level.getGameTime());
        bolt(level, track.key, spell, prev, pos, Vec3.ZERO, track.travel, age);
        fx.bolts.put(new BoltSample(spell, pos, age), new BoltTrack(track.key, track.travel + step, level.getGameTime()));
    }

    public static void bolt(ServerLevel level, Object key, String spell, Vec3 prev, Vec3 pos, Vec3 handOffset,
                            double traveled, int age) {
        Vec3 delta = pos.subtract(prev);
        double step = delta.length();
        if (!Double.isFinite(step) || step < .00001) return;
        double total = traveled + step;
        Vec3 head = pos.add(handOffset.scale(Math.max(0, 1 - total / 1.65)));
        Shape shape = Shape.of(spell);
        world(level).beams.projectile(key, head, delta.scale(1 / step), color(spell), total, step, shape.size, .36 + shape.sway * 4);
    }

    public static void endBolt(ServerLevel level, Object key) {
        WorldFx fx = WORLDS.get(level);
        if (fx != null) fx.beams.fade(key);
    }

    public static void impact(ServerLevel level, String spell, Vec3 origin, Vec3 incoming) {
        Shape shape = Shape.of(spell);
        int color = color(spell);
        Frame frame = Frame.from(incoming);
        BeamDisplays beams = world(level).beams;
        if ("basic".equals(spell)) {
            var flash = new ArrayList<FlashRay>(3);
            flash.add(new FlashRay(origin.subtract(frame.axis.scale(.26)), origin.add(frame.axis.scale(.12)),
                    color, .31f, PULSE));
            addFlash(flash, burstRays(origin, frame, .54, 2), color, .25f, BRANCH);
            beams.flash(flash, 3, 5);
            return;
        }
        switch (shape) {
            case SURGE, EMBER -> impactBurst(beams, origin, frame, mix(color, AMBER), 1.28, 5, .27f);
            case VERDANT -> impactBurst(beams, origin, frame, color, 1.14, 5, .27f);
            case DISARM -> impactBurst(beams, origin, frame, mix(color, AMBER), .84, 4, .25f);
            case LIFT, MIND -> impactRing(beams, origin, frame, color, .58, 5);
            default -> impactBurst(beams, origin, frame, color, .54, shape == Shape.SPARK ? 2 : 3, .23f);
        }
        if (shape != Shape.SPARK) sound(level, origin, Cue.IMPACT, .48f, shape == Shape.SURGE ? .76f : 1.18f);
    }

    public static void shield(ServerLevel level, Vec3 origin, Vec3 incoming) {
        Frame frame = Frame.from(incoming);
        var flash = new ArrayList<FlashRay>(12);
        addFlash(flash, ringRays(origin, frame, 1.21, 8), 0x69CCF4, .24f, STRAND);
        addFlash(flash, burstRays(origin, frame, .68, 4), SILVER, .21f, BRANCH);
        world(level).beams.flash(flash, 5, 5);
        sound(level, origin, Cue.WARD, .66f, .86f);
    }

    /** A local pulse for the actual basic/basic contact, not an impact or a sustained clash. */
    public static void basicCancel(ServerLevel level, Vec3 point, Vec3 direction) {
        if (!point.isFinite()) return;
        Frame frame = Frame.from(direction);
        Vec3 warmJoint = point.subtract(frame.axis.scale(.17)).subtract(frame.cross.scale(.17));
        Vec3 coolJoint = point.add(frame.axis.scale(.17)).add(frame.cross.scale(.17));
        Vec3 warmTail = point.subtract(frame.axis.scale(.53)).subtract(frame.cross.scale(.45));
        Vec3 coolTail = point.add(frame.axis.scale(.53)).add(frame.cross.scale(.45));
        Vec3 rise = frame.up.scale(.36);
        Vec3 pinch = frame.up.scale(.13);
        int cool = 0x73DAFF;
        // Interleave the opposing hues so the central pinch is still readable when slots run low.
        world(level).beams.flash(List.of(
                new FlashRay(warmJoint, point, AMBER, .32f, PULSE),
                new FlashRay(coolJoint, point, cool, .32f, PULSE),
                new FlashRay(warmTail.add(rise), warmJoint, AMBER, .27f, ARC),
                new FlashRay(coolTail.subtract(rise), coolJoint, cool, .27f, ARC),
                new FlashRay(warmTail.subtract(rise), warmJoint, AMBER, .27f, ARC),
                new FlashRay(coolTail.add(rise), coolJoint, cool, .27f, ARC),
                new FlashRay(point.subtract(pinch), point.add(pinch), SILVER, .22f, PULSE)), 2, 4);
    }

    /** Static endpoints and a balance in [0, 1]. Moving clashes should use the overload with the combat key. */
    public static void clash(ServerLevel level, String one, String two, Vec3 fromA, Vec3 fromB, float balance, int age) {
        clash(level, new FixedClash(one, two, fromA, fromB), one, two, fromA, fromB,
                fromA.lerp(fromB, Math.clamp(balance, 0, 1)), age);
    }

    public static void clash(ServerLevel level, Object key, String one, String two, Vec3 fromA, Vec3 fromB, Vec3 center, int age) {
        BeamDisplays beams = world(level).beams;
        int a = color(one);
        int b = color(two);
        beams.connection(new ClashPart(key, 0), fromA, center, a, true);
        beams.connection(new ClashPart(key, 1), fromB, center, b, true);
        var core = new ClashPart(key, 2);
        int pulseAge = age <= 1 ? 0 : 1 + (age - 1) % 16;
        boolean cue = pulseAge == 16 || pulseAge == 0 && !beams.contains(core);
        double reach = .31 + .08 * Math.sin(pulseAge * .48);
        var rays = new ArrayList<BeamDisplays.Ray>(3);
        for (int i = 0; i < 3; i++) {
            double angle = pulseAge * .21 + Math.PI * i / 3;
            Vec3 axis = new Vec3(Math.cos(angle), .43 * (i - 1), Math.sin(angle)).scale(reach);
            rays.add(new BeamDisplays.Ray(center.subtract(axis), center.add(axis)));
        }
        beams.spokes(core, rays, mix(a, b, 0xFFFFFF), .17f, ARC, 4);
        if (cue) sound(level, center, Cue.CLASH, .64f, 1);
    }

    public static void endClash(ServerLevel level, Object key) {
        WorldFx fx = WORLDS.get(level);
        if (fx == null) return;
        for (int i = 0; i < 3; i++) fx.beams.fade(new ClashPart(key, i));
    }

    public static void converge(ServerLevel level, Object key, String spell, Vec3 from, Vec3 to, double part) {
        Vec3 span = to.subtract(from);
        Vec3 node = from.add(span.scale(part)).add(0, Math.sin(part * Math.PI) * .19, 0);
        Vec3 tail = node.subtract(span.scale(Math.max(.12, part * .65)));
        line(world(level).beams, key, tail, node, color(spell), .13f, PULSE, 4);
    }

    public static void clashStrike(ServerLevel level, Object key, String spell, Vec3 start, Vec3 end) {
        Vec3 delta = end.subtract(start);
        double length = delta.length();
        if (Double.isFinite(length) && length > .01) world(level).beams.projectile(key, end, delta.scale(1 / length),
                color(spell), 15, length, 1.35f * Shape.of(spell).size, 1.25);
    }

    public static void instant(LivingEntity caster, String spell, Vec3 point) {
        instant(caster, spell, point, false);
    }

    /** Only an AIM ray with a physical entity or block contact should pass true; misses and SELF keep cast-only cues. */
    public static void instant(LivingEntity caster, String spell, Vec3 point, boolean aimedPhysicalHit) {
        if (!(caster.level() instanceof ServerLevel level)) return;
        Vec3 tip = muzzle(caster);
        Vec3 aim = caster.getLookAngle();
        BeamDisplays beams = world(level).beams;
        int color = color(spell);
        SpellCatalog.Spell entry = SpellCatalog.get(spell);
        boolean impact = aimedPhysicalHit && entry != null && entry.delivery() == SpellCatalog.Delivery.AIM;
        cast(caster, spell);
        switch (Shape.of(spell)) {
            case WARD -> ring(beams, new Object(), tip.add(aim.scale(.64)), Frame.from(aim), color, .83, 7, 4);
            case SILVER -> {
                ring(beams, new Object(), caster.position().add(0, .24, 0), Frame.HORIZONTAL, SILVER, 1.23, 7, 4);
                if (impact) impactRing(beams, point, Frame.from(aim), color, .58, 5);
            }
            case WATER, LIFT -> {
                if (impact) impactRing(beams, point, Frame.HORIZONTAL, color, .58, 5);
                beams.connection(new Object(), tip, point, color, false);
                if (!impact) ring(beams, new Object(), point, Frame.HORIZONTAL, color, .58, 5, 2);
            }
            case MIND -> {
                if (impact) impactRing(beams, point, Frame.from(aim), color, .52, 6);
                else ring(beams, new Object(), point, Frame.from(aim), color, .52, 6, 3);
            }
            case FLARE -> { }
            default -> {
                if (impact) impactBurst(beams, point, Frame.from(aim), color, .34, 3, .23f);
                else burst(beams, point, Frame.from(aim), color, .34, 3);
            }
        }
    }

    public static void focus(ServerLevel level, Object key, LivingEntity caster, String spell, Vec3 target) {
        if (caster.level() == level) world(level).beams.connection(new Focus(key), muzzle(caster), target, color(spell), false);
    }

    public static void focusSound(LivingEntity caster, Vec3 target, boolean lift) {
        if (!(caster.level() instanceof ServerLevel level)) return;
        Vec3 from = muzzle(caster);
        Vec3 ray = target.subtract(from);
        Vec3 cue = from.add(ray.scale(Math.min(.45, 4.5 / Math.max(1, ray.length()))));
        sound(level, cue, lift ? Cue.FOCUS_LIFT : Cue.FOCUS_CRUCIO, lift ? .42f : .56f, 1);
    }

    public static void endFocus(ServerLevel level, Object key) {
        WorldFx fx = WORLDS.get(level);
        if (fx != null) fx.beams.fade(new Focus(key));
    }

    private static void line(BeamDisplays beams, Object key, Vec3 from, Vec3 to, int color, float radius,
                             BeamDisplays.Model model, int hold) {
        beams.spokes(key, List.of(new BeamDisplays.Ray(from, to)), color, radius, model, hold);
    }

    private static void ring(BeamDisplays beams, Object key, Vec3 center, Frame frame, int color, double radius, int count, int hold) {
        beams.spokes(key, ringRays(center, frame, radius, count), color, .087f, STRAND, hold);
    }

    private static void impactRing(BeamDisplays beams, Vec3 center, Frame frame, int color, double radius, int count) {
        var flash = new ArrayList<FlashRay>(count);
        addFlash(flash, ringRays(center, frame, radius, count), color, .205f, STRAND);
        beams.flash(flash, 3, 5);
    }

    private static List<BeamDisplays.Ray> ringRays(Vec3 center, Frame frame, double radius, int count) {
        var rays = new ArrayList<BeamDisplays.Ray>(count);
        for (int i = 0; i < count; i++) {
            double a = Math.PI * 2 * i / count;
            double b = a + Math.PI * 2.02 / count;
            rays.add(new BeamDisplays.Ray(edge(center, frame, radius, a), edge(center, frame, radius, b)));
        }
        return rays;
    }

    private static Vec3 edge(Vec3 center, Frame frame, double radius, double angle) {
        return center.add(frame.cross.scale(radius * Math.cos(angle))).add(frame.up.scale(radius * Math.sin(angle)));
    }

    private static void burst(BeamDisplays beams, Vec3 center, Frame frame, int color, double reach, int count) {
        beams.spokes(new Object(), burstRays(center, frame, reach, count), color, .106f, BRANCH, 3);
    }

    private static void impactBurst(BeamDisplays beams, Vec3 center, Frame frame, int color, double reach, int count, float width) {
        var flash = new ArrayList<FlashRay>(count);
        addFlash(flash, burstRays(center, frame, reach, count), color, width, BRANCH);
        beams.flash(flash, 3, 5);
    }

    private static List<BeamDisplays.Ray> burstRays(Vec3 center, Frame frame, double reach, int count) {
        var rays = new ArrayList<BeamDisplays.Ray>(count);
        double offset = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
        for (int i = 0; i < count; i++) {
            double angle = i * Math.PI * 2 / count + offset;
            Vec3 end = edge(center, frame, reach * (.64 + (i % 3) * .18), angle).subtract(frame.axis.scale(.13 + i * .021));
            rays.add(new BeamDisplays.Ray(center, end));
        }
        return rays;
    }

    private static void addFlash(List<FlashRay> flash, List<BeamDisplays.Ray> rays, int color, float width,
                                 BeamDisplays.Model model) {
        for (BeamDisplays.Ray ray : rays) flash.add(new FlashRay(ray, color, width, model));
    }

    private static void sound(ServerLevel level, Vec3 position, Cue cue, float gain, float pitch) {
        if (position.isFinite()) level.playSound(null, position.x, position.y, position.z, cue.event, SoundSource.PLAYERS, gain, pitch);
    }

    private static int color(String spell) {
        SpellCatalog.Spell entry = SpellCatalog.get(spell);
        return entry == null ? 0xFFFFFF : entry.color();
    }

    /** Bukkit Color's brightness-preserving RGB average (rather than a plain RGB average). */
    static int mix(int primary, int... other) {
        int r = primary >> 16 & 0xFF, g = primary >> 8 & 0xFF, b = primary & 0xFF;
        int peak = Math.max(r, Math.max(g, b));
        for (int color : other) {
            int red = color >> 16 & 0xFF, green = color >> 8 & 0xFF, blue = color & 0xFF;
            r += red;
            g += green;
            b += blue;
            peak += Math.max(red, Math.max(green, blue));
        }
        int count = other.length + 1;
        // Paper truncates per-channel averages before calculating the float gain.
        float red = r / count, green = g / count, blue = b / count;
        float max = Math.max(red, Math.max(green, blue));
        if (max == 0) return 0;
        float gain = (peak / count) / max;
        return Math.min(255, (int) (red * gain)) << 16 | Math.min(255, (int) (green * gain)) << 8 | Math.min(255, (int) (blue * gain));
    }

    private enum Cue {
        CAST("cast"), CLASH("clash"), CURSE("curse"), FOCUS_CRUCIO("focus_crucio"), FOCUS_LIFT("focus_lift"),
        IMPACT("impact"), SPIRIT("spirit"), SURGE("surge"), WARD("ward");

        final SoundEvent event;

        Cue(String name) { event = SoundEvent.createVariableRangeEvent(Identifier.fromNamespaceAndPath("arcana", "spell." + name)); }
    }

    private enum Shape {
        SPARK(.60f, .03), SCARLET(.82f, .038), DISARM(.86f, .102), VERDANT(1.05f, .19), CURSE(.71f, .14),
        BLADE(.62f, .02), EMBER(1f, .13), SURGE(.97f, .17), WATER(.84f, .08), SILVER(.89f, .14),
        WARD(.72f, .06), MIND(.65f, .08), LIFT(.67f, .08), FLARE(.73f, .07);

        final float size;
        final double sway;

        Shape(float size, double sway) { this.size = size; this.sway = sway; }

        static Shape of(String spell) {
            return switch (spell) {
                case "stupefy" -> SCARLET;
                case "expelliarmus" -> DISARM;
                case "avada_kedavra" -> VERDANT;
                case "crucio", "sectumsempra", "imperio" -> CURSE;
                case "diffindo", "impedimenta", "petrificus_totalus" -> BLADE;
                case "incendio" -> EMBER;
                case "reducto", "confringo" -> SURGE;
                case "aguamenti" -> WATER;
                case "expecto_patronum", "animagus", "avifors", "draconifors", "ducklifors" -> SILVER;
                case "protego", "protego_totalum", "fidelius_charm", "occlumency" -> WARD;
                case "obliviate", "legilimens", "homenum_revelio", "specialis_revelio" -> MIND;
                case "levicorpus", "liberacorpus", "wingardium_leviosa", "accio", "accio_broom" -> LIFT;
                case "lumos", "nox", "periculum" -> FLARE;
                default -> SPARK;
            };
        }
    }

    private record Chant(UUID caster, boolean orbit) {}
    private record Focus(Object key) {}
    private record ClashPart(Object key, int part) {}
    private record FixedClash(String one, String two, Vec3 fromA, Vec3 fromB) {}
    private record BoltSample(String spell, Vec3 position, int age) {}
    private record BoltTrack(Object key, double travel, long tick) {}

    private static final class WorldFx {
        final BeamDisplays beams;
        final Map<BoltSample, BoltTrack> bolts = new HashMap<>();
        WorldFx(BeamDisplays beams) { this.beams = beams; }
    }

    record Frame(Vec3 axis, Vec3 cross, Vec3 up) {
        static final Frame HORIZONTAL = new Frame(new Vec3(0, 1, 0), new Vec3(1, 0, 0), new Vec3(0, 0, 1));

        static Frame from(Vec3 input) {
            Vec3 axis = input.lengthSqr() < .001 ? new Vec3(0, 0, 1) : input.normalize();
            Vec3 reference = Math.abs(axis.y) > .92 ? new Vec3(0, 0, 1) : new Vec3(0, 1, 0);
            Vec3 cross = reference.cross(axis).normalize();
            return new Frame(axis, cross, axis.cross(cross).normalize());
        }
    }
}
