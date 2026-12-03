package dev.mcharry.arcana;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import static dev.mcharry.arcana.Catalog.number;
import static dev.mcharry.arcana.Visuals.Shape.*;

final class Battle {
    static final Set<String> PLAYABLE=Set.of("stupefy","protego","crucio","wingardium_leviosa","avada_kedavra","diffindo","impedimenta","levicorpus","rictusempra","flipendo","liberacorpus","scourgify","reparo");
    private static final Map<MinecraftServer,Battle> games=new IdentityHashMap<>();
    static Battle of(MinecraftServer game){return games.computeIfAbsent(game,Battle::new);}
    static void stop(MinecraftServer game){games.remove(game);}
    final MinecraftServer game;
    Battle(MinecraftServer server){game=server;}
    final Map<UUID,Session> sessions=new HashMap<>();
    final List<Bolt> bolts=new ArrayList<>();
    final List<Match> matches=new ArrayList<>();
    final List<Strike> strikes=new ArrayList<>();
    long now;
    long nextDummyShot;
    Mob dummy(){
        var store=Profiles.of(game).players;
        if(!store.hasUUID("dummy"))return null;
        UUID id=store.getUUID("dummy");
        for(var level:game.getAllLevels())if(level.getEntity(id) instanceof Mob m)return m;
        return null;
    }
    static class Session {
        Map<String,Long> ready=new HashMap<>(); long lastSpend=-100000, shield, hold=-10000; int pending,confirmed; boolean withdrew;
        Cast chant; Focus focus; Match match; double npcMana=number("clash","npc-mana");
    }
    Session s(LivingEntity p){return sessions.computeIfAbsent(p.getUUID(),id->new Session());}
    CompoundTag data(ServerPlayer p){return Profiles.of(game).player(p.getUUID());}
    record Cast(LivingEntity p,ServerLevel world,UUID owner,Catalog.Spell spell,int level,long start){
        double damage(){return spell.damage(level);} int duration(){return spell.duration(level);} int color(){return spell.color();}
    }
    record Hit(Vec3 end,Entity target,boolean blocked){}
    static class Bolt {final Cast cast; final Vec3 dir; Vec3 pos; Hit hit; double distance; boolean gone;
        Bolt(Cast c){cast=c;dir=c.p.getLookAngle();pos=c.p.getEyePosition();}}
    static class Focus {final Cast cast; final Bolt bolt; final double range; Entity target; long window,nextPulse,nextDamage; double depth;int remaining;boolean held;
        Focus(Cast c,Bolt b,long end,double range){cast=c;bolt=b;window=end;this.range=range;remaining=Math.clamp(c.duration(),20,b==null?200:100);}}
    record Match(Cast a,Cast b,Duel duel){}
    static class Strike {final Cast win;final LivingEntity target;final Vec3 origin,center;Vec3 prev; final int in,out;int age;
        Strike(Cast w,LivingEntity t,Vec3 core){win=w;target=t;origin=Visuals.muzzle(w.p);prev=origin;center=core;in=travel(origin,core);out=travel(core,t.getBoundingBox().getCenter());}
        static int travel(Vec3 a,Vec3 b){return Math.clamp((int)Math.ceil(a.distanceTo(b)/2.4),1,7);}}
    boolean valid(LivingEntity p){return p.isAlive()&&!p.isRemoved()&&!p.isSpectator()&&(!(p instanceof ServerPlayer sp)||game.getPlayerList().getPlayer(sp.getUUID())==sp);}
    boolean allowed(LivingEntity from,LivingEntity to){return from!=to&&from.level()==to.level()&&valid(to)&&(!(from instanceof Player a)||!(to instanceof Player b)||(game.isPvpAllowed()&&a.canHarmPlayer(b)));}
    boolean live(Cast c){return valid(c.p)&&c.world==c.p.level();}
    boolean wandValid(Cast c){return !(c.p instanceof ServerPlayer p)||Objects.equals(c.owner,Arcana.owner(p.getMainHandItem()));}
    double balance(LivingEntity p){return p instanceof ServerPlayer sp?data(sp).getDouble("mana"):s(p).npcMana;}
    boolean spend(LivingEntity p,double cost){double m=balance(p);if(m+1e-8<cost)return false;if(cost>0){s(p).lastSpend=now;if(p instanceof ServerPlayer sp){data(sp).putDouble("mana",Math.max(0,m-cost));Profiles.of(game).setDirty();}else s(p).npcMana=Math.max(0,m-cost);}return true;}
    void message(LivingEntity p,String text){if(p instanceof ServerPlayer player)Arcana.message(player,text);}
    void sync(LivingEntity p){if(p instanceof ServerPlayer player&&valid(p))Wire.sync(player);}
    void leave(ServerPlayer p){var ss=sessions.get(p.getUUID());if(ss==null)return;ss.chant=null;clearFocus(p);if(ss.match!=null)end(ss.match,null);sessions.remove(p.getUUID());for(var b:bolts)if(b.cast.p==p)b.gone=true;}
    boolean room(LivingEntity p){return bolts.size()<number("projectiles","max-active")&&bolts.stream().filter(b->b.cast.p==p&&!b.gone).limit((int)number("projectiles","max-per-caster")).count()<number("projectiles","max-per-caster");}
    void cast(LivingEntity p,String id,int level){
        if(!valid(p)||(!id.equals("basic")&&!PLAYABLE.contains(id)))return;
        var ss=s(p);var spell=Catalog.spells.get(id); UUID owner=Arcana.owner(p.getMainHandItem());if(p instanceof ServerPlayer&&owner==null)return;
        if(ss.chant!=null||ss.match!=null)return;
        if(ss.ready.getOrDefault(id,0L)>now){if(!id.equals("basic"))message(p,spell.name()+" 冷却中");return;}
        if(spell.delivery()==Catalog.Delivery.BOLT&&!room(p)){message(p,"场上魔法弹过多");return;}
        if(balance(p)+1e-8<spell.mana()){message(p,"蓝量不足");return;}
        var c=new Cast(p,(ServerLevel)p.level(),owner,spell,level,now);p.swing(net.minecraft.world.InteractionHand.MAIN_HAND,true);
        if(id.equals("basic")){release(c);return;} clearFocus(p);ss.chant=c;message(p,"吟唱 "+spell.name()+" · 1.0 秒");
    }
    boolean commit(Cast c){if(!spend(c.p,c.spell.mana())){message(c.p,"蓝量不足");return false;}s(c.p).ready.put(c.spell.id(),now+(c.p.getTags().contains("arcana_dummy")?80:c.spell.cooldown(c.level)));message(c.p,c.spell.name());sync(c.p);return true;}
    void release(Cast c){if(c.spell.delivery()==Catalog.Delivery.BOLT&&!room(c.p)){message(c.p,"场上魔法弹过多");return;}if(!commit(c))return;
        String id=c.spell.id();Visuals.sound(c.p,switch(id){case "avada_kedavra","crucio"->"curse";case "protego"->"ward";default->"cast";});
        if(c.spell.delivery()==Catalog.Delivery.BOLT){var b=new Bolt(c);bolts.add(b);if(id.equals("crucio")&&c.p instanceof ServerPlayer){s(c.p).focus=new Focus(c,b,now+(long)Math.ceil(c.spell.range()/c.spell.speed())+3,Math.clamp(Math.min(c.spell.range(),17+(c.level-1)*.4),3,28));sync(c.p);}return;}
        switch(id){case "protego"->s(c.p).shield=Math.max(s(c.p).shield,now+c.duration());
        case "wingardium_leviosa"->{double range=Math.clamp(9+(c.level-1)*.65,3,28);var h=trace(c,c.p.getEyePosition(),c.p.getLookAngle(),range,true);var t=h.target;
            if(t instanceof LivingEntity l&&intercept(c,l))return;
            if(t instanceof ItemEntity||t instanceof LivingEntity l&&!boss(l)&&!l.isInvulnerable()&&!l.getTags().contains("arcana_dummy")){
                if(c.p instanceof ServerPlayer){var f=new Focus(c,null,now+window(),range);f.target=t;f.depth=Math.clamp(c.p.getEyePosition().distanceTo(t.getBoundingBox().getCenter()),2,range-.5);s(c.p).focus=f;sync(c.p);message(c.p,"已锁定目标 · 按住右键，用视线操控");}else if(t instanceof Mob l)effect(l,MobEffects.LEVITATION,c.duration(),0);
            }else message(c.p,"请瞄准掉落物或可漂浮的生物");}
        case "liberacorpus"->{var t=trace(c,c.p.getEyePosition(),c.p.getLookAngle(),c.spell.range(),false).target;var living=t instanceof LivingEntity l?l:c.p;living.removeEffect(MobEffects.LEVITATION);effect(living,MobEffects.SLOW_FALLING,c.duration(),0);}
        case "scourgify"->{c.p.clearFire();c.p.setTicksFrozen(0);for(var e:List.of(MobEffects.POISON,MobEffects.WITHER,MobEffects.CONFUSION,MobEffects.BLINDNESS,MobEffects.DARKNESS,MobEffects.WEAKNESS,MobEffects.MOVEMENT_SLOWDOWN))c.p.removeEffect(e);}
        case "reparo"->{var item=c.p.getOffhandItem();if(item.isDamaged())item.setDamageValue(Math.max(0,item.getDamageValue()-(int)Math.ceil(item.getMaxDamage()*(.12+.035*c.level))));else message(c.p,"副手需要拿着有耐久损耗的物品。");}
        default->throw new IllegalStateException(id);}}
    static boolean boss(LivingEntity l){return l.getType()==EntityType.WARDEN||l.getType()==EntityType.ENDER_DRAGON||l.getType()==EntityType.WITHER;}
    static void effect(LivingEntity l,net.minecraft.core.Holder<MobEffect> e,int duration,int amp){if(duration>0)l.addEffect(new MobEffectInstance(e,duration,amp));}
    static boolean visible(Cast c,Vec3 a,Vec3 b){return c.world.clip(new ClipContext(a,b,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,c.p)).getType()==HitResult.Type.MISS;}
    Hit trace(Cast c,Vec3 start,Vec3 dir,double length,boolean items){
        Vec3 end=start.add(dir.scale(length));for(double d=0;d<length+2;d+=2){Vec3 sample=start.add(dir.scale(Math.min(d,length)));if(!c.world.hasChunkAt(BlockPos.containing(sample)))return new Hit(start,null,true);if(d>=length)break;}
        var block=c.world.clip(new ClipContext(start,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,c.p));boolean wall=block.getType()!=HitResult.Type.MISS;if(wall)end=block.getLocation();
        Entity found=null;Vec3 nearest=end;double best=start.distanceToSqr(end);
        for(var t:c.world.getEntities(c.p,new AABB(start,end).inflate(.25),e->(items&&e instanceof ItemEntity)||(e instanceof LivingEntity l&&allowed(c.p,l)))){
            var box=t.getBoundingBox().inflate(.22);Vec3 hit=box.contains(start)?start:box.clip(start,end).orElse(null);if(hit!=null&&start.distanceToSqr(hit)<best){best=start.distanceToSqr(hit);found=t;nearest=hit;}}
        return new Hit(nearest,found,wall&&found==null);
    }
    boolean intercept(Cast attack,LivingEntity target){var state=sessions.get(target.getUUID());if(!(target instanceof ServerPlayer)||state==null||state.chant==null||state.match!=null||s(attack.p).match!=null||target.isInvulnerable()||!allowed(target,attack.p))return false;
        Cast chant=state.chant;if(!live(chant)||!wandValid(chant)||!commit(chant))return false;state.chant=null;start(attack,chant);return true;}
    void impact(Bolt b){var c=b.cast;if(!(b.hit.target instanceof LivingEntity t)||!allowed(c.p,t))return;if(intercept(c,t))return;
        Visuals.send(c.world,b.hit.end,b.hit.end.add(0,.12,0),c.color(),SPARK);if(s(t).shield>now){s(t).shield=0;Visuals.sound(t,"ward");message(t,"盔甲护身挡下魔法");return;}if(t.isInvulnerable())return;
        String id=c.spell.id();double dmg=c.damage();if(id.equals("avada_kedavra")){if(c.level==20)dmg=Math.max(1000000,dmg);else if(!(t instanceof Player)&&!boss(t))dmg=Math.max(dmg,t.getHealth()+t.getAbsorptionAmount()+1);}
        if(dmg>0&&!hurt(c,t,dmg))return;if(!t.isAlive())return;
        switch(id){case "stupefy"->{effect(t,MobEffects.BLINDNESS,c.duration(),0);effect(t,MobEffects.MOVEMENT_SLOWDOWN,c.duration(),3);}case "crucio"->{effect(t,MobEffects.WEAKNESS,c.duration(),1);var f=s(c.p).focus;if(f!=null&&f.bolt==b){f.target=t;f.window=now+window();message(c.p,"钻心剜骨命中 · 按住右键续伤");}}
        case "levicorpus"->effect(t,MobEffects.LEVITATION,c.duration(),(c.level-1)/4);case "impedimenta"->effect(t,MobEffects.MOVEMENT_SLOWDOWN,c.duration(),3);
        case "rictusempra"->{effect(t,MobEffects.CONFUSION,c.duration(),0);effect(t,MobEffects.MOVEMENT_SLOWDOWN,c.duration(),1);}case "flipendo"->{var v=t.position().subtract(c.p.position()).multiply(1,0,1).normalize().scale(1.65);t.push(v.x,.42,v.z);t.hurtMarked=true;}}
    }
    boolean hurt(Cast c,LivingEntity t,double amt){return allowed(c.p,t)&&t.hurt(c.world.damageSources().indirectMagic(c.p,c.p),(float)amt);}
    int window(){return (int)number("focus","activation-window-ticks");}
    void start(Cast a,Cast b){var m=new Match(a,b,new Duel((int)number("clash","attraction-ticks"),(int)number("clash","pulse-ticks")));matches.add(m);
        for(var c:List.of(a,b)){var ss=s(c.p);clearFocus(c.p);ss.chant=null;ss.match=m;ss.hold=-10000;ss.pending=ss.confirmed=0;ss.withdrew=false;sync(c.p);message(c.p,"魔法相吸 · 按住右键加入对波");}Visuals.sound(a.p,"clash");}
    Vec3 core(Match m){return m.a.p.getEyePosition().lerp(m.b.p.getEyePosition(),m.duel.fraction).add(0,-.3,0);}
    void end(Match m,Duel.Result r){matches.remove(m);for(var c:List.of(m.a,m.b)){s(c.p).match=null;sync(c.p);boolean won=(c==m.a&&r==Duel.Result.A)||(c==m.b&&r==Duel.Result.B);message(c.p,r==null?"对波中断":r==Duel.Result.DRAW?"对波平局":won?"对波胜利":"对波失败");}
        if(r==Duel.Result.A||r==Duel.Result.B){var win=r==Duel.Result.A?m.a:m.b;strikes.add(new Strike(win,win==m.a?m.b.p:m.a.p,core(m)));Visuals.sound(win.p,"cast");}}
    Duel.Participant side(Match m,Cast c){var ss=s(c.p);return new Duel.Participant(){public boolean holding(){return !(c.p instanceof ServerPlayer p)||(!ss.withdrew&&now-ss.hold<=8&&Arcana.owner(p.getMainHandItem())!=null);}public boolean payPulse(){spend(c.p,Math.min(balance(c.p),cost(c.p)));return balance(c.p)>1e-8;}public int confirmedPushes(){int n=ss.confirmed;ss.confirmed=0;return n+(c.p.getTags().contains("arcana_dummy")&&(m.duel.age-m.duel.attraction)%20==0?1:0);}};}
    double cost(LivingEntity p){return number("clash","mana-per-pulse")*number("clash","multiplier")*number("clash",p instanceof Player&&!p.getUUID().equals(Arcana.owner(p.getMainHandItem()))?"borrowed-wand":"owned-wand");}
    boolean canHold(LivingEntity p){var ss=sessions.get(p.getUUID());return ss!=null&&(ss.match!=null||ss.focus!=null);}
    boolean dragging(LivingEntity p){var ss=sessions.get(p.getUUID());return ss!=null&&ss.focus!=null&&ss.focus.bolt==null&&ss.focus.held;}
    void hold(ServerPlayer p){var ss=s(p);if(ss.match!=null){if(!ss.withdrew){ss.hold=now;ss.confirmed+=ss.pending;ss.pending=0;}return;}var f=ss.focus;if(f!=null&&(f.held||now<f.window)){ss.hold=now;if(!f.held){f.held=true;f.nextPulse=f.nextDamage=now;sync(p);}}}
    void releaseHold(ServerPlayer p){var ss=s(p);if(ss.match!=null)ss.withdrew=true;if(ss.focus!=null&&ss.focus.held){drop(ss.focus);sync(p);}}
    void push(ServerPlayer p){var ss=s(p);if(ss.match!=null&&ss.match.duel.age>=ss.match.duel.attraction&&now-ss.hold<=8&&!ss.withdrew)ss.pending++;}
    void scroll(ServerPlayer p,int direction){var f=s(p).focus;if(f!=null&&f.held&&f.bolt==null)f.depth=Math.clamp(f.depth+direction*1.1,2,f.range-.5);}
    void drop(Focus f){f.held=false;if(f.bolt==null&&f.target!=null&&!f.target.isRemoved()){var t=f.target;t.setDeltaMovement(0,Math.min(0,t.getDeltaMovement().y),0);t.hurtMarked=true;}}
    void clearFocus(LivingEntity p){var ss=s(p);if(ss.focus==null)return;drop(ss.focus);ss.focus=null;sync(p);}
    void focus(Focus f){var c=f.cast;var t=f.target;if(!live(c)||!wandValid(c)||((!f.held||t==null)&&now>=f.window)||f.remaining<=0||(t!=null&&(t.isRemoved()||!t.isAlive()||t.level()!=c.world||c.p.getEyePosition().distanceToSqr(t.getBoundingBox().getCenter())>f.range*f.range||!c.p.hasLineOfSight(t)))){clearFocus(c.p);return;}
        if(f.held&&now-s(c.p).hold>8){drop(f);sync(c.p);return;}if(!f.held||t==null)return;
        if(now>=f.nextPulse){if(!spend(c.p,cost(c.p))){clearFocus(c.p);message(c.p,"蓝量不足，引导已结束");return;}f.nextPulse=now+(int)number("clash","pulse-ticks");}
        if(f.bolt==null){var eye=c.p.getEyePosition();var dir=c.p.getLookAngle();Vec3 anchor=eye.add(dir.scale(f.depth));var block=c.world.clip(new ClipContext(eye,anchor,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,c.p));if(block.getType()!=HitResult.Type.MISS)anchor=eye.add(dir.scale(Math.max(.55,eye.distanceTo(block.getLocation())-.65)));var v=anchor.subtract(t.getBoundingBox().getCenter()).scale(.36);if(v.lengthSqr()>.69)v=v.normalize().scale(.83);
        if(t instanceof Mob mob&&mob.isNoAi()){if(c.world.hasChunkAt(BlockPos.containing(t.position().add(v)))&&c.world.noCollision(t,t.getBoundingBox().move(v)))t.setPos(t.position().add(v));}else{t.setDeltaMovement(v.add(0,.075,0));t.hurtMarked=true;}}
        else if(now>=f.nextDamage&&t instanceof LivingEntity l){hurt(c,l,c.damage()*Catalog.rules.getAsJsonObject("focus").getAsJsonObject("crucio").get("damage-factor").getAsDouble());f.nextDamage=now+10;}
        if(now%4==0)Visuals.send(c.world,Visuals.muzzle(c.p),t.getBoundingBox().getCenter(),c.color(),BIND);if(now%(f.bolt==null?12:9)==0)Visuals.sound(c.p,f.bolt==null?"focus_lift":"focus_crucio");f.remaining--;}
    void tick(){now++;
        for(var ss:List.copyOf(sessions.values())){var c=ss.chant;if(c!=null){if(!live(c)||!wandValid(c)){ss.chant=null;message(c.p,"吟唱中断");}else if(now-c.start>=20){ss.chant=null;release(c);}else if(now%2==0){double a=(now-c.start)*.6;var muzzle=Visuals.muzzle(c.p);Visuals.send(c.world,c.p.getEyePosition().add(Math.cos(a)*.4,-.3,Math.sin(a)*.4),muzzle,c.color(),CHANT);}}}
        for(var it=strikes.iterator();it.hasNext();){var s=it.next();if(!live(s.win)||!allowed(s.win.p,s.target)){it.remove();continue;}s.age++;var tip=s.age<=s.in?s.origin.lerp(s.center,(double)s.age/s.in):s.center.lerp(s.target.getBoundingBox().getCenter(),(double)(s.age-s.in)/s.out);Visuals.send(s.win.world,s.prev,tip,s.win.color(),BOLT);s.prev=tip;if(s.age>=s.in+s.out){hurt(s.win,s.target,s.win.damage()*number("clash","loss-damage-multiplier"));it.remove();}}
        for(var m:List.copyOf(matches)){if(!live(m.a)||!live(m.b)||!allowed(m.a.p,m.b.p)||m.a.p.distanceToSqr(m.b.p)>96*96){end(m,null);continue;}var result=m.duel.advance(side(m,m.a),side(m,m.b));if(result!=Duel.Result.ACTIVE){end(m,result);continue;}if(now%2==0){var center=core(m);for(var c:List.of(m.a,m.b)){var muzzle=Visuals.muzzle(c.p);var endpoint=m.duel.age<m.duel.attraction?muzzle.lerp(center,(double)m.duel.age/m.duel.attraction):center;Visuals.send(c.world,muzzle,endpoint,c.color(),BIND);}Visuals.send(m.a.world,center,center.add(0,.12,0),0xffdfaa,SPARK);}}
        for(var b:bolts){if(!b.gone&&!live(b.cast))b.gone=true;if(!b.gone)b.hit=trace(b.cast,b.pos,b.dir,Math.min(b.cast.spell.speed(),b.cast.spell.range()-b.distance),false);}
        for(int i=0;i<bolts.size();i++){var a=bolts.get(i);if(a.gone||s(a.cast.p).match!=null)continue;for(int j=0;j<i;j++){var b=bolts.get(j);if(b.gone||s(b.cast.p).match!=null||!allowed(a.cast.p,b.cast.p))continue;var rel=a.pos.subtract(b.pos);var delta=a.hit.end.subtract(a.pos).subtract(b.hit.end.subtract(b.pos));double f=delta.lengthSqr()<1e-9?0:Math.clamp(-rel.dot(delta)/delta.lengthSqr(),0,1);var pa=a.pos.lerp(a.hit.end,f);var pb=b.pos.lerp(b.hit.end,f);if(pa.distanceToSqr(pb)<=Math.pow(number("clash","radius"),2)&&visible(a.cast,pa,pb)){a.gone=b.gone=true;start(a.cast,b.cast);break;}}}
        for(var it=bolts.iterator();it.hasNext();){var b=it.next();if(!b.gone){Visuals.send(b.cast.world,b.distance==0?Visuals.muzzle(b.cast.p):b.pos,b.hit.end,b.cast.color(),BOLT);b.distance+=b.pos.distanceTo(b.hit.end);b.pos=b.hit.end;if(b.hit.target!=null||b.hit.blocked){impact(b);b.gone=true;}else if(b.distance+1e-6>=b.cast.spell.range())b.gone=true;}if(b.gone){var f=s(b.cast.p).focus;if(f!=null&&f.bolt==b&&f.target==null)clearFocus(b.cast.p);it.remove();}}
        for(var p:game.getPlayerList().getPlayers()){var ss=sessions.get(p.getUUID());if(ss!=null&&ss.focus!=null)focus(ss.focus);if(now%20==0){var d=data(p);if((ss==null||now-ss.lastSpend>=number("mana","regen-delay-ticks")&&ss.match==null&&ss.chant==null&&(ss.focus==null||!ss.focus.held))&&balance(p)<Profiles.max(d)){d.putDouble("mana",Math.min(Profiles.max(d),balance(p)+(d.contains("regen")?d.getDouble("regen"):number("mana","regen-per-second"))));Profiles.of(game).setDirty();sync(p);}}if(ss!=null&&now%4==0&&(ss.match!=null||ss.focus!=null&&ss.focus.held))sync(p);}
        if(now%20==0){var m=dummy();if(m!=null){
            var ss=s(m);ss.npcMana=Math.min(1000,ss.npcMana+100);
            if(now>=nextDummyShot&&ss.match==null&&!m.getTags().contains("arcana_paused")){nextDummyShot=now+100;cast(m,"avada_kedavra",1);}
        }}
    }
}
