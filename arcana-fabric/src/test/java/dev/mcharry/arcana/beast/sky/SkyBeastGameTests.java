package dev.mcharry.arcana.beast.sky;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

public final class SkyBeastGameTests {
    @GameTest public void bowMustBeContinuousAndReturnedBeforeSaddling(GameTestHelper t) {
        Hippogriff b = arena(t); var p = survivalPlayer(t);
        try {
            prepare(p,b); p.setYRot(180); ticks(b, Hippogriff.SALUTE + Hippogriff.REPLY + 4);
            t.assertFalse(b.trusts(p), "Crouching with one's back turned is not a greeting");
            prepare(p,b); ticks(b,Hippogriff.SALUTE + 5);
            t.assertTrue(b.bowAmount(1) > 0 && !b.trusts(p), "The visible answering bow precedes trust");
            p.setShiftKeyDown(false); ticks(b,1); prepare(p,b); ticks(b,Hippogriff.REPLY);
            t.assertFalse(b.trusts(p), "An interrupted greeting cannot be completed with just its remaining ticks");
            p.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SADDLE)); interact(b,p);
            t.assertTrue(!b.saddled() && !b.trusts(p) && p.getMainHandItem().is(Items.SADDLE), "Reaching early must neither spend nor equip the saddle");
            prepare(p,b); ticks(b,30 + Hippogriff.SALUTE + Hippogriff.REPLY + 1);
            t.assertTrue(b.trusts(p), "After the warning expires, a complete greeting is accepted");
            saddle(b,p); t.assertTrue(b.saddled() && p.getMainHandItem().isEmpty(), "Fitting a saddle spends one survival saddle");
            var out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, t.getLevel().registryAccess());
            b.addAdditionalSaveData(out); Hippogriff copy = new Hippogriff(SkyBeasts.HIPPOGRIFF, t.getLevel());
            copy.readAdditionalSaveData(TagValueInput.create(ProblemReporter.DISCARDING,t.getLevel().registryAccess(),out.buildResult()));
            t.assertTrue(copy.trusts(p) && copy.saddled(), "Personal trust and the actual saddle survive saving and loading");
            t.assertFalse(copy.trusts(t.makeMockPlayer(GameType.SURVIVAL)), "A stranger cannot inherit another player's trust");
        } finally { t.getLevel().getServer().getPlayerList().remove(p); }
        t.succeed();
    }

    @GameTest public void mountWalkTakeoffHeadroomAndUnattendedLanding(GameTestHelper t) {
        Hippogriff b=arena(t); var p=survivalPlayer(t);
        try {
            prepare(p,b); ticks(b,Hippogriff.SALUTE + Hippogriff.REPLY + 1); saddle(b,p);
            interact(b,p); t.assertTrue(b.hasPassenger(p), "Trusted rider can board a saddled hippogriff");
            b.setYRot(0); p.setYRot(0); p.setXRot(0);
            Vec3 start=b.position(); p.setLastClientInput(new Input(true,false,false,false,false,false,false));
            b.travel(Vec3.ZERO); t.assertTrue(!b.flying() && b.getZ() > start.z + .10, "Forward alone moves on the ground");
            p.setLastClientInput(new Input(false,false,false,false,true,false,false));
            b.travel(Vec3.ZERO); b.travel(Vec3.ZERO); t.assertTrue(b.flying() && b.getY()>start.y+.15, "Jump extends wings and climbs");
            for(int x=2;x<=4;x++) for(int z=2;z<=5;z++) t.setBlock(x,6,z,Blocks.STONE);
            for(int i=0;i<24;i++) b.travel(Vec3.ZERO);
            b.positionRider(p);
            t.assertTrue(p.getBoundingBox().maxY <= t.absolutePos(new net.minecraft.core.BlockPos(3,6,3)).getY()+.001,
                    "Headroom protects the rider, not just the animal");
            p.stopRiding(); for(int i=0;i<40 && b.flying();i++) b.travel(Vec3.ZERO);
            t.assertFalse(b.flying(), "Unattended wings settle the animal onto the arena floor");
        } finally { t.getLevel().getServer().getPlayerList().remove(p); }
        t.succeed();
    }

    @GameTest public void imperioAndTheSaddleCannotControlOneBodyTogether(GameTestHelper t) {
        var b=arena(t); var rider=survivalPlayer(t); var caster=survivalPlayer(t);
        try {
            prepare(rider,b); ticks(b,Hippogriff.SALUTE + Hippogriff.REPLY + 1); saddle(b,rider); interact(b,rider);
            t.assertTrue(b.hasPassenger(rider), "A trusted control rider is actually aboard");
            caster.setPos(b.position().add(1.5,0,0));
            dev.mcharry.arcana.effect.SpellEffects.apply(t.getLevel(),caster,"imperio",1,b,b.position());
            t.assertFalse(dev.mcharry.arcana.effect.SpellEffects.compelled(b), "An occupied animal cannot be possessed");
            rider.stopRiding();
            dev.mcharry.arcana.effect.SpellEffects.apply(t.getLevel(),caster,"imperio",1,b,b.position());
            t.assertTrue(dev.mcharry.arcana.effect.SpellEffects.compelled(b), "The same unmounted hippogriff is an ordinary valid possession target");
            interact(b,rider);
            t.assertFalse(rider.isPassenger(), "A trusted rider cannot reclaim a currently possessed hippogriff");
        } finally {
            t.getLevel().getServer().getPlayerList().remove(caster); t.getLevel().getServer().getPlayerList().remove(rider);
        }
        t.succeed();
    }

    private static Hippogriff arena(GameTestHelper t) {
        for(int x=1;x<7;x++) for(int z=1;z<7;z++) t.setBlock(x,1,z,Blocks.STONE);
        Hippogriff beast = t.spawn(SkyBeasts.HIPPOGRIFF,3.5f,2,3.5f);
        // Suppress random wandering during the negative (no greeting) fixture without disabling AI.
        beast.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED).setBaseValue(0);
        return beast;
    }
    private static ServerPlayer survivalPlayer(GameTestHelper t) {
        var world = t.getLevel(); var id = java.util.UUID.randomUUID();
        var profile = new com.mojang.authlib.GameProfile(id, "sky_" + id.toString().substring(0,8));
        var cookie = net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false);
        var player = new ServerPlayer(world.getServer(),world,profile,cookie.clientInformation());
        var connection = new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        world.getServer().getPlayerList().placeNewPlayer(connection,player,cookie); player.setGameMode(GameType.SURVIVAL);
        return player;
    }
    private static void prepare(ServerPlayer p,Hippogriff b) {
        p.setGameMode(GameType.SURVIVAL); p.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        p.snapTo(b.position().add(0,0,-2),0,0); p.setShiftKeyDown(true);
    }
    private static void interact(Hippogriff b,ServerPlayer p) { b.interact(p,InteractionHand.MAIN_HAND,Vec3.ZERO); }
    private static void saddle(Hippogriff b,ServerPlayer p) {
        p.setShiftKeyDown(false); p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.SADDLE)); interact(b,p);
    }
    private static void ticks(Hippogriff b,int n) { for(int i=0;i<n;i++) b.tick(); }
}
