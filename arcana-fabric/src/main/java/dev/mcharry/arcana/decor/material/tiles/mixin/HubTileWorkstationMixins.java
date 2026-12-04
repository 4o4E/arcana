package dev.mcharry.arcana.decor.material.tiles.mixin;

import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

final class HubTileWorkstationMixins {
    private HubTileWorkstationMixins() {}

    @Mixin(PoiTypes.class)
    static class Lookup {
        @ModifyVariable(method = {"forState", "hasPoi"}, at = @At("HEAD"), argsOnly = true, require = 2)
        private static BlockState arcana$preserveVanillaVillagerWorkstation(BlockState state) {
            return HubMaterialBlockEntities.nativeWorkstationState(state);
        }
    }

    @Mixin(PoiType.class)
    static class Membership {
        @ModifyVariable(method = "is", at = @At("HEAD"), argsOnly = true)
        private BlockState arcana$preserveVanillaVillagerWorkstation(BlockState state) {
            return HubMaterialBlockEntities.nativeWorkstationState(state);
        }
    }
}
