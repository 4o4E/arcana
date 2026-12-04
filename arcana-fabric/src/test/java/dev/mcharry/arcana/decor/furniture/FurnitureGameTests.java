package dev.mcharry.arcana.decor.furniture;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.entity.DecorationInteraction;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class FurnitureGameTests {
    private static final BlockPos SAMPLE = new BlockPos(2, 2, 2);
    private static final Map<String, BlockPos> DIAGONAL_FOOTPRINT = Map.of(
            "north", new BlockPos(0, 0, -1), "south", new BlockPos(0, 0, 1),
            "west", new BlockPos(-1, 0, 0), "east", new BlockPos(1, 0, 0),
            "south_east", new BlockPos(1, 0, 1), "south_west", new BlockPos(-1, 0, 1));

    @GameTest
    public void chairPlacementDoesNotReplaceAnOccupiedUpperCell(GameTestHelper test) {
        test.setBlock(SAMPLE.below(), Blocks.STONE);
        test.setBlock(SAMPLE.above(), Blocks.GLASS);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var chair = block("decor/chair");
        player.setYRot(Direction.WEST.toYRot());
        player.setItemInHand(InteractionHand.MAIN_HAND, chair.asItem().getDefaultInstance());
        var clicked = test.absolutePos(SAMPLE.below());
        var context = new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atBottomCenterOf(clicked.above()), Direction.UP, clicked, false));
        test.assertFalse(player.getMainHandItem().useOn(context).consumesAction(), "Placement must reject a blocked upper cell");
        test.assertBlockPresent(Blocks.AIR, SAMPLE);
        test.assertBlockPresent(Blocks.GLASS, SAMPLE.above());

        test.setBlock(SAMPLE.above(), Blocks.AIR);
        test.assertTrue(player.getMainHandItem().useOn(context).consumesAction(), "Chair should place both blocks");
        test.assertBlockState(SAMPLE, chair.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.EAST));
        test.assertBlockState(SAMPLE.above(), state("furniture/chair/up", Direction.EAST));
        assertHeightmap(test, chair.defaultBlockState());
        assertHeightmap(test, state("furniture/chair/up", Direction.EAST));
        var back = collision(test, SAMPLE.above());
        test.assertTrue(back.stream().anyMatch(box -> box.maxY > .44 && box.minX < .30), "Rotated upper rail must collide at the back");
        test.assertTrue(back.stream().allMatch(box -> box.maxY <= .454 && box.maxX < .3), "No invisible full-cell chair collider");
        test.getLevel().removeBlock(test.absolutePos(SAMPLE.above()), false);
        test.assertBlockPresent(Blocks.AIR, SAMPLE);
        test.assertBlockPresent(Blocks.STONE, SAMPLE.below());
        test.succeed();
    }

    @GameTest
    public void offlineDiagonalPaletteHasLocalShapesAndGuardedOwnership(GameTestHelper test) {
        for (Direction facing : List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST)) {
            for (String profile : List.of("45_bench", "45_no_bench", "45_no_bench_wooden_floor")) {
                var anchor = state("decor/table/" + profile, facing);
                test.setBlock(SAMPLE, anchor);
                for (var part : DIAGONAL_FOOTPRINT.entrySet()) {
                    if (part.getKey().equals("south_west") && !profile.equals("45_bench")) continue;
                    var pos = SAMPLE.offset(turned(part.getValue(), facing));
                    var state = state("furniture/table/" + profile + "/" + part.getKey(), facing);
                    test.setBlock(pos, state);
                    assertHeightmap(test, state);
                    var collision = collision(test, pos);
                    test.assertFalse(collision.isEmpty(), "Cross-grid part must have real collision: " + part.getKey());
                    test.assertTrue(collision.stream().allMatch(box -> box.minX >= 0 && box.minY >= 0 && box.minZ >= 0
                            && box.maxX <= 1 && box.maxY <= 1 && box.maxZ <= 1), "Part collisions must stay in their own cell");
                }
                assertHeightmap(test, anchor);
                test.assertTrue(HubFurnitureBlocks.stillPresent(test.getLevel(), test.absolutePos(SAMPLE), anchor), "Offline-written part linkage");
                var foreign = SAMPLE.offset(turned(new BlockPos(-1, 0, 0), facing));
                // A separately written cell must not be cleared during anchor teardown.
                test.getLevel().setBlock(test.absolutePos(foreign), Blocks.GLASS.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                test.getLevel().removeBlock(test.absolutePos(SAMPLE), false);
                test.assertBlockPresent(Blocks.GLASS, foreign);
                test.assertBlockPresent(Blocks.AIR, SAMPLE.offset(turned(new BlockPos(1, 0, 1), facing)));
                test.setBlock(foreign, Blocks.AIR);
            }
        }
        test.succeed();
    }

    @GameTest
    @SuppressWarnings("removal")
    public void onlyVanillaCraftingTableOpensCrafting(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(SAMPLE);
        var player = test.makeMockServerPlayerInLevel();
        var unmodifiedMenu = player.containerMenu;
        player.setPos(Vec3.atBottomCenterOf(pos.south()));
        try {
            for (String id : List.of("small_table", "small_table_cloth", "large_table_end", "large_table_middle", "large_table_middle_leg")) {
                var state = state("decor/" + id, Direction.SOUTH);
                assertHeightmap(test, state);
                test.setBlock(SAMPLE, state);
                assertPassiveBlock(test, player, pos);
            }
            for (String profile : List.of("45_bench", "45_no_bench", "45_no_bench_wooden_floor")) {
                placeDiagonal(test, profile);
                assertPassiveBlock(test, player, pos);
                assertPassiveBlock(test, player, pos.north()); // a tabletop-only collision part
                level.removeBlock(pos, false);
            }
            test.setBlock(SAMPLE, Blocks.BARRIER);
            var legacy = legacyInteraction(test, "table", Vec3.atBottomCenterOf(pos).add(0, .8, 0), 0, .52, false);
            test.assertFalse(legacy.isPickable(), "A legacy table is not a client pick target");
            test.assertValueEqual(legacy.interact(player, InteractionHand.MAIN_HAND, Vec3.ZERO), InteractionResult.PASS,
                    "Legacy entity interaction must pass without opening a menu");
            assertPassiveBlock(test, player, pos); // includes the Fabric callback used by an old barrier
            test.assertTrue(player.containerMenu == unmodifiedMenu, "No Arcana furniture may open a crafting menu");
            legacy.discard();

            test.setBlock(SAMPLE, Blocks.CRAFTING_TABLE);
            var hit = tabletopHit(pos);
            test.assertTrue(level.getBlockState(pos).useWithoutItem(level, player, hit).consumesAction(), "Vanilla crafting still accepts the click");
            test.assertTrue(player.containerMenu instanceof CraftingMenu && player.containerMenu.stillValid(player),
                    "Vanilla Crafting Table still opens its normal working menu");
            player.closeContainer();
        } finally {
            level.getServer().getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 25)
    public void chairBackClickMakesEphemeralRideAndDismountClearsIt(GameTestHelper test) {
        var pos = test.absolutePos(SAMPLE);
        putFloor(test);
        var upper = state("furniture/chair/up", Direction.SOUTH);
        test.setBlock(SAMPLE, state("decor/chair", Direction.SOUTH));
        test.setBlock(SAMPLE.above(), upper);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(Vec3.atBottomCenterOf(pos.south()));
        var hit = new BlockHitResult(Vec3.atLowerCornerOf(pos.above()).add(.5, .3, .2), Direction.SOUTH, pos.above(), false);
        test.assertTrue(upper.useWithoutItem(test.getLevel(), player, hit).consumesAction(), "The true upper block redirects the click");
        var ride = player.getVehicle();
        test.assertTrue(ride instanceof DecorationInteraction, "Expected a temporary ride only after clicking");
        assertRider(test, player, Vec3.atBottomCenterOf(pos), .0951910649195, 0);
        test.assertTrue(Math.abs(player.getY() - pos.getY() + .5141839350805 - .609375) < 1e-6,
                "The projected vanilla pants mesh makes contact at the chair model's physical seat top");
        test.assertFalse(ride.shouldBeSaved() || ride.hasExactlyOnePlayerPassenger(), "Ride must not serialize in chunks or player RootVehicle");
        var output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
        test.assertFalse(ride.save(output), "Entity save must decline an ephemeral ride");
        test.assertTrue(output.buildResult().isEmpty(), "No ride NBT emitted");
        player.stopRiding();
        assertStandingExit(test, player, pos.getY());
        test.runAtTickTime(4, () -> {
            test.assertTrue(ride.isRemoved(), "An empty temporary ride must be discarded on tick");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 25)
    public void integratedDiagonalBenchUsesItsOwnHitAndYaw(GameTestHelper test) {
        var pos = test.absolutePos(SAMPLE);
        putFloor(test);
        placeDiagonal(test, "45_bench");
        var benchPos = pos.offset(-1, 0, 1);
        var seat = test.getLevel().getBlockState(benchPos);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(Vec3.atBottomCenterOf(pos.south(2)));
        player.forceSetRotation(25, false, 19, false);
        Vec3 center = Vec3.atBottomCenterOf(pos).add(-.67, 0, .67);
        var hit = new BlockHitResult(center.add(0, 7.875 / 16, 0), Direction.UP, benchPos, false);
        var obstruction = SAMPLE.offset(-1, 1, 1);
        test.setBlock(obstruction, Blocks.STONE);
        test.assertValueEqual(seat.useWithoutItem(test.getLevel(), player, hit), InteractionResult.PASS,
                "A lowered seat must not put the rider's eyes inside a foreign solid");
        test.setBlock(obstruction, Blocks.AIR);
        test.assertTrue(seat.useWithoutItem(test.getLevel(), player, hit).consumesAction(), "Clicking a true bench part must sit");
        var ride = player.getVehicle();
        test.assertTrue(ride instanceof DecorationInteraction, "Bench click must not try to open the table menu");
        assertRider(test, player, center, -.0368159032546, -135);
        test.assertTrue(Math.abs(player.getY() - pos.getY() + .5290034032546 - .4921875) < 1e-6,
                "The projected vanilla pants mesh makes contact at the bench model's physical seat top");
        test.getLevel().removeBlock(benchPos, false);
        test.runAtTickTime(4, () -> {
            test.assertTrue(ride.isRemoved() && !player.isPassenger(), "Removing an owned seat part dismounts the player");
            assertStandingExit(test, player, pos.getY());
            test.assertBlockPresent(Blocks.AIR, SAMPLE);
            test.succeed();
        });
    }

    @GameTest
    public void verifiedLegacyModelsCalibrateWithoutChangingSavedProof(GameTestHelper test) {
        putFloor(test);
        var floor = test.absolutePos(SAMPLE);
        var center = Vec3.atBottomCenterOf(floor);
        var chair = block("hub_state/minecraft/anvil/09a3b5e1999fa34a"); // historical north anvil
        var bench1 = block("hub_state/minecraft/piston_head/6d1678412ac5825c");
        var bench2 = block("hub_state/minecraft/piston_head/5f2418fe7b298abb");
        var diagonal = block("hub_state/minecraft/lime_glazed_terracotta/5e17f3e9980907d7"); // historical south tile
        checkLegacyRide(test, floor, chair.defaultBlockState(), center, 0, .52, .0951910649195, false);
        checkLegacyRide(test, floor, bench1.defaultBlockState(), center, 0, .52, .52, false);
        checkLegacyRide(test, floor, bench2.defaultBlockState(), center, 0, .52, .52, false);
        checkLegacyRide(test, floor, diagonal.defaultBlockState(), center.add(-.67, 0, .67),
                -135, .43, -.0368159032546, true);
        test.succeed();
    }

    private static void checkLegacyRide(GameTestHelper test, BlockPos origin, BlockState visual, Vec3 center,
                                        float yaw, double savedOffset, double actualOffset, boolean integrated) {
        var level = test.getLevel();
        test.assertFalse(visual.isAir(), "The real old display proxy must exist");
        var display = new Display.BlockDisplay(EntityTypes.BLOCK_DISPLAY, level);
        display.setBlockState(visual);
        display.setPos(Vec3.atLowerCornerOf(origin));
        display.addTag("arcana_hub_display");
        test.assertTrue(level.addFreshEntity(display), "Legacy display fixture spawned");
        var legacy = legacyInteraction(test, "seat", center, yaw, savedOffset, integrated);
        try {
            var player = test.makeMockPlayer(GameType.SURVIVAL);
            player.setPos(Vec3.atBottomCenterOf(origin.south()));
            player.forceSetRotation(25, false, 19, false);
            test.assertTrue(legacy.isPickable(), "Legacy seats still advertise tracked clickability");
            test.assertTrue(legacy.interact(player, InteractionHand.MAIN_HAND, Vec3.ZERO).consumesAction(), "Legacy seat accepts a click");
            test.assertTrue(player.getVehicle() instanceof DecorationInteraction && player.getVehicle() != legacy,
                    "Legacy seat source is not the newly created rider entity");
            assertRider(test, player, center, actualOffset, yaw);
            var proof = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            test.assertTrue(legacy.save(proof), "Existing legacy source is still serializable");
            var input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), proof.buildResult());
            test.assertValueEqual(input.getDoubleOr("arcana_seat_offset", -1), savedOffset, "Historical .52/.43 proof is unchanged");
            test.assertValueEqual(input.getFloatOr("arcana_seat_yaw", -999), yaw, "Source yaw is unchanged");
            test.assertValueEqual(input.getBooleanOr("arcana_seat_integrated", false), integrated, "Keep the historical integrated marker");
            var ride = player.getVehicle();
            player.stopRiding();
            assertStandingExit(test, player, origin.getY());
            ride.discard();
        } finally {
            legacy.discard();
            display.discard();
        }
    }

    private static DecorationInteraction legacyInteraction(GameTestHelper test, String kind, Vec3 position, float yaw,
                                                           double offset, boolean integrated) {
        var level = test.getLevel();
        var data = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        data.putString("arcana_furniture_kind", kind);
        data.putFloat("arcana_seat_yaw", yaw);
        data.putDouble("arcana_seat_offset", offset);
        if (integrated) data.putBoolean("arcana_seat_integrated", true);
        var legacy = new DecorationInteraction(DecorationInteraction.TYPE, level);
        legacy.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data.buildResult()));
        legacy.setPos(position);
        legacy.addTag("arcana_hub_furniture");
        if (integrated) legacy.addTag("arcana_hub_bench");
        test.assertTrue(level.addFreshEntity(legacy), "Legacy interaction fixture spawned");
        return legacy;
    }

    private static void assertRider(GameTestHelper test, Player player, Vec3 center, double offset, float yaw) {
        test.assertTrue(player.position().distanceToSqr(center.add(0, offset, 0)) < 1e-10,
                "Measured passenger XYZ must match the calibrated pose at unchanged seat center");
        test.assertValueEqual(Mth.wrapDegrees(player.getYRot()), Mth.wrapDegrees(yaw),
                "Passenger faces the exact original seat yaw on the mount tick");
        test.assertValueEqual(Mth.wrapDegrees(player.getYHeadRot()), Mth.wrapDegrees(yaw), "Passenger head matches seat yaw");
        test.assertValueEqual(Mth.wrapDegrees(player.getPreciseBodyRotation(0)), Mth.wrapDegrees(yaw),
                "Passenger body starts at seat yaw without a frame of old interpolation");
        test.assertTrue(player.getXRot() == 0, "Passenger view is level on mount");
        test.assertValueEqual(player.getBbWidth(), player.getDimensions(Pose.STANDING).width(), "Seating does not shrink the player collision width");
    }

    private static void assertStandingExit(GameTestHelper test, Player player, int floorY) {
        test.assertTrue(!player.isPassenger() && player.getY() >= floorY, "Player dismounts on or above the floor datum");
        test.assertTrue(test.getLevel().noCollision(player, player.getDimensions(Pose.STANDING).makeBoundingBox(player.position())),
                "The dismounted player has its full standing clearance");
    }

    private static void placeDiagonal(GameTestHelper test, String profile) {
        test.setBlock(SAMPLE, state("decor/table/" + profile, Direction.NORTH));
        DIAGONAL_FOOTPRINT.forEach((name, offset) -> {
            if (!name.equals("south_west") || profile.equals("45_bench")) {
                test.setBlock(SAMPLE.offset(offset), state("furniture/table/" + profile + "/" + name, Direction.NORTH));
            }
        });
    }

    private static void putFloor(GameTestHelper test) {
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
            test.setBlock(SAMPLE.offset(dx, -1, dz), Blocks.STONE);
        }
    }

    private static BlockHitResult tabletopHit(BlockPos cell) {
        return new BlockHitResult(Vec3.atBottomCenterOf(cell.above()), Direction.UP, cell, false);
    }

    private static void assertPassiveBlock(GameTestHelper test, Player player, BlockPos pos) {
        var level = test.getLevel();
        var state = level.getBlockState(pos);
        var hit = tabletopHit(pos);
        test.assertValueEqual(UseBlockCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND, hit),
                InteractionResult.PASS, "Fabric must not intercept " + state);
        test.assertValueEqual(state.useWithoutItem(level, player, hit), InteractionResult.PASS, "Empty-hand click passes for " + state);
        var itemResult = state.useItemOn(Items.STICK.getDefaultInstance(), level, player, InteractionHand.MAIN_HAND, hit);
        if (HubFurnitureBlocks.isFurniture(state)) {
            test.assertValueEqual(itemResult, InteractionResult.PASS, "Native held-item click passes for " + state);
        } else {
            test.assertFalse(itemResult.consumesAction(), "Vanilla barrier does not consume the held-item click");
        }
    }

    private static void assertHeightmap(GameTestHelper test, BlockState state) {
        test.assertFalse(state.hasBlockEntity(), state + " must be pure palette state");
        for (var type : List.of(Heightmap.Types.WORLD_SURFACE, Heightmap.Types.OCEAN_FLOOR,
                Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES)) {
            test.assertTrue(type.isOpaque().test(state), state + " must count for " + type);
        }
    }

    private static BlockPos turned(BlockPos pos, Direction facing) {
        return switch (facing) {
            case NORTH -> pos;
            case EAST -> new BlockPos(-pos.getZ(), pos.getY(), pos.getX());
            case SOUTH -> new BlockPos(-pos.getX(), pos.getY(), -pos.getZ());
            case WEST -> new BlockPos(pos.getZ(), pos.getY(), -pos.getX());
            default -> throw new IllegalArgumentException("Nonhorizontal facing");
        };
    }

    private static List<net.minecraft.world.phys.AABB> collision(GameTestHelper test, BlockPos pos) {
        var level = test.getLevel();
        var absolute = test.absolutePos(pos);
        return level.getBlockState(absolute).getCollisionShape(level, absolute).toAabbs();
    }

    private static Block block(String path) {
        return BuiltInRegistries.BLOCK.getValue(Arcana.id(path));
    }

    private static BlockState state(String path, Direction facing) {
        return block(path).defaultBlockState().setValue(HORIZONTAL_FACING, facing);
    }
}
