package dev.mcharry.arcana.nature;

import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.component.CustomData;

public final class FieldGuideGameTests {
    @GameTest
    public void eachPossessableSpeciesHasAnAction(GameTestHelper test) {
        for (String id : dev.mcharry.arcana.nature.permit.FieldPermits.species()) {
            boolean protectedTrial = java.util.Set.of("dragon", "basilisk", "nundu").contains(id);
            test.assertTrue((PossessionRules.action(id) == PossessionRules.Action.NONE) == protectedTrial, id);
        }
        test.assertTrue(PossessionRules.action("patronus") == PossessionRules.Action.NONE, "Exclude spell proxies");
        test.succeed();
    }

    @GameTest
    @SuppressWarnings("removal")
    public void aSharedJournalDoesNotGrantAnotherReadersCourseProgress(GameTestHelper test) {
        var first = test.makeMockServerPlayerInLevel();
        var second = test.makeMockServerPlayerInLevel();
        try {
            test.assertTrue(FieldLessons.complete(first, "niffler"), "A new lesson is recorded");
            test.assertFalse(FieldLessons.complete(first, "niffler"), "The same event cannot grant credit twice");
            test.assertFalse(FieldLessons.complete(first, "patronus"), "Visual proxies are not species");
            test.assertFalse(FieldLessons.has(second, "niffler"), "Course belongs to the original player");
            var personal = FieldGuide.book(CustomData.EMPTY, FieldLessons.learned(first));
            var blank = FieldGuide.book(CustomData.EMPTY, FieldLessons.learned(second));
            test.assertFalse(personal.equals(blank), "Two readers have independent course stamps");
        } finally {
            test.getLevel().getServer().getPlayerList().remove(second);
            test.getLevel().getServer().getPlayerList().remove(first);
        }
        test.succeed();
    }

    @GameTest
    @SuppressWarnings("removal")
    public void fieldRecordsBelongToTheGuideAndOnlyCountLiveSpecies(GameTestHelper test) {
        var player = test.makeMockServerPlayerInLevel();
        try {
            var item = BuiltInRegistries.ITEM.getOptional(Arcana.id("field_guide")).orElseThrow();
            var hand = InteractionHand.MAIN_HAND;
            var guide = item.getDefaultInstance();
            player.setItemInHand(hand, guide);
            player.setShiftKeyDown(true);
            test.assertValueEqual(FieldGuide.speciesCount(), 60, "The journal contains 40 animals and 20 plants");
            test.assertTrue(!FieldGuide.survey(player, hand, Arcana.id("patronus")).consumesAction(), "A spell visual is not an animal");
            test.assertTrue(FieldGuide.survey(player, hand, Arcana.id("niffler")).consumesAction(), "Niffler is observable");
            test.assertTrue(FieldGuide.survey(player, hand, Arcana.id("dittany_crop")).consumesAction(), "Dittany is observable");
            var written = guide.get(DataComponents.WRITTEN_BOOK_CONTENT);
            test.assertTrue(written != null && written.pages().size() > 2, "Discoveries are written on readable book pages");
            FieldGuide.survey(player, hand, Arcana.id("niffler"));
            test.assertValueEqual(guide.get(DataComponents.WRITTEN_BOOK_CONTENT), written, "Repeated observations do not duplicate entries");
            test.assertTrue(guide.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getBooleanOr("arcana:niffler", false), "Guide keeps observation data when moved");
            test.assertTrue(!item.getDefaultInstance().getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getBooleanOr("arcana:niffler", false), "A new guide has no copied discoveries");
        } finally {
            test.getLevel().getServer().getPlayerList().remove(player);
        }
        test.succeed();
    }
}
