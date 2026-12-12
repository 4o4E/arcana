package dev.mcharry.arcana.beast.bird;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.saveddata.WeatherData;
import net.minecraft.world.phys.Vec3;

public final class FieldBirdGameTests {
    private static Vec3 pos(GameTestHelper t, int x, int y, int z) {
        return Vec3.atBottomCenterOf(t.absolutePos(new BlockPos(x,y,z)));
    }
    private static void floor(GameTestHelper t) {
        for (int x=1; x<=6; x++) for (int z=1; z<=6; z++) t.setBlock(new BlockPos(x,1,z), Blocks.STONE);
    }
    private static void step(FieldBird bird, GameTestHelper t, int times) {
        for (int i=0; i<times; i++) bird.fieldStep(t.getLevel());
    }
    private static void leave(GameTestHelper t, ServerPlayer player) { t.getLevel().getServer().getPlayerList().remove(player); }

    @GameTest public void diricawlWarnsThenBlinksOnlyForApproachingRunner(GameTestHelper t) {
        floor(t);
        FieldBird bird = t.spawn(FieldBirds.Kind.DIRICAWL.type, 3,2,3);
        Vec3 start = bird.position(); ServerPlayer p = t.makeMockServerPlayerInLevel();
        try {
            Vec3 entry = pos(t,3,2,1); p.setPos(entry); p.setSprinting(true);
            step(bird,t,5); t.assertTrue(bird.position().equals(start) && bird.posture()==FieldBird.REST,"A stationary sprint flag does not frighten a diricawl");
            Vec3 forward = pos(t,3,2,2).subtract(entry).normalize().scale(.17);
            p.setShiftKeyDown(true); p.setPos(entry.add(forward)); step(bird,t,1);
            t.assertTrue(bird.posture()==FieldBird.REST,"Sneaking approach is safe");
            p.setShiftKeyDown(false); p.setSprinting(true);
            p.setPos(entry.add(forward.scale(2))); step(bird,t,1);
            t.assertTrue(bird.posture()==FieldBird.ALERT && bird.position().equals(start),"Visible warning precedes disappearance");
            for(int n=3;n<=5;n++){ p.setPos(entry.add(forward.scale(n))); step(bird,t,1); }
            t.assertTrue(bird.position().distanceToSqr(start)>=3.8 && t.getLevel().noCollision(bird,bird.getBoundingBox()),"Blink must end on a separate, collision-free perch");
            BlockPos plugged = new BlockPos(4,2,3); t.setBlock(plugged,Blocks.STONE);
            t.assertFalse(bird.safeLanding(t.getLevel(),t.absolutePos(plugged)),"A solid destination is never eligible");
        } finally { leave(t,p); }
        t.succeed();
    }
    @GameTest public void fwooperWoolAndDistanceBreakExposureBeforeSongCanDisorient(GameTestHelper t) {
        floor(t); FieldBird bird=t.spawn(FieldBirds.Kind.FWOOPER.type,3,2,3); ServerPlayer p=t.makeMockServerPlayerInLevel();
        try {
            Vec3 here=pos(t,3,2,2); p.setPos(here); step(bird,t,36);
            t.assertFalse(p.hasEffect(MobEffects.NAUSEA),"Short exposure is harmless");
            p.setPos(here.add(0,0,9)); step(bird,t,1); p.setPos(here); step(bird,t,35);
            t.assertFalse(p.hasEffect(MobEffects.NAUSEA),"Leaving range interrupts accumulated song");
            p.setItemInHand(InteractionHand.OFF_HAND,new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace("white_wool")))); step(bird,t,30);
            t.assertTrue(bird.posture()==FieldBird.REST && !p.hasEffect(MobEffects.NAUSEA),"Rest is visible and wool protects the listener");
            step(bird,t,78); step(bird,t,69);
            t.assertFalse(p.hasEffect(MobEffects.NAUSEA),"A full exposure interval behind wool must remain harmless");
            p.setItemInHand(InteractionHand.OFF_HAND,ItemStack.EMPTY); step(bird,t,111); step(bird,t,68);
            t.assertTrue(bird.posture()==FieldBird.SONG && p.hasEffect(MobEffects.NAUSEA),"Only an uninterrupted long song causes brief disorientation");
        } finally { leave(t,p); }
        t.succeed();
    }
    @GameTest public void fwooperEarmuffsProtectAndLockedBirdCannotTeach(GameTestHelper t) {
        floor(t); var bird=t.spawn(FieldBirds.Kind.FWOOPER.type,3,2,3); var p=t.makeMockServerPlayerInLevel();
        try {
            p.setPos(pos(t,3,2,2)); p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,
                    new ItemStack(dev.mcharry.arcana.herb.active.ActiveHerbs.EARMUFFS));
            step(bird,t,72); t.assertFalse(p.hasEffect(MobEffects.NAUSEA),"Equipped earmuffs interrupt the whole song");
            bird.setNoAi(true); step(bird,t,1); bird.mobInteract(p,InteractionHand.MAIN_HAND);
            t.assertTrue(bird.posture()==FieldBird.REST && !dev.mcharry.arcana.nature.FieldLessons.has(p,"fwooper"),"Locked birds neither sing nor grant lessons");
            bird.setNoAi(false); step(bird,t,1); bird.mobInteract(p,InteractionHand.MAIN_HAND);
            t.assertTrue(dev.mcharry.arcana.nature.FieldLessons.has(p,"fwooper"),"Safely observing an active song completes the lesson");
        } finally { leave(t,p); }
        t.succeed();
    }
    @GameTest public void snidgetSurveyBelongsToObserverAcrossBirds(GameTestHelper t) {
        floor(t); var p=t.makeMockServerPlayerInLevel(); var other=t.makeMockServerPlayerInLevel();
        try {
            var first=t.spawn(FieldBirds.Kind.SNIDGET.type,3,2,3); var second=t.spawn(FieldBirds.Kind.SNIDGET.type,3,2,3);
            var hand=InteractionHand.MAIN_HAND; var center=pos(t,3,2,3);
            p.setItemInHand(hand,new ItemStack(net.minecraft.world.item.Items.SPYGLASS)); other.setItemInHand(hand,p.getMainHandItem().copy());
            other.setPos(center.add(-2,0,0)); other.setOldPosAndRot();
            p.setPos(center.add(2,0,0)); p.setOldPosAndRot(); step(first,t,45);
            first.mobInteract(p,hand); first.mobInteract(p,hand); first.mobInteract(other,hand);
            p.setPos(center.add(0,0,2)); p.setOldPosAndRot(); step(second,t,45); second.mobInteract(p,hand);
            t.assertFalse(dev.mcharry.arcana.nature.FieldLessons.has(p,"golden_snidget"),"A duplicate and a different player's bearing do not count");
            p.setPos(center.add(-2,0,0)); p.setOldPosAndRot(); step(second,t,45); second.mobInteract(p,hand);
            t.assertTrue(dev.mcharry.arcana.nature.FieldLessons.has(p,"golden_snidget") && !dev.mcharry.arcana.nature.FieldLessons.has(other,"golden_snidget"),"Only the observer carries the three bearings across birds");
        } finally { leave(t,p); leave(t,other); }
        t.succeed();
    }
    @GameTest public void augureyForecastUsesCountdownAndNeverChangesServerWeather(GameTestHelper t) {
        FieldBird bird=t.spawn(FieldBirds.Kind.AUGUREY.type,3,2,3); step(bird,t,1);
        // Use an isolated vanilla weather object; parallel tests must never share a weather override.
        WeatherData w=new WeatherData(); w.setRainTime(700); bird.augurey(t.getLevel(),w,true,true);
        t.assertTrue(bird.posture()==FieldBird.REST,"Distant rain does not trigger the call");
        w.setRainTime(250); bird.augurey(t.getLevel(),w,true,false);
        t.assertTrue(bird.posture()==FieldBird.REST,"Frozen weather cannot promise rain");
        w.setClearWeatherTime(200); bird.augurey(t.getLevel(),w,true,true);
        t.assertTrue(bird.posture()==FieldBird.REST,"An enforced clear interval suppresses a stale countdown");
        w.setClearWeatherTime(0); bird.augurey(t.getLevel(),w,true,true);
        t.assertTrue(bird.posture()==FieldBird.FORECAST && !w.isRaining() && w.getRainTime()==250,"Forecast reads rather than starts the approaching rain");
        w.setRaining(true); bird.augurey(t.getLevel(),w,true,true); t.assertTrue(bird.posture()==FieldBird.SHELTER,"Actual rain folds the bird's wings");
        bird.augurey(t.getLevel(),w,false,true); t.assertTrue(bird.posture()==FieldBird.REST,"Dry habitats do not falsely announce rain"); t.succeed();
    }
    @GameTest public void snidgetDartsSidewaysAndReturnsToFlowersWhenNotChased(GameTestHelper t) {
        floor(t); t.setBlock(new BlockPos(4,2,3),Blocks.DANDELION);
        FieldBird bird=t.spawn(FieldBirds.Kind.SNIDGET.type,3,2,3); ServerPlayer p=t.makeMockServerPlayerInLevel();
        try {
            Vec3 entry=pos(t,3,2,1); p.setPos(entry); p.setSprinting(true); step(bird,t,1);
            Vec3 forward=pos(t,3,2,2).subtract(entry).normalize(); p.setPos(entry.add(forward.scale(.22))); step(bird,t,1);
            Vec3 dart=bird.getDeltaMovement(); t.assertTrue(bird.posture()==FieldBird.DART && dart.horizontalDistance()>.35 && Math.abs(dart.horizontal().normalize().dot(forward))<.87,"Chasing produces a swift lateral turn, not straight upward teleportation");
            p.setSprinting(false); p.setOldPosAndRot();
            Vec3 flower=pos(t,4,2,3).add(0,.5,0); bird.setPos(flower.add(0,0,1.2)); step(bird,t,64);
            t.assertTrue(bird.posture()==FieldBird.HOVER && bird.getDeltaMovement().dot(flower.subtract(bird.position()))>0,"After a quiet interval the bird actually steers back toward the flower");
            t.assertFalse(bird.canBeLeashed(),"Protected snidgets are observed rather than leashed");
        } finally { leave(t,p); }
        t.succeed();
    }
}
