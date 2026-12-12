package dev.mcharry.arcana;

import dev.mcharry.arcana.book.SpellBook;
import dev.mcharry.arcana.combat.Combat;
import dev.mcharry.arcana.decor.HubDecorations;
import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
import dev.mcharry.arcana.decor.material.barrier.HubMaterialBarrier;
import dev.mcharry.arcana.decor.material.circuit.HubMaterialCircuits;
import dev.mcharry.arcana.decor.material.fixture.HubMaterialFixtures;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPlants;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPots;
import dev.mcharry.arcana.decor.material.sample.HubMaterialSamples;
import dev.mcharry.arcana.decor.material.sapling.HubMaterialSaplings;
import dev.mcharry.arcana.decor.material.spawnerdecor.HubSpawnerDecorations;
import dev.mcharry.arcana.decor.material.surface.HubMaterialSurfaces;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import dev.mcharry.arcana.decor.material.utility.HubMaterialUtilities;
import dev.mcharry.arcana.decor.migration.HubPhysicalMigration;
import dev.mcharry.arcana.decor.physical.HubPhysicalDecorations;
import dev.mcharry.arcana.decor.restored.HubRestoredBlocks;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.entity.DecorationInteraction;
import dev.mcharry.arcana.entity.Dementor;
import dev.mcharry.arcana.entity.Patronus;
import dev.mcharry.arcana.entity.PatronusWave;
import dev.mcharry.arcana.entity.PatronusShield;
import dev.mcharry.arcana.effect.DementorAura;
import dev.mcharry.arcana.entity.TrainingDummy;
import dev.mcharry.arcana.gear.Quidditch;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.net.ArcanaNet;
import dev.mcharry.arcana.travel.FlooAtlas;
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
        Dementor.init();
        Patronus.init();
        PatronusWave.init();
        PatronusShield.init();
        DementorAura.init();
        SpellBook.init();
        ArcanaItems.init();
        FlooAtlas.registerCommands();
        HubDecorations.init();
        HubPhysicalDecorations.init();
        HubRestoredBlocks.init();
        HubExtendedBlocks.init();
        HubMaterialBlocks.init();
        HubMaterialBlockEntities.init();
        HubMaterialSurfaces.init();
        HubMaterialCircuits.init();
        HubMaterialFixtures.init();
        HubMaterialPlants.init();
        HubMaterialSamples.init();
        HubMaterialSaplings.init();
        HubMaterialPots.init();
        HubMaterialBarrier.init();
        HubMaterialUtilities.init();
        HubMaterialFluids.init();
        HubSpawnerDecorations.init();
        HubPhysicalMigration.init();
        DecorationInteraction.init();
        ArcanaBroom.init();
        Quidditch.init();
        SpellVisuals.init();
        SpellEffects.init();
        dev.mcharry.arcana.nature.FieldGuide.init(() -> {
            dev.mcharry.arcana.herb.active.ActiveHerbs.init();
            dev.mcharry.arcana.herb.active.ActiveHerbs.setStoneCure(SpellEffects::curePetrification);
            dev.mcharry.arcana.herb.crop.HerbCrops.init();
            dev.mcharry.arcana.beast.wood.WoodBeasts.init();
            dev.mcharry.arcana.beast.sky.SkyBeasts.init();
            dev.mcharry.arcana.beast.marsh.MarshBeasts.init();
            dev.mcharry.arcana.beast.reserve.ReserveBeasts.init();
            dev.mcharry.arcana.beast.bird.FieldBirds.init();
            dev.mcharry.arcana.beast.trail.TrailBeasts.init();
            dev.mcharry.arcana.beast.coast.CoastBeasts.init();
            dev.mcharry.arcana.beast.den.DenBeasts.init();
            dev.mcharry.arcana.beast.aerie.AerieBeasts.init();
            dev.mcharry.arcana.beast.classroom.ClassroomBeasts.init();
            dev.mcharry.arcana.beast.vale.ValeBeasts.init();
            dev.mcharry.arcana.beast.lake.LakeBeasts.init();
            dev.mcharry.arcana.nature.permit.FieldPermits.init();
            dev.mcharry.arcana.nature.FieldLessons.init();
            dev.mcharry.arcana.nature.care.NatureCare.init();
        });
        ArcanaNet.init();
        Combat.init();
    }
}
