package dev.mcharry.arcana.client;

record WheelLayout(int size, int width, int height) {
    int rings() { return size <= 8 ? 1 : size <= 22 ? 2 : 3; }
    int start(int ring) { return ring == 0 ? 0 : ring == 1 ? 8 : 22; }
    int count(int ring) { return Math.clamp(size - start(ring), 0, ring == 0 ? 8 : ring == 1 ? 14 : 22); }
    float outerRadius() { return Math.clamp(Math.min(width / 2f - 7, height / 2f - 32), 20, 151); }
    float deadRadius() { return outerRadius() * (rings() == 1 ? .33f : .21f); }
    float step() { return (outerRadius() - deadRadius()) / rings(); }
    float radius(int ring) { return deadRadius() + (ring + .5f) * step(); }

    static double angle(int slot, int count) { return 2 * Math.PI * slot / count; }

    int hit(double x, double y) {
        double r = Math.hypot(x, y);
        if (size == 0 || r <= deadRadius()) return -1;
        int ring = Math.min(rings() - 1, (int) ((r - deadRadius()) / step()));
        int count = count(ring);
        double turn = Math.atan2(x, -y) / (2 * Math.PI);
        return start(ring) + Math.floorMod((int) Math.round(turn * count), count);
    }
}
