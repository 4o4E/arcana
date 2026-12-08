package dev.mcharry.arcana.effect;

/** Visual shatter dimensions shared by the server burst and the client particle simulation. */
public record StoneDebris(float width, float height) {
    public static final int LIFETIME_TICKS = 200;

    public StoneDebris {
        if (!Float.isFinite(width) || !Float.isFinite(height)) throw new IllegalArgumentException("Non-finite statue size");
        width = Math.clamp(width, .2f, 8f);
        height = Math.clamp(height, .2f, 8f);
    }

    private double scale() { return Math.sqrt(width * height); }

    public int count() { return Math.clamp(7 + (int) Math.round(scale() * 13), 8, 60); }
    public double speed() { return Math.clamp(.09 + scale() * .12, .12, .53); }
    public float fragmentSize() { return (float) Math.clamp(.065 + scale() * .11, .09, .46); }
}
