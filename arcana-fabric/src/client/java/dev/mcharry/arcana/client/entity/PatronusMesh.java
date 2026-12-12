package dev.mcharry.arcana.client.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/** Elliptical cross sections swept along a curved centerline, with shared normals at the seams. */
final class PatronusMesh {
    private final List<Surface> surfaces = new ArrayList<>();

    record Rib(Vec3 center, float width, float depth) {}

    static Rib rib(double x, double y, double z, double width, double depth) {
        return new Rib(new Vec3(x, y, z), (float) width, (float) depth);
    }

    PatronusMesh ellipsoid(double x, double y, double z, double rx, double ry, double rz) {
        Rib[] ribs = new Rib[9];
        for (int i = 0; i < ribs.length; i++) {
            double angle = Math.PI * i / (ribs.length - 1);
            double radius = Math.max(.006, Math.sin(angle));
            ribs[i] = rib(x, y - Math.cos(angle) * ry, z, rx * radius, rz * radius);
        }
        return surface(12, 1, 1, ribs);
    }

    PatronusMesh sweep(Rib... ribs) { return surface(12, 3, 1, ribs); }
    PatronusMesh detail(float light, Rib... ribs) { return surface(8, 3, light, ribs); }

    private PatronusMesh surface(int sides, int steps, float light, Rib[] ribs) {
        int rings = (ribs.length - 1) * steps + 1;
        float[] vertices = new float[rings * (sides + 1) * 6];
        Vec3 direction = ribs[ribs.length - 1].center.subtract(ribs[0].center).normalize();
        Vec3 reference = Math.abs(direction.x) > .82 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
        for (int i = 0; i < rings; i++) {
            double t = (double) i / steps;
            Rib row = sample(ribs, t);
            Vec3 before = sample(ribs, Math.max(0, t - .035)).center;
            Vec3 after = sample(ribs, Math.min(ribs.length - 1, t + .035)).center;
            Vec3 tangent = after.subtract(before).normalize();
            Vec3 across = reference.subtract(tangent.scale(reference.dot(tangent))).normalize();
            if (across.lengthSqr() < .01) across = tangent.cross(new Vec3(0, 0, 1)).normalize();
            Vec3 vertical = tangent.cross(across).normalize();
            for (int j = 0; j <= sides; j++) {
                double angle = j * (2 * Math.PI / sides);
                double u = Math.cos(angle), v = Math.sin(angle);
                Vec3 normal = across.scale(u / row.width).add(vertical.scale(v / row.depth)).normalize();
                Vec3 point = row.center.add(across.scale(u * row.width)).add(vertical.scale(v * row.depth));
                int index = (i * (sides + 1) + j) * 6;
                vertices[index] = (float) point.x;
                vertices[index + 1] = (float) point.y;
                vertices[index + 2] = (float) point.z;
                vertices[index + 3] = (float) normal.x;
                vertices[index + 4] = (float) normal.y;
                vertices[index + 5] = (float) normal.z;
            }
        }
        surfaces.add(new Surface(sides, rings, light, vertices));
        return this;
    }

    private static Rib sample(Rib[] ribs, double t) {
        int i = Math.min((int) t, ribs.length - 2);
        double u = t - i;
        Rib a = ribs[Math.max(i - 1, 0)], b = ribs[i], c = ribs[i + 1], d = ribs[Math.min(i + 2, ribs.length - 1)];
        Vec3 center = new Vec3(curve(u, a.center.x, b.center.x, c.center.x, d.center.x),
                curve(u, a.center.y, b.center.y, c.center.y, d.center.y), curve(u, a.center.z, b.center.z, c.center.z, d.center.z));
        return new Rib(center, (float) Math.max(.008, curve(u, a.width, b.width, c.width, d.width)),
                (float) Math.max(.008, curve(u, a.depth, b.depth, c.depth, d.depth)));
    }

    private static double curve(double t, double a, double b, double c, double d) {
        return b + .5 * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)));
    }

    void draw(PoseStack.Pose pose, VertexConsumer output, float time, float fade, float channel) {
        for (Surface surface : surfaces) surface.draw(pose, output, time, fade, channel);
    }

    private record Surface(int sides, int rings, float light, float[] data) {
        void draw(PoseStack.Pose pose, VertexConsumer output, float time, float fade, float channel) {
            int stride = sides + 1;
            // Quads share pretransformed vertices, so the animated opacity and normal agree on both sides of each seam.
            int count = rings * stride;
            float[] positions = new float[count * 3];
            float[] normals = new float[count * 3];
            int[] colors = new int[count];
            Vector3f position = new Vector3f(), normal = new Vector3f();
            for (int i = 0; i < count; i++) {
                int src = i * 6, dst = i * 3;
                pose.pose().transformPosition(data[src], data[src + 1], data[src + 2], position);
                pose.transformNormal(data[src + 3], data[src + 4], data[src + 5], normal);
                positions[dst] = position.x;
                positions[dst + 1] = position.y;
                positions[dst + 2] = position.z;
                normals[dst] = normal.x;
                normals[dst + 1] = normal.y;
                normals[dst + 2] = normal.z;
                float facing = -position.dot(normal) / Math.max(.001f, position.length());
                float edge = 1 - Mth.clamp(Math.abs(facing), 0, 1);
                float current = .5f + .5f * Mth.sin(time * .16f - data[src + 2] * .25f + data[src + 1] * .15f);
                float silver = Mth.clamp(edge * .78f + current * .24f + channel * .15f, 0, 1);
                float thickness = facing >= 0 ? 1 : .28f;
                int alpha = Mth.clamp((int) (fade * thickness * light * (85 + 89 * edge * edge + 23 * current + 25 * channel)), 0, 231);
                int r = (int) Mth.lerp(silver, 184, 255), g = (int) Mth.lerp(silver, 226, 255);
                colors[i] = alpha << 24 | r << 16 | g << 8 | 255;
            }
            for (int row = 0; row < rings - 1; row++) {
                for (int side = 0; side < sides; side++) {
                    int index = row * stride + side;
                    vertex(index, output, positions, normals, colors, time);
                    vertex(index + 1, output, positions, normals, colors, time);
                    vertex(index + stride + 1, output, positions, normals, colors, time);
                    vertex(index + stride, output, positions, normals, colors, time);
                }
            }
        }

        private void vertex(int index, VertexConsumer output, float[] points, float[] normals, int[] colors, float time) {
            int p = index * 3;
            float u = (float) (index % (sides + 1)) / sides;
            float v = .11f + .78f * (index / (sides + 1)) / (rings - 1) + .10f * Mth.sin(time * .072f);
            output.addVertex(points[p], points[p + 1], points[p + 2], colors[index], u, v,
                    OverlayTexture.NO_OVERLAY, 0xf000f0, normals[p], normals[p + 1], normals[p + 2]);
        }
    }
}
