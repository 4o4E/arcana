package dev.mcharry.arcana.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.client.book.SpellIllustrations;
import dev.mcharry.arcana.client.book.WheelPage;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

final class SpellWheelScreen extends Screen {
    private final InputConstants.Key trigger;
    private final List<String> slots;
    private final boolean empty;
    private final Component pageLabel;

    SpellWheelScreen(InputConstants.Key trigger, List<String> slots, int page, int pages) {
        super(Component.translatable("arcana_client.wheel.title"));
        this.trigger = trigger;
        this.slots = List.copyOf(slots);
        this.empty = slots.stream().noneMatch(SpellMotionCatalog.SPELLS::containsKey);
        this.pageLabel = Component.translatable("arcana_client.wheel.page", getTitle(), page, pages);
    }

    InputConstants.Key trigger() { return trigger; }

    void release() {
        int choice = layout().hit(minecraft.mouseHandler.getScaledXPos(minecraft.getWindow()) - width / 2,
                minecraft.mouseHandler.getScaledYPos(minecraft.getWindow()) - height / 2);
        boolean valid = minecraft.isWindowActive() && minecraft.gui.overlay() == null;
        var spell = spell(choice);
        onClose();
        if (valid && spell != null) ArcanaClient.cast(minecraft, spell.id());
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public boolean isInGameUi() { return true; }

    @Override
    public void onClose() {
        if (minecraft.gui.screen() == this) minecraft.gui.setScreen(null);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT
                && layout().hit(event.x() - width / 2, event.y() - height / 2) < 0) {
            onClose();
            return true;
        }
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int x, int y, float delta) {
        graphics.fill(0, 0, width, height, 0x62101421);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int x, int y, float delta) {
        var layout = layout();
        int cx = width / 2;
        int cy = height / 2;
        int selected = layout.hit(x - cx, y - cy);
        int center = (int) layout.deadRadius();
        disk(graphics, cx, cy, center, selected < 0 ? 0xFFF1CC92 : 0xAA94664C);
        disk(graphics, cx, cy, center - 1, 0xEC291B25);
        graphics.centeredText(font, "×", cx, cy - 4, selected < 0 ? 0xFFFFE5A9 : 0xFFDDC0AA);
        for (int i = 0; i < WheelPage.SIZE; i++) {
            var spell = spell(i);
            double angle = WheelLayout.angle(i, WheelPage.SIZE);
            float radius = layout.radius(0);
            int sx = cx + (int) Math.round(Math.sin(angle) * radius);
            int sy = cy - (int) Math.round(Math.cos(angle) * radius);
            boolean hover = i == selected;
            int size = Math.max(4, Math.round(layout.step() * (hover ? .41f : .37f)));
            disk(graphics, sx, sy, size, hover ? 0xFFFFE6AB : spell == null ? 0xFF68515A : 0xFFB17850);
            disk(graphics, sx, sy, size - 1, hover ? 0xF5543033 : 0xEE2A1E2E);
            if (spell != null) {
                int icon = Math.min(64, Math.max(4, Math.round(size * 1.82f)));
                SpellIllustrations.draw(graphics, spell.id(), sx - icon / 2, sy - icon / 2, icon);
            } else if (size >= 5) {
                graphics.centeredText(font, "–", sx, sy - 4, 0xFFDDCEDF);
            }
        }
        var spell = spell(selected);
        Component label = selected < 0 ? (empty ? Component.translatable("arcana_client.wheel.empty") : null)
                : spell == null ? Component.translatable("arcana_client.wheel.empty_slot", selected + 1)
                : Component.translatable(spell.translationKey());
        int labelY = Math.max(5, cy - Math.round(layout.outerRadius()) - (label == null ? 18 : 24));
        drawCaption(graphics, pageLabel, cx, labelY, 0xFFFFE6AF);
        if (label != null) drawCaption(graphics, label, cx, labelY + 12, 0xFFF5DDC8);
        Component binding = spell == null ? null : ArcanaClient.spellKeyLabel(spell.id());
        int helpY = Math.min(height - 12, cy + Math.round(layout.outerRadius()) + 5);
        Component help = binding != null ? Component.translatable("arcana_client.wheel.bound", binding)
                : empty || (selected >= 0 && spell == null) ? Component.translatable("arcana_client.wheel.empty_help")
                : Component.translatable("arcana_client.wheel.help");
        drawCaption(graphics, help, cx, helpY, 0xFFE3D7EC);
    }

    private void drawCaption(GuiGraphicsExtractor graphics, Component text, int center, int y, int color) {
        int room = width - 14;
        if (room <= font.width("…") || y < 2) return;
        String value = text.getString();
        if (font.width(value) > room) value = font.plainSubstrByWidth(value, room - font.width("…")) + "…";
        int half = (font.width(value) + 11) / 2;
        graphics.fill(center - half, y - 2, center + half, y + 10, 0xD9291E2B);
        graphics.centeredText(font, value, center, y, color);
    }

    private SpellMotionCatalog.Spell spell(int slot) {
        return slot < 0 || slot >= slots.size() ? null : SpellMotionCatalog.SPELLS.get(slots.get(slot));
    }

    private WheelLayout layout() { return new WheelLayout(WheelPage.SIZE, width, height); }

    private static void disk(GuiGraphicsExtractor graphics, int x, int y, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.sqrt(r * r - dy * dy);
            graphics.fill(x - half, y + dy, x + half + 1, y + dy + 1, color);
        }
    }
}
