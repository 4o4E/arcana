package dev.mcharry.arcana.beast.den;

import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.world.item.Items;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.block.Blocks;
import static dev.mcharry.arcana.beast.den.DenBeast.Stage.*;

public final class DenBeastGameTests {
    private static void step(GameTestHelper h,DenBeast b,int n) { for(int i=0;i<n;i++) b.customServerAiStep(h.getLevel()); }
    private static void click(DenBeast b,ServerPlayer p) { b.interact(p,InteractionHand.MAIN_HAND,b.position()); }
    private static void invite(GameTestHelper h,DenBeast b,ServerPlayer p) {
        p.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY); p.setShiftKeyDown(false); click(b,p);
        h.assertTrue(b.stage()==IDLE,"Reading the briefing must not opt in"); p.setShiftKeyDown(true); click(b,p); p.setShiftKeyDown(false);
        h.assertTrue(b.stage()==WARNING,"Only confirmed briefing starts warning"); step(h,b,49);
        h.assertTrue(b.stage()==WARNING,"Warning must last 50 ticks"); step(h,b,1); h.assertTrue(b.stage()==DRILL,"Expected drill after warning");
    }
    private static void check(GameTestHelper h,EntityType<DenBeast> type, boolean evade) {
        DenBeast b=h.spawn(type,new BlockPos(3,2,3)); b.setNoAi(false);
        ServerPlayer p=h.makeMockServerPlayerInLevel();
        try {
            p.setPos(b.position().add(0,0,2)); float hp=p.getHealth(); step(h,b,80);
            h.assertTrue(b.stage()==IDLE && b.getTarget()==null,"Proximity alone must be inert");
            invite(h,b,p);
            switch(b.kind) {
                case BASILISK -> { p.setYRot(evade?0:180); p.setYHeadRot(evade?0:180); p.setXRot(8); }
                case DRAGON -> { if(evade) p.setPos(b.position().add(1.6,0,2)); }
                case NUNDU -> { if(evade) p.setPos(b.position().add(0,0,3.8)); }
            }
            step(h,b,32); h.assertTrue(b.stage()==(evade?CLEAR:TAGGED),"Wrong "+b.kind+" result, evade="+evade+": "+b.stage());
            h.assertTrue(p.getHealth()==hp && p.getActiveEffects().isEmpty() && !p.isOnFire(),"Scoring never harms or debuffs the volunteer");
            h.assertFalse(FieldLessons.has(p,b.kind.id),"Practice never grants credit for a field objective");
            step(h,b,36); h.assertTrue(b.stage()==IDLE,"Drill resets rather than repeating automatically");
        } finally { b.discard(); h.getLevel().getServer().getPlayerList().remove(p); }
    }
    @GameTest public void basiliskGaze(GameTestHelper h) { check(h,DenBeasts.BASILISK,false); check(h,DenBeasts.BASILISK,true); h.succeed(); }
    @GameTest public void dragonLockedLane(GameTestHelper h) { var pos=new BlockPos(3,2,6); h.setBlock(pos,Blocks.OAK_PLANKS);
        check(h,DenBeasts.DRAGON,false); check(h,DenBeasts.DRAGON,true); h.assertBlockPresent(Blocks.OAK_PLANKS,pos); h.assertBlockPresent(Blocks.AIR,pos.above()); h.succeed(); }
    @GameTest public void nunduPulseBoundary(GameTestHelper h) { check(h,DenBeasts.NUNDU,false); check(h,DenBeasts.NUNDU,true); h.succeed(); }
    @GameTest public void consentWithdrawalAndExclusivity(GameTestHelper h) {
        var b=h.spawn(DenBeasts.NUNDU,new BlockPos(3,2,3)); b.setNoAi(false);
        var p=h.makeMockServerPlayerInLevel(); var other=h.makeMockServerPlayerInLevel();
        try {
            p.setPos(b.position().add(0,0,2)); other.setPos(b.position().add(1,0,2));
            p.setShiftKeyDown(true); click(b,p); h.assertTrue(b.stage()==IDLE,"Even crouching cannot skip the first briefing");
            invite(h,b,p); click(b,other); h.assertTrue(b.stage()==DRILL,"Bystander cannot take over or cancel");
            float hp=other.getHealth(); step(h,b,24); h.assertTrue(other.getHealth()==hp && other.getActiveEffects().isEmpty(),"Bystander inside pulse is unaffected");
            click(b,p); invite(h,b,p); click(b,p); h.assertTrue(b.stage()==IDLE,"Volunteer can cancel mid-drill");
            invite(h,b,p); p.setPos(b.position().add(10,0,0)); step(h,b,1); h.assertTrue(b.stage()==IDLE,"Leaving the arena cancels");
        } finally { b.discard(); h.getLevel().getServer().getPlayerList().remove(p); h.getLevel().getServer().getPlayerList().remove(other); } h.succeed();
    }
    private static void confirm(GameTestHelper h,DenBeast b,ServerPlayer p,DenBeast.Stage expected) {
        p.setPos(b.position().add(0,0,2)); p.setShiftKeyDown(false);
        p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.BOOK)); click(b,p);
        h.assertTrue(b.stage()==IDLE,"A book only opens the briefing");
        p.setShiftKeyDown(true); click(b,p); p.setShiftKeyDown(false);
        h.assertTrue(b.stage()==expected,"Book confirmation starts the field objective, not the drill");
    }
    @GameTest public void basiliskRequiresCoverThenRescue(GameTestHelper h) {
        var b=h.spawn(DenBeasts.BASILISK,3,2,3); b.setNoAi(false); var p=h.makeMockServerPlayerInLevel();
        try {
            confirm(h,b,p,COVER); p.setYRot(0); p.setYHeadRot(0); p.setXRot(0);
            step(h,b,21); h.assertTrue(b.stage()==COVER,"Looking away is not cover");
            var wall=b.blockPosition().south().above(); h.getLevel().setBlockAndUpdate(wall,Blocks.STONE.defaultBlockState());
            step(h,b,20); h.assertTrue(b.stage()==RESCUE && !FieldLessons.has(p,"basilisk"),"Cover enables the rescue without cancelling");
            p.setPos(b.position().add(2.3,0,2)); p.setShiftKeyDown(true); step(h,b,20);
            h.assertTrue(b.stage()==CLEAR && FieldLessons.has(p,"basilisk") && h.getLevel().getBlockState(wall).is(Blocks.STONE),"Rescue grants credit and leaves the wall intact");
        } finally { b.discard(); h.getLevel().getServer().getPlayerList().remove(p); } h.succeed();
    }
    @GameTest public void dragonRequiresEggAndExtraction(GameTestHelper h) {
        var b=h.spawn(DenBeasts.DRAGON,3,2,3); b.setNoAi(false); var p=h.makeMockServerPlayerInLevel();
        try {
            confirm(h,b,p,GUARD); float hp=p.getHealth(); p.setShiftKeyDown(true); step(h,b,65);
            h.assertTrue(b.stage()==TAGGED && p.getHealth()==hp && !p.isOnFire() && !FieldLessons.has(p,"dragon"),"The guarded egg is not available before the volley");
            step(h,b,30); confirm(h,b,p,GUARD); p.setPos(b.position().add(2,0,2)); step(h,b,71);
            h.assertTrue(b.stage()==RETRIEVE,"A clean first dodge opens the nest");
            p.setPos(b.position().add(0,0,2.2)); p.setShiftKeyDown(true); step(h,b,20);
            h.assertTrue(b.stage()==ESCAPE && !FieldLessons.has(p,"dragon"),"Taking the practice egg alone is insufficient");
            p.setPos(b.position().add(5.7,0,0)); step(h,b,1);
            h.assertTrue(b.stage()==CLEAR && FieldLessons.has(p,"dragon") && p.getMainHandItem().is(Items.BOOK),"Extract without consuming the book or giving a real egg");
        } finally { b.discard(); h.getLevel().getServer().getPlayerList().remove(p); } h.succeed();
    }
    @GameTest public void mixedBriefingsInterruptionAndTimeout(GameTestHelper h) {
        var b=h.spawn(DenBeasts.DRAGON,3,2,3); b.setNoAi(false); var p=h.makeMockServerPlayerInLevel();
        try {
            p.setPos(b.position().add(0,0,2)); click(b,p);
            p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.BOOK)); p.setShiftKeyDown(true); click(b,p);
            h.assertTrue(b.stage()==IDLE,"A practice invite cannot confirm the field course");
            confirm(h,b,p,GUARD); b.setNoAi(true); b.setNoAi(false);
            h.assertTrue(b.stage()==IDLE,"An interruption discards the active course");
            confirm(h,b,p,GUARD); p.setPos(b.position().add(2,0,2)); step(h,b,601);
            h.assertTrue(b.stage()==TAGGED && !FieldLessons.has(p,"dragon"),"Waiting outside the flame lane cannot complete the course");
            step(h,b,30); h.assertTrue(b.stage()==IDLE,"A timed-out course can be retried");
        } finally { b.discard(); h.getLevel().getServer().getPlayerList().remove(p); } h.succeed();
    }
    @GameTest public void nunduRequiresCrosswindThenUpwindRescue(GameTestHelper h) {
        var b=h.spawn(DenBeasts.NUNDU,3,2,3); b.setNoAi(false); var p=h.makeMockServerPlayerInLevel(); var other=h.makeMockServerPlayerInLevel();
        try {
            other.setPos(b.position().add(1,0,2)); confirm(h,b,p,WIND); click(b,other); step(h,b,52);
            h.assertTrue(b.stage()==TAGGED && p.getActiveEffects().isEmpty() && other.getActiveEffects().isEmpty(),"Downwind is scored without poison");
            step(h,b,31); confirm(h,b,p,WIND); p.setPos(b.position().add(2.5,0,1)); step(h,b,1);
            h.assertTrue(b.stage()==RESCUE,"Moving clear opens the upwind target");
            click(b,p); h.assertTrue(b.stage()==IDLE && !FieldLessons.has(p,"nundu"),"Withdrawal clears progress");
            confirm(h,b,p,WIND); p.setPos(b.position().add(2.5,0,1)); step(h,b,1);
            p.setPos(b.position().add(0,0,-2.7)); p.setShiftKeyDown(true); step(h,b,20);
            h.assertTrue(b.stage()==CLEAR && FieldLessons.has(p,"nundu") && !FieldLessons.has(other,"nundu"),"Only the rescuer earns credit");
        } finally { b.discard(); h.getLevel().getServer().getPlayerList().remove(p); h.getLevel().getServer().getPlayerList().remove(other); } h.succeed();
    }
    @GameTest public void eggsCarryExactEntityTypes(GameTestHelper h) {
        for(var type:java.util.List.of(DenBeasts.BASILISK,DenBeasts.DRAGON,DenBeasts.NUNDU)) {
            var id=BuiltInRegistries.ENTITY_TYPE.getKey(type); var egg=BuiltInRegistries.ITEM.getValue(Identifier.fromNamespaceAndPath("arcana",id.getPath()+"_spawn_egg"));
            var data=egg.getDefaultInstance().get(DataComponents.ENTITY_DATA); h.assertTrue(egg instanceof SpawnEggItem && data!=null && data.type()==type,"Wrong egg for "+id);
        } h.succeed();
    }
}
