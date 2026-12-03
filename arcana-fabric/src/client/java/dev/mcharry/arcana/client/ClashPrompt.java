package dev.mcharry.arcana.client;

/** Shows the current server prompt and emits one input edge per physical key transition. */
final class ClashPrompt {
    private boolean active;
    private long match;
    private int round;
    private int key = -1;
    private int held;
    private long sequence;

    // Preserve the payload/preview tap signature. Only the server decides when a round ends.
    void update(long match, int round, int key, int remaining, float progress, boolean active, float now) {
        if (!active) {
            if (this.active && this.match == match && round >= this.round) clear();
            return;
        }
        if (!this.active || this.match != match) {
            this.match = match;
            held = 0;
            sequence = 0;
        } else if (round < this.round) {
            return;
        }
        this.active = true;
        this.round = round;
        this.key = remaining > 0 && key >= 0 && key < 4 ? key : -1;
    }

    boolean active() { return active; }
    int key() { return key; }

    /** Call only for PRESS and RELEASE; GLFW REPEAT is not a transition. */
    Edge edge(int direction, boolean down) {
        if (!active || direction < 0 || direction > 3) return null;
        int bit = 1 << direction;
        boolean wasDown = (held & bit) != 0;
        if (wasDown == down) return null;
        if (down) held |= bit;
        else held &= ~bit;
        return key < 0 ? null : new Edge(match, round, direction, ++sequence, down);
    }

    void clear() {
        active = false;
        key = -1;
        held = 0;
        sequence = 0;
    }

    record Edge(long match, int round, int key, long sequence, boolean down) {}
}
