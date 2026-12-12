package dev.mcharry.arcana.client.entity;

import static dev.mcharry.arcana.client.entity.PatronusMesh.rib;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.mcharry.arcana.entity.PatronusForm;
import dev.mcharry.arcana.entity.PatronusForm.Shape;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;

/** The models are authored in sixteenths of a block. All silhouettes use curved, translucent surfaces. */
final class PatronusModel {
    private enum Motion { STILL, HEAD, TAIL, LEG, ANKLE, WING }
    private record Part(PatronusMesh mesh, float x, float y, float z, float lean, Motion motion, int index, List<Part> children) {
        void draw(PoseStack pose, VertexConsumer output, float time, float stride, float fade, float channel) {
            pose.pushPose();
            pose.translate(x, y, z);
            float gait = Mth.cos(stride + (index == 1 || index == 2 ? Mth.PI : 0));
            switch (motion) {
                case HEAD -> {
                    pose.rotate(Axis.XP, .055f * Mth.sin(time * .22f));
                    pose.rotate(Axis.YP, .10f * Mth.sin(time * .14f));
                }
                case TAIL -> pose.rotate(Axis.YP, .21f * Mth.sin(time * .26f));
                case LEG -> pose.rotate(Axis.XP, gait * (.25f + .22f * channel));
                case ANKLE -> pose.rotate(Axis.XP, Math.max(0, -gait) * (.28f + .21f * channel));
                case WING -> pose.rotate(Axis.ZP, index * (.17f + Mth.cos(time * .37f) * (.47f + .16f * channel)));
                case STILL -> { }
            }
            if (lean != 0) pose.rotate(Axis.XP, lean);
            mesh.draw(pose.last(), output, time, fade, channel);
            for (Part child : children) child.draw(pose, output, time, stride, fade, channel);
            pose.popPose();
        }
    }

    private record Body(double width, double length, double depth, double leg, double paw, double head, double muzzle, double neck) {}
    private final List<Part> parts = new ArrayList<>();
    private final float wakeHeight;

    PatronusModel(PatronusForm form) {
        wakeHeight = switch (form.shape()) {
            case SWAN, OWL, RAPTOR, RAVEN, PHOENIX -> bird(form);
            default -> quadruped(form);
        };
    }

    void draw(PoseStack.Pose transform, VertexConsumer output, float time, float fade, float channel) {
        PoseStack pose = new PoseStack();
        pose.last().set(transform);
        pose.scale(1f / 16, 1f / 16, 1f / 16);
        float stride = time * .49f;
        for (Part part : parts) part.draw(pose, output, time, stride, fade, channel);
        wake(pose.last(), output, time, fade, channel);
    }

    private float quadruped(PatronusForm form) {
        Shape shape = form.shape();
        Body b = switch (shape) {
            case STAG -> new Body(8.2, 19, 10, 12.5, .86, 2.65, 4.5, 8.2);
            case DEER -> new Body(7.1, 17.4, 9, 12, .73, 2.48, 4, 7.2);
            case GOAT -> new Body(7.2, 15, 8.5, 8, .9, 2.55, 3.65, 4.4);
            case HORSE, UNICORN, THESTRAL -> new Body(9.6, 20, 11, 13, 1.12, 3.05, 5.7, 8.6);
            case HIPPOGRIFF -> new Body(8.8, 19, 10.5, 12, 1.1, 2.95, 5, 6.3);
            case BEAR -> new Body(11.8, 21, 12.5, 6.8, 1.58, 3.42, 4.7, 2.2);
            case RHINO, ELEPHANT, MAMMOTH -> new Body(13, 20.5, 13.2, 7.8, 1.85, 4, 4.6, 2.8);
            case BOAR, SHEEP -> new Body(9.9, 14.2, 9.8, 5.7, .89, 2.9, 4.1, 1.9);
            case HOUND, CERBERUS -> new Body(7.5, 14.7, 8.8, 8.2, .98, 2.62, 4.75, 3.65);
            case HARE, SQUIRREL, RAT, HEDGEHOG -> new Body(6.8, 10.1, 7.25, 3.2, .88, 2.21, 2.13, 2);
            case MUSTELID, LIZARD -> new Body(6, 16, 5, 3, .89, 2.25, 3.8, .85);
            case DRAGON -> new Body(9, 18.5, 9, 6.2, 1.25, 2.9, 5.9, 3.5);
            default -> new Body(7.3, 15.1, 7.85, form == PatronusForm.CHEETAH ? 10.2 : 7.1, .96, 2.46, 3.15, 2.6);
        };
        double bodyY = -b.leg - b.depth * .48;
        double chest = -b.length * .30, rump = b.length * .31;
        double width = b.width * .5, depth = b.depth * .5;
        add(new PatronusMesh().sweep(
                rib(0, bodyY - .18, -b.length * .55, .05, .06),
                rib(0, bodyY, chest, width * .89, depth * .99),
                rib(0, bodyY + .2, -b.length * .10, width, depth),
                rib(0, bodyY - .2, b.length * .14, width * .84, depth * .75),
                rib(0, bodyY - .52, rump, width * .93, depth * .87),
                rib(0, bodyY - .9, b.length * .52, .05, .07)), 0, 0, 0, 0, Motion.STILL, 0);
        double headY = bodyY - depth * .59 - b.neck;
        double headZ = chest - (b.neck > 6 ? 3.05 : 2.65);
        add(new PatronusMesh().sweep(
                rib(0, bodyY + depth * .66, chest - .05, .08, .08),
                rib(0, bodyY, chest - .1, width * .79, depth * .78),
                rib(0, (headY + bodyY) * .5, chest - .7, b.head * .76, b.head * 1.04),
                rib(0, headY + 1.5, headZ + .42, b.head * .54, b.head * .60),
                rib(0, headY - .5, headZ, .12, .14)), 0, 0, 0, 0, Motion.STILL, 0);
        add(face(b, form), 0, headY, headZ, 0, Motion.HEAD, 0);
        if (shape == Shape.CERBERUS) for (int side : new int[]{-1, 1}) {
            add(new PatronusMesh().sweep(rib(0, bodyY, chest, 1.6, 1.9),
                    rib(side * 2.6, headY + 4, chest - .8, 1.85, 1.9),
                    rib(side * 5.1, headY + 1, headZ + 1, 1.6, 1.9)), 0, 0, 0, 0, Motion.STILL, 0);
            add(face(b, form), side * 5.1, headY + 1.8, headZ, 0, Motion.HEAD, 0);
        }

        for (int i = 0; i < 4; i++) legs(b, i, b.neck > 4.2, i < 2 ? chest : rump);
        add(tail(shape), 0, bodyY - depth * .43, b.length * .47, 0, Motion.TAIL, 0);
        if (shape == Shape.THESTRAL || shape == Shape.HIPPOGRIFF || shape == Shape.DRAGON) {
            wings(width * .77, bodyY - depth * .65, chest, shape == Shape.DRAGON ? 23 : 17, shape == Shape.HIPPOGRIFF);
        }
        if (shape == Shape.HEDGEHOG) {
            var quills = new PatronusMesh();
            for (int row = -2; row <= 4; row++) for (int col = -2; col <= 2; col++) {
                quills.detail(1.33f, rib(col * .94, bodyY - depth + .35, row * .92, .37, .4),
                        rib(col * 1.26, bodyY - depth - 1.8, row * .98 + .7, .014, .014));
            }
            add(quills, 0, 0, 0, 0, Motion.STILL, 0);
        }
        return (float) bodyY;
    }

    private void legs(Body b, int i, boolean longLeg, double hipZ) {
        boolean front = i < 2;
        double x = (i % 2 == 0 ? -1 : 1) * b.width * .34;
        double thigh = b.depth * (front ? .3 : .36);
        double knee = b.leg * .49 + thigh * .74;
        double bend = b.leg * (front ? -.04 : -.23);
        var upper = new PatronusMesh().sweep(rib(0, -thigh * .63, .25, .06, .08),
                rib(0, 0, .2, b.paw * 1.22, b.paw * 1.65),
                rib(0, knee * .52, bend * .48, b.paw * .78, b.paw * .99),
                rib(0, knee + .28, bend, b.paw * .51, b.paw * .59));
        double length = b.leg + thigh - knee;
        double ankle = front ? b.leg * .08 : b.leg * .32;
        var lower = new PatronusMesh().sweep(rib(0, -.7, 0, b.paw * .53, b.paw * .54),
                rib(0, length * .48, ankle * .65, b.paw * .37, b.paw * .43),
                rib(0, length - .6, ankle, b.paw * .50, b.paw * .58),
                rib(0, length + .17, ankle - .22, b.paw * .28, b.paw * .35));
        lower.ellipsoid(0, length - .19, ankle - (longLeg ? .23 : .53), b.paw * .66, .63, b.paw * (longLeg ? .92 : 1.3));
        Part foot = part(lower, 0, knee, bend, 0, Motion.ANKLE, i, List.of());
        parts.add(part(upper, x, -b.leg - thigh, hipZ, 0, Motion.LEG, i, List.of(foot)));
    }

    private static PatronusMesh face(Body b, PatronusForm form) {
        Shape shape = form.shape();
        double h = b.head;
        boolean deer = shape == Shape.STAG || shape == Shape.DEER || shape == Shape.UNICORN || shape == Shape.HORSE;
        double muzzle = deer ? .49 : .64;
        var mesh = new PatronusMesh().sweep(rib(0, .65, h * 1.25, .07, .09),
                rib(0, -.15, h * .37, h * .86, h * .94),
                rib(0, -.1, -h * .47, h * .83, h * .76),
                rib(0, h * .33, -b.muzzle * .73, h * muzzle, h * .51),
                rib(0, h * .42, -b.muzzle, h * muzzle * .78, h * .36),
                rib(0, h * .43, -b.muzzle - .55, .08, .09));
        for (int side : new int[]{-1, 1}) {
            mesh.detail(2.1f, rib(side * h * .78, -h * .29, -.63, .075, .10),
                    rib(side * h * .86, -h * .28, -1.03, .26, .23), rib(side * h * .71, -h * .28, -1.46, .09, .08));
            switch (shape) {
                case HARE -> ear(mesh, side, h, 2.0, 7.6, 1.0);
                case STAG, DEER, GOAT -> ear(mesh, side, h, 3.4, 2.35, 1.12);
                case CAT, LYNX, FOX, HOUND, CERBERUS, THESTRAL -> ear(mesh, side, h, shape == Shape.FOX ? 1.65 : .94,
                        form == PatronusForm.DOG ? 1.55 : 3.45, shape == Shape.LYNX ? .70 : .96);
                case HORSE, UNICORN, HIPPOGRIFF -> ear(mesh, side, h, .93, 3.18, .76);
                case ELEPHANT, MAMMOTH -> mesh.sweep(rib(side * h * .62, -1, 1, 1.6, 1.9),
                        rib(side * h * 1.23, -.8, 1.15, 2.85, 3.25), rib(side * h * 1.83, .8, 1.44, .2, .4));
                case BEAR, RAT, MUSTELID, SQUIRREL, SHEEP, BOAR -> mesh.ellipsoid(side * h * .68, -h * .61, h * .3, .94, 1.23, .56);
                default -> { }
            }
            switch (shape) {
                case STAG -> antler(mesh, side);
                case GOAT, DRAGON -> mesh.detail(1.48f, rib(side * h * .56, -h * .54, 1.03, .6, .61),
                        rib(side * (h * .62 + .35), -h - 2.43, 2.2, .33, .39),
                        rib(side * (h * .69 + .92), -h - 3.8, 4.0, .02, .03));
                case ELEPHANT, MAMMOTH -> mesh.detail(1.55f, rib(side * 2.38, 1.75, -b.muzzle * .7, .54, .55),
                        rib(side * 2.99, 3.35, -b.muzzle - 2, .39, .39),
                        rib(side * 3.8, shape == Shape.MAMMOTH ? 1.2 : 2.2, -b.muzzle - (shape == Shape.MAMMOTH ? 6.5 : 3.8), .02, .02));
                case BOAR -> mesh.detail(1.5f, rib(side * h * .61, 1.25, -b.muzzle * .69, .38, .38),
                        rib(side * (h * .89 + .28), -.5, -b.muzzle, .022, .022));
                default -> { }
            }
        }
        switch (shape) {
            case UNICORN -> mesh.detail(1.62f, rib(0, -h * .74, -.4, .66, .65),
                    rib(0, -h - 2.58, -2.05, .41, .41), rib(0, -h - 5.15, -3.12, .02, .023));
            case RHINO -> mesh.detail(1.42f, rib(0, .36, -b.muzzle + .5, .96, 1.22),
                    rib(0, -1.94, -b.muzzle - .44, .68, .81), rib(0, -4.68, -b.muzzle + .2, .04, .05));
            case ELEPHANT, MAMMOTH -> mesh.sweep(rib(0, .62, -b.muzzle, 1.58, 1.52),
                    rib(0, 4.33, -b.muzzle - 1.46, 1.26, 1.32), rib(0, 7.9, -b.muzzle - .3, .96, .92),
                    rib(0, 10.12, -b.muzzle - 2.6, .68, .69), rib(0, 9.48, -b.muzzle - 4.03, .22, .24));
            case LION -> mesh.sweep(rib(0, -.22, -1.93, .7, .8), rib(0, .8, .67, h * 1.51, h * 1.83),
                    rib(0, 1.95, 3.02, h * 1.58, h * 1.36), rib(0, 3.4, 5.3, .24, .48));
            default -> { }
        }
        return mesh;
    }

    private static void ear(PatronusMesh mesh, int side, double head, double spread, double length, double width) {
        mesh.detail(1.25f, rib(side * head * .63, -head * .61, .52, width * .62, .31),
                rib(side * (head * .7 + spread * .37), -head * .66 - length * .51, 1.08, width * .79, .37),
                rib(side * (head * .69 + spread), -head * .66 - length, 1.95, .018, .027));
    }

    private static void antler(PatronusMesh mesh, int side) {
        mesh.detail(1.63f, rib(side * 1.24, -1.85, .73, .53, .52), rib(side * 2.5, -4.6, 1.28, .44, .45),
                rib(side * 4.33, -6.32, 2.77, .37, .41), rib(side * 5.42, -8.75, 4.42, .31, .32),
                rib(side * 5.75, -11.13, 5.81, .20, .21), rib(side * 5.26, -13.44, 5.22, .022, .028));
        mesh.detail(1.54f, rib(side * 2.2, -4.05, 1.15, .39, .35), rib(side * 2.66, -6.25, -.36, .28, .29),
                rib(side * 2.34, -7.88, -1.47, .19, .18), rib(side * 2.51, -9.52, -1.14, .022, .025));
        mesh.detail(1.49f, rib(side * 4.0, -6.0, 2.54, .36, .34), rib(side * 4.42, -8.09, 1.06, .23, .26),
                rib(side * 4.31, -10.74, .75, .022, .024));
        mesh.detail(1.49f, rib(side * 5.33, -8.67, 4.34, .31, .31), rib(side * 6.77, -10.2, 4.36, .23, .22),
                rib(side * 7.22, -12.52, 3.97, .023, .028));
        mesh.detail(1.47f, rib(side * 5.67, -10.51, 5.62, .24, .25), rib(side * 6.52, -12.19, 6.42, .16, .18),
                rib(side * 7.25, -13.38, 6.25, .022, .025));
    }

    private static PatronusMesh tail(Shape shape) {
        double length = switch (shape) {
            case FOX, SQUIRREL, DRAGON -> 14;
            case HORSE, THESTRAL, UNICORN, MUSTELID, RAT, CAT, LIZARD, LION -> 10;
            case HOUND, CERBERUS, LYNX -> 6.4;
            default -> 3.8;
        };
        double spread = shape == Shape.FOX || shape == Shape.SQUIRREL ? 1.8 : .79;
        double lift = shape == Shape.SQUIRREL ? -9 : shape == Shape.HOUND || shape == Shape.CAT || shape == Shape.FOX ? -2.55 : 1.45;
        return new PatronusMesh().sweep(rib(0, 0, -.95, .83, .78), rib(0, lift * .55, length * .29, spread, spread * .88),
                rib(.55, lift, length * .72, spread * .76, spread * .7), rib(.22, lift * .8, length, .027, .033));
    }

    private float bird(PatronusForm form) {
        Shape shape = form.shape();
        double y = shape == Shape.SWAN ? -11 : -16;
        add(new PatronusMesh().sweep(rib(0, y + .1, -7.0, .06, .06), rib(0, y, -4, 3.35, 3.0),
                rib(0, y + .4, .4, shape == Shape.OWL ? 4.2 : 3.5, 3.24), rib(0, y + 1.25, 5.0, 2.3, 1.5),
                rib(0, y + 1.61, 7.2, .06, .06)), 0, 0, 0, 0, Motion.STILL, 0);
        double lift = shape == Shape.SWAN ? 8.5 : 2.58;
        add(new PatronusMesh().sweep(rib(0, y + 1.05, -4.88, 1.8, 2.1),
                rib(0, y - lift * .26, -6.65, 1.46, 1.58), rib(0, y - lift * .61, -6.43, 1.02, 1.12),
                rib(0, y - lift, -7.21, 1.3, 1.27)), 0, 0, 0, 0, Motion.STILL, 0);
        var head = new PatronusMesh().ellipsoid(0, -.64, 0, shape == Shape.OWL ? 3.22 : 2.14, 2.12, 2.56);
        head.detail(1.38f, rib(0, -.35, -1.43, 1.2, .81), rib(0, -.34, -3, .75, .51),
                rib(0, shape == Shape.SWAN ? -.43 : .5, shape == Shape.SWAN ? -5.21 : -4.38, .022, .025));
        for (int side : new int[]{-1, 1}) {
            if (shape == Shape.OWL || shape == Shape.PHOENIX) ear(head, side, 2.49, 1.05, 2.43, .71);
            head.detail(2.18f, rib(side * (shape == Shape.OWL ? 1.5 : 1.94), -.93, -2.05, .18, .20),
                    rib(side * (shape == Shape.OWL ? 1.65 : 2.02), -.94, -2.33, .21, .21));
        }
        add(head, 0, y - lift, -7.34, 0, Motion.HEAD, 0);
        double span = switch (shape) { case PHOENIX -> 24; case RAPTOR -> 20; case SWAN -> 17; default -> 14; };
        wings(2.64, y - 1.12, -3.42, span, true);
        var plumes = new PatronusMesh();
        int length = shape == Shape.PHOENIX ? 24 : form == PatronusForm.MAGPIE ? 15 : 8;
        for (int i = -3; i <= 3; i++) {
            double end = length - Math.abs(i) * 1.72;
            plumes.detail(1.18f, rib(i * .44, 0, 0, .68, .27), rib(i * .84, 1, end * .39, .83, .27),
                    rib(i * 1.49 + .24, 2.15, end * .79, .52, .18), rib(i * 1.34 + .87, 1.44, end, .022, .027));
        }
        add(plumes, 0, y + 1.0, 5.2, 0, Motion.TAIL, 0);
        return (float) y;
    }

    private void wings(double x, double y, double z, double span, boolean feathered) {
        for (int side : new int[]{-1, 1}) {
            var wing = new PatronusMesh().sweep(rib(0, .3, 2.2, .44, 1.78),
                    rib(side * span * .28, -.5, 1.65, 1.03, 3.87), rib(side * span * .53, -.23, 2.73, .79, 3.49),
                    rib(side * span * .78, .32, 5.13, .43, 2.2), rib(side * span, .65, 8.04, .04, .06));
            for (int i = 0; i < (feathered ? 10 : 5); i++) {
                double ratio = feathered ? i / 10.0 : i / 5.0;
                double root = span * (.06 + ratio * .71);
                double tip = span * (.25 + ratio * .80);
                double featherDepth = feathered ? 8.9 + ratio * 2.1 : 8.1 + ratio * 2;
                wing.detail(feathered ? 1.26f : 1.40f, rib(side * root, 0, 4.09 + ratio * .97, .66, .34),
                        rib(side * Mth.lerp(.44, root, tip), .2, featherDepth * .76, feathered ? 1.0 : .80, .22),
                        rib(side * Mth.lerp(.83, root, tip), .37, featherDepth * .99, .60, .18),
                        rib(side * tip, .5, featherDepth + .47, .018, .025));
            }
            add(wing, side * x, y, z, 0, Motion.WING, side);
        }
    }

    private void wake(PoseStack.Pose pose, VertexConsumer output, float time, float fade, float channel) {
        float length = 18 + channel * 11;
        for (int w = 0; w < 4; w++) {
            for (int i = 0; i < 22; i++) {
                float a = i / 22f, b = (i + 1) / 22f;
                filament(pose, output, a, -1, w, time, length, fade, channel);
                filament(pose, output, a, 1, w, time, length, fade, channel);
                filament(pose, output, b, 1, w, time, length, fade, channel);
                filament(pose, output, b, -1, w, time, length, fade, channel);
            }
        }
    }

    private void filament(PoseStack.Pose pose, VertexConsumer output, float along, int side, int strand,
                          float time, float length, float fade, float channel) {
        float spiral = strand * 1.57f + along * 4.4f - time * .14f;
        float spread = (2.1f + along * (3.8f + channel * 1.4f)) * (1 - along * .47f);
        float ribbon = (.18f + channel * .24f) * (1 - along) * Mth.sin(Mth.PI * along);
        float x = Mth.sin(spiral) * (spread + side * ribbon);
        float y = wakeHeight + 2.6f * along + Mth.cos(spiral) * (spread + side * ribbon) * .72f;
        float z = 3.2f + along * length;
        int alpha = (int) ((87 + channel * 53) * fade * Mth.sin(Mth.PI * along) * (1 - along));
        output.addVertex(pose, x, y, z).setColor(alpha << 24 | 0xbbeeff).setUv(along, side == 1 ? .25f : .75f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xf000f0).setNormal(pose, 0, -1, 0);
    }

    private void add(PatronusMesh mesh, double x, double y, double z, float lean, Motion motion, int index) {
        parts.add(part(mesh, x, y, z, lean, motion, index, List.of()));
    }

    private static Part part(PatronusMesh mesh, double x, double y, double z, float lean, Motion motion, int index, List<Part> children) {
        return new Part(mesh, (float) x, (float) y, (float) z, lean, motion, index, children);
    }
}
