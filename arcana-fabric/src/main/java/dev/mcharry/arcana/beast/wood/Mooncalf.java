package dev.mcharry.arcana.beast.wood;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.*;

public final class Mooncalf extends WoodBeast {
    private static final int[][] STEPS={{2,0},{0,2},{-2,0},{0,-2}};
    private long lastRewardDay=Long.MIN_VALUE, frightUntil;
    private Dance dance;
    Mooncalf(EntityType<? extends Mooncalf> type,Level level){super(type,level);}
    static boolean fullMoonNight(long time, float brightness) { long hour=Math.floorMod(time,24000L); return brightness>=.999f && hour>=13000 && hour<23000; }

    // The ring belongs to its dancers, not the world. Unloading a member interrupts the dance.
    public boolean canPossessNow() { return dance == null; }
    private static final class Dance {
        final BlockPos center;
        final List<UUID> members;
        long lastBeat, lastStep;
        int step;
        Dance(BlockPos center,List<Mooncalf> group,long now) {
            this.center=center;
            members=group.stream().map(Mooncalf::getUUID).toList();
            lastBeat=now-5; lastStep=now;
            for (var calf:group) calf.dance=this;
        }
        BlockPos point(int index) {
            int[] offset=STEPS[(step+4*index/members.size())%4];
            return center.offset(offset[0],0,offset[1]);
        }
        void stop(ServerLevel w) {
            for (var id:members) if (w.getEntity(id) instanceof Mooncalf calf && calf.dance==this) {
                calf.dance=null;
                if (calf.free()) { calf.pose(0); calf.getNavigation().stop(); }
            }
        }
        void beat(ServerLevel w,long now,long day) {
            if (now-lastBeat<5) return;
            if (now-lastBeat>10 || now-lastStep>160) { stop(w); return; }
            lastBeat=now;
            var group=new ArrayList<Mooncalf>();
            for (var id:members) {
                if (!(w.getEntity(id) instanceof Mooncalf calf) || calf.dance!=this || !calf.ready(w,now,day)
                        || !calf.near(center,10) || !open(w,point(group.size()))) { stop(w); return; }
                group.add(calf);
            }
            boolean together=true;
            for (int i=0;i<group.size();i++) {
                var calf=group.get(i); var target=point(i);
                calf.pose(1);
                if (!calf.near(target,.85)) { calf.walk(target,.95); together=false; }
                else calf.getNavigation().stop();
            }
            if (!together || now-lastStep<5) return;
            lastStep=now;
            for (var calf:group) calf.signal(w,ParticleTypes.END_ROD,4);
            if (++step<8) return;
            for (var calf:group) {
                calf.lastRewardDay=day;
                calf.spawnAtLocation(w,WoodBeasts.FERTILIZER);
                calf.signal(w,ParticleTypes.HAPPY_VILLAGER,10);
            }
            for (var p:w.players()) if (!p.isSprinting() && center.closerToCenterThan(p.position(),10)
                    && group.stream().allMatch(p::hasLineOfSight)) lesson(p,"mooncalf");
            stop(w);
        }
    }
    private static boolean open(ServerLevel w,BlockPos point) {
        return w.hasChunkAt(point) && w.canSeeSky(point) && w.isEmptyBlock(point) && w.isEmptyBlock(point.above())
                && w.getBlockState(point.below()).is(Blocks.GRASS_BLOCK);
    }
    private boolean ready(ServerLevel w,long now,long day) {
        if (!free() || den==null || day<=lastRewardDay) return false;
        if (hurtTime>0 || w.players().stream().anyMatch(p->!p.isSpectator() && p.isSprinting() && distanceToSqr(p)<25)) frightUntil=now+100;
        return now>=frightUntil && w.canSeeSky(blockPosition()) && w.getBlockState(den.below()).is(Blocks.GRASS_BLOCK);
    }
    @Override protected void behave(ServerLevel w) {
        if (tickCount%5!=0) return;
        long time=w.getOverworldClockTime(), now=w.getGameTime(), day=Math.floorDiv(time,24000L);
        boolean night=w.dimension()==Level.OVERWORLD && !w.isRaining() && fullMoonNight(time,w.getMoonBrightness(blockPosition()));
        if (night && dance==null && ready(w,now,day) && open(w,den)) {
            var group=w.getEntitiesOfClass(Mooncalf.class,getBoundingBox().inflate(8),
                    c->c.dance==null && c.near(den,8) && c.ready(w,now,day)).stream()
                    .sorted(Comparator.comparingDouble(c->distanceToSqr(c))).limit(4).toList();
            if (group.size()>=2 && group.contains(this)) new Dance(den,group,now);
        }
        if (dance!=null) {
            if (night) { dance.beat(w,now,day); return; }
            dance.stop(w);
        }
        pose(0); if (!near(den,1)) walk(den,.95); else getNavigation().stop();
    }
    @Override protected boolean touch(ServerLevel w,Player p,InteractionHand hand) {
        if (!p.getItemInHand(hand).isEmpty()) return false;
        tell(p, beastPose()==1?"moon_dance":"moon_wait"); return true;
    }
    @Override protected void addAdditionalSaveData(ValueOutput out){super.addAdditionalSaveData(out);out.putLong("WoodLastMoon",lastRewardDay);}
    @Override protected void readAdditionalSaveData(ValueInput in){super.readAdditionalSaveData(in);lastRewardDay=in.getLongOr("WoodLastMoon",Long.MIN_VALUE);}
}
