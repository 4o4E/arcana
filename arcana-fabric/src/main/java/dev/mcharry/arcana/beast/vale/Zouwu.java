package dev.mcharry.arcana.beast.vale;

import dev.mcharry.arcana.nature.FieldLessons;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;

public final class Zouwu extends ValeBeast {
    static final int MAX_ROUTE = 32;
    private UUID handler;
    private int calm;
    private BlockPos station, destination;
    private boolean heldLastTick;
    public Zouwu(EntityType<? extends Zouwu> t, Level w) { super(t,w); }
    private boolean toy(Player p) { return p.getMainHandItem().is(Items.STRING); }
    BlockPos station() { return station == null ? den().east(4) : station; }
    @Override public boolean canPossessNow() {
        return super.canPossessNow() && handler==null && destination==null && (keeper==null || near(den()) || near(station()));
    }
    // Only the configured straight lane extends the usual eight-block enclosure.
    @Override boolean withinRange(Vec3 point) {
        if (super.withinRange(point)) return true;
        if (station==null || !local(point,MAX_ROUTE+1)) return false;
        Vec3 a=Vec3.atBottomCenterOf(den()), line=Vec3.atBottomCenterOf(station).subtract(a);
        double t=Math.clamp(point.subtract(a).dot(line)/line.lengthSqr(),0,1);
        return point.distanceToSqr(a.add(line.scale(t)))<.64;
    }
    private boolean pad(ServerLevel w, BlockPos p) {
        return w.isInWorldBounds(p.below()) && w.getWorldBorder().isWithinBounds(p) && w.hasChunkAt(p)
                && w.getBlockState(p.below()).is(Blocks.CHISELED_STONE_BRICKS);
    }
    boolean padsReady(ServerLevel w) { return pad(w,den()) && pad(w,station()); }
    private boolean configure(ServerLevel w, Player p) {
        if (!near(den()) || !pad(w,den())) return false;
        var seat=p.getBoundingBox().move(getPassengerRidingPosition(p).subtract(p.position()));
        for (int n=4; n<=MAX_ROUTE; n++) {
            BlockPos candidate=den().relative(p.getDirection(),n);
            if (!w.hasChunkAt(candidate)) return false;
            if (!pad(w,candidate)) continue;
            Vec3 delta=Vec3.atBottomCenterOf(candidate).subtract(position());
            if (!clear(w,this,getBoundingBox().minmax(seat).expandTowards(delta),den().getY()-1,p)) return false;
            station=candidate; destination=null; heldLastTick=false;
            w.sendParticles(ParticleTypes.HAPPY_VILLAGER,candidate.getX()+.5,candidate.getY()+.2,candidate.getZ()+.5,8,.3,.1,.3,.02);
            return true;
        }
        return false;
    }
    @Override protected void think(ServerLevel w) {
        if (getFirstPassenger() instanceof Player rider) {
            boolean toy=toy(rider);
            if (toy && !heldLastTick && destination==null) {
                BlockPos target=near(den()) ? station() : near(station()) ? den() : null;
                if(target!=null && padsReady(w) && safe(w,Vec3.atBottomCenterOf(target).subtract(position()))) destination=target;
                else hint(rider,"blocked");
            }
            heldLastTick=toy;
            if(destination!=null) {
                Vec3 delta=Vec3.atBottomCenterOf(destination).subtract(position());
                if(!toy || !padsReady(w) || !safe(w,delta)) { if(posture()==3) hint(rider,"blocked"); posture(1); return; }
                posture(3);
                if (delta.lengthSqr()>=.0001) step(w,delta.scale(Math.min(1,.34/delta.length())));
                if(tickCount%3==0) w.sendParticles(ParticleTypes.CLOUD,getX(),getY()+.18,getZ(),2,.15,.05,.15,.01);
                if(position().distanceToSqr(Vec3.atBottomCenterOf(destination))<.0001) {
                    destination=null; posture(1);
                    if (rider instanceof ServerPlayer sp) FieldLessons.complete(sp,"zouwu");
                }
            } else posture(1);
            return;
        }
        heldLastTick=false; destination=null;
        if(keeper!=null) {
            posture(1);
            // Dismount or restart: walk back only if the entire remaining lane is clear.
            if(!near(den()) && !near(station()) && padsReady(w)) {
                Vec3 a=Vec3.atBottomCenterOf(den()), b=Vec3.atBottomCenterOf(station()), line=b.subtract(a);
                double t=position().subtract(a).dot(line)/line.lengthSqr();
                if(t>=0 && t<=1 && position().distanceToSqr(a.add(line.scale(t)))<.64){
                    Vec3 d=(t<.5?a:b).subtract(position()); if(safe(w,d))step(w,d.normalize().scale(.12));
                }
            }
            return;
        }
        Player p=w.getNearestPlayer(this,6);
        if(p!=null && canAct(p) && hasLineOfSight(p) && toy(p) && !p.isSprinting()) {
            if(!p.getUUID().equals(handler)) calm=0;
            handler=p.getUUID(); calm=Math.min(30,calm+1); posture(1); getLookControl().setLookAt(p,26,18);
        } else {
            handler=null; calm=0; posture(p==null?0:2);
            if(p!=null && tickCount%3==0 && distanceToSqr(p)<9) {
                Vec3 v=position().subtract(p.position()).multiply(1,0,1).normalize().scale(.08);
                if(position().add(v).distanceToSqr(Vec3.atBottomCenterOf(den()))<.23) step(w,v);
            }
        }
    }
    private boolean near(BlockPos p) { return position().distanceToSqr(Vec3.atBottomCenterOf(p))<.36; }
    @Override protected boolean touch(ServerLevel w, Player p, InteractionHand hand) {
        if(keeper==null && p.getItemInHand(hand).is(Items.STRING) && handler!=null && handler.equals(p.getUUID()) && calm>=30) {
            keeper=p.getUUID(); handler=null; calm=0;
            w.sendParticles(ParticleTypes.HEART,getX(),getEyeY(),getZ(),4,.25,.15,.25,.02); hint(p,"zouwu_ready"); return true;
        }
        if(trusts(p) && !isVehicle()) {
            if (p.getItemInHand(hand).is(Items.CHISELED_STONE_BRICKS)) {
                hint(p,configure(w,p)?"zouwu_linked":"zouwu_setup"); return true;
            }
            if(p.getItemInHand(hand).isEmpty()) {
                if((near(den()) || near(station())) && mount(w,p))hint(p,"zouwu_ride"); else hint(p,"blocked"); return true;
            }
        }
        hint(p,"zouwu_toy"); return true;
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out);
        if (station!=null) out.store("ValeStation",BlockPos.CODEC,station);
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in);
        station=in.read("ValeStation",BlockPos.CODEC).filter(b -> {
            BlockPos a=den(); double d=a.distSqr(b);
            return a.getY()==b.getY() && (a.getX()==b.getX() || a.getZ()==b.getZ()) && d>=16 && d<=MAX_ROUTE*MAX_ROUTE;
        }).orElse(null);
    }
}
