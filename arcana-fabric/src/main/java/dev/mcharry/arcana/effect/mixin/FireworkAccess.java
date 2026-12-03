package dev.mcharry.arcana.effect.mixin;

import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FireworkRocketEntity.class)
public interface FireworkAccess {
    @Accessor("lifetime") void arcana$lifetime(int ticks);
}
