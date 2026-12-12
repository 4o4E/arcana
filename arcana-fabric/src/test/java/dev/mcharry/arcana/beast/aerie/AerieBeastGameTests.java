package dev.mcharry.arcana.beast.aerie;

import static dev.mcharry.arcana.beast.aerie.AerieBeasts.Kind.*;
import dev.mcharry.arcana.nature.FieldLessons;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.*;

public final class AerieBeastGameTests {
    private static final InteractionHand HAND=InteractionHand.MAIN_HAND;
    private static void offer(AerieBeast mob,ServerPlayer p,Item item){p.setItemInHand(HAND,new ItemStack(item));mob.mobInteract(p,HAND);}
    private static void advance(AerieBeast b,GameTestHelper t,int n){for(int i=0;i<n;i++)b.step(t.getLevel());}
    private static void leave(GameTestHelper t,ServerPlayer p){t.getLevel().getServer().getPlayerList().remove(p);}

    @GameTest public void carriageHasARealSeatAndChecksTheRoute(GameTestHelper t){
        var p=t.makeMockServerPlayerInLevel();
        try{
            for(int x=0;x<8;x++)for(int z=0;z<8;z++)t.setBlock(new BlockPos(x,1,z),Blocks.STONE);
            BlockPos end=new BlockPos(5,1,5),wall=new BlockPos(4,3,4);
            t.setBlock(end,Blocks.LODESTONE);t.setBlock(wall,Blocks.STONE);
            var horse=t.spawn(THESTRAL.type,new BlockPos(2,2,2));
            horse.snapTo(Vec3.atBottomCenterOf(t.absolutePos(new BlockPos(2,2,2))),0,0);
            var compass=new ItemStack(Items.COMPASS);
            compass.set(DataComponents.LODESTONE_TRACKER,new LodestoneTracker(Optional.of(GlobalPos.of(t.getLevel().dimension(),t.absolutePos(end))),true));
            p.setItemInHand(HAND,compass);horse.mobInteract(p,HAND);
            t.assertTrue(!horse.isVehicle(),"A blocked line cannot be registered");
            t.setBlock(wall,Blocks.AIR);horse.mobInteract(p,HAND);
            t.assertTrue(horse.getFirstPassenger() instanceof ThestralCarriage && !horse.canPossessNow(),"Separate coach must lock out possession");
            var cart=(ThestralCarriage)horse.getFirstPassenger();
            p.setItemInHand(HAND,ItemStack.EMPTY);cart.interact(p,HAND,Vec3.ZERO);
            t.assertTrue(p.getVehicle()==cart && !AerieBeasts.canSeeThestral(p),"Board the coach, not the hidden horse");
            advance(horse,t,40);
            t.assertTrue(!p.isPassenger() && cart.position().distanceToSqr(Vec3.atBottomCenterOf(t.absolutePos(end).above()))<.001
                    && FieldLessons.has(p,"thestral"),"Safe automatic station arrival");
        }finally{leave(t,p);}t.succeed();
    }

    @GameTest public void phoenixTransfersOneOriginalAndReturns(GameTestHelper t){
        var sender=t.makeMockServerPlayerInLevel();var to=t.makeMockServerPlayerInLevel();
        try{
            var bird=t.spawn(PHOENIX.type,new BlockPos(3,2,3));
            to.snapTo(bird.position().add(.9,0,0),0,0);sender.snapTo(bird.position().add(-1,0,0),0,0);
            var letter=new ItemStack(Items.WRITTEN_BOOK);
            letter.set(DataComponents.WRITTEN_BOOK_CONTENT,new WrittenBookContent(Filterable.passThrough(to.getGameProfile().name()),"Sender",0,List.of(),true));
            sender.setItemInHand(HAND,letter);bird.mobInteract(sender,HAND);
            t.assertTrue(!bird.canPossessNow(),"Mail in flight must lock possession");
            sender.setItemInHand(HAND,ItemStack.EMPTY);advance(bird,t,2);
            t.assertTrue(letter.getCount()==1 && to.getInventory().countItem(Items.WRITTEN_BOOK)==0,"Switching hands cancels without copies");
            sender.setItemInHand(HAND,letter);bird.mobInteract(sender,HAND);advance(bird,t,4);
            t.assertTrue(letter.isEmpty() && to.getInventory().countItem(Items.WRITTEN_BOOK)==1 && bird.posture()==AerieBeast.PERCHED
                    && FieldLessons.has(sender,"phoenix"),"Exactly one letter must arrive and the courier must return");
        }finally{leave(t,to);leave(t,sender);}t.succeed();
    }

    @GameTest public void onlyReverseCluesAtTheDeskSolveTheArchive(GameTestHelper t){
        var p=t.makeMockServerPlayerInLevel();try{
            var bird=t.spawn(JOBBERKNOLL.type,new BlockPos(3,2,3));var desk=new BlockPos(4,2,3);
            t.setBlock(desk,Blocks.LECTERN);offer(bird,p,Items.BOOK);advance(bird,t,36);
            for(Item item:List.of(Items.OAK_DOOR,Items.AMETHYST_SHARD,Items.BELL,Items.OAK_DOOR)){
                t.assertTrue(!FieldLessons.has(p,"jobberknoll"),"No early credit");
                p.setItemInHand(HAND,new ItemStack(item));AerieBeast.answerAt(p,HAND,t.absolutePos(desk));
                t.assertTrue(p.getItemInHand(HAND).getCount()==1,"A clue is not a payment");
            }
            t.assertTrue(FieldLessons.has(p,"jobberknoll") && bird.canPossessNow() && bird.isSilent(),"Lectern puzzle finished silently");
        }finally{leave(t,p);}t.succeed();
    }

    @GameTest public void eachEggActuallyPlacesItsOwnLivingSpecies(GameTestHelper t){
        ServerPlayer p=t.makeMockServerPlayerInLevel();try{
            int i=0;for(var k:AerieBeasts.Kind.values()){
                BlockPos floor=new BlockPos(2+i%2*3,1,2+i/2*3);i++;t.setBlock(floor,Blocks.STONE);BlockPos abs=t.absolutePos(floor);
                ItemStack stack=new ItemStack(k.egg);t.assertTrue(SpawnEggItem.getType(stack)==k.type,"Egg type mismatch: "+k.id);p.setItemInHand(HAND,stack);
                k.egg.useOn(new UseOnContext(p,HAND,new BlockHitResult(Vec3.atCenterOf(abs).add(0,.5,0),Direction.UP,abs,false)));
                t.assertTrue(t.getLevel().getEntitiesOfClass(AerieBeast.class,new AABB(abs.above()).inflate(.55)).stream().anyMatch(b->b.kind==k&&b.isAlive()&&b.getType()==k.type),"Egg failed to place "+k.id);
            }
        }finally{leave(t,p);}t.succeed();
    }
    @GameTest public void remembranceBelongsToObserverNotHorse(GameTestHelper t){
        var horse=t.spawn(THESTRAL.type,new BlockPos(3,2,3));ServerPlayer reader=t.makeMockServerPlayerInLevel(),guest=t.makeMockServerPlayerInLevel();try{
            offer(horse,reader,Items.BOOK);t.assertTrue(AerieBeasts.canSeeThestral(reader)&&!AerieBeasts.canSeeThestral(guest),"Reading must not unlock another observer");
            guest.setItemInHand(HAND,ItemStack.EMPTY);horse.mobInteract(guest,HAND);t.assertTrue(guest.getVehicle()==horse&&horse.posture()==AerieBeast.FLIGHT,"Uninitiated traveler can board the fixed route");
            guest.stopRiding();advance(horse,t,1);t.assertTrue(horse.posture()==AerieBeast.RETURN,"Empty harness returns to stand");
        }finally{leave(t,guest);leave(t,reader);}t.succeed();
    }
    @GameTest public void phoenixRescuesOnceAndGrowsBackFromEmbers(GameTestHelper t){
        var b=t.spawn(PHOENIX.type,new BlockPos(3,2,3));ServerPlayer p=t.makeMockServerPlayerInLevel();try{
            p.snapTo(b.position().add(.6,0,0),0,0);p.setHealth(3);offer(b,p,Items.PAPER);advance(b,t,1);
            t.assertTrue(p.getHealth()==9 && b.posture()==AerieBeast.RETURN,"Rescue must heal the bound patient");advance(b,t,1);p.setHealth(3);offer(b,p,Items.PAPER);t.assertTrue(b.posture()==AerieBeast.PERCHED,"Tears are not farmable");
            advance(b,t,AerieBeast.LIFETIME+1);t.assertTrue(b.posture()==AerieBeast.EMBERS,"An aged phoenix returns to the nest and burns");advance(b,t,40);t.assertTrue(b.posture()==AerieBeast.CHICK,"Embers hatch a chick");advance(b,t,1200);t.assertTrue(b.posture()==AerieBeast.PERCHED,"The chick matures");
        }finally{leave(t,p);}t.succeed();
    }
    @GameTest public void thunderbirdWarnsBeforeItsLocalGust(GameTestHelper t){
        var b=t.spawn(THUNDERBIRD.type,new BlockPos(3,2,3));ServerPlayer p=t.makeMockServerPlayerInLevel();try{
            boolean weather=t.getLevel().isThundering();offer(b,p,Items.FEATHER);advance(b,t,120);t.assertTrue(b.posture()==AerieBeast.CHARGING,"Patrol precedes charge");advance(b,t,29);t.assertTrue(b.posture()==AerieBeast.CHARGING,"Charge warning must last");advance(b,t,1);t.assertTrue(b.posture()==AerieBeast.GUST,"Charge releases updraft");advance(b,t,40);t.assertTrue(b.posture()==AerieBeast.RETURN && t.getLevel().isThundering()==weather,"Local event leaves global weather alone");
        }finally{leave(t,p);}t.succeed();
    }
    @GameTest public void jobberknollListensButOnlyLecternPlaysTheRecord(GameTestHelper t){
        var b=t.spawn(JOBBERKNOLL.type,new BlockPos(3,2,3));ServerPlayer p=t.makeMockServerPlayerInLevel();try{
            offer(b,p,Items.BOOK);t.assertTrue(b.isSilent()&&b.posture()==AerieBeast.LISTEN,"A living jobberknoll only listens");BlockPos desk=new BlockPos(4,2,3);t.setBlock(desk,Blocks.LECTERN);offer(b,p,Items.BOOK);t.assertTrue(b.posture()==AerieBeast.ARCHIVE,"Book at lectern starts historical playback");advance(b,t,25);t.assertTrue(b.posture()==AerieBeast.ARCHIVE&&b.isSilent(),"The record must not give the bird a voice");t.setBlock(desk,Blocks.AIR);advance(b,t,1);t.assertTrue(b.posture()==AerieBeast.PERCHED,"Removing the desk cancels the recording");
        }finally{leave(t,p);}t.succeed();
    }
}
