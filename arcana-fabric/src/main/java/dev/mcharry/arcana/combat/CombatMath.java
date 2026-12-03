package dev.mcharry.arcana.combat;

import net.minecraft.world.phys.Vec3;

final class CombatMath {
    static final double ASSIST_RANGE = 12;
    private static final double ASSIST_COS = Math.cos(Math.toRadians(6));
    private static final double EPSILON = 1e-8;
    private CombatMath() {}

    static Vec3 assistDirection(Vec3 look, Vec3 offset) {
        double lengthSq = offset.lengthSqr();
        if (lengthSq < EPSILON || lengthSq > ASSIST_RANGE * ASSIST_RANGE) return null;
        Vec3 corrected = offset.scale(1 / Math.sqrt(lengthSq));
        return look.dot(corrected) >= ASSIST_COS ? corrected : null;
    }

    static boolean headOn(Vec3 a, Vec3 aDirection, Vec3 b, Vec3 bDirection) {
        Vec3 separation = b.subtract(a);
        return aDirection.dot(bDirection) < -.35 && (separation.lengthSqr() < EPSILON
                || (aDirection.dot(separation) > EPSILON && bDirection.dot(separation) < -EPSILON));
    }

    static double closestTime(Vec3 relativePosition, Vec3 relativeMotion, double end) {
        double speedSq = relativeMotion.lengthSqr();
        return speedSq < EPSILON ? 0 : Math.clamp(-relativePosition.dot(relativeMotion) / speedSq, 0, end);
    }

    /** First common time of contact; end is shortened by the earliest block/entity hit. */
    static double contactTime(Vec3 relativePosition, Vec3 relativeMotion, double radius, double end) {
        double c = relativePosition.lengthSqr() - radius * radius;
        if (c <= 0) return 0;
        double a = relativeMotion.lengthSqr();
        double b = relativePosition.dot(relativeMotion);
        if (a < EPSILON || b >= 0) return Double.NaN;
        double determinant = b * b - a * c;
        if (determinant < 0) return Double.NaN;
        double contact = c / (-b + Math.sqrt(determinant));
        return contact <= end ? contact : Double.NaN;
    }

    /** Time at which a fixed-speed shot can meet a target projectile's constant-velocity path. */
    static double interceptTime(Vec3 relativePosition, Vec3 targetVelocity, double shotSpeed) {
        double a = targetVelocity.lengthSqr() - shotSpeed * shotSpeed;
        double b = 2 * targetVelocity.dot(relativePosition);
        double c = relativePosition.lengthSqr();
        if (Math.abs(a) < EPSILON) return b < -EPSILON ? -c / b : Double.NaN;
        double determinant = b * b - 4 * a * c;
        if (determinant < 0) return Double.NaN;
        double root = Math.sqrt(determinant);
        double t1 = (-b - root) / (2 * a);
        double t2 = (-b + root) / (2 * a);
        return t1 > 0 ? t2 > 0 ? Math.min(t1, t2) : t1 : t2 > 0 ? t2 : Double.NaN;
    }

    record Combo(int next, long lastAttack) {
        static final Combo INITIAL = new Combo(0, Long.MIN_VALUE);
        int index(long tick) { return lastAttack == Long.MIN_VALUE || tick - lastAttack >= 30 ? 0 : next; }
        Combo advance(long tick) { return new Combo((index(tick) + 1) & 3, tick); }
    }
}
