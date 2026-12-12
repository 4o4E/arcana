package dev.mcharry.arcana.beast.vale;

import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public final class ValeBeastGameTests {
    private static final InteractionHand HAND=InteractionHand.MAIN_HAND;
    private static void floor(GameTestHelper t){for(int x=0;x<=7;x++)for(int z=0;z<=7;z++)t.setBlock(new BlockPos(x,1,z),Blocks.STONE);}
    private static void hand(ServerPlayer p,Item i){p.setItemInHand(HAND,i.getDefaultInstance());}
    private static void remove(GameTestHelper t,ServerPlayer p){t.getLevel().getServer().getPlayerList().remove(p);}
    @GameTest public void zouwuRequiresTrustAndRechecksTheWholeRiddenCauseway(GameTestHelper t){
        floor(t);var w=t.getLevel();var cat=t.spawn(ValeBeasts.ZOUWU,1,2,3);Vec3 a=Vec3.atBottomCenterOf(t.absolutePos(new BlockPos(1,2,3)));cat.setPos(a);cat.den();
        w.setBlockAndUpdate(cat.den().below(),Blocks.CHISELED_STONE_BRICKS.defaultBlockState());w.setBlockAndUpdate(cat.den().east(4).below(),Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
        var p=t.makeMockServerPlayerInLevel();try{
            p.setPos(a.add(0,0,2));cat.mobInteract(p,HAND);t.assertFalse(p.isPassenger(),"No ride before bonding");hand(p,Items.STRING);
            for(int i=0;i<30;i++)cat.think(w);cat.mobInteract(p,HAND);t.assertTrue(cat.trusts(p),"String and time calm the actual animal");p.setItemInHand(HAND,ItemStack.EMPTY);cat.mobInteract(p,HAND);t.assertTrue(p.getVehicle()==cat,"Bonded player mounts");
            hand(p,Items.STRING);BlockPos obstacle=cat.den().east(2).above(2);w.setBlockAndUpdate(obstacle,Blocks.STONE.defaultBlockState());cat.think(w);t.assertTrue(cat.position().distanceToSqr(a)<.001,"Rider-height obstruction rejects departure");
            w.setBlockAndUpdate(obstacle,Blocks.AIR.defaultBlockState());p.setItemInHand(HAND,ItemStack.EMPTY);cat.think(w);hand(p,Items.STRING);for(int i=0;i<20;i++)cat.think(w);
            t.assertTrue(cat.position().distanceToSqr(a.add(4,0,0))<.001 && p.getVehicle()==cat,"Fixed safe station reached with rider");t.assertFalse(cat.canUsePortal(true),"Mount cannot enter a portal");
        }finally{p.stopRiding();remove(t,p);}t.succeed();
    }
    @GameTest public void zouwuCanLinkANonDefaultLaneAndStopForMissingFloor(GameTestHelper t) {
        floor(t); var w=t.getLevel(); var cat=t.spawn(ValeBeasts.ZOUWU,3,2,1);
        var a=t.absolutePos(new BlockPos(3,2,1)); cat.setPos(Vec3.atBottomCenterOf(a)); cat.den();
        var b=a.south(5); w.setBlockAndUpdate(a.below(),Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
        w.setBlockAndUpdate(b.below(),Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
        var p=t.makeMockServerPlayerInLevel();
        try {
            p.setPos(cat.position().add(-2,0,0)); p.setYRot(0); cat.keeper=p.getUUID();
            hand(p,Items.CHISELED_STONE_BRICKS); cat.mobInteract(p,HAND);
            t.assertTrue(cat.station().equals(b),"Keeper can configure a southbound five-block route");
            p.setItemInHand(HAND,ItemStack.EMPTY); cat.mobInteract(p,HAND); hand(p,Items.STRING); cat.think(w);
            t.assertFalse(cat.canPossessNow(),"Never interrupt an occupied route");
            Vec3 before=cat.position(); w.setBlockAndUpdate(a.south(4).below(),Blocks.AIR.defaultBlockState()); cat.think(w);
            t.assertTrue(cat.position().equals(before),"Missing floor stops the ride before the gap");
            w.setBlockAndUpdate(a.south(4).below(),Blocks.STONE.defaultBlockState());
            for(int i=0;i<20;i++)cat.think(w);
            t.assertTrue(cat.position().distanceToSqr(Vec3.atBottomCenterOf(b))<.001 && FieldLessons.has(p,"zouwu"),"Arrival earns credit");
            p.setItemInHand(HAND,ItemStack.EMPTY);cat.think(w);hand(p,Items.STRING);
            for(int i=0;i<20;i++)cat.think(w);
            t.assertTrue(cat.position().distanceToSqr(Vec3.atBottomCenterOf(a))<.001,"Re-equip to return home");
        }finally{p.stopRiding();remove(t,p);} t.succeed();
    }
    @GameTest public void graphornYieldsThenPushesOnlyTheDesignatedStone(GameTestHelper t){
        floor(t);var w=t.getLevel();var g=t.spawn(ValeBeasts.GRAPHORN,2,2,3);Vec3 a=Vec3.atBottomCenterOf(t.absolutePos(new BlockPos(2,2,3)));g.setPos(a);g.den();var p=t.makeMockServerPlayerInLevel();
        try{p.setPos(a.add(0,0,2));hand(p,Items.WHEAT);g.mobInteract(p,HAND);t.assertFalse(g.trusts(p),"Food alone cannot skip the warning");p.setItemInHand(HAND,ItemStack.EMPTY);g.mobInteract(p,HAND);p.setPos(a.add(4.2,0,0));g.think(w);p.setPos(a.add(0,0,2));hand(p,Items.WHEAT);g.mobInteract(p,HAND);t.assertTrue(g.trusts(p),"Retreat then offer succeeds");
            p.setItemInHand(HAND,ItemStack.EMPTY);g.mobInteract(p,HAND);t.assertTrue(p.getVehicle()==g,"Trusted heavy mount");hand(p,Items.WHEAT);p.setYRot(-90);p.setLastClientInput(new Input(true,false,false,false,false,false,false));
            var rock=t.spawn(ValeBeasts.BOULDER,4,2,3);rock.setPos(a.add(2,0,0));Vec3 before=rock.position();BlockPos wall=rock.blockPosition().east();w.setBlockAndUpdate(wall,Blocks.BRICKS.defaultBlockState());g.think(w);t.assertTrue(rock.position().equals(before) && w.getBlockState(wall).is(Blocks.BRICKS),"Existing building is not moved or replaced");w.setBlockAndUpdate(wall,Blocks.AIR.defaultBlockState());
            t.assertFalse(FieldLessons.has(p,"graphorn"),"Blocked push awards nothing");
            w.setBlockAndUpdate(wall.below(),Blocks.CHISELED_STONE_BRICKS.defaultBlockState()); g.think(w);
            t.assertTrue(rock.position().distanceToSqr(before.add(1,0,0))<.001 && FieldLessons.has(p,"graphorn"),"Reaching the goal moves just the quest entity and records the lesson");
        }finally{p.stopRiding();remove(t,p);}t.succeed();
    }
    @GameTest public void survivalKitDeploysOnceAndOnlyThePlacerCanRecoverIt(GameTestHelper t) {
        floor(t); var w=t.getLevel(); var pos=t.absolutePos(new BlockPos(3,2,3));
        var p=(ServerPlayer)t.makeMockServerPlayer(GameType.SURVIVAL);
        var other=(ServerPlayer)t.makeMockServerPlayer(GameType.SURVIVAL);
        p.setPos(Vec3.atBottomCenterOf(pos).add(0,0,2)); other.setPos(p.position());
        var hit=new BlockHitResult(Vec3.atBottomCenterOf(pos),Direction.UP,pos.below(),false);
        hand(p,ValeBeasts.BOULDER_KIT);
        ValeBeasts.BOULDER_KIT.useOn(new UseOnContext(p,HAND,hit));
        var stones=w.getEntitiesOfClass(ValeBoulder.class,new AABB(pos));
        t.assertTrue(stones.size()==1 && p.getMainHandItem().isEmpty(),"One paid kit creates exactly one stone");
        var rock=stones.getFirst(); other.setShiftKeyDown(true); rock.interact(other,HAND,Vec3.ZERO);
        t.assertTrue(rock.isAlive() && other.getMainHandItem().isEmpty(),"Another player cannot take the kit");
        p.setShiftKeyDown(true); rock.interact(p,HAND,Vec3.ZERO);
        t.assertTrue(rock.isRemoved() && p.getMainHandItem().is(ValeBeasts.BOULDER_KIT),"The placer recovers one paid kit");
        p.setItemInHand(HAND,ItemStack.EMPTY); rock.interact(p,HAND,Vec3.ZERO);
        t.assertTrue(p.getMainHandItem().isEmpty(),"A repeated packet cannot create another kit"); t.succeed();
    }
    @GameTest public void runespoorMiddleHeadOpensQuietCrossing(GameTestHelper t){
        floor(t);var w=t.getLevel();var snake=t.spawn(ValeBeasts.RUNESPOOR,3,2,3);var a=Vec3.atBottomCenterOf(snake.den());var p=t.makeMockServerPlayerInLevel();try{
            p.setPos(a.add(-2,0,0));p.setShiftKeyDown(true);snake.mobInteract(p,HAND);p.setPos(a.add(2,0,0));snake.think(w);t.assertFalse(snake.trusts(p),"Survey head does not grant passage");
            for(int i=0;i<31;i++)snake.think(w);t.assertTrue(snake.posture()==1,"Middle head takes over");p.setPos(a.add(-2,0,0));snake.mobInteract(p,HAND); t.assertFalse(snake.canPossessNow(),"A crossing cannot be interrupted");
            Vec3 still=snake.position();p.setPos(a.add(2,0,0));snake.think(w);t.assertTrue(snake.trusts(p) && FieldLessons.has(p,"runespoor"),"Crouched crossing is recognized");t.assertTrue(snake.position().distanceToSqr(still)<.01,"No competing head movement during passage");
        }finally{remove(t,p);}t.succeed();
    }
}
