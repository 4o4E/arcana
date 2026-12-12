package dev.mcharry.arcana.beast.vale;

import dev.mcharry.arcana.effect.SpellEffects;
import java.util.UUID;
import net.minecraft.core.*;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;

/** A reusable scenario token. A map summon or a creative placement can never refund a kit. */
public final class ValeBoulder extends Entity {
    private BlockPos origin;
    private UUID owner;
    private boolean paid;
    public ValeBoulder(EntityType<? extends ValeBoulder> t, Level w) { super(t,w); }
    @Override public boolean canUsePortal(boolean passengers) { return false; }
    @Override public boolean canBeCollidedWith(Entity other) { return true; }
    @Override public boolean isPickable() { return isAlive(); }
    @Override public boolean hurtServer(ServerLevel w, DamageSource source, float amount) { return false; }
    @Override public void tick() { super.tick(); if(origin==null) origin=blockPosition().immutable(); }

    static InteractionResult deploy(UseOnContext context) {
        Player p=context.getPlayer();
        if (p==null || context.getClickedFace()!=Direction.UP || !p.mayBuild() || p.isSpectator()) return InteractionResult.FAIL;
        if (!(context.getLevel() instanceof ServerLevel w)) return InteractionResult.SUCCESS;
        BlockPos floor=context.getClickedPos(), pos=floor.above();
        var stack=context.getItemInHand();
        if (!stack.is(ValeBeasts.BOULDER_KIT) || !p.isAlive() || SpellEffects.restrained(p) || !w.hasChunkAt(pos)
                || !p.isWithinBlockInteractionRange(floor,0) || !p.mayInteract(w,floor) || !p.mayInteract(w,pos)
                || !p.mayUseItemAt(pos,Direction.UP,stack)) return InteractionResult.FAIL;
        var stone=new ValeBoulder(ValeBeasts.BOULDER,w);
        stone.setPos(Vec3.atBottomCenterOf(pos)); stone.origin=pos.immutable(); stone.owner=p.getUUID(); stone.paid=!p.hasInfiniteMaterials();
        if (!ValeBeast.clear(w,stone,stone.getBoundingBox(),floor.getY()) || !w.noCollision(stone,stone.getBoundingBox()) || !w.addFreshEntity(stone)) {
            ValeBeast.hint(p,"blocked"); return InteractionResult.FAIL;
        }
        stack.consume(1,p); ValeBeast.hint(p,"graphorn_deployed"); return InteractionResult.SUCCESS;
    }
    @Override public InteractionResult interact(Player p, InteractionHand hand, Vec3 hit) {
        if (!p.isShiftKeyDown() || !p.getItemInHand(hand).isEmpty()) return InteractionResult.PASS;
        if (!(level() instanceof ServerLevel w)) return InteractionResult.SUCCESS;
        if (!isAlive() || !p.getUUID().equals(owner) || !p.mayBuild() || !p.isAlive() || p.isSpectator() || SpellEffects.restrained(p)
                || !p.mayInteract(w,blockPosition()) || !p.isWithinEntityInteractionRange(this,0) || !p.hasLineOfSight(this)) return InteractionResult.FAIL;
        discard();
        if (paid) p.setItemInHand(hand,ValeBeasts.BOULDER_KIT.getDefaultInstance());
        return InteractionResult.SUCCESS;
    }
    boolean pushOne(ServerLevel w, Graphorn beast, Direction direction) {
        if(w!=level() || !isAlive() || beast.level()!=w || direction.getAxis().isVertical() || distanceToSqr(beast)>8 || Math.abs(getY()-beast.getY())>.2) return false;
        if(origin==null) origin=blockPosition().immutable();
        Vec3 v=new Vec3(direction.getStepX(),0,direction.getStepZ()), target=position().add(v);
        Vec3 face=position().subtract(beast.position()).multiply(1,0,1).normalize();
        if(face.dot(v)<.78 || Vec3.atBottomCenterOf(origin).distanceToSqr(target)>25 || !beast.local(target,8)) return false;
        if(!ValeBeast.clear(w,this,getBoundingBox().expandTowards(v),blockPosition().getY()-1)) return false;
        if(beast.getFirstPassenger() instanceof Player rider && (!rider.mayInteract(w,blockPosition()) || !rider.mayInteract(w,BlockPos.containing(target)))) return false;
        setPos(target); return true;
    }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) {}
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        if(origin!=null)out.store("ValeStoneOrigin",BlockPos.CODEC,origin);
        if(owner!=null) {out.store("ValeStoneOwner",UUIDUtil.CODEC,owner); out.putBoolean("ValeStonePaid",paid);}
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        origin=in.read("ValeStoneOrigin",BlockPos.CODEC).orElse(null);
        owner=in.read("ValeStoneOwner",UUIDUtil.CODEC).orElse(null); paid=in.getBooleanOr("ValeStonePaid",false);
    }
}
