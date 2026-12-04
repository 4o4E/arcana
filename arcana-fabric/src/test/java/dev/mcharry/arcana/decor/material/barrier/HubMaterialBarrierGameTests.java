package dev.mcharry.arcana.decor.material.barrier;

import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BarrierBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

public final class HubMaterialBarrierGameTests {
    private static final BlockPos POS = new BlockPos(2, 2, 2);

    @GameTest
    public void exactInvisibleNativeBarrierAndStateCodec(GameTestHelper test) {
        var level = test.getLevel();
        var at = test.absolutePos(POS);
        var barrier = barrier();
        var vanilla = Blocks.BARRIER;
        test.assertValueEqual(HubMaterialBarrier.sources(), Map.of(HubMaterialBarrier.ID, vanilla), "Dedicated barrier scope");
        test.assertTrue(barrier != vanilla && barrier.getClass() == BarrierBlock.class, "Exact independent native barrier class");
        test.assertTrue(barrier.asItem() != Items.BARRIER && barrier.asItem().getClass() == Items.BARRIER.getClass(), "Native BlockItem class");
        test.assertValueEqual(HubMaterialBarrier.items(), List.of(barrier.asItem()), "Exactly one dedicated barrier item");
        test.assertValueEqual(barrier.asItem().getDefaultInstance().get(DataComponents.RARITY),
            Items.BARRIER.getDefaultInstance().get(DataComponents.RARITY), "Native EPIC item rarity");
        test.assertValueEqual(barrier.getLootTable(), vanilla.getLootTable(), "No invented drop table");
        test.assertValueEqual(barrier.getExplosionResistance(), vanilla.getExplosionResistance(), "Native blast resistance");
        test.assertValueEqual(barrier.getStateDefinition().getPossibleStates().size(), 2, "Both native waterlogged states");
        test.assertFalse(barrier.defaultBlockState().getValue(BarrierBlock.WATERLOGGED), "Native dry default");
        for (boolean wet : List.of(false, true)) {
            var from = vanilla.defaultBlockState().setValue(BarrierBlock.WATERLOGGED, wet);
            var to = barrier.defaultBlockState().setValue(BarrierBlock.WATERLOGGED, wet);
            test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE,
                BlockState.CODEC.encodeStart(NbtOps.INSTANCE, to).getOrThrow()).getOrThrow(), to, "Native codec: " + to);
            test.assertValueEqual(to.getRenderShape(), RenderShape.INVISIBLE, "Barrier block itself remains invisible: " + to);
            test.assertFalse(to.shouldSpawnTerrainParticles(), "No terrain particles: " + to);
            test.assertValueEqual(to.propagatesSkylightDown(), from.propagatesSkylightDown(), "Native skylight: " + to);
            test.assertValueEqual(to.getLightDampening(), from.getLightDampening(), "Native light damping: " + to);
            test.assertValueEqual(to.getDestroySpeed(level, at), from.getDestroySpeed(level, at), "Native hardness: " + to);
            test.assertValueEqual(to.getFluidState(), from.getFluidState(), "Native water: " + to);
            test.assertValueEqual(to.getPistonPushReaction(), from.getPistonPushReaction(), "Native immovability: " + to);
            test.assertFalse(Shapes.joinIsNotEmpty(to.getCollisionShape(level, at), from.getCollisionShape(level, at),
                BooleanOp.NOT_SAME), "Native solid collision: " + to);
            for (var tag : List.of(BlockTags.WITHER_IMMUNE, BlockTags.DRAGON_IMMUNE, BlockTags.IMPERMEABLE,
                    BlockTags.CANNOT_SUPPORT_SNOW_LAYER, BlockTags.BLOCKS_MOTION_NO_LEAVES, BlockTags.BLOCKS_WIND_CHARGE_EXPLOSIONS)) {
                test.assertTrue(to.is(tag) && from.is(tag), "Native barrier tag: " + tag);
            }
            for (var type : Heightmap.Types.values()) {
                test.assertValueEqual(type.isOpaque().test(to), type.isOpaque().test(from), "Native heightmap: " + type);
            }
        }
        test.succeed();
    }

    @GameTest
    public void barrierDoesNotConnectAndKeepsCreativeWaterRules(GameTestHelper test) {
        var level = test.getLevel();
        var at = test.absolutePos(POS.east());
        var barrier = barrier();
        var dry = barrier.defaultBlockState();
        test.assertTrue(Block.isExceptionForConnection(dry), "Targeted vanilla barrier connection exception");
        for (var connector : List.of(Blocks.OAK_FENCE, Blocks.IRON_BARS, Blocks.COBBLESTONE_WALL)) {
            test.setBlock(POS, connector);
            test.setBlock(POS.east(), Blocks.STONE);
            var attached = test.getBlockState(POS);
            test.setBlock(POS.east(), Blocks.BARRIER);
            var vanilla = test.getBlockState(POS);
            test.assertTrue(vanilla != attached, "Actual connection changes between stone and vanilla barrier: " + connector);
            test.setBlock(POS.east(), barrier);
            test.assertValueEqual(test.getBlockState(POS), vanilla, "Arcana barrier must not add a connection: " + connector);
        }
        var survival = test.makeMockPlayer(GameType.SURVIVAL);
        var creative = test.makeMockPlayer(GameType.CREATIVE);
        test.assertFalse(barrier.canPlaceLiquid(survival, level, at, dry, Fluids.WATER), "No survival waterlogging");
        test.assertTrue(barrier.canPlaceLiquid(creative, level, at, dry, Fluids.WATER), "Creative may waterlog");
        test.assertTrue(barrier.placeLiquid(level, at, dry, Fluids.WATER.getSource(false)), "Native water placement");
        var wet = dry.setValue(BarrierBlock.WATERLOGGED, true);
        test.assertValueEqual(level.getBlockState(at), wet, "Waterlogging retains the real Arcana barrier");
        test.assertTrue(level.getFluidTicks().hasScheduledTick(at, Fluids.WATER), "Native water tick scheduled");
        test.assertTrue(barrier.pickupBlock(survival, level, at, wet).isEmpty(), "No survival pickup");
        test.assertValueEqual(level.getBlockState(at), wet, "Denied pickup does not modify the state");
        test.assertTrue(barrier.pickupBlock(creative, level, at, wet).is(Items.WATER_BUCKET), "Creative pickup uses native bucket");
        test.assertValueEqual(level.getBlockState(at), dry, "Creative pickup restores dry Arcana barrier");
        test.succeed();
    }

    private static BarrierBlock barrier() {
        return (BarrierBlock) BuiltInRegistries.BLOCK.getOptional(HubMaterialBarrier.ID).orElseThrow();
    }
}
