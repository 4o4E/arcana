package dev.mcharry.arcana.client.book;

import java.util.Collections;
import java.util.List;

/** Positional wheel slots; an empty slot is never filtered out or shifted. */
public final class WheelPage {
    public static final int SIZE = 8;
    private static final List<String> EMPTY = Collections.nCopies(SIZE, "");

    private WheelPage() {}

    public static List<String> slots(List<String> flat, int page) {
        if (page < 0 || page >= flat.size() / SIZE) return EMPTY;
        int start = page * SIZE;
        return List.copyOf(flat.subList(start, start + SIZE));
    }
}
