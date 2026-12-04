package dev.mcharry.arcana.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.world.entity.HumanoidArm;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Standalone: checks the first-person bind without starting Minecraft. */
public final class FirstPersonWandGripRegression {
    private static final float EPS = 2e-5f;

    public static void main(String[] args) throws IOException, ReflectiveOperationException {
        checkNativeArm();
        var assets = Path.of(args.length == 0 ? "." : args[0]).resolve("src/main/resources/assets/arcana");
        int models = 0;
        try (var definitions = Files.list(assets.resolve("items"))) {
            for (Path definition : definitions.filter(p -> p.getFileName().toString().matches("wand(?:_.+)?\\.json")).toList()) {
                testModel(assets, definition);
                models++;
            }
        }
        require(models == 31, "Starlight and all 30 named variants were not checked: " + models);
        require(FirstPersonWandGrip.forModel("minecraft", "wand") == null, "non-Arcana model accepted");
        require(FirstPersonWandGrip.forModel("arcana", "wand_unknown") == null, "unknown model accepted");
        require(FirstPersonWandGrip.forModel("arcana", "wand_bellatrix").x() < 7, "curved handle lost its offset");
        System.out.println("First-person wand grip regression passed (" + models + " wand models).");
    }

    private static void checkNativeArm() throws ReflectiveOperationException {
        var renderer = new FirstPersonHandsAndItemsRenderer(null);
        var nativeArm = FirstPersonHandsAndItemsRenderer.class.getDeclaredMethod("renderPlayerArm", PoseStack.class,
                SubmitNodeCollector.class, int.class, float.class, float.class, HumanoidArm.class, PlayerRenderState.class);
        nativeArm.setAccessible(true);
        // The native method mutates the stack, then skips submitting geometry for an empty player state.
        var player = new PlayerRenderState();
        var grip = FirstPersonWandGrip.forModel("arcana", "wand");
        for (var arm : HumanoidArm.values()) {
            for (float equip : new float[]{0, .35f, 1}) {
                for (float swing : new float[]{0, .18f, .62f, 1}) {
                    var nativePose = new PoseStack();
                    nativeArm.invoke(renderer, nativePose, null, 0, equip, swing, arm, player);
                    var actual = FirstPersonWandGrip.bind(arm == HumanoidArm.LEFT, false, equip, swing, null, grip).arm();
                    require(actual.equals(nativePose.last().pose(), EPS),
                            "idle arm differs from 26.3 native " + arm + " equip=" + equip + " swing=" + swing);
                }
            }
        }
    }

    private static void testModel(Path assets, Path definition) throws IOException {
        String id = definition.getFileName().toString().replace(".json", "");
        var grip = FirstPersonWandGrip.forModel("arcana", id);
        require(grip != null, "no first-person bind for " + id);
        var dispatch = read(definition).getAsJsonObject("model");
        require("minecraft:model".equals(dispatch.get("type").getAsString()) && !dispatch.has("transformation"),
                "wand layer is no longer a plain untransformed cuboid: " + id);
        String model = dispatch.get("model").getAsString();
        var geometry = read(assets.resolve("models").resolve(model.substring("arcana:".length()) + ".json"));
        var point = new Vector3f(grip.x(), grip.y(), grip.z());
        boolean insideHandle = false;
        float tipY = Float.NEGATIVE_INFINITY;
        for (var value : geometry.getAsJsonArray("elements")) {
            var element = value.getAsJsonObject();
            var from = values(element.getAsJsonArray("from"));
            var to = values(element.getAsJsonArray("to"));
            tipY = Math.max(tipY, to.y);
            insideHandle |= !element.has("rotation") && point.x > from.x && point.x < to.x
                    && point.y > from.y && point.y < to.y && point.z > from.z && point.z < to.z;
        }
        require(insideHandle, "grip is not inside a physical handle cuboid: " + id);

        for (boolean slim : new boolean[]{false, true}) {
            for (float equip : new float[]{0, .35f, .9f}) {
                for (float swing : new float[]{0, .18f, .62f}) {
                    checkPose(id, geometry, grip, tipY, slim, equip, swing, null);
                    checkPose(id, geometry, grip, tipY, slim, equip, swing,
                            new SpellMotionCatalog.Pose(-78, 52, -57, -.12f, .12f, .34f));
                }
            }
        }
    }

    private static void checkPose(String id, JsonObject geometry, FirstPersonWandGrip.Grip grip, float tipY,
                                  boolean slim, float equip, float swing, SpellMotionCatalog.Pose pose) {
        var right = FirstPersonWandGrip.bind(false, slim, equip, swing, pose, grip);
        var left = FirstPersonWandGrip.bind(true, slim, equip, swing, pose, grip);
        var rightItem = bake(right, geometry);
        var leftItem = bake(left, geometry);
        var mirror = new Vector3f(-1, 1, 1);
        var rightPalm = right.armGrip(right.arm());
        var leftPalm = left.armGrip(left.arm());
        // The common binding must coincide with the actual separately calculated arm and item anchors.
        near(rightPalm, rightItem.transformPosition(grip.modelPoint()), id + " right anchor");
        near(leftPalm, leftItem.transformPosition(grip.modelPoint()), id + " left anchor");
        near(rightPalm.mul(mirror, new Vector3f()), leftPalm, id + " mirrored palm");
        var rightAxis = rightItem.transformDirection(0, 1, 0, new Vector3f());
        var leftAxis = leftItem.transformDirection(0, 1, 0, new Vector3f());
        near(rightAxis.mul(mirror, new Vector3f()), leftAxis, id + " mirrored wand axis");
        require(rightItem.determinant3x3() > 0 && leftItem.determinant3x3() > 0, id + " reversed winding");

        var rest = FirstPersonWandGrip.bind(false, slim, 0, 0, null, grip);
        var rigidRestAxis = new Matrix4f(rest.wrist()).invertAffine().mul(bake(rest, geometry))
                .transformDirection(0, 1, 0, new Vector3f());
        var rigidAxis = new Matrix4f(right.wrist()).invertAffine().mul(rightItem)
                .transformDirection(0, 1, 0, new Vector3f());
        near(rigidRestAxis, rigidAxis, id + " relative wand orientation drift");
        if (pose == null && swing == 0) {
            var expected = rest.armGrip(rest.arm()).add(0, -.6f * equip, 0);
            near(expected, rightPalm, id + " native equip offset");
        }
        if (pose != null) {
            var uncast = FirstPersonWandGrip.bind(false, slim, equip, swing, null, grip);
            var tip = grip.modelPoint().setComponent(1, tipY / 16);
            float motion = rightItem.transformPosition(tip, new Vector3f())
                    .distance(bake(uncast, geometry).transformPosition(tip, new Vector3f()));
            require(motion > .18f, id + " cast does not move the visible tip");
        }

        var bobbedView = new Matrix4f().translation(.021f, -.038f, 0).rotateX(.046f).rotateZ(-.021f);
        for (float fov : new float[]{45, 70, 105}) {
            var camera = new Matrix4f().perspective((float) Math.toRadians(fov), 16f / 9f, .05f, 256).mul(bobbedView);
            near(project(camera, rightPalm), project(camera, rightItem.transformPosition(grip.modelPoint())),
                    id + " grip shifted after view bob and FOV " + fov);
        }
    }

    private static Matrix4f bake(FirstPersonWandGrip.Rig rig, JsonObject geometry) {
        var displays = geometry.getAsJsonObject("display");
        var json = displays.getAsJsonObject(rig.left() ? "firstperson_lefthand" : "firstperson_righthand");
        var nativeTransform = new ItemTransform(values(json.getAsJsonArray("rotation")),
                values(json.getAsJsonArray("translation")).div(16), values(json.getAsJsonArray("scale")));
        PoseStack matrices = new PoseStack();
        matrices.mulPose(rig.item());
        nativeTransform.apply(rig.left(), matrices.last());
        return new Matrix4f(matrices.last().pose());
    }

    private static Vector3f project(Matrix4fc projection, Vector3f position) {
        var projected = projection.transform(new Vector4f(position, 1));
        require(projected.w > 0, "wrist is behind the hand camera");
        return new Vector3f(projected.x, projected.y, projected.z).div(projected.w);
    }

    private static JsonObject read(Path path) throws IOException {
        try (var reader = Files.newBufferedReader(path)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static Vector3f values(JsonArray array) {
        return new Vector3f(array.get(0).getAsFloat(), array.get(1).getAsFloat(), array.get(2).getAsFloat());
    }

    private static void near(Vector3f expected, Vector3f actual, String description) {
        require(expected.distance(actual) < EPS, description + ": expected " + expected + ", got " + actual);
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
