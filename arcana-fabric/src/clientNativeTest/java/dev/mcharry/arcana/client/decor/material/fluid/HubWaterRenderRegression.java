package dev.mcharry.arcana.client.decor.material.fluid;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;

import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import dev.mcharry.arcana.decor.material.utility.HubMaterialUtilities;
import dev.mcharry.arcana.decor.restored.HubRestoredBlocks;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.Registry;
import net.minecraft.core.dispenser.DispenseItemBehavior;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

/** Native registries and the client model selector, without a world, a graphics context, or mixin launch. */
public final class HubWaterRenderRegression {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var bootstrapped = Bootstrap.class.getDeclaredField("isBootstrapped");
        bootstrapped.setAccessible(true);
        bootstrapped.setBoolean(null, true);
        FireBlock.bootStrap();
        DispenseItemBehavior.bootStrap();

        // Use the production registrations without the Fabric FireBlock hooks in this JVM.
        var extended = HubExtendedBlocks.class.getDeclaredMethod("register", Consumer.class);
        extended.setAccessible(true);
        extended.invoke(null, (Consumer<Block>) block -> {});
        var materials = HubMaterialBlocks.class.getDeclaredMethod("register", BiConsumer.class);
        materials.setAccessible(true);
        materials.invoke(null, (BiConsumer<Block, Block>) (vanilla, variant) -> {});
        var restored = HubRestoredBlocks.class.getDeclaredMethod("registerTrapdoor", Block.class, BlockSetType.class);
        restored.setAccessible(true);
        restored.invoke(null, Blocks.OAK_TRAPDOOR, BlockSetType.OAK);
        HubMaterialUtilities.init();
        HubMaterialFluids.init();

        Block unrelatedArcana = registerUnownedSlab("arcana:hub_material/test_unowned_slab");
        Block foreign = registerUnownedSlab("water_render_fixture:hub_material/oak_slab");
        BuiltInRegistries.bootStrap();
        // The plain JVM lacks the Fabric mixin that populates new block state caches.
        for (var block : BuiltInRegistries.BLOCK) {
            if (!BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals("minecraft")) {
                block.getStateDefinition().getPossibleStates().forEach(BlockState::initCache);
            }
        }

        // Distinct model objects stand in for two baked resource generations without using a GPU.
        var stockWater = model();
        var stockLava = model();
        var themed = model();
        var reloaded = model();
        Map<Fluid, FluidModel> stock = Map.of(Fluids.WATER, stockWater, Fluids.FLOWING_WATER, stockWater,
                Fluids.LAVA, stockLava, Fluids.FLOWING_LAVA, stockLava);
        Map<Fluid, FluidModel> models = new HubWaterRenderAssets.ScopedModels(stock, themed);
        var stockLookup = new FluidStateModelSet(models, stockLava);
        check(models.keySet().equals(stock.keySet()) && models.get(Fluids.WATER) == stockWater
                && models.get(Fluids.FLOWING_WATER) == stockWater && models.get(Fluids.LAVA) == stockLava
                && models.get(Fluids.FLOWING_LAVA) == stockLava, "Only native fluid keys and models are visible to global lookups");

        int wetHosts = 0;
        int wetStates = 0;
        var nativeSource = Fluids.WATER.getSource(false);
        for (var sources : List.of(HubMaterialBlocks.sources(), HubExtendedBlocks.sources(),
                HubRestoredBlocks.sources(), HubMaterialUtilities.sources())) {
            for (var entry : sources.entrySet()) {
                var host = BuiltInRegistries.BLOCK.getOptional(entry.getKey()).orElseThrow();
                var vanilla = entry.getValue();
                int eligible = 0;
                for (var state : host.getStateDefinition().getPossibleStates()) {
                    var fluid = state.getFluidState();
                    var peer = vanilla.withPropertiesOf(state);
                    check(stockLookup.get(fluid) != themed, "Unscoped native lookup selects Arcana at " + state);
                    check(HubWaterRenderAssets.themedModel(models, peer, peer.getFluidState()) == null,
                            "Native counterpart uses Arcana water at " + peer);
                    if (state.hasProperty(WATERLOGGED) && state.getValue(WATERLOGGED)
                            && !(host instanceof SlabBlock && state.getValue(SlabBlock.TYPE) == SlabType.DOUBLE)) {
                        check(fluid == nativeSource && fluid == peer.getFluidState(), "Exact original source FluidState at " + state);
                        check(HubWaterRenderAssets.themedModel(models, state, fluid) == themed, "Missing themed model at " + state);
                        eligible++;
                    } else {
                        check(HubWaterRenderAssets.themedModel(models, state, fluid) == null, "Dry or invalid use at " + state);
                    }
                }
                if (eligible > 0) wetHosts++;
                wetStates += eligible;
            }
        }
        check(wetHosts > 30 && wetStates > wetHosts, "Fixture did not exercise the real wet-host registry families");

        var stillWater = block("arcana:hub_material/water").defaultBlockState();
        for (int level = 0; level < 16; level++) {
            var themedWaterBlock = stillWater.setValue(LiquidBlock.LEVEL, level);
            var nativeWaterBlock = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, level);
            var fluid = themedWaterBlock.getFluidState();
            check(nativeWaterBlock.getFluidState() == fluid, "Literal water native round trip at level " + level);
            check(stockLookup.get(fluid) == stockWater, "Stock water still globally uses native model at level " + level);
            check(HubWaterRenderAssets.themedModel(models, themedWaterBlock, fluid) == themed, "Literal water route at level " + level);
            check(HubWaterRenderAssets.themedModel(models, nativeWaterBlock, fluid) == null, "Vanilla literal water at level " + level);
        }

        var visible = block("arcana:hub_material/oak_stairs").defaultBlockState().setValue(WATERLOGGED, true);
        var pickle = block("arcana:hub_extended/sea_pickle").defaultBlockState().setValue(WATERLOGGED, true);
        var dryStairs = visible.setValue(WATERLOGGED, false);
        for (var stockHost : List.of(Blocks.OAK_STAIRS.defaultBlockState().setValue(WATERLOGGED, true),
                Blocks.KELP.defaultBlockState(), Blocks.KELP_PLANT.defaultBlockState(), Blocks.SEAGRASS.defaultBlockState(),
                Blocks.TALL_SEAGRASS.defaultBlockState(), Blocks.SEA_PICKLE.defaultBlockState().setValue(WATERLOGGED, true),
                unrelatedArcana.defaultBlockState().setValue(WATERLOGGED, true),
                foreign.defaultBlockState().setValue(WATERLOGGED, true))) {
            check(stockHost.getFluidState() == nativeSource && stockLookup.get(nativeSource) == stockWater,
                    "Control really occupies native source water: " + stockHost);
            check(HubWaterRenderAssets.themedModel(models, visible, nativeSource) == themed
                    && HubWaterRenderAssets.themedModel(models, stockHost, nativeSource) == null
                    && HubWaterRenderAssets.themedModel(models, pickle, nativeSource) == themed,
                    "Switches per cell with the same FluidState and no state bleed: " + stockHost);
        }
        check(HubWaterRenderAssets.themedModel(models, dryStairs, nativeSource) == null
                && HubWaterRenderAssets.themedModel(models, visible, Fluids.WATER.getSource(true)) == null
                && HubWaterRenderAssets.themedModel(models, visible, Fluids.WATER.getFlowing(8, true)) == null
                && HubWaterRenderAssets.themedModel(models, visible, Fluids.LAVA.defaultFluidState()) == null
                && HubWaterRenderAssets.themedModel(models, Blocks.LAVA.defaultBlockState(), Fluids.LAVA.defaultFluidState()) == null,
                "Mismatched host fluid, falling water and lava stay outside the private route");
        check(HubWaterRenderAssets.themedModel(stock, visible, nativeSource) == null, "No private model in unscoped generation");
        testRedraw(models, stillWater, visible, pickle, dryStairs);
        var nextModels = new HubWaterRenderAssets.ScopedModels(stock, reloaded);
        check(HubWaterRenderAssets.themedModel(nextModels, visible, nativeSource) == reloaded
                && HubWaterRenderAssets.themedModel(models, visible, nativeSource) == themed, "Reload keeps each private model generation local");
        check(BuiltInRegistries.FLUID.getKey(nativeSource.getType()).equals(Identifier.withDefaultNamespace("water"))
                && BuiltInRegistries.FLUID.getKey(Fluids.WATER.getFlowing(8, true).getType())
                        .equals(Identifier.withDefaultNamespace("flowing_water")), "Fluid tick registry IDs remain native");
        System.out.println("ARCANA_HUB_WATER_RENDER_ROUTE_OK wet_hosts=" + wetHosts + " wet_states=" + wetStates);
    }

    private static void testRedraw(Map<Fluid, FluidModel> models, BlockState literal, BlockState stairs,
            BlockState pickle, BlockState dry) throws Exception {
        var vanilla = Blocks.WATER.defaultBlockState();
        check(literal.getRenderShape() == vanilla.getRenderShape(), "Literal water uses the same native render shape");
        var manager = new ModelManager(null, null, null);
        // 26.3 groups invisible states at 0. Reproduce that native fast path without loading a pack.
        var groups = new Object2IntOpenHashMap<BlockState>();
        groups.defaultReturnValue(-1);
        groups.put(literal, 0);
        groups.put(vanilla, 0);
        var field = ModelManager.class.getDeclaredField("modelGroups");
        field.setAccessible(true);
        field.set(manager, groups);
        check(!manager.requiresRender(vanilla, literal), "Native redraw ignores a same-group themed/stock transition");
        HubWaterRenderAssets.ModelAccess selector = (host, fluid) -> HubWaterRenderAssets.themedModel(models, host, fluid);
        check(HubWaterRenderAssets.changesWaterAppearance(selector, vanilla, literal)
                && HubWaterRenderAssets.changesWaterAppearance(selector, literal, vanilla), "Entering and leaving the private model both redraw");
        check(HubWaterRenderAssets.changesWaterAppearance(selector, stairs, Blocks.KELP.defaultBlockState())
                && !HubWaterRenderAssets.changesWaterAppearance(selector, stairs, pickle)
                && !HubWaterRenderAssets.changesWaterAppearance(selector, vanilla, Blocks.KELP.defaultBlockState())
                && !HubWaterRenderAssets.changesWaterAppearance(selector, stairs, stairs)
                && !HubWaterRenderAssets.changesWaterAppearance(selector, stairs, dry),
                "Only same-fluid changes of model route need an extra redraw");
    }

    private static FluidModel model() {
        return new FluidModel(null, null, null, null, null);
    }

    private static Block block(String id) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.parse(id)).orElseThrow();
    }

    private static Block registerUnownedSlab(String id) {
        var key = ResourceKey.create(Registries.BLOCK, Identifier.parse(id));
        return Registry.register(BuiltInRegistries.BLOCK, key,
                new SlabBlock(Block.Properties.ofFullCopy(Blocks.OAK_SLAB).setId(key)));
    }

    private static void check(boolean result, String description) {
        if (!result) throw new AssertionError(description);
    }
}
