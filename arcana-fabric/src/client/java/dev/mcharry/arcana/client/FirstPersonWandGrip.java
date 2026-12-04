package dev.mcharry.arcana.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** The 26.3 first-person wrist binding. All transforms are local to vanilla's view/bob stack. */
public final class FirstPersonWandGrip {
    private static final float PIXEL = 1f / 16;
    private static final float DEGREES = (float) Math.PI / 180;
    private static final Grip STARLIGHT = new Grip(8, 4.55f, 8);
    private static final Grip STRAIGHT = new Grip(8.13f, 4.55f, 8);
    private static final Grip BELLATRIX = new Grip(6.23f, 4.73f, 8.24f);
    private static final Grip KRUM = new Grip(6.23f, 4.45f, 8.24f);
    private static final Grip HAGRID = new Grip(7.44f, 5.09f, 8);
    private static final Grip BLACKTHORN = new Grip(8.20f, 4.46f, 7.96f);
    private static final Grip VOLDEMORT = new Grip(7.73f, 4.81f, 8.15f);
    private static final Grip ELDER = new Grip(8.13f, 4.98f, 8);
    private static final Grip LUCIUS = new Grip(8.13f, 5.31f, 8);
    private static final Binding RIGHT = new Binding(1);
    private static final Binding LEFT = new Binding(-1);

    private FirstPersonWandGrip() {}

    /** Coordinates in the unmodified cuboid models, in model pixels. Null leaves unknown item models to vanilla. */
    public static Grip forModel(String namespace, String path) {
        if (!"arcana".equals(namespace)) return null;
        return switch (path) {
            case "wand" -> STARLIGHT;
            case "wand_bellatrix" -> BELLATRIX;
            case "wand_krum" -> KRUM;
            case "wand_hagrid" -> HAGRID;
            case "wand_harry_blackthorn", "wand_pettigrew" -> BLACKTHORN;
            case "wand_voldemort" -> VOLDEMORT;
            case "wand_elder" -> ELDER;
            case "wand_lucius" -> LUCIUS;
            case "wand_cedric", "wand_cho", "wand_draco", "wand_fleur", "wand_ginny", "wand_harry_holly",
                    "wand_hermione", "wand_james", "wand_lily", "wand_lockhart", "wand_lupin", "wand_mcgonagall",
                    "wand_neville", "wand_newt", "wand_quirrell", "wand_ron_ash", "wand_ron_willow", "wand_sirius",
                    "wand_slughorn", "wand_snape", "wand_trelawney", "wand_umbridge" -> STRAIGHT;
            default -> null;
        };
    }

    public record Grip(float x, float y, float z) {
        Vector3f modelPoint() { return new Vector3f(x * PIXEL, y * PIXEL, z * PIXEL); }
    }

    public record Rig(Matrix4fc wrist, Matrix4fc arm, Matrix4fc item, Vector3f palm, Grip grip, boolean left) {
        /** Reconstruct the audited vanilla display matrix for the trace and standalone regression. */
        public Matrix4f bakedItem(Matrix4fc itemSubmission) {
            return new Matrix4f(itemSubmission).mul((left ? LEFT : RIGHT).display);
        }

        public Vector3f armGrip(Matrix4fc armSubmission) {
            return armSubmission.transformPosition(palm, new Vector3f());
        }

        public Vector3f wandGrip(Matrix4fc itemSubmission) {
            return bakedItem(itemSubmission).transformPosition(grip.modelPoint());
        }
    }

    public static Rig bind(boolean left, boolean slim, float equip, float swing, SpellMotionCatalog.Pose pose, Grip grip) {
        Binding binding = left ? LEFT : RIGHT;
        float side = binding.side;
        // AvatarRenderer.renderHand resets the part to (+/-5, 2, 0) pixels and gives it +/-0.1 rad roll.
        // PlayerModel's distal cube spans y=-2..10; the palm is inside its last two pixels.
        Vector3f palm = new Vector3f(slim ? binding.slimPalm : binding.widePalm);
        Matrix4f nativeArm = nativeArm(side, equip, swing);
        Vector3f position = nativeArm.transformPosition(palm, new Vector3f());
        Matrix4f wrist = new Matrix4f();
        if (pose != null) {
            position.add(pose.lateral() * side * .72f, pose.rise() * .80f, -pose.forward() * .63f);
            wrist.rotateY(pose.yaw() * side * .50f * DEGREES)
                    .rotateX(pose.pitch() * .34f * DEGREES)
                    .rotateZ(pose.roll() * side * .61f * DEGREES);
        }
        wrist.mul(nativeArm).setTranslation(position);

        // Both branches have exactly the same moving wrist parent. Undo the stock display transform at
        // item submission because ItemStackRenderState reapplies it (and recenters raw cuboid vertices).
        Matrix4f arm = new Matrix4f(wrist).translate(-palm.x, -palm.y, -palm.z);
        Matrix4f item = new Matrix4f(wrist).mul(binding.restItemAxes)
                .translate(-grip.x * PIXEL, -grip.y * PIXEL, -grip.z * PIXEL).mul(binding.inverseDisplay);
        return new Rig(wrist, arm, item, palm, grip, left);
    }

    private static Matrix4f nativeArm(float side, float equip, float swing) {
        // FirstPersonHandsAndItemsRenderer.renderPlayerArm at 26.3 bytecode offsets 28..226.
        // This is the arm matrix, not applyItemArmTransform's independent stock item translation.
        float root = Mth.sqrt(swing);
        float a = Mth.sin(root * (float) Math.PI);
        float b = Mth.sin(root * (float) Math.TAU);
        float c = Mth.sin(swing * (float) Math.PI);
        float d = Mth.sin(swing * swing * (float) Math.PI);
        return new Matrix4f().translation(side * (.64000005f - .3f * a), -.6f + .4f * b - .6f * equip, -.71999997f - .4f * c)
                .rotateY(side * 45 * DEGREES).rotateY(side * a * 70 * DEGREES).rotateZ(side * d * -20 * DEGREES)
                .translate(-side, 3.6f, 3.5f).rotateZ(side * 120 * DEGREES).rotateX(200 * DEGREES)
                .rotateY(side * -135 * DEGREES).translate(side * 5.6f, 0, 0);
    }

    private static final class Binding {
        final int side;
        final Vector3f widePalm;
        final Vector3f slimPalm;
        final Matrix4fc display;
        final Matrix4fc inverseDisplay;
        final Matrix4fc restItemAxes;

        Binding(int side) {
            this.side = side;
            var armPart = new Matrix4f().translation(-side * 5 * PIXEL, 2 * PIXEL, 0).rotateZ(side * .1f);
            widePalm = armPart.transformPosition(-side * PIXEL, 8.5f * PIXEL, 0, new Vector3f());
            slimPalm = armPart.transformPosition(-side * .5f * PIXEL, 8.5f * PIXEL, 0, new Vector3f());
            // Every bundled wand uses these display values. Feed the authored transform through the
            // same native left-hand mirroring, scale and model-origin shift used at item submission.
            var authored = new ItemTransform(new Vector3f(4, -side * 90, side * 33),
                    new Vector3f(1.8f * PIXEL, 4.3f * PIXEL, .4f * PIXEL), new Vector3f(.98f, 1.1f, .98f));
            PoseStack baked = new PoseStack();
            authored.apply(side < 0, baked.last());
            display = new Matrix4f(baked.last().pose());
            inverseDisplay = new Matrix4f(display).invertAffine();
            // Aim slightly inward at rest and conjugate the mounted right-hand axes across X for the
            // left hand. This mirrors the direction without reflecting geometry or reversing culling.
            restItemAxes = nativeArm(side, 0, 0).setTranslation(0, 0, 0).invertAffine()
                    .rotateZ(side * 12 * DEGREES).rotateXYZ(4 * DEGREES, -side * 90 * DEGREES, side * 33 * DEGREES)
                    .scale(.98f, 1.1f, .98f);
        }
    }
}
