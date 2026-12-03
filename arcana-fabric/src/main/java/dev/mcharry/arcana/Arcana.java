package dev.mcharry.arcana;

import dev.mcharry.arcana.book.SpellBook;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.decor.HubDecorations;
import dev.mcharry.arcana.decor.migration.HubPhysicalMigration;
import dev.mcharry.arcana.decor.physical.HubPhysicalDecorations;
import dev.mcharry.arcana.decor.restored.HubRestoredBlocks;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.entity.DecorationInteraction;
import dev.mcharry.arcana.entity.TrainingDummy;
import dev.mcharry.arcana.gear.Quidditch;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.visual.SpellVisuals;
import net.fabricmc.api.ModInitializer;
import net.minecraft.resources.Identifier;

public final class Arcana implements ModInitializer {
    public static final String MOD_ID = "arcana";

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    @Override
    public void onInitialize() {
        TrainingDummy.init();
        SpellBook.init();
        ArcanaItems.init();
        HubDecorations.init();
        HubPhysicalDecorations.init();
        HubRestoredBlocks.init();
        HubPhysicalMigration.init();
        DecorationInteraction.init();
        ArcanaBroom.init();
        Quidditch.init();
        SpellVisuals.init();
        SpellEffects.init();
        ArcanaNet.init();
        Combat.init();
    }
}
