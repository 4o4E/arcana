package dev.mcharry.arcana.herb.crop;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class HerbCropGameTests {
    private static final InteractionHand HAND = InteractionHand.MAIN_HAND;
    private static BlockHitResult hit(BlockPos p) { return new BlockHitResult(Vec3.atCenterOf(p).add(-0.25,0.49,0),Direction.UP,p,false); }
    private static void use(GameTestHelper t, Player p, BlockPos pos) {
        t.getLevel().getBlockState(pos).useItemOn(p.getItemInHand(HAND),t.getLevel(),p,HAND,hit(pos));
    }
    @GameTest public void twelveSeedlingsGrowAndYieldWithRealInteractions(GameTestHelper t) {
        var l=t.getLevel(); var p=t.makeMockPlayer(GameType.SURVIVAL); var pos=t.absolutePos(new BlockPos(2,2,2));
        for (var k : HerbCrops.Kind.values()) {
            p.getInventory().clearContent(); l.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            var aquatic=k==HerbCrops.Kind.GILLYWEED;
            l.setBlockAndUpdate(pos.below(), (aquatic?Blocks.STONE:Blocks.FARMLAND).defaultBlockState());
            if (aquatic) l.setBlockAndUpdate(pos,Blocks.WATER.defaultBlockState());
            var seed=HerbCrops.item(k.id()+"_seedling"); p.setItemInHand(HAND,new ItemStack(seed));
            t.assertTrue(seed.useOn(new UseOnContext(p,HAND,hit(pos.below()))).consumesAction(), k+" seed places");
            var state=l.getBlockState(pos); var block=BuiltInRegistries.BLOCK.getOptional(HerbCrops.id(k.id()+"_crop")).orElseThrow();
            t.assertTrue(state.is(block)&&state.getValue(HerbCropBlock.AGE)==0,k+" starts at zero");
            var loot=Block.getDrops(state,l,pos,null);t.assertTrue(loot.size()==1&&loot.getFirst().is(seed),k+" break returns own seedling");
            int n=state.hasProperty(HerbCropBlock.BRANCH)?6:3;
            for(int i=0;i<n;i++) t.assertTrue(BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL),l,pos),k+" grows stage "+i);
            state=l.getBlockState(pos);t.assertTrue(state.getValue(HerbCropBlock.AGE)==3,k+" fully mature");
            var held=switch(k){case DITTANY,WORMWOOD,MALLOWSWEET ->new ItemStack(Items.SHEARS);case BUBOTUBER ->new ItemStack(Items.GLASS_BOTTLE);default ->ItemStack.EMPTY;};
            p.setItemInHand(HAND,held);
            if(k==HerbCrops.Kind.BUBOTUBER){use(t,p,pos);t.assertTrue(l.getBlockState(pos)==state&&held.getCount()==1,"No gloves: no bottle loss or yield");p.setItemInHand(InteractionHand.OFF_HAND,new ItemStack(HerbCrops.item("herbology_gloves")));}
            use(t,p,pos);
            var yield=switch(k){case HELLEBORE ->"prime_hellebore_flower";case VALERIAN ->"valerian_seedling";default ->k.yield;};
            boolean got=p.getInventory().contains(new ItemStack(HerbCrops.item(yield)));
            if(k==HerbCrops.Kind.FLUXWEED) got|=p.getInventory().contains(new ItemStack(HerbCrops.item("full_moon_fluxweed")));
            t.assertTrue(got,k+" gives correct harvest");
            var next=l.getBlockState(pos);
            if(k==HerbCrops.Kind.VALERIAN||k==HerbCrops.Kind.ASPHODEL) t.assertTrue(next.isAir(),k+" uprooted");
            else { t.assertTrue(next.is(block)&&next.getValue(HerbCropBlock.AGE)<3,k+" retains growing roots"); if(next.hasProperty(HerbCropBlock.BRANCH)) t.assertValueEqual(next.getValue(HerbCropBlock.BRANCH),3,"Other branch remains mature"); }
        }
        t.succeed();
    }
    @GameTest public void dryGillyweedCannotGrowAndDittanyRestoresHealth(GameTestHelper t) {
        var l=t.getLevel();var p=t.makeMockPlayer(GameType.SURVIVAL);var pos=t.absolutePos(new BlockPos(2,2,2));
        var gill=BuiltInRegistries.BLOCK.getOptional(HerbCrops.id("gillyweed_crop")).orElseThrow(); l.setBlockAndUpdate(pos.below(),Blocks.STONE.defaultBlockState());l.setBlockAndUpdate(pos,gill.defaultBlockState());
        t.assertFalse(BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL),l,pos),"Dry roots pause even with bonemeal");
        var leaf=HerbCrops.item("dittany_leaf"); p.setHealth(10);p.setItemInHand(HAND,new ItemStack(leaf,2));leaf.use(l,p,HAND);t.assertValueEqual(p.getHealth(),14F,"Dittany restores two hearts");t.assertValueEqual(p.getItemInHand(HAND).getCount(),1,"One leaf consumed");
        p.setHealth(p.getMaxHealth()); leaf.use(l,p,HAND);t.assertValueEqual(p.getItemInHand(HAND).getCount(),1,"Full health does not consume a leaf");
        var dive=HerbCrops.item("gillyweed_frond");dive.finishUsingItem(new ItemStack(dive),l,p);
        t.assertTrue(p.hasEffect(MobEffects.WATER_BREATHING)&&p.hasEffect(MobEffects.DOLPHINS_GRACE),"Gillyweed grants both effects");
        t.assertTrue(p.entityTags().contains(HerbCrops.DivingFrond.WARNING),"Eating arms the surfacing warning");t.succeed();
    }
    @GameTest public void mallowsweetPuzzleNeverDoubleCharges(GameTestHelper t) {
        var l=t.getLevel();var p=t.makeMockPlayer(GameType.SURVIVAL);var pos=t.absolutePos(new BlockPos(2,2,2));
        var plinth=BuiltInRegistries.BLOCK.getOptional(HerbCrops.id("mallowsweet_plinth")).orElseThrow();l.setBlockAndUpdate(pos,plinth.defaultBlockState());var leaves=new ItemStack(HerbCrops.item("mallowsweet_leaf"),3);p.setItemInHand(HAND,leaves);use(t,p,pos);use(t,p,pos);
        t.assertValueEqual(leaves.getCount(),2,"Starting and retrying cost only one leaf");t.assertValueEqual(l.getBlockState(pos).getValue(BlockStateProperties.AGE_2),1,"Awake but incomplete");
        for(var d:new Direction[]{Direction.NORTH,Direction.EAST,Direction.WEST})l.setBlockAndUpdate(pos.relative(d),Blocks.STONE_BRICKS.defaultBlockState());use(t,p,pos);use(t,p,pos);
        t.assertValueEqual(leaves.getCount(),2,"Solving and repeating cost nothing");t.assertValueEqual(l.getBlockState(pos).getSignal(l,pos,Direction.NORTH),15,"Solved puzzle emits persistent signal");t.succeed();
    }
}
