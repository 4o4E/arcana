package dev.mcharry.arcana.effect.mixin;

import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.effect.SpellTerrain;
import dev.mcharry.arcana.effect.Petrification;
import dev.mcharry.arcana.effect.SoulAppearance;
import dev.mcharry.arcana.effect.TrackingRefresh;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Server lifecycle and protection hooks that do not have a cancellable Fabric event. */
public final class EffectMixins {
    private EffectMixins() {}

    @Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
    public abstract static class Tracker implements TrackingRefresh {
        @Shadow @Final private Entity entity;
        @Shadow public abstract void removePlayer(ServerPlayer viewer);
        @Shadow public abstract void updatePlayer(ServerPlayer viewer);

        @Inject(method = "updatePlayer", at = @At("HEAD"), cancellable = true)
        private void arcana$hideBody(ServerPlayer viewer, CallbackInfo ci) {
            if (SpellEffects.hideFrom(entity, viewer)) {
                removePlayer(viewer);
                ci.cancel();
            }
        }

        @Override public void arcana$refresh(ServerPlayer viewer) { updatePlayer(viewer); }
    }

    @Mixin(Entity.class)
    public abstract static class EntityState {
        @Inject(method = "shouldBeSaved", at = @At("HEAD"), cancellable = true)
        private void arcana$temporary(CallbackInfoReturnable<Boolean> cir) {
            if (SpellEffects.isProxy((Entity) (Object) this)) cir.setReturnValue(false);
        }

        // All ride paths converge here, including forced rides and interactions run on behalf of the body.
        @Inject(method = "startRiding(Lnet/minecraft/world/entity/Entity;ZZ)Z", at = @At("HEAD"), cancellable = true)
        private void arcana$denyPossessionRide(Entity vehicle, boolean force, boolean sendEvent, CallbackInfoReturnable<Boolean> cir) {
            if ((Object) this instanceof LivingEntity rider && SpellEffects.possessionParticipant(rider)
                    || vehicle instanceof LivingEntity mount && SpellEffects.possessionParticipant(mount)) {
                cir.setReturnValue(false);
            }
        }

        @Inject(method = "move", at = @At("HEAD"), cancellable = true)
        private void arcana$immobilized(MoverType type, Vec3 movement, CallbackInfo ci) {
            if ((Object) this instanceof LivingEntity living && SpellEffects.movementLocked(living)) ci.cancel();
        }
    }

    @Mixin(LivingEntity.class)
    public abstract static class LivingState implements Petrification, SoulAppearance {
        @Unique private static final EntityDataAccessor<Integer> ARCANA_STONE =
                SynchedEntityData.defineId(LivingEntity.class, EntityDataSerializers.INT);
        @Unique private static final EntityDataAccessor<Integer> ARCANA_SOUL =
                SynchedEntityData.defineId(LivingEntity.class, EntityDataSerializers.INT);

        @Inject(method = "defineSynchedData", at = @At("TAIL"))
        private void arcana$defineStoneProgress(SynchedEntityData.Builder builder, CallbackInfo ci) {
            builder.define(ARCANA_STONE, 0);
            builder.define(ARCANA_SOUL, 0);
        }

        @Override public int arcana$stoneProgress() {
            return ((LivingEntity) (Object) this).getEntityData().get(ARCANA_STONE);
        }

        @Override public void arcana$stoneProgress(int progress) {
            ((LivingEntity) (Object) this).getEntityData().set(ARCANA_STONE, progress);
        }

        @Override public int arcana$soulPhase() {
            return ((LivingEntity) (Object) this).getEntityData().get(ARCANA_SOUL);
        }

        @Override public void arcana$soulPhase(int phase) {
            ((LivingEntity) (Object) this).getEntityData().set(ARCANA_SOUL, phase);
        }

        @Inject(method = "isPushable", at = @At("HEAD"), cancellable = true)
        private void arcana$proxyCollision(CallbackInfoReturnable<Boolean> cir) {
            if (SpellEffects.isProxy((LivingEntity) (Object) this)) cir.setReturnValue(false);
        }

        @Inject(method = "hurtServer", at = @At("HEAD"), cancellable = true)
        private void arcana$forwardShellHit(ServerLevel level, DamageSource source, float amount, CallbackInfoReturnable<Boolean> cir) {
            var self = (LivingEntity) (Object) this;
            if (SpellEffects.isProxy(self)) cir.setReturnValue(SpellEffects.redirectProxyDamage(level, self, source, amount));
        }
    }

    @Mixin(Mob.class)
    public abstract static class MobState {
        @Inject(method = "setTarget", at = @At("HEAD"), cancellable = true)
        private void arcana$ignoreTarget(LivingEntity target, CallbackInfo ci) {
            if (target != null && SpellEffects.suppressTarget((Mob) (Object) this)) ci.cancel();
        }

        @Inject(method = "checkDespawn", at = @At("HEAD"), cancellable = true)
        private void arcana$keepProxy(CallbackInfo ci) {
            if (SpellEffects.isProxy((Mob) (Object) this)) ci.cancel();
        }

        @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
        private void arcana$saveOriginalAi(ValueOutput output, CallbackInfo ci) {
            if (SpellEffects.originalAi((Mob) (Object) this)) output.putBoolean("NoAI", false);
        }
    }

    @Mixin(Player.class)
    public abstract static class PlayerState {
        @Inject(method = "attack", at = @At("HEAD"), cancellable = true)
        private void arcana$preventAttack(Entity hit, CallbackInfo ci) {
            if (SpellEffects.actionsLocked((Player) (Object) this)) ci.cancel();
        }
    }

    @Mixin(ServerGamePacketListenerImpl.class)
    public abstract static class PlayerMovement {
        @Shadow public ServerPlayer player;
        @Shadow private Vec3 awaitingPositionFromClient;
        @Shadow public abstract void teleport(double x, double y, double z, float yaw, float pitch);
        @Unique private long arcana$nextMovementCorrection;

        @Inject(method = "handleMovePlayer", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V",
                shift = At.Shift.AFTER), cancellable = true)
        private void arcana$freezeInput(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
            if (!SpellEffects.restrained(player)) return;
            ci.cancel();
            if (awaitingPositionFromClient != null) return;
            float yaw = packet.getYRot(player.getYRot());
            float pitch = packet.getXRot(player.getXRot());
            if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) return;
            var client = new Vec3(packet.getX(player.getX()), packet.getY(player.getY()), packet.getZ(player.getZ()));
            long now = player.level().getGameTime();
            if (now >= arcana$nextMovementCorrection && (client.distanceToSqr(player.position()) > 1e-4
                    || yaw != player.getYRot() || pitch != player.getXRot())) {
                arcana$nextMovementCorrection = now + 4;
                teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
            }
        }

        @Inject(method = {"handleUseItem", "handleUseItemOn", "handleInteract", "handlePlayerAction", "handleAttack", "handlePunch",
                "handlePickItemFromBlock", "handlePickItemFromEntity", "handleContainerButtonClick",
                "handlePlaceRecipe", "handleSetCreativeModeSlot", "handlePlayerAbilities",
                "handlePlayerCommand", "handleSetCarriedItem", "handleContainerClick", "handleMoveVehicle", "handlePlayerInput"},
                at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V",
                    shift = At.Shift.AFTER), cancellable = true)
        private void arcana$preventRestrainedActions(CallbackInfo ci) {
            if (SpellEffects.actionsLocked(player)) ci.cancel();
        }
    }

    @Mixin(FireworkRocketEntity.class)
    public abstract static class HarmlessSignal {
        @Inject(method = "dealExplosionDamage", at = @At("HEAD"), cancellable = true)
        private void arcana$cosmeticExplosion(ServerLevel level, CallbackInfo ci) {
            if (SpellEffects.isProxy((FireworkRocketEntity) (Object) this)) ci.cancel();
        }
    }

    @Mixin(FlowingFluid.class)
    public abstract static class TemporaryFluid {
        @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
        private void arcana$noSourceFlow(ServerLevel level, BlockPos pos, BlockState block, FluidState state, CallbackInfo ci) {
            if (SpellTerrain.temporary(level, pos)) ci.cancel();
        }

        @Inject(method = "spreadTo", at = @At("HEAD"), cancellable = true)
        private void arcana$protectDestination(LevelAccessor level, BlockPos pos, BlockState block, Direction direction, FluidState state, CallbackInfo ci) {
            if (SpellTerrain.temporary(level, pos)) ci.cancel();
        }
    }

    @Mixin(FireBlock.class)
    public abstract static class TemporaryFire {
        @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
        private void arcana$noTemporarySpread(BlockState state, ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
            if (SpellTerrain.temporary(level, pos)) ci.cancel();
        }

        @Inject(method = "checkBurnOut", at = @At("HEAD"), cancellable = true)
        private void arcana$noBurnOfTemporaryBlock(Level level, BlockPos pos, int chance, RandomSource random, int age, CallbackInfo ci) {
            if (SpellTerrain.temporary(level, pos)) ci.cancel();
        }
    }
}
