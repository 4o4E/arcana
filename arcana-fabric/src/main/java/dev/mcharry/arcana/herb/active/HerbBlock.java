package dev.mcharry.arcana.herb.active;

import static dev.mcharry.arcana.herb.active.ActiveHerbs.*;
import net.minecraft.core.*;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.*;
import net.minecraft.sounds.*;
import net.minecraft.util.RandomSource;
import net.minecraft.world.*;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.*;
import net.minecraft.world.phys.shapes.*;

public final class HerbBlock extends Block {
    public static final IntegerProperty PHASE=IntegerProperty.create("phase",0,3);
    public final Species species;
    private static final VoxelShape POT=box(2,0,2,14,12,14), MAT=box(0,0,0,16,4,16);
    HerbBlock(Properties p, Species species) { super(p); this.species=species; registerDefaultState(defaultBlockState().setValue(PHASE,0)); }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) { b.add(PHASE); }
    @Override protected VoxelShape getShape(BlockState s,BlockGetter world,BlockPos pos,CollisionContext c) { return species==Species.SNARE?MAT:POT; }
    @Override protected void onPlace(BlockState s,Level l,BlockPos p,BlockState old,boolean moved) {
        if(!old.is(this) && l instanceof ServerLevel sl && (species==Species.MANDRAKE || species==Species.CABBAGE)) sl.scheduleTick(p,this,180);
    }
    void phase(ServerLevel l,BlockPos p,BlockState s,int phase,int delay) {
        l.setBlockAndUpdate(p,s.setValue(PHASE,phase)); if(delay>0) l.scheduleTick(p,this,delay);
    }
    @Override protected void tick(BlockState s,ServerLevel l,BlockPos p,RandomSource r) {
        int n=s.getValue(PHASE);
        if(species==Species.MANDRAKE || species==Species.CABBAGE) {
            if(n==3) { phase(l,p,s,0,180); return; }
            if(n<2) { boolean light=l.getMaxLocalRawBrightness(p)>=7; phase(l,p,s,light?n+1:n,light&&n==1?0:200); }
        } else if(n!=0) phase(l,p,s,0,0);
    }
    @Override protected InteractionResult useItemOn(ItemStack stack,BlockState s,Level l,BlockPos pos,Player p,InteractionHand hand,BlockHitResult hit) {
        boolean light=stack.is(Items.TORCH)||stack.is(Items.LANTERN)||stack.is(Items.GLOWSTONE);
        if(species==Species.SNARE && light) {
            if(!permitted(p,pos)) return InteractionResult.FAIL;
            if(l instanceof ServerLevel sl) { phase(sl,pos,s,3,90); puff(sl,ParticleTypes.GLOW,Vec3.atCenterOf(pos),12,.35); tell(p,"snare_light"); }
            return InteractionResult.SUCCESS;
        }
        return super.useItemOn(stack,s,l,pos,p,hand,hit);
    }
    @Override protected InteractionResult useWithoutItem(BlockState s,Level l,BlockPos pos,Player player,BlockHitResult hit) {
        if(!permitted(player,pos)) return InteractionResult.FAIL;
        if(!(l instanceof ServerLevel sl) || !(player instanceof ServerPlayer p)) return InteractionResult.SUCCESS;
        int n=s.getValue(PHASE); Vec3 center=Vec3.atCenterOf(pos);
        switch(species) {
            case MANDRAKE -> {
                if(p.isShiftKeyDown()) { HerbActivity.enroll(sl,p,pos,Species.MANDRAKE); tell(p,"mandrake_join"); break; }
                if(n==3) { tell(p,"recovering"); break; }
                phase(sl,pos,s,3,100); // spend the harvest before publishing any reward or scream
                if(n==2) give(p,ROOT);
                sl.playSound(null,pos,SoundEvents.ALLAY_HURT,SoundSource.BLOCKS,.28f,1.6f);
                for(int i=0;i<20;i++) puff(sl,ParticleTypes.END_ROD,center.add(Math.cos(i*Math.PI/10)*1.5,.2,Math.sin(i*Math.PI/10)*1.5),1,.015);
                for(ServerPlayer listener : sl.getEntitiesOfClass(ServerPlayer.class,AABB.ofSize(center,10,8,10), q->q.isAlive() && !q.isSpectator() && q.distanceToSqr(center)<=25)) {
                    if(listener!=p && !HerbActivity.enrolled(sl,listener,pos,Species.MANDRAKE)) continue;
                    hear(listener,n==2);
                }
            }
            case SNARE -> { HerbActivity.enroll(sl,p,pos,Species.SNARE); tell(p,"snare_join"); }
            case TENTACULA -> { if(n!=0) { tell(p,"recovering"); break; } if(HerbActivity.arm(sl,p,pos)) { phase(sl,pos,s,1,240); tell(p,"armed"); } }
            case CABBAGE -> { if(n==2) { phase(sl,pos,s,3,120); give(p,CABBAGE); tell(p,"picked"); } else tell(p,"growing"); }
            case WILLOW -> {
                if(n==0) { if(HerbActivity.willow(sl,p,pos)) { phase(sl,pos,s,1,80); tell(p,"willow_start"); } }
                else if(n==1 && hit.getDirection()!=Direction.UP && hit.getLocation().y-pos.getY()<.43) { phase(sl,pos,s,3,80); puff(sl,ParticleTypes.HAPPY_VILLAGER,center,8,.35); tell(p,"willow_rest"); }
                else tell(p,"willow_hint");
            }
            case MIMBULUS -> { if(n==0) spray(sl,pos,s,p.getEyePosition()); else tell(p,"recovering"); }
            case STUMP -> {
                if(n==0) { phase(sl,pos,s,1,140); HerbActivity.hold(sl,p,pos); puff(sl,ParticleTypes.COMPOSTER,center,12,.35); tell(p,"stump_hold"); }
                else if(n==2 || n==1 && HerbActivity.heldByPartner(sl,p,pos)) { phase(sl,pos,s,3,600); give(p,POD); tell(p,"stump_pick"); }
                else tell(p,n==3?"recovering":"stump_partner");
            }
        }
        return InteractionResult.SUCCESS;
    }
    static void hear(ServerPlayer p,boolean mature) {
        boolean protectedEars=p.getItemBySlot(EquipmentSlot.HEAD).is(EARMUFFS);
        if(!protectedEars) p.addEffect(new MobEffectInstance(STUN,mature?65:28,mature?1:0,false,true,true));
        tell(p,protectedEars?"muffled":mature?"stunned":"staggered");
    }
    @Override protected void entityInside(BlockState s,Level l,BlockPos pos,Entity e,InsideBlockEffectApplier effects,boolean entering) {
        if(species==Species.SNARE && l instanceof ServerLevel sl && e instanceof ServerPlayer p && !p.isSpectator() && p.isAlive() && s.getValue(PHASE)!=3 && sl.getMaxLocalRawBrightness(pos)<11 && HerbActivity.enrolled(sl,p,pos,Species.SNARE)) HerbActivity.entangle(sl,p,pos,s);
    }
    @Override protected void onProjectileHit(Level l,BlockState s,BlockHitResult h,Projectile shot) {
        if(species==Species.MIMBULUS && s.getValue(PHASE)==0 && l instanceof ServerLevel sl && shot.getOwner() instanceof ServerPlayer owner && permitted(owner,h.getBlockPos())) spray(sl,h.getBlockPos(),s,owner.getEyePosition());
    }
    private void spray(ServerLevel l,BlockPos p,BlockState s,Vec3 toward) {
        phase(l,p,s,1,120); Vec3 start=Vec3.atCenterOf(p), dir=toward.subtract(start).normalize();
        HerbActivity.spray(l,p,start,dir);
    }
}
