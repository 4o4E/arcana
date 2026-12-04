package dev.mcharry.arcana.decor.material.fluid.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.SeagrassBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

final class HubWaterPlantMixins {
    private HubWaterPlantMixins() {}

    @Mixin(KelpBlock.class)
    static abstract class Kelp {
        // Placement already checks FluidTags.WATER; this is kelp's pure water check when growing upward.
        @ModifyReturnValue(method = "canGrowInto", at = @At("RETURN"), require = 1, allow = 1)
        private boolean arcana$growIntoThemedWater(boolean allowed, BlockState target) {
            return allowed || HubMaterialFluids.isWater(target);
        }
    }

    @Mixin(SeagrassBlock.class)
    static abstract class Seagrass {
        @ModifyReturnValue(method = "isValidBonemealTarget", at = @At("RETURN"), require = 1, allow = 1)
        private boolean arcana$growIntoThemedWater(boolean allowed, LevelReader level, BlockPos pos) {
            return allowed || HubMaterialFluids.isWater(level.getBlockState(pos.above()));
        }
    }
}
