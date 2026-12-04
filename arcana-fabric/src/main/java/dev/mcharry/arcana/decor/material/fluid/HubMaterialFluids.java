package dev.mcharry.arcana.decor.material.fluid;

import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;

public final class HubMaterialFluids {
    public static final Identifier WATER_ID = Identifier.fromNamespaceAndPath("arcana", "hub_material/water");
    public static final Identifier WATER_BUCKET_ID = WATER_ID.withSuffix("_bucket");
    private static LiquidBlock water;
    private static BucketItem waterBucket;

    private HubMaterialFluids() {}

    public static void init() {
        var blockKey = ResourceKey.create(Registries.BLOCK, WATER_ID);
        water = Registry.register(BuiltInRegistries.BLOCK, blockKey,
                new WaterBlock(Block.Properties.ofFullCopy(Blocks.WATER).setId(blockKey)));
        var bucketKey = ResourceKey.create(Registries.ITEM, WATER_BUCKET_ID);
        waterBucket = Registry.register(BuiltInRegistries.ITEM, bucketKey, new BucketItem(Fluids.WATER,
                new Item.Properties().setId(bucketKey).craftRemainder(Items.BUCKET).stacksTo(1)));
        DispenserBlock.registerBehavior(waterBucket, DispenserBlock.DISPENSER_REGISTRY.get(Items.WATER_BUCKET));
    }

    public static Map<Identifier, Block> sources() {
        return water == null ? Map.of() : Map.of(WATER_ID, Blocks.WATER);
    }

    public static List<Item> items() {
        return waterBucket == null ? List.of() : List.of(waterBucket);
    }

    public static boolean isWater(BlockState state) {
        return state.getBlock() == water;
    }

    public static boolean isWaterBucket(Object item) {
        return waterBucket != null && item == waterBucket;
    }

    /** Keep the native water write's level, including its canonical falling value. */
    public static BlockState carryWater(BlockState nativeWrite) {
        if (water == null || !nativeWrite.is(Blocks.WATER)) return nativeWrite;
        return water.defaultBlockState().setValue(LiquidBlock.LEVEL, nativeWrite.getValue(LiquidBlock.LEVEL));
    }

    public static BlockState inheritCarrier(BlockState write, BlockGetter level, BlockPos pos,
            BlockState previous, Direction flowDirection) {
        if (water == null || !write.is(Blocks.WATER) || previous.is(Blocks.WATER)) return write;
        boolean themed = isWater(previous) || isWater(level.getBlockState(pos.relative(flowDirection.getOpposite())));
        return themed ? carryWater(write) : write;
    }

    private static final class WaterBlock extends LiquidBlock {
        private WaterBlock(Properties properties) {
            // LiquidBlock owns the persisted LEVEL 0..15 and its two native fluid identities.
            super(Fluids.WATER, properties);
        }

        @Override
        public ItemStack pickupBlock(LivingEntity player, LevelAccessor level, BlockPos pos, BlockState state) {
            ItemStack vanilla = super.pickupBlock(player, level, pos, state);
            return vanilla.is(Items.WATER_BUCKET) ? new ItemStack(waterBucket) : vanilla;
        }
    }
}
