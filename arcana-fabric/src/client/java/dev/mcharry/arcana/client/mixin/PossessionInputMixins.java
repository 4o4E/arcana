package dev.mcharry.arcana.client.mixin;

import dev.mcharry.arcana.client.effect.PossessionView;
import dev.mcharry.arcana.net.PossessionNet.Control;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

public final class PossessionInputMixins {
    private PossessionInputMixins() {}

    @Mixin(KeyboardInput.class)
    static abstract class Movement extends ClientInput {
        @Inject(method = "tick", at = @At("RETURN"))
        private void arcana$lockBody(CallbackInfo ci) {
            if (PossessionView.blocksActions(Minecraft.getInstance())) {
                keyPresses = Input.EMPTY;
                moveVector = Vec2.ZERO;
            }
        }
    }

    @Mixin(Camera.class)
    static abstract class Aim {
        @Shadow protected abstract void setRotation(float yaw, float pitch);
        @Shadow public abstract boolean isDetached();
        @Shadow public abstract net.minecraft.world.entity.Entity entity();

        @Inject(method = "alignWithEntity", at = @At("TAIL"))
        private void arcana$aim(float partialTick, CallbackInfo ci) {
            // Server rotation packets interpolate several ticks behind the mouse.
            if (!isDetached() && PossessionView.aimingAt(entity())) {
                setRotation(PossessionView.yaw(), PossessionView.pitch());
            }
        }
    }

    @Mixin(Minecraft.class)
    static abstract class Actions {
        @Inject(method = "handleKeybinds", at = @At("HEAD"))
        private void arcana$lockInventory(CallbackInfo ci) {
            var client = (Minecraft) (Object) this;
            if (!PossessionView.blocksActions(client)) return;
            var keys = client.options;
            for (KeyMapping slot : keys.keyHotbarSlots) while (slot.consumeClick()) {}
            while (keys.keyDrop.consumeClick()) {}
            while (keys.keyInventory.consumeClick()) {}
            while (keys.keySwapOffhand.consumeClick()) {}
            while (keys.keyPickItem.consumeClick()) {}
            if (PossessionView.targetLocked(client)) while (keys.keyChat.consumeClick()) {}
        }

        @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
        private void arcana$lockAttack(CallbackInfoReturnable<Boolean> cir) {
            if (PossessionView.blocksActions((Minecraft) (Object) this)) {
                PossessionView.click(Control.ATTACK);
                cir.setReturnValue(false);
            }
        }

        @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
        private void arcana$lockUse(CallbackInfo ci) {
            if (PossessionView.blocksActions((Minecraft) (Object) this)) {
                PossessionView.click(Control.USE);
                ci.cancel();
            }
        }

        @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
        private void arcana$lockActions(CallbackInfo ci) {
            if (PossessionView.blocksActions((Minecraft) (Object) this)) ci.cancel();
        }
    }
}
