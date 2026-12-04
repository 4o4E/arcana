package dev.mcharry.arcana.client.decor.material.fluid;

import com.google.common.collect.ForwardingMap;
import java.util.Map;
import net.minecraft.client.color.block.BlockTintSources;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.material.Fluid;

public final class HubWaterRenderAssets {
    private static final FluidModel.Unbaked LEGACY_WATER = new FluidModel.Unbaked(
            sprite("water_still"), sprite("water_flow"), sprite("water_overlay"), BlockTintSources.water());

    private HubWaterRenderAssets() {}

    private static Material sprite(String name) {
        return new Material(Identifier.fromNamespaceAndPath("arcana", "block/hub_material_fluid/" + name));
    }

    public static Map<Fluid, FluidModel> attach(Map<Fluid, FluidModel> nativeModels, MaterialBaker baker) {
        return new ScopedModels(nativeModels, LEGACY_WATER.bake(baker, () -> "Arcana Hub water"));
    }

    public static FluidModel themedModel(Map<Fluid, FluidModel> models) {
        return models instanceof ScopedModels scoped ? scoped.themedWater : null;
    }

    public interface ModelAccess {
        FluidModel arcana$themedWaterModel();
    }

    // Keep the extra model with the same resource generation, without replacing or adding a native Fluid key.
    private static final class ScopedModels extends ForwardingMap<Fluid, FluidModel> {
        private final Map<Fluid, FluidModel> nativeModels;
        private final FluidModel themedWater;

        private ScopedModels(Map<Fluid, FluidModel> nativeModels, FluidModel themedWater) {
            this.nativeModels = nativeModels;
            this.themedWater = themedWater;
        }

        @Override
        protected Map<Fluid, FluidModel> delegate() {
            return nativeModels;
        }
    }
}
