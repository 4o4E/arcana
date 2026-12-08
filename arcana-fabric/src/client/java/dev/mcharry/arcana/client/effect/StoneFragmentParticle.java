package dev.mcharry.arcana.client.effect;

import dev.mcharry.arcana.effect.StoneDebris;
import dev.mcharry.arcana.net.ArcanaNet;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** A six-sided particle with block collision. It never enters the world's entity or loot tables. */
public final class StoneFragmentParticle extends SingleQuadParticle {
    private static final float TURN = (float) (2 * Math.PI);
    private static final float RIGHT_ANGLE = TURN / 4;
    private static final int SETTLE_TICKS = 12;
    private static final String[] MATERIALS = {"block/andesite", "block/tuff", "block/stone"};
    private static final Face[] FACES = {
        new Face(new Quaternionf(), .79f), new Face(new Quaternionf().rotateY(TURN / 2), .66f),
        new Face(new Quaternionf().rotateY(RIGHT_ANGLE), .74f), new Face(new Quaternionf().rotateY(-RIGHT_ANGLE), .85f),
        new Face(new Quaternionf().rotateX(-RIGHT_ANGLE), 1f), new Face(new Quaternionf().rotateX(RIGHT_ANGLE), .58f)
    };

    private final float halfSize;
    private final Quaternionf rotation;
    private final Quaternionf lastRotation;
    private final Quaternionf settledRotation;
    private final Vector3f spinAxis;
    private final float u0, u1, v0, v1;
    private float spin;

    private StoneFragmentParticle(ClientLevel level, Vec3 position, Vec3 velocity, float size,
                                  TextureAtlasSprite sprite, RandomSource random) {
        super(level, position.x, position.y, position.z, sprite);
        setSize(size, size);
        xo = x;
        yo = y;
        zo = z;
        setParticleSpeed(velocity.x, velocity.y, velocity.z);
        halfSize = size * .5f;
        lifetime = StoneDebris.LIFETIME_TICKS;
        float yaw = random.nextFloat() * TURN;
        settledRotation = new Quaternionf().rotateY(yaw);
        rotation = new Quaternionf(settledRotation).rotateX(random.nextFloat() * TURN).rotateZ(random.nextFloat() * TURN);
        lastRotation = new Quaternionf(rotation);
        spinAxis = new Vector3f(random.nextFloat() - .5f, .25f, random.nextFloat() - .5f).normalize();
        spin = .16f + random.nextFloat() * .46f;
        float u = random.nextFloat() * .58f, v = random.nextFloat() * .58f;
        u0 = sprite.getU(u);
        u1 = sprite.getU(u + .40f);
        v0 = sprite.getV(v);
        v1 = sprite.getV(v + .40f);
    }

    public static void burst(Minecraft client, ArcanaNet.StoneShatter packet) {
        if (client.level == null) return;
        var random = RandomSource.create(packet.seed());
        var size = packet.size();
        var atlas = client.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
        int count = size.count();
        for (int i = 0; i < count; i++) {
            double angle = (i + random.nextDouble()) * TURN / count;
            double x = Math.cos(angle), z = Math.sin(angle);
            double offset = size.width() * (.12 + random.nextDouble() * .31);
            double speed = size.speed() * (.64 + random.nextDouble() * .78);
            Vec3 position = packet.feet().add(x * offset, size.height() * (.12 + random.nextDouble() * .76), z * offset);
            Vec3 velocity = new Vec3(x * speed, speed * (.4 + random.nextDouble() * .55) + .095, z * speed);
            float fragmentSize = size.fragmentSize() * (.54f + random.nextFloat() * .69f);
            var texture = atlas.getSprite(Identifier.withDefaultNamespace(MATERIALS[random.nextInt(MATERIALS.length)]));
            client.particleEngine.add(new StoneFragmentParticle(client.level, position, velocity, fragmentSize, texture, random));
        }
    }

    @Override public void tick() {
        if (++age >= lifetime) {
            remove();
            return;
        }
        xo = x;
        yo = y;
        zo = z;
        lastRotation.set(rotation);
        yd -= .046;
        Vec3 motion = new Vec3(xd, yd, zd);
        Vec3 accepted = Entity.collideBoundingBox(CollisionContext.empty(), motion, getBoundingBox(), level, List.of());
        setBoundingBox(getBoundingBox().move(accepted));
        setLocationFromBoundingbox();

        onGround = yd < 0 && accepted.y != yd;
        xd = accepted.x != xd ? -xd * .38 : xd * (onGround ? .72 : .975);
        zd = accepted.z != zd ? -zd * .38 : zd * (onGround ? .72 : .975);
        if (accepted.y != yd) yd = Math.abs(yd) > .075 ? -yd * .4 : 0;
        else yd *= .98;

        if (onGround) {
            spin *= .73f;
            if (xd * xd + zd * zd < .00010 && yd == 0) {
                xd = zd = 0;
                rotation.slerp(settledRotation, .30f);
                return;
            }
        }
        rotation.rotateAxis(spin, spinAxis).normalize();
    }

    @Override protected Layer getLayer() { return Layer.OPAQUE_TERRAIN; }

    @Override public void extract(QuadParticleRenderState state, Camera camera, float delta) {
        Vec3 eye = camera.position();
        float px = (float) (Mth.lerp(delta, xo, x) - eye.x);
        float py = (float) (Mth.lerp(delta, yo, y) - eye.y);
        float pz = (float) (Mth.lerp(delta, zo, z) - eye.z);
        float radius = halfSize * Math.clamp((lifetime - age - delta) / SETTLE_TICKS, 0, 1);
        var orientation = new Quaternionf(lastRotation).slerp(rotation, delta);
        var faceRotation = new Quaternionf();
        var offset = new Vector3f();
        int light = getLightCoords(delta);
        for (Face side : FACES) {
            orientation.mul(side.orientation, faceRotation);
            faceRotation.transform(offset.set(0, 0, radius));
            float shade = side.shade;
            state.add(getLayer(), px + offset.x, py + radius + offset.y, pz + offset.z,
                    faceRotation.x, faceRotation.y, faceRotation.z, faceRotation.w,
                    radius, u0, u1, v0, v1, ARGB.colorFromFloat(1, shade, shade, shade), light);
        }
    }

    private record Face(Quaternionf orientation, float shade) {}
}
