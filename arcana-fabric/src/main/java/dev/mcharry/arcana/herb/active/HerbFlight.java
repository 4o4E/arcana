package dev.mcharry.arcana.herb.active;

import static dev.mcharry.arcana.herb.active.ActiveHerbs.*;
import dev.mcharry.arcana.visual.mixin.DisplayAccess;
import dev.mcharry.arcana.visual.mixin.ItemDisplayAccess;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.*;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.*;

/** Non-targetable, non-persistent native display entity. Server owns flight, path, bite and lifetime. */
final class HerbFlight {
    final UUID owner;
    final boolean flower;
    final Display.ItemDisplay display;
    Vec3 pos,velocity;
    int age, landed, cooldown;
    BlockPos cell;
    List<BlockPos> route=List.of();
    HerbFlight(ServerLevel l,ServerPlayer p,boolean flower) {
        this.owner=p.getUUID();this.flower=flower;this.pos=p.getEyePosition();this.velocity=p.getViewVector(1).scale(.72).add(0,.12,0);
        display=new Display.ItemDisplay(EntityTypes.ITEM_DISPLAY,l) {
            @Override public boolean shouldBeSaved() {return false;}
            @Override public boolean saveAsPassenger(ValueOutput v) {return false;}
        };
        display.setNoGravity(true);display.setPermanentlyInvulnerable(true);
        ((ItemDisplayAccess)display).arcana$itemContext(ItemDisplayContext.NONE);
        ((DisplayAccess)display).arcana$billboard(Display.BillboardConstraints.VERTICAL);
        ((DisplayAccess)display).arcana$movementBlend(2);
        show(flower?SEED:CABBAGE);
    }
    void show(Item item) {((ItemDisplayAccess)display).arcana$item(new ItemStack(item));}
    boolean spawn(ServerLevel l) {display.snapTo(pos.x,pos.y,pos.z,0,0);return l.addFreshEntity(display);}
    void move(Vec3 v) {pos=v;display.teleportTo(v.x,v.y,v.z);}
    static boolean soil(ServerLevel l,BlockPos floor) {var s=l.getBlockState(floor);return s.is(BlockTags.DIRT)||s.is(Blocks.FARMLAND)||s.is(Blocks.MOSS_BLOCK);}
    boolean tick(ServerLevel l) {
        ServerPlayer p=l.getServer().getPlayerList().getPlayer(owner);
        if(++age>155 || display.isRemoved() || p==null || p.level()!=l || p.isSpectator() || !p.isAlive() || !l.hasChunkAt(BlockPos.containing(pos)) || p.distanceToSqr(pos)>1600) return false;
        if(landed==0) {
            if(age>32) return false; Vec3 next=pos.add(velocity); if(!l.hasChunkAt(BlockPos.containing(next))) return false;
            var hit=l.clip(new ClipContext(pos,next,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,p));
            if(hit.getType()==HitResult.Type.MISS) {move(next);velocity=velocity.scale(.97).add(0,-.055,0);return true;}
            var floor=hit.getBlockPos(); cell=floor.above();
            if(hit.getDirection()!=Direction.UP || !permitted(p,cell) || !permitted(p,floor) || !l.getWorldBorder().isWithinBounds(cell) || !l.getBlockState(cell).isAir() || !l.getFluidState(cell).isEmpty() || (flower?!soil(l,floor):!walkable(l,cell))) {tell(p,"bad_ground");return false;}
            move(Vec3.atBottomCenterOf(cell).add(0,.22,0));landed=age;
            puff(l,ParticleTypes.COMPOSTER,pos,6,.16); return true;
        }
        int ticks=age-landed;
        if(flower) {
            if(!soil(l,cell.below()) || !l.getBlockState(cell).isAir()) return false;
            if(ticks==3) show(Items.PINK_PETALS);
            if(ticks==8) {show(Items.PINK_TULIP);puff(l,ParticleTypes.CHERRY_LEAVES,pos,12,.25);}
            if(ticks%24==0) puff(l,ParticleTypes.CHERRY_LEAVES,pos.add(0,.3,0),2,.14);
            return ticks<120;
        }
        if(ticks>=100 || !walkable(l,cell)) return false;
        if(--cooldown>0 || ticks%5!=0) return true;
        List<Mob> enemies=foes(l,p,pos,6);
        for(var target:enemies) {
            if(Math.abs(target.getY()-pos.y)<1.4 && target.distanceToSqr(pos)<2.25 && clear(l,pos,target.getBoundingBox().getCenter(),p)) {
                puff(l,ParticleTypes.SWEEP_ATTACK,target.position().add(0,.4,0),2,.08); target.hurtServer(l,l.damageSources().mobAttack(p),2); cooldown=15; return true;
            }
        }
        // One bounded flood per decision, shared by all candidates. Prefer the closest reachable enemy.
        if(enemies.isEmpty()) return true;
        Map<BlockPos,BlockPos> parents=new HashMap<>();ArrayDeque<BlockPos> open=new ArrayDeque<>(); parents.put(cell,cell);open.add(cell);
        while(!open.isEmpty() && parents.size()<120) {
            var a=open.remove(); for(var dir:Direction.Plane.HORIZONTAL) {
                var n=a.relative(dir); if(parents.containsKey(n) || cell.distManhattan(n)>7 || !walkable(l,n)) continue;
                parents.put(n,a);open.add(n);
            }
        }
        for(Mob enemy:enemies) {
            if(Math.abs(enemy.getY()-cell.getY())>1.25) continue;
            var dest=enemy.blockPosition(); if(!parents.containsKey(dest) || dest.equals(cell)) continue;
            var step=dest;while(!parents.get(step).equals(cell)) step=parents.get(step);
            cell=step;move(Vec3.atBottomCenterOf(cell).add(0,.22,0));puff(l,ParticleTypes.COMPOSTER,pos,2,.08);break;
        }
        return true;
    }
    static boolean walkable(ServerLevel l,BlockPos p) {
        return l.hasChunkAt(p) && l.getWorldBorder().isWithinBounds(p) && l.getBlockState(p).getCollisionShape(l,p).isEmpty() && l.getFluidState(p).isEmpty() && l.getBlockState(p.below()).isFaceSturdy(l,p.below(),Direction.UP);
    }
}
