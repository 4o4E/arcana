package dev.mcharry.arcana.beast.lake;

import dev.mcharry.arcana.nature.FieldLessons;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.navigation.WaterBoundPathNavigation;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public final class LakeBeastGameTests {
    private static final InteractionHand HAND = InteractionHand.MAIN_HAND;
    private static void pool(GameTestHelper t) {
        for (int x=1;x<=5;x++) for(int z=1;z<=5;z++) for(int y=1;y<=3;y++) t.setBlock(x,y,z,Blocks.WATER);
    }
    private static void remove(GameTestHelper t, ServerPlayer p) { t.getLevel().getServer().getPlayerList().remove(p); }
    private static void identifyAndJoin(Kelpie k,ServerPlayer p) {
        p.setItemInHand(HAND,Items.SEAGRASS.getDefaultInstance()); k.mobInteract(p,HAND);
        p.setItemInHand(HAND,ItemStack.EMPTY); k.mobInteract(p,HAND);
    }
    @GameTest public void eggsAndWaterNavigation(GameTestHelper t) {
        pool(t);
        var r=t.spawn(LakeBeasts.RAMORA,2,2,2); var k=t.spawn(LakeBeasts.KELPIE,4,2,4);
        t.assertTrue(r.canBreatheUnderwater() && k.canBreatheUnderwater() && r.getNavigation() instanceof WaterBoundPathNavigation && k.getNavigation() instanceof WaterBoundPathNavigation,"Both beasts use aquatic navigation and breathe underwater");
        t.assertTrue(LakeBeasts.RAMORA_EGG instanceof SpawnEggItem && LakeBeasts.RAMORA_EGG.getDefaultInstance().get(DataComponents.ENTITY_DATA).type()==r.getType(),"Fish egg selects ramora");
        t.assertTrue(LakeBeasts.KELPIE_EGG instanceof SpawnEggItem && LakeBeasts.KELPIE_EGG.getDefaultInstance().get(DataComponents.ENTITY_DATA).type()==k.getType(),"Horse egg selects kelpie");
        t.succeed();
    }
    @GameTest public void onlySolePilotCanMoorAndRowingReleases(GameTestHelper t) {
        pool(t); var fish=t.spawn(LakeBeasts.RAMORA,2,3,3); var boat=t.spawn(EntityTypes.OAK_BOAT,3,4,3);
        var pilot=t.makeMockServerPlayerInLevel(); var guest=t.makeMockServerPlayerInLevel();
        try {
            pilot.setPos(boat.position()); guest.setPos(boat.position()); pilot.startRiding(boat,true,false); guest.startRiding(boat,true,false);
            fish.mobInteract(guest,HAND); fish.mobInteract(pilot,HAND);
            t.assertFalse(fish.engaged(),"Neither guest nor pilot can moor a shared boat");
            guest.stopRiding(); guest.setPos(fish.position()); fish.mobInteract(guest,HAND);
            t.assertFalse(fish.engaged(),"A bystander cannot moor someone else's boat");
            fish.mobInteract(pilot,HAND); t.assertTrue(fish.engaged(),"Sole idle pilot can opt in");
            boat.setDeltaMovement(.09,.013,-.03); fish.tick();
            t.assertTrue(boat.getDeltaMovement().distanceToSqr(new Vec3(.018,.013,-.006))<1e-12,"Mooring damps only horizontal drift");
            pilot.setLastClientInput(new Input(true,false,false,false,false,false,false));
            var before=boat.getDeltaMovement(); fish.tick(); t.assertFalse(fish.engaged(),"Rowing releases immediately");
            t.assertTrue(boat.getDeltaMovement().equals(before),"No braking after release");
            pilot.setLastClientInput(new Input(false,false,false,false,false,false,false));
            fish.mobInteract(pilot,HAND);
            t.assertTrue(fish.engaged() && FieldLessons.has(pilot,"ramora"),"The pilot may repeat the mooring lesson");
            fish.interruptForPossession(); fish.tick();
            t.assertTrue(!fish.engaged() && boat.getDeltaMovement().equals(before),"Possession clears mooring without braking the old boat");
        } finally {remove(t,guest);remove(t,pilot);} t.succeed();
    }
    @GameTest public void kelpieRequiresIndividualIdentificationAndNeverMovesSwimmer(GameTestHelper t) {
        pool(t); var k=t.spawn(LakeBeasts.KELPIE,3,2,3); var p=t.makeMockServerPlayerInLevel(); var other=t.makeMockServerPlayerInLevel();
        try {
            p.setPos(k.position().add(1,0,0)); other.setPos(k.position().add(-1,0,0));
            p.setItemInHand(HAND,Items.SEAGRASS.getDefaultInstance()); k.mobInteract(p,HAND);
            k.mobInteract(other,HAND); t.assertFalse(k.engaged(),"Inspection by another player is not consent");
            p.setItemInHand(HAND,ItemStack.EMPTY); k.mobInteract(p,HAND); t.assertTrue(k.engaged(),"Inspector can explicitly join");
            var pos=p.position(); var velocity=p.getDeltaMovement(); int air=p.getAirSupply(); long now=t.getLevel().getGameTime();
            other.setItemInHand(HAND,Items.LEAD.getDefaultInstance()); k.mobInteract(other,HAND);
            k.updateSwim(t.getLevel(),now+Kelpie.DURATION-1); t.assertTrue(k.engaged(),"Bystander cannot interrupt another swimmer");
            t.assertTrue(!p.isPassenger() && p.position().equals(pos) && p.getDeltaMovement().equals(velocity) && p.getAirSupply()==air,"No mount, teleport, velocity change or air drain");
            k.updateSwim(t.getLevel(),now+Kelpie.DURATION); t.assertFalse(k.engaged(),"Four-second deadline releases");
            identifyAndJoin(k,p); p.setItemInHand(HAND,Items.LEAD.getDefaultInstance()); k.mobInteract(p,HAND); t.assertFalse(k.engaged(),"Taking the reins ends the encounter");
            identifyAndJoin(k,p); k.interruptForPossession();
            t.assertTrue(!k.engaged() && !k.swimForm() && FieldLessons.has(p,"kelpie"),"Possession ends the swim and preserves the swimmer's credit");
            k.mobInteract(p,HAND); t.assertFalse(k.engaged(),"An old inspection cannot resume the swim");
            identifyAndJoin(k,p); p.setAirSupply(120); k.updateSwim(t.getLevel(),now); t.assertFalse(k.engaged(),"Low air ends the encounter");
            p.setAirSupply(300); identifyAndJoin(k,p); p.setPos(Vec3.atBottomCenterOf(t.absolutePos(new BlockPos(2,1,2)))); k.updateSwim(t.getLevel(),now); t.assertFalse(k.engaged(),"Returning to shallow water ends the encounter");
        } finally {remove(t,other);remove(t,p);} t.succeed();
    }
}
