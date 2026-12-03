package dev.mcharry.arcana.preview.director.mixin;

import dev.mcharry.arcana.combat.SpellCatalog;
import dev.mcharry.arcana.preview.director.PreviewDirector;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "dev.mcharry.arcana.combat.Combat$Session", remap = false)
abstract class PreviewFinisherTapMixin {
    @Shadow private long clock;

    @Inject(method = "startFinisher", at = @At("RETURN"))
    private void arcanaPreviewObserveReservation(LivingEntity caster, ServerLevel level, SpellCatalog.Spell spell,
                                                 int rank, CallbackInfo ci) {
        PreviewDirector.observeFinisherStart(caster.getUUID(), caster.getId(), level, clock);
    }

    @Inject(method = "launchFinisher", at = @At("RETURN"))
    private void arcanaPreviewObserveProjectile(LivingEntity caster, ServerLevel level, SpellCatalog.Spell spell, int rank,
                                               Vec3 origin, Vec3 direction, CallbackInfo ci) {
        PreviewDirector.observeFinisherLaunch(caster.getUUID(), caster.getId(), level, clock, origin, direction);
    }
}
