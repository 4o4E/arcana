package dev.mcharry.arcana.client.mixin;

import dev.mcharry.arcana.client.ArcanaClient;
import dev.mcharry.arcana.client.effect.PossessionView;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.player.LocalPlayer;
import dev.mcharry.arcana.client.effect.PetrifiedView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;

    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void arcana$handleButton(long window, MouseButtonInfo button, int action, CallbackInfo callback) {
        if (arcana$locked(window)) { callback.cancel(); return; }
        if (!PossessionView.blocksActions(minecraft) && ArcanaClient.mouse(minecraft, window, action, button)) callback.cancel();
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void arcana$handleScroll(long window, double horizontal, double vertical, CallbackInfo callback) {
        if (arcana$locked(window)) { callback.cancel(); return; }
        if (window == minecraft.getWindow().handle() && minecraft.gui.screen() == null && PossessionView.blocksActions(minecraft)) { callback.cancel(); return; }
        if (ArcanaClient.scroll(minecraft, window, vertical)) callback.cancel();
    }

    @Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
    private void arcana$preventStoneTurning(double time, CallbackInfo callback) {
        if (!PetrifiedView.locked(minecraft) && !PossessionView.targetLocked(minecraft)) return;
        accumulatedDX = 0;
        accumulatedDY = 0;
        callback.cancel();
    }

    @WrapOperation(method = "turnPlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V"))
    private void arcana$turnPossessedBody(LocalPlayer player, double x, double y, Operation<Void> original) {
        if (!PossessionView.turn(x, y)) original.call(player, x, y);
    }

    private boolean arcana$locked(long window) {
        return window == minecraft.getWindow().handle() && minecraft.gui.screen() == null && PetrifiedView.locked(minecraft);
    }
}
