package dev.mcharry.arcana.entity;

import dev.mcharry.arcana.Arcana;
import java.util.Comparator;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class DecorationInteraction extends Interaction {
    private static final String KIND = "arcana_furniture_kind";
    private static final String SEAT_YAW = "arcana_seat_yaw";
    private static final String SEAT_OFFSET = "arcana_seat_offset";
    private static final String TABLE = "table";
    private static final String SEAT = "seat";
    public static final EntityType<DecorationInteraction> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE,
            Arcana.id("decoration_interaction"), EntityType.Builder.of(DecorationInteraction::new, MobCategory.MISC)
                    .sized(1, 1).clientTrackingRange(8).noLootTable()
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("decoration_interaction"))));

    private String kind = "";
    private float seatYaw;
    private double seatOffset = .52;

    public DecorationInteraction(EntityType<? extends DecorationInteraction> type, Level level) {
        super(type, level);
    }

    public static void init() {
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (hand != InteractionHand.MAIN_HAND || player.isSpectator() || player.isShiftKeyDown()
                    || !(level instanceof ServerLevel server)) return InteractionResult.PASS;
            var block = hit.getBlockPos();
            var state = level.getBlockState(block);
            var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
            if (!state.is(Blocks.BARRIER) && (!id.getNamespace().equals(Arcana.MOD_ID) || !id.getPath().startsWith("decor/"))) {
                return InteractionResult.PASS;
            }
            Vec3 center = Vec3.atBottomCenterOf(block).add(0, .8, 0);
            var table = server.getEntitiesOfClass(DecorationInteraction.class, new AABB(center, center).inflate(.22),
                            entity -> TABLE.equals(entity.kind) && entity.distanceToSqr(center) <= .22 * .22)
                    .stream().min(Comparator.comparingDouble(entity -> entity.distanceToSqr(center))).orElse(null);
            return table == null ? InteractionResult.PASS : table.openTable(player);
        });
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand, Vec3 location) {
        if (hand != InteractionHand.MAIN_HAND || player.isSpectator() || player.isShiftKeyDown()) return InteractionResult.PASS;
        if (level().isClientSide()) return InteractionResult.SUCCESS;
        if (TABLE.equals(kind)) return openTable(player);
        if (SEAT.equals(kind) && !player.isPassenger() && !isVehicle() && player.startRiding(this)) {
            player.lookAt(EntityAnchorArgument.Anchor.EYES,
                    player.getEyePosition().add(Vec3.directionFromRotation(0, seatYaw).scale(5)));
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }

    private InteractionResult openTable(Player player) {
        var access = ContainerLevelAccess.create(level(), blockPosition());
        player.openMenu(new SimpleMenuProvider((menuId, inventory, owner) -> new CraftingMenu(menuId, inventory, access) {
            @Override
            public boolean stillValid(Player viewer) {
                return DecorationInteraction.this.isAlive() && viewer.level() == level()
                        && viewer.distanceToSqr(DecorationInteraction.this) <= 64;
            }
        }, Component.literal("工作桌")));
        return InteractionResult.SUCCESS;
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return SEAT.equals(kind) && passenger instanceof Player && !isVehicle();
    }

    @Override
    protected void positionRider(Entity passenger, MoveFunction mover) {
        mover.accept(passenger, getX(), getY() + seatOffset, getZ());
    }

    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity rider) {
        for (int angle : new int[]{0, 90, -90, 180}) {
            Vec3 feet = position().add(Vec3.directionFromRotation(0, seatYaw + angle).scale(.75)).add(0, .1, 0);
            if (level().noCollision(rider, rider.getBoundingBox().move(feet.subtract(rider.position())))) return feet;
        }
        return super.getDismountLocationForPassenger(rider);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        String savedKind = input.getStringOr(KIND, "");
        kind = TABLE.equals(savedKind) || SEAT.equals(savedKind) ? savedKind : "";
        seatYaw = input.getFloatOr(SEAT_YAW, getYRot());
        seatOffset = input.getDoubleOr(SEAT_OFFSET, input.getBooleanOr("arcana_seat_integrated", false) ? .43 : .52);
        if (!Double.isFinite(seatOffset) || seatOffset < 0 || seatOffset > 1) seatOffset = .52;
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        output.putString(KIND, kind);
        output.putFloat(SEAT_YAW, seatYaw);
        output.putDouble(SEAT_OFFSET, seatOffset);
    }
}
