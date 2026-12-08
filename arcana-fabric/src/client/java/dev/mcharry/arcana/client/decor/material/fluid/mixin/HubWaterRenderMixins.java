package dev.mcharry.arcana.client.decor.material.fluid.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcharry.arcana.client.decor.material.fluid.HubWaterRenderAssets;
import java.util.Map;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

final class HubWaterRenderMixins {
    private HubWaterRenderMixins() {}

    @Mixin(ModelManager.class)
    static abstract class Bake {
        @Shadow private FluidStateModelSet fluidStateModelSet;

        @WrapOperation(method = "lambda$loadModels$1", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/renderer/block/FluidStateModelSet;bake(Lnet/minecraft/client/resources/model/sprite/MaterialBaker;)Ljava/util/Map;"),
                require = 1, allow = 1)
        private static Map<Fluid, FluidModel> arcana$attachThemedWater(MaterialBaker baker,
                Operation<Map<Fluid, FluidModel>> nativeBake) {
            return HubWaterRenderAssets.attach(nativeBake.call(baker), baker);
        }

        @ModifyReturnValue(method = "requiresRender", at = @At("RETURN"), require = 1)
        private boolean arcana$redrawWaterAppearanceChange(boolean nativeRedraw, BlockState before, BlockState after) {
            // Invisible block states can share a native model group and the same FluidState (e.g. barriers).
            return nativeRedraw || (fluidStateModelSet instanceof HubWaterRenderAssets.ModelAccess access
                    && HubWaterRenderAssets.changesWaterAppearance(access, before, after));
        }
    }

    @Mixin(FluidStateModelSet.class)
    static abstract class Models implements HubWaterRenderAssets.ModelAccess {
        @Shadow @Final private Map<Fluid, FluidModel> modelByFluid;

        @Override
        public FluidModel arcana$themedWaterModel(BlockState host, FluidState fluid) {
            return HubWaterRenderAssets.themedModel(modelByFluid, host, fluid);
        }
    }

    @Mixin(FluidRenderer.class)
    static abstract class Renderer {
        @WrapOperation(method = "tesselate", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/renderer/block/FluidStateModelSet;get(Lnet/minecraft/world/level/material/FluidState;)Lnet/minecraft/client/renderer/block/FluidModel;"),
                require = 1, allow = 1)
        private FluidModel arcana$selectWaterAppearance(FluidStateModelSet models, FluidState fluid,
                Operation<FluidModel> nativeModel, BlockAndTintGetter level, BlockPos pos,
                FluidRenderer.Output output, BlockState block) {
            // Work only on the cell being meshed. Native fluid arguments, geometry and face culling are unchanged.
            if (models instanceof HubWaterRenderAssets.ModelAccess access) {
                FluidModel themed = access.arcana$themedWaterModel(block, fluid);
                if (themed != null) return themed;
            }
            return nativeModel.call(models, fluid);
        }
    }
}
