package dev.mcharry.arcana.beast.coast;

import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.FieldLessons;
import dev.mcharry.arcana.beast.classroom.ClassroomBeasts;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.*;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public final class CoastBeastGameTests {
    private static final InteractionHand HAND=InteractionHand.MAIN_HAND;
    private static ServerPlayer keeper(GameTestHelper t,CoastBeast e) {
        // The vanilla mock overrides gameMode() to always return CREATIVE, even after setGameMode.
        var level=t.getLevel();var id=java.util.UUID.randomUUID();
        var profile=new com.mojang.authlib.GameProfile(id,"coast_"+id.toString().substring(0,8));
        var cookie=net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false);
        var p=new ServerPlayer(level.getServer(),level,profile,cookie.clientInformation());
        var connection=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);level.getServer().getPlayerList().placeNewPlayer(connection,p,cookie);
        p.setGameMode(GameType.SURVIVAL);p.setPos(e.position().add(1,0,0)); return p;
    }
    private static void logout(GameTestHelper t,ServerPlayer p) {t.getLevel().getServer().getPlayerList().remove(p);}
    private static void hand(ServerPlayer p,Item item) {p.setItemInHand(HAND,item.getDefaultInstance());}
    private static void steps(GameTestHelper t,CoastBeast e,int n) {for(int i=0;i<n;i++) e.customServerAiStep(t.getLevel());}
    @GameTest public void eggsIdentifyFourDifferentRegisteredTypes(GameTestHelper t) {
        var eggs=java.util.List.of(CoastBeasts.MURTLAP_EGG,CoastBeasts.CLABBERT_EGG,CoastBeasts.BILLYWIG_EGG,CoastBeasts.GLUMBUMBLE_EGG);
        var types=java.util.List.of(CoastBeasts.MURTLAP,CoastBeasts.CLABBERT,CoastBeasts.BILLYWIG,CoastBeasts.GLUMBUMBLE);
        for(int i=0;i<4;i++) t.assertTrue(eggs.get(i) instanceof SpawnEggItem && eggs.get(i).getDefaultInstance().get(DataComponents.ENTITY_DATA).type()==types.get(i),"Each egg carries its own registered type");
        t.succeed();
    }
    @GameTest public void murtlapWaitsForPrivacyAndGivesOneCareRation(GameTestHelper t) {
        var rat=t.spawn(CoastBeasts.MURTLAP,2,1,2);var p=keeper(t,rat);
        try {
            hand(p,Items.COD);rat.mobInteract(p,HAND);t.assertTrue(p.getItemInHand(HAND).isEmpty(),"A cod bait is paid for");
            steps(t,rat,11);rat.mobInteract(p,HAND);t.assertTrue(p.getItemInHand(HAND).isEmpty(),"No reward while a keeper crowds the bait");
            p.setPos(rat.position().add(4,0,0));steps(t,rat,10);p.setPos(rat.position().add(1,0,0));rat.mobInteract(p,HAND);
            t.assertTrue(p.getItemInHand(HAND).is(CoastBeasts.CARE_DRESSING),"After the keeper steps away, feeding unlocks a dressing");
            p.setItemInHand(HAND,ItemStack.EMPTY);rat.mobInteract(p,HAND);t.assertTrue(p.getItemInHand(HAND).isEmpty(),"Care cannot be repeatedly harvested");
        } finally {logout(t,p);} t.succeed();
    }
    @GameTest public void clabbertWarnsOnlyForVisibleEnemiesThenFades(GameTestHelper t) {
        var frog=t.spawn(CoastBeasts.CLABBERT,2,1,2);var threat=t.spawn(EntityTypes.ZOMBIE,5,1,2); threat.setNoAi(true);
        for(int y=1;y<=4;y++)for(int z=1;z<=3;z++)t.setBlock(new BlockPos(4,y,z),Blocks.STONE);
        steps(t,frog,1);t.assertTrue(frog.signal()==0,"No warning through a solid wall");
        for(int y=1;y<=4;y++)t.setBlock(new BlockPos(4,y,2),Blocks.AIR);
        steps(t,frog,10);t.assertTrue(frog.signal()>0,"A visible hostile triggers a forehead flash");
        var p=keeper(t,frog);try {t.assertTrue(frog.mobInteract(p,HAND).consumesAction(),"Empty hand reads the coarse warning");} finally {logout(t,p);}
        threat.discard();steps(t,frog,41);t.assertTrue(frog.signal()==0,"Lamp fades after the hostile leaves");t.succeed();
    }
    @GameTest public void billywigCanBeReleasedAndOnlyStingsOnContactHit(GameTestHelper t) {
        var bug=t.spawn(CoastBeasts.BILLYWIG,3,2,3);var p=keeper(t,bug);
        try {
            steps(t,bug,1);t.assertTrue(bug.getDeltaMovement().lengthSqr()>0 && !p.hasEffect(MobEffects.LEVITATION),"Curious orbit alone is harmless");
            hand(p,Items.GLASS_BOTTLE);bug.mobInteract(p,HAND);steps(t,bug,1);t.assertTrue(bug.signal()==1 && bug.getDeltaMovement().lengthSqr()==0,"Observation pauses flight");t.assertFalse(bug.canPossessNow() || FieldLessons.has(p,"billywig"),"Observation is protected and not yet complete");
            p.setItemInHand(HAND,ItemStack.EMPTY);bug.mobInteract(p,HAND);t.assertTrue(bug.signal()==0,"Release keeps the same living insect");t.assertTrue(bug.canPossessNow() && FieldLessons.has(p,"billywig"),"Release ends observation and awards credit");
            bug.hurtServer(t.getLevel(),p.damageSources().playerAttack(p),1);t.assertTrue(p.hasEffect(MobEffects.LEVITATION)&&p.hasEffect(MobEffects.SLOW_FALLING),"A direct hit earns a short sting and safe descent");
        } finally {logout(t,p);}t.succeed();
    }
    @GameTest public void glumbumbleOnlyBottlesCompletedTripsAboveReserve(GameTestHelper t) {
        BlockPos nest=new BlockPos(3,1,3), flower=nest.east();t.setBlock(nest,Blocks.BEEHIVE);t.setBlock(flower.below(),Blocks.DIRT);
        var bee=t.spawn(CoastBeasts.GLUMBUMBLE,3,2,3);var p=keeper(t,bee);
        try {
            hand(p,Items.GLASS_BOTTLE); steps(t,bee,120);bee.mobInteract(p,HAND);t.assertTrue(p.getItemInHand(HAND).is(Items.GLASS_BOTTLE),"No flowers, no harvest");
            t.setBlock(flower,Blocks.DANDELION);
            for(int trip=0;trip<3;trip++) {
                bee.setPos(Vec3.atCenterOf(t.absolutePos(flower)).add(0,.82,0));steps(t,bee,21);
                bee.setPos(Vec3.atCenterOf(t.absolutePos(nest)).add(0,.82,0));steps(t,bee,81);
            }
            bee.mobInteract(p,HAND);t.assertTrue(p.getItemInHand(HAND).is(CoastBeasts.SYRUP),"Three deposits allow one harvest");
            hand(p,Items.GLASS_BOTTLE);bee.mobInteract(p,HAND);t.assertTrue(p.getItemInHand(HAND).is(Items.GLASS_BOTTLE),"Two units remain protected");
            t.assertTrue(t.getLevel().getBlockState(t.absolutePos(nest)).is(Blocks.BEEHIVE) && t.getLevel().getBlockState(t.absolutePos(flower)).is(Blocks.DANDELION),"The bee never replaces the hive or flower");
        } finally {logout(t,p);}t.succeed();
    }
    @GameTest public void medicinePrecedesClassroomInteractionsAndSyrupReturnsTheBottle(GameTestHelper t) {
        var bug=t.spawn(CoastBeasts.BILLYWIG,3,2,3);var p=keeper(t,bug);
        try {
            var imp=t.spawn(ClassroomBeasts.IMP,2,2,3);imp.setNoAi(false);imp.setHealth(1);
            var leaf=BuiltInRegistries.ITEM.getValue(Arcana.id("dittany_leaf"));
            p.setItemInHand(HAND,new ItemStack(leaf,2));
            var use=UseEntityCallback.EVENT.invoker();
            use.interact(p,t.getLevel(),HAND,imp,null);
            t.assertTrue(imp.getHealth()==5 && p.getMainHandItem().getCount()==1 && imp.phase()==0,"A leaf works before the lesson can claim the click");
            imp.setHealth(imp.getMaxHealth());p.setHealth(10);
            use.interact(p,t.getLevel(),HAND,imp,null);
            var zombie=t.spawn(EntityTypes.ZOMBIE,4,2,3);zombie.setHealth(4);
            use.interact(p,t.getLevel(),HAND,zombie,null);
            t.assertTrue(zombie.getHealth()==4 && p.getHealth()==10 && p.getMainHandItem().getCount()==1,"A full patient or hostile cannot spend a leaf");
            hand(p,CoastBeasts.CARE_DRESSING);imp.setHealth(1);use.interact(p,t.getLevel(),HAND,imp,null);
            t.assertTrue(imp.getHealth()==9 && p.getMainHandItem().isEmpty(),"One dressing restores four hearts");
            hand(p,CoastBeasts.SYRUP);CoastBeasts.SYRUP.use(t.getLevel(),p,HAND);
            t.assertTrue(p.getMainHandItem().is(CoastBeasts.SYRUP),"No effect, no dose");
            p.addEffect(new MobEffectInstance(MobEffects.NAUSEA,80));p.addEffect(new MobEffectInstance(MobEffects.POISON,80));
            CoastBeasts.SYRUP.use(t.getLevel(),p,HAND);
            t.assertTrue(!p.hasEffect(MobEffects.NAUSEA) && !p.hasEffect(MobEffects.POISON) && p.getMainHandItem().is(Items.GLASS_BOTTLE),"Syrup clears symptoms and returns the bottle");
        } finally {logout(t,p);}t.succeed();
    }
    @GameTest public void imperioSuppressesAutonomyAndHandling(GameTestHelper t) {
        var bug=t.spawn(CoastBeasts.BILLYWIG,3,2,3);var caster=keeper(t,bug);var handler=keeper(t,bug);
        try {
            SpellEffects.apply(t.getLevel(),caster,"imperio",1,bug,bug.position());t.assertTrue(SpellEffects.compelled(bug),"Real Imperio session is active");
            hand(handler,BuiltInRegistries.ITEM.getValue(Arcana.id("dittany_leaf")));bug.setHealth(4);
            UseEntityCallback.EVENT.invoker().interact(handler,t.getLevel(),HAND,bug,null);
            t.assertTrue(bug.getHealth()==4 && handler.getMainHandItem().getCount()==1,"Possessed animals cannot be treated");
            hand(handler,Items.GLASS_BOTTLE);bug.mobInteract(handler,HAND);bug.setDeltaMovement(Vec3.ZERO);steps(t,bug,1);
            t.assertTrue(bug.signal()==0 && bug.getDeltaMovement().lengthSqr()==0,"Possession blocks both handling and orbit");
            bug.hurtServer(t.getLevel(),handler.damageSources().playerAttack(handler),1);t.assertFalse(handler.hasEffect(MobEffects.LEVITATION),"The possessed insect cannot counter-sting");
        } finally {logout(t,handler);logout(t,caster);}t.succeed();
    }
}
