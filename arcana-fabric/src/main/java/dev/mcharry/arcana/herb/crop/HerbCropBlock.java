package dev.mcharry.arcana.herb.crop;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.*;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import static dev.mcharry.arcana.herb.crop.HerbCrops.*;

class HerbCropBlock extends VegetationBlock implements BonemealableBlock {
    static final IntegerProperty AGE = BlockStateProperties.AGE_3, BRANCH = IntegerProperty.create("east_age", 0, 3);
    static final BooleanProperty WET = BooleanProperty.create("damp_harvest"), WATER = BlockStateProperties.WATERLOGGED;
    final Kind kind;
    HerbCropBlock(Kind k, Properties p) { super(p); kind = k; registerDefaultState(defaultBlockState().setValue(AGE, 0)); }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) { b.add(AGE); }
    @Override protected boolean mayPlaceOn(BlockState below, BlockGetter level, BlockPos support) {
        if (kind == Kind.GILLYWEED) return below.isFaceSturdy(level, support, Direction.UP);
        return below.is(Blocks.FARMLAND) || (kind == Kind.KNOTGRASS && below.is(runnerBed)) || (kind == Kind.WORMWOOD && below.is(Blocks.DIRT));
    }
    @Override protected VoxelShape getShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext c) {
        int age = s.getValue(AGE); if (s.hasProperty(BRANCH)) age = Math.max(age, s.getValue(BRANCH));
        return box(1,0,1,15,4 + age * (kind == Kind.KNOTGRASS || kind == Kind.DITTANY ? 2 : 4),15);
    }
    private boolean grows(BlockState s) { return !s.hasProperty(WATER) || s.getValue(WATER); }
    private boolean mature(BlockState s) { return s.getValue(AGE) == 3 && (!s.hasProperty(BRANCH) || s.getValue(BRANCH) == 3); }
    @Override protected boolean isRandomlyTicking(BlockState s) { return grows(s) && (!mature(s) || kind == Kind.KNOTGRASS); }
    @Override protected void randomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (!grows(state) || (kind != Kind.GILLYWEED && level.getMaxLocalRawBrightness(pos) < 8) || random.nextInt(3) != 0) return;
        if (!mature(state)) advance(level, pos, state, random);
        else if (kind == Kind.KNOTGRASS && random.nextInt(4) == 0) {
            var target = pos.relative(Direction.Plane.HORIZONTAL.getRandomDirection(random));
            if (level.hasChunkAt(target) && level.getBlockState(target).isAir() && level.getBlockState(target.below()).is(runnerBed)) level.setBlockAndUpdate(target, defaultBlockState());
        }
    }
    @Override public boolean isValidBonemealTarget(LevelReader l, BlockPos p, BlockState s, BonemealSource source) { return grows(s) && !mature(s); }
    @Override public boolean isBonemealSuccess(Level l, RandomSource r, BlockPos p, BlockState s, BonemealSource source) { return grows(s) && !mature(s); }
    @Override public void performBonemeal(ServerLevel l, RandomSource r, BlockPos p, BlockState s, BonemealSource source) { if (grows(s) && !mature(s)) advance(l,p,s,r); }
    private void advance(ServerLevel l, BlockPos p, BlockState s, RandomSource r) {
        IntegerProperty age = AGE;
        if (s.hasProperty(BRANCH) && (s.getValue(AGE) == 3 || (s.getValue(BRANCH) < 3 && r.nextBoolean()))) age = BRANCH;
        BlockState next = s.setValue(age, s.getValue(age) + 1);
        if (s.hasProperty(WET)) {
            var soil = l.getBlockState(p.below());
            if (soil.hasProperty(BlockStateProperties.MOISTURE) && soil.getValue(BlockStateProperties.MOISTURE) == 7) next = next.setValue(WET, true);
        }
        l.setBlockAndUpdate(p, next);
    }
    @Override protected InteractionResult useItemOn(ItemStack held, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        if (held.is(Items.BONE_MEAL) || held.is(Items.WATER_BUCKET) || held.is(Items.BUCKET)) return InteractionResult.PASS;
        if (!held.isEmpty() && !held.is(Items.SHEARS) && !held.is(Items.GLASS_BOTTLE)) return InteractionResult.PASS;
        if (!player.mayBuild()) return InteractionResult.PASS;
        var branch = state.hasProperty(BRANCH) && hit.getLocation().x - pos.getX() >= 0.5 ? BRANCH : AGE;
        int age = state.getValue(branch);
        boolean early = (kind == Kind.HELLEBORE || kind == Kind.VALERIAN) && age == 2;
        if (!early && age != 3) { hint(player, "unripe"); return InteractionResult.SUCCESS; }
        if ((kind == Kind.DITTANY || kind == Kind.WORMWOOD || kind == Kind.MALLOWSWEET) && !held.is(Items.SHEARS)) { hint(player, "shears"); return InteractionResult.SUCCESS; }
        if (kind == Kind.BUBOTUBER && (!held.is(Items.GLASS_BOTTLE) || !player.getOffhandItem().is(item("herbology_gloves")))) { hint(player,"gloves"); return InteractionResult.SUCCESS; }
        if (!(level instanceof ServerLevel server)) return InteractionResult.SUCCESS;
        String produce = kind.yield; int count = 1;
        switch(kind) {
            case BUBOTUBER -> held.consume(1, player);
            case HELLEBORE -> { if (age == 3) produce = "prime_hellebore_flower"; }
            case FLUXWEED -> {
                long t = Math.floorMod(server.getOverworldClockTime(), 24000L);
                if (server.dimension().equals(Level.OVERWORLD) && t >= 13000 && t < 23000 && server.environmentAttributes().getValue(EnvironmentAttributes.MOON_PHASE, pos) == MoonPhase.FULL_MOON) produce = "full_moon_fluxweed";
            }
            case WORMWOOD -> { if (state.getValue(WET)) produce = "damp_wormwood_cutting"; }
            case VALERIAN -> { if (age == 3) { produce = kind.id() + "_seedling"; count = 2; } }
            case ASPHODEL -> give(player, server, pos, kind.id() + "_seedling", 1);
            default -> {}
        }
        if (kind == Kind.VALERIAN || kind == Kind.ASPHODEL) server.removeBlock(pos, false);
        else {
            BlockState next = state.setValue(branch, kind == Kind.SHRIVELFIG || kind == Kind.DIRIGIBLE_PLUM ? 1 : 0);
            if (next.hasProperty(WET)) next = next.setValue(WET, false);
            server.setBlockAndUpdate(pos,next);
        }
        if (held.is(Items.SHEARS)) held.hurtAndBreak(1, player, hand);
        give(player, server, pos, produce, count);
        server.playSound(null, pos, net.minecraft.sounds.SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES, net.minecraft.sounds.SoundSource.BLOCKS, 0.7F, 1.1F);
        return InteractionResult.SUCCESS;
    }
    private static void give(Player p, ServerLevel l, BlockPos pos, String id, int count) {
        var stack = new ItemStack(item(id),count); if (!p.addItem(stack) && !stack.isEmpty()) popResource(l, pos, stack);
    }
    static final class Branched extends HerbCropBlock {
        Branched(Kind k, Properties p) { super(k,p); registerDefaultState(defaultBlockState().setValue(BRANCH,0)); }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) { super.createBlockStateDefinition(b); b.add(BRANCH); }
    }
    static final class Wormwood extends HerbCropBlock {
        Wormwood(Kind k, Properties p) { super(k,p); registerDefaultState(defaultBlockState().setValue(WET,false)); }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) { super.createBlockStateDefinition(b); b.add(WET); }
    }
    static final class Water extends HerbCropBlock implements SimpleWaterloggedBlock {
        Water(Kind k, Properties p) { super(k,p); registerDefaultState(defaultBlockState().setValue(WATER,false)); }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) { super.createBlockStateDefinition(b); b.add(WATER); }
        @Override public BlockState getStateForPlacement(BlockPlaceContext c) { return defaultBlockState().setValue(WATER, c.getLevel().getFluidState(c.getClickedPos()).isSourceOfType(Fluids.WATER)); }
        @Override protected FluidState getFluidState(BlockState s) { return s.getValue(WATER) ? Fluids.WATER.getSource(false) : super.getFluidState(s); }
        @Override protected BlockState updateShape(BlockState s, LevelReader l, ScheduledTickAccess ticks, BlockPos p, Direction d, BlockPos neighbor, BlockState other, RandomSource r) {
            if (s.getValue(WATER)) ticks.scheduleTick(p, Fluids.WATER, Fluids.WATER.getTickDelay(l));
            return super.updateShape(s,l,ticks,p,d,neighbor,other,r);
        }
    }
}
