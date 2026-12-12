package dev.mcharry.arcana.client.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.client.ArcanaClient;
import dev.mcharry.arcana.client.effect.PetrifiedView;
import dev.mcharry.arcana.client.effect.PossessionView;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class KeyboardHandlerMixin {
    @Shadow @Final private Minecraft minecraft;

    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void arcana$handleKey(long window, int action, KeyEvent event, CallbackInfo callback) {
        if (window == minecraft.getWindow().handle() && minecraft.gui.screen() == null
                && PetrifiedView.locked(minecraft) && event.key() != InputConstants.KEY_ESCAPE) {
            callback.cancel();
            return;
        }
        if (!PossessionView.blocksActions(minecraft) && ArcanaClient.keyboard(minecraft, window, action, event)) callback.cancel();
    }
}
