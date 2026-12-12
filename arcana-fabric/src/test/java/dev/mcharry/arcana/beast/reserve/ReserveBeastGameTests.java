package dev.mcharry.arcana.beast.reserve;

import dev.mcharry.arcana.nature.FieldLessons;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

/** Each fixture drives the public in-world interaction, not a debug attack or fake damage source. */
public final class ReserveBeastGameTests {
    private static ReserveBeast animal(GameTestHelper t,EntityType<ReserveBeast> type,int x,int z) {
        t.setBlock(x,0,z,Blocks.STONE); var b=t.spawn(type,x,1,z); b.setNoGravity(true); return b;
    }
    private static Player visitor(GameTestHelper t,ReserveBeast b,double dx,double dz) {
        var p=t.makeMockPlayer(GameType.SURVIVAL); p.setPos(b.position().add(dx,0,dz)); return p;
    }
    private static void start(ReserveBeast b,Player p) { b.interact(p,InteractionHand.MAIN_HAND,Vec3.ZERO); }
    private static void step(GameTestHelper t,ReserveBeast b,int ticks) { for(int i=0;i<ticks;i++) b.customServerAiStep(t.getLevel()); }
    @GameTest public void eggsCarryTheirRegisteredSpecies(GameTestHelper t) {
        for(String n:new String[]{"acromantula","fire_crab","blast_ended_skrewt","erumpent"}) {
            var type=BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse("arcana:"+n));
            var egg=BuiltInRegistries.ITEM.getValue(Identifier.parse("arcana:"+n+"_spawn_egg"));
            t.assertTrue(egg instanceof SpawnEggItem && egg.getDefaultInstance().get(DataComponents.ENTITY_DATA).type()==type,"Typed spawn egg for "+n);
        } t.succeed();
    }
    @GameTest public void acromantulaParleyStopsTheExistingBoundedGuardWave(GameTestHelper t) {
        var chief=animal(t,ReserveBeasts.ACROMANTULA,2,2); var p=visitor(t,chief,0,1.7);
        var guards=new ReserveBeast[]{animal(t,ReserveBeasts.ACROMANTULA,1,1),animal(t,ReserveBeasts.ACROMANTULA,2,1),animal(t,ReserveBeasts.ACROMANTULA,3,1)};
        start(chief,p); step(t,chief,40);
        int warnings=0; for(var b:guards) if(b.phase()==ReserveBeast.Phase.WARN) warnings++;
        t.assertTrue(warnings==2,"Exactly two already-present guards investigate, never all three");
        p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.STRING)); start(chief,p);
        for(var b:guards){step(t,b,1);t.assertTrue(b.phase()!=ReserveBeast.Phase.WARN,"Guards stand down after parley");}
        t.assertTrue(!p.hasEffect(MobEffects.SLOWNESS) && chief.phase()==ReserveBeast.Phase.REST,"No web after negotiated exit");t.succeed();
    }
    @GameTest public void acromantulaWebOnlyTouchesTheActiveVolunteer(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.ACROMANTULA,1,1); var p=visitor(t,b,0,2);
        var passer=t.spawn(net.minecraft.world.entity.EntityTypes.PIG,1,1,2); passer.setPos(b.position().add(0,0,1));
        start(b,p);step(t,b,42);
        t.assertTrue(p.hasEffect(MobEffects.SLOWNESS),"Standing in the marked web line slows the participant");
        t.assertFalse(passer.hasEffect(MobEffects.SLOWNESS),"Bystander in front is never webbed"); passer.discard(); t.succeed();
    }
    @GameTest(maxTicks=65) public void fireCrabTurnsBackAndMissesASidestep(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.FIRE_CRAB,1,1);var p=visitor(t,b,0,2);var pos=b.position();float hp=p.getHealth();
        start(b,p);t.assertTrue(b.phase()==ReserveBeast.Phase.WARN,"Visible warning precedes discharge");
        t.runAfterDelay(24,()->{
            t.assertTrue(Vec3.directionFromRotation(0,b.getYRot()).z<-.8,"The visible head faces away from the locked flame ray");
            p.setPos(pos.add(1.9,0,1.6));
        });
        t.runAfterDelay(50,()->{t.assertTrue(p.getHealth()==hp && b.phase()==ReserveBeast.Phase.REST,"Stepping sideways evades rear flame");t.succeed();});
    }
    @GameTest public void fireCrabBeamClipsFirstBlockAndOnlyLightsAReserveBeacon(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.FIRE_CRAB,1,1); var p=visitor(t,b,0,1.2);start(b,p);
        var barrier=b.blockPosition().south(2); var beacon=barrier.south(); var w=t.getLevel();
        w.setBlockAndUpdate(beacon,ReserveBeasts.BEACON.defaultBlockState()); w.setBlockAndUpdate(barrier,Blocks.OAK_PLANKS.defaultBlockState());
        step(t,b,35); t.assertTrue(w.getBlockState(barrier).is(Blocks.OAK_PLANKS) && !w.getBlockState(beacon).getValue(BlockStateProperties.LIT),"Ordinary wood clips the jet without igniting");
        w.removeBlock(barrier,false); step(t,b,1); t.assertTrue(w.getBlockState(beacon).getValue(BlockStateProperties.LIT),"Clear rear jet lights only its training beacon");t.succeed();
    }
    @GameTest public void skrewtGrowsThenJetsIntoItsTrainingTarget(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.BLAST_ENDED_SKREWT,1,1);var p=visitor(t,b,0,1.8);step(t,b,1);
        float young=b.getScale();p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.SLIME_BALL,3));for(int i=0;i<3;i++)start(b,p);
        t.assertTrue(b.armored() && b.getScale()>young && p.getMainHandItem().isEmpty(),"Three feeds grow the juvenile and change the hitbox scale");
        start(b,p);var target=b.blockPosition().south(3);t.getLevel().setBlockAndUpdate(target,ReserveBeasts.BEACON.defaultBlockState());
        p.setPos(b.position().add(2,0,1)); var before=b.position(); step(t,b,39);
        t.assertTrue(before.distanceTo(b.position())>1 && b.phase()==ReserveBeast.Phase.REST && t.getLevel().getBlockState(target).getValue(BlockStateProperties.LIT),"Real forward movement stops at the training prop");t.succeed();
    }
    @GameTest public void erumpentBreaksOnlyTheMarkedCragThenRests(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.ERUMPENT,1,1);var p=visitor(t,b,0,1.7);start(b,p);
        var crag=b.blockPosition().south(2);var wall=crag.south();var w=t.getLevel(); w.setBlockAndUpdate(crag,ReserveBeasts.CRAG.defaultBlockState());w.setBlockAndUpdate(wall,Blocks.STONE.defaultBlockState());
        p.setPos(b.position().add(2,0,0)); step(t,b,43);
        t.assertTrue(w.getBlockState(crag).isAir() && w.getBlockState(wall).is(Blocks.STONE) && b.phase()==ReserveBeast.Phase.REST,"Side-stepped horn removes only the designated crag");
        step(t,b,46);p.setPos(b.position().add(0,0,1));start(b,p);p.setPos(b.position().add(2,0,0));step(t,b,43);
        t.assertTrue(w.getBlockState(wall).is(Blocks.STONE) && b.phase()==ReserveBeast.Phase.REST,"Second rush into ordinary stone leaves it in place");t.succeed();
    }
    @GameTest public void interruptedChargeCannotResumeOrGrantCredit(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.ERUMPENT,2,2); var p=t.makeMockServerPlayerInLevel();
        try {
            p.setPos(b.position().add(0,0,1.8)); var before=b.position(); var crag=b.blockPosition().south(3);
            t.getLevel().setBlockAndUpdate(crag,ReserveBeasts.CRAG.defaultBlockState());
            t.assertTrue(b.canPossessNow(),"Idle beast is available"); start(b,p); step(t,b,28);
            t.assertFalse(b.canPossessNow(),"Possession is blocked mid-charge"); b.setNoAi(true); b.setNoAi(false); step(t,b,46);
            t.assertTrue(b.position().equals(before) && b.canPossessNow() && !FieldLessons.has(p,"erumpent"),"Resuming AI discards a stale attack");
            start(b,p); p.setPos(before.add(2,0,0)); step(t,b,43);
            t.assertTrue(FieldLessons.has(p,"erumpent") && t.getLevel().getBlockState(crag).isAir(),"Clean crag hit grants credit");
        } finally { b.discard(); t.getLevel().getServer().getPlayerList().remove(p); } t.succeed();
    }
    @GameTest public void beaconRequiresNewIgnitionAndCleanDodge(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.FIRE_CRAB,2,2); var p=t.makeMockServerPlayerInLevel();
        try {
            var lamp=b.blockPosition().south(3); var state=ReserveBeasts.BEACON.defaultBlockState();
            t.getLevel().setBlockAndUpdate(lamp,state); p.setHealth(1); p.setPos(b.position().add(0,0,1.6));
            start(b,p); step(t,b,42); t.assertTrue(p.getHealth()==1 && !FieldLessons.has(p,"fire_crab"),"Tagged student is spared but not credited");
            step(t,b,46); start(b,p); p.setPos(b.position().add(2,0,1)); step(t,b,42);
            t.assertFalse(FieldLessons.has(p,"fire_crab"),"Already lit beacon cannot count");
            step(t,b,46); t.getLevel().setBlockAndUpdate(lamp,state); p.setPos(b.position().add(0,0,1.6)); start(b,p);
            p.setPos(b.position().add(2,0,1)); step(t,b,42);
            t.assertTrue(FieldLessons.has(p,"fire_crab"),"Lighting a fresh beacon and dodging earns credit");
        } finally { b.discard(); t.getLevel().getServer().getPlayerList().remove(p); } t.succeed();
    }
    @GameTest public void skrewtMaturationAloneDoesNotCompleteJetCourse(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.BLAST_ENDED_SKREWT,2,2); var p=t.makeMockServerPlayerInLevel();
        try {
            p.setPos(b.position().add(0,0,1.8)); p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.SLIME_BALL,3));
            for(int i=0;i<3;i++) start(b,p);
            t.assertTrue(b.armored() && !FieldLessons.has(p,"blast_ended_skrewt"),"Feeding is not a beacon hit");
            p.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY); start(b,p);
            var lamp=b.blockPosition().south(3); t.getLevel().setBlockAndUpdate(lamp,ReserveBeasts.BEACON.defaultBlockState());
            p.setPos(b.position().add(2,0,1)); step(t,b,39);
            t.assertTrue(FieldLessons.has(p,"blast_ended_skrewt") && t.getLevel().getBlockState(lamp).getValue(BlockStateProperties.LIT),"Jet ignites the beacon and records the registered species id");
        } finally { b.discard(); t.getLevel().getServer().getPlayerList().remove(p); } t.succeed();
    }
    @GameTest public void spiderParleyNeedsActiveVolunteer(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.ACROMANTULA,2,2); var p=t.makeMockServerPlayerInLevel();
        try {
            p.setPos(b.position().add(0,0,2)); p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.STRING)); start(b,p);
            t.assertFalse(FieldLessons.has(p,"acromantula"),"Showing string to an idle spider is not a parley");
            p.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY); start(b,p); p.setShiftKeyDown(true); step(t,b,1);
            t.assertTrue(FieldLessons.has(p,"acromantula") && b.phase()==ReserveBeast.Phase.REST,"Negotiation ends the attack and grants credit");
        } finally { b.discard(); t.getLevel().getServer().getPlayerList().remove(p); } t.succeed();
    }
    @GameTest public void leavingTheEncounterDoesNotTransferAggro(GameTestHelper t) {
        var b=animal(t,ReserveBeasts.ERUMPENT,1,1);var p=visitor(t,b,0,1.8);start(b,p);Vec3 from=b.position(); p.setPos(from.add(0,0,9));step(t,b,40);
        t.assertTrue(b.phase()==ReserveBeast.Phase.REST && b.getTarget()==null && b.position().equals(from),"No chase, no retarget and no charge outside the eight-block encounter");t.succeed();
    }
}
