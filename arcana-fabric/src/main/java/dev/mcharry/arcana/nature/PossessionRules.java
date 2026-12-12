package dev.mcharry.arcana.nature;

import dev.mcharry.arcana.beast.aerie.AerieBeast;
import dev.mcharry.arcana.beast.classroom.ClassroomMob;
import dev.mcharry.arcana.beast.coast.CoastBeast;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.npc.villager.Villager;
import dev.mcharry.arcana.beast.den.DenBeast;
import dev.mcharry.arcana.beast.lake.LakeAnimal;
import dev.mcharry.arcana.beast.marsh.Grindylow;
import dev.mcharry.arcana.beast.reserve.ReserveBeast;
import dev.mcharry.arcana.beast.trail.Crup;
import dev.mcharry.arcana.beast.vale.ValeBeast;
import dev.mcharry.arcana.beast.sky.Hippogriff;
import dev.mcharry.arcana.beast.trail.Kneazle;
import dev.mcharry.arcana.beast.wood.Mooncalf;
import dev.mcharry.arcana.beast.wood.Niffler;
import java.util.Comparator;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.Vec3;

/** Entering a spell must not turn a timed lesson into an attack that resumes on release. */
public final class PossessionRules {
    private PossessionRules() {}

    public static boolean allowed(LivingEntity target) {
        return switch (target) {
            case Hippogriff beast -> beast.canPossessNow();
            case Kneazle beast -> beast.canPossessNow();
            case Mooncalf beast -> beast.canPossessNow();
            case DenBeast ignored -> false;
            case AerieBeast beast -> beast.canPossessNow();
            case ClassroomMob beast -> beast.canPossessNow();
            case CoastBeast beast -> beast.canPossessNow();
            case ReserveBeast beast -> beast.canPossessNow();
            case ValeBeast beast -> beast.canPossessNow();
            default -> true;
        };
    }

    public static void enter(LivingEntity target) {
        if (target instanceof Mob mob) mob.getNavigation().stop();
        if (target instanceof LakeAnimal fish) fish.interruptForPossession();
        if (target instanceof Grindylow grindylow) grindylow.interruptForPossession();
    }

    public static void leave(LivingEntity target) {
        if (target instanceof Mob mob && !mob.isRemoved()) {
            mob.getNavigation().stop();
            mob.setTarget(null);
        }
    }

    public enum Action { NONE, SNIFF, ALERT, TRACK, SWIM, FLAP, LEAP, DASH }

    static Action action(String species) {
        return switch (species) {
            case "niffler" -> Action.SNIFF;
            case "crup", "clabbert", "demiguise", "runespoor" -> Action.ALERT;
            case "kneazle" -> Action.TRACK;
            case "kelpie", "ramora", "plimpy", "grindylow", "murtlap", "dugbog" -> Action.SWIM;
            case "hippogriff", "thestral", "phoenix", "fwooper", "jobberknoll", "thunderbird", "augurey", "golden_snidget", "cornish_pixie", "swooping_evil", "billywig", "glumbumble" -> Action.FLAP;
            case "puffskein", "mooncalf", "bowtruckle", "imp", "acromantula" -> Action.LEAP;
            case "unicorn", "zouwu", "graphorn", "erumpent", "blast_ended_skrewt", "fire_crab", "occamy", "diricawl" -> Action.DASH;
            default -> Action.NONE;
        };
    }

    public static Action action(LivingEntity body) {
        var id = BuiltInRegistries.ENTITY_TYPE.getKey(body.getType());
        return id.getNamespace().equals("arcana") ? action(id.getPath()) : Action.NONE;
    }

    public static void hint(ServerPlayer caster, Action action) {
        if (action != Action.NONE && caster.connection != null)
            caster.sendOverlayMessage(Component.translatable("arcana.field.ability." + action.name().toLowerCase(java.util.Locale.ROOT)));
    }

    public static void sense(ServerPlayer caster, LivingEntity body, Action action) {
        if (body instanceof Niffler niffler) {
            niffler.possessionSniff(caster);
            return;
        }
        boolean bark = body instanceof Crup;
        if (bark) body.playSound(SoundEvents.WOLF_AMBIENT_BABY.value(), .6f, 1.1f);
        var nearest = body.level().getEntitiesOfClass(Mob.class, body.getBoundingBox().inflate(12),
                mob -> mob != body && (action == Action.TRACK ? mob instanceof Villager : mob instanceof Enemy) && mob.isAlive() && !mob.isInvisible()
                        && body.hasLineOfSight(mob)).stream().min(Comparator.comparingDouble(body::distanceToSqr));
        if (nearest.isEmpty()) {
            caster.sendOverlayMessage(Component.translatable(action == Action.TRACK ? "arcana.field.no_villager" : "arcana.field.quiet"));
        } else {
            Vec3 dir = nearest.get().getEyePosition().subtract(body.getEyePosition()).normalize();
            Vec3 signal = body.getEyePosition().add(dir.scale(1.8));
            caster.level().sendParticles(caster, ParticleTypes.GLOW, false, false,
                    signal.x, signal.y, signal.z, 5, .12, .12, .12, .01);
            caster.sendOverlayMessage(Component.translatable(action == Action.TRACK ? "arcana.field.villager" : "arcana.field.alert"));
        }
    }
}
