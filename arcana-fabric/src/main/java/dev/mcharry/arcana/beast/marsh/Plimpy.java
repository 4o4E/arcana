package dev.mcharry.arcana.beast.marsh;

import dev.mcharry.arcana.effect.SoulAppearance;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.goal.RandomSwimmingGoal;
import net.minecraft.world.entity.animal.fish.AbstractFish;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** Two-legged fish. An ankle tap never deals damage; follow its bubbles to the clay. */
public final class Plimpy extends AbstractFish {
    private int shyUntil;
    private BlockPos clue;
    public Plimpy(EntityType<? extends Plimpy> t, Level l) {super(t,l);}
    @Override protected InteractionResult mobInteract(Player p, InteractionHand hand) {
        if (p.getItemInHand(hand).is(Items.WATER_BUCKET) && (SoulAppearance.phase(this)!=0 || SpellEffects.restrained(this)))
            return InteractionResult.FAIL;
        return super.mobInteract(p, hand);
    }
    @Override public ItemStack getBucketItemStack() {return new ItemStack(MarshBeasts.PLIMPY_BUCKET);}
    @Override protected SoundEvent getFlopSound() {return SoundEvents.COD_FLOP;}
    @Override protected void registerGoals() {goalSelector.addGoal(4, new RandomSwimmingGoal(this, .85, 60));}
    private void swim(Vec3 v, double speed) {getNavigation().moveTo(v.x,v.y,v.z,speed);}
    private void flee(ServerLevel l, Vec3 from) {
        Vec3 away = position().subtract(from).multiply(1,0,1).normalize();
        for (int d = 4; d > 0; d--) {
            var p = BlockPos.containing(position().add(away.scale(d)));
            if (l.getFluidState(p.above()).is(FluidTags.WATER)) p = p.above();
            if (l.getFluidState(p).is(FluidTags.WATER)) {swim(Vec3.atCenterOf(p),1.5);break;}
        }
    }
    boolean tap(ServerLevel l, ServerPlayer p) {
        if (!isInWater() || !p.isInWater() || p.isSpectator() || distanceToSqr(p)>2.2 || tickCount < shyUntil || p.getKnownMovement().horizontalDistanceSqr()>.009) return false;
        shyUntil = tickCount + 120; clue = null; double best = Double.MAX_VALUE;
        for (var b : BlockPos.betweenClosed(blockPosition().offset(-5,-3,-5),blockPosition().offset(5,1,5))) {
            if (l.getBlockState(b).is(Blocks.CLAY) && l.getFluidState(b.above()).is(FluidTags.WATER)) {
                double d = b.distSqr(blockPosition()); if (d<best) {clue=b.above().immutable();best=d;}
            }
        }
        playSound(SoundEvents.BUBBLE_COLUMN_BUBBLE_POP,.7f,1.65f);
        l.sendParticles(ParticleTypes.BUBBLE,p.getX(),p.getY()+.18,p.getZ(),7,.12,.07,.12,.025);
        if (clue == null) flee(l,p.position()); else swim(Vec3.atCenterOf(clue),1.2);
        FieldLessons.complete(p,"plimpy");
        return true;
    }
    @Override protected void customServerAiStep(ServerLevel l) {
        super.customServerAiStep(l);
        if (!isInWater() || tickCount % 8 != 0) return;
        var dangers = l.getEntitiesOfClass(Mob.class,getBoundingBox().inflate(5), e -> e.isAlive() && (e instanceof Grindylow || e instanceof Enemy));
        if (!dangers.isEmpty()) {flee(l,dangers.get(0).position()); shyUntil=tickCount+60; clue=null;return;}
        if (tickCount < shyUntil) {
            if (clue!=null) {swim(Vec3.atCenterOf(clue),1.2); l.sendParticles(ParticleTypes.BUBBLE,clue.getX()+.5,clue.getY()+.4,clue.getZ()+.5,3,.1,.1,.1,.015);}
            return;
        }
        clue=null;
        for (var p : l.players()) if (!p.isSpectator() && p.isInWater() && distanceToSqr(p)<25 && p.getKnownMovement().horizontalDistanceSqr()<.009 && hasLineOfSight(p)) {
            if (!tap(l,p)) swim(p.position().add(0,.18,0),.95); break;
        }
    }
}
