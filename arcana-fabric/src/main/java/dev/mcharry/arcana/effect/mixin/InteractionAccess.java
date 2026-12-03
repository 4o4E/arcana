package dev.mcharry.arcana.effect.mixin;

import net.minecraft.world.entity.Interaction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Interaction.class)
public interface InteractionAccess {
    @Invoker("setWidth") void arcana$width(float width);
    @Invoker("setHeight") void arcana$height(float height);
}
