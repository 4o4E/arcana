package dev.mcharry.arcana.client;

/** Headless regressions for the production QTE timer, press feedback and HUD strokes. */
public final class ClashHudRegression {
    private static final long MS = 1_000_000;

    public static void main(String[] args) {
        verify();
        System.out.println("Arcana QTE HUD regressions passed");
    }

    static void verify() {
        clock();
        feedback();
        art();
    }

    private static void clock() {
        long[] now = {Long.MAX_VALUE - 250 * MS};
        var clash = new ClashPrompt(() -> now[0]);
        clash.update(12, 0, 1, 60, -.75f, true, 5);
        fraction(clash, now[0], 3_000);
        now[0] += 500 * MS; // Cross the signed monotonic clock wrap.
        clash.update(12, 0, 1, 60, .75f, true, 5);
        fraction(clash, now[0], 2_500);
        clash.syncClock(11, 0, 0);
        clash.syncClock(12, 1, 0);
        clash.syncClock(12, 0, -1);
        clash.syncClock(12, 0, 3_001 * MS);
        fraction(clash, now[0], 2_500);
        clash.syncClock(12, 0, 2_800 * MS);
        fraction(clash, now[0], 2_500); // Never extend an estimate from an older transit sample.
        clash.syncClock(12, 0, 2_200 * MS);
        fraction(clash, now[0], 2_400); // Large corrections are bounded.
        clash.syncClock(12, 0, 2_200 * MS);
        clash.syncClock(12, 0, 2_300 * MS);
        fraction(clash, now[0], 2_400); // Duplicates and older snapshots cannot stack corrections.
        now[0] += 500 * MS;
        fraction(clash, now[0], 1_900);
        clash.syncClock(12, 0, 1_860 * MS);
        fraction(clash, now[0], 1_860); // Use a closer server sample when available.
        now[0] += 1_860 * MS;
        fraction(clash, now[0], 0);
        clash.syncClock(12, 0, 200 * MS);
        fraction(clash, now[0], 0);
        check(clash.active() && clash.key() == 1 && clash.edge(1, true) != null,
                "visual expiry neither closes the match nor changes input rules");
        check(clash.pressFlash(now[0]) == 0, "no bright border on an expired prompt");
        clash.update(12, 1, 2, 60, 0, true, 5);
        clash.update(12, 0, 1, 60, 0, true, 5);
        clash.syncClock(12, 0, 0);
        fraction(clash, now[0], 3_000);
        check(clash.key() == 2, "only the new round rolls the arrow and ring over");
        clash.update(12, 1, 2, 0, 1, false, 5);
        clash.update(12, 1, 2, 60, 0, true, 5);
        check(!clash.active(), "closing a match prevents a late prompt from reopening it");
        clash.update(13, 0, 0, 60, 0, true, 5);
        clash.update(12, 1, 2, 60, 0, true, 5);
        check(clash.key() == 0, "a late prior match cannot replace a newer one");
        clash.syncClock(13, 0, 0);
        fraction(clash, now[0], 0);
        check(clash.active(), "an authoritative zero is still only visual");
        clash.clear();
        clash.update(Long.MAX_VALUE, 0, 1, 60, 0, true, 5);
        clash.update(Long.MIN_VALUE, 0, 2, 60, 0, true, 5);
        clash.update(Long.MAX_VALUE, 0, 1, 60, 0, true, 5);
        check(clash.key() == 2, "match order also survives signed wrap");
        clash.clear();
        clash.update(1, 0, 3, 60, 0, true, 5);
        check(clash.key() == 3, "disconnect clears old match history");
    }

    private static void feedback() {
        long[] now = {0};
        var clash = new ClashPrompt(() -> now[0]);
        clash.update(1, 0, 2, 60, 0, true, 10);
        check(clash.pressFlash(now[0]) == 0, "a new prompt does not flash");
        clash.edge(3, true); // Held when it becomes the required key next round.
        check(clash.pressFlash(now[0]) == 0, "a wrong press does not flash");
        clash.edge(2, true);
        check(clash.pressFlash(now[0]) == 1, "a correct press flashes immediately");
        now[0] += 80 * MS;
        check(clash.edge(2, true) == null && clash.pressFlash(now[0]) == .25f,
                "a held/duplicate down neither emits nor restarts the pulse");
        clash.edge(2, false);
        check(clash.pressFlash(now[0]) == .25f, "release does not restart or extend the pulse");
        now[0] += 80 * MS;
        check(clash.pressFlash(now[0]) == 0, "pulse decays back to neutral");
        clash.edge(2, true);
        check(clash.pressFlash(now[0]) == 1, "a fresh tap can pulse again");
        clash.update(1, 1, 3, 60, 0, true, 20);
        check(clash.edge(3, true) == null && clash.pressFlash(now[0]) == 0,
                "rollover clears the old pulse and never pulses a carried hold");
        clash.edge(3, false);
        clash.edge(3, true);
        check(clash.pressFlash(now[0]) == 1, "a new correct down edge flashes after release");
    }

    private static void art() {
        int[][] full = frame(0, 1, 0);
        int[][] half = frame(0, .5f, 0);
        int[][] empty = frame(0, 0, 0);
        check(at(full, 27, 0) == at(full, -27, 0) && at(full, 27, 0) != at(empty, 27, 0),
                "the countdown starts as a complete lit ring");
        check(at(half, 27, 0) == at(full, 27, 0) && at(half, -27, 0) == at(empty, -27, 0),
                "only the clockwise time arc remains at half the window");
        check(at(empty, 27, 0) == at(empty, -27, 0), "expired ring is all track, not a winner bar");
        int[][] pressed = frame(0, .5f, 1);
        check(at(half, 16, 0) != 0 && at(pressed, 16, 0) == 0 && at(pressed, 13, 0) == 0xFFFFDFA1,
                "press feedback contracts and lights the border");
        for (int y = -29; y <= 29; y++) {
            for (int x = -29; x <= 29; x++) {
                if (x * x + y * y >= 24 * 24 || y < -14) {
                    check(at(pressed, x, y) == at(half, x, y), "pressing cannot alter the clock arc or passive LED");
                }
            }
        }
        int[] dx = {0, 1, 0, -1};
        int[] dy = {-1, 0, 1, 0};
        for (int key = 0; key < 4; key++) {
            int[][] direction = frame(key, 1, 0);
            check(at(direction, dx[key] * 6, dy[key] * 6) == 0xFFFFF1C7
                    && at(direction, dx[(key + 1) % 4] * 6, dy[(key + 1) % 4] * 6) != 0xFFFFF1C7,
                    "paint the current arrow in the server-selected orientation");
        }
    }

    private static int[][] frame(int key, float remaining, float flash) {
        int[][] pixels = new int[59][59];
        ArcanaHud.drawClash((l, t, r, b, color) -> {
            for (int y = t; y < b; y++) {
                for (int x = l; x < r; x++) pixels[y][x] = color;
            }
        }, 29, 29, key, remaining, flash);
        return pixels;
    }

    private static int at(int[][] frame, int x, int y) { return frame[y + 29][x + 29]; }

    private static void fraction(ClashPrompt clash, long now, int millis) {
        check(Math.abs(clash.remainingFraction(now) - millis / 3_000f) < .00001f,
                "expected " + millis + " ms on the HUD clock");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
