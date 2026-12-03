package dev.mcharry.arcana.client;

import dev.mcharry.arcana.net.ArcanaNet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

final class ArcanaHud {
    private static final String[] DIRECTIONS = {"↑", "→", "↓", "←"};

    private ArcanaHud() {}

    static void draw(Minecraft client, GuiGraphicsExtractor gui, ArcanaNet.State state, ClashPrompt clash, float now) {
        if (client.player == null || !client.player.isAlive()) return;
        if (state != null && ArcanaClient.holdingWand(client)) {
            int x = gui.guiWidth() / 2;
            int y = gui.guiHeight() - 58;
            double max = Double.isFinite(state.maxMana()) ? Math.max(0, state.maxMana()) : 0;
            double mana = Double.isFinite(state.mana()) ? Math.clamp(state.mana(), 0, max) : 0;
            float progress = max > 0 ? (float) (mana / max) : 0;
            gui.centeredText(client.font, Component.translatable("arcana_client.hud.mana", Math.round(mana), Math.round(max)),
                    x, y - 11, 0xFFD1C5FF);
            bar(gui, x, y, 104, progress, 0xFF9E83F8);
        }
        if (!clash.active() || clash.key() < 0) return;
        int x = gui.guiWidth() / 2;
        int y = Math.max(8, gui.guiHeight() / 2 - 37);
        gui.centeredText(client.font, Component.literal(DIRECTIONS[clash.key()]), x, y, 0xFFFFF1C7);
    }

    private static void bar(GuiGraphicsExtractor gui, int center, int y, int width, float value, int color) {
        int left = center - width / 2;
        gui.fill(left - 1, y - 1, left + width + 1, y + 5, 0xDF151020);
        gui.fill(left, y, left + width, y + 4, 0xFF544264);
        int used = Math.round(width * value);
        if (used > 0) gui.fill(left, y, left + used, y + 4, color);
    }
}
