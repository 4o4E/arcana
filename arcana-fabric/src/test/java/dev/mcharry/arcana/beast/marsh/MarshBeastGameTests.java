package dev.mcharry.arcana.beast.marsh;

import dev.mcharry.arcana.effect.SoulAppearance;
import dev.mcharry.arcana.nature.FieldLessons;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public final class MarshBeastGameTests {
    private static ServerPlayer pool(GameTestHelper h) {
        for(int x=0;x<3;x++) for(int z=0;z<3;z++) {h.setBlock(x,0,z,Blocks.CLAY); h.setBlock(x,1,z,Blocks.WATER);h.setBlock(x,2,z,Blocks.WATER);}
        h.setBlock(1,1,1,Blocks.SEAGRASS);
        var p=(ServerPlayer)h.makeMockServerPlayer(GameType.SURVIVAL);
        var v=Vec3.atBottomCenterOf(h.absolutePos(new BlockPos(1,1,1)));p.setPos(v.x,v.y,v.z); p.baseTick();return p;
    }
    @GameTest public void boundedUnderwaterGripSharesEscapeWindow(GameTestHelper h) {
        var p=pool(h);var l=h.getLevel();var g=h.spawn(MarshBeasts.GRINDYLOW,2,1,1);g.baseTick();
        h.assertTrue(g.begin(l,p),"Reeds and an immersed survivor start the tell");
        var other=h.spawn(MarshBeasts.GRINDYLOW,1,1,2);other.baseTick();
        h.assertFalse(other.begin(l,p),"Two ambushers cannot chain the same swimmer");
        for(int i=0;i<Grindylow.TELL;i++)g.customServerAiStep(l);
        h.assertTrue(g.stance()==2,"Tell becomes an actual grip");
        Vec3 v=Grindylow.brake(new Vec3(.5,.24,-.3));h.assertTrue(v.horizontalDistanceSqr()<.04 && v.y==.24,"Brake reduces horizontal motion, never ascent");
        int air=p.getAirSupply();for(int i=0;i<Grindylow.GRIP;i++)g.customServerAiStep(l);
        h.assertTrue(g.stance()==0 && g.coolingDown() && p.getAirSupply()==air && !other.begin(l,p),"Grip expires without draining air; shared immunity outlasts release");h.succeed();
    }
    @GameTest public void possessionInterruptsTheGripWithoutRemovingEscapeProtection(GameTestHelper h) {
        var p=pool(h); var g=h.spawn(MarshBeasts.GRINDYLOW,2,1,1);g.baseTick();
        h.assertTrue(g.begin(h.getLevel(),p),"Start encounter");
        for(int i=0;i<Grindylow.TELL;i++)g.customServerAiStep(h.getLevel());
        g.interruptForPossession(); g.interruptForPossession();
        h.assertTrue(g.stance()==0 && g.coolingDown() && !g.begin(h.getLevel(),p),"No stale grip or immediate restart"); h.succeed();
    }
    @GameTest public void crouchingBreaksReedGrip(GameTestHelper h) {
        var p=pool(h);var g=h.spawn(MarshBeasts.GRINDYLOW,2,1,1);g.baseTick();
        h.assertTrue(g.begin(h.getLevel(),p),"Start encounter");p.setShiftKeyDown(true);g.customServerAiStep(h.getLevel());
        h.assertTrue(g.stance()==0 && g.coolingDown() && FieldLessons.has(p,"grindylow"),"Sneaking interrupts even during the tell");h.succeed();
    }
    @GameTest public void quietFeetAttractPlimpyAndBucketCollectsFish(GameTestHelper h) {
        var p=pool(h);var fish=h.spawn(MarshBeasts.PLIMPY,1,1,1);fish.baseTick();float health=p.getHealth();
        h.assertTrue(fish.tap(h.getLevel(),p) && FieldLessons.has(p,"plimpy"),"Stationary immersed player gets a tap");
        h.assertTrue(!fish.tap(h.getLevel(),p) && p.getHealth()==health,"Fish scatters; it cannot repeatedly attack feet");
        p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.WATER_BUCKET));
        SoulAppearance.set(fish,SoulAppearance.CONTROLLED);
        fish.interact(p,InteractionHand.MAIN_HAND,Vec3.ZERO);
        h.assertTrue(fish.isAlive() && p.getMainHandItem().is(Items.WATER_BUCKET),"A possessed fish stays out of the bucket");
        SoulAppearance.set(fish,0);
        fish.interact(p,InteractionHand.MAIN_HAND,Vec3.ZERO);
        h.assertTrue(p.getMainHandItem().is(MarshBeasts.PLIMPY_BUCKET) && fish.isRemoved(),"Native survival bucket pickup transfers the actual fish");h.succeed();
    }
    @GameTest public void dugbogFeedsOnlyOnOfferedRoots(GameTestHelper h) {
        var l=h.getLevel();var pos=new BlockPos(1,1,1);var d=h.spawn(MarshBeasts.DUGBOG,pos);
        var root=BuiltInRegistries.ITEM.getValue(Identifier.parse("arcana:mature_mandrake_root"));
        h.assertTrue(root!=null && root!=Items.AIR,"Herbology mature root is registered");
        var bait=h.spawnItem(root,pos);bait.setItem(new ItemStack(root,3));
        bait.setPickUpDelay(10);
        h.assertFalse(d.eat(l,bait),"Do not take a fresh drop");
        bait.setNoPickUpDelay(); bait.setTarget(java.util.UUID.randomUUID());
        h.assertFalse(d.eat(l,bait),"Do not take a reserved drop");
        bait.setTarget(null);
        d.setPos(Vec3.atBottomCenterOf(h.absolutePos(pos)).add(.4,0,0));
        bait.setPos(d.position().add(1.25,0,0));
        h.setBlock(2,1,1,Blocks.STONE);
        h.assertFalse(d.eat(l,bait),"Do not eat through a wall");
        bait.setPos(d.position());
        var feeder=(ServerPlayer)h.makeMockServerPlayer(GameType.SURVIVAL);
        feeder.setPos(d.position()); bait.setThrower(feeder);
        h.setBlock(2,1,1,Blocks.FARMLAND);
        h.assertTrue(d.eat(l,bait) && bait.getItem().getCount()==2 && FieldLessons.has(feeder,"dugbog") && !d.eat(l,bait),"One dropped root consumed; meal cooldown blocks repeated rewards");
        h.assertTrue(!l.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,d.getBoundingBox().inflate(2),e->e.getItem().is(MarshBeasts.BOG_BARK)).isEmpty(),"Shed bark is obtainable");
        h.assertTrue(l.getBlockState(h.absolutePos(new BlockPos(2,1,1))).is(Blocks.FARMLAND),"Farm block stayed intact");h.succeed();
    }
}
