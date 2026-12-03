package dev.mcharry.arcana.visual;

import com.mojang.math.Transformation;
import dev.mcharry.arcana.visual.mixin.DisplayAccess;
import dev.mcharry.arcana.visual.mixin.ItemDisplayAccess;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Brightness;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Server-owned, vanilla item displays; the synchronized state drives the vanilla client renderer. */
final class BeamDisplays {
    private static final int CAPACITY = 144;
    private static final int LINGER = 12;
    private final ServerLevel level;
    private final Item item;
    private final Map<Object, Beam> beams = new HashMap<>();
    private final Map<Model, Map<Integer, ItemStack>> items = new EnumMap<>(Model.class);
    private int live;

    BeamDisplays(ServerLevel level, Item item) {
        this.level = level;
        this.item = item;
    }

    enum Model {
        PULSE(4100), STRAND(4101), ARC(4102), BRANCH(4103);

        final float modelData;

        Model(float modelData) { this.modelData = modelData; }
    }

    record Ray(Vec3 from, Vec3 to) {}

    record FlashRay(Ray ray, int color, float width, Model model) {
        FlashRay(Vec3 from, Vec3 to, int color, float width, Model model) {
            this(new Ray(from, to), color, width, model);
        }
    }

    void tick() {
        long now = level.getGameTime();
        for (Iterator<Beam> it = beams.values().iterator(); it.hasNext();) {
            Beam beam = it.next();
            if (beam.fadeEnds >= 0 && now >= beam.fadeEnds) {
                removeAfter(beam, 0);
                it.remove();
                continue;
            }
            if (beam.fadeEnds < 0 && now >= beam.until) beginFade(beam);
            if (beam.fadeEnds >= 0 && !beam.shortened && now >= beam.shrinkAt) shorten(beam, now);
        }
    }

    void close() {
        beams.values().forEach(beam -> removeAfter(beam, 0));
        beams.clear();
        items.clear();
    }

    boolean contains(Object key) { return beams.containsKey(key); }

    void fade(Object key) {
        Beam beam = beams.get(key);
        if (beam != null && beam.fadeEnds < 0) beginFade(beam);
    }

    void remove(Object key) {
        Beam beam = beams.remove(key);
        if (beam != null) removeAfter(beam, 0);
    }

    private void beginFade(Beam beam) {
        long now = level.getGameTime();
        beam.shrinkAt = beam.flashFade > 0 ? now : now + LINGER / 3;
        beam.fadeEnds = now + (beam.flashFade > 0 ? beam.flashFade : LINGER);
        beam.shortened = false;
    }

    private void shorten(Beam beam, long now) {
        int duration = (int) Math.max(1, beam.fadeEnds - now);
        for (Part part : beam.parts) {
            if (part.entity.isRemoved()) continue;
            DisplayAccess access = (DisplayAccess) part.entity;
            var old = part.transform;
            Vector3f scale = new Vector3f(old.scale());
            scale.x = Math.min(scale.x, .013f);
            if (beam.flashFade > 0) {
                scale.y *= .08f;
                scale.z *= .08f;
            }
            access.arcana$blend(duration);
            access.arcana$startBlend(0);
            access.arcana$transform(new Transformation(old.translation(), old.leftRotation(), scale, old.rightRotation()));
            part.ticks = -1;
        }
        beam.shortened = true;
    }

    void projectile(Object key, Vec3 head, Vec3 direction, int color, double travel, double step,
                    float energy, double jitter) {
        double extent = switch (distanceModel(travel)) {
            case PULSE -> .83;
            case STRAND -> 1.46;
            default -> 2.22;
        };
        extent = Math.min(Math.max(.12, travel), Math.max(extent * (.86 + energy * .14), step));
        Vec3 tail = head.subtract(direction.scale(extent));
        if (!stroke(key, tail, head, color, travel, .11f * energy, jitter, 3, 1, false)) return;

        Beam beam = beams.get(key);
        long now = level.getGameTime();
        if (step > .15 && now - beam.lastEcho >= 3 && live < CAPACITY * .68) {
            beam.lastEcho = now;
            Vec3 echoEnd = tail.add(direction.scale(extent * .62));
            spokes(new Object(), List.of(new Ray(tail, echoEnd)), color, .067f * energy, Model.PULSE, 2);
        }
    }

    void spokes(Object key, List<Ray> rays, int color, float radius, Model model, int hold) {
        Beam beam = beams.get(key);
        int slots = CAPACITY - live + (beam == null ? 0 : beam.parts.size());
        if (slots <= 0 || rays.isEmpty()) return;
        beam = refresh(key, beam, hold);
        int count = 0;
        for (Ray ray : rays) {
            if (count >= slots) break;
            float roll = (float) (2 * Math.PI * random(beam.seed, count));
            if (display(beam, count, ray.from, ray.to, radius, roll, model, color, 2, true)) count++;
        }
        removeAfter(beam, count);
        if (count == 0) beams.remove(key);
    }

    /** Priority-ordered one-shot geometry using the same display budget as all other beams. */
    void flash(List<FlashRay> rays, int hold, int fade) {
        int slots = CAPACITY - live;
        if (slots <= 0 || rays.isEmpty()) return;
        Object key = new Object();
        Beam beam = refresh(key, null, hold);
        beam.flashFade = fade;
        int count = 0;
        for (FlashRay ray : rays) {
            if (count >= slots) break;
            float roll = (float) (2 * Math.PI * random(beam.seed, count));
            if (display(beam, count, ray.ray.from, ray.ray.to, ray.width, roll, ray.model, ray.color, 2, true)) count++;
        }
        if (count == 0) beams.remove(key);
    }

    private Beam refresh(Object key, Beam beam, int hold) {
        if (beam == null) {
            beam = new Beam(ThreadLocalRandom.current().nextLong());
            beams.put(key, beam);
        }
        beam.until = level.getGameTime() + hold;
        beam.fadeEnds = -1;
        return beam;
    }

    void connection(Object key, Vec3 start, Vec3 end, int color, boolean clash) {
        double length = start.distanceTo(end);
        stroke(key, start, end, color, length, clash ? .235f : .152f, clash ? 1.0 : .65, 6, 2, true);
    }

    private boolean stroke(Object key, Vec3 start, Vec3 end, int color, double styleDistance, float width,
                           double jitter, int lifetime, int blendTicks, boolean sustained) {
        Vec3 delta = end.subtract(start);
        double length = delta.length();
        if (!Double.isFinite(length) || length < .10) return false;

        Beam beam = beams.get(key);
        int slots = CAPACITY - live + (beam == null ? 0 : beam.parts.size());
        if (slots <= 0) return false;
        beam = refresh(key, beam, lifetime);
        Model model = distanceModel(styleDistance);
        int segments = switch (model) {
            case PULSE -> 1;
            case STRAND -> sustained ? 3 : 2;
            default -> sustained ? Math.clamp((int) Math.ceil(length / 3.2), 4, 7) : 3;
        };
        segments = Math.min(segments, slots);
        double angle = 2 * Math.PI * random(beam.seed, 0);
        double phase = level.getGameTime() * (sustained ? .27 : .36);
        var frame = SpellVisuals.Frame.from(delta);
        Vec3 sideways = frame.cross().scale(Math.cos(angle)).add(frame.up().scale(Math.sin(angle)));
        Vec3 upwards = frame.axis().cross(sideways).normalize();
        double wobble = Math.min(length * (sustained ? .058 : .105), sustained ? .67 : .21) * jitter;
        List<Vec3> nodes = new ArrayList<>(segments + 1);
        nodes.add(start);
        for (int i = 1; i < segments; i++) {
            double t = i / (double) segments;
            double r = (random(beam.seed, i) - .5) * 2;
            double sway = wobble * Math.sin(Math.PI * t);
            nodes.add(start.add(delta.scale(t))
                    .add(sideways.scale(sway * (.68 * r + .32 * Math.sin(phase + i))))
                    .add(upwards.scale(sway * .61 * Math.cos(phase * .71 + i * 2.28))));
        }
        nodes.add(end);

        int part = 0;
        for (int i = 0; i < segments; i++) {
            float thickness = width * (float) (.87 + .22 * random(beam.seed, i + 19));
            float roll = (float) (angle + (random(beam.seed, i + 37) - .5) * .94 + .18 * Math.sin(phase + i * .72));
            if (display(beam, part, nodes.get(i), nodes.get(i + 1), thickness, roll, model, color, blendTicks, false)) part++;
        }
        // Under the display cap a long stroke may be reduced to one node pair. It has no joint to branch from.
        int branches = segments < 2 ? 0 : model == Model.ARC && sustained ? 2 : model == Model.PULSE ? 0 : 1;
        if (part > 0) {
            for (int i = 0; i < branches && part < slots; i++) {
                int joint = Math.clamp((int) ((.28 + .44 * random(beam.seed, 70 + i)) * segments), 1, segments - 1);
                Vec3 root = nodes.get(joint);
                double fork = Math.min(sustained ? 3.9 : .88, length * (.15 + .13 * random(beam.seed, 90 + i)));
                double sign = random(beam.seed, 113 + i) > .5 ? 1 : -1;
                Vec3 tip = root.add(frame.axis().scale(fork * .79))
                        .add(sideways.scale(fork * sign * (.37 + .11 * Math.sin(phase + i))))
                        .add(upwards.scale(fork * .25 * Math.cos(phase + i)));
                if (display(beam, part, root, tip, width * .62f, (float) (angle + i * .76), Model.BRANCH, color, blendTicks, true)) part++;
            }
        }
        removeAfter(beam, part);
        if (part == 0) beams.remove(key);
        return part > 0;
    }

    private boolean display(Beam beam, int index, Vec3 start, Vec3 end, float radius, float roll,
                            Model model, int color, int ticks, boolean thin) {
        Vec3 delta = end.subtract(start);
        double length = delta.length();
        if (!Double.isFinite(length) || length < .06) return false;
        Vec3 center = start.add(delta.scale(.5));
        if (!level.getChunkSource().hasChunk(SectionPos.blockToSectionCoord(center.x), SectionPos.blockToSectionCoord(center.z))) return false;
        Part part = index < beam.parts.size() ? beam.parts.get(index) : null;

        Quaternionf facing = new Quaternionf().rotationTo(1, 0, 0, (float) (delta.x / length),
                (float) (delta.y / length), (float) (delta.z / length)).rotateX(roll);
        float overlap = thin || model == Model.PULSE ? .028f : .10f;
        Transformation transform = new Transformation(new Vector3f(), facing,
                new Vector3f((float) length + overlap, radius, radius), new Quaternionf());
        float bounds = Math.max(1.0f, (float) length + .62f);
        if (part == null || part.entity.isRemoved()) {
            Display.ItemDisplay display = new TransientDisplay(level);
            DisplayAccess access = (DisplayAccess) display;
            ItemDisplayAccess itemAccess = (ItemDisplayAccess) display;
            display.snapTo(center.x, center.y, center.z, 0, 0);
            display.setNoGravity(true);
            display.setPermanentlyInvulnerable(true);
            itemAccess.arcana$itemContext(ItemDisplayContext.NONE);
            access.arcana$billboard(Display.BillboardConstraints.FIXED);
            access.arcana$brightness(Brightness.FULL_BRIGHT);
            access.arcana$viewRange(.85f);
            access.arcana$width(bounds);
            access.arcana$height(bounds);
            access.arcana$movementBlend(ticks);
            access.arcana$blend(ticks);
            access.arcana$transform(transform);
            itemAccess.arcana$item(stack(model, color));
            if (!level.addFreshEntity(display)) return false;
            Part next = new Part(display, model, color, ticks, bounds, transform);
            if (part == null) {
                live++;
                beam.parts.add(next);
            } else beam.parts.set(index, next);
        } else {
            Display.ItemDisplay display = part.entity;
            DisplayAccess access = (DisplayAccess) display;
            if (display.position().distanceToSqr(center) > .0004) display.teleportTo(center.x, center.y, center.z);
            if (part.ticks != ticks) {
                part.ticks = ticks;
                access.arcana$movementBlend(ticks);
                access.arcana$blend(ticks);
            }
            if (part.model != model || part.color != color) {
                ((ItemDisplayAccess) display).arcana$item(stack(model, color));
                part.model = model;
                part.color = color;
            }
            if (Math.abs(part.bounds - bounds) > .18f) {
                access.arcana$width(bounds);
                access.arcana$height(bounds);
                part.bounds = bounds;
            }
            access.arcana$startBlend(0);
            access.arcana$transform(transform);
            part.transform = transform;
        }
        return true;
    }

    private ItemStack stack(Model model, int color) {
        var colors = items.computeIfAbsent(model, ignored -> new HashMap<>());
        if (colors.size() >= 128) colors.clear();
        return colors.computeIfAbsent(color, rgb -> {
            ItemStack stack = new ItemStack(item);
            stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(List.of(model.modelData), List.of(), List.of(),
                    List.of(rgb, SpellVisuals.mix(rgb, 0xFFFFFF, 0xFFFFFF))));
            return stack;
        });
    }

    private static Model distanceModel(double distance) {
        return distance < 5 ? Model.PULSE : distance < 13 ? Model.STRAND : Model.ARC;
    }

    private void removeAfter(Beam beam, int size) {
        while (beam.parts.size() > size) {
            beam.parts.removeLast().entity.discard();
            live--;
        }
    }

    private static double random(long seed, int offset) {
        long value = seed + 0x9E3779B97F4A7C15L * (offset + 1);
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        return ((value ^ (value >>> 31)) >>> 11) * 0x1.0p-53;
    }

    private static final class Beam {
        final long seed;
        final List<Part> parts = new ArrayList<>();
        long until;
        long shrinkAt;
        long fadeEnds = -1;
        int flashFade;
        long lastEcho = -10;
        boolean shortened;

        Beam(long seed) { this.seed = seed; }
    }

    private static final class Part {
        final Display.ItemDisplay entity;
        Model model;
        int color;
        int ticks;
        float bounds;
        Transformation transform;

        Part(Display.ItemDisplay entity, Model model, int color, int ticks, float bounds, Transformation transform) {
            this.entity = entity;
            this.model = model;
            this.color = color;
            this.ticks = ticks;
            this.bounds = bounds;
            this.transform = transform;
        }
    }

    /** The client receives the vanilla ITEM_DISPLAY type, but the server never writes this display to a save. */
    private static final class TransientDisplay extends Display.ItemDisplay {
        TransientDisplay(ServerLevel level) { super(EntityTypes.ITEM_DISPLAY, level); }
        @Override public boolean shouldBeSaved() { return false; }
        @Override public boolean saveAsPassenger(ValueOutput output) { return false; }
    }
}
