package dev.mcharry.arcana.entity;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.item.ArcanaItems;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class BroomGameTests {
    private static final Input FORWARD = new Input(true, false, false, false, false, false, false);
    private static final Input JUMP = new Input(false, false, false, false, true, false, false);
    private static final String SLOW = "shooting_star";
    private static final String FAST = "firebolt_supreme";

    @GameTest
    public void slowAndFastBroomsRemainServerSteeredAndMountAtShaftHeight(GameTestHelper test) {
        double slow = exerciseFlight(test, SLOW);
        double fast = exerciseFlight(test, FAST);
        test.assertTrue(fast > 2 * slow, "The fast tier must retain its established acceleration and speed advantage");
        test.succeed();
    }

    @GameTest
    public void wallCeilingAndUnloadedSweepsRespectBroomAndRider(GameTestHelper test) {
        ServerPlayer rider = test.makeMockServerPlayerInLevel();
        try {
            ArcanaBroom broom = place(test, rider, FAST, new BlockPos(3, 1, 2));
            Vec3 start = broom.position();
            for (int y = 2; y <= 4; y++) test.setBlock(new BlockPos(3, y, 4), Blocks.STONE);
            test.assertTrue(broom.fits(rider, start, 0) && broom.fits(rider, start.add(0, 0, 3.9), 0),
                    "Wall fixture endpoints must both fit");
            test.assertFalse(broom.canReplayFlight(rider, start.add(0, 0, 3.9), 0),
                    "A tracked correction must not interpolate through the intervening wall");
            test.assertTrue(broom.canReplayFlight(rider, start.add(0, .2, .25), 8), "Clear loaded swept flight is allowed");
            mount(test, broom, rider);
            rider.setLastClientInput(FORWARD);
            for (int i = 0; i < 8; i++) step(broom, rider);
            test.assertTrue(broom.getZ() > start.z && broom.getZ() < start.z + .65,
                    "Full-speed broom stops with its shaft short of the wall");
            seat(test, broom, rider);

            BlockPos ceiling = new BlockPos(5, 4, 2);
            test.setBlock(ceiling, Blocks.STONE);
            Vec3 closeToCeiling = Vec3.atBottomCenterOf(test.absolutePos(ceiling)).add(0, -2.01, 0);
            test.assertTrue(broom.fits(rider, closeToCeiling, 0), "The new seat and actual rider AABB fit this ceiling");
            test.assertFalse(broom.fits(rider, closeToCeiling.add(0, .10, 0), 0), "The same AABB blocks further climb");
            broom.snapTo(closeToCeiling, 0, 0);
            broom.positionRider(rider);
            rider.setLastClientInput(JUMP);
            step(broom, rider);
            test.assertTrue(broom.getY() <= closeToCeiling.y + .065, "Jump input cannot climb into the rider ceiling");
            seat(test, broom, rider);

            BlockPos floor = new BlockPos(3, 1, 2);
            Vec3 ground = Vec3.atBottomCenterOf(test.absolutePos(floor).above());
            test.assertFalse(broom.fits(null, ground.add(0, .02, 0), 0), "Premium bristle underside cannot enter the floor");
            test.assertTrue(broom.fits(null, ground.add(0, .07, 0), 0), "Sensible clearance above the floor remains available");
            rider.stopRiding();
            test.assertTrue(test.getLevel().noCollision(rider, rider.getBoundingBox()), "Dismount selects a side with clearance");
            checkUnloadedEdge(test, broom, start);
        } finally {
            test.getLevel().getServer().getPlayerList().remove(rider);
        }
        test.succeed();
    }

    private static void checkUnloadedEdge(GameTestHelper test, ArcanaBroom broom, Vec3 start) {
        var level = test.getLevel();
        BlockPos origin = BlockPos.containing(start);
        double y = level.getMaxY() - 5;
        double z = Math.floorDiv(origin.getZ(), 16) * 16 + 8.5;
        int firstMissingX = (Math.floorDiv(origin.getX(), 16) + 1) * 16;
        while (firstMissingX < origin.getX() + 512 && level.hasChunkAt(BlockPos.containing(firstMissingX, y, z))) {
            firstMissingX += 16;
        }
        BlockPos missing = BlockPos.containing(firstMissingX, y, z);
        test.assertFalse(level.hasChunkAt(missing), "Fixture needs a genuinely unloaded neighboring chunk");
        // Avoid the barrier roof of the 8x8 GameTest template. Both centers remain within the
        // loaded chunk, but the last movement sample takes the model's edge into the missing one.
        Vec3 edge = new Vec3(firstMissingX - .55, y, z);
        broom.snapTo(edge, 0, 0);
        test.assertTrue(broom.canReplayFlight(null, edge.add(.20, 0, 0), 0), "Clear prefix within the loaded chunk is valid");
        test.assertTrue(level.hasChunkAt(BlockPos.containing(edge.add(.45, 0, 0))), "Target center alone looks loaded");
        test.assertFalse(broom.canReplayFlight(null, edge.add(.45, 0, 0), 0), "The broom's swept edge must stop at the missing chunk");
        test.assertFalse(level.hasChunkAt(missing), "The sweep must not load the missing chunk");
    }

    private static double exerciseFlight(GameTestHelper test, String tier) {
        ServerPlayer rider = test.makeMockServerPlayerInLevel();
        ArcanaBroom broom = null;
        try {
            broom = place(test, rider, tier, new BlockPos(3, 1, 1));
            Vec3 start = broom.position();
            mount(test, broom, rider);
            test.assertFalse(ArcanaBroom.recall(rider), "Accio cannot recall a mounted broom");
            rider.setLastClientInput(FORWARD);
            double expected = .63 * ArcanaItems.broomSpeed(broom.stack());
            for (int i = 1; i <= 4; i++) {
                Vec3 before = broom.position();
                step(broom, rider);
                test.assertTrue(broom.oldPosition().distanceToSqr(before) < 1e-12, "Normal server step preserves the previous frame, not a snap");
                double actual = broom.getZ() - before.z;
                test.assertTrue(Math.abs(actual - expected * (1 - Math.pow(.64, i))) < 1e-8,
                        "Existing acceleration and speed must be unchanged: " + tier);
                seat(test, broom, rider);
            }
            double displacement = broom.getZ() - start.z;
            rider.setYRot(100);
            rider.setXRot(-25);
            step(broom, rider);
            test.assertTrue(Math.abs(broom.getYRot() - 37) < 1e-4 && broom.getY() > start.y,
                    "The server follows steer and climb input with its existing turn cap");
            rider.stopRiding();
            test.assertFalse(broom.isVehicle(), "Dismount clears the vehicle relationship");
            Vec3 beforeRecall = broom.position();
            // Keep the intended destination and full broom mesh within the 8x8 fixture walls.
            Vec3 source = start.add(1.5, 0, 2);
            rider.setPos(source);
            rider.setYRot(0);
            Vec3 expectedRecall = source.add(Vec3.directionFromRotation(0, 0).scale(1.65)).add(0, .27, 0);
            test.assertTrue(broom.fits(null, expectedRecall, 0) && expectedRecall.distanceToSqr(beforeRecall) > 1,
                    "The intended first Accio destination is clear and distinct");
            test.assertTrue(ArcanaBroom.recall(rider), "Owner can recall the unattended broom");
            test.assertTrue(broom.position().distanceToSqr(expectedRecall) < 1e-12, "Recall reaches the exact destination immediately");
            test.assertTrue(broom.oldPosition().distanceToSqr(broom.position()) < 1e-12, "Recall, unlike ordinary movement, resets old position");
            step(broom, rider);
            test.assertTrue(broom.oldPosition().distanceToSqr(broom.position()) < 1e-12, "Dismounted/recall velocity is cleared");
            return displacement;
        } finally {
            if (broom != null) {
                if (rider.getVehicle() == broom) rider.stopRiding();
                broom.discard();
            }
            test.getLevel().getServer().getPlayerList().remove(rider);
        }
    }

    private static ArcanaBroom place(GameTestHelper test, ServerPlayer owner, String tier, BlockPos floor) {
        test.setBlock(floor, Blocks.STONE);
        BlockPos worldBlock = test.absolutePos(floor);
        Vec3 top = Vec3.atBottomCenterOf(worldBlock.above());
        owner.setPos(top.add(-1.5, 0, 0));
        owner.setYRot(0);
        owner.setXRot(0);
        var item = BuiltInRegistries.ITEM.getValue(Arcana.id(tier));
        owner.setItemInHand(InteractionHand.MAIN_HAND, item.getDefaultInstance());
        var hit = new BlockHitResult(top, Direction.UP, worldBlock, false);
        test.assertTrue(UseBlockCallback.EVENT.invoker().interact(owner, test.getLevel(), InteractionHand.MAIN_HAND, hit).consumesAction(),
                "The registered item should place a broom: " + tier);
        return test.getLevel().getEntitiesOfClass(ArcanaBroom.class, new AABB(worldBlock).inflate(2), b -> b.stack().is(item))
                .stream().findFirst().orElseThrow(() -> test.assertionException("Expected placed broom: %s", tier));
    }

    private static void mount(GameTestHelper test, ArcanaBroom broom, ServerPlayer rider) {
        test.assertTrue(broom.interact(rider, InteractionHand.MAIN_HAND, broom.position()).consumesAction(), "Broom must accept a safe rider");
        test.assertTrue(rider.getVehicle() == broom && broom.getControllingPassenger() == null,
                "Input rider is mounted, but cannot become the network-authoritative vehicle driver");
        broom.positionRider(rider);
        seat(test, broom, rider);
    }

    private static void step(ArcanaBroom broom, ServerPlayer rider) {
        broom.commonTick();
        broom.tick();
        broom.positionRider(rider);
    }

    private static void seat(GameTestHelper test, ArcanaBroom broom, ServerPlayer rider) {
        test.assertTrue(rider.position().distanceToSqr(broom.position().add(0, .15, 0)) < 1e-12,
                "Actual rider coordinates must track the shared +.15 seat, not the old +.29 offset");
        test.assertTrue(Math.abs(rider.getBoundingBox().minY - rider.getY()) < 1e-8, "Seat also positions the actual AABB");
    }
}
