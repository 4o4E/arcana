package dev.mcharry.arcana.client;

import java.util.function.LongSupplier;

/** Shows the current server prompt and emits one input edge per physical key transition. */
final class ClashPrompt {
    private static final long WINDOW_NANOS = 3_000_000_000L;
    private static final long NOMINAL_TICK_NANOS = 50_000_000L;
    private static final long MAX_CORRECTION_NANOS = 100_000_000L;
    private static final long PRESS_FLASH_NANOS = 160_000_000L;

    private final LongSupplier clock;
    private boolean seenMatch;
    private boolean active;
    private long match;
    private int round;
    private int key = -1;
    private int held;
    private long sequence;
    private long deadline;
    private long lastSnapshot;
    private boolean flashed;
    private long pressedAt;

    ClashPrompt() { this(System::nanoTime); }
    ClashPrompt(LongSupplier clock) { this.clock = clock; }

    // Preserve the legacy payload / preview tap signature; game ticks and progress do not drive the HUD.
    void update(long match, int round, int key, int remaining, float progress, boolean active, float now) {
        if (!active) {
            if (this.active && this.match == match && round >= this.round) endPrompt();
            return;
        }
        // Match IDs increment from a random long and can wrap within a connection.
        if (seenMatch && (match - this.match < 0 || match == this.match && (!this.active || round <= this.round))) return;
        if (!this.active || this.match != match) {
            held = 0;
            sequence = 0;
        }
        seenMatch = true;
        this.active = true;
        this.match = match;
        this.round = round;
        this.key = remaining > 0 && key >= 0 && key < 4 ? key : -1;
        deadline = clock.getAsLong() + Math.clamp(remaining * NOMINAL_TICK_NANOS, 0L, WINDOW_NANOS);
        lastSnapshot = WINDOW_NANOS + 1;
        flashed = false;
    }

    /** Samples are durations, not timestamps from the server's unrelated nanoTime origin. */
    void syncClock(long match, int round, long remaining) {
        if (!active || key < 0 || this.match != match || this.round != round
                || remaining < 0 || remaining >= lastSnapshot) return;
        lastSnapshot = remaining;
        long now = clock.getAsLong();
        long estimated = remainingNanos(now);
        // A sample's age in transit is unknown. Shorten only, never refill or revive a round.
        if (remaining == 0) deadline = now;
        else if (remaining < estimated) deadline -= Math.min(estimated - remaining, MAX_CORRECTION_NANOS);
    }

    boolean active() { return active; }
    int key() { return key; }

    private long remainingNanos(long now) {
        return active && key >= 0 ? Math.clamp(deadline - now, 0L, WINDOW_NANOS) : 0;
    }

    float remainingFraction(long now) { return (float) remainingNanos(now) / WINDOW_NANOS; }

    float pressFlash(long now) {
        if (!flashed || remainingNanos(now) == 0) return 0;
        float left = 1 - Math.clamp((float) (now - pressedAt) / PRESS_FLASH_NANOS, 0, 1);
        return left * left;
    }

    /** Call only for PRESS and RELEASE; GLFW REPEAT is not a transition. */
    Edge edge(int direction, boolean down) {
        if (!active || direction < 0 || direction > 3) return null;
        int bit = 1 << direction;
        boolean wasDown = (held & bit) != 0;
        if (wasDown == down) return null;
        if (down) held |= bit;
        else held &= ~bit;
        if (key < 0) return null;
        if (down && direction == key) {
            long now = clock.getAsLong();
            if (remainingNanos(now) > 0) {
                pressedAt = now;
                flashed = true;
            }
        }
        // Do not use the visual timer to gate input. Only the server decides when a round ends.
        return new Edge(match, round, direction, ++sequence, down);
    }

    void clear() {
        endPrompt();
        seenMatch = false;
    }

    private void endPrompt() {
        active = false;
        key = -1;
        held = 0;
        sequence = 0;
        flashed = false;
    }

    record Edge(long match, int round, int key, long sequence, boolean down) {}
}
