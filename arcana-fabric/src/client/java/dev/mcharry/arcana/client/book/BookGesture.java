package dev.mcharry.arcana.client.book;

import dev.mcharry.arcana.client.book.SpellBookScreen.Bounds;
import java.util.List;

/** One primary-button gesture: hold on an illustration, move, then release over a slot. */
final class BookGesture {
    static final long HOLD_MS = 250;
    private static final int MOVE_SLOP = 3;

    private String spell = "";
    private Bounds origin;
    private long downAt;
    private double downX, downY;
    private int loadoutPage, catalogPage;
    private boolean dragging, moved;

    void press(String id, Bounds source, int loadout, int catalog, double x, double y, long now) {
        spell = id;
        origin = source;
        loadoutPage = loadout;
        catalogPage = catalog;
        downAt = now;
        downX = x;
        downY = y;
        dragging = moved = false;
    }

    String spell() { return spell; }
    boolean active() { return origin != null; }
    boolean dragging() { return dragging; }
    float progress(long now) { return active() ? Math.clamp((now - downAt) / (float) HOLD_MS, 0, 1) : 0; }

    /** True only on the transition from pressed to picked up. */
    boolean advance(long now) {
        if (!active() || dragging || now - downAt < HOLD_MS) return false;
        dragging = true;
        return true;
    }

    void move(double x, double y) {
        if (!active()) return;
        if (dragging) {
            moved |= Math.hypot(x - downX, y - downY) >= MOVE_SLOP;
        } else if (!origin.contains(x, y, MOVE_SLOP)) {
            // Crossing to another control before the hold completes is not a grab.
            cancel();
        }
    }

    Release release(double x, double y, int loadout, int catalog, List<Bounds> slots) {
        try {
            if (!active() || loadout != loadoutPage || catalog != catalogPage) return Release.NONE;
            if (dragging && moved) {
                for (int i = 0; i < slots.size(); i++) {
                    if (slots.get(i).contains(x, y)) return new Release(spell, loadoutPage, i);
                }
                return Release.NONE;
            }
            // Holding still then letting go over the source is still a detail selection, never Equip.
            return origin.contains(x, y) ? new Release(spell, loadoutPage, -1) : Release.NONE;
        } finally {
            cancel();
        }
    }

    void cancel() {
        spell = "";
        origin = null;
        dragging = moved = false;
    }

    record Release(String spell, int page, int slot) {
        static final Release NONE = new Release("", -1, -1);
    }
}
