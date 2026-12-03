package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.book.BookNet;
import dev.mcharry.arcana.preview.director.PreviewDirector;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BookNet.class, remap = false)
abstract class PreviewBookEquipTapMixin {
    @Inject(method = "equip", at = @At("HEAD"))
    private static void arcanaPreviewObserveRequest(ServerPlayer player, BookNet.Equip request, CallbackInfo ci) {
        PreviewDirector.observeBookEquip(player.getUUID(), request);
    }
}
