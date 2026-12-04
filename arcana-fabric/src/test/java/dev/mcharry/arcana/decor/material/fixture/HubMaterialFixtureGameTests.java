package dev.mcharry.arcana.decor.material.fixture;

import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockItemTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.SpawnUtil;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.WoolCarpetBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

public final class HubMaterialFixtureGameTests {
    private static final BlockPos POS = new BlockPos(2, 2, 2);

    @GameTest
    public void exactNativeStatesShapesItemsAndTags(GameTestHelper test) {
        var entries = HubMaterialFixtures.sources();
        test.assertValueEqual(entries.size(), 19, "Exact occupied fixture block set");
        test.assertValueEqual(HubMaterialFixtures.items().size(), 18, "One item per fixture except shared wall torch");
        test.assertFalse(BuiltInRegistries.BLOCK.containsKey(id("yellow_carpet")), "Unoccupied yellow carpet is excluded");
        var level = test.getLevel();
        var at = test.absolutePos(POS);
        int states = 0;
        for (var entry : entries.entrySet()) {
            var source = entry.getValue();
            var variant = BuiltInRegistries.BLOCK.getValue(entry.getKey());
            var label = entry.getKey().toString();
            test.assertTrue(source != variant && variant.getClass() == source.getClass(), label + " exact native block class");
            test.assertValueEqual(source.withPropertiesOf(variant.defaultBlockState()), source.defaultBlockState(), label + " native default");
            test.assertValueEqual(variant.getStateDefinition().getPossibleStates().size(), source.getStateDefinition().getPossibleStates().size(),
                label + " legal state count");
            var item = variant.asItem();
            test.assertTrue(item != source.asItem() && item.getClass() == source.asItem().getClass(), label + " exact native item class");
            if (source == Blocks.WALL_TORCH) {
                var torch = variant("torch");
                test.assertFalse(BuiltInRegistries.ITEM.containsKey(entry.getKey()), label + " no separate wall item");
                test.assertValueEqual(item, torch.asItem(), label + " shared item");
                test.assertValueEqual(variant.getLootTable(), torch.getLootTable(), label + " shared loot");
                test.assertValueEqual(variant.getDescriptionId(), torch.getDescriptionId(), label + " shared description");
            } else {
                test.assertValueEqual(BuiltInRegistries.ITEM.getKey(item), entry.getKey(), label + " item ID");
                test.assertTrue(HubMaterialFixtures.items().contains(item), label + " inventory registration");
            }
            if (source instanceof WoolCarpetBlock dyed) {
                test.assertValueEqual(((WoolCarpetBlock) variant).getColor(), dyed.getColor(), label + " wool color");
                var stack = new ItemStack(item);
                var original = new ItemStack(source.asItem());
                test.assertTrue(stack.has(DataComponents.EQUIPPABLE) && stack.has(DataComponents.COOKING_FUEL), label + " llama furniture and fuel");
                test.assertValueEqual(stack.get(DataComponents.EQUIPPABLE), original.get(DataComponents.EQUIPPABLE), label + " exact llama equipment");
                test.assertValueEqual(stack.get(DataComponents.COOKING_FUEL), original.get(DataComponents.COOKING_FUEL), label + " exact carpet fuel");
            }
            for (var tag : List.of(ItemTags.WOOL_CARPETS, ItemTags.DAMPENS_VIBRATIONS, BlockItemTags.LANTERNS.item())) {
                test.assertValueEqual(item.builtInRegistryHolder().is(tag), source.asItem().builtInRegistryHolder().is(tag), label + " item tag " + tag);
            }
            for (var nativeState : source.getStateDefinition().getPossibleStates()) {
                var state = variant.withPropertiesOf(nativeState);
                test.assertValueEqual(source.withPropertiesOf(state), nativeState, label + " native properties");
                var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
                test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow(), state, label + " registered state round trip");
                var actualCollision = state.getCollisionShape(level, at);
                test.assertFalse(Shapes.joinIsNotEmpty(nativeState.getCollisionShape(level, at), actualCollision, BooleanOp.NOT_SAME), label + " collision");
                test.assertFalse(Shapes.joinIsNotEmpty(nativeState.getShape(level, at), state.getShape(level, at), BooleanOp.NOT_SAME), label + " outline");
                test.assertValueEqual(actualCollision.isEmpty(), source != Blocks.LANTERN && !(source instanceof WoolCarpetBlock), label + " collidability");
                if (source instanceof WoolCarpetBlock) test.assertValueEqual(actualCollision.bounds().maxY, 1.0 / 16, label + " one-pixel carpet");
                test.assertValueEqual(state.getLightEmission(), nativeState.getLightEmission(), label + " luminance");
                test.assertValueEqual(state.getFluidState(), nativeState.getFluidState(), label + " fluid identity");
                test.assertValueEqual(state.getPistonPushReaction(), nativeState.getPistonPushReaction(), label + " piston reaction");
                for (var tag : List.of(BlockTags.WOOL_CARPETS, BlockTags.WALL_POST_OVERRIDE, BlockTags.WASHED_AWAY_BY_FLUIDS,
                    BlockTags.FALL_DAMAGE_RESETTING, BlockTags.LANTERNS, BlockTags.DAMPENS_VIBRATIONS, BlockTags.COMBINATION_STEP_SOUND_BLOCKS)) {
                    test.assertValueEqual(state.is(tag), nativeState.is(tag), label + " block tag " + tag);
                }
                states++;
            }
        }
        test.assertValueEqual(states, 25, "Exact 26.3 fixture state product");
        test.succeed();
    }

    @GameTest
    public void torchItemPlacesBothFormsAndSharesDrops(GameTestHelper test) {
        var floor = POS;
        var wall = POS.east(2).south();
        var torch = variant("torch");
        var wallTorch = variant("wall_torch");
        var item = torch.asItem();
        test.assertTrue(item instanceof StandingAndWallBlockItem, "Native two-form torch item");
        test.setBlock(floor.below(), Blocks.STONE);
        test.setBlock(wall.west(), Blocks.STONE);
        place(test, item, floor.below(), Direction.UP);
        place(test, item, wall.west(), Direction.EAST);
        test.assertBlockPresent(torch, floor);
        test.assertBlockPresent(wallTorch, wall);
        test.assertBlockProperty(wall, WallTorchBlock.FACING, Direction.EAST);
        assertDrop(test, floor, ItemStack.EMPTY, item);
        assertDrop(test, wall, ItemStack.EMPTY, item);
        test.setBlock(wall.west(), Blocks.AIR);
        test.assertBlockPresent(Blocks.AIR, wall);
        test.assertBlockPresent(torch, floor);
        test.setBlock(floor.below(), Blocks.AIR);
        test.assertBlockPresent(Blocks.AIR, floor);
        test.succeed();
    }

    @GameTest
    public void lanternPlacesStandingAndHangingInWaterAndLosesSupport(GameTestHelper test) {
        var floor = POS;
        var ceiling = POS.east(2);
        var lantern = variant("lantern");
        var level = test.getLevel();
        test.setBlock(floor.below(), Blocks.STONE);
        test.setBlock(ceiling.above(), Blocks.STONE);
        test.setBlock(ceiling, Blocks.WATER);
        place(test, lantern.asItem(), floor.below(), Direction.UP);
        place(test, lantern.asItem(), ceiling.above(), Direction.DOWN);
        test.assertBlockPresent(lantern, floor);
        test.assertBlockProperty(floor, LanternBlock.HANGING, false);
        test.assertBlockProperty(floor, LanternBlock.WATERLOGGED, false);
        test.assertBlockPresent(lantern, ceiling);
        test.assertBlockProperty(ceiling, LanternBlock.HANGING, true);
        test.assertBlockProperty(ceiling, LanternBlock.WATERLOGGED, true);
        var water = level.getFluidState(test.absolutePos(ceiling));
        test.assertTrue(water.is(Fluids.WATER) && water.isSource(), "Native vanilla source water inside wet lantern");
        test.setBlock(ceiling.west(), Blocks.STONE);
        test.assertTrue(level.getFluidTicks().hasScheduledTick(test.absolutePos(ceiling), Fluids.WATER), "Wet lantern schedules native water updates");
        test.setBlock(ceiling.above(), Blocks.AIR);
        test.setBlock(floor.below(), Blocks.AIR);
        test.assertFalse(test.getBlockState(ceiling).is(lantern), "Wet lantern loses ceiling support");
        test.assertBlockPresent(Blocks.AIR, floor);
        test.succeed();
    }

    @GameTest
    public void carpetNeedsNativeSupportAndCobwebRetainsToolAndEntityBehavior(GameTestHelper test) {
        var carpet = variant("gray_carpet");
        var web = variant("cobweb");
        var webPos = POS.east(2).south();
        var level = test.getLevel();
        var at = test.absolutePos(webPos);
        test.setBlock(POS.below(), Blocks.STONE);
        place(test, carpet.asItem(), POS.below(), Direction.UP);
        test.assertBlockPresent(carpet, POS);
        assertDrop(test, POS, ItemStack.EMPTY, carpet.asItem());
        test.setBlock(POS.below(), Blocks.AIR);
        test.assertBlockPresent(Blocks.AIR, POS);
        test.setBlock(webPos.below(), Blocks.STONE);
        place(test, web.asItem(), webPos.below(), Direction.UP);
        test.setBlock(webPos.below(), Blocks.AIR);
        test.assertBlockPresent(web, webPos);
        var state = test.getBlockState(webPos);
        var vanilla = Blocks.COBWEB.defaultBlockState();
        for (var item : List.of(Items.SHEARS, Items.IRON_SWORD, Items.IRON_PICKAXE)) {
            var tool = new ItemStack(item);
            test.assertValueEqual(tool.getDestroySpeed(state), tool.getDestroySpeed(vanilla), item + " native cobweb mining speed");
            test.assertValueEqual(tool.isCorrectToolForDrops(state), tool.isCorrectToolForDrops(vanilla), item + " native cobweb tool correctness");
        }
        assertDrop(test, webPos, new ItemStack(Items.SHEARS), web.asItem());
        assertDrop(test, webPos, new ItemStack(Items.IRON_SWORD), Items.STRING);
        test.assertFalse(SpawnUtil.Strategy.LEGACY_IRON_GOLEM.canSpawnOn(level, at, state, at.above(), Blocks.AIR.defaultBlockState()),
            "Legacy golem spawning excludes variant just like native cobweb");
        var pig = test.spawnWithNoFreeWill(EntityTypes.PIG, webPos);
        state.entityInside(level, at, pig, InsideBlockEffectApplier.NOOP, false);
        double x = pig.getX();
        pig.move(MoverType.SELF, new Vec3(.4, 0, 0));
        test.assertTrue(Math.abs(pig.getX() - x - .1) < 1e-6, "Cobweb slows a normal mob to one-quarter horizontal speed");
        pig.discard();
        var spider = test.spawnWithNoFreeWill(EntityTypes.SPIDER, webPos);
        state.entityInside(level, at, spider, InsideBlockEffectApplier.NOOP, false);
        x = spider.getX();
        spider.move(MoverType.SELF, new Vec3(.4, 0, 0));
        test.assertTrue(Math.abs(spider.getX() - x - .4) < 1e-6, "Spider remains immune to fixture cobweb slowdown");
        test.succeed();
    }

    private static void assertDrop(GameTestHelper test, BlockPos pos, ItemStack tool, Item expected) {
        var drops = Block.getDrops(test.getBlockState(pos), test.getLevel(), test.absolutePos(pos), null, null, tool);
        test.assertValueEqual(drops.size(), 1, "One drop stack at " + pos);
        test.assertTrue(drops.getFirst().is(expected) && drops.getFirst().getCount() == 1, "Drops exactly one " + expected + " at " + pos);
    }

    private static void place(GameTestHelper test, Item item, BlockPos support, Direction face) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        if (face == Direction.UP) player.setXRot(85);
        else if (face == Direction.DOWN) player.setXRot(-85);
        else player.setYRot(face.getOpposite().toYRot());
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item));
        var at = test.absolutePos(support);
        var hit = new BlockHitResult(Vec3.atCenterOf(at).add(face.getStepX() * .5, face.getStepY() * .5, face.getStepZ() * .5), face, at, false);
        test.assertTrue(player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit)).consumesAction(), "Native item places on " + face);
    }

    private static Block variant(String name) {
        return BuiltInRegistries.BLOCK.getOptional(id(name)).orElseThrow();
    }

    private static Identifier id(String name) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + name);
    }
}
