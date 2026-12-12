package dev.mcharry.arcana.beast.classroom;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.beast.bird.FieldBirds;
import dev.mcharry.arcana.nature.FieldLessons;
import java.util.Arrays;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public final class ClassroomBeastGameTests {
    static void student(GameTestHelper t,Consumer<ServerPlayer> run){var p=t.makeMockServerPlayerInLevel();try{run.accept(p);}finally{t.getLevel().getServer().getPlayerList().remove(p);}}
    static void hand(ServerPlayer p,net.minecraft.world.item.Item item){p.setItemInHand(InteractionHand.MAIN_HAND,item.getDefaultInstance());}
    static void touch(ClassroomMob b,ServerPlayer p){b.mobInteract(p,InteractionHand.MAIN_HAND);}
    private static void craft(GameTestHelper t, Item output, Item... materials) {
        var level=t.getLevel();
        var input=CraftingInput.of(materials.length==4?2:3, materials.length==4?2:1,
                Arrays.stream(materials).map(Item::getDefaultInstance).toList());
        var match=level.getServer().getRecipeManager().getRecipeFor(RecipeType.CRAFTING,input,level).orElseThrow();
        var result=match.value().assemble(input);
        t.assertTrue(result.is(output) && result.getCount()==1,"Recipe supplies one "+output);
    }
    @GameTest public void classroomAndReserveEquipmentCraftsInSurvival(GameTestHelper t) {
        craft(t,ClassroomBeasts.TEAPOT,Items.FLOWER_POT,Items.COPPER_INGOT,Items.SPIDER_EYE,Items.STRING);
        craft(t,ClassroomBeasts.CAGE,Items.IRON_BARS,Items.IRON_BARS,Items.STRING,Items.DYE.pick(DyeColor.RED));
        craft(t,ClassroomBeasts.COCOON,Items.LEATHER,Items.STRING,Items.WOOL.pick(DyeColor.WHITE));
        craft(t,ClassroomBeasts.WISP,Items.STICK,Items.STRING,Items.GLOW_INK_SAC,Items.AMETHYST_SHARD);
        craft(t,ClassroomBeasts.WISP,Items.STICK,Items.STRING,FieldBirds.PLUME);
        craft(t,ClassroomBeasts.CORD,Items.STRING,Items.STRING,Items.GOLD_NUGGET,Items.IRON_NUGGET);
        craft(t,BuiltInRegistries.ITEM.getValue(Arcana.id("reserve_crag")),Items.COBBLESTONE,Items.COBBLESTONE,Items.CLAY_BALL);
        craft(t,BuiltInRegistries.ITEM.getValue(Arcana.id("reserve_beacon")),Items.LANTERN,Items.REDSTONE,Items.COPPER_INGOT,Items.GLASS);
        t.succeed();
    }
    @GameTest public void eggsPointAtFourSeparateClassroomTypes(GameTestHelper t){
        for(String id:new String[]{"occamy","cornish_pixie","swooping_evil","imp"}){var egg=BuiltInRegistries.ITEM.getValue(Arcana.id(id+"_spawn_egg"));var data=egg.getDefaultInstance().get(DataComponents.ENTITY_DATA);
            t.assertTrue(data!=null && data.type()==BuiltInRegistries.ENTITY_TYPE.getValue(Arcana.id(id)),"Wrong classroom egg: "+id);}
        t.succeed();}
    @GameTest public void occamyNeedsABaitSiteAndClearSpaceToExpand(GameTestHelper t){student(t,p->{var floor=new BlockPos(3,1,3);t.setBlock(floor,Blocks.STONE);var b=t.spawn(ClassroomBeasts.OCCAMY,3,2,3);b.setNoAi(false);
        var site=t.absolutePos(floor.above());b.setPos(Vec3.atBottomCenterOf(site));p.setPos(b.position().add(1.6,0,0));
        t.assertTrue(b.bait(p,site),"An empty supported site accepts a lesson");b.customServerAiStep(t.getLevel());t.assertTrue(b.phase()==2 && b.getScale()<.4 && b.getBbWidth()<.4,"Tea-sized collision box is real");
        p.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY);touch(b,p);t.assertTrue(b.phase()==3,"Opening the lid starts safe release");
        p.setPos(b.position().add(.2,0,0));t.assertFalse(b.resize(1),"A student inside the expanded box blocks growth");p.setPos(b.position().add(2,0,0));
        for(int i=0;i<16;i++)b.customServerAiStep(t.getLevel());t.assertTrue(b.phase()==0 && b.getScale()>.99,"Room-sized stage then full release");t.assertTrue(FieldLessons.has(p,"occamy") && b.canPossessNow(),"Full release completes the lesson");t.assertTrue(t.getLevel().getBlockState(site.below()).is(Blocks.STONE),"Teapot did not replace its support");});t.succeed();}
    @GameTest public void pixieCaptureIsCalmAndStudentSpecific(GameTestHelper t){student(t,p->student(t,other->{var b=t.spawn(ClassroomBeasts.CORNISH_PIXIE,3,2,3);b.setNoAi(false);p.setPos(b.position().add(1,0,0));other.setPos(b.position().add(0,0,1));
        hand(p,ClassroomBeasts.CAGE);hand(other,ClassroomBeasts.CAGE);touch(b,p);t.assertTrue(b.phase()==1,"Ribbon released");t.assertFalse(b.canPossessNow() || FieldLessons.has(p,"cornish_pixie"),"Opening a lesson neither earns credit nor permits possession");touch(b,p);t.assertTrue(b.phase()==1,"No immediate recapture");
        p.setShiftKeyDown(true);for(int i=0;i<26;i++)b.customServerAiStep(t.getLevel());t.assertTrue(b.phase()==2,"Crouching calms the orbit");other.setShiftKeyDown(true);touch(b,other);t.assertTrue(b.phase()==2,"Another cage cannot steal the lesson");
        touch(b,p);t.assertTrue(b.phase()==3 && p.getMainHandItem().is(ClassroomBeasts.CAGE),"Owner cages it without losing equipment");t.assertTrue(FieldLessons.has(p,"cornish_pixie") && !FieldLessons.has(other,"cornish_pixie") && !b.canPossessNow(),"Only the handler earns credit; the closed cage still protects the pixie");}));t.succeed();}
    @GameTest public void swooperInterceptsOnlyItsSingleReelWisp(GameTestHelper t){student(t,p->{var b=t.spawn(ClassroomBeasts.SWOOPING_EVIL,3,2,2);b.setNoAi(false);
        p.setPos(b.position().add(0,0,-1));p.setYRot(0);p.setXRot(0);hand(p,ClassroomBeasts.COCOON);touch(b,p);t.assertTrue(b.phase()==1,"Glove primes one interception");
        var arrow=t.spawn(EntityTypes.ARROW,3,2,3);b.customServerAiStep(t.getLevel());t.assertTrue(b.phase()==1 && arrow.isAlive(),"An ordinary arrow does not trigger interception");
        t.assertTrue(b.castWisp(p) && !b.castWisp(p),"Only one private practice wisp can be active");b.setPos(b.wisp.add(0,-.15,0));b.customServerAiStep(t.getLevel());
        t.assertTrue(b.phase()==3 && b.wisp==null && arrow.isAlive(),"Interception consumes only the practice wisp");t.assertTrue(FieldLessons.has(p,"swooping_evil"),"An actual catch earns credit");b.setPos(p.position().add(.5,.7,0));b.customServerAiStep(t.getLevel());t.assertTrue(b.phase()==0,"Returns to handler and folds");});t.succeed();}
    @GameTest public void impRingsRunsHidesAndReturnsItsKnot(GameTestHelper t){student(t,p->{var b=t.spawn(ClassroomBeasts.IMP,3,2,3);b.setNoAi(false);p.setPos(b.position().add(1.2,0,0));hand(p,ClassroomBeasts.CORD);float health=p.getHealth();touch(b,p);
        for(int i=0;i<12;i++)b.customServerAiStep(t.getLevel());t.assertTrue(b.phase()==2,"A warned prank becomes a run");
        for(int i=0;i<62;i++)b.customServerAiStep(t.getLevel());t.assertTrue(b.phase()==3 && p.getMainHandItem().is(ClassroomBeasts.CORD),"Hide without moving actual cord");
        p.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY);p.setShiftKeyDown(true);touch(b,p);t.assertTrue(b.phase()==0 && p.getHealth()==health,"Quiet recovery never hurts the student");t.assertTrue(FieldLessons.has(p,"imp"),"Retrieving the knot earns credit");hand(p,ClassroomBeasts.CORD);touch(b,p);t.assertTrue(b.phase()==0,"Cannot immediately repeat the prank");});t.succeed();}
}
