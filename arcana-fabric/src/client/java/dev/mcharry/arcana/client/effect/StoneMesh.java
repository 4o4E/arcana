package dev.mcharry.arcana.client.effect;

import com.mojang.blaze3d.vertex.VertexConsumer;

/** Clips the model's real quads at a horizontal plane for the skin and stone passes. */
public final class StoneMesh implements VertexConsumer {
    private final VertexConsumer output;
    private final float height;
    private final boolean stone;
    private final Vertex[] face = new Vertex[4];
    private final Vertex[] clipped = new Vertex[6];
    private int index;

    public StoneMesh(VertexConsumer output, float height, boolean stone) {
        this.output = output;
        this.height = height;
        this.stone = stone;
    }

    @Override
    public void addVertex(float x, float y, float z, int color, float u, float v, int overlay, int light,
                          float nx, float ny, float nz) {
        face[index++] = new Vertex(x, y, z, color, u, v, overlay, light, nx, ny, nz);
        if (index != face.length) return;
        index = 0;
        int count = 0;
        Vertex previous = face[face.length - 1];
        for (Vertex next : face) {
            boolean inside = contains(next);
            if (inside != contains(previous)) clipped[count++] = previous.intersect(next, height);
            if (inside) clipped[count++] = next;
            previous = next;
        }
        if (count == face.length) {
            for (int i = 0; i < count; i++) emit(clipped[i]);
        } else {
            // This render type batches quads. Repeat the last vertex of each triangle.
            for (int i = 1; i + 1 < count; i++) {
                emit(clipped[0]);
                emit(clipped[i]);
                emit(clipped[i + 1]);
                emit(clipped[i + 1]);
            }
        }
    }

    private boolean contains(Vertex vertex) { return stone ? vertex.y <= height : vertex.y > height; }

    private void emit(Vertex point) {
        output.addVertex(point.x, point.y, point.z, point.color, point.u, point.v,
            point.overlay, point.light, point.nx, point.ny, point.nz);
    }

    private record Vertex(float x, float y, float z, int color, float u, float v, int overlay, int light,
                          float nx, float ny, float nz) {
        Vertex intersect(Vertex next, float height) {
            float t = (height - y) / (next.y - y);
            return new Vertex(lerp(x, next.x, t), height, lerp(z, next.z, t), color, lerp(u, next.u, t),
                lerp(v, next.v, t), overlay, light, nx, ny, nz);
        }

        private static float lerp(float from, float to, float fraction) { return from + (to - from) * fraction; }
    }

    // ModelPart.Cube emits complete vertices through addVertex above.
    private static VertexConsumer incomplete() { throw new UnsupportedOperationException("Expected a complete model vertex"); }
    @Override public VertexConsumer addVertex(float x, float y, float z) { return incomplete(); }
    @Override public VertexConsumer setColor(int r, int g, int b, int a) { return incomplete(); }
    @Override public VertexConsumer setColor(int color) { return incomplete(); }
    @Override public VertexConsumer setUv(float u, float v) { return incomplete(); }
    @Override public VertexConsumer setUv1(int u, int v) { return incomplete(); }
    @Override public VertexConsumer setUv2(int u, int v) { return incomplete(); }
    @Override public VertexConsumer setUv3(float u, float v) { return incomplete(); }
    @Override public VertexConsumer setNormal(float x, float y, float z) { return incomplete(); }
    @Override public VertexConsumer setLineWidth(float width) { return incomplete(); }
}
