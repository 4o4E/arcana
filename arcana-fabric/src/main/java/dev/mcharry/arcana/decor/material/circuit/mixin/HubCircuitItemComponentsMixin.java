package dev.mcharry.arcana.decor.material.circuit.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.mcharry.arcana.decor.material.circuit.HubMaterialCircuits;
import java.util.Map;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(DataComponentInitializers.class)
abstract class HubCircuitItemComponentsMixin {
    @ModifyExpressionValue(method = "build", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/core/component/DataComponentInitializers;runInitializers(Lnet/minecraft/core/HolderLookup$Provider;)Ljava/util/Map;"))
    private Map<ResourceKey<?>, DataComponentMap.Builder> arcana$copyNativeCircuitComponents(
            Map<ResourceKey<?>, DataComponentMap.Builder> pending) {
        if ((Object) this == BuiltInRegistries.DATA_COMPONENT_INITIALIZERS) HubMaterialCircuits.copyNativeItemComponents(pending);
        return pending;
    }
}
