package dev.mcharry.arcana.beast.vale;

import dev.mcharry.arcana.nature.FieldLessons;
import net.minecraft.server.level.ServerPlayer;
import java.util.UUID;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

public final class Runespoor extends ValeBeast {
    private int clock, lane=1, grace;
    private UUID walker;
    private double startSide;
    public Runespoor(EntityType<? extends Runespoor> t, Level w){super(t,w);}
    @Override public boolean canPossessNow() { return super.canPossessNow() && walker==null; }
    @Override protected void think(ServerLevel w) {
        Vec3 center=Vec3.atBottomCenterOf(den());
        if(walker!=null){
            Player p=w.getPlayerByUUID(walker);
            if(p==null || !canAct(p) || p.isSprinting() || !p.isShiftKeyDown() || distanceToSqr(p)>49 || --grace<=0){walker=null;clock=64;}
            else if((p.getX()-center.x)*Math.signum(startSide)<=-1 && Math.abs(p.getZ()-center.z)<=3 && Math.abs(p.getY()-center.y)<1.2){keeper=p.getUUID();walker=null;clock=0;hint(p,"snake_passed");
                if (p instanceof ServerPlayer player) FieldLessons.complete(player,"runespoor");
                w.sendParticles(ParticleTypes.HAPPY_VILLAGER,getX(),getEyeY(),getZ(),5,.24,.12,.24,.01);}
            else {posture(1);getLookControl().setLookAt(p,15,12);return;}
        }
        clock=(clock+1)%96;
        int phase=clock<32?0:clock<64?1:2; posture(phase);
        if(phase==0){ // Only the survey head commits a whole-body route; the other heads never start paths.
            Vec3 delta=center.add(0,0,1.7*lane).subtract(position());
            if(delta.lengthSqr()<.04 || !step(w,delta.normalize().scale(.065)))lane=-lane;
        } else if(phase==2){Player p=w.getNearestPlayer(this,5);if(p!=null)getLookControl().setLookAt(p,32,18);}
    }
    @Override protected boolean touch(ServerLevel w,Player p,InteractionHand hand){
        if(!p.getItemInHand(hand).isEmpty())return false;
        if(trusts(p)){hint(p,"snake_passed");return true;}
        if(walker==null && posture()==1 && p.isShiftKeyDown() && Math.abs(p.getX()-den().getX()-.5)>=1 && Math.abs(p.getZ()-den().getZ()-.5)<=3){
            walker=p.getUUID();startSide=p.getX()-den().getX()-.5;grace=120; hint(p,"snake_cross");
        } else hint(p,"snake_watch");
        return true;
    }
}
