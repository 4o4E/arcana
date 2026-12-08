package dev.mcharry.arcana.item;

import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import dev.mcharry.arcana.decor.furniture.HubFurnitureBlocks;
import dev.mcharry.arcana.decor.material.HubMaterialBlocks;
import dev.mcharry.arcana.decor.material.circuit.HubMaterialCircuits;
import dev.mcharry.arcana.decor.material.fixture.HubMaterialFixtures;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPlants;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPots;
import dev.mcharry.arcana.decor.material.sample.HubMaterialSamples;
import dev.mcharry.arcana.decor.material.sapling.HubMaterialSaplings;
import dev.mcharry.arcana.decor.material.surface.HubMaterialSurfaces;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import dev.mcharry.arcana.decor.material.utility.HubMaterialUtilities;
import dev.mcharry.arcana.decor.physical.HubPhysicalDecorations;
import dev.mcharry.arcana.decor.restored.HubRestoredBlocks;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

final class ArcanaDecorations {
    private ArcanaDecorations() {}

    static void init() {
        List<Item> items = new ArrayList<>();
        ItemCatalog.read("decorations", row -> {
            String id = row[0];
            var key = ResourceKey.create(Registries.BLOCK, ArcanaItems.id(id));
            VoxelShape outline = shape(row[2]);
            VoxelShape collision = shape(row[3]);
            var blockProperties = BlockBehaviour.Properties.of().setId(key).strength(1.0F)
                    .sound(row[1].equals("wood") ? SoundType.WOOD : SoundType.STONE)
                    .noOcclusion().pushReaction(PushReaction.IMMOVEABLE);
            if (collision.isEmpty()) blockProperties.noCollision();
            Block furniture = HubFurnitureBlocks.createAnchor(id, blockProperties, collision);
            Block block = Registry.register(BuiltInRegistries.BLOCK, key, furniture != null ? furniture
                    : new DecorBlock(blockProperties, outline, collision, row[1].equals("wall")));
            var itemProperties = new Item.Properties().useBlockDescriptionPrefix();
            items.add(id.equals("broom_rack")
                    ? ArcanaItems.register(id, p -> new BlockItem(block, p), itemProperties)
                    : ArcanaItems.registerItem(id, p -> HubFurnitureBlocks.createItem(block, p), itemProperties));
        });
        var key = ResourceKey.create(Registries.CREATIVE_MODE_TAB, ArcanaItems.id("decorations"));
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, key, FabricCreativeModeTab.builder()
                .title(Component.translatable("itemGroup.arcana.decorations"))
                .icon(() -> BuiltInRegistries.ITEM.getValue(ArcanaItems.id("decor/chair")).getDefaultInstance())
                .displayItems((parameters, output) -> {
                    items.forEach(output::accept);
                    HubPhysicalDecorations.items().forEach(output::accept);
                    HubRestoredBlocks.items().forEach(output::accept);
                    HubExtendedBlocks.items().forEach(output::accept);
                    HubMaterialBlocks.items().forEach(output::accept);
                    HubMaterialBlockEntities.items().forEach(output::accept);
                    HubMaterialSurfaces.items().forEach(output::accept);
                    HubMaterialCircuits.items().forEach(output::accept);
                    HubMaterialFixtures.items().forEach(output::accept);
                    HubMaterialPlants.items().forEach(output::accept);
                    output.accept(HubMaterialPots.item());
                    HubMaterialSamples.items().forEach(output::accept);
                    output.accept(HubMaterialSamples.patternedRedBanner(parameters.holders()));
                    HubMaterialSaplings.items().forEach(output::accept);
                    HubMaterialUtilities.items().forEach(output::accept);
                    HubMaterialFluids.items().forEach(output::accept);
                })
                .build());
    }

    private static VoxelShape shape(String text) {
        if (text.isEmpty()) return Shapes.empty();
        List<VoxelShape> shapes = new ArrayList<>();
        for (String box : text.split(";")) {
            String[] fields = box.split(",");
            if (fields.length != 6) throw new IllegalArgumentException("Invalid Arcana decor box " + box);
            double[] bounds = new double[6];
            for (int i = 0; i < bounds.length; i++) bounds[i] = Double.parseDouble(fields[i]) / 16.0;
            shapes.add(Shapes.box(bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5]));
        }
        return Shapes.or(Shapes.empty(), shapes.toArray(VoxelShape[]::new));
    }

    private static final class DecorBlock extends HorizontalDirectionalBlock {
        private final Map<Direction, VoxelShape> outlines;
        private final Map<Direction, VoxelShape> collisions;
        private final boolean wall;

        DecorBlock(Properties properties, VoxelShape outline, VoxelShape collision, boolean wall) {
            super(properties);
            this.outlines = Shapes.rotateHorizontal(outline);
            this.collisions = Shapes.rotateHorizontal(collision);
            this.wall = wall;
            registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
        }

        @Override
        protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            builder.add(FACING);
        }

        @Override
        public BlockState getStateForPlacement(BlockPlaceContext context) {
            Direction side = context.getClickedFace();
            Direction front = wall && side.getAxis().isHorizontal() ? side : context.getHorizontalDirection().getOpposite();
            return defaultBlockState().setValue(FACING, front);
        }

        @Override
        protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
            return outlines.get(state.getValue(FACING));
        }

        @Override
        protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
            return collisions.get(state.getValue(FACING));
        }
    }
}
