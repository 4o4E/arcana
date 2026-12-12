package dev.mcharry.arcana.beast.marsh;

import dev.mcharry.arcana.nature.FieldLessons;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.fish.WaterAnimal;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;

/** An anchored reed-bed ambusher. Neither the grip nor its release deals damage or consumes air. */
public final class Grindylow extends WaterAnimal {
    private static final EntityDataAccessor<Byte> STANCE = SynchedEntityData.defineId(Grindylow.class, EntityDataSerializers.BYTE);
    static final int TELL = 12, GRIP = 22, RECOVERY = 180, SAFE = 200;
    private static final Map<ServerPlayer, Long> SAFE_UNTIL = new WeakHashMap<>(); // shared by every ambusher on the server thread
    private ServerPlayer swimmer;
    private int remaining;
    private long recoverUntil;
    public Grindylow(EntityType<? extends Grindylow> type, Level level) { super(type, level); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) {super.defineSynchedData(b); b.define(STANCE, (byte)0);}
    public byte stance() {return entityData.get(STANCE);}
    boolean coolingDown() {return level().getGameTime() < recoverUntil;}
    private boolean eligible(ServerPlayer p) {
        return isAlive() && p.level() == level() && p.isAlive() && !p.isCreative() && !p.isSpectator() && !p.isPassenger() && !p.isShiftKeyDown()
                && p.getAirSupply() > 100 && p.isInWater() && isInWater() && distanceToSqr(p) < 2.8 * 2.8 && hasLineOfSight(p)
                && level().getDifficulty() != Difficulty.PEACEFUL;
    }
    boolean begin(ServerLevel l, ServerPlayer p) {
        if (swimmer != null || coolingDown() || !eligible(p) || !MarshBeasts.reeds(l, blockPosition()) || !MarshBeasts.reeds(l, p.blockPosition())
                || SAFE_UNTIL.getOrDefault(p, 0L) > l.getGameTime()) return false;
        SAFE_UNTIL.put(p, l.getGameTime() + TELL + GRIP + SAFE);
        swimmer = p; remaining = TELL; entityData.set(STANCE,(byte)1);
        recoverUntil = l.getGameTime() + TELL + GRIP + RECOVERY;
        playSound(SoundEvents.BUBBLE_COLUMN_BUBBLE_POP, 1, .65f);
        if (p.connection != null) p.sendSystemMessage(Component.translatable("hint.arcana.grindylow_escape"), true);
        return true;
    }
    public void interruptForPossession() { if (swimmer != null) release(); }
    private void release() {
        swimmer = null; remaining = 0; entityData.set(STANCE, (byte)0);
        recoverUntil = level().getGameTime() + RECOVERY;
    }
    static Vec3 brake(Vec3 v) {return new Vec3(v.x * .22, Math.max(0, v.y), v.z * .22);}
    @Override protected void customServerAiStep(ServerLevel l) {
        super.customServerAiStep(l);
        if (isInWater()) {setNoGravity(true); setDeltaMovement(getDeltaMovement().scale(.72));} else setNoGravity(false);
        if (swimmer == null) {
            if (tickCount % 8 == 0 && !coolingDown() && isInWater()) {
                ServerPlayer nearest = null; double d = 2.8 * 2.8;
                for (var p : l.players()) if (eligible(p) && distanceToSqr(p) < d && SAFE_UNTIL.getOrDefault(p,0L) <= l.getGameTime()) {nearest = p; d = distanceToSqr(p);}
                if (nearest != null) begin(l, nearest);
            }
            return;
        }
        if (swimmer.isShiftKeyDown() && swimmer.isAlive() && swimmer.level()==l && swimmer.isInWater() && distanceToSqr(swimmer)<2.8*2.8) {
            FieldLessons.complete(swimmer,"grindylow");
            release(); return;
        }
        if (!eligible(swimmer) || !MarshBeasts.reeds(l, swimmer.blockPosition()) || !MarshBeasts.reeds(l, blockPosition())) {release(); return;}
        getLookControl().setLookAt(swimmer, 40, 30);
        if (remaining % 4 == 0) l.sendParticles(ParticleTypes.BUBBLE, getX(), getY()+.65, getZ(), 4,.15,.1,.15,.015);
        if (stance() == 1) {
            if (--remaining == 0) {
                var bark = swimmer.getOffhandItem();
                if (bark.is(MarshBeasts.BOG_BARK)) {bark.shrink(1); FieldLessons.complete(swimmer,"grindylow"); playSound(SoundEvents.SHIELD_BLOCK.value(),.65f,1.4f);release();return;}
                remaining = GRIP; entityData.set(STANCE,(byte)2); playSound(SoundEvents.SQUID_SQUIRT,.7f,1.3f);
            } return;
        }
        if (remaining % 3 == 1) {
            // ServerPlayer motion is client-simulated: use the last actual movement, then explicitly sync the horizontal brake.
            Vec3 v = brake(swimmer.getKnownMovement());
            swimmer.setDeltaMovement(v); if (swimmer.connection != null) swimmer.connection.send(new ClientboundSetEntityMotionPacket(swimmer.getId(), v));
        }
        if (--remaining <= 0) release();
    }
    @Override public boolean hurtServer(ServerLevel l, DamageSource source, float amount) {
        boolean hit = super.hurtServer(l, source, amount);
        if (hit && swimmer != null) release();
        return hit;
    }
    @Override protected void addAdditionalSaveData(ValueOutput o) {super.addAdditionalSaveData(o); o.putLong("ReedRestUntil", recoverUntil);}
    @Override protected void readAdditionalSaveData(ValueInput i) {super.readAdditionalSaveData(i); recoverUntil = i.getLongOr("ReedRestUntil",0L);}
}
