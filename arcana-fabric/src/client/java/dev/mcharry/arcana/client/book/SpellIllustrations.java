package dev.mcharry.arcana.client.book;

import dev.mcharry.arcana.combat.SpellCatalog;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/** The same 64×64 illustration is used in the catalog, drag ghost, loadout and wheel. */
public final class SpellIllustrations {
    private static final Map<String, Identifier> ICONS = new HashMap<>();

    static {
        for (var spell : SpellCatalog.all()) {
            ICONS.put(spell.id(), Identifier.fromNamespaceAndPath("arcana_client", "textures/gui/spells/" + spell.id() + ".png"));
        }
    }

    private SpellIllustrations() {}

    public static void draw(GuiGraphicsExtractor graphics, String spell, int x, int y, int size) {
        Identifier icon = ICONS.get(spell);
        if (icon != null && size > 0) texture(graphics, icon, x, y, size, size, 64, 64, -1);
    }

    static void texture(GuiGraphicsExtractor graphics, Identifier id, int x, int y, int width, int height,
                        int artWidth, int artHeight, int tint) {
        if (width > 0 && height > 0) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, id, x, y, 0, 0,
                    width, height, artWidth, artHeight, artWidth, artHeight, tint);
        }
    }
}
