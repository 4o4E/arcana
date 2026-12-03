package dev.mcharry.arcana.decor.physical;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A placeable block with a frozen visual and physical source state, not a display proxy. */
final class HubFixedBlock extends Block {
    private static final ThreadLocal<BlockState> CONSTRUCTING = new ThreadLocal<>();
    private final BlockState source;

    private HubFixedBlock(Properties properties, BlockState source) {
        super(properties);
        this.source = source;
    }

    static HubFixedBlock create(Properties properties, BlockState source) {
        // Block constructs its singleton state before this subclass's fields are set.
        BlockState previous = CONSTRUCTING.get();
        CONSTRUCTING.set(source);
        try {
            return new HubFixedBlock(properties, source);
        } finally {
            if (previous == null) CONSTRUCTING.remove();
            else CONSTRUCTING.set(previous);
        }
    }

    private BlockState source() {
        return source != null ? source : CONSTRUCTING.get();
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return source().getShape(level, pos, context);
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return source().getCollisionShape(level, pos, context);
    }

    @Override
    protected VoxelShape getEntityInsideCollisionShape(BlockState state, BlockGetter level, BlockPos pos, Entity entity) {
        return source().getEntityInsideCollisionShape(level, pos, entity);
    }

    @Override
    protected VoxelShape getBlockSupportShape(BlockState state, BlockGetter level, BlockPos pos) {
        return source().getBlockSupportShape(level, pos);
    }

    @Override
    protected VoxelShape getInteractionShape(BlockState state, BlockGetter level, BlockPos pos) {
        return source().getInteractionShape(level, pos);
    }

    @Override
    protected VoxelShape getVisualShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return source().getVisualShape(level, pos, context);
    }

    @Override
    protected VoxelShape getOcclusionShape(BlockState state) {
        return source().getOcclusionShape();
    }

    @Override
    protected boolean useShapeForLightOcclusion(BlockState state) {
        return source().useShapeForLightOcclusion();
    }

    @Override
    protected int getLightDampening(BlockState state) {
        return source().getLightDampening();
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state) {
        return source().propagatesSkylightDown();
    }

    @Override
    protected float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return source().getShadeBrightness(level, pos);
    }

    @Override
    protected boolean skipRendering(BlockState state, BlockState adjacent, Direction face) {
        BlockState adjacentSource = adjacent.getBlock() instanceof HubFixedBlock other ? other.source() : adjacent;
        return source().skipRendering(adjacentSource, face);
    }

    @Override
    protected boolean isPathfindable(BlockState state, PathComputationType type) {
        return source().isPathfindable(type);
    }

    @Override
    protected long getSeed(BlockState state, BlockPos pos) {
        return source().getSeed(pos);
    }

    @Override
    protected boolean isRandomlyTicking(BlockState state) {
        // Decorative crop/grass carriers are intentionally permanent. No crop
        // growth, habitat checks, connections, or other state changes are forwarded.
        return false;
    }
}
