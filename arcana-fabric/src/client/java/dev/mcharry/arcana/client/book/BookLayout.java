package dev.mcharry.arcana.client.book;

import dev.mcharry.arcana.client.book.SpellBookScreen.Bounds;
import java.util.ArrayList;
import java.util.List;

/** Shared geometry for painting, pointer hits, keyboard focus and read-only UI inspection. */
record BookLayout(Bounds book, Bounds left, Bounds right, Bounds catalog, Bounds detail,
                  Bounds keycap, Bounds clearKey, Bounds clearSlot, Bounds close,
                  Bounds catalogPrevious, Bounds catalogNext, Bounds loadoutPrevious, Bounds loadoutNext,
                  List<Bounds> illustrations, List<Bounds> slots, int leftFooterY, int rightFooterY) {
    static final int ART_WIDTH = 1024;
    static final int ART_HEIGHT = 600;

    static BookLayout fit(int width, int height) {
        int availableW = Math.max(1, width - 8), availableH = Math.max(1, height - 8);
        int w = Math.min(availableW, Math.min(820, Math.max(210, Math.round(availableH * 1.83f))));
        int h = Math.min(availableH, Math.max(Math.min(availableH, 180), Math.round(w * 600f / 1024)));
        Bounds book = new Bounds((width - w) / 2, (height - h) / 2, w, h);
        // Stay on the two parchment pages, not on the ornamental borders or the gutter.
        Bounds left = artRegion(book, 77, 58, 471, 546);
        Bounds right = artRegion(book, 553, 58, 947, 546);
        int pageH = right.height();
        int pageW = right.width();
        boolean compact = pageH < 150;
        int footerSpace = compact ? 10 : Math.clamp(pageH / 8, 12, 19);
        int leftFooterY = left.bottom() - footerSpace;
        int rightFooterY = right.bottom() - footerSpace;
        int arrow = Math.max(4, Math.min(pageW / 5, Math.clamp(pageH / 10, 9, 19)));
        int leftPagerY = leftFooterY - arrow - 2, rightPagerY = rightFooterY - arrow - 2;
        int closeSize = Math.max(4, Math.min(15, Math.min(pageW / 4, pageH / 9)));
        Bounds close = new Bounds(right.right() - closeSize, right.y() - Math.min(2, right.y()), closeSize, closeSize);

        int titleH = Math.clamp(pageH / 9, 10, 19);
        Bounds catalog = new Bounds(left.x(), left.y() + titleH, left.width(), Math.max(1, leftPagerY - left.y() - titleH - 4));
        int columns = Math.clamp(catalog.width() / 39, 1, 5);
        int rows = Math.clamp(catalog.height() / 38, 1, 5);
        var illustrations = grid(catalog, columns, rows, 2);

        int gap = Math.clamp(pageW / 35, 2, 7);
        int slotSize = Math.max(3, Math.min(34, Math.min((pageW - 3 * gap) / 4, Math.max(5, pageH * (compact ? 11 : 14) / 100))));
        int slotHeight = 2 * slotSize + gap;
        int slotY = rightPagerY - slotHeight - 4;
        int slotWidth = slotSize * 4 + gap * 3;
        var slots = grid(new Bounds(right.centerX() - slotWidth / 2, slotY, slotWidth, slotHeight), 4, 2, gap);
        int clearSize = Math.min(16, Math.max(7, slotSize));
        Bounds clearSlot = new Bounds(right.right() - clearSize, slotY - clearSize - 2, clearSize, clearSize);
        int keyHeight = Math.clamp(pageH / 9, 8, 20);
        int keyWidth = Math.max(8, Math.min(103, pageW - clearSize - 3));
        int keyY = slotY - Math.max(13, clearSize + 2) - keyHeight - 3;
        Bounds keycap = new Bounds(right.x(), keyY, keyWidth, keyHeight);
        Bounds clearKey = new Bounds(keycap.right() + 3, keyY, clearSize, keyHeight);
        int detailY = right.y() + titleH;
        Bounds detail = new Bounds(right.x(), detailY, pageW, Math.max(1, keyY - detailY - 3));
        return new BookLayout(book, left, right, catalog, detail, keycap, clearKey, clearSlot, close,
                new Bounds(left.x(), leftPagerY, arrow, arrow), new Bounds(left.right() - arrow, leftPagerY, arrow, arrow),
                new Bounds(right.x(), rightPagerY, arrow, arrow), new Bounds(right.right() - arrow, rightPagerY, arrow, arrow),
                illustrations, slots, leftFooterY, rightFooterY);
    }

    private static Bounds artRegion(Bounds book, int x0, int y0, int x1, int y1) {
        int x = book.x() + book.width() * x0 / ART_WIDTH;
        int y = book.y() + book.height() * y0 / ART_HEIGHT;
        int right = book.x() + book.width() * x1 / ART_WIDTH;
        int bottom = book.y() + book.height() * y1 / ART_HEIGHT;
        return new Bounds(x, y, Math.max(1, right - x), Math.max(1, bottom - y));
    }

    private static List<Bounds> grid(Bounds area, int columns, int rows, int gap) {
        var cells = new ArrayList<Bounds>(columns * rows);
        for (int row = 0; row < rows; row++) {
            int y = area.y() + row * (area.height() + gap) / rows;
            int bottom = area.y() + (row + 1) * (area.height() + gap) / rows - gap;
            for (int col = 0; col < columns; col++) {
                int x = area.x() + col * (area.width() + gap) / columns;
                int right = area.x() + (col + 1) * (area.width() + gap) / columns - gap;
                cells.add(new Bounds(x, y, Math.max(1, right - x), Math.max(1, bottom - y)));
            }
        }
        return List.copyOf(cells);
    }
}
