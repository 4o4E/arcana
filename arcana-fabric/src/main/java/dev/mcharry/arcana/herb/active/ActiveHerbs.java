package dev.mcharry.arcana.herb.active;

import java.util.*;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.*;
import net.minecraft.core.particles.*;
import net.minecraft.core.registries.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.*;
import net.minecraft.server.level.*;
import net.minecraft.sounds.*;
import net.minecraft.world.*;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.phys.*;

/** Active herb lesson registry. Fixed plants have no entity or per-tick ticker. */
public final class ActiveHerbs {
    private ActiveHerbs() {}
    public enum Species {
        MANDRAKE("mandrake_pot"), SNARE("devils_snare"), TENTACULA("venomous_tentacula"), CABBAGE("chomping_cabbage_crop"),
        WILLOW("whomping_willow_knot"), MIMBULUS("mimbulus_pot"), STUMP("snargaluff_stump");
        public final String path;
        public HerbBlock block;
        Species(String path) { this.path = path; }
    }
    public static Item EARMUFFS, ROOT, RESTORATIVE, CABBAGE, POD, SEED;
    static Holder<MobEffect> STUN;
    private static Predicate<LivingEntity> cure = e -> false;
    /** Set to the authoritative stone-system release method during mod initialization. */
    public static void setStoneCure(Predicate<LivingEntity> handler) { cure = Objects.requireNonNull(handler); }
    static Identifier id(String path) { return Identifier.fromNamespaceAndPath("arcana", path); }
    private static Item register(String path, java.util.function.Function<Item.Properties,Item> make) {
        var key = ResourceKey.create(Registries.ITEM, id(path));
        return Registry.register(BuiltInRegistries.ITEM, key, make.apply(new Item.Properties().setId(key)));
    }
    public static void init() {
        if (EARMUFFS != null) return;
        for (Species s : Species.values()) {
            var key = ResourceKey.create(Registries.BLOCK, id(s.path));
            var props = BlockBehaviour.Properties.of().setId(key).noCollision().noOcclusion().strength(.65f).sound(SoundType.ROOTS);
            s.block = Registry.register(BuiltInRegistries.BLOCK, key, new HerbBlock(props, s));
            var item=(BlockItem)register(s.path, p -> new BlockItem(s.block, p.useBlockDescriptionPrefix()));
            item.registerBlocks(Item.BY_BLOCK,item);
        }
        STUN = Registry.registerForHolder(BuiltInRegistries.MOB_EFFECT, id("mandrake_stagger"), new Stagger());
        EARMUFFS = register("herb_earmuffs", p -> new Item(p.stacksTo(1).equippable(EquipmentSlot.HEAD)));
        ROOT = register("mature_mandrake_root", Item::new);
        RESTORATIVE = register("mandrake_restorative", Remedy::new);
        CABBAGE = register("chomping_cabbage", p -> new ThrownHerb(p,false));
        POD = register("snargaluff_pod", Item::new);
        SEED = register("puffapod_seed", p -> new ThrownHerb(p,true));
        ServerTickEvents.END_LEVEL_TICK.register(HerbActivity::tick);
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            var held=player.getItemInHand(hand);
            if (held.is(RESTORATIVE) && level instanceof ServerLevel && dev.mcharry.arcana.effect.SpellEffects.isProxy(entity)) {
                LivingEntity subject=dev.mcharry.arcana.effect.SpellEffects.resolveTarget(entity);
                if (subject!=null) return ((Remedy)RESTORATIVE).apply(held,player,subject);
            }
            if (!(entity instanceof Player pupil) || player.isSpectator() || !player.getItemInHand(hand).isEmpty() || !pupil.hasEffect(STUN)) return InteractionResult.PASS;
            if (level instanceof ServerLevel) { pupil.removeEffect(STUN); tell(pupil, "rescued"); }
            return InteractionResult.SUCCESS;
        });
    }
    static boolean permitted(Player p, BlockPos pos) { return !p.isSpectator() && p.mayBuild() && p.level().mayInteract(p, pos); }
    static void tell(Player p, String key) { if (p instanceof ServerPlayer sp) sp.sendOverlayMessage(Component.translatable("herb.arcana." + key)); }
    static void give(Player player, Item item) { var stack = new ItemStack(item); if (!player.addItem(stack)) Block.popResource(player.level(), player.blockPosition(), stack); }
    static void puff(ServerLevel level, ParticleOptions particle, Vec3 v, int n, double spread) {
        level.sendParticles(particle,v.x,v.y,v.z,n,spread,spread*.5,spread,.015);
    }
    static boolean clear(ServerLevel l, Vec3 a, Vec3 b, Entity context) {
        return l.clip(new ClipContext(a,b,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,context)).getType()==HitResult.Type.MISS;
    }
    static boolean threat(ServerPlayer owner, Mob target) {
        return owner.isAlive() && !owner.isSpectator() && target.isAlive() && target.getType().getCategory()==MobCategory.MONSTER
                && target.getTarget()==owner && !owner.isAlliedTo(target) && !dev.mcharry.arcana.effect.SpellEffects.compelled(target);
    }
    static List<Mob> foes(ServerLevel l, ServerPlayer owner, Vec3 from, double radius) {
        var list = l.getEntitiesOfClass(Mob.class, AABB.ofSize(from,radius*2,radius*2,radius*2), e -> threat(owner,e) && e.distanceToSqr(from)<=radius*radius);
        list.sort(Comparator.comparingDouble(e -> e.distanceToSqr(from))); return list;
    }
    /** Hit-location spells affect one cell only. Return true to suppress ordinary terrain effects for that hit. */
    public static boolean spellAt(ServerLevel level, LivingEntity caster, String spell, Vec3 impact) {
        if (!(caster instanceof Player p) || impact==null || p.isSpectator()) return false;
        BlockPos pos=BlockPos.containing(impact);
        for (BlockPos b : List.of(pos, pos.below())) {
            if (!level.hasChunkAt(b) || !permitted(p,b)) continue;
            var st=level.getBlockState(b);
            if (!(st.getBlock() instanceof HerbBlock h)) continue;
            if (h.species==Species.SNARE && (spell.equals("lumos")||spell.equals("incendio"))) { h.phase(level,b,st,3,90); puff(level,ParticleTypes.GLOW,Vec3.atCenterOf(b),10,.4); return true; }
            if (h.species==Species.STUMP && st.getValue(HerbBlock.PHASE)==1 && Set.of("immobulus","incarcerous","petrificus_totalus").contains(spell)) { h.phase(level,b,st,2,100); return true; }
        }
        return false;
    }
    private static final class Stagger extends MobEffect {
        Stagger() { super(MobEffectCategory.HARMFUL, 0xb6a174); addAttributeModifier(Attributes.MOVEMENT_SPEED,id("mandrake_stagger"),-.48,AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL); }
    }
    private static final class Remedy extends Item {
        Remedy(Properties p) { super(p); }
        private InteractionResult apply(ItemStack stack, Player giver, LivingEntity target) {
            if (giver.isSpectator()) return InteractionResult.PASS;
            if (giver.level() instanceof ServerLevel) {
                boolean used = cure.test(target); used |= target.removeEffect(STUN);
                if (!used) { tell(giver,"no_cure_needed"); return InteractionResult.PASS; }
                stack.consume(1,giver); puff((ServerLevel)giver.level(),ParticleTypes.HAPPY_VILLAGER,target.getEyePosition(),9,.25);
            }
            return InteractionResult.SUCCESS;
        }
        @Override public InteractionResult use(Level l, Player p, InteractionHand hand) { return apply(p.getItemInHand(hand),p,p); }
        @Override public InteractionResult interactLivingEntity(ItemStack s, Player p, LivingEntity target, InteractionHand hand) { return apply(s,p,target); }
    }
    private static final class ThrownHerb extends Item {
        final boolean flower;
        ThrownHerb(Properties p, boolean flower) { super(p); this.flower=flower; }
        @Override public InteractionResult use(Level l, Player p, InteractionHand hand) {
            if (p.isSpectator()) return InteractionResult.PASS;
            if (l instanceof ServerLevel sl && p instanceof ServerPlayer sp) {
                if (!HerbActivity.launch(sl,sp,flower)) return InteractionResult.FAIL;
                p.getItemInHand(hand).consume(1,p);
            }
            return InteractionResult.SUCCESS;
        }
    }
}
