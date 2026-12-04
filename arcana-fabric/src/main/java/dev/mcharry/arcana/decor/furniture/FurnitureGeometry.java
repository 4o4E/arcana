package dev.mcharry.arcana.decor.furniture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Reads the original visual geometry, not the clipped generic decor profile. */
final class FurnitureGeometry {
    private static final double EPS = 1e-6;
    private static final double MAX_STRIP_WIDTH = .5; // at most 1/32 block along a diagonal edge

    record Cell(VoxelShape solid, VoxelShape seat) {}
    private record Point(double x, double z) {}

    private FurnitureGeometry() {}

    static Map<BlockPos, Cell> read(String model, boolean integratedSeat) {
        String path = "/assets/arcana/models/legacy/minecraft/custom/" + model + ".json";
        var input = FurnitureGeometry.class.getResourceAsStream(path);
        if (input == null) throw new IllegalStateException("Missing furniture model " + path);
        Map<BlockPos, List<VoxelShape>> solids = new HashMap<>();
        Map<BlockPos, List<VoxelShape>> seats = new HashMap<>();
        try (var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            JsonArray elements = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("elements");
            for (int i = 0; i < elements.size(); i++) {
                JsonObject element = elements.get(i).getAsJsonObject();
                var from = element.getAsJsonArray("from");
                var to = element.getAsJsonArray("to");
                double y0 = Math.max(0, coordinate(from, 1));
                double y1 = coordinate(to, 1);
                // Do not occupy the supporting floor for the decorative overlay or the
                // 0.1876-model-unit penetration at the bottom of a bench foot.
                if (y1 - y0 < .002) continue;
                double x0 = coordinate(from, 0), z0 = coordinate(from, 2);
                double x1 = coordinate(to, 0), z1 = coordinate(to, 2);
                boolean seat = integratedSeat && (i >= 4 && i <= 10 || i >= 13 && i <= 17);
                if (element.has("rotation")) {
                    var rotation = element.getAsJsonObject("rotation");
                    if (!rotation.get("axis").getAsString().equals("y")
                            || rotation.has("rescale") && rotation.get("rescale").getAsBoolean()) {
                        throw new IllegalStateException("Unverified furniture model rotation in " + path);
                    }
                    var origin = rotation.getAsJsonArray("origin");
                    double ox = coordinate(origin, 0), oz = coordinate(origin, 2);
                    double angle = Math.toRadians(rotation.get("angle").getAsDouble());
                    var polygon = List.of(rotate(x0, z0, ox, oz, angle), rotate(x1, z0, ox, oz, angle),
                            rotate(x1, z1, ox, oz, angle), rotate(x0, z1, ox, oz, angle));
                    // Axis-aligned Minecraft VoxelShapes cannot have slanted sides. Use inscribed
                    // strips, never the model's large outer bounding box over the empty corners.
                    double[] slices = cuts(polygon);
                    for (int j = 1; j < slices.length; j++) {
                        double a = slices[j - 1], b = slices[j];
                        if (b - a < EPS) continue;
                        // Include enough strips to give a real collider even to a tiny
                        // triangular model tip that barely enters the next block cell.
                        int steps = Math.max(2, (int) Math.ceil((b - a) / MAX_STRIP_WIDTH));
                        for (int step = 0; step < steps; step++) {
                            double left = a + (b - a) * step / steps;
                            double right = a + (b - a) * (step + 1) / steps;
                            double[] l = depth(polygon, left), r = depth(polygon, right);
                            box(solids, seats, seat, left, y0, Math.max(l[0], r[0]),
                                    right, y1, Math.min(l[1], r[1]));
                        }
                    }
                } else {
                    box(solids, seats, seat, x0, y0, z0, x1, y1, z1);
                }
            }
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read furniture geometry " + path, error);
        }
        Map<BlockPos, Cell> result = new HashMap<>();
        solids.forEach((pos, parts) -> result.put(pos, new Cell(union(parts), union(seats.getOrDefault(pos, List.of())))));
        return Map.copyOf(result);
    }

    private static VoxelShape union(List<VoxelShape> parts) {
        // Avoid optimizing the growing shape on every append.
        VoxelShape result = Shapes.empty();
        for (var part : parts) result = Shapes.joinUnoptimized(result, part, net.minecraft.world.phys.shapes.BooleanOp.OR);
        return result.optimize();
    }

    private static double coordinate(JsonArray vec, int i) {
        double value = vec.get(i).getAsDouble();
        if (!Double.isFinite(value)) throw new IllegalStateException("Non-finite furniture model coordinate");
        return value;
    }

    private static Point rotate(double x, double z, double ox, double oz, double angle) {
        double c = Math.cos(angle), s = Math.sin(angle);
        return new Point(ox + c * (x - ox) + s * (z - oz), oz - s * (x - ox) + c * (z - oz));
    }

    private static double[] cuts(List<Point> polygon) {
        var cuts = new TreeSet<Double>();
        polygon.forEach(point -> cuts.add(point.x));
        for (int x = (cell(cuts.first()) + 1) * 16; x < cuts.last(); x += 16) cuts.add((double) x);
        for (int i = 0; i < polygon.size(); i++) {
            Point a = polygon.get(i), b = polygon.get((i + 1) % polygon.size());
            double min = Math.min(a.z, b.z), max = Math.max(a.z, b.z);
            for (int z = (cell(min) + 1) * 16; z < max; z += 16) {
                cuts.add(a.x + (b.x - a.x) * (z - a.z) / (b.z - a.z));
            }
        }
        return cuts.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static double[] depth(List<Point> polygon, double x) {
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < polygon.size(); i++) {
            Point a = polygon.get(i), b = polygon.get((i + 1) % polygon.size());
            if (x < Math.min(a.x, b.x) - EPS || x > Math.max(a.x, b.x) + EPS) continue;
            if (Math.abs(a.x - b.x) < EPS) {
                min = Math.min(min, Math.min(a.z, b.z));
                max = Math.max(max, Math.max(a.z, b.z));
            } else {
                double z = a.z + (b.z - a.z) * (x - a.x) / (b.x - a.x);
                min = Math.min(min, z);
                max = Math.max(max, z);
            }
        }
        return new double[]{min, max};
    }

    private static void box(Map<BlockPos, List<VoxelShape>> solids, Map<BlockPos, List<VoxelShape>> seats,
                            boolean seat, double x0, double y0, double z0, double x1, double y1, double z1) {
        if (x1 - x0 < EPS || y1 - y0 < EPS || z1 - z0 < EPS) return;
        for (int x = cell(x0); x <= cell(x1 - EPS); x++) {
            for (int y = cell(y0); y <= cell(y1 - EPS); y++) {
                for (int z = cell(z0); z <= cell(z1 - EPS); z++) {
                    var pos = new BlockPos(x, y, z);
                    var shape = Shapes.box(Math.max(0, x0 / 16 - x), Math.max(0, y0 / 16 - y), Math.max(0, z0 / 16 - z),
                            Math.min(1, x1 / 16 - x), Math.min(1, y1 / 16 - y), Math.min(1, z1 / 16 - z));
                    if (shape.isEmpty()) continue;
                    solids.computeIfAbsent(pos, ignored -> new ArrayList<>()).add(shape);
                    if (seat) seats.computeIfAbsent(pos, ignored -> new ArrayList<>()).add(shape);
                }
            }
        }
    }

    private static int cell(double modelCoordinate) {
        return (int) Math.floor(modelCoordinate / 16);
    }
}
