package dev.mcharry.arcana.client.book;

import dev.mcharry.arcana.client.book.SpellBookScreen.Bounds;
import java.util.ArrayList;
import java.util.List;

/** Deterministic geometry and gesture regression; no GLFW, Minecraft boot or network is needed. */
public final class SpellBookUiRegression {
    private static final Bounds ART = new Bounds(30, 20, 40, 40);
    private static final Bounds FIRST = new Bounds(200, 80, 24, 24);
    private static final Bounds SECOND = new Bounds(230, 80, 24, 24);
    private static final List<Bounds> SLOTS = List.of(FIRST, SECOND);

    public static void main(String[] args) {
        layoutFits();
        tapIsNotEquip();
        onlyOneReleaseEquips();
        invalidDropsAndCancellation();
        System.out.println("SpellBookUiRegression passed");
    }

    private static void layoutFits() {
        for (int width : new int[] {204, 232, 320, 480, 640, 960, 1920}) {
            for (int height : new int[] {154, 180, 240, 360, 1080}) {
                var layout = BookLayout.fit(width, height);
                String context = " at " + width + "x" + height;
                within(new Bounds(0, 0, width, height), layout.book(), context);
                within(layout.book(), layout.left(), context);
                within(layout.book(), layout.right(), context);
                check(layout.left().right() < layout.right().x(), "separate parchment pages" + context);
                check(!layout.illustrations().isEmpty() && layout.illustrations().size() < 44, "catalog must be pageable" + context);
                var left = new ArrayList<>(layout.illustrations());
                left.add(layout.catalogPrevious());
                left.add(layout.catalogNext());
                nonOverlapping(layout.left(), left, context);
                check(layout.slots().size() == 8, "eight slots" + context);
                for (int i = 0; i < 4; i++) {
                    Bounds upper = layout.slots().get(i), lower = layout.slots().get(i + 4);
                    check(upper.x() == lower.x() && upper.y() < lower.y(), "two aligned rows of four" + context);
                }
                var right = new ArrayList<>(layout.slots());
                right.addAll(List.of(layout.detail(), layout.keycap(), layout.clearKey(), layout.clearSlot(), layout.loadoutPrevious(), layout.loadoutNext()));
                nonOverlapping(layout.right(), right, context);
                check(layout.detail().height() >= 9, "detail line fits" + context);
                within(layout.book(), layout.close(), context);
            }
        }
    }

    private static void nonOverlapping(Bounds page, List<Bounds> targets, String context) {
        for (int i = 0; i < targets.size(); i++) {
            Bounds a = targets.get(i);
            within(page, a, context);
            check(a.contains(a.centerX(), a.centerY()), "coordinate query matches hit target" + context);
            check(!a.contains(a.right(), a.centerY()), "right edge is exclusive" + context);
            check(!a.contains(a.centerX(), a.bottom()), "bottom edge is exclusive" + context);
            for (int j = i + 1; j < targets.size(); j++) {
                Bounds b = targets.get(j);
                check(a.right() <= b.x() || b.right() <= a.x() || a.bottom() <= b.y() || b.bottom() <= a.y(),
                        "overlapping controls " + a + " and " + b + context);
            }
        }
    }

    private static void within(Bounds outer, Bounds inner, String context) {
        check(inner.width() > 0 && inner.height() > 0 && inner.x() >= outer.x() && inner.y() >= outer.y()
                && inner.right() <= outer.right() && inner.bottom() <= outer.bottom(), "out of bounds " + inner + " in " + outer + context);
    }

    private static void tapIsNotEquip() {
        var gesture = press();
        check(!gesture.advance(1249), "not picked up one millisecond before threshold");
        check(gesture.progress(1249) < 1f, "hold indicator is not yet full");
        var click = release(gesture, ART);
        check(click.spell().equals("lumos") && click.slot() == -1, "tap shows details, does not equip");
        check(!gesture.active() && !gesture.dragging() && gesture.spell().isEmpty(), "tap consumes the gesture");

        gesture = press();
        check(gesture.advance(1250), "exact hold threshold picks up the illustration");
        check(!gesture.advance(1251), "hold transition occurs only once");
        check(release(gesture, ART).slot() == -1, "holding without dragging does not equip");
    }

    private static void onlyOneReleaseEquips() {
        var gesture = press();
        gesture.advance(1250);
        gesture.move(ART.centerX() + 2, ART.centerY());
        check(release(gesture, FIRST).slot() == -1, "no equip without real drag motion");
        gesture = held();
        gesture.move(FIRST.centerX(), FIRST.centerY());
        gesture.move(SECOND.centerX(), SECOND.centerY());
        check(release(gesture, SECOND).equals(new BookGesture.Release("lumos", 1, 1)), "only the slot under the release is chosen");
        check(release(gesture, SECOND).equals(BookGesture.Release.NONE), "a second release cannot repeat the Equip intent");
    }

    private static void invalidDropsAndCancellation() {
        var gesture = press();
        gesture.move(FIRST.centerX(), FIRST.centerY());
        check(!gesture.advance(2000), "rushing off the art before the hold cannot pick it up later");
        check(release(gesture, FIRST).equals(BookGesture.Release.NONE), "early movement followed by a hold over a slot is invalid");

        gesture = moved();
        check(gesture.release(FIRST.right(), FIRST.centerY(), 1, 2, SLOTS).equals(BookGesture.Release.NONE), "gap is not a target");
        gesture = moved();
        check(gesture.release(FIRST.centerX(), FIRST.centerY(), 0, 2, SLOTS).equals(BookGesture.Release.NONE), "loadout page changed");
        gesture = moved();
        check(gesture.release(FIRST.centerX(), FIRST.centerY(), 1, 3, SLOTS).equals(BookGesture.Release.NONE), "catalog page changed");
        gesture = moved();
        gesture.cancel();
        check(release(gesture, FIRST).equals(BookGesture.Release.NONE), "close, resize, interruption or focus loss cancels pending drop");
        gesture = press();
        gesture.cancel();
        check(!gesture.advance(2000), "cancelling a pending hold prevents a later activation");
    }

    private static BookGesture press() {
        var gesture = new BookGesture();
        gesture.press("lumos", ART, 1, 2, ART.centerX(), ART.centerY(), 1000);
        return gesture;
    }

    private static BookGesture held() {
        var gesture = press();
        check(gesture.advance(1250), "250 ms threshold");
        return gesture;
    }

    private static BookGesture moved() {
        var gesture = held();
        gesture.move(FIRST.centerX(), FIRST.centerY());
        return gesture;
    }

    private static BookGesture.Release release(BookGesture gesture, Bounds area) {
        return gesture.release(area.centerX(), area.centerY(), 1, 2, SLOTS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
