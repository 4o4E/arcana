package dev.mcharry.arcana.herb.active;

import static dev.mcharry.arcana.herb.active.ActiveHerbs.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.*;

public final class ActiveHerbGameTests {
    static final BlockPos ORIGIN=new BlockPos(2,2,2);
    static void click(ServerLevel l,BlockPos b,ServerPlayer p){var s=l.getBlockState(b);((HerbBlock)s.getBlock()).useWithoutItem(s,l,b,p,new BlockHitResult(Vec3.atCenterOf(b),Direction.UP,b,false));}
    static void remove(ServerLevel l,ServerPlayer... players){for(var p:players) l.getServer().getPlayerList().remove(p);}
    static void setup(ServerPlayer p,BlockPos b){p.getAbilities().mayBuild=true;p.setPos(Vec3.atCenterOf(b).add(0,0,1));}
    @GameTest public void mandrakeHarvestIsAtomicAndProtectsEachListener(GameTestHelper h){
        var l=h.getLevel();var b=h.absolutePos(ORIGIN);var actor=h.makeMockServerPlayerInLevel();var protectedPupil=h.makeMockServerPlayerInLevel();var stranger=h.makeMockServerPlayerInLevel();
        try {for(var p:new ServerPlayer[]{actor,protectedPupil,stranger})setup(p,b);
            var plant=Species.MANDRAKE.block;l.setBlockAndUpdate(b,plant.defaultBlockState().setValue(HerbBlock.PHASE,2));
            protectedPupil.setItemSlot(EquipmentSlot.HEAD,new ItemStack(EARMUFFS));HerbActivity.enroll(l,protectedPupil,b,Species.MANDRAKE);
            click(l,b,actor);click(l,b,actor);
            h.assertTrue(actor.hasEffect(STUN),"Unmuffled harvester hears the mature scream");h.assertFalse(protectedPupil.hasEffect(STUN),"Enrolled learner's earmuffs work");h.assertFalse(stranger.hasEffect(STUN),"Passers-by are never disabled");
            h.assertValueEqual(actor.getInventory().countItem(ROOT),1,"Two pulls cannot produce two mature roots");
            h.assertValueEqual(l.getBlockState(b).getValue(HerbBlock.PHASE),3,"Spent plant is recovering");
        } finally{remove(l,actor,protectedPupil,stranger);}h.succeed();
    }
    @GameTest public void lumosReleasesOnlyOneSnareBed(GameTestHelper h){var l=h.getLevel();var a=h.absolutePos(ORIGIN);var b=a.east();var left=h.makeMockServerPlayerInLevel();var right=h.makeMockServerPlayerInLevel();
        try {setup(left,a);setup(right,b);var plant=Species.SNARE.block;l.setBlockAndUpdate(a,plant.defaultBlockState());l.setBlockAndUpdate(b,plant.defaultBlockState());click(l,a,left);click(l,b,right);
            h.assertTrue(HerbActivity.enrolled(l,left,a,Species.SNARE)&&HerbActivity.enrolled(l,right,b,Species.SNARE),"Both pupils opted in to their own bed");
            h.assertTrue(spellAt(l,left,"lumos",Vec3.atCenterOf(a)),"Cast reaches the first root only");h.assertValueEqual(l.getBlockState(a).getValue(HerbBlock.PHASE),3,"Selected bed relaxed");h.assertValueEqual(l.getBlockState(b).getValue(HerbBlock.PHASE),0,"Adjacent bed untouched");
            h.assertFalse(spellAt(l,left,"incendio",Vec3.atCenterOf(a.above(3))),"Unaffected terrain not claimed by herb code");
        } finally{remove(l,left,right);}h.succeed();}
    @GameTest public void nurseryDefenseRequiresAnEnemyAttackingItsOwner(GameTestHelper h){
        var b=h.absolutePos(ORIGIN);
        // The in-level helper overrides gameMode() with CREATIVE, which Mob.asValidTarget rejects.
        var survival=net.minecraft.world.level.GameType.SURVIVAL;
        var owner=(ServerPlayer)h.makeMockServerPlayer(survival);
        var other=(ServerPlayer)h.makeMockServerPlayer(survival);
        var zombie=h.spawn(EntityTypes.ZOMBIE,ORIGIN);
        try {
            setup(owner,b);setup(other,b.east());
            zombie.setTarget(other);
            h.assertTrue(zombie.getTarget()==other,"Vanilla accepted the other survival player");
            h.assertFalse(threat(owner,zombie),"No interference in another player's encounter");
            zombie.setTarget(owner);
            h.assertTrue(zombie.getTarget()==owner,"Vanilla accepted the plant owner's identity");
            h.assertTrue(threat(owner,zombie),"An attacker is a valid target");
            zombie.setTarget(null);
            h.assertFalse(threat(owner,zombie),"No target after disengagement");
        } finally {zombie.discard();} // These two mocks are not installed in the server player list.
        h.succeed();
    }
    @GameTest public void stumpOpensOnceAndPuffapodsRequireSoil(GameTestHelper h){var l=h.getLevel();var b=h.absolutePos(ORIGIN);var p=h.makeMockServerPlayerInLevel();
        try {setup(p,b);l.setBlockAndUpdate(b,Species.STUMP.block.defaultBlockState());click(l,b,p);click(l,b,p);h.assertValueEqual(p.getInventory().countItem(POD),0,"Alone with unrestrained vines cannot harvest");
            h.assertTrue(spellAt(l,p,"petrificus_totalus",Vec3.atCenterOf(b)),"Binding exposes pod");click(l,b,p);click(l,b,p);h.assertValueEqual(p.getInventory().countItem(POD),1,"Cooldown prevents repeat harvest");
            l.setBlockAndUpdate(b.below(),Blocks.STONE.defaultBlockState());h.assertFalse(HerbFlight.soil(l,b.below()),"Stone cannot flower");l.setBlockAndUpdate(b.below(),Blocks.DIRT.defaultBlockState());h.assertTrue(HerbFlight.soil(l,b.below()),"Soil receives flowers");
        } finally{remove(l,p);}h.succeed();}
}
