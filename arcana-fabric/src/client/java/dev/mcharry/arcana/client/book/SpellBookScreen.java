package dev.mcharry.arcana.client.book;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.book.BookNet;
import dev.mcharry.arcana.combat.SpellCatalog;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;

/** Illustrated spell index and the server-authoritative wheel loadout. */
public final class SpellBookScreen extends Screen {
    public static final long LONG_PRESS_MS = BookGesture.HOLD_MS;
    private static final int INK = 0xFF352118;
    private static final int SUBTLE_INK = 0xFF513A2B;
    private static final int RULE = 0x8C754725;
    private static final int COPPER = 0xFF986239;
    private static final int GLOW = 0xFFFBD88F;
    private static final int FOCUS = 0xFF29666B;
    private static final Identifier BOOK = art("book"), KEYCAP = art("keycap"), CLEAR = art("clear"),
            SLOT = art("slot"), SLOT_SELECTED = art("slot_selected"), PREVIOUS = art("previous"), NEXT = art("next");

    private final SpellKeyBindings bindings;
    private final Function<InputConstants.Key, Component> controlConflict;
    private final Predicate<CustomPacketPayload> send;
    private final Set<InputConstants.Key> capturedKeys = new HashSet<>();
    private final BookGesture gesture = new BookGesture();
    private BookNet.Snapshot snapshot;
    private BookLayout layout = BookLayout.fit(320, 240);
    private List<String> pageSlots = List.of();
    private List<SpellCatalog.Spell> learned = List.of();
    private Map<String, Bounds> illustrations = Map.of();
    private int selectedSlot = -1;
    private String selectedSpell = "";
    private int catalogPage;
    private int catalogPages = 1;
    private boolean capturing;
    private boolean keyboardFocus;
    private Target focused;
    private Target pressed;
    private Component notice;

    public SpellBookScreen(BookNet.Snapshot snapshot, SpellKeyBindings bindings,
                           Function<InputConstants.Key, Component> controlConflict, Predicate<CustomPacketPayload> send) {
        super(text("title"));
        this.snapshot = snapshot;
        this.bindings = bindings;
        this.controlConflict = controlConflict;
        this.send = send;
        rebuildContent();
    }

    public void update(BookNet.Snapshot value) {
        if (snapshot.activePage() != value.activePage() || snapshot.pageCount() != value.pageCount()) {
            cancelInteraction();
            selectedSlot = -1;
            if (snapshot.activePage() != value.activePage()) turnSound();
        }
        if (!value.known().contains(gesture.spell())) gesture.cancel();
        snapshot = value;
        rebuildContent();
    }

    @Override protected void init() { repositionElements(); }
    @Override public boolean isPauseScreen() { return false; }
    @Override public boolean isInGameUi() { return true; }

    @Override
    protected void repositionElements() {
        cancelInteraction();
        layout = BookLayout.fit(width, height);
        rebuildContent();
    }

    @Override
    public void onClose() {
        cancelInteraction();
        if (minecraft.gui.screen() == this) minecraft.gui.setScreen(null);
    }

    @Override
    public void removed() {
        cancelInteraction();
        capturedKeys.clear();
        focused = null;
        keyboardFocus = false;
    }

    @Override
    public void tick() {
        if (acceptInput()) advanceGesture(now());
    }

    /** Consume the intercepted native keyboard or mouse edges that belong to shortcut capture. */
    public boolean rawInput(InputConstants.Key key, int action) {
        if (action == InputConstants.RELEASE) return capturedKeys.remove(key);
        if (!acceptInput()) return false;
        if (capturedKeys.contains(key)) return true;
        if (!capturing) {
            // Don't let native repeats execute a second clear/page action or close after canceling a grab.
            if (key.getType() == InputConstants.Type.KEYBOARD) {
                if (key.getValue() == InputConstants.KEY_ESCAPE && action == InputConstants.PRESS
                        && (gesture.active() || pressed != null)) {
                    capturedKeys.add(key);
                    cancelInteraction();
                    return true;
                }
                if (action == InputConstants.REPEAT && new KeyEvent(key.getValue(), 0, 0).isSelection()) return true;
            }
            return false;
        }
        if (action != InputConstants.PRESS) return true;
        capturedKeys.add(key);
        if (key.getType() == InputConstants.Type.KEYBOARD && key.getValue() == InputConstants.KEY_ESCAPE) {
            capturing = false;
            notice = text("cancelled");
        } else {
            Component conflict = controlConflict.apply(key);
            String otherSpell = bindings.spell(key);
            if (conflict != null || (otherSpell != null && !selectedSpell.equals(otherSpell))) {
                notice = text("conflict", key.getDisplayName(), conflict != null ? conflict : spellName(otherSpell));
            } else {
                capturing = false;
                notice = bindings.set(selectedSpell, key) ? text("bound", spellName(selectedSpell), key.getDisplayName())
                        : text("save_failed");
            }
        }
        scheduleNarration();
        return true;
    }

    private void rebuildContent() {
        pageSlots = WheelPage.slots(snapshot.slots(), snapshot.activePage());
        var known = new HashSet<>(snapshot.known());
        learned = SpellCatalog.all().stream().filter(spell -> known.contains(spell.id())).toList();
        if (!selectedSpell.isEmpty() && !known.contains(selectedSpell)) {
            selectedSpell = "";
            capturing = false;
            notice = null;
        }
        var cells = layout.illustrations();
        int perPage = cells.size();
        catalogPages = Math.max(1, (learned.size() + perPage - 1) / perPage);
        catalogPage = Math.clamp(catalogPage, 0, catalogPages - 1);
        int first = catalogPage * perPage;
        var visible = new LinkedHashMap<String, Bounds>();
        for (int i = 0; i < perPage && first + i < learned.size(); i++) visible.put(learned.get(first + i).id(), cells.get(i));
        if (gesture.active() && !java.util.Objects.equals(illustrations.get(gesture.spell()), visible.get(gesture.spell()))) gesture.cancel();
        illustrations = Collections.unmodifiableMap(visible);
    }

    private static long now() { return System.nanoTime() / 1_000_000L; }

    private boolean acceptInput() {
        if (minecraft.isWindowActive() && minecraft.gui.overlay() == null) return true;
        cancelInteraction();
        capturedKeys.clear();
        return false;
    }

    private void cancelInteraction() {
        gesture.cancel();
        pressed = null;
        if (capturing) notice = text("cancelled");
        capturing = false;
    }

    private void advanceGesture(long time) {
        if (gesture.advance(time)) selectSpell(gesture.spell());
    }

    private void movePointer(double x, double y) {
        if (!acceptInput() || !gesture.active()) return;
        advanceGesture(now());
        gesture.move(x, y);
    }

    @Override public void mouseMoved(double x, double y) { movePointer(x, y); }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) return false;
        movePointer(event.x(), event.y());
        return gesture.active() || pressed != null;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (!acceptInput() || event.button() != InputConstants.MOUSE_BUTTON_LEFT) return false;
        if (capturing) return true;
        gesture.cancel();
        pressed = null;
        keyboardFocus = false;
        Target target = hit(event.x(), event.y());
        focused = target;
        if (target == null) return layout.book().contains(event.x(), event.y());
        if (target.kind() == Kind.ILLUSTRATION) {
            gesture.press(target.spell(), target.area(), snapshot.activePage(), catalogPage, event.x(), event.y(), now());
        } else {
            pressed = target;
        }
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() != InputConstants.MOUSE_BUTTON_LEFT || !acceptInput()) return false;
        if (capturing) return true;
        if (gesture.active()) {
            advanceGesture(now());
            var result = gesture.release(event.x(), event.y(), snapshot.activePage(), catalogPage, layout.slots());
            if (result.slot() >= 0) {
                selectedSlot = result.slot();
                focused = new Target(Kind.SLOT, selectedSlot, "", layout.slots().get(selectedSlot));
                if (!slot(selectedSlot).equals(result.spell())) send(new BookNet.Equip(result.page(), selectedSlot, result.spell()));
            } else if (!result.spell().isEmpty()) {
                selectSpell(result.spell());
            }
            return true;
        }
        Target down = pressed;
        pressed = null;
        if (down != null && down.equals(hit(event.x(), event.y()))) {
            activate(down);
            return true;
        }
        return layout.book().contains(event.x(), event.y());
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (!acceptInput() || vertical == 0) return false;
        if (capturing) return true;
        if (!layout.left().contains(x, y)) return false;
        showCatalogPage(vertical > 0 ? -1 : 1);
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!acceptInput()) return false;
        if (capturing) return true; // The raw intercept sees the original press/release/repeat action.
        if (event.isEscape()) {
            if (gesture.active() || pressed != null) cancelInteraction();
            else onClose();
            return true;
        }
        if (event.key() == InputConstants.KEY_PAGEUP || event.key() == InputConstants.KEY_PAGEDOWN) {
            int delta = event.key() == InputConstants.KEY_PAGEUP ? -1 : 1;
            if (event.hasShiftDown()) showLoadoutPage(delta);
            else showCatalogPage(delta);
            return true;
        }
        if (event.isCycleFocus() || event.isLeft() || event.isRight() || event.isUp() || event.isDown()) {
            cancelInteraction();
            moveFocus(event);
            return true;
        }
        if (event.isSelection()) {
            if (gesture.active() || pressed != null) cancelInteraction();
            keyboardFocus = true;
            if (focused == null || !targets().contains(focused)) focused = targets().getFirst();
            else activate(focused);
            return true;
        }
        return super.keyPressed(event);
    }

    private void moveFocus(KeyEvent event) {
        var targets = targets();
        int i = targets.indexOf(focused);
        keyboardFocus = true;
        if (event.isCycleFocus()) {
            focused = targets.get(i == -1 ? (event.hasShiftDown() ? targets.size() - 1 : 0)
                    : Math.floorMod(i + (event.hasShiftDown() ? -1 : 1), targets.size()));
            return;
        }
        if (i == -1) {
            focused = targets.getFirst();
            return;
        }
        int sign = event.isLeft() || event.isUp() ? -1 : 1;
        boolean horizontal = event.isLeft() || event.isRight();
        Bounds from = focused.area();
        double best = Double.POSITIVE_INFINITY;
        for (Target target : targets) {
            int dx = target.area().centerX() - from.centerX(), dy = target.area().centerY() - from.centerY();
            int forward = sign * (horizontal ? dx : dy), across = Math.abs(horizontal ? dy : dx);
            if (forward <= 0) continue;
            double score = forward + across * 3.0 + (double) across * across / forward;
            if (score < best) {
                focused = target;
                best = score;
            }
        }
    }

    private Target hit(double x, double y) {
        for (Target t : targets()) if (t.area().contains(x, y)) return t;
        return null;
    }

    private List<Target> targets() {
        var targets = new ArrayList<Target>();
        illustrations.forEach((id, area) -> targets.add(new Target(Kind.ILLUSTRATION, -1, id, area)));
        if (catalogPage > 0) add(targets, Kind.CATALOG_PREVIOUS, layout.catalogPrevious());
        if (catalogPage + 1 < catalogPages) add(targets, Kind.CATALOG_NEXT, layout.catalogNext());
        if (!selectedSpell.isEmpty()) add(targets, Kind.KEYCAP, layout.keycap());
        if (bindings.key(selectedSpell) != null) add(targets, Kind.CLEAR_KEY, layout.clearKey());
        for (int i = 0; i < layout.slots().size(); i++) targets.add(new Target(Kind.SLOT, i, "", layout.slots().get(i)));
        if (!slot(selectedSlot).isEmpty()) add(targets, Kind.CLEAR_SLOT, layout.clearSlot());
        if (snapshot.activePage() > 0) add(targets, Kind.LOADOUT_PREVIOUS, layout.loadoutPrevious());
        if (snapshot.activePage() + 1 < snapshot.pageCount()) add(targets, Kind.LOADOUT_NEXT, layout.loadoutNext());
        add(targets, Kind.CLOSE, layout.close());
        return targets;
    }

    private static void add(List<Target> list, Kind kind, Bounds bounds) { list.add(new Target(kind, -1, "", bounds)); }

    private void activate(Target target) {
        switch (target.kind()) {
            case ILLUSTRATION -> selectSpell(target.spell());
            case SLOT -> {
                selectedSlot = target.slot();
                notice = null;
                String equipped = slot(selectedSlot);
                if (SpellCatalog.get(equipped) != null && !equipped.equals("basic")) selectSpell(equipped);
            }
            case KEYCAP -> {
                capturing = true;
                notice = text("capture", spellName(selectedSpell));
            }
            case CLEAR_KEY -> notice = bindings.set(selectedSpell, null) ? text("unbound_done", spellName(selectedSpell))
                    : text("save_failed");
            case CLEAR_SLOT -> send(new BookNet.Equip(snapshot.activePage(), selectedSlot, ""));
            case CATALOG_PREVIOUS -> showCatalogPage(-1);
            case CATALOG_NEXT -> showCatalogPage(1);
            case LOADOUT_PREVIOUS -> showLoadoutPage(-1);
            case LOADOUT_NEXT -> showLoadoutPage(1);
            case CLOSE -> onClose();
        }
    }

    private void selectSpell(String id) {
        selectedSpell = id;
        notice = null;
    }

    private void showCatalogPage(int delta) {
        int next = Math.clamp(catalogPage + delta, 0, catalogPages - 1);
        if (next != catalogPage) {
            cancelInteraction();
            catalogPage = next;
            rebuildContent();
            turnSound();
        }
    }

    private void showLoadoutPage(int delta) {
        int next = snapshot.activePage() + delta;
        if (next >= 0 && next < snapshot.pageCount()) {
            cancelInteraction();
            send(new BookNet.Page(next));
        }
    }

    private void turnSound() {
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BOOK_PAGE_TURN, 1f));
    }

    private String slot(int index) {
        return index >= 0 && index < pageSlots.size() ? pageSlots.get(index) : "";
    }

    private void send(CustomPacketPayload request) {
        notice = send.test(request) ? null : text("server_unavailable");
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, 0xAA151017);
        draw(graphics, BOOK, layout.book(), BookLayout.ART_WIDTH, BookLayout.ART_HEIGHT, -1);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        long time = now();
        if (acceptInput()) advanceGesture(time);
        var left = layout.left();
        var right = layout.right();
        label(graphics, text("learned", learned.size()), left.x(), left.y(), left.width(), INK);
        label(graphics, text("details"), right.x(), right.y(), right.width() - layout.close().width() - 4, INK);
        rule(graphics, left.x(), layout.catalog().y() - 3, left.width());
        rule(graphics, right.x(), layout.detail().y() - 3, right.width());
        for (var entry : illustrations.entrySet()) drawIllustration(graphics, entry.getKey(), entry.getValue(), mouseX, mouseY, time);
        if (learned.isEmpty()) drawLines(graphics, text("no_spells"), layout.catalog(), SUBTLE_INK);
        drawPager(graphics, layout.catalogPrevious(), layout.catalogNext(), catalogPage, catalogPages, mouseX, mouseY);
        drawLines(graphics, text("help"), new Bounds(left.x(), layout.leftFooterY(), left.width(), left.bottom() - layout.leftFooterY()), SUBTLE_INK);
        drawDetails(graphics, mouseX, mouseY);
        drawLoadout(graphics, mouseX, mouseY);
        drawPager(graphics, layout.loadoutPrevious(), layout.loadoutNext(), snapshot.activePage(), snapshot.pageCount(), mouseX, mouseY);
        if (notice != null) drawLines(graphics, notice,
                new Bounds(right.x(), layout.rightFooterY(), right.width(), right.bottom() - layout.rightFooterY()), INK);
        else if (selectedSlot >= 0) label(graphics, text("slot", selectedSlot + 1, spellName(slot(selectedSlot))), right.x(), layout.rightFooterY(), right.width(), SUBTLE_INK);
        var close = layout.close();
        stamp(graphics, KEYCAP, close, true, mouseX, mouseY);
        center(graphics, "×", close, GLOW);

        Target hover = hit(mouseX, mouseY);
        if (keyboardFocus && focused != null && targets().contains(focused)) {
            Bounds area = focused.area();
            graphics.outline(area.x() - 1, area.y() - 1, area.width() + 2, area.height() + 2, FOCUS);
        }
        if (gesture.dragging()) {
            int size = Math.clamp(Math.min(layout.left().width() / 3, layout.book().height() / 5), 16, 46);
            graphics.nextStratum();
            SpellIllustrations.draw(graphics, gesture.spell(), mouseX - size / 2, mouseY - size / 2, size);
        } else if (hover != null) {
            if (hover.kind() != Kind.ILLUSTRATION || hover.area().height() < 31 || hover.area().width() < 76) {
                graphics.setTooltipForNextFrame(targetLabel(hover), mouseX, mouseY);
            }
        } else if (layout.detail().contains(mouseX, mouseY) && !selectedSpell.isEmpty()) {
            graphics.setTooltipForNextFrame(effect(selectedSpell), mouseX, mouseY);
        } else if (notice != null && right.contains(mouseX, mouseY) && mouseY >= layout.rightFooterY()) {
            graphics.setTooltipForNextFrame(notice, mouseX, mouseY);
        }
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    private void drawIllustration(GuiGraphicsExtractor graphics, String id, Bounds cell, int x, int y, long time) {
        boolean hover = cell.contains(x, y), selected = id.equals(selectedSpell);
        boolean captions = cell.height() >= 31 && cell.width() >= 32;
        int captionH = captions ? 10 : 0;
        int iconSize = Math.min(64, Math.min(cell.width() - 4, cell.height() - captionH - 4));
        if (hover || selected) {
            graphics.fill(cell.x(), cell.y(), cell.right(), cell.bottom(), selected ? 0x507B4024 : 0x27774422);
            graphics.outline(cell.x(), cell.y(), cell.width(), cell.height(), selected ? COPPER : RULE);
        }
        SpellIllustrations.draw(graphics, id, cell.centerX() - iconSize / 2, cell.y() + (cell.height() - captionH - iconSize) / 2, iconSize);
        if (captions) center(graphics, fit(spellName(id), cell.width() - 4),
                new Bounds(cell.x(), cell.bottom() - captionH, cell.width(), captionH), INK);
        if (id.equals(gesture.spell()) && !gesture.dragging()) {
            int progress = (int) (cell.width() * gesture.progress(time));
            graphics.fill(cell.x(), cell.bottom() - 2, cell.x() + progress, cell.bottom(), COPPER);
        }
    }

    private void drawDetails(GuiGraphicsExtractor graphics, int x, int y) {
        Bounds detail = layout.detail();
        Bounds cap = layout.keycap();
        if (selectedSpell.isEmpty()) {
            drawLines(graphics, text("choose"), detail, SUBTLE_INK);
        } else {
            int icon = detail.width() >= 101 && detail.height() >= 26
                    ? Math.min(58, Math.min(detail.width() / 3, detail.height())) : 0;
            if (icon > 0) SpellIllustrations.draw(graphics, selectedSpell, detail.x(), detail.y(), icon);
            int indent = icon > 0 ? icon + 4 : 0;
            int remaining = detail.width() - indent;
            label(graphics, spellName(selectedSpell), detail.x() + indent, detail.y(), remaining, INK);
            if (detail.height() >= 19) drawLines(graphics, effect(selectedSpell), new Bounds(detail.x() + indent,
                    detail.y() + 11, remaining, detail.height() - 11), SUBTLE_INK);
        }
        boolean enabled = !selectedSpell.isEmpty();
        drawKeycap(graphics, cap, enabled);
        if (enabled && (capturing || cap.contains(x, y))) {
            graphics.outline(cap.x(), cap.y(), cap.width(), cap.height(), capturing ? FOCUS : COPPER);
        }
        String keyLabel = enabled ? fit(capturing ? text("listening") : bindingLabel(), cap.width() - 8)
                : fit(text("bind"), cap.width() - 8);
        if (cap.height() >= 9) center(graphics, keyLabel, cap, enabled ? GLOW : 0xFFD0AB85);
        stamp(graphics, CLEAR, layout.clearKey(), bindings.key(selectedSpell) != null, x, y);
    }

    private void drawLoadout(GuiGraphicsExtractor graphics, int x, int y) {
        var right = layout.right();
        var clear = layout.clearSlot();
        int titleY = layout.slots().getFirst().y() - 12;
        label(graphics, text("slots"), right.x(), titleY, clear.x() - right.x() - 3, INK);
        stamp(graphics, CLEAR, clear, !slot(selectedSlot).isEmpty(), x, y);
        for (int i = 0; i < layout.slots().size(); i++) {
            Bounds area = layout.slots().get(i);
            String id = slot(i);
            boolean hot = area.contains(x, y);
            draw(graphics, hot || selectedSlot == i ? SLOT_SELECTED : SLOT, area, 64, 64, -1);
            if (gesture.dragging() && hot) graphics.outline(area.x(), area.y(), area.width(), area.height(), FOCUS);
            if (id.isEmpty()) {
                if (area.height() >= 12) center(graphics, Integer.toString(i + 1), area, GLOW);
            } else {
                int size = Math.min(area.width(), area.height()) * 3 / 4;
                SpellIllustrations.draw(graphics, id, area.centerX() - size / 2, area.centerY() - size / 2, size);
            }
        }
    }

    private void drawPager(GuiGraphicsExtractor graphics, Bounds previous, Bounds next, int page, int pages, int x, int y) {
        stamp(graphics, PREVIOUS, previous, page > 0, x, y);
        stamp(graphics, NEXT, next, page + 1 < pages, x, y);
        Bounds labelArea = new Bounds(previous.right(), previous.y(), next.x() - previous.right(), previous.height());
        center(graphics, fit(Component.literal((page + 1) + " / " + pages), labelArea.width()), labelArea, SUBTLE_INK);
    }

    private void stamp(GuiGraphicsExtractor graphics, Identifier icon, Bounds bounds, boolean enabled, int x, int y) {
        int size = Math.min(bounds.width(), bounds.height());
        draw(graphics, icon, new Bounds(bounds.centerX() - size / 2, bounds.centerY() - size / 2, size, size),
                64, 64, enabled ? -1 : 0x608F8274);
        if (enabled && bounds.contains(x, y)) graphics.outline(bounds.x(), bounds.y(), bounds.width(), bounds.height(), COPPER);
    }

    private static void drawKeycap(GuiGraphicsExtractor graphics, Bounds cap, boolean enabled) {
        int edge = Math.min(cap.width() / 3, cap.height() / 2);
        int tint = enabled ? -1 : 0xA0BDB3A4;
        if (edge <= 0) return;
        // Preserve the copper corners when the 64 px stamp is stretched to fit longer key names.
        graphics.blit(RenderPipelines.GUI_TEXTURED, KEYCAP, cap.x(), cap.y(), 0, 0, edge, cap.height(), 19, 64, 64, 64, tint);
        graphics.blit(RenderPipelines.GUI_TEXTURED, KEYCAP, cap.x() + edge, cap.y(), 19, 0,
                cap.width() - 2 * edge, cap.height(), 26, 64, 64, 64, tint);
        graphics.blit(RenderPipelines.GUI_TEXTURED, KEYCAP, cap.right() - edge, cap.y(), 45, 0, edge, cap.height(), 19, 64, 64, 64, tint);
    }

    private static void draw(GuiGraphicsExtractor graphics, Identifier texture, Bounds area, int artW, int artH, int tint) {
        SpellIllustrations.texture(graphics, texture, area.x(), area.y(), area.width(), area.height(), artW, artH, tint);
    }

    private static void rule(GuiGraphicsExtractor graphics, int x, int y, int width) {
        graphics.fill(x, y, x + width, y + 1, RULE);
    }

    private Component targetLabel(Target target) {
        return switch (target.kind()) {
            case ILLUSTRATION -> spellName(target.spell());
            case SLOT -> text("slot", target.slot() + 1, spellName(slot(target.slot())));
            case KEYCAP -> capturing && notice != null ? notice : text("binding", spellName(selectedSpell), bindingLabel());
            case CLEAR_KEY -> text("clear_key");
            case CLEAR_SLOT -> text("clear_slot");
            case CATALOG_PREVIOUS -> text("catalog_previous");
            case CATALOG_NEXT -> text("catalog_next");
            case LOADOUT_PREVIOUS -> text("loadout_previous");
            case LOADOUT_NEXT -> text("loadout_next");
            case CLOSE -> text("close");
        };
    }

    @Override
    protected void updateNarratedWidget(NarrationElementOutput output) {
        if (focused != null && targets().contains(focused)) output.add(NarratedElementType.TITLE, targetLabel(focused));
        if (notice != null) output.add(NarratedElementType.HINT, notice);
        else if (focused != null && focused.kind() == Kind.ILLUSTRATION && focused.spell().equals(selectedSpell)) {
            output.add(NarratedElementType.HINT, effect(selectedSpell));
        }
    }

    private void center(GuiGraphicsExtractor graphics, String value, Bounds bounds, int color) {
        if (bounds.width() <= 0 || bounds.height() <= 0) return;
        graphics.text(font, value, bounds.centerX() - font.width(value) / 2,
                bounds.centerY() - font.lineHeight / 2, color, false);
    }

    private void drawLines(GuiGraphicsExtractor graphics, Component value, Bounds bounds, int color) {
        if (bounds.width() <= 0 || bounds.height() < font.lineHeight) return;
        List<FormattedCharSequence> lines = font.split(value, bounds.width());
        int count = Math.min(lines.size(), bounds.height() / font.lineHeight);
        for (int i = 0; i < count; i++) {
            graphics.text(font, lines.get(i), bounds.x(), bounds.y() + i * font.lineHeight, color, false);
        }
        if (lines.size() > count && count > 0 && bounds.width() >= 10) {
            int x = bounds.right() - 8, y = bounds.y() + (count - 1) * font.lineHeight;
            graphics.fill(x, y, bounds.right(), y + font.lineHeight, 0xE9D7B48A);
            graphics.text(font, "…", x, y, color, false);
        }
    }

    private void label(GuiGraphicsExtractor graphics, Component value, int x, int y, int available, int color) {
        if (available >= 5) graphics.text(font, fit(value, available), x, y, color, false);
    }

    private String fit(Component label, int available) {
        if (available < font.width("…")) return "";
        String value = label.getString();
        return font.width(value) <= available ? value : font.plainSubstrByWidth(value, available - font.width("…")) + "…";
    }

    private Component bindingLabel() {
        var key = bindings.key(selectedSpell);
        if (key == null) return text("unbound");
        return controlConflict.apply(key) == null ? key.getDisplayName() : text("inactive_key", key.getDisplayName());
    }

    private static Component spellName(String id) {
        var spell = SpellCatalog.get(id);
        return spell == null ? text("empty_slot") : Component.translatableWithFallback("key.arcana_client.spell." + id, spell.name());
    }

    private static Component effect(String id) {
        var spell = SpellCatalog.get(id);
        return spell == null ? Component.empty() : Component.translatableWithFallback("arcana_client.spell.effect." + id, spell.description());
    }

    private static Component text(String key, Object... args) { return Component.translatable("arcana_client.book." + key, args); }
    private static Identifier art(String name) { return Identifier.fromNamespaceAndPath("arcana_client", "textures/gui/spellbook/" + name + ".png"); }

    private enum Kind { ILLUSTRATION, SLOT, KEYCAP, CLEAR_KEY, CLEAR_SLOT, CATALOG_PREVIOUS, CATALOG_NEXT, LOADOUT_PREVIOUS, LOADOUT_NEXT, CLOSE }
    private record Target(Kind kind, int slot, String spell, Bounds area) {}

    /** Immutable GUI-scaled geometry; this is not an input injection API. */
    public record Bounds(int x, int y, int width, int height) {
        public int right() { return x + width; }
        public int bottom() { return y + height; }
        public int centerX() { return x + width / 2; }
        public int centerY() { return y + height / 2; }
        @Override public String toString() { return "Bounds[" + x + "," + y + " " + width + "×" + height + "]"; }
        public boolean contains(double px, double py) { return contains(px, py, 0); }
        boolean contains(double px, double py, int margin) {
            return px >= x - margin && px < right() + margin && py >= y - margin && py < bottom() + margin;
        }
    }

    /** A read-only observation for accessibility and isolated tests exercising real client input. */
    public Inspection inspection() {
        return new Inspection(illustrations, layout.slots(), layout.keycap(), layout.clearKey(), layout.clearSlot(),
                layout.catalogPrevious(), layout.catalogNext(), layout.loadoutPrevious(), layout.loadoutNext(), layout.close(),
                selectedSpell, gesture.spell(), gesture.dragging(), capturing, catalogPage, catalogPages, snapshot.activePage(),
                pageSlots, bindings.key(selectedSpell), layout.book(), selectedSlot);
    }

    public record Inspection(Map<String, Bounds> illustrations, List<Bounds> slots, Bounds keycap, Bounds clearKey,
                             Bounds clearSlot, Bounds catalogPrevious, Bounds catalogNext, Bounds loadoutPrevious,
                             Bounds loadoutNext, Bounds close, String selectedSpell, String armedSpell, boolean dragging,
                             boolean capturing, int catalogPage, int catalogPages, int loadoutPage, List<String> equipped,
                             InputConstants.Key boundKey, Bounds book, int selectedSlot) {}
}
