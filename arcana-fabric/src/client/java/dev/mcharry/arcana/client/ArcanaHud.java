package dev.mcharry.arcana.client;

import dev.mcharry.arcana.net.ArcanaNet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

final class ArcanaHud {
    private static final int RING_RADIUS = 29;
    private static final int RING_SIZE = 2 * RING_RADIUS + 1;
    private static final int[][] RING = ringAngles();

    private ArcanaHud() {}

    static void draw(Minecraft client, GuiGraphicsExtractor gui, ArcanaNet.State state, ClashPrompt clash, String hint) {
        if (client.player == null || !client.player.isAlive()) return;
        int x = gui.guiWidth() / 2;
        // Vanilla's action bar is below this group. Reserve another line above mana for Arcana hints.
        int manaY = gui.guiHeight() - 89;
        int hintY = manaY - 25;
        if (state != null && ArcanaClient.holdingWand(client)) {
            int y = manaY;
            double max = Double.isFinite(state.maxMana()) ? Math.max(0, state.maxMana()) : 0;
            double mana = Double.isFinite(state.mana()) ? Math.clamp(state.mana(), 0, max) : 0;
            float progress = max > 0 ? (float) (mana / max) : 0;
            gui.centeredText(client.font, Component.translatable("arcana_client.hud.mana", Math.round(mana), Math.round(max)),
                    x, y - 11, 0xFFD1C5FF);
            bar(gui, x, y, 104, progress, 0xFF9E83F8);
        }
        if (!hint.isEmpty()) {
            int available = Math.max(0, gui.guiWidth() - 12);
            String text = client.font.width(hint) <= available ? hint
                    : client.font.plainSubstrByWidth(hint, Math.max(0, available - client.font.width("…"))) + "…";
            int half = (client.font.width(text) + 1) / 2 + 4;
            gui.fill(x - half, hintY - 2, x + half, hintY + 10, 0xDF151020);
            gui.centeredText(client.font, Component.literal(text), x, hintY, 0xFFFFE8BA);
        }
        if (!clash.active() || clash.key() < 0) return;
        long now = System.nanoTime();
        int highestLowerElement = hint.isEmpty() ? manaY - 11 : hintY - 2;
        int aboveHud = highestLowerElement - RING_RADIUS - 4;
        int y = Math.max(RING_RADIUS + 2, Math.min(gui.guiHeight() / 2 - 33, aboveHud));
        // On short screens there is no room to stack a full ring and the bottom HUD.
        if (aboveHud < RING_RADIUS + 2) x = gui.guiWidth() / 4;
        drawClash(gui::fill, x, y, clash.key(), clash.remainingFraction(now), clash.pressFlash(now));
    }

    static void drawClash(Fill fill, int x, int y, int key, float remaining, float flash) {
        // The ring is time only: no score, and no changes from tapping.
        float sweep = remaining * 360;
        int light = mix(0xFFFFB96E, 0xFFD0ACFF, Math.min(1, remaining * 4));
        for (int row = 0; row < RING_SIZE; row++) {
            int yy = y + row - RING_RADIUS;
            int run = 0, previous = 0;
            for (int col = 0; col <= RING_SIZE; col++) {
                int pixel = col == RING_SIZE ? -1 : RING[row][col];
                int color = pixel == -1 ? 0 : pixel == -2 ? 0xE5191129 : pixel < sweep ? light : 0xDD493660;
                if (color == previous) continue;
                if (previous != 0) fill.rect(x + run - RING_RADIUS, yy, x + col - RING_RADIUS, yy + 1, previous);
                run = col;
                previous = color;
            }
        }

        int inset = Math.round(3 * flash);
        bevel(fill, x, y, 16 - inset, 14 - inset, mix(0xFF796498, 0xFFFFDFA1, flash));
        bevel(fill, x, y, 14 - inset, 12 - inset, 0xF520172F);
        // Passive LED: tied to the clock, not a key or an input target.
        fill.rect(x - 3, y - 21, x + 4, y - 16, 0xEA20162E);
        fill.rect(x - 1, y - 20, x + 2, y - 17, remaining > 0 ? 0xFFCCADFF : 0xFF49385F);

        arrow(fill, x, y + 1, key, 0xFF120E20);
        arrow(fill, x, y, key, 0xFFFFF1C7);
    }

    private static int[][] ringAngles() {
        int[][] angles = new int[RING_SIZE][RING_SIZE];
        for (int y = -RING_RADIUS; y <= RING_RADIUS; y++) {
            for (int x = -RING_RADIUS; x <= RING_RADIUS; x++) {
                int distance = x * x + y * y;
                int pixel = -1;
                if (distance >= 24 * 24 && distance <= RING_RADIUS * RING_RADIUS) {
                    pixel = distance < 25 * 25 || distance > 28 * 28 ? -2
                            : (int) (Math.toDegrees(Math.atan2(x, -y)) + 360) % 360;
                }
                angles[y + RING_RADIUS][x + RING_RADIUS] = pixel;
            }
        }
        return angles;
    }

    private static void bevel(Fill fill, int x, int y, int rx, int ry, int color) {
        fill.rect(x - rx + 2, y - ry, x + rx - 1, y - ry + 2, color);
        fill.rect(x - rx, y - ry + 2, x + rx + 1, y + ry - 1, color);
        fill.rect(x - rx + 2, y + ry - 1, x + rx - 1, y + ry + 1, color);
    }

    private static void arrow(Fill fill, int x, int y, int key, int color) {
        for (int i = 0; i < 6; i++) arrowPart(fill, x, y, key, -i, i - 7, i + 1, i - 6, color);
        arrowPart(fill, x, y, key, -2, -1, 3, 8, color);
    }

    private static void arrowPart(Fill fill, int x, int y, int key, int l, int t, int r, int b, int color) {
        switch (key) {
            case 0 -> fill.rect(x + l, y + t, x + r, y + b, color);
            case 1 -> fill.rect(x + 1 - b, y + l, x + 1 - t, y + r, color);
            case 2 -> fill.rect(x + 1 - r, y + 1 - b, x + 1 - l, y + 1 - t, color);
            case 3 -> fill.rect(x + t, y + 1 - r, x + b, y + 1 - l, color);
        }
    }

    private static int mix(int from, int to, float amount) {
        int red = channel(from >> 16 & 255, to >> 16 & 255, amount);
        int green = channel(from >> 8 & 255, to >> 8 & 255, amount);
        int blue = channel(from & 255, to & 255, amount);
        return 0xFF000000 | red << 16 | green << 8 | blue;
    }

    private static int channel(int from, int to, float amount) {
        return Math.round(from + (to - from) * amount);
    }

    @FunctionalInterface
    interface Fill { void rect(int left, int top, int right, int bottom, int color); }

    private static void bar(GuiGraphicsExtractor gui, int center, int y, int width, float value, int color) {
        int left = center - width / 2;
        gui.fill(left - 1, y - 1, left + width + 1, y + 5, 0xDF151020);
        gui.fill(left, y, left + width, y + 4, 0xFF544264);
        int used = Math.round(width * value);
        if (used > 0) gui.fill(left, y, left + used, y + 4, color);
    }
}
