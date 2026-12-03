package dev.mcharry.arcana.visual.mixin;

import com.mojang.math.Transformation;
import net.minecraft.util.Brightness;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.class)
public interface DisplayAccess {
    @Invoker("setTransformation") void arcana$transform(Transformation transform);
    @Invoker("setTransformationInterpolationDuration") void arcana$blend(int ticks);
    @Invoker("setTransformationInterpolationDelay") void arcana$startBlend(int ticks);
    @Invoker("setPosRotInterpolationDuration") void arcana$movementBlend(int ticks);
    @Invoker("setBillboardConstraints") void arcana$billboard(Display.BillboardConstraints billboard);
    @Invoker("setBrightnessOverride") void arcana$brightness(Brightness brightness);
    @Invoker("setViewRange") void arcana$viewRange(float range);
    @Invoker("setWidth") void arcana$width(float width);
    @Invoker("setHeight") void arcana$height(float height);
}
