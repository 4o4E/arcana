package dev.mcharry.arcana.beast.trail;

import dev.mcharry.arcana.effect.SpellEffects;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

public final class TrailBeastGameTests {
    private static final InteractionHand HAND=InteractionHand.MAIN_HAND;
    private static void hold(Player p,Item item) { p.setItemInHand(HAND,new ItemStack(item)); }

    @GameTest public void demiguiseReadsMotionNotFacing(GameTestHelper t) {
        var w=t.getLevel(); var ape=t.spawn(TrailBeasts.DEMIGUISE,2,1,2); var p=t.makeMockPlayer(GameType.SURVIVAL);
        for(int i=0;i<3;i++) { p.setPos(ape.position().add(0,0,3-i*.5)); ape.observe(w,p); }
        t.assertTrue(ape.isInvisible(),"Two measured advances trigger anticipatory camouflage");
        for(int i=0;i<3;i++) ape.observe(w,p);
        t.assertTrue(!ape.isInvisible(),"Stopping reveals the animal");
        p.setShiftKeyDown(true); hold(p,Items.SWEET_BERRIES); ape.mobInteract(p,HAND);
        t.assertTrue(p.getMainHandItem().isEmpty(),"Crouched rescue feeding is accepted");
        for(int i=0;i<3;i++) { p.setPos(ape.position().add(0,0,3-i*.5)); ape.observe(w,p); }
        t.assertTrue(!ape.isInvisible(),"A calmed demiguise tolerates another approach"); t.succeed();
    }
    @GameTest public void kneazleOnlyFlagsMarkedVillagers(GameTestHelper t) {
        var w=t.getLevel(); var cat=t.spawn(TrailBeasts.KNEAZLE,1,1,1); var npc=t.spawn(EntityTypes.VILLAGER,2,1,1);
        var owner=t.makeMockPlayer(GameType.SURVIVAL); owner.setPos(cat.position()); hold(owner,Items.COD); owner.setItemInHand(InteractionHand.OFF_HAND,new ItemStack(Items.BOWL)); cat.mobInteract(owner,HAND);
        cat.think(w); t.assertTrue(cat.owns(owner) && cat.trailPose()==0,"Food bowl builds trust; ordinary villagers cause no alarm");
        npc.addTag(Kneazle.DISGUISED); cat.think(w); t.assertTrue(cat.trailPose()==1 && !npc.entityTags().contains(Kneazle.INVESTIGATED),"Alarm alone cannot advance the investigation");
        cat.mobInteract(owner,HAND); t.assertTrue(npc.entityTags().contains(Kneazle.INVESTIGATED) && cat.trailPose()==0,"Only the nearby keeper completes the clue"); t.succeed();
    }
    @GameTest public void kneazlePracticeIsPrivateAndLeavesVillagerUntouched(GameTestHelper t) {
        var w=t.getLevel(); var cat=t.spawn(TrailBeasts.KNEAZLE,2,1,2); var v=t.spawn(EntityTypes.VILLAGER,3,1,2);
        var owner=t.makeMockServerPlayerInLevel(); var stranger=t.makeMockPlayer(GameType.SURVIVAL);
        try {
            owner.setGameMode(GameType.SURVIVAL); owner.setPos(cat.position()); stranger.setPos(cat.position());
            hold(owner,Items.COD); owner.setItemInHand(InteractionHand.OFF_HAND,new ItemStack(Items.BOWL)); cat.mobInteract(owner,HAND);
            var tags=java.util.Set.copyOf(v.entityTags()); var offers=v.getOffers();
            hold(owner,Items.PAPER); cat.mobInteract(owner,HAND); cat.think(w);
            t.assertTrue(cat.trailPose()==1 && owner.getMainHandItem().is(Items.PAPER),"Paper starts an investigation without a command tag");
            cat.mobInteract(stranger,HAND); t.assertTrue(cat.trailPose()==1,"Only the keeper can resolve the clue");
            owner.setItemInHand(HAND,ItemStack.EMPTY); cat.mobInteract(owner,HAND);
            t.assertTrue(cat.trailPose()==0 && dev.mcharry.arcana.nature.FieldLessons.has(owner,"kneazle"),"Confirmation awards the keeper without needing a guide");
            t.assertTrue(v.entityTags().equals(tags) && v.getOffers()==offers && !v.isTrading(),"No global flag, offer replacement or trade session");
        } finally { w.getServer().getPlayerList().remove(owner); }
        t.succeed();
    }
    @GameTest public void crupBarksWithoutAttackingAndRecalls(GameTestHelper t) {
        var w=t.getLevel(); var dog=t.spawn(TrailBeasts.CRUP,1,1,1); var owner=t.makeMockPlayer(GameType.SURVIVAL); owner.setPos(dog.position()); hold(owner,Items.BONE); dog.mobInteract(owner,HAND);
        var monster=t.spawnWithNoFreeWill(EntityTypes.ZOMBIE,2,1,1); float hp=monster.getHealth(); dog.think(w);
        t.assertTrue(dog.trailPose()==1 && dog.getTarget()==null && monster.getHealth()==hp,"Guard warns but never attacks");
        dog.mobInteract(t.makeMockPlayer(GameType.SURVIVAL),HAND); t.assertTrue(dog.trailPose()==1,"Strangers cannot recall the guard");
        dog.mobInteract(owner,HAND); dog.think(w); t.assertTrue(dog.trailPose()==0,"Recall silences the alarm even with the hostile still nearby"); t.succeed();
    }
    @GameTest public void unicornOnlyShedsWhenCalmAtWater(GameTestHelper t) {
        var w=t.getLevel(); t.setBlock(2,1,1,Blocks.WATER); var horse=t.spawn(TrailBeasts.UNICORN,1,1,1); horse.age(0); horse.think(w);
        var p=t.makeMockPlayer(GameType.SURVIVAL); hold(p,Items.BRUSH); p.setShiftKeyDown(true);
        t.assertTrue(horse.trailPose()==3 && horse.interactTrail(w,p,HAND),"Calm adult allows gentle grooming at the water");
        t.assertTrue(!horse.interactTrail(w,p,HAND),"A brush cannot farm repeat drops");
        var young=t.spawn(TrailBeasts.UNICORN,1,1,2); young.age(1200); young.think(w); t.assertTrue(young.foal() && !young.interactTrail(w,p,HAND),"Foal has its own age class and cannot be harvested"); t.succeed();
    }
    @GameTest public void stoneAndPossessionBlockSpecialActions(GameTestHelper t) {
        var w=t.getLevel(); var id=java.util.UUID.randomUUID();
        var profile=new com.mojang.authlib.GameProfile(id,"trail_"+id.toString().substring(0,7));
        var cookie=net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false);
        var p=new net.minecraft.server.level.ServerPlayer(w.getServer(),w,profile,cookie.clientInformation());
        var conn=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(conn); w.getServer().getPlayerList().placeNewPlayer(conn,p,cookie);
        try { p.setGameMode(GameType.SURVIVAL);
        var dog=t.spawn(TrailBeasts.CRUP,1,1,1); p.setPos(dog.position().add(1,0,0)); hold(p,Items.BONE);
        SpellEffects.apply(w,p,"petrificus_totalus",1,dog,dog.position());
        t.assertTrue(!dog.free(),"Stone closes the species AI gate"); dog.mobInteract(p,HAND); t.assertTrue(!dog.owns(p),"Stone also blocks adoption");
        SpellEffects.curePetrification(dog); t.assertTrue(dog.free(),"Curing stone restores species actions");
        SpellEffects.apply(w,p,"imperio",1,dog,dog.position());
        t.assertTrue(SpellEffects.compelled(dog) && !dog.free(),"An actively possessed beast cannot run its own AI"); dog.mobInteract(p,HAND); t.assertTrue(!dog.owns(p),"Possession cannot trigger the species interaction"); t.succeed();
        } finally { w.getServer().getPlayerList().remove(p); }
    }
    @GameTest public void eggsResolveToTheirRegisteredSpecies(GameTestHelper t) {
        t.assertTrue(SpawnEggItem.spawnsEntity(new ItemStack(TrailBeasts.DEMIGUISE_EGG),TrailBeasts.DEMIGUISE)
                && SpawnEggItem.spawnsEntity(new ItemStack(TrailBeasts.KNEAZLE_EGG),TrailBeasts.KNEAZLE)
                && SpawnEggItem.spawnsEntity(new ItemStack(TrailBeasts.CRUP_EGG),TrailBeasts.CRUP)
                && SpawnEggItem.spawnsEntity(new ItemStack(TrailBeasts.UNICORN_EGG),TrailBeasts.UNICORN),"All four eggs target the correct entity type"); t.succeed();
    }
}
