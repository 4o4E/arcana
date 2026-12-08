package dev.mcharry.arcana.decor.material.utility;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.FallLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

/** Scoped tests; run only after the utility registrations, mixins, and generated resources are integrated. */
public final class HubMaterialUtilityGameTests {
    private static final BlockPos POS = new BlockPos(3, 2, 3);
    private static final Map<String, Integer> STATE_COUNTS = Map.of("anvil", 4, "chipped_anvil", 4, "damaged_anvil", 4,
            "fire", 512, "ladder", 8, "rail", 20);

    @GameTest
    public void exactNativeStateProductsTagsAndDrops(GameTestHelper test) {
        var level = test.getLevel();
        var at = test.absolutePos(POS);
        test.assertValueEqual(HubMaterialUtilities.sources(), Map.of(id("anvil"), Blocks.ANVIL,
            id("chipped_anvil"), Blocks.CHIPPED_ANVIL, id("damaged_anvil"), Blocks.DAMAGED_ANVIL,
            id("fire"), Blocks.FIRE, id("ladder"), Blocks.LADDER, id("rail"), Blocks.RAIL), "Exact utility source ownership");
        test.assertValueEqual(HubMaterialUtilities.items().size(), 5, "Fire keeps its native no-item behavior");
        HubMaterialUtilities.sources().forEach((id, source) -> {
            var variant = BuiltInRegistries.BLOCK.getValue(id);
            var name = id.getPath().substring("hub_material/".length());
            test.assertTrue(variant != source && variant.getClass() == source.getClass(), name + " exact class");
            test.assertValueEqual(variant.defaultBlockState(), variant.withPropertiesOf(source.defaultBlockState()), name + " default");
            test.assertValueEqual(variant.getStateDefinition().getPossibleStates().size(), STATE_COUNTS.get(name), name + " state count");
            var item = variant.asItem();
            if (source == Blocks.FIRE) {
                test.assertValueEqual(item, Items.AIR, "Fire has no item");
                return;
            }
            test.assertValueEqual(BuiltInRegistries.ITEM.getKey(item), id, name + " native block item ID");
            test.assertValueEqual(item.getClass(), source.asItem().getClass(), name + " native block item class");
            test.assertTrue(Objects.equals(new ItemStack(item).get(DataComponents.COOKING_FUEL),
                new ItemStack(source.asItem()).get(DataComponents.COOKING_FUEL)), name + " exact cooking fuel");
            test.assertValueEqual(item.builtInRegistryHolder().is(ItemTags.ANVIL), source.asItem().builtInRegistryHolder().is(ItemTags.ANVIL), name + " anvil item tag");
            test.assertValueEqual(item.builtInRegistryHolder().is(ItemTags.RAILS), source.asItem().builtInRegistryHolder().is(ItemTags.RAILS), name + " rail item tag");
            for (var stock : source.getStateDefinition().getPossibleStates()) {
                var state = variant.withPropertiesOf(stock);
                test.assertValueEqual(source.withPropertiesOf(state), stock, name + " exact properties");
                var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
                test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow(), state, name + " state codec identity");
                test.assertFalse(Shapes.joinIsNotEmpty(stock.getShape(level, at), state.getShape(level, at), BooleanOp.NOT_SAME), name + " outline");
                test.assertFalse(Shapes.joinIsNotEmpty(stock.getCollisionShape(level, at), state.getCollisionShape(level, at), BooleanOp.NOT_SAME), name + " collision");
                test.assertValueEqual(state.rotate(Rotation.CLOCKWISE_90), variant.withPropertiesOf(stock.rotate(Rotation.CLOCKWISE_90)), name + " rotation");
                test.assertValueEqual(state.mirror(Mirror.LEFT_RIGHT), variant.withPropertiesOf(stock.mirror(Mirror.LEFT_RIGHT)), name + " mirror");
                test.assertValueEqual(state.getFluidState(), stock.getFluidState(), name + " fluid identity");
                test.assertValueEqual(state.getPistonPushReaction(), stock.getPistonPushReaction(), name + " piston reaction");
                for (var tag : List.of(BlockTags.ANVIL, BlockTags.CLIMBABLE, BlockTags.FALL_DAMAGE_RESETTING,
                        BlockTags.RAILS, BlockTags.WASHED_AWAY_BY_FLUIDS, BlockTags.MINEABLE_WITH_AXE, BlockTags.MINEABLE_WITH_PICKAXE)) {
                    test.assertValueEqual(state.is(tag), stock.is(tag), name + " tag " + tag);
                }
            }
            var tool = new ItemStack(source == Blocks.LADDER ? Items.IRON_AXE : Items.IRON_PICKAXE);
            var state = variant.defaultBlockState();
            test.assertTrue(tool.isCorrectToolForDrops(state), name + " correct native tool");
            var drops = state.getDrops(new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(at))
                .withParameter(LootContextParams.TOOL, tool));
            test.assertTrue(drops.size() == 1 && drops.getFirst().is(item), name + " drops its own registered item");
        });
        test.succeed();
    }

    @GameTest
    public void repairMenuTakesOutputAndWearsThroughNativeStages(GameTestHelper test) {
        var anvil = variant("anvil");
        var chipped = variant("chipped_anvil");
        var damaged = variant("damaged_anvil");
        var level = test.getLevel();
        var at = test.absolutePos(POS);
        test.setBlock(POS.below(), Blocks.STONE);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(Vec3.atBottomCenterOf(at.south()));
        player.giveExperienceLevels(10);
        var facing = Direction.EAST;
        for (var current : List.of(Blocks.ANVIL, Blocks.CHIPPED_ANVIL, Blocks.DAMAGED_ANVIL, anvil, chipped, damaged)) {
            test.setBlock(POS, current.defaultBlockState().setValue(AnvilBlock.FACING, facing));
            var provider = test.getBlockState(POS).getMenuProvider(level, at);
            test.assertTrue(provider != null, "Anvil provides the native repair menu");
            var opened = provider.createMenu(1, player.getInventory(), player);
            test.assertTrue(opened instanceof AnvilMenu, "Exact native menu");
            var menu = (AnvilMenu) opened;
            test.assertTrue(menu.stillValid(player), "Vanilla menu recognizes the current anvil");
            var pickaxe = new ItemStack(Items.IRON_PICKAXE);
            pickaxe.setDamageValue(100);
            menu.getSlot(AnvilMenu.INPUT_SLOT).set(pickaxe);
            menu.getSlot(AnvilMenu.ADDITIONAL_SLOT).set(new ItemStack(Items.IRON_INGOT));
            var slot = menu.getSlot(AnvilMenu.RESULT_SLOT);
            int cost = menu.getCost();
            int xp = player.experienceLevel;
            test.assertTrue(cost > 0 && slot.getItem().is(Items.IRON_PICKAXE) && slot.getItem().getDamageValue() < 100,
                "Native charged repair result");
            var random = player.getRandom();
            random.setSeed(4096L);
            test.assertTrue(random.nextFloat() < .12f, "Known native anvil wear roll");
            random.setSeed(4096L);
            menu.clicked(AnvilMenu.RESULT_SLOT, 0, ContainerInput.PICKUP, player);
            test.assertTrue(menu.getCarried().is(Items.IRON_PICKAXE), "Repair result can be taken");
            test.assertValueEqual(player.experienceLevel, xp - cost, "Native repair XP charge");
            if (current == Blocks.DAMAGED_ANVIL || current == damaged) {
                test.assertBlockPresent(Blocks.AIR, POS);
            } else {
                var advanced = AnvilBlock.damage(current.defaultBlockState());
                test.assertBlockPresent(advanced.getBlock(), POS);
                test.assertBlockProperty(POS, AnvilBlock.FACING, facing);
            }
        }
        test.succeed();
    }

    @GameTest
    public void unsupportedChippedAnvilFallsAndKeepsNativeFallDamageWear(GameTestHelper test) {
        var anvil = variant("chipped_anvil");
        var state = anvil.defaultBlockState().setValue(AnvilBlock.FACING, Direction.WEST);
        var level = test.getLevel();
        var start = POS.above(3);
        var volume = new AABB(Vec3.atLowerCornerOf(test.absolutePos(POS)), Vec3.atLowerCornerOf(test.absolutePos(start.above(2)))).inflate(1);
        test.setBlock(POS.below(), Blocks.STONE);
        test.setBlock(start, state);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(
            !level.getEntitiesOfClass(FallingBlockEntity.class, volume).isEmpty(), "Anvil spawns a native falling entity"))
            .thenExecute(() -> {
                var falling = level.getEntitiesOfClass(FallingBlockEntity.class, volume).getFirst();
                test.assertBlockPresent(Blocks.AIR, start);
                test.assertValueEqual(falling.getBlockState(), state, "Falling entity carries the registered state");
                // At 21 blocks the native wear chance is greater than one, so no random branch is left in this check.
                falling.causeFallDamage(21.0, 1.0f, falling.damageSources().fall());
                 test.assertValueEqual(falling.getBlockState(), variant("damaged_anvil").withPropertiesOf(state), "Native falling wear advances one stage");
                falling.discard();
            }).thenSucceed();
    }

    @GameTest
    public void fireKeepsItsIdentityAndNativeSupport(GameTestHelper test) {
        var fire = variant("fire");
        var level = test.getLevel();
        var pos = test.absolutePos(POS);
        test.setBlock(POS.below(), Blocks.NETHERRACK);
        test.setBlock(POS, fire.defaultBlockState().setValue(FireBlock.AGE, 9));
        test.assertTrue(level.getBlockTicks().hasScheduledTick(pos, fire), "Fire schedules its own block tick");
        test.setBlock(POS.east(), Blocks.OAK_PLANKS);
        test.assertBlockPresent(fire, POS);
        for (var state : Blocks.FIRE.getStateDefinition().getPossibleStates()) {
            var themed = fire.withPropertiesOf(state);
            test.assertValueEqual(Blocks.FIRE.withPropertiesOf(themed), state, "Fire properties are bijective");
            var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, themed).getOrThrow();
            test.assertValueEqual(BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow(), themed, "Fire palette round trip");
        }
        test.succeed();
    }

    @GameTest
    public void ladderPlacesWetClimbsAndInteroperatesWithVanilla(GameTestHelper test) {
        var ladder = variant("ladder");
        var level = test.getLevel();
        var at = test.absolutePos(POS);
        test.setBlock(POS.west(), Blocks.STONE);
        test.setBlock(POS, Blocks.WATER);
        var player = test.makeMockPlayer(GameType.CREATIVE);
        test.assertTrue(use(test, player, ladder.asItem(), POS.west(), Direction.EAST).consumesAction(), "Places on native support in water");
        test.assertBlockPresent(ladder, POS);
        test.assertBlockProperty(POS, LadderBlock.FACING, Direction.EAST);
        test.assertBlockProperty(POS, LadderBlock.WATERLOGGED, true);
        test.assertTrue(level.getFluidState(at).is(Fluids.WATER) && level.getFluidState(at).isSource(), "Retains native source water");
        player.setPos(Vec3.atBottomCenterOf(at));
        test.assertTrue(player.onClimbable(), "Native climbable ladder");
        test.assertValueEqual(FallLocation.blockToFallLocation(test.getBlockState(POS)), FallLocation.LADDER, "Ladder fall attribution");
        test.setBlock(POS.above(), Blocks.OAK_TRAPDOOR.defaultBlockState()
            .setValue(TrapDoorBlock.FACING, Direction.EAST).setValue(TrapDoorBlock.OPEN, true));
        player.setPos(Vec3.atBottomCenterOf(at.above()));
        test.assertTrue(player.onClimbable(), "Matching open vanilla trapdoor continues the Arcana ladder");
        test.setBlock(POS.east().north(), Blocks.STONE);
        test.assertTrue(((LadderBlock) Blocks.LADDER).getStateForPlacement(new BlockPlaceContext(
            context(test, player, Items.LADDER, POS, Direction.EAST))) == null, "Cannot extend vanilla ladder from face of Arcana ladder");
        test.setBlock(POS, Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST));
        test.assertTrue(((LadderBlock) ladder).getStateForPlacement(new BlockPlaceContext(
            context(test, player, ladder.asItem(), POS, Direction.EAST))) == null, "Cannot extend Arcana ladder from face of vanilla ladder");
        test.setBlock(POS, ladder.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST));
        test.setBlock(POS.west(), Blocks.AIR);
        test.assertBlockPresent(Blocks.AIR, POS);
        test.succeed();
    }

    @GameTest
    public void mixedJunctionRespondsToSignalAndDropsWhenUnsupported(GameTestHelper test) {
        var mixed = POS.north();
        var vanilla = POS.south(3);
        var rail = variant("rail");
        placeJunction(test, vanilla, Blocks.RAIL);
        placeJunction(test, mixed, rail);
        assertJunctionRoute(test, vanilla, mixed, RailShape.SOUTH_EAST);
        // Level.setBlock notifies with the old block; LeverBlock.pull notifies with an actual signal source.
        test.pullLever(vanilla.west());
        test.pullLever(mixed.west());
        assertJunctionRoute(test, vanilla, mixed, RailShape.NORTH_EAST);
        test.pullLever(vanilla.west());
        test.pullLever(mixed.west());
        assertJunctionRoute(test, vanilla, mixed, RailShape.SOUTH_EAST);
        test.setBlock(vanilla.below(), Blocks.AIR);
        test.setBlock(mixed.below(), Blocks.AIR);
        test.assertBlockPresent(Blocks.AIR, vanilla);
        test.assertBlockPresent(Blocks.AIR, mixed);
        test.assertItemEntityPresent(Items.RAIL, vanilla, 1.5);
        test.assertItemEntityPresent(rail.asItem(), mixed, 1.5);
        test.succeed();
    }

    private static void placeJunction(GameTestHelper test, BlockPos center, Block rail) {
        for (var pos : List.of(center, center.north(), center.south(), center.east(), center.west())) {
            test.setBlock(pos.below(), Blocks.STONE);
        }
        test.setBlock(center.west(), Blocks.LEVER.defaultBlockState().setValue(LeverBlock.FACE, AttachFace.FLOOR));
        test.setBlock(center.north(), Blocks.RAIL);
        test.setBlock(center.south(), Blocks.RAIL);
        test.setBlock(center.east(), rail);
        test.setBlock(center, rail);
    }

    private static void assertJunctionRoute(GameTestHelper test, BlockPos vanilla, BlockPos mixed, RailShape expected) {
        test.assertBlockProperty(vanilla, RailBlock.SHAPE, expected);
        test.assertBlockProperty(mixed, RailBlock.SHAPE, test.getBlockState(vanilla).getValue(RailBlock.SHAPE));
    }

    @GameTest(maxTicks = 40)
    public void minecartCrossesFromArcanaRailOntoNativePoweredTrack(GameTestHelper test) {
        var vanilla = POS.north();
        var mixed = POS.south(2);
        buildStraightTrack(test, vanilla, Blocks.RAIL);
        buildStraightTrack(test, mixed, variant("rail"));
        for (var start : List.of(vanilla, mixed)) {
            test.assertBlockProperty(start.west(2), PoweredRailBlock.POWERED, false);
            test.assertBlockProperty(start.east(), PoweredRailBlock.POWERED, true);
            test.assertBlockProperty(start.east(2), PoweredRailBlock.POWERED, true);
            test.assertBlockProperty(start, RailBlock.SHAPE, RailShape.EAST_WEST);
            for (var powered : List.of(start.west(2), start.east(), start.east(2))) {
                test.assertBlockProperty(powered, PoweredRailBlock.SHAPE, RailShape.EAST_WEST);
            }
        }
        var controlCart = launchCart(test, vanilla);
        var mixedCart = launchCart(test, mixed);
        var crossing = Map.of(controlCart, test.absolutePos(vanilla.east(2)), mixedCart, test.absolutePos(mixed.east(2)));
        var crossed = new HashSet<AbstractMinecart>();
        test.succeedWhen(() -> {
            // Track each spawned cart; the rail lookup also confirms it didn't cross off-track.
            crossing.forEach((cart, target) -> {
                if (cart.isOnRails() && cart.getCurrentBlockPosOrRailBelow().equals(target)) crossed.add(cart);
            });
            test.assertTrue(crossed.contains(controlCart), "Vanilla control cart reaches its second powered rail; at " + controlCart.position());
            test.assertTrue(crossed.contains(mixedCart), "Cart crosses from Arcana rail to vanilla powered rail; at " + mixedCart.position());
        });
    }

    private static void buildStraightTrack(GameTestHelper test, BlockPos start, Block startRail) {
        for (int x = -2; x <= 3; x++) test.setBlock(start.offset(x, -1, 0), Blocks.STONE);
        test.setBlock(start.west(2), Blocks.POWERED_RAIL);
        test.setBlock(start.west(), Blocks.RAIL);
        test.setBlock(start, startRail);
        test.setBlock(start.east(), Blocks.POWERED_RAIL);
        test.setBlock(start.east(2), Blocks.POWERED_RAIL);
        test.setBlock(start.east(3), Blocks.RAIL);
        test.setBlock(start.east(2).south(), Blocks.REDSTONE_BLOCK);
    }

    private static AbstractMinecart launchCart(GameTestHelper test, BlockPos start) {
        test.assertTrue(BaseRailBlock.isRail(test.getBlockState(start)), "Native rail lookup recognizes track at " + start);
        var player = test.makeMockPlayer(GameType.CREATIVE);
        test.assertTrue(use(test, player, Items.MINECART, start, Direction.UP).consumesAction(), "Native minecart item places at " + start);
        var at = test.absolutePos(start);
        var carts = test.getLevel().getEntitiesOfClass(AbstractMinecart.class, new AABB(at));
        test.assertValueEqual(carts.size(), 1, "Native minecart item spawns one cart");
        var cart = carts.getFirst();
        test.assertValueEqual(cart.getCurrentBlockPosOrRailBelow(), at, "Cart starts on the clicked rail");
        cart.setDeltaMovement(.2, 0, 0);
        return cart;
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("arcana", "hub_material/" + path);
    }

    private static Block variant(String path) {
        return BuiltInRegistries.BLOCK.getOptional(id(path)).orElseThrow();
    }

    private static InteractionResult use(GameTestHelper test, Player player, Item item, BlockPos pos, Direction face) {
        var context = context(test, player, item, pos, face);
        return context.getItemInHand().useOn(context);
    }

    private static UseOnContext context(GameTestHelper test, Player player, Item item, BlockPos pos, Direction face) {
        var at = test.absolutePos(pos);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item));
        return new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(at), face, at, false));
    }
}
