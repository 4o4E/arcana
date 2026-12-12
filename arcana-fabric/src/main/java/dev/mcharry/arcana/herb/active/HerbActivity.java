package dev.mcharry.arcana.herb.active;

import static dev.mcharry.arcana.herb.active.ActiveHerbs.*;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.*;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;

/** Only enrolled lessons and short-lived deployments are kept in memory; keys never load a chunk. */
final class HerbActivity {
    private static final Map<ServerLevel, HerbActivity> worlds=new WeakHashMap<>();
    record Lesson(BlockPos pos, Species species, long until) {}
    record Grip(BlockPos pos, Vec3 prev, long tick, int tension, int calm) {}
    record Root(UUID owner, long until, Species type, Vec3 facing, UUID target, long strike) {}
    record Spray(BlockPos pos, Vec3 start, Vec3 dir, long time) {}
    final Map<UUID,Lesson> lessons=new HashMap<>();
    final Map<UUID,Grip> grips=new HashMap<>();
    final Map<BlockPos,Root> roots=new HashMap<>();
    final Map<BlockPos,Spray> sprays=new HashMap<>();
    final List<HerbFlight> flights=new ArrayList<>();
    static HerbActivity get(ServerLevel l) {return worlds.computeIfAbsent(l,k->new HerbActivity());}
    static void enroll(ServerLevel l,ServerPlayer p,BlockPos pos,Species species) {get(l).lessons.put(p.getUUID(),new Lesson(pos.immutable(),species,l.getGameTime()+1200));}
    static boolean enrolled(ServerLevel l,ServerPlayer p,BlockPos b,Species type) {var e=get(l).lessons.get(p.getUUID()); return e!=null && e.until>=l.getGameTime() && e.pos.equals(b) && e.species==type;}
    static void hold(ServerLevel l,ServerPlayer p,BlockPos b) {enroll(l,p,b,Species.STUMP);}
    static boolean heldByPartner(ServerLevel l,ServerPlayer harvester,BlockPos b) {
        for(var p:l.getEntitiesOfClass(ServerPlayer.class,AABB.ofSize(Vec3.atCenterOf(b),6,5,6), q->q!=harvester && !q.isSpectator() && q.isAlive() && q.isShiftKeyDown())) if(enrolled(l,p,b,Species.STUMP) && clear(l,p.getEyePosition(),Vec3.atCenterOf(b),p)) return true;
        return false;
    }
    static void entangle(ServerLevel l,ServerPlayer p,BlockPos b,BlockState state) {
        var w=get(l); var old=w.grips.get(p.getUUID()); long now=l.getGameTime();
        if(old!=null && old.tick==now) return;
        boolean fresh=old==null||!old.pos.equals(b)||now-old.tick>3;
        Vec3 current=p.position(); boolean pulling=!fresh && (current.distanceToSqr(old.prev)>.0009 || p.isSprinting());
        int tension=fresh?0:Math.clamp(old.tension+(pulling?2:-1),0,32), calm=fresh||pulling?0:old.calm+1;
        w.grips.put(p.getUUID(),new Grip(b.immutable(),current,now,tension,calm));
        if(fresh) tell(p,"snare_feet");
        if(calm>=30) { Species.SNARE.block.phase(l,b,state,3,70); tell(p,"snare_calm"); return; }
        if(now%5==0 || fresh) { p.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,7,tension>=14?3:0,false,false,true)); puff(l,ParticleTypes.COMPOSTER,p.position().add(0,.1,0),tension>=14?5:2,.22); }
    }
    static boolean arm(ServerLevel l,ServerPlayer p,BlockPos b) {return root(l,p,b,Species.TENTACULA,240);}
    static boolean willow(ServerLevel l,ServerPlayer p,BlockPos b) {return root(l,p,b,Species.WILLOW,62);}
    static boolean root(ServerLevel l,ServerPlayer p,BlockPos b,Species s,int ttl) {
        var m=get(l).roots; if(m.size()>=96 || m.values().stream().filter(r->r.owner.equals(p.getUUID())).count()>=4) {tell(p,"limit"); return false;}
        Vec3 facing=p.position().subtract(Vec3.atCenterOf(b)).multiply(1,0,1).normalize();
        m.put(b.immutable(),new Root(p.getUUID(),l.getGameTime()+ttl,s,facing,null,l.getGameTime()+(s==Species.WILLOW?30:0))); return true;
    }
    static void spray(ServerLevel l,BlockPos b,Vec3 start,Vec3 dir) { if(get(l).sprays.size()<96) get(l).sprays.put(b.immutable(),new Spray(b,start,dir,l.getGameTime())); }
    static boolean launch(ServerLevel l,ServerPlayer p,boolean flower) {
        var shots=get(l).flights;
        if(shots.size()>=64 || shots.stream().filter(f->f.owner.equals(p.getUUID())).count()>=5) {tell(p,"limit"); return false;}
        var shot=new HerbFlight(l,p,flower); if(!shot.spawn(l)) return false; shots.add(shot); return true;
    }
    static void tick(ServerLevel l) {
        var w=worlds.get(l); if(w==null) return; long now=l.getGameTime();
        if(now%20==0) { w.lessons.values().removeIf(e->e.until<now); w.grips.values().removeIf(g->now-g.tick>8); }
        if(now%2==0) for(var i=w.roots.entrySet().iterator();i.hasNext();) {
            var entry=i.next(); var b=entry.getKey(); Root r=entry.getValue(); var p=l.getServer().getPlayerList().getPlayer(r.owner);
            if(p==null || p.level()!=l || !p.isAlive() || p.isSpectator() || p.distanceToSqr(Vec3.atCenterOf(b))>32*32 || now>=r.until || !l.hasChunkAt(b)) {i.remove();continue;}
            var s=l.getBlockState(b); if(!s.is(r.type.block) || s.getValue(HerbBlock.PHASE)==0 || s.getValue(HerbBlock.PHASE)==3) {i.remove();continue;}
            Vec3 center=Vec3.atCenterOf(b);
            if(r.type==Species.WILLOW) {
                if(now<r.strike) {if(now%6==0) for(int k=-2;k<=2;k++) puff(l,ParticleTypes.COMPOSTER,center.add(r.facing.yRot(k*.32f).scale(2.4)).add(0,.8,0),2,.12);continue;}
                for(int k=-4;k<=4;k++) puff(l,ParticleTypes.SWEEP_ATTACK,center.add(r.facing.yRot(k*.17f).scale(2.1)),1,.05);
                Vec3 delta=p.position().subtract(center).multiply(1,0,1);
                if(delta.lengthSqr()<12 && Math.abs(p.getY()-center.y)<2 && delta.normalize().dot(r.facing)>.72 && clear(l,center,p.getEyePosition(),p)) {p.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,24,1));tell(p,"willow_swept");}
                r.type.block.phase(l,b,s,3,80);i.remove();continue;
            }
            if(now<r.strike) continue;
            if(r.target!=null) {
                var entity=l.getEntity(r.target); if(entity instanceof Mob target && threat(p,target) && target.distanceToSqr(center)<=25 && clear(l,center,target.getEyePosition(),p)) {
                    Vec3 d=target.getEyePosition().subtract(center); for(int k=1;k<=8;k++) puff(l,ParticleTypes.COMPOSTER,center.add(d.scale(k/8.)),2,.025);
                    target.hurtServer(l,l.damageSources().mobAttack(p),3); puff(l,ParticleTypes.CRIT,target.getEyePosition(),4,.16);
                }
                entry.setValue(new Root(r.owner,r.until,r.type,r.facing,null,now+32));
            } else if(now%10==0) {
                for(Mob target:foes(l,p,center,5)) if(clear(l,center,target.getEyePosition(),p)) {
                    puff(l,ParticleTypes.ANGRY_VILLAGER,center.add(0,.5,0),4,.15);
                    entry.setValue(new Root(r.owner,r.until,r.type,r.facing,target.getUUID(),now+12)); break;
                }
            }
        }
        w.sprays.values().removeIf(s->{long age=now-s.time; if(!l.hasChunkAt(s.pos) || age>60) return true;
            if(age==1) puff(l,ParticleTypes.GLOW,s.start,8,.18);
            if(age>=5 && age<=10) puff(l,ParticleTypes.ITEM_SLIME,s.start.add(s.dir.scale((age-4)*.33)),5,.12);
            if(age>10 && age%8==0) puff(l,ParticleTypes.COMPOSTER,s.start.add(s.dir.scale(1.8)),4,.2);
            return false; });
        w.flights.removeIf(f->{ if(f.tick(l)) return false; f.display.discard(); return true; });
        if(w.roots.isEmpty() && w.sprays.isEmpty() && w.lessons.isEmpty() && w.grips.isEmpty() && w.flights.isEmpty()) worlds.remove(l);
    }
}
