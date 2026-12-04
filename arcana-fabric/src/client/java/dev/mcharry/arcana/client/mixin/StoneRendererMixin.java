package dev.mcharry.arcana.client.mixin;

import dev.mcharry.arcana.client.StoneAppearance;
import dev.mcharry.arcana.client.StoneTextures;
import dev.mcharry.arcana.effect.SpellEffects;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntityRenderState.class)
abstract class StoneRenderStateMixin implements StoneAppearance {
    @Unique private boolean arcana$stone;
    @Override public boolean arcana$stoneAppearance() { return arcana$stone; }
    @Override public void arcana$stoneAppearance(boolean enabled) { arcana$stone = enabled; }
}

@Mixin(LivingEntityRenderer.class)
abstract class StoneRendererMixin<S extends LivingEntityRenderState> {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
            at = @At("RETURN"))
    private void arcana$saveAppearance(LivingEntity entity, S state, float partialTick, CallbackInfo ci) {
        ((StoneAppearance) state).arcana$stoneAppearance(SpellEffects.hasStoneAppearance(entity));
    }

    @Redirect(method = "getRenderType", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;getTextureLocation(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)Lnet/minecraft/resources/Identifier;"))
    private Identifier arcana$stoneTexture(LivingEntityRenderer<?, S, ?> renderer, S state) {
        var original = renderer.getTextureLocation(state);
        return ((StoneAppearance) state).arcana$stoneAppearance() ? StoneTextures.apply(original) : original;
    }
}
