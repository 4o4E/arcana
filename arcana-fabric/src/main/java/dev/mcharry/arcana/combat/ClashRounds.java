package dev.mcharry.arcana.combat;

import java.util.concurrent.TimeUnit;
import java.util.random.RandomGenerator;

/** Shared, half-open three-second windows on a monotonic server clock. */
final class ClashRounds {
    static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(3);
    static final int WINDOW_TICKS = 60; // Nominal duration for the existing prompt payload, not a clock.
    static final long MIN_PRESS_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    static final int ROUND_LIMIT = 10;
    static final int WIN_SCORE = 4;

    private static final long NPC_INTERVAL = TimeUnit.MILLISECONDS.toNanos(300);
    private static final long NPC_HOLD = TimeUnit.MILLISECONDS.toNanos(70);

    private final int[] keys = new int[ROUND_LIMIT];
    private final Side[] sides = {new Side(), new Side()};
    private long openedAt;
    private int index = -1;
    private int score;
    private boolean finished;

    ClashRounds(RandomGenerator random) {
        keys[0] = random.nextInt(4);
        // Always prompt a different arrow when a new window opens.
        for (int i = 1; i < keys.length; i++) keys[i] = (keys[i - 1] + 1 + random.nextInt(3)) & 3;
    }

    int index() { return index; }
    int key() { return index < 0 ? 0 : keys[index]; }
    int score() { return score; }
    float progress() { return (float) score / WIN_SCORE; }
    boolean finished() { return finished; }

    /** Read-only snapshot of the same half-open window used for both sides' input. */
    long remainingNanos(long now) {
        if (index < 0 || finished) return 0;
        return WINDOW_NANOS - Math.clamp(now - openedAt, 0L, WINDOW_NANOS);
    }

    /** Returns true only for a counted press, not for releases or wrong directions. */
    boolean submit(int side, int round, int key, long sequence, boolean down, long now) {
        long elapsed = now - openedAt;
        if (side < 0 || side >= sides.length || index < 0 || finished || round != index || key < 0 || key > 3
                || elapsed < 0 || elapsed >= WINDOW_NANOS) return false;
        Side input = sides[side];
        if (sequence <= input.sequence) return false;
        input.sequence = sequence;
        int mask = 1 << key;
        boolean held = (input.held & mask) != 0;
        if (held == down) return false;
        if (!down) {
            input.held &= ~mask;
            return false;
        }
        input.held |= mask;
        if (key != key() || input.hasCounted && now - input.lastCounted < MIN_PRESS_INTERVAL_NANOS) return false;
        input.presses++;
        input.lastCounted = now;
        input.hasCounted = true;
        return true;
    }

    /** Catch up deterministic NPC edges even if the tick straddles the deadline. */
    void simulateNpc(int side, long now) {
        if (index < 0 || finished) return;
        Side input = sides[side];
        long elapsed = Math.min(now - openedAt, WINDOW_NANOS - 1);
        while (true) {
            boolean down = (input.npcEdges & 1) == 0;
            long offset = (input.npcEdges / 2 + 1) * NPC_INTERVAL + (down ? 0 : NPC_HOLD);
            if (offset > elapsed) return;
            submit(side, index, key(), input.sequence + 1, down, openedAt + offset);
            input.npcEdges++;
        }
    }

    /** Never settle before the deadline, regardless of how many taps arrived. */
    boolean advance(long now) {
        if (finished || index >= 0 && now - openedAt < WINDOW_NANOS) return false;
        if (index >= 0) {
            score += Integer.compare(sides[0].presses, sides[1].presses);
            if (Math.abs(score) >= WIN_SCORE || index + 1 == ROUND_LIMIT) {
                finished = true;
                return true;
            }
        }
        index++;
        openedAt = now;
        for (Side side : sides) {
            // The client keeps physical holds across prompts. The server scopes edges to each round
            // so that a release arriving after the prior deadline need not unlock the new round.
            side.held = 0;
            side.presses = 0;
            side.npcEdges = 0;
        }
        return true;
    }

    private static final class Side {
        long sequence;
        long lastCounted;
        boolean hasCounted;
        int held;
        int presses;
        int npcEdges;
    }
}
