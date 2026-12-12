package dev.mcharry.arcana.nature.care;

import dev.mcharry.arcana.beast.aerie.AerieBeast;
import dev.mcharry.arcana.beast.bird.FieldBird;
import dev.mcharry.arcana.beast.classroom.ClassroomMob;
import dev.mcharry.arcana.beast.coast.CoastBeast;
import dev.mcharry.arcana.beast.den.DenBeast;
import dev.mcharry.arcana.beast.lake.LakeAnimal;
import dev.mcharry.arcana.beast.marsh.Dugbog;
import dev.mcharry.arcana.beast.marsh.Grindylow;
import dev.mcharry.arcana.beast.marsh.Plimpy;
import dev.mcharry.arcana.beast.reserve.ReserveBeast;
import dev.mcharry.arcana.beast.sky.Hippogriff;
import dev.mcharry.arcana.beast.trail.TrailBeast;
import dev.mcharry.arcana.beast.vale.ValeBeast;
import dev.mcharry.arcana.beast.wood.WoodBeast;
import dev.mcharry.arcana.effect.SpellEffects;
import java.util.List;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUtils;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;

public final class NatureCare {
    private NatureCare() {}

    public static void init() {
        // Some beasts handle every click, even if the held item isn't a lesson prop.
        // Claim this hand before mobInteract on both sides, including rejected treatments:
        // otherwise clicking a full-health beast can use the medicine on the player instead.
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            ItemStack stack = player.getItemInHand(hand);
            if (!(stack.getItem() instanceof Medicine medicine) || !(entity instanceof LivingEntity target))
                return InteractionResult.PASS;
            if (!player.isSpectator()) medicine.interactLivingEntity(stack, player, target, hand);
            return InteractionResult.SUCCESS;
        });
    }

    private static boolean patient(LivingEntity target) {
        if (target instanceof DenBeast den) return den.stage() == DenBeast.Stage.IDLE;
        if (target instanceof ReserveBeast reserve) return reserve.phase() == ReserveBeast.Phase.IDLE;
        if (target instanceof ClassroomMob classroom) return classroom.canPossessNow();
        if (target instanceof CoastBeast coast) return coast.canPossessNow();
        if (target instanceof AerieBeast bird) return bird.posture() != AerieBeast.EMBERS;
        return target instanceof Animal || target instanceof FieldBird || target instanceof LakeAnimal
                || target instanceof Dugbog || target instanceof Grindylow || target instanceof Plimpy
                || target instanceof Hippogriff || target instanceof TrailBeast || target instanceof ValeBeast
                || target instanceof WoodBeast;
    }

    private static boolean free(LivingEntity entity) {
        return entity.isAlive() && !entity.isSpectator() && !SpellEffects.restrained(entity) && !SpellEffects.isProxy(entity);
    }

    private static Item.Properties hint(Item.Properties props, String key) {
        return props.component(DataComponents.LORE, new ItemLore(List.of(Component.translatable("arcana.care." + key))));
    }

    public static final class Medicine extends Item {
        private final int health;
        public Medicine(Properties props, int health, String key) {
            super(hint(props, key));
            this.health = health;
        }

        private InteractionResult treat(ItemStack stack, Player player, LivingEntity target) {
            if (stack.isEmpty() || !free(player) || !free(target) || target.getHealth() >= target.getMaxHealth())
                return InteractionResult.PASS;
            if (player.level() instanceof ServerLevel level) {
                float before = target.getHealth();
                target.heal(health);
                if (target.getHealth() <= before) return InteractionResult.PASS;
                stack.consume(1, player);
                level.sendParticles(ParticleTypes.HEART, target.getX(), target.getEyeY(), target.getZ(), 3, .2, .1, .2, .01);
            }
            return InteractionResult.SUCCESS;
        }

        @Override public InteractionResult use(Level level, Player player, InteractionHand hand) {
            return treat(player.getItemInHand(hand), player, player);
        }

        @Override public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target, InteractionHand hand) {
            return patient(target) ? treat(stack, player, target) : InteractionResult.PASS;
        }
    }

    public static final class Syrup extends Item {
        public Syrup(Properties props) { super(hint(props, "syrup")); }

        @Override public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (!free(player) || !(player.hasEffect(MobEffects.NAUSEA) || player.hasEffect(MobEffects.POISON)))
                return InteractionResult.PASS;
            if (!level.isClientSide()) {
                player.removeEffect(MobEffects.NAUSEA);
                player.removeEffect(MobEffects.POISON);
                if (!player.hasInfiniteMaterials()) player.setItemInHand(hand, ItemUtils.createFilledResult(
                        player.getItemInHand(hand), player, Items.GLASS_BOTTLE.getDefaultInstance()));
            }
            return InteractionResult.SUCCESS;
        }
    }
}
