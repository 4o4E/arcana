package dev.mcharry.arcana.gear;

import dev.mcharry.arcana.Arcana;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public final class Quidditch {
    public static final EntityType<QuidditchBall> BALL = Registry.register(BuiltInRegistries.ENTITY_TYPE,
            Arcana.id("quidditch_ball"), EntityType.Builder.of(QuidditchBall::new, MobCategory.MISC)
                    .sized(.80f, .80f).clientTrackingRange(8).updateInterval(1).fireImmune().noSummon().noLootTable()
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Arcana.id("quidditch_ball"))));
    private static final int LOCAL_BALL_LIMIT = 48;
    private static boolean initialized;

    private Quidditch() {}

    public static void init() {
        if (initialized) return;
        initialized = true;
        UseItemCallback.EVENT.register((player, level, hand) -> release(player, hand));
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            var stack = player.getItemInHand(hand);
            if (!canUse(player, hand) || QuidditchBall.Kind.of(stack) == null) return InteractionResult.PASS;
            if (!level.mayInteract(player, hit.getBlockPos())
                    || !player.mayUseItemAt(hit.getBlockPos().relative(hit.getDirection()), hit.getDirection(), stack)) {
                return InteractionResult.FAIL;
            }
            return release(player, hand);
        });
        AttackEntityCallback.EVENT.register((player, level, hand, target, hit) -> {
            if (!(target instanceof QuidditchBall ball) || !canUse(player, hand)) return InteractionResult.PASS;
            if (ball.kind() != QuidditchBall.Kind.BLUDGER || !player.isShiftKeyDown()) return InteractionResult.FAIL;
            if (player instanceof ServerPlayer serverPlayer) {
                return ball.recover(serverPlayer) ? InteractionResult.SUCCESS_SERVER : InteractionResult.FAIL;
            }
            return InteractionResult.SUCCESS;
        });
    }

    static boolean canUse(Player player, InteractionHand hand) {
        return hand == InteractionHand.MAIN_HAND && player.isAlive() && !player.isSpectator();
    }

    static InteractionResult release(Player player, InteractionHand hand) {
        if (!canUse(player, hand)) return InteractionResult.PASS;
        var stack = player.getItemInHand(hand);
        var kind = QuidditchBall.Kind.of(stack);
        if (kind == null) return InteractionResult.PASS;
        if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResult.SUCCESS;

        var level = serverPlayer.level();
        Vec3 eye = player.getEyePosition();
        Vec3 direction = player.getLookAngle();
        if (level.getEntitiesOfClass(QuidditchBall.class, new AABB(eye, eye).inflate(64)).size() >= LOCAL_BALL_LIMIT) {
            notice(serverPlayer, "附近场上的球已达到上限");
            return InteractionResult.FAIL;
        }
        var ball = BALL.create(level, EntitySpawnReason.SPAWN_ITEM_USE);
        if (ball == null) return InteractionResult.FAIL;
        Vec3 center = eye.add(direction.scale(.95));
        Vec3 launch = center.add(0, -kind.size * .5, 0);
        ball.launch(stack.copyWithCount(1), launch, direction.scale(kind == QuidditchBall.Kind.QUAFFLE ? 1.08 : .48), player);
        if (!ball.traversable(ball.getBoundingBox()) || !level.mayInteract(player, BlockPos.containing(launch))
                || !level.noCollision(ball, ball.getBoundingBox())
                || level.clip(new ClipContext(eye, center, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
                        .getType() != HitResult.Type.MISS
                || !level.addFreshEntity(ball)) {
            notice(serverPlayer, "这里没有足够空间放球");
            return InteractionResult.FAIL;
        }
        // Transfer the ball rather than copying it, including in creative mode.
        player.setItemInHand(hand, stack.getCount() == 1 ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - 1));
        return InteractionResult.SUCCESS_SERVER;
    }

    static void notice(ServerPlayer player, String message) {
        player.sendSystemMessage(Component.literal(message), true);
    }
}
