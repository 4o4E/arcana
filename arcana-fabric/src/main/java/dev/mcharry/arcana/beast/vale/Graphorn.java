package dev.mcharry.arcana.beast.vale;

import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.world.level.block.Blocks;
import java.util.UUID;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

public final class Graphorn extends ValeBeast {
    private UUID guest;
    private int patience, cooldown, corner;
    private boolean yielded;
    public Graphorn(EntityType<? extends Graphorn> t,Level w){super(t,w);}
    @Override public boolean canPossessNow() { return super.canPossessNow() && guest==null && cooldown==0; }
    @Override protected void think(ServerLevel w) {
        if(cooldown>0) cooldown--;
        if(getFirstPassenger() instanceof ServerPlayer rider) {
            posture(1); if(!rider.getLastClientInput().forward()) return;
            Direction face=rider.getDirection(); Vec3 v=new Vec3(face.getStepX(),0,face.getStepZ());
            if(rider.getMainHandItem().is(Items.WHEAT) && cooldown==0) {
                var stones=w.getEntitiesOfClass(ValeBoulder.class,getBoundingBox().expandTowards(v.scale(1.35)).inflate(.04));
                for (ValeBoulder stone:stones) if (stone.pushOne(w,this,face)) {
                    cooldown=24; posture(3);
                    boolean goal=w.getBlockState(stone.blockPosition().below()).is(Blocks.CHISELED_STONE_BRICKS);
                    w.sendParticles(goal?ParticleTypes.HAPPY_VILLAGER:ParticleTypes.CLOUD,stone.getX(),stone.getY()+.12,stone.getZ(),7,.25,.04,.25,.015);
                    if (goal) {
                        hint(rider,"graphorn_goal");
                        FieldLessons.complete(rider,"graphorn");
                    }
                    break;
                }
            }
            step(w,v.scale(.13)); return;
        }
        Player p=guest==null?null:w.getPlayerByUUID(guest);
        if(guest!=null && (p==null || !canAct(p) || !hasLineOfSight(p) || p.isSprinting() || --patience<=0 || distanceToSqr(p)>64)) { guest=null; yielded=false; }
        if(guest!=null) { if(distanceToSqr(p)>=16 && p.getMainHandItem().isEmpty()) yielded=true; posture(yielded?1:2); getLookControl().setLookAt(p,22,15); return; }
        Player near=w.getNearestPlayer(this,3.5);
        if(near!=null && !trusts(near)) { posture(2); getLookControl().setLookAt(near,20,12); return; }
        posture(0);
        if(tickCount%2==0 && keeper==null){
            int[] x={2,2,-2,-2},z={-2,2,2,-2}; Vec3 d=Vec3.atBottomCenterOf(den()).add(x[corner],0,z[corner]).subtract(position());
            if(d.lengthSqr()<.06 || !step(w,d.normalize().scale(.065))) corner=(corner+1)%4;
        }
    }
    @Override protected boolean touch(ServerLevel w, Player p, InteractionHand hand) {
        var stack=p.getItemInHand(hand);
        if(trusts(p) && stack.isEmpty()) { if(mount(w,p)) hint(p,"graphorn_ride"); else hint(p,"blocked"); return true; }
        if(keeper!=null) return false;
        if(p.getUUID().equals(guest) && yielded && stack.is(Items.WHEAT)) {
            stack.consume(1,p); keeper=p.getUUID(); guest=null; posture(1); hint(p,"graphorn_ready"); w.sendParticles(ParticleTypes.HEART,getX(),getEyeY(),getZ(),3,.25,.18,.25,.02); return true;
        }
        if(stack.isEmpty() && (guest==null || guest.equals(p.getUUID())) && distanceToSqr(p)<=9) { guest=p.getUUID(); patience=240; yielded=false; posture(2); }
        hint(p,"graphorn_yield"); return true;
    }
}
