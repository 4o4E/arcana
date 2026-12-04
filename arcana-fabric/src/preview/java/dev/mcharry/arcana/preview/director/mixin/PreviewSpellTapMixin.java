package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.preview.director.SpellTakes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Observe the real release's results without supplying their values. */
@Mixin(SpellEffects.class)
abstract class PreviewSpellTapMixin {
    @Inject(method = "apply(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;Ljava/lang/String;ILnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/phys/Vec3;)V", at = @At("TAIL"))
    private static void observeApply(ServerLevel level, LivingEntity caster, String id, int rank,
                                     LivingEntity target, Vec3 point, CallbackInfo ci) {
        SpellTakes.observeApply(caster, id, target);
    }

    @Inject(method = "damage", at = @At("RETURN"))
    private static void observeDamage(ServerLevel level, LivingEntity caster, LivingEntity target, double damage,
                                      CallbackInfoReturnable<Boolean> ci) {
        if (ci.getReturnValue()) SpellTakes.observeBasicDamage(caster, target);
    }

    @Inject(method = "tell", at = @At("HEAD"))
    private static void observeTell(LivingEntity recipient, String text, CallbackInfo ci) {
        SpellTakes.observeTell(recipient, text);
    }

    @Inject(method = "blocked", at = @At("RETURN"))
    private static void observeShield(ServerLevel level, LivingEntity target, LivingEntity caster, String id,
                                      CallbackInfoReturnable<Boolean> ci) {
        if (ci.getReturnValue()) SpellTakes.observeShield(target);
    }

    @Inject(method = "dust", at = @At("HEAD"))
    private static void observeDust(ServerLevel level, Vec3 pos, int color, float size, int count,
                                    double spread, CallbackInfo ci) {
        SpellTakes.observeParticles(pos);
    }
}
