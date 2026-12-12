package dev.mcharry.arcana.herb.crop;

import dev.mcharry.arcana.nature.care.NatureCare;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;

/** Greenhouse crops P09–P20. Registry IDs are stable; a seedling is the actual block item. */
public final class HerbCrops {
    private HerbCrops() {}
    enum Kind {
        DITTANY("dittany_leaf"), GILLYWEED("gillyweed_frond"), BUBOTUBER("bubotuber_pus"), SHRIVELFIG("shrivelfig_fruit"),
        FLUXWEED("fluxweed_sprig"), KNOTGRASS("knotgrass_sprig"), HELLEBORE("hellebore_flower"), VALERIAN("valerian_root"),
        ASPHODEL("asphodel_root"), WORMWOOD("wormwood_cutting"), DIRIGIBLE_PLUM("dirigible_plum_fruit"), MALLOWSWEET("mallowsweet_leaf");
        final String yield;
        Kind(String yield) { this.yield = yield; }
        String id() { return name().toLowerCase(Locale.ROOT); }
    }
    private static final Map<String, Item> ITEMS = new LinkedHashMap<>();
    static Block runnerBed;
    static Item item(String id) { return ITEMS.get(id); }
    static Identifier id(String path) { return Identifier.fromNamespaceAndPath("arcana", path); }
    static BlockBehaviour.Properties blockProps(String path) { return BlockBehaviour.Properties.of().setId(ResourceKey.create(Registries.BLOCK, id(path))); }
    private static Item.Properties itemProps(String path) { return new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id(path))); }
    private static void regItem(String name, Item item) {
        ITEMS.put(name, Registry.register(BuiltInRegistries.ITEM, id(name), item));
        if (item instanceof BlockItem blockItem) blockItem.registerBlocks(Item.BY_BLOCK, item);
    }
    private static void utility(String name, Block block) {
        Registry.register(BuiltInRegistries.BLOCK, id(name), block);
        regItem(name, new BlockItem(block, itemProps(name).useBlockDescriptionPrefix()));
    }
    public static void init() {
        for (Kind k : Kind.values()) {
            String crop = k.id() + "_crop", seed = k.id() + "_seedling";
            var props = blockProps(crop).noCollision().noOcclusion().randomTicks().instabreak().sound(SoundType.CROP).pushReaction(PushReaction.POPPED);
            HerbCropBlock block = switch (k) {
                case GILLYWEED -> new HerbCropBlock.Water(k, props);
                case BUBOTUBER, SHRIVELFIG -> new HerbCropBlock.Branched(k, props);
                case WORMWOOD -> new HerbCropBlock.Wormwood(k, props);
                default -> new HerbCropBlock(k, props);
            };
            Registry.register(BuiltInRegistries.BLOCK, id(crop), block);
            regItem(seed, new BlockItem(block, itemProps(seed).useItemDescriptionPrefix()));
            var ip = itemProps(k.yield);
            regItem(k.yield, switch(k) {
                case DITTANY -> new NatureCare.Medicine(ip, 4, "leaf");
                case GILLYWEED -> new DivingFrond(ip.food(new FoodProperties.Builder().nutrition(1).saturationModifier(0).alwaysEdible().build()));
                default -> new Item(ip);
            });
        }
        for (String extra : new String[]{"full_moon_fluxweed", "prime_hellebore_flower", "damp_wormwood_cutting", "asphodel_root_powder"}) regItem(extra, new Item(itemProps(extra)));
        regItem("herbology_gloves", new Item(itemProps("herbology_gloves").stacksTo(1)));
        runnerBed = new Block(blockProps("knotgrass_runner_bed").strength(0.5F).sound(SoundType.GRAVEL));
        utility("knotgrass_runner_bed", runnerBed);
        utility("mallowsweet_plinth", new TrialPlinth(blockProps("mallowsweet_plinth").strength(1.5F).sound(SoundType.STONE)));
        // Persist only a tag on consumers. Milk clears the marker on the next check; relogging can't extend effects.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 20 != 0) return;
            for (var p : server.getPlayerList().getPlayers()) if (p.entityTags().contains(DivingFrond.WARNING)) {
                var breath = p.getEffect(MobEffects.WATER_BREATHING);
                if (breath == null || breath.getDuration() <= 200) {
                    p.removeTag(DivingFrond.WARNING);
                    if (breath != null) hint(p, "surface");
                }
            }
        });
    }
    static void hint(Player player, String key) { if (!player.level().isClientSide()) player.sendOverlayMessage(Component.translatable("message.arcana.herb_crop." + key)); }
    static final class DivingFrond extends Item {
        static final String WARNING = "arcana.gillyweed.surface_warning";
        DivingFrond(Properties p) { super(p); }
        @Override public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity target) {
            if (!level.isClientSide()) {
                target.addEffect(new MobEffectInstance(MobEffects.WATER_BREATHING, 1800, 0));
                target.addEffect(new MobEffectInstance(MobEffects.DOLPHINS_GRACE, 1800, 0));
                if (target instanceof Player player) { player.addTag(WARNING); hint(player, "dive"); }
            }
            return super.finishUsingItem(stack, level, target);
        }
    }
    /** A small buildable puzzle: buy one attempt with a leaf, then arrange three stones as indicated. */
    static final class TrialPlinth extends Block {
        TrialPlinth(Properties p) { super(p); registerDefaultState(defaultBlockState().setValue(BlockStateProperties.AGE_2, 0)); }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) { b.add(BlockStateProperties.AGE_2); }
        @Override protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player p, InteractionHand hand, BlockHitResult hit) {
            if (!p.mayBuild()) return InteractionResult.PASS;
            int phase = state.getValue(BlockStateProperties.AGE_2);
            if (phase == 0 && !stack.is(item("mallowsweet_leaf"))) { hint(p, "plinth_leaf"); return InteractionResult.SUCCESS; }
            if (!level.isClientSide()) {
                if (phase == 0) { stack.consume(1, p); level.setBlockAndUpdate(pos, state.setValue(BlockStateProperties.AGE_2, 1)); hint(p, "plinth_pattern"); }
                else if (phase == 1 && level.getBlockState(pos.north()).is(Blocks.STONE_BRICKS) && level.getBlockState(pos.east()).is(Blocks.STONE_BRICKS) && level.getBlockState(pos.west()).is(Blocks.STONE_BRICKS)) {
                    level.setBlockAndUpdate(pos, state.setValue(BlockStateProperties.AGE_2, 2)); hint(p, "plinth_solved");
                } else hint(p, phase == 2 ? "plinth_solved" : "plinth_pattern");
            }
            return InteractionResult.SUCCESS;
        }
        @Override protected boolean isSignalSource(BlockState s) { return true; }
        @Override protected int getSignal(BlockState s, BlockGetter level, BlockPos pos, Direction direction) { return s.getValue(BlockStateProperties.AGE_2) == 2 ? 15 : 0; }
    }
}
