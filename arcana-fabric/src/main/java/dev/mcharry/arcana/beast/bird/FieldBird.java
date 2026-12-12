package dev.mcharry.arcana.beast.bird;

import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.herb.active.ActiveHerbs;
import dev.mcharry.arcana.nature.FieldLessons;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.saveddata.WeatherData;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class FieldBird extends PathfinderMob {
    public static final int REST = 0, ALERT = 1, SONG = 2, FORECAST = 3, SHELTER = 4, DART = 5, HOVER = 6;
    private static final EntityDataAccessor<Integer> POSTURE = SynchedEntityData.defineId(FieldBird.class, EntityDataSerializers.INT);
    public final FieldBirds.Kind kind;
    private BlockPos home;
    private int cooldown, warning, beat, plumeWait = 1200, escape, quiet;
    private Vec3 heading = Vec3.ZERO;
    private final Map<UUID, Vec3> positions = new HashMap<>();
    private final Map<UUID, Integer> exposure = new HashMap<>();
    private boolean free() { return isAlive() && !isNoAi() && !SpellEffects.restrained(this) && !SpellEffects.isProxy(this); }

    FieldBird(EntityType<? extends FieldBird> type, Level level, FieldBirds.Kind kind) {
        super(type, level);
        this.kind = kind;
        if (kind == FieldBirds.Kind.SNIDGET) setNoGravity(true);
        else goalSelector.addGoal(0, new FloatGoal(this));
        if (kind == FieldBirds.Kind.DIRICAWL || kind == FieldBirds.Kind.AUGUREY) {
            goalSelector.addGoal(5, new RandomStrollGoal(this, .8, 100) {
                @Override public boolean canUse() { return free() && posture() == REST && super.canUse(); }
                @Override public boolean canContinueToUse() { return free() && posture() == REST && super.canContinueToUse(); }
            });
        }
    }
    @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder); builder.define(POSTURE, REST);
    }
    public int posture() { return entityData.get(POSTURE); }
    private void pose(int value) { if (posture() != value) entityData.set(POSTURE, value); }
    @Override public boolean canBeLeashed() { return kind != FieldBirds.Kind.SNIDGET && super.canBeLeashed(); }

    @Override public void tick() {
        super.tick();
        if (level() instanceof ServerLevel world) fieldStep(world);
    }
    void fieldStep(ServerLevel world) {
        if (!free()) {
            positions.clear(); exposure.clear(); warning=quiet=escape=0; pose(REST);
            return;
        }
        if (home == null) {
            home = blockPosition().immutable();
            if (kind == FieldBirds.Kind.SNIDGET) {
                for (BlockPos p : BlockPos.withinManhattan(home, 5)) {
                    if (world.hasChunkAt(p) && world.getBlockState(p).is(BlockTags.FLOWERS)) { home = p.immutable(); break; }
                }
            }
        }
        switch (kind) {
            case DIRICAWL -> diricawl(world);
            case FWOOPER -> fwooper(world);
            case AUGUREY -> {
                BlockPos pos = blockPosition();
                boolean localRain = world.dimension() == Level.OVERWORLD && world.getBiome(pos).value()
                        .getPrecipitationAt(pos, world.getSeaLevel()) == Biome.Precipitation.RAIN;
                augurey(world, world.getWeatherData(), localRain, world.getGameRules().get(GameRules.ADVANCE_WEATHER));
            }
            case SNIDGET -> snidget(world);
        }
    }

    // Use measured positions, not the sprint flag alone: standing still or running away is safe.
    private ServerPlayer approaching(ServerLevel world, double radius) {
        ServerPlayer closest = null;
        double best = radius * radius;
        positions.keySet().removeIf(id -> !(world.getEntity(id) instanceof ServerPlayer p) || distanceToSqr(p) > radius * radius);
        for (ServerPlayer p : world.players()) {
            double d = distanceToSqr(p);
            if (p.isSpectator() || !p.isAlive() || d > radius * radius) continue;
            Vec3 now = p.position();
            Vec3 prev = positions.put(p.getUUID(), now);
            if (prev == null || !p.isSprinting() || p.isShiftKeyDown() || d >= best || !hasLineOfSight(p)) continue;
            Vec3 step = now.subtract(prev).horizontal();
            if (step.horizontalDistanceSqr() < .0064 || step.horizontalDistanceSqr() > 4 || step.dot(position().subtract(now).horizontal().normalize()) <= .055) continue;
            best = d; closest = p;
        }
        return closest;
    }
    private void diricawl(ServerLevel world) {
        ServerPlayer chaser = approaching(world, 7);
        if (cooldown > 0) { cooldown--; return; }
        if (chaser == null) { warning = 0; pose(REST); return; }
        if (warning++ == 0) {
            pose(ALERT); getNavigation().stop(); playSound(SoundEvents.PARROT_FLY, .7f, .7f);
            world.sendParticles(ParticleTypes.POOF, getX(), getY() + .5, getZ(), 5, .18, .08, .18, .01);
        }
        if (warning < 4) return;
        Vec3 away = position().subtract(chaser.position()).horizontal().normalize();
        BlockPos from = blockPosition();
        outer: for (int range : new int[]{4, 3, 2}) for (int turn : new int[]{0, 1, -1, 2, -2}) {
            Vec3 offset = away.yRot((float)(turn * Math.PI / 4)).scale(range);
            BlockPos base = from.offset((int)Math.round(offset.x), 0, (int)Math.round(offset.z));
            for (int dy : new int[]{0, 1, -1, 2, -2}) {
                BlockPos at = base.offset(0, dy, 0);
                if (!safeLanding(world, at)) continue;
                Vec3 dest = Vec3.atBottomCenterOf(at);
                world.sendParticles(ParticleTypes.CLOUD, getX(), getY() + .4, getZ(), 9, .26, .12, .26, .025);
                playSound(SoundEvents.ENDERMAN_TELEPORT, .5f, 1.65f);
                teleportTo(dest.x, dest.y, dest.z); setDeltaMovement(Vec3.ZERO);
                world.sendParticles(ParticleTypes.POOF, dest.x, dest.y + .35, dest.z, 7, .18, .12, .18, .015);
                break outer;
            }
        }
        cooldown = 80; warning = 0; pose(REST);
    }
    boolean safeLanding(ServerLevel world, BlockPos at) {
        if (!world.isInWorldBounds(at) || !world.hasChunkAt(at) || !world.getBlockState(at.below()).isFaceSturdy(world, at.below(), Direction.UP)) return false;
        Vec3 dest = Vec3.atBottomCenterOf(at);
        AABB box = getBoundingBox().move(dest.subtract(position()));
        return world.getWorldBorder().isWithinBounds(box) && world.noCollision(this, box) && !world.containsAnyLiquid(box)
                && world.getEntities(this, box, e -> e instanceof LivingEntity && e.isAlive()).isEmpty()
                && world.getBlockState(at).getCollisionShape(world, at).isEmpty() && !world.getBlockState(at.below()).is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)
                && !world.getBlockState(at).is(BlockTags.FIRE);
    }
    private void fwooper(ServerLevel world) {
        boolean singing = beat < 100;
        pose(singing ? SONG : REST);
        if (singing && beat % 12 == 0) {
            playSound(SoundEvents.PARROT_AMBIENT, .58f, 1.10f + (beat / 12 % 3) * .18f);
            world.sendParticles(ParticleTypes.NOTE, getX(), getY() + .83, getZ(), 3, .25, .08, .25, .25);
        }
        if (singing) {
            exposure.keySet().removeIf(id -> !(world.getEntity(id) instanceof ServerPlayer p) || !canHear(p));
            for (ServerPlayer p : world.players()) if (canHear(p)) {
                int heard = exposure.merge(p.getUUID(), 1, Integer::sum);
                if (heard == 32) tell(p, "song_warning");
                if (heard == 68) { p.addEffect(new MobEffectInstance(MobEffects.NAUSEA, 80, 0, false, false, true)); tell(p, "song_effect"); }
            }
        } else exposure.clear();
        if (plumeWait > 0) plumeWait--;
        if (beat == 100 && plumeWait == 0) { spawnAtLocation(world, FieldBirds.PLUME); plumeWait = 2400; }
        beat = (beat + 1) % 180;
    }
    private static boolean protectedEars(Player p) {
        return p.getItemBySlot(EquipmentSlot.HEAD).is(ActiveHerbs.EARMUFFS)
                || p.getMainHandItem().is(ItemTags.WOOL) || p.getOffhandItem().is(ItemTags.WOOL);
    }
    private boolean canHear(ServerPlayer p) {
        return p.isAlive() && !p.isSpectator() && distanceToSqr(p) <= 36 && hasLineOfSight(p) && !protectedEars(p);
    }
    void augurey(ServerLevel world, WeatherData weather, boolean localRain, boolean cycles) {
        boolean raining = localRain && weather.isRaining();
        boolean soon = localRain && cycles && !raining && weather.getClearWeatherTime() <= 0
                && weather.getRainTime() > 0 && weather.getRainTime() <= 600;
        if (soon && posture() != FORECAST) {
            playSound(SoundEvents.PARROT_AMBIENT, 1f, .5f);
            world.sendParticles(ParticleTypes.SPLASH, getX(), getY() + .98, getZ(), 9, .23, .12, .23, .025);
        }
        if (raining && home != null && (posture() != SHELTER || tickCount % 40 == 0) && world.hasChunkAt(home))
            getNavigation().moveTo(home.getX() + .5, home.getY(), home.getZ() + .5, 1.05);
        pose(raining ? SHELTER : soon ? FORECAST : REST);
    }
    private void snidget(ServerLevel world) {
        ServerPlayer chaser = approaching(world, 8);
        if (chaser != null) {
            Vec3 away = position().subtract(chaser.position()).horizontal().normalize();
            if (escape <= 0 || beat % 7 == 0) heading = away.yRot((beat / 7 % 2 == 0 ? 1 : -1) * .92f);
            if (escape <= 0) playSound(SoundEvents.PARROT_FLY, .55f, 1.9f);
            escape = 18; quiet = 0;
        }
        boolean restless = false;
        for (ServerPlayer p : world.players()) if (!p.isSpectator() && distanceToSqr(p) < 64 && p.position().subtract(p.oldPosition()).horizontalDistanceSqr() > .0025) { restless = true; break; }
        quiet = restless ? 0 : Math.min(60, quiet + 1);
        Vec3 perch = Vec3.atBottomCenterOf(home).add(0, .5, 0);
        Vec3 motion;
        if (escape > 0 && distanceToSqr(perch) < 100) {
            escape--; pose(DART);
            motion = heading.scale(.40).add(0, Math.clamp(perch.y + 1.25 - getY(), -.12, .15), 0);
            if (beat % 4 == 0) world.sendParticles(ParticleTypes.WAX_ON, getX(), getY() + .12, getZ(), 2, .06, .035, .06, .005);
        } else {
            escape = 0; pose(HOVER);
            double angle = beat * .08;
            Vec3 aim = quiet >= 40 ? perch.add(0, .07 * Math.sin(angle), 0)
                    : perch.add(1.6 * Math.cos(angle), .8, 1.6 * Math.sin(angle));
            Vec3 diff = aim.subtract(position()); motion = diff.scale(Math.min(.22, .19 / Math.max(.01, diff.length())));
        }
        AABB ahead = getBoundingBox().move(motion);
        if (!world.hasChunkAt(BlockPos.containing(position().add(motion))) || !world.getWorldBorder().isWithinBounds(ahead) || !world.noCollision(this, ahead)) {
            heading = heading.yRot(1.57f); motion = new Vec3(0, .13, 0);
            if (!world.noCollision(this, getBoundingBox().move(motion))) motion = Vec3.ZERO;
        }
        setDeltaMovement(motion);
        if (motion.horizontalDistanceSqr() > .001) {
            float yaw = (float)Math.toDegrees(Math.atan2(-motion.x, motion.z)); setYRot(yaw); setYBodyRot(yaw); setYHeadRot(yaw);
        }
        beat = (beat + 1) % 1260;
    }
    private static void tell(Player player, String key, Object... args) {
        player.sendOverlayMessage(Component.translatable("hint.arcana.field_birds." + key, args));
    }
    @Override protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (!free() || !player.isAlive() || player.isSpectator() || SpellEffects.restrained(player)) return InteractionResult.FAIL;
        ItemStack held = player.getItemInHand(hand);
        boolean survey = kind == FieldBirds.Kind.SNIDGET && held.is(Items.SPYGLASS);
        if (!held.isEmpty() && !survey && !(kind == FieldBirds.Kind.FWOOPER && held.is(ItemTags.WOOL))) return super.mobInteract(player, hand);
        if (player instanceof ServerPlayer sp && player.hasLineOfSight(this)) {
            if (survey && quiet >= 40 && posture() == HOVER && home != null && !player.isSprinting()) {
                Vec3 d = player.position().subtract(Vec3.atCenterOf(home));
                if (d.horizontalDistanceSqr()<.25) { tell(player,"survey_hint"); return InteractionResult.SUCCESS; }
                int quadrant = (int)Math.floor((Math.atan2(d.z, d.x) + Math.PI / 4) / (Math.PI / 2)) & 3;
                AttachmentTarget journal = (AttachmentTarget)sp;
                int previous = journal.getAttachedOrElse(FieldBirds.SNIDGET_VIEWS,0);
                int mask = previous | (1 << quadrant);
                if (mask != previous) journal.setAttached(FieldBirds.SNIDGET_VIEWS,mask);
                int n = Integer.bitCount(mask); tell(player, n >= 3 ? "survey_done" : "survey", n);
                if (n>=3) FieldLessons.complete(sp,kind.id);
            } else {
                tell(player, switch (kind) {
                    case DIRICAWL -> posture() == ALERT ? "blink_warning" : "blink_hint";
                    case FWOOPER -> protectedEars(player) ? "wool" : "song_hint";
                    case AUGUREY -> posture() == FORECAST ? "rain_soon" : posture() == SHELTER ? "rain_now" : "rain_quiet";
                    case SNIDGET -> "survey_hint";
                });
                boolean observed = switch (kind) {
                    case DIRICAWL -> posture()==REST && player.isShiftKeyDown() && !player.isSprinting();
                    case FWOOPER -> posture()==SONG && protectedEars(player);
                    case AUGUREY -> posture()==FORECAST || posture()==SHELTER;
                    case SNIDGET -> false;
                };
                if (observed) FieldLessons.complete(sp,kind.id);
            }
        }
        return InteractionResult.SUCCESS;
    }
    @Override protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out);
        if (home != null) out.store("FieldNest", BlockPos.CODEC, home);
        if (kind == FieldBirds.Kind.FWOOPER) { out.putInt("SongBeat", beat); out.putInt("NextPlume", plumeWait); }
    }
    @Override protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in); home = in.read("FieldNest", BlockPos.CODEC).orElse(null);
        if (kind == FieldBirds.Kind.FWOOPER) { beat = Math.floorMod(in.getIntOr("SongBeat", 0), 180); plumeWait = Math.clamp(in.getIntOr("NextPlume", 1200), 0, 2400); }
    }
}
