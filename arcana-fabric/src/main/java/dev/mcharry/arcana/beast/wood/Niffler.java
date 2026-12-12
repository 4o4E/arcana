package dev.mcharry.arcana.beast.wood;

import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.effect.mixin.ItemEntityAccess;
import net.minecraft.server.level.ServerPlayer;
import java.util.Comparator;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.*;

public final class Niffler extends WoodBeast {
    private ItemStack pouch = ItemStack.EMPTY;
    private int rest;
    Niffler(EntityType<? extends Niffler> type, Level level) { super(type, level); }
    static boolean shiny(ItemStack s) { return s.is(Items.GOLD_NUGGET) || s.is(Items.GOLD_INGOT) || s.is(Items.IRON_NUGGET) || s.is(Items.IRON_INGOT) || s.is(Items.COPPER_INGOT); }
    private boolean legal(ItemEntity e) {
        return e.isAlive() && !e.hasPickUpDelay() && ((ItemEntityAccess)e).arcana$pickupTarget() == null && shiny(e.getItem());
    }
    // The possession dispatcher supplies the caster for this session. No path, pickup or pouch access.
    public boolean possessionSniff(ServerPlayer caster) {
        if (!(level() instanceof ServerLevel world) || caster == null || caster.level() != world || !isAlive()
                || !caster.isAlive() || caster.isSpectator() || !SpellEffects.compelled(this) || !SpellEffects.restrained(caster)
                || !world.getGameRules().get(GameRules.MOB_GRIEFING)) return false;
        var found = world.getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(9,3,9), this::legal).stream()
                .filter(e -> distanceToSqr(e) <= 81 && hasLineOfSight(e) && world.mayInteract(caster, e.blockPosition()))
                .min(Comparator.comparingDouble(e -> distanceToSqr(e))).orElse(null);
        if (found == null) { tell(caster, "sniff_empty"); return false; }
        world.sendParticles(caster, ParticleTypes.WAX_ON, true, false, found.getX(), found.getY()+.2, found.getZ(), 12, .17,.22,.17,.015);
        tell(caster, "sniff_found");
        return true;
    }
    // One real item, including its components, is moved; no loot table and no container access.
    boolean take(ServerLevel world, ItemEntity e) {
        if (!free() || !world.getGameRules().get(GameRules.MOB_GRIEFING) || !pouch.isEmpty() || !legal(e)
                || e.level() != world || distanceToSqr(e) > 1.6 || !hasLineOfSight(e)) return false;
        ItemStack remainder = e.getItem().copy();
        pouch = remainder.split(1);
        if (remainder.isEmpty()) e.discard(); else e.setItem(remainder);
        pose(2); playSound(SoundEvents.ITEM_PICKUP, .35f, .85f); signal(world, ParticleTypes.CRIT, 3);
        return true;
    }
    @Override protected void behave(ServerLevel world) {
        if (tickCount % 10 != 0) return;
        if (!pouch.isEmpty()) { pose(2); if (!near(den, 1.2)) walk(den, 1.1); else getNavigation().stop(); return; }
        if (rest > 0) { rest -= 10; pose(0); return; }
        var lure = world.players().stream().filter(p -> !p.isSpectator() && p.isHolding(Niffler::shiny) && distanceToSqr(p)<64 && hasLineOfSight(p))
                .min(Comparator.comparingDouble(p -> distanceToSqr(p))).orElse(null);
        if (lure != null && distanceToSqr(lure) > 4) { pose(1); getNavigation().moveTo(lure, 1.05); getLookControl().setLookAt(lure); return; }
        if (world.getGameRules().get(GameRules.MOB_GRIEFING)) {
            var drops = world.getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(9,3,9), this::legal);
            drops.sort(Comparator.comparingDouble(e -> distanceToSqr(e)));
            for (var drop : drops) {
                if (take(world, drop)) { getNavigation().stop(); return; }
                var path = getNavigation().createPath(drop, 0);
                if (path != null && path.canReach()) { pose(1); getNavigation().moveTo(path, 1.12); getLookControl().setLookAt(drop); return; }
            }
        }
        pose(0); if (!near(den, 1.5)) walk(den, .75); else getNavigation().stop();
    }
    @Override protected boolean touch(ServerLevel world, Player player, InteractionHand hand) {
        if (!player.getItemInHand(hand).isEmpty()) return false;
        if (pouch.isEmpty()) { tell(player, "pouch_empty"); return true; }
        var dropped = spawnAtLocation(world, pouch.copy(), .25f);
        if (dropped != null) { dropped.setTarget(player.getUUID()); pouch = ItemStack.EMPTY; rest=60; pose(0); tell(player, "pouch_returned"); lesson(player, "niffler"); }
        return true;
    }
    @Override protected void dropCustomDeathLoot(ServerLevel w, DamageSource source, boolean hit) {
        super.dropCustomDeathLoot(w, source, hit); if (!pouch.isEmpty()) { spawnAtLocation(w, pouch.copy()); pouch = ItemStack.EMPTY; }
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) { super.addAdditionalSaveData(out); if (!pouch.isEmpty()) out.store("WoodPouch", ItemStack.CODEC,pouch); }
    @Override protected void readAdditionalSaveData(ValueInput in) { super.readAdditionalSaveData(in); pouch=in.read("WoodPouch",ItemStack.CODEC).orElse(ItemStack.EMPTY); }
}
