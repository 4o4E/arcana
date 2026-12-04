package dev.mcharry.arcana.decor.furniture;

import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.entity.DecorationInteraction;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Static, offline-writable palette. The part ID and facing encode the reciprocal anchor offset. */
public final class HubFurnitureBlocks {
    private static final Set<String> TABLES = Set.of("decor/small_table", "decor/small_table_cloth", "decor/large_table_end",
            "decor/large_table_middle", "decor/large_table_middle_leg");
    private static final Set<String> DIAGONALS = Set.of("decor/table/45_bench", "decor/table/45_no_bench",
            "decor/table/45_no_bench_wooden_floor");
    private static final Map<String, BlockPos> DIAGONAL_PARTS = Map.of(
            "west", new BlockPos(-1, 0, 0), "north", new BlockPos(0, 0, -1),
            "south", new BlockPos(0, 0, 1), "east", new BlockPos(1, 0, 0),
            "south_east", new BlockPos(1, 0, 1));
    // Composite writes must not recursively treat their own removals as external breaks.
    private static final int INTERNAL_WRITE = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    private HubFurnitureBlocks() {}

    public static void init() {
        ServerChunkEvents.CHUNK_LOAD.register((level, loaded, generated) -> {
            // Revisit both directions across a chunk edge. No chunk is forced to load,
            // and an old 1.5 chair without an upper part is never destroyed by this check.
            var pos = loaded.getPos();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    var chunk = dx == 0 && dz == 0 ? loaded : level.getChunkSource().getChunkNow(pos.x() + dx, pos.z() + dz);
                    if (chunk != null) scheduleParts(level, chunk);
                }
            }
        });
    }

    private static void scheduleParts(ServerLevel level, LevelChunk chunk) {
        var chunkPos = chunk.getPos();
        var sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            var section = sections[i];
            if (!section.maybeHas(state -> state.getBlock() instanceof Part)) continue;
            int y0 = level.getSectionYFromSectionIndex(i) << 4;
            for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                if (section.getBlockState(x, y, z).getBlock() instanceof Part part) {
                    level.scheduleTick(new BlockPos(chunkPos.getMinBlockX() + x, y0 + y, chunkPos.getMinBlockZ() + z), part, 1);
                }
            }
        }
    }

    /** Called from the existing decor catalog registration, on both client and server. */
    public static Block createAnchor(String id, BlockBehaviour.Properties properties, VoxelShape catalogCollision) {
        if (TABLES.contains(id)) return new Anchor(properties, new FurnitureGeometry.Cell(catalogCollision, Shapes.empty()), false, false);
        if (!id.equals("decor/chair") && !DIAGONALS.contains(id)) return null;
        String model = id.substring("decor/".length());
        boolean chair = model.equals("chair"), bench = model.equals("table/45_bench");
        Map<String, BlockPos> partOffsets = new LinkedHashMap<>();
        if (chair) {
            partOffsets.put("up", new BlockPos(0, 1, 0));
        } else {
            partOffsets.putAll(DIAGONAL_PARTS);
            if (bench) partOffsets.put("south_west", new BlockPos(-1, 0, 1));
        }
        var geometry = FurnitureGeometry.read(model, bench);
        if (geometry.size() != partOffsets.size() + 1 || !geometry.containsKey(BlockPos.ZERO)
                || !geometry.keySet().containsAll(partOffsets.values())) {
            throw new IllegalStateException("Furniture model no longer fits its fixed palette footprint: " + id + " " + geometry.keySet());
        }
        var anchor = new Anchor(properties, geometry.get(BlockPos.ZERO), chair, bench);
        partOffsets.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var key = ResourceKey.create(Registries.BLOCK, Arcana.id("furniture/" + model + "/" + entry.getKey()));
            var part = new Part(PropertiesFactory.part(key), geometry.get(entry.getValue()), anchor, entry.getValue());
            anchor.parts.add(Registry.register(BuiltInRegistries.BLOCK, key, part));
        });
        return anchor;
    }

    public static BlockItem createItem(Block block, Item.Properties properties) {
        return block instanceof Anchor anchor && !anchor.parts.isEmpty() ? new FurnitureItem(anchor, properties)
                : new BlockItem(block, properties);
    }

    public static boolean isFurniture(BlockState state) {
        return state.getBlock() instanceof FurnitureBlock;
    }

    public static boolean stillPresent(Level level, BlockPos pos, BlockState original) {
        return original.getBlock() instanceof Anchor anchor && level.isLoaded(pos)
                && level.getBlockState(pos) == original && anchor.hasParts(level, pos, original.getValue(FurnitureBlock.FACING));
    }

    private static BlockPos rotateOffset(BlockPos pos, Direction facing) {
        return switch (facing) {
            case NORTH -> pos;
            case EAST -> new BlockPos(-pos.getZ(), pos.getY(), pos.getX());
            case SOUTH -> new BlockPos(-pos.getX(), pos.getY(), -pos.getZ());
            case WEST -> new BlockPos(pos.getZ(), pos.getY(), -pos.getX());
            default -> throw new IllegalArgumentException("Nonhorizontal furniture facing " + facing);
        };
    }

    private abstract static class FurnitureBlock extends HorizontalDirectionalBlock {
        private final Map<Direction, VoxelShape> solid;
        private final Map<Direction, List<net.minecraft.world.phys.AABB>> seat;

        FurnitureBlock(Properties properties, FurnitureGeometry.Cell geometry) {
            super(properties.forceSolidOn());
            this.solid = Shapes.rotateHorizontal(geometry.solid());
            this.seat = new EnumMap<>(Direction.class);
            Shapes.rotateHorizontal(geometry.seat()).forEach((direction, shape) ->
                    seat.put(direction, shape.toAabbs().stream().map(box -> box.inflate(1e-5)).toList()));
            registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
        }

        @Override
        protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            builder.add(FACING);
        }

        @Override
        protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
            return solid.get(state.getValue(FACING));
        }

        @Override
        protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
            return getShape(state, level, pos, context);
        }

        @Override
        protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
            return useFurniture(state, level, pos, player, hit);
        }

        @Override
        protected InteractionResult useItemOn(ItemStack item, BlockState state, Level level, BlockPos pos, Player player,
                                               InteractionHand hand, BlockHitResult hit) {
            if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
            return useFurniture(state, level, pos, player, hit);
        }

        private InteractionResult useFurniture(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
            if (player.isShiftKeyDown() || player.isSpectator()) return InteractionResult.PASS;
            Direction facing = state.getValue(FACING);
            Anchor anchor = anchor();
            Vec3 localHit = hit.getLocation().subtract(Vec3.atLowerCornerOf(pos));
            boolean benchHit = anchor.bench && seat.get(facing).stream().anyMatch(box -> box.contains(localHit));
            if (!anchor.chair && !benchHit) return InteractionResult.PASS;
            BlockPos origin = origin(pos, facing);
            BlockState root = anchor.defaultBlockState().setValue(FACING, facing);
            if (!stillPresent(level, origin, root) || player.isPassenger()) return InteractionResult.PASS;
            if (!(level instanceof ServerLevel server)) return InteractionResult.SUCCESS_SERVER;
            Vec3 center = Vec3.atBottomCenterOf(origin);
            if (anchor.chair) return DecorationInteraction.sitAtBlock(player, server, origin, root, center,
                    facing.toYRot(), DecorationInteraction.SeatSurface.CHAIR);
            double x = switch (facing) { case NORTH, EAST -> -.67; default -> .67; };
            double z = switch (facing) { case NORTH, WEST -> .67; default -> -.67; };
            float yaw = (float) Math.toDegrees(Math.atan2(x, -z));
            return DecorationInteraction.sitAtBlock(player, server, origin, root, center.add(x, 0, z),
                    yaw, DecorationInteraction.SeatSurface.DIAGONAL_BENCH);
        }

        abstract Anchor anchor();
        abstract BlockPos origin(BlockPos pos, Direction facing);
    }

    private static final class Anchor extends FurnitureBlock {
        private final List<Part> parts = new ArrayList<>();
        private final boolean chair;
        private final boolean bench;

        Anchor(Properties properties, FurnitureGeometry.Cell geometry, boolean chair, boolean bench) {
            super(properties, geometry);
            this.chair = chair;
            this.bench = bench;
        }

        @Override
        Anchor anchor() { return this; }

        @Override
        BlockPos origin(BlockPos pos, Direction facing) { return pos; }

        @Override
        public BlockState getStateForPlacement(BlockPlaceContext context) {
            BlockState proposed = defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
            var configured = context.getItemInHand().get(DataComponents.BLOCK_STATE);
            if (configured != null) proposed = configured.apply(proposed);
            return proposed;
        }

        boolean hasParts(Level level, BlockPos pos, Direction facing) {
            for (var part : parts) {
                BlockPos cell = part.at(pos, facing);
                if (!level.isLoaded(cell) || level.getBlockState(cell) != part.state(facing)) return false;
            }
            return true;
        }

        void clearParts(ServerLevel level, BlockPos pos, Direction facing, BlockPos except) {
            for (var part : parts) {
                BlockPos cell = part.at(pos, facing);
                if (!cell.equals(except)) clearMatching(level, cell, part.state(facing));
            }
        }

        @Override
        protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
            clearParts(level, pos, state.getValue(FACING), null);
            super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
        }
    }

    private static final class Part extends FurnitureBlock {
        private final Anchor anchor;
        private final BlockPos offset;

        Part(Properties properties, FurnitureGeometry.Cell geometry, Anchor anchor, BlockPos offset) {
            super(properties, geometry);
            this.anchor = anchor;
            this.offset = offset;
        }

        @Override
        Anchor anchor() { return anchor; }

        @Override
        BlockPos origin(BlockPos pos, Direction facing) { return pos.subtract(rotateOffset(offset, facing)); }

        BlockPos at(BlockPos pos, Direction facing) { return pos.offset(rotateOffset(offset, facing)); }

        BlockState state(Direction facing) { return defaultBlockState().setValue(FACING, facing); }

        @Override
        protected RenderShape getRenderShape(BlockState state) {
            // The anchor renders the original model, including its overhang. A part supplies
            // only the local clipped collision and outline, never a duplicate baked model.
            return RenderShape.INVISIBLE;
        }

        @Override
        protected ItemStack getCloneItemStack(LevelReader level, BlockPos pos, BlockState state, boolean includeData) {
            return new ItemStack(anchor.asItem());
        }

        @Override
        public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
            if (level instanceof ServerLevel server) {
                var root = unlink(server, pos, state.getValue(FACING));
                if (root != null && !player.preventsBlockDrops() && player.hasCorrectToolForDrops(root)) {
                    Block.dropResources(root, level, pos, null, player, player.getMainHandItem());
                }
            }
            return super.playerWillDestroy(level, pos, state, player);
        }

        @Override
        protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
            unlink(level, pos, state.getValue(FACING));
            super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
        }

        @Override
        protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState prior, boolean movedByPiston) {
            super.onPlace(state, level, pos, prior, movedByPiston);
            if (level instanceof ServerLevel server) server.scheduleTick(pos, this, 1);
        }

        @Override
        protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
            Direction facing = state.getValue(FACING);
            BlockPos origin = origin(pos, facing);
            if (level.isLoaded(origin) && level.getBlockState(origin) != anchor.defaultBlockState().setValue(FACING, facing)) {
                clearMatching(level, pos, state);
            }
        }

        private BlockState unlink(ServerLevel level, BlockPos pos, Direction facing) {
            BlockPos origin = origin(pos, facing);
            BlockState expected = anchor.defaultBlockState().setValue(FACING, facing);
            if (!clearMatching(level, origin, expected)) return null;
            anchor.clearParts(level, origin, facing, pos);
            return expected;
        }
    }

    private static boolean clearMatching(ServerLevel level, BlockPos pos, BlockState expected) {
        return level.isLoaded(pos) && level.getBlockState(pos) == expected
                && level.setBlock(pos, Blocks.AIR.defaultBlockState(), INTERNAL_WRITE);
    }

    private static final class FurnitureItem extends BlockItem {
        private final Anchor anchor;

        FurnitureItem(Anchor block, Item.Properties properties) {
            super(block, properties);
            anchor = block;
        }

        @Override
        protected boolean canPlace(BlockPlaceContext context, BlockState state) {
            if (!super.canPlace(context, state)) return false;
            var level = context.getLevel();
            var origin = context.getClickedPos();
            var facing = state.getValue(FurnitureBlock.FACING);
            var collisionContext = context.getPlayer() == null ? CollisionContext.empty() : CollisionContext.of(context.getPlayer());
            for (var part : anchor.parts) {
                BlockPos pos = part.at(origin, facing);
                if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos) || !level.isLoaded(pos)
                        || !level.getBlockState(pos).isAir() || !level.isUnobstructed(part.state(facing), pos, collisionContext)) return false;
            }
            return true;
        }

        @Override
        protected boolean placeBlock(BlockPlaceContext context, BlockState state) {
            if (!(context.getLevel() instanceof ServerLevel level)) return super.placeBlock(context, state);
            var origin = context.getClickedPos();
            var facing = state.getValue(FurnitureBlock.FACING);
            List<Part> written = new ArrayList<>();
            boolean finished = false;
            try {
                for (Part part : anchor.parts) {
                    BlockPos pos = part.at(origin, facing);
                    if (!level.getBlockState(pos).isAir() || !level.setBlock(pos, part.state(facing), INTERNAL_WRITE)) return false;
                    written.add(part);
                }
                finished = super.placeBlock(context, state);
                return finished;
            } finally {
                if (!finished) for (Part part : written) clearMatching(level, part.at(origin, facing), part.state(facing));
            }
        }
    }

    private static final class PropertiesFactory {
        static BlockBehaviour.Properties part(ResourceKey<Block> key) {
            return BlockBehaviour.Properties.of().setId(key).strength(1.0F).sound(SoundType.WOOD).noOcclusion()
                    .pushReaction(PushReaction.IMMOVEABLE).noLootTable();
        }
    }
}
