package dev.mcharry.arcana.preview.director;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.client.ArcanaClient;
import dev.mcharry.arcana.client.AvatarMotionState;
import dev.mcharry.arcana.entity.ArcanaBroom;
import dev.mcharry.arcana.entity.DecorationInteraction;
import dev.mcharry.arcana.item.ArcanaItems;
import dev.mcharry.arcana.preview.capture.PreviewCapture;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/** One isolated owner, actual gameplay interactions, no player or vehicle teleports. */
public final class RidingPreview {
    private static final Identifier CHAIR = Identifier.fromNamespaceAndPath("arcana", "decor/chair");
    private static final Identifier CHAIR_UP = Identifier.fromNamespaceAndPath("arcana", "furniture/chair/up");
    private static final Identifier BROOM = Identifier.fromNamespaceAndPath("arcana", "nimbus_1000");
    private static final double CHAIR_FEET = .0951910649195;
    private static final double BROOM_FEET = .15;
    private static final double NIMBUS_MODEL_Y = -.5535;
    private static final double SEAT_EPS = 1e-6;
    private static volatile RidingPreview current;

    private enum Step { PREPARE, READY, CHAIR_USE, CHAIR_IDLE, CHAIR_OFF, BROOM_PLACE, BROOM_MOUNT, BROOM_IDLE, DRIVE, COAST }
    private record Fixture(BlockPos chair, Direction facing) { }
    private record Sample(int vehicle, boolean broom, Vec3 base, Vec3 feet, float yaw, boolean forward) { }
    private record RenderPair(Vec3 position, float partial, boolean insideTick, float yaw) { }

    private final IntegratedServer server;
    private final UUID owner;
    private final Path save;
    private final ConcurrentLinkedQueue<Sample> samples = new ConcurrentLinkedQueue<>();
    private Step step = Step.PREPARE;
    private int age, chairId = -1, broomId = -1, expectedBroomId = -1;
    private CompletableFuture<Fixture> preparing;
    private CompletableFuture<Void> giving;
    private Fixture fixture;
    private Vec3 broomSpawn;
    private boolean shiftDown, forwardDown;
    private int chairTicks, chairFrames, broomTicks, broomIdleTicks, forwardTicks, afterReleaseTicks, restingTicks;
    private Vec3 firstBase, previousBase;
    private float firstYaw;
    private double displacement, largestTurn, chairFeetY, broomFeetY;
    private RenderPair avatarFrame, broomFrame;
    private AvatarRenderState riderModelState;
    private final Method broomRenderY;
    private int submittedModels;
    private double submittedModelY;
    private Vec3 lastPaint;
    private int pairedFrames, movingFrames, fractionalFrames, interpolationStarts, interpolationSettles, lastSettledStart;
    private float firstPaintYaw;
    private double maxPairError, paintTurn;
    private String badRender;

    RidingPreview(IntegratedServer server, UUID owner, Path save) {
        this.server = server;
        this.owner = owner;
        this.save = save;
        try {
            // The added model field is required for riding, not for rebuilding the earlier grip/QTE mode.
            broomRenderY = AvatarMotionState.class.getMethod("arcana$broomRenderY");
        } catch (NoSuchMethodException error) {
            throw new IllegalStateException("The frozen riding release lacks its production avatar model trace", error);
        }
        current = this;
    }

    boolean tick(Minecraft client) {
        age++;
        require(ArcanaClient.worldInput(client) && client.player != null && client.level != null && client.gameMode != null
                        && client.hasSingleplayerServer() && client.getSingleplayerServer() == server,
                "Riding input lost the isolated owning client");
        require(age < (step == Step.PREPARE || step == Step.READY ? 400 : 200), "Timed out during " + step);
        require(badRender == null, badRender);
        consumeServerSamples();
        var player = client.player;
        var ride = player.getVehicle();
        switch (step) {
            case PREPARE -> {
                if (preparing == null && player.onGround()) preparing = onServer(this::prepare);
                if (preparing != null && preparing.isDone()) {
                    fixture = preparing.join();
                    client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                    next(Step.READY);
                }
            }
            case READY -> {
                if (client.level.getBlockState(fixture.chair()).isAir() || client.level.getBlockState(fixture.chair().above()).isAir()
                        || !client.levelRenderer.isSectionCompiledAndVisible(fixture.chair(), 0)
                        || client.gameMode.getPlayerMode() != GameType.CREATIVE) return false;
                section("riding-chair");
                next(Step.CHAIR_USE);
            }
            case CHAIR_USE -> {
                if (age < 15) return false;
                useBlock(client, fixture.chair(), Vec3.atBottomCenterOf(fixture.chair()).add(0, .48, 0), Direction.UP);
                next(Step.CHAIR_IDLE);
            }
            case CHAIR_IDLE -> {
                if (!(ride instanceof DecorationInteraction)) return false;
                chairId = ride.getId();
                if (age < 40 || chairTicks < 18 || chairFrames < 6) return false;
                nearSeat(player.position().subtract(Vec3.atBottomCenterOf(fixture.chair())), CHAIR_FEET, "client chair");
                System.out.println("ARCANA_PREVIEW_RIDE_CHAIR feet_delta=" + chairFeetY + " expected=" + CHAIR_FEET + " server_ticks=" + chairTicks
                        + " seated_frames=" + chairFrames + " vehicle=" + chairId);
                require(client.options.keyShift.isDefault(), "Hidden fixture needs the default dismount binding");
                key(client, InputConstants.KEY_LSHIFT, InputConstants.PRESS);
                shiftDown = true;
                next(Step.CHAIR_OFF);
            }
            case CHAIR_OFF -> {
                if (shiftDown && (age >= 4 || ride == null)) {
                    key(client, InputConstants.KEY_LSHIFT, InputConstants.RELEASE);
                    shiftDown = false;
                }
                if (ride != null || !player.onGround() || age < 12) return false;
                giving = onServer(() -> {
                    var serverPlayer = serverPlayer();
                    require(!serverPlayer.isPassenger(), "The server did not acknowledge the chair dismount");
                    var stack = BuiltInRegistries.ITEM.getValue(BROOM).getDefaultInstance();
                    require(ArcanaItems.isBroom(stack), "Missing production Nimbus 1000 item");
                    MagicStage.setHeldItem(serverPlayer, stack);
                    return null;
                });
                section("riding-broom");
                next(Step.BROOM_PLACE);
            }
            case BROOM_PLACE -> {
                if (!giving.isDone() || !ArcanaItems.isBroom(player.getMainHandItem()) || age < 14) return false;
                giving.join();
                BlockPos ground = player.blockPosition().relative(fixture.facing(), 2).below();
                require(!client.level.getBlockState(ground).isAir(), "Broom placement requires an actual flat floor block");
                Vec3 hit = Vec3.atBottomCenterOf(ground.above());
                broomSpawn = hit.add(0, .3, 0);
                useBlock(client, ground, hit, Direction.UP);
                next(Step.BROOM_MOUNT);
            }
            case BROOM_MOUNT -> {
                var brooms = client.level.getEntitiesOfClass(ArcanaBroom.class, new AABB(broomSpawn, broomSpawn).inflate(1),
                        broom -> !broom.stack().isEmpty());
                if (brooms.isEmpty()) return false;
                require(brooms.size() == 1, "The fixture should contain exactly one newly placed Nimbus broom");
                var broom = brooms.getFirst();
                expectedBroomId = broom.getId();
                client.gameMode.interact(player, broom, new EntityHitResult(broom, broom.position().add(0, .12, 0)), InteractionHand.MAIN_HAND);
                next(Step.BROOM_IDLE);
            }
            case BROOM_IDLE -> {
                if (!(ride instanceof ArcanaBroom broom)) return false;
                require(broom.getId() == expectedBroomId, "Client mounted an unexpected vehicle");
                broomId = broom.getId();
                if (age < 34 || broomIdleTicks < 12 || pairedFrames < 6) return false;
                require(client.mouseHandler.isMouseGrabbed() && client.options.keyUp.isDefault(),
                        "Native flight requires grabbed game mouse and default W binding");
                key(client, InputConstants.KEY_W, InputConstants.PRESS);
                forwardDown = true;
                next(Step.DRIVE);
            }
            case DRIVE -> {
                require(ride instanceof ArcanaBroom && ride.getId() == broomId && client.options.keyUp.isDown(),
                        "Broom drive lost the mounted client or native forward key");
                if (age >= 12 && age < 24) {
                    var mouse = client.mouseHandler;
                    mouse.onMove(client.getWindow().handle(), mouse.xpos(), mouse.ypos(), 26, 0);
                    mouse.handleAccumulatedMovement();
                }
                if (age >= 30) {
                    key(client, InputConstants.KEY_W, InputConstants.RELEASE);
                    forwardDown = false;
                    next(Step.COAST);
                }
            }
            case COAST -> {
                require(ride instanceof ArcanaBroom && ride.getId() == broomId && !client.options.keyUp.isDown(),
                        "Broom coast lost the mounted client or native key release");
                if (age < 40) return false;
                nearSeat(player.position().subtract(ride.position()), BROOM_FEET, "client broom");
                require(forwardTicks >= 12 && afterReleaseTicks >= 20 && restingTicks >= 6
                                && displacement >= 4 && largestTurn >= 16,
                        "No authoritative forward/turn/release: forward=" + forwardTicks + " release=" + afterReleaseTicks
                                + " rest=" + restingTicks + " displacement=" + displacement + " turn=" + largestTurn);
                require(interpolationStarts >= 8 && interpolationSettles >= 6 && movingFrames >= 8 && fractionalFrames >= 4 && paintTurn >= 16,
                        "Insufficient real packet/paired interpolated frames: starts=" + interpolationStarts + " settles="
                                + interpolationSettles + " moves=" + movingFrames + " fractional=" + fractionalFrames + " turn=" + paintTurn);
                require(submittedModels >= 6, "Production avatar setupRotations did not submit the seated Nimbus model");
                System.out.println("ARCANA_PREVIEW_RIDE_BROOM feet_delta=" + broomFeetY + " expected=" + BROOM_FEET + " server_ticks=" + broomTicks
                        + " idle_ticks=" + broomIdleTicks + " forward_ticks=" + forwardTicks + " release_ticks=" + afterReleaseTicks
                        + " rest_ticks=" + restingTicks + " distance=" + displacement + " turn_degrees=" + largestTurn);
                System.out.println("ARCANA_PREVIEW_RIDE_RENDER paired_frames=" + pairedFrames + " moving_frames=" + movingFrames
                        + " sub_tick_frames=" + fractionalFrames + " max_pair_error=" + maxPairError + " turn_degrees=" + paintTurn
                        + " interp_start=" + interpolationStarts + " interp_settled=" + interpolationSettles
                        + " model_y=" + submittedModelY + " model_frames=" + submittedModels + " remote_client=false");
                return true;
            }
        }
        if (broomId >= 0 && ride instanceof ArcanaBroom broom && interpolationStarts > lastSettledStart
                && !broom.getInterpolation().hasActiveInterpolation()) {
            interpolationSettles++;
            lastSettledStart = interpolationStarts;
        }
        return false;
    }

    private Fixture prepare() throws Exception {
        var player = serverPlayer();
        var level = player.level();
        require(server.isSameThread() && !server.isPublished() && server.getPlayerList().getPlayerCount() == 1
                        && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(save) && level == server.overworld()
                        && level.getChunkSource().getGenerator() instanceof FlatLevelSource,
                "Riding stage may only touch the copied unpublished flat world");
        var origin = player.blockPosition();
        Direction facing = Direction.fromYRot(player.getYRot());
        var chair = origin.relative(facing, 2);
        require(level.getBlockState(chair).isAir() && level.getBlockState(chair.above()).isAir(), "Natural spawn cannot fit the fixture chair");
        level.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
        level.getGameRules().set(GameRules.ADVANCE_TIME, false, server);
        level.getGameRules().set(GameRules.ADVANCE_WEATHER, false, server);
        server.clockManager().setTotalTicks(level.registryAccess().getOrThrow(WorldClocks.OVERWORLD), 4500L);
        level.getWeatherData().setRaining(false);
        level.getWeatherData().setThundering(false);
        level.setRainLevel(0);
        level.setThunderLevel(0);
        // Ground markings only; leave the movement lane, chair footprint and dismount height unchanged.
        for (int along = -2; along <= 24; along++) for (int side = -12; side <= 12; side++) {
            BlockPos floor = origin.relative(facing, along).relative(facing.getClockWise(), side).below();
            if (!level.hasChunkAt(floor) || level.getBlockState(floor).isAir()) continue;
            var material = along % 4 == 0 ? Blocks.POLISHED_DEEPSLATE : side % 4 == 0 ? Blocks.OCHRE_FROGLIGHT : Blocks.DEEPSLATE_TILES;
            level.setBlock(floor, material.defaultBlockState(), 3);
        }
        level.setBlock(chair, BuiltInRegistries.BLOCK.getValue(CHAIR).defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, facing), 3);
        level.setBlock(chair.above(), BuiltInRegistries.BLOCK.getValue(CHAIR_UP).defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, facing), 3);
        player.setGameMode(GameType.CREATIVE);
        player.getAbilities().flying = false;
        player.onUpdateAbilities();
        MagicStage.setHeldItem(player, ItemStack.EMPTY);
        return new Fixture(chair, facing);
    }

    /** End-of-tick observations are copies; the observer never drives rider or mount coordinates. */
    static void observeServerTick(net.minecraft.server.MinecraftServer server) {
        var scene = current;
        if (scene == null || scene.server != server) return;
        var player = server.getPlayerList().getPlayer(scene.owner);
        if (player == null) return;
        var mount = player.getVehicle();
        if (mount instanceof ArcanaBroom || mount instanceof DecorationInteraction) {
            scene.samples.add(new Sample(mount.getId(), mount instanceof ArcanaBroom, mount.position(), player.position(),
                    mount.getYRot(), player.getLastClientInput().forward()));
        }
    }

    private void consumeServerSamples() {
        for (Sample sample; (sample = samples.poll()) != null;) {
            if (!sample.broom()) {
                if (step != Step.CHAIR_IDLE || chairId < 0) continue;
                require(sample.vehicle() == chairId, "Chair vehicle disagrees with the server");
                Vec3 delta = sample.feet().subtract(Vec3.atBottomCenterOf(fixture.chair()));
                nearSeat(delta, CHAIR_FEET, "server chair");
                chairFeetY = delta.y;
                nearSeat(sample.feet().subtract(sample.base()), 0, "server chair mount");
                chairTicks++;
                continue;
            }
            if (broomId < 0) continue;
            require(sample.vehicle() == broomId, "Client and server are tracking different brooms");
            Vec3 delta = sample.feet().subtract(sample.base());
            nearSeat(delta, BROOM_FEET, "server broom");
            broomFeetY = delta.y;
            broomTicks++;
            if (firstBase == null) {
                firstBase = previousBase = sample.base();
                firstYaw = sample.yaw();
            }
            double stepLength = sample.base().distanceTo(previousBase);
            previousBase = sample.base();
            require(stepLength <= .70, "Authoritative Nimbus jumped more than its movement limit: " + stepLength);
            displacement = Math.max(displacement, sample.base().distanceTo(firstBase));
            largestTurn = Math.max(largestTurn, Math.abs(Mth.wrapDegrees(sample.yaw() - firstYaw)));
            if (sample.forward()) forwardTicks++;
            else if (forwardTicks == 0) {
                require(stepLength < SEAT_EPS, "The idle broom moved before native forward input");
                broomIdleTicks++;
            } else {
                afterReleaseTicks++;
                restingTicks = stepLength <= .02 ? restingTicks + 1 : 0;
            }
        }
    }

    public static void observeInterpolation(ArcanaBroom broom, InterpolationHandler handler) {
        var scene = current;
        if (scene != null && broom.level().isClientSide() && broom.getId() == scene.broomId
                && handler.hasActiveInterpolation() && broom.getInterpolation().hasActiveInterpolation()) scene.interpolationStarts++;
    }

    public static void observeAvatar(Avatar avatar, AvatarRenderState state, float partial) {
        var scene = current;
        if (scene == null || !avatar.getUUID().equals(scene.owner) || !state.isPassenger || state.isInvisible) return;
        var ride = avatar.getVehicle();
        if (ride instanceof DecorationInteraction && scene.step == Step.CHAIR_IDLE) {
            if (scene.chairTicks >= 4) scene.chairFrames++;
        } else if (ride instanceof ArcanaBroom && ride.getId() == scene.broomId) {
            scene.avatarFrame = new RenderPair(effectivePosition(state), partial, false, 0);
            scene.riderModelState = state;
        }
    }

    public static void observeRiderModel(AvatarRenderState state) {
        var scene = current;
        if (scene == null || state != scene.riderModelState) return;
        try {
            double offset = ((Number) scene.broomRenderY.invoke(state)).doubleValue();
            if (!Double.isFinite(offset) || Math.abs(offset - NIMBUS_MODEL_Y) > 1e-5) {
                scene.badRender = "Incorrect production Nimbus model-space offset: " + offset;
            } else {
                scene.submittedModelY = offset;
                scene.submittedModels++;
            }
        } catch (ReflectiveOperationException error) {
            scene.badRender = "Could not observe the actual avatar rotation submission: " + error;
        }
    }

    public static void observeBroom(ArcanaBroom broom, EntityRenderState state, float partial) {
        var scene = current;
        if (scene == null || broom.getId() != scene.broomId || state.isInvisible || broom.stack().isEmpty()) return;
        Vec3 position = effectivePosition(state);
        boolean insideTick = position.distanceToSqr(broom.getPosition(0)) > 1e-8 && position.distanceToSqr(broom.getPosition(1)) > 1e-8;
        scene.broomFrame = new RenderPair(position, partial, insideTick, broom.getYRot(partial));
    }

    /** Invoked after the same native frame; never pair a stored state from two different frames. */
    public static void afterRender() {
        var scene = current;
        if (scene == null) return;
        RenderPair mount = scene.broomFrame, rider = scene.avatarFrame;
        scene.broomFrame = scene.avatarFrame = null;
        scene.riderModelState = null;
        if (scene.broomIdleTicks < 4 || mount == null || rider == null || mount.partial() != rider.partial()) return;
        Vec3 delta = rider.position().subtract(mount.position());
        double error = delta.subtract(0, BROOM_FEET, 0).length();
        if (!Double.isFinite(error) || error > .08) scene.badRender = "Local rendered rider diverged from the same-frame broom: " + delta;
        scene.maxPairError = Math.max(scene.maxPairError, error);
        if (scene.pairedFrames++ == 0) scene.firstPaintYaw = mount.yaw();
        scene.paintTurn = Math.max(scene.paintTurn, Math.abs(Mth.wrapDegrees(mount.yaw() - scene.firstPaintYaw)));
        if (scene.lastPaint != null && mount.position().distanceToSqr(scene.lastPaint) > 1e-6) {
            scene.movingFrames++;
            if (mount.insideTick()) scene.fractionalFrames++;
        }
        scene.lastPaint = mount.position();
    }

    PreviewDirector.CameraShot camera(float partial) {
        if (fixture == null) return null;
        var player = Minecraft.getInstance().player;
        if (player == null) return null;
        Vec3 focus = step.ordinal() < Step.BROOM_PLACE.ordinal() ? Vec3.atBottomCenterOf(fixture.chair())
                : player.getVehicle() instanceof ArcanaBroom broom ? broom.getPosition(partial) : player.getPosition(partial);
        Vec3 eye = focus.add(3.45, 2.5, 3.65);
        Vec3 delta = focus.add(0, .83, 0).subtract(eye);
        return new PreviewDirector.CameraShot(eye, (float) Math.toDegrees(Math.atan2(-delta.x, delta.z)),
                (float) -Math.toDegrees(Math.atan2(delta.y, Math.hypot(delta.x, delta.z))));
    }

    void close(Minecraft client) {
        current = null;
        if (shiftDown) key(client, InputConstants.KEY_LSHIFT, InputConstants.RELEASE);
        if (forwardDown) key(client, InputConstants.KEY_W, InputConstants.RELEASE);
    }

    private ServerPlayer serverPlayer() {
        var player = server.getPlayerList().getPlayer(owner);
        require(player != null && !player.hasDisconnected() && !server.isPublished(), "Isolated riding owner disconnected");
        return player;
    }

    private <T> CompletableFuture<T> onServer(Callable<T> action) {
        var result = new CompletableFuture<T>();
        server.execute(() -> {
            try { result.complete(action.call()); }
            catch (Exception error) { result.completeExceptionally(error); }
        });
        return result;
    }

    private static Vec3 effectivePosition(EntityRenderState state) {
        return new Vec3(state.x, state.y, state.z).add(state.passengerOffset == null ? Vec3.ZERO : state.passengerOffset);
    }

    private static void nearSeat(Vec3 delta, double y, String whose) {
        require(delta.subtract(0, y, 0).lengthSqr() <= SEAT_EPS * SEAT_EPS,
                "Incorrect " + whose + " feet: " + delta + " expected Y=" + y);
    }

    private static void useBlock(Minecraft client, BlockPos target, Vec3 hit, Direction face) {
        client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, target, false));
    }

    private static void key(Minecraft client, int key, int action) {
        client.keyboardHandler.keyPress(client.getWindow().handle(), action, new KeyEvent(key, 0, 0));
    }

    private static void section(String name) {
        PreviewCapture.section(name);
        System.out.println("ARCANA_PREVIEW_SECTION " + name);
    }

    private void next(Step next) { step = next; age = 0; }
    private static void require(boolean condition, String error) { if (!condition) throw new IllegalStateException(error); }
}
