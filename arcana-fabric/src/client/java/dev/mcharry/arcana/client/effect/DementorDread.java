package dev.mcharry.arcana.client.effect;

import dev.mcharry.arcana.Arcana;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/** Soft peripheral shading. World lighting, fog, and center pixels are left to the normal renderer. */
public final class DementorDread {
    private static final Identifier VEIL = Arcana.id("textures/gui/dementor_dread.png");
    private static float pressure;
    private static float shown;
    private static float previous;
    private static int freshness;

    private DementorDread() {}

    public static void receive(float amount) {
        pressure = Float.isFinite(amount) ? Math.clamp(amount, 0, 1) : 0;
        freshness = 14;
    }

    public static void reset() { pressure = shown = previous = freshness = 0; }

    public static void tick() {
        if (freshness > 0 && --freshness == 0) pressure = 0;
        previous = shown;
        shown += (pressure - shown) * (pressure >= shown ? .19f : .095f);
    }

    public static void draw(GuiGraphicsExtractor graphics, float delta) {
        int opacity = Math.round(174 * (previous + (shown - previous) * delta));
        if (opacity <= 1) return;
        graphics.blit(RenderPipelines.GUI_TEXTURED, VEIL, 0, 0, 0, 0, graphics.guiWidth(), graphics.guiHeight(),
                128, 128, 128, 128, opacity << 24 | 0xffffff);
    }
}
