package dev.mcharry.arcana.beast.wood;

import dev.mcharry.arcana.effect.SpellEffects;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;
import java.util.UUID;

public abstract class WoodBeast extends PathfinderMob {
    private static final EntityDataAccessor<Integer> POSE = SynchedEntityData.defineId(WoodBeast.class, EntityDataSerializers.INT);
    protected BlockPos den;
    protected UUID friend;
    WoodBeast(EntityType<? extends WoodBeast> type, Level level) { super(type, level); setPersistenceRequired(); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder builder) { super.defineSynchedData(builder); builder.define(POSE, 0); }
    public final int beastPose() { return entityData.get(POSE); }
    final void pose(int n) { entityData.set(POSE, n); }
    final boolean free() { return isAlive() && !isNoAi() && !SpellEffects.restrained(this) && !SpellEffects.isProxy(this); }
    static void lesson(Player player, String species) {
        if (player instanceof ServerPlayer sp) dev.mcharry.arcana.nature.FieldLessons.complete(sp, species);
    }
    @Override public final boolean canPickUpLoot() { return false; }
    @Override protected final void pickUpItem(ServerLevel level, ItemEntity item) { /* Only Niffler's permission-checked transfer is allowed. */ }
    @Override protected final void customServerAiStep(ServerLevel world) {
        super.customServerAiStep(world);
        if (!free()) return;
        if (den == null) den = blockPosition();
        behave(world);
    }
    protected abstract void behave(ServerLevel world);
    @Override protected final InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (!player.isAlive() || player.isSpectator() || !free() || SpellEffects.restrained(player)) return InteractionResult.FAIL;
        if (!(level() instanceof ServerLevel world)) return InteractionResult.PASS;
        return touch(world, player, hand) ? InteractionResult.SUCCESS : super.mobInteract(player, hand);
    }
    protected abstract boolean touch(ServerLevel world, Player player, InteractionHand hand);
    protected final void walk(BlockPos p, double speed) { getNavigation().moveTo(p.getX()+.5, p.getY(), p.getZ()+.5, speed); }
    protected final boolean near(BlockPos p, double distance) { return p != null && position().distanceToSqr(Vec3.atBottomCenterOf(p)) <= distance*distance; }
    protected final boolean friend(Player player) { return player.getUUID().equals(friend); }
    final void signal(ServerLevel world, ParticleOptions particle, int count) { world.sendParticles(particle, getX(), getY()+getBbHeight()*.7, getZ(), count, .18,.15,.18,.015); }
    final void tell(Player player, String key) { if (player instanceof ServerPlayer sp) sp.sendOverlayMessage(Component.translatable("arcana.wood." + key)); }
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out);
        if (den != null) out.store("WoodDen", BlockPos.CODEC, den);
        if (friend != null) out.store("WoodFriend", UUIDUtil.CODEC, friend);
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in); den = in.read("WoodDen", BlockPos.CODEC).orElse(null); friend = in.read("WoodFriend", UUIDUtil.CODEC).orElse(null);
    }
}
