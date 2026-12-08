package dev.mcharry.arcana.client.decor.material.fluid;

import com.google.common.collect.ForwardingMap;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import java.util.Map;
import net.minecraft.client.color.block.BlockTintSources;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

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

    public static FluidModel themedModel(Map<Fluid, FluidModel> models, BlockState host, FluidState fluid) {
        if (!(models instanceof ScopedModels scoped)) return null;
        Fluid type = fluid.getType();
        if ((type != Fluids.WATER && type != Fluids.FLOWING_WATER) || host.getFluidState() != fluid) return null;
        if (HubMaterialFluids.isWater(host) || (fluid == Fluids.WATER.getSource(false) && HubWetHosts.contains(host))) {
            return scoped.themedWater;
        }
        return null;
    }

    public static boolean changesWaterAppearance(ModelAccess models, BlockState before, BlockState after) {
        if (before == after) return false;
        FluidState fluid = before.getFluidState();
        // Vanilla already invalidates the mesh if the native fluid itself changed.
        return fluid == after.getFluidState()
                && models.arcana$themedWaterModel(before, fluid) != models.arcana$themedWaterModel(after, fluid);
    }

    public interface ModelAccess {
        FluidModel arcana$themedWaterModel(BlockState host, FluidState fluid);
    }

    // Keep the extra model with the same resource generation, without replacing or adding a native Fluid key.
    static final class ScopedModels extends ForwardingMap<Fluid, FluidModel> {
        private final Map<Fluid, FluidModel> nativeModels;
        private final FluidModel themedWater;

        ScopedModels(Map<Fluid, FluidModel> nativeModels, FluidModel themedWater) {
            this.nativeModels = nativeModels;
            this.themedWater = themedWater;
        }

        @Override
        protected Map<Fluid, FluidModel> delegate() {
            return nativeModels;
        }
    }
}
