package dev.mcharry.arcana.beast.lake;

import dev.mcharry.arcana.effect.SoulAppearance;
import dev.mcharry.arcana.effect.SpellEffects;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.control.SmoothSwimmingMoveControl;
import net.minecraft.world.entity.ai.goal.RandomSwimmingGoal;
import net.minecraft.world.entity.ai.navigation.*;
import net.minecraft.world.entity.animal.fish.WaterAnimal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

public abstract class LakeAnimal extends WaterAnimal {
    LakeAnimal(EntityType<? extends LakeAnimal> type, Level level) {
        super(type, level);
        moveControl = new SmoothSwimmingMoveControl<>(this, 70, 12, .12f, .02f, false);
    }
    @Override public boolean canBreatheUnderwater() { return true; }
    @Override protected PathNavigation createNavigation(Level level) { return new WaterBoundPathNavigation(this, level); }
    @Override protected void registerGoals() {
        goalSelector.addGoal(5, new RandomSwimmingGoal(this, 1, 30) {
            @Override public boolean canUse() { return !engaged() && super.canUse(); }
            @Override public boolean canContinueToUse() { return !engaged() && super.canContinueToUse(); }
        });
    }
    @Override protected void travelInWater(Vec3 input, double gravity, boolean falling, double ignored) {
        moveRelative(getSpeed(), input);
        move(MoverType.SELF, getDeltaMovement());
        setDeltaMovement(getDeltaMovement().scale(.89));
    }
    abstract boolean engaged();
    public abstract void interruptForPossession();
    final boolean interrupted() {
        return isNoAi() || !isAlive() || SoulAppearance.phase(this)!=0
                || SpellEffects.restrained(this);
    }
    boolean nearby(Player p) {
        return isAlive() && !isRemoved() && p.isAlive() && !p.isRemoved() && !p.isSpectator() && p.level() == level()
                && distanceToSqr(p) <= 25 && level().getFluidState(blockPosition()).is(FluidTags.WATER);
    }
    static void hint(Player p, String key) { p.sendSystemMessage(Component.translatable("hint.arcana.lake." + key)); }
}
