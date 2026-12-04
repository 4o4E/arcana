package dev.mcharry.arcana.entity;

import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.decor.furniture.HubFurnitureBlocks;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.DismountHelper;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class DecorationInteraction extends Interaction {
    private static final String KIND = "arcana_furniture_kind";
    private static final String SEAT_YAW = "arcana_seat_yaw";
    private static final String SEAT_OFFSET = "arcana_seat_offset";
    private static final String SEAT_INTEGRATED = "arcana_seat_integrated";
    private static final String TABLE = "table";
    private static final String SEAT = "seat";
    private static final String PRIMARY_TAG = "arcana_hub_furniture";
    private static final String DISPLAY_TAG = "arcana_hub_display";
    private static final String BENCH_TAG = "arcana_hub_bench";
    private static final double LEGACY_DEFAULT_OFFSET = .52;
    private static final double LEGACY_INTEGRATED_OFFSET = .43;
    private static final double LEGACY_POSITION_EPSILON = 1e-4;
    private static final double[] EXIT_RADII = {.75, 1.25, 2};
    private static final int[] EXIT_YAWS = {0, 90, -90, 180, 45, -45, 135, -135};
    private static final int[] EXIT_Y = {0, 1, -1};

    public static final EntityType<DecorationInteraction> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE,
            Arcana.id("decoration_interaction"), EntityType.Builder.of(DecorationInteraction::new, MobCategory.MISC)
                    .sized(1, 1).clientTrackingRange(8).noLootTable()
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("decoration_interaction"))));

    private static final EntityDataAccessor<Boolean> TEMPORARY_RIDE = SynchedEntityData.defineId(DecorationInteraction.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> LEGACY_SEAT = SynchedEntityData.defineId(DecorationInteraction.class, EntityDataSerializers.BOOLEAN);
    private String kind = "";
    private float seatYaw;
    private double seatOffset = LEGACY_DEFAULT_OFFSET;
    private Boolean savedIntegrated;
    private RideSupport support;

    private record RideSupport(Object owner, Vec3 base, BooleanSupplier present) {}
    private record LegacyModel(SeatSurface surface, Display.BlockDisplay display) {}
    private record ProxySeat(SeatSurface surface, float yaw) {}

    private static final class LegacyProxySeats {
        static final Map<Identifier, ProxySeat> BY_ID = load();

        private static Map<Identifier, ProxySeat> load() {
            // The actual migrated Paper displays are fixed-state HubDeco proxies, not vanilla
            // carriers. Read the existing importer-owned IDs without changing that map or registry.
            var stream = DecorationInteraction.class.getResourceAsStream("/arcana/hub-decoration-map.json");
            if (stream == null) throw new IllegalStateException("Missing original hub decoration map");
            try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                var blocks = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("blocks");
                var result = new HashMap<Identifier, ProxySeat>();
                for (var surface : SeatSurface.values()) for (Direction old : Direction.Plane.HORIZONTAL) {
                    String state = "minecraft:" + surface.legacyBlock + "[facing=" + old.getSerializedName() + "]";
                    var entry = blocks.getAsJsonObject(state);
                    if (entry != null && entry.getAsJsonObject("properties").isEmpty()) {
                        result.put(Identifier.parse(entry.get("name").getAsString()),
                                new ProxySeat(surface, surface.yaw(old.getOpposite())));
                    }
                }
                return Map.copyOf(result);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read the original hub decoration map", e);
            }
        }
    }

    /** Physical tops of verified models, separate from Paper's serialized hitbox offsets. */
    public enum SeatSurface {
        CHAIR("anvil", "decor/chair", 9.75 / 16, 15.240594174626212),
        DIAGONAL_BENCH("lime_glazed_terracotta", "decor/table/45_bench", 7.875 / 16, 14.987675251121354);

        private final String legacyBlock;
        private final String nativeBlock;
        private final double surface;
        private final double avatarContact;

        SeatSurface(String legacyBlock, String nativeBlock, double surface, double contactModelY) {
            this.legacyBlock = legacyBlock;
            this.nativeBlock = nativeBlock;
            this.surface = surface;
            // Minecraft 26.3: HumanoidModel's riding leg pitch/yaw/roll is -81°/±18°/±4.5°;
            // the leg pivot is at model Y=12. Project the lower edge of the vanilla
            // pants mesh (0.25 px layer) onto each seat's forward lip to get contactModelY.
            // LivingEntityRenderer translates -1.501; AvatarRenderer scales to 15/16.
            this.avatarContact = (1.501 - contactModelY / 16) * (15.0 / 16);
        }

        double riderOffset() {
            return surface - avatarContact;
        }

        float yaw(Direction nativeFacing) {
            if (this == CHAIR) return nativeFacing.toYRot();
            return switch (nativeFacing) {
                case NORTH -> -135;
                case EAST -> -45;
                case SOUTH -> 45;
                case WEST -> 135;
                default -> Float.NaN;
            };
        }

        boolean matchesDisplay(BlockState state, float yaw) {
            var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
            if (id.getNamespace().equals(Arcana.MOD_ID) && id.getPath().startsWith("hub_state/")) {
                var proxy = LegacyProxySeats.BY_ID.get(id);
                return proxy != null && proxy.surface() == this && sameYaw(proxy.yaw(), yaw);
            }
            if (!state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return false;
            var facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (id.equals(Arcana.id(nativeBlock))) return sameYaw(yaw(facing), yaw);
            return id.equals(Identifier.withDefaultNamespace(legacyBlock)) && sameYaw(yaw(facing.getOpposite()), yaw);
        }
    }

    public DecorationInteraction(EntityType<? extends DecorationInteraction> type, Level level) {
        super(type, level);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(TEMPORARY_RIDE, false);
        builder.define(LEGACY_SEAT, false);
    }

    public static void init() {
        HubFurnitureBlocks.init();
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand, Vec3 location) {
        // Only seat sources claim an interaction on either side. Legacy tables and
        // their barriers remain passive; furniture does not replace the vanilla workshop.
        if (!legacySeat() || hand != InteractionHand.MAIN_HAND || player.isSpectator()
                || player.isShiftKeyDown() || player.isPassenger()) return InteractionResult.PASS;
        if (!(level() instanceof ServerLevel server)) return InteractionResult.SUCCESS_SERVER;
        if (isVehicle()) return InteractionResult.SUCCESS_SERVER; // a passenger restored from an old save
        var model = findLegacyModel(server);
        var base = position();
        float yaw = Float.isFinite(seatYaw) ? seatYaw : getYRot();
        double offset = model == null ? seatOffset : model.surface().riderOffset();
        return startRide(player, server, new RideSupport(getUUID(), base, () -> isAlive()
                && (model == null || model.display().isAlive())), yaw, offset);
    }

    public static InteractionResult sitAtBlock(Player player, ServerLevel level, BlockPos anchor, BlockState state,
                                               Vec3 seatCenter, float seatYaw, SeatSurface surface) {
        BlockPos owner = anchor.immutable();
        return startRide(player, level, new RideSupport(owner, seatCenter,
                () -> HubFurnitureBlocks.stillPresent(level, owner, state)), seatYaw, surface.riderOffset());
    }

    private static InteractionResult startRide(Player player, ServerLevel level, RideSupport support, float yaw, double offset) {
        if (player.isPassenger()) return InteractionResult.PASS;
        var position = support.base().add(0, offset, 0);
        if (!level.getEntitiesOfClass(DecorationInteraction.class, new AABB(position, position).inflate(.5),
                seat -> seat.temporaryRide() && seat.isVehicle() && seat.support != null
                        && seat.support.owner().equals(support.owner())).isEmpty()) return InteractionResult.SUCCESS_SERVER;
        if (!hasHeadClearance(level, player, position) || standingExit(level, player, support.base(), yaw) == null) {
            return InteractionResult.PASS;
        }
        var seat = new DecorationInteraction(TYPE, level);
        seat.getEntityData().set(TEMPORARY_RIDE, true);
        seat.support = support;
        seat.seatYaw = yaw;
        seat.setPos(position);
        seat.setYRot(yaw);
        seat.setWidth(.01F);
        seat.setHeight(.01F);
        seat.setNoGravity(true);
        seat.setPermanentlyInvulnerable(true);
        if (!level.addFreshEntity(seat) || !player.startRiding(seat)) {
            seat.discard();
            return InteractionResult.PASS;
        }
        seat.positionRider(player);
        // The angle is already known. lookAt needlessly round-trips through Minecraft's
        // approximate atan2 (e.g. -135 becomes -134.99725). The absolute rotation API
        // updates the local camera on a real ServerPlayer without teleporting the rider.
        float facing = Mth.wrapDegrees(yaw);
        player.forceSetRotation(facing, false, 0, false);
        player.setYBodyRot(facing);
        player.yHeadRotO = facing;
        player.yBodyRotO = facing;
        return InteractionResult.SUCCESS_SERVER;
    }

    private LegacyModel findLegacyModel(ServerLevel level) {
        if (!entityTags().contains(PRIMARY_TAG) || !Float.isFinite(seatYaw)) return null;
        if (Double.compare(seatOffset, LEGACY_DEFAULT_OFFSET) == 0 && !entityTags().contains(BENCH_TAG)) {
            // The same .52 occurs on ordinary horizontal piston benches and other seats.
            // Calibrate only a positively identified chair at its exact old display origin.
            var display = legacyDisplay(level, position().add(-.5, 0, -.5));
            if (display != null && SeatSurface.CHAIR.matchesDisplay(display.getBlockState(), seatYaw)) {
                return new LegacyModel(SeatSurface.CHAIR, display);
            }
        } else if (Double.compare(seatOffset, LEGACY_INTEGRATED_OFFSET) == 0 && entityTags().contains(BENCH_TAG)) {
            var towardTable = Vec3.directionFromRotation(0, seatYaw);
            if (Math.abs(Math.abs(towardTable.x) - Math.sqrt(.5)) > LEGACY_POSITION_EPSILON
                    || Math.abs(Math.abs(towardTable.z) - Math.sqrt(.5)) > LEGACY_POSITION_EPSILON) return null;
            var display = legacyDisplay(level, position().add(Math.copySign(.67, towardTable.x) - .5,
                    0, Math.copySign(.67, towardTable.z) - .5));
            if (display != null && SeatSurface.DIAGONAL_BENCH.matchesDisplay(display.getBlockState(), seatYaw)) {
                return new LegacyModel(SeatSurface.DIAGONAL_BENCH, display);
            }
        }
        return null;
    }

    private static boolean sameYaw(float expected, float actual) {
        return Math.abs(Mth.wrapDegrees(expected - actual)) < LEGACY_POSITION_EPSILON;
    }

    private static Display.BlockDisplay legacyDisplay(ServerLevel level, Vec3 origin) {
        List<Display.BlockDisplay> matches = level.getEntitiesOfClass(Display.BlockDisplay.class,
                new AABB(origin, origin).inflate(LEGACY_POSITION_EPSILON), display -> display.isAlive()
                        && display.entityTags().contains(DISPLAY_TAG)
                        && display.position().distanceToSqr(origin) < LEGACY_POSITION_EPSILON * LEGACY_POSITION_EPSILON);
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private boolean temporaryRide() {
        return getEntityData().get(TEMPORARY_RIDE);
    }

    private boolean legacySeat() {
        return getEntityData().get(LEGACY_SEAT);
    }

    @Override
    public boolean isPickable() {
        return legacySeat() && super.isPickable();
    }

    @Override
    public boolean shouldBeSaved() {
        return !temporaryRide() && super.shouldBeSaved();
    }

    @Override
    public boolean save(ValueOutput output) {
        return !temporaryRide() && super.save(output);
    }

    @Override
    public boolean saveAsPassenger(ValueOutput output) {
        return !temporaryRide() && super.saveAsPassenger(output);
    }

    @Override
    public boolean hasExactlyOnePlayerPassenger() {
        // ServerPlayer uses this predicate before writing its RootVehicle compound.
        return !temporaryRide() && super.hasExactlyOnePlayerPassenger();
    }

    @Override
    public void tick() {
        super.tick();
        if (!level().isClientSide() && temporaryRide() && (!isVehicle() || support == null
                || !support.present().getAsBoolean() || !hasHeadClearance(level(), (LivingEntity) getFirstPassenger(), position()))) {
            ejectPassengers();
            discard();
        }
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return (temporaryRide() || legacySeat()) && passenger instanceof Player && !isVehicle();
    }

    @Override
    public Vec3 getPassengerRidingPosition(Entity passenger) {
        return temporaryRide() ? position() : position().add(0, seatOffset, 0);
    }

    @Override
    protected void positionRider(Entity passenger, MoveFunction mover) {
        Vec3 rider = getPassengerRidingPosition(passenger);
        mover.accept(passenger, rider.x, rider.y, rider.z);
    }

    private static boolean hasHeadClearance(Level level, LivingEntity rider, Vec3 position) {
        var standing = rider.getDimensions(Pose.STANDING);
        Vec3 eye = position.add(0, rider.getEyeHeight(Pose.STANDING), 0);
        // The native collider can overlap the seated rider's lower standing bounds,
        // including the floor at the bench's slightly negative visual origin. Keep
        // vanilla dimensions and eye clearance, not a noPhysics player or tiny AABB.
        return level.noBlockCollision(rider, AABB.ofSize(eye, standing.width() * .8, .10, standing.width() * .8), false);
    }

    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity rider) {
        Vec3 base = support == null ? position() : support.base();
        Vec3 safe = standingExit(level(), rider, base, seatYaw);
        if (safe != null) return safe;
        // The checked exit may since have been blocked. Use vanilla fallback, but
        // don't send a dismounted passenger into a floor below the seat's datum.
        Vec3 fallback = super.getDismountLocationForPassenger(rider);
        return new Vec3(fallback.x, Math.max(fallback.y, base.y), fallback.z);
    }

    private static Vec3 standingExit(Level level, LivingEntity rider, Vec3 base, float yaw) {
        var standing = rider.getDimensions(Pose.STANDING);
        for (double radius : EXIT_RADII) for (int angle : EXIT_YAWS) {
            Vec3 horizontal = base.add(Vec3.directionFromRotation(0, yaw + angle).scale(radius));
            for (int dy : EXIT_Y) {
                BlockPos block = BlockPos.containing(horizontal.add(0, dy, 0));
                if (!level.isLoaded(block) || !level.getFluidState(block).isEmpty()) continue;
                double floor = level.getBlockFloorHeight(block);
                if (!DismountHelper.isBlockFloorValid(floor) || Math.abs(dy + floor) > 1.001) continue;
                Vec3 feet = new Vec3(horizontal.x, block.getY() + floor, horizontal.z);
                AABB volume = standing.makeBoundingBox(feet);
                if (DismountHelper.canDismountTo(level, feet, rider, Pose.STANDING)
                        && level.noCollision(rider, volume)
                        && !level.noBlockCollision(rider, volume.move(0, -.02, 0), false)) return feet;
            }
        }
        return null;
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        String savedKind = input.getStringOr(KIND, "");
        kind = TABLE.equals(savedKind) || SEAT.equals(savedKind) ? savedKind : "";
        getEntityData().set(LEGACY_SEAT, SEAT.equals(kind));
        seatYaw = input.getFloatOr(SEAT_YAW, getYRot());
        savedIntegrated = input.read(SEAT_INTEGRATED, Codec.BOOL).orElse(null);
        seatOffset = input.getDoubleOr(SEAT_OFFSET, Boolean.TRUE.equals(savedIntegrated)
                ? LEGACY_INTEGRATED_OFFSET : LEGACY_DEFAULT_OFFSET);
        if (!Double.isFinite(seatOffset) || seatOffset < 0 || seatOffset > 1) seatOffset = LEGACY_DEFAULT_OFFSET;
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        output.putString(KIND, kind);
        output.putFloat(SEAT_YAW, seatYaw);
        output.putDouble(SEAT_OFFSET, seatOffset);
        if (savedIntegrated != null) output.putBoolean(SEAT_INTEGRATED, savedIntegrated);
    }
}
