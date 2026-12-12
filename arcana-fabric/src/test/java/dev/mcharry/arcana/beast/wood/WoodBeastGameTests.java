package dev.mcharry.arcana.beast.wood;

import java.util.UUID;
import dev.mcharry.arcana.effect.mixin.ItemEntityAccess;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

public final class WoodBeastGameTests {
    @GameTest public void pouchMovesOneRealStackAndRejectsProtectedDrops(GameTestHelper test) {
        var w=test.getLevel(); var n=test.spawn(WoodBeasts.NIFFLER,1,1,1); var rival=test.spawn(WoodBeasts.NIFFLER,1,1,1);
        var p=test.makeMockPlayer(GameType.SURVIVAL); var stack=new ItemStack(Items.GOLD_NUGGET);
        stack.set(DataComponents.CUSTOM_NAME,Component.literal("Stamped coin"));
        var drop=new ItemEntity(w,n.getX(),n.getY()+.1,n.getZ(),stack); w.addFreshEntity(drop); drop.setNoPickUpDelay();
        drop.setTarget(UUID.randomUUID()); test.assertTrue(!n.take(w,drop),"A protected drop is never touched");
        drop.setTarget(null); drop.setNeverPickUp(); test.assertTrue(!n.take(w,drop),"Never-pickup drops are untouched");
        drop.setPickUpDelay(3); test.assertTrue(!n.take(w,drop),"Even a short pickup delay is respected");
        drop.setNoPickUpDelay(); n.setNoAi(true); test.assertTrue(!n.take(w,drop),"An AI-locked niffler cannot collect");
        n.setNoAi(false); test.assertTrue(n.take(w,drop) && !rival.take(w,drop),"Only one niffler obtains the one coin");
        n.setNoAi(true); n.mobInteract(p,InteractionHand.MAIN_HAND);
        test.assertTrue(w.getEntitiesOfClass(ItemEntity.class,n.getBoundingBox().inflate(1),ItemEntity::isAlive).isEmpty(),"No pouch release during a control lock");
        n.setNoAi(false); n.mobInteract(p,InteractionHand.MAIN_HAND); n.mobInteract(p,InteractionHand.MAIN_HAND);
        var out=w.getEntitiesOfClass(ItemEntity.class,n.getBoundingBox().inflate(1),ItemEntity::isAlive);
        test.assertTrue(out.size()==1 && out.getFirst().getItem().getCount()==1 && Component.literal("Stamped coin").equals(out.getFirst().getItem().get(DataComponents.CUSTOM_NAME)),"Repeated shaking returns exactly one original, including its metadata");
        test.assertTrue(p.getUUID().equals(((ItemEntityAccess)out.getFirst()).arcana$pickupTarget()),"Returned treasure is reserved for the recipient");test.succeed();
    }
    // The observation at tick 35 covers several autonomous 10-tick scans; the default deadline is 20.
    @GameTest(maxTicks = 45) public void nifflerSearchesWithoutOpeningContainers(GameTestHelper t) {
        t.setBlock(new BlockPos(1,0,1),Blocks.DIRT);
        var w=t.getLevel(); var n=t.spawn(WoodBeasts.NIFFLER,1,1,1); var chest=new BlockPos(2,1,1);t.setBlock(chest,Blocks.CHEST);
        var c=(net.minecraft.world.Container)w.getBlockEntity(t.absolutePos(chest)); c.setItem(0,new ItemStack(Items.GOLD_INGOT,4));
        var dropped=new ItemEntity(w,n.getX(),n.getY(),n.getZ(),new ItemStack(Items.IRON_INGOT,3),0,0,0);w.addFreshEntity(dropped);dropped.setNoPickUpDelay();
        t.runAtTickTime(35,()->{t.assertTrue(dropped.getItem().getCount()==2 && n.beastPose()==2,"Autonomous sniffing takes one unit, then returns to den");t.assertTrue(c.getItem(0).getCount()==4,"Nearby chest remains intact");t.succeed();});
    }
    @GameTest public void bowtruckleDefendsOnlyItsHostAndAcceptsFood(GameTestHelper t) {
        var guard=t.spawn(WoodBeasts.BOWTRUCKLE,1,1,1);var log=new BlockPos(2,1,1); t.setBlock(log,Blocks.OAK_LOG); t.setBlock(new BlockPos(1,0,1),Blocks.DIRT);
        var p=t.makeMockPlayer(GameType.SURVIVAL);p.setPos(guard.position());
        t.runAtTickTime(20,()->{
            guard.hostBroken(p,t.absolutePos(log.above()));t.assertTrue(guard.beastPose()!=2,"A different log does not provoke it");
            guard.hostBroken(p,t.absolutePos(log));t.assertTrue(guard.beastPose()==2,"Its own tree triggers a warning");
            var food=new ItemStack(Items.SPIDER_EYE,2);p.setItemInHand(InteractionHand.MAIN_HAND,food);
            guard.setNoAi(true);guard.mobInteract(p,InteractionHand.MAIN_HAND);t.assertTrue(food.getCount()==2,"Controlled guard does not consume an offering");
            guard.setNoAi(false);guard.mobInteract(p,InteractionHand.MAIN_HAND);t.assertTrue(guard.beastPose()==1 && guard.friend(p) && food.getCount()==1,"Feeding calms it and grants trust");t.succeed();
        });
    }
    @GameTest public void moonFertilizerOnlyAdvancesGrowingGreenhouseCrops(GameTestHelper t) {
        var w=t.getLevel(); var p=t.makeMockPlayer(GameType.SURVIVAL); var hand=InteractionHand.MAIN_HAND;
        var pos=t.absolutePos(new BlockPos(2,2,2)); var fertilizer=new ItemStack(WoodBeasts.FERTILIZER,3);
        p.setItemInHand(hand,fertilizer); p.setPos(net.minecraft.world.phys.Vec3.atCenterOf(pos).add(1,0,0));
        var ctx=new net.minecraft.world.item.context.UseOnContext(p,hand,new net.minecraft.world.phys.BlockHitResult(
                net.minecraft.world.phys.Vec3.atCenterOf(pos),net.minecraft.core.Direction.UP,pos,false));
        w.setBlockAndUpdate(pos.below(),Blocks.FARMLAND.defaultBlockState()); w.setBlockAndUpdate(pos,Blocks.WHEAT.defaultBlockState());
        fertilizer.useOn(ctx); t.assertTrue(fertilizer.getCount()==3 && w.getBlockState(pos)==Blocks.WHEAT.defaultBlockState(),"Not a general substitute for bone meal");
        var herb=net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(dev.mcharry.arcana.Arcana.id("dittany_crop"));
        w.setBlockAndUpdate(pos,herb.defaultBlockState()); fertilizer.useOn(ctx);
        var age=net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_3;
        t.assertTrue(fertilizer.getCount()==2 && w.getBlockState(pos).getValue(age)==2,"One dose supplies two normal growth steps");
        fertilizer.useOn(ctx); fertilizer.useOn(ctx);
        t.assertTrue(fertilizer.getCount()==1 && w.getBlockState(pos).getValue(age)==3,"Mature crops consume no extra dose"); t.succeed();
    }
    @GameTest public void moonWindowAndPuffskeinTrust(GameTestHelper t){
        t.assertTrue(Mooncalf.fullMoonNight(16000,1) && !Mooncalf.fullMoonNight(6000,1) && !Mooncalf.fullMoonNight(40000,.75f) && Mooncalf.fullMoonNight(8*24000L+16000,1),"Dance only on full-moon nights");
        var puff=t.spawn(WoodBeasts.PUFFSKEIN,1,1,1);var p=t.makeMockPlayer(GameType.SURVIVAL);p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.SWEET_BERRIES));
        puff.mobInteract(p,InteractionHand.MAIN_HAND); t.assertTrue(puff.friend(p) && p.getMainHandItem().isEmpty(),"A real berry befriends the puffskein");
        p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.BRUSH));puff.mobInteract(p,InteractionHand.MAIN_HAND);puff.mobInteract(p,InteractionHand.MAIN_HAND);
        t.assertTrue(t.getLevel().getEntitiesOfClass(ItemEntity.class,puff.getBoundingBox().inflate(1),i->i.getItem().is(Items.STRING)).size()==1,"Repeated brushing cannot duplicate the coat");t.succeed();
    }
}
