package dev.mcharry.arcana.effect;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Mutable terrain has a per-chunk recovery journal, including across an unclean shutdown. */
public final class SpellTerrain {
    private static final int UPDATE = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE;
    private static final int MAX_ACTIVE = 512;
    private static final int MAX_CHANGES = 22;
    private static final Set<Block> FRAGILE = Set.of(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.COARSE_DIRT,
            Blocks.ROOTED_DIRT, Blocks.SAND, Blocks.RED_SAND, Blocks.GRAVEL, Blocks.SNOW, Blocks.SNOW_BLOCK,
            Blocks.OAK_LEAVES, Blocks.BIRCH_LEAVES, Blocks.SPRUCE_LEAVES);
    private static AttachmentType<Map<BlockPos, Rollback>> journal;
    private final ServerLevel level;
    private final Map<BlockPos, Change> changes = new HashMap<>();

    SpellTerrain(ServerLevel level) { this.level = level; }

    static void init() {
        journal = AttachmentRegistry.createPersistent(Identifier.fromNamespaceAndPath("arcana", "spell_terrain"),
                Codec.unboundedMap(Codec.STRING.<BlockPos>comapFlatMap(key -> {
                    try { return DataResult.success(BlockPos.of(Long.parseLong(key))); }
                    catch (NumberFormatException error) { return DataResult.error(() -> "Invalid rollback position: " + key); }
                }, pos -> Long.toString(pos.asLong())), Rollback.CODEC));
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> recover(chunk));
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            var e = SpellEffects.existing(level);
            if (e != null) e.terrain.unload(chunk);
        });
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, entity) -> !SpellEffects.actionsLocked(player) && !temporary(level, pos));
        UseItemCallback.EVENT.register((player, level, hand) -> SpellEffects.actionsLocked(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> SpellEffects.actionsLocked(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> player instanceof ServerPlayer serverPlayer
                && (SpellEffects.actionsLocked(serverPlayer) || temporary(level, hit.getBlockPos())
                || temporary(level, hit.getBlockPos().relative(hit.getDirection()))) ? InteractionResult.FAIL : InteractionResult.PASS);
    }

    public static boolean temporary(net.minecraft.world.level.LevelAccessor level, BlockPos pos) {
        if (!(level instanceof ServerLevel server)) return false;
        var e = SpellEffects.existing(server);
        var change = e == null ? null : e.terrain.changes.get(pos);
        return change != null && change.protectedTerrain;
    }

    static boolean loaded(ServerLevel level, Vec3 pos) { return chunk(level, BlockPos.containing(pos)) != null; }
    private static LevelChunk chunk(ServerLevel level, BlockPos pos) { return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4); }

    static double loadedDepth(ServerLevel level, Vec3 origin, Vec3 direction, double maximum) {
        for (double d = .5; ; d += .5) {
            double distance = Math.min(d, maximum);
            if (!loaded(level, origin.add(direction.scale(distance)))) return Math.max(0, d - .5);
            if (distance >= maximum) return maximum;
        }
    }

    static double waterRadius(int rank) { return 2 + (rank - 1) * .07; }

    void affect(LivingEntity caster, String id, Vec3 point, int rank) {
        if (!(caster instanceof ServerPlayer player) || !player.getAbilities().mayBuild) return;
        boolean water = id.equals("aguamenti");
        boolean fire = id.equals("incendio") || id.equals("confringo");
        boolean blast = id.equals("reducto") || id.equals("confringo");
        if (!water && !fire && !blast) return;
        int count = 0;
        if (blast) {
            int limit = fire ? MAX_CHANGES / 2 : MAX_CHANGES;
            for (BlockPos pos : nearby(point, 1.35 + (rank - 1) * .055)) {
                if (count >= limit) break;
                if (FRAGILE.contains(level.getBlockState(pos).getBlock()) && change(player, pos, Blocks.AIR.defaultBlockState(), 100, true)) count++;
            }
        }
        if (!water && !fire) return;
        double radius = water ? waterRadius(rank) : 1 + (rank - 1) * .055;
        if (water) {
            for (BlockPos pos : nearby(point, radius)) {
                if (count >= MAX_CHANGES) break;
                BlockState state = level.getBlockState(pos);
                if ((state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)) && extinguish(player, pos)) count++;
            }
            if (count > 0) level.playSound(null, point.x, point.y, point.z, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, .62f, 1.04f);
        }
        Vec3 origin = point;
        for (int i = 0; i < 3; i++) {
            BlockPos current = BlockPos.containing(origin);
            if (level.isOutsideBuildHeight(current.below()) || chunk(level, current) == null || !passable(current) || !passable(current.below())) break;
            origin = origin.add(0, -1, 0);
        }
        var state = (water ? Blocks.WATER : Blocks.FIRE).defaultBlockState();
        for (BlockPos pos : nearby(origin, radius)) {
            if (count >= MAX_CHANGES) break;
            if (level.isOutsideBuildHeight(pos.below()) || !level.getBlockState(pos).isAir() || !level.getBlockState(pos.below()).isSolid()) continue;
            if (change(player, pos, state, 100, true)) count++;
        }
    }

    private boolean passable(BlockPos pos) { return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty(); }

    private ArrayList<BlockPos> nearby(Vec3 point, double radius) {
        var list = new ArrayList<BlockPos>();
        int width = (int) Math.ceil(radius);
        var center = BlockPos.containing(point);
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-width, -width, -width), center.offset(width, width, width))) {
            if (level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || Vec3.atCenterOf(pos).distanceToSqr(point) > radius * radius || chunk(level, pos) == null) continue;
            list.add(pos.immutable());
        }
        list.sort(Comparator.comparingDouble(pos -> Vec3.atCenterOf(pos).distanceToSqr(point)));
        return list;
    }

    private boolean extinguish(ServerPlayer player, BlockPos pos) {
        if (!mayUse(player, pos)) return false;
        var old = changes.get(pos);
        if (old != null && old.rollback.matches(level.getBlockState(pos))) {
            finish(pos, old);
            return true;
        }
        return level.setBlock(pos, Blocks.AIR.defaultBlockState(), UPDATE);
    }

    private boolean mayUse(ServerPlayer player, BlockPos pos) {
        return chunk(level, pos) != null && level.getWorldBorder().isWithinBounds(pos) && player.mayInteract(level, pos);
    }

    private boolean change(ServerPlayer player, BlockPos pos, BlockState replacement, int ticks, boolean protect) {
        if (changes.size() >= MAX_ACTIVE || changes.containsKey(pos) || !mayUse(player, pos)) return false;
        var before = level.getBlockState(pos);
        if (before.hasBlockEntity() || before == replacement || !level.setBlock(pos, replacement, UPDATE)) return false;
        var entry = new Change(new Rollback(before, replacement, protect), level.getGameTime() + ticks, protect);
        changes.put(pos, entry);
        updateJournal(chunk(level, pos), pos, entry.rollback);
        return true;
    }

    void openDoor(LivingEntity caster, Vec3 point, double range, int ticks) {
        if (!(caster instanceof ServerPlayer player)) return;
        var hit = blockHit(caster, point, range);
        BlockPos pos = hit == null ? null : hit.getBlockPos();
        var eye = caster.getEyePosition();
        var look = caster.getViewVector(1);
        double depth = loadedDepth(level, eye, look, Math.min(range, eye.distanceTo(hit == null ? point : hit.getLocation()) + .02));
        for (double distance = .15; distance <= depth; distance += .15) {
            BlockPos sample = BlockPos.containing(eye.add(look.scale(distance)));
            BlockState state = level.getBlockState(sample);
            if (state.is(Blocks.IRON_DOOR) && state.getValue(DoorBlock.OPEN)) { pos = sample; break; }
        }
        if (pos == null || !mayUse(player, pos)) { doorHint(caster); return; }
        var selected = level.getBlockState(pos);
        boolean iron = selected.is(Blocks.IRON_DOOR);
        if (!iron && !selected.is(BlockTags.WOODEN_DOORS) && !selected.is(BlockTags.WOODEN_TRAPDOORS)
                && !selected.is(BlockTags.FENCE_GATES)) { doorHint(caster); return; }
        var open = BlockStateProperties.OPEN;
        if (!selected.hasProperty(open)) { doorHint(caster); return; }
        BlockPos other = null;
        BlockState adjacent = null;
        if (selected.getBlock() instanceof DoorBlock) {
            other = selected.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER ? pos.above() : pos.below();
            if (!mayUse(player, other)) { doorHint(caster); return; }
            adjacent = level.getBlockState(other);
            if (!adjacent.is(selected.getBlock()) || adjacent.getValue(DoorBlock.HALF) == selected.getValue(DoorBlock.HALF)) { doorHint(caster); return; }
        }
        if (iron) {
            boolean opening = !selected.getValue(open);
            level.setBlock(pos, selected.setValue(open, opening), UPDATE);
            level.setBlock(other, adjacent.setValue(open, opening), UPDATE);
            level.playSound(null, pos, opening ? SoundEvents.IRON_DOOR_OPEN : SoundEvents.IRON_DOOR_CLOSE, SoundSource.BLOCKS, .75f, 1);
        } else if (!selected.getValue(open) && changes.size() <= MAX_ACTIVE - (other == null ? 1 : 2)
                && (other == null || !changes.containsKey(other))) {
            if (change(player, pos, selected.setValue(open, true), ticks, false) && other != null && !adjacent.getValue(open)
                    && !change(player, other, adjacent.setValue(open, true), ticks, false)) finish(pos, changes.get(pos));
        }
    }

    private static void doorHint(LivingEntity caster) { SpellEffects.tell(caster, "请瞄准可操作的门、活板门或栅栏门。"); }

    private BlockHitResult blockHit(LivingEntity caster, Vec3 point, double range) {
        Vec3 eye = caster.getEyePosition(), direction = caster.getViewVector(1);
        // Respect the Combat trace endpoint instead of casting through a nearer living target.
        double depth = loadedDepth(level, eye, direction, Math.min(range, eye.distanceTo(point) + .08));
        var result = level.clip(new ClipContext(eye, eye.add(direction.scale(depth)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, caster));
        return result.getType() == HitResult.Type.BLOCK ? result : null;
    }

    void openChest(LivingEntity caster, Vec3 point, double range) {
        if (!(caster instanceof ServerPlayer player)) return;
        var hit = blockHit(caster, point, range);
        if (hit == null || !mayUse(player, hit.getBlockPos())) { chestHint(caster); return; }
        BlockPos pos = hit.getBlockPos();
        var state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof ChestBlock chest) || !(level.getBlockEntity(pos) instanceof ChestBlockEntity first)) { chestHint(caster); return; }
        ChestBlockEntity other = null;
        if (state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            BlockPos second = ChestBlock.getConnectedBlockPos(pos, state);
            if (!mayUse(player, second) || !(level.getBlockEntity(second) instanceof ChestBlockEntity secondChest)) { chestHint(caster); return; }
            other = secondChest;
        }
        Container contents = ChestBlock.getContainer(chest, state, level, pos, true);
        boolean pair = contents instanceof CompoundContainer compound && compound.contains(first) && other != null && compound.contains(other);
        if (contents == null || other != null && !pair) { chestHint(caster); return; }
        var second = other;
        Component custom = first.getCustomName();
        if (custom == null && second != null) custom = second.getCustomName();
        Component title = custom == null ? Component.translatable(pair ? "container.chestDouble" : "container.chest") : custom;
        player.openMenu(new SimpleMenuProvider((id, inventory, viewer) -> {
            ((RandomizableContainer) first).unpackLootTable(viewer);
            if (second != null) ((RandomizableContainer) second).unpackLootTable(viewer);
            return new ChestMenu(pair ? MenuType.GENERIC_9x6 : MenuType.GENERIC_9x3, id, inventory, contents, pair ? 6 : 3) {
                @Override public boolean stillValid(Player viewer) {
                    return viewer.level() == level && viewer.distanceToSqr(Vec3.atCenterOf(pos)) <= (range + 1) * (range + 1)
                            && live(first) && (second == null || live(second));
                }
            };
        }, title));
    }

    private boolean live(ChestBlockEntity entity) {
        return !entity.isRemoved() && chunk(level, entity.getBlockPos()) != null && level.getBlockEntity(entity.getBlockPos()) == entity;
    }

    private static void chestHint(LivingEntity caster) { SpellEffects.tell(caster, "请瞄准可访问的箱子。"); }

    void tick(long now) {
        for (var entry : java.util.List.copyOf(changes.entrySet())) {
            if (entry.getValue().until <= now) finish(entry.getKey(), entry.getValue());
        }
    }

    void shutdown() {
        for (var entry : java.util.List.copyOf(changes.entrySet())) finish(entry.getKey(), entry.getValue());
    }

    private void finish(BlockPos pos, Change change) {
        if (change == null || !changes.remove(pos, change)) return;
        LevelChunk chunk = chunk(level, pos);
        if (chunk == null) return; // recovery journal still recorded by the unloaded chunk
        if (change.rollback.matches(level.getBlockState(pos))) level.setBlock(pos, change.rollback.before, UPDATE);
        updateJournal(chunk, pos, null);
    }

    private void unload(LevelChunk chunk) {
        recover(chunk);
        var coordinates = chunk.getPos();
        changes.keySet().removeIf(pos -> (pos.getX() >> 4) == coordinates.x() && (pos.getZ() >> 4) == coordinates.z());
    }

    private static void recover(LevelChunk chunk) {
        AttachmentTarget target = (AttachmentTarget) chunk;
        Map<BlockPos, Rollback> saved = target.getAttached(journal);
        if (saved == null) return;
        var coordinates = chunk.getPos();
        for (var entry : saved.entrySet()) {
            BlockPos pos = entry.getKey();
            if ((pos.getX() >> 4) != coordinates.x() || (pos.getZ() >> 4) != coordinates.z() || chunk.isOutsideBuildHeight(pos)) continue;
            Rollback rollback = entry.getValue();
            if (rollback.matches(chunk.getBlockState(pos))) chunk.setBlockState(pos, rollback.before, UPDATE);
        }
        target.removeAttached(journal);
        chunk.markUnsaved();
    }

    private static void updateJournal(LevelChunk chunk, BlockPos pos, Rollback rollback) {
        if (chunk == null) return;
        AttachmentTarget target = (AttachmentTarget) chunk;
        Map<BlockPos, Rollback> copy = new HashMap<>(target.getAttachedOrElse(journal, Map.of()));
        if (rollback == null) copy.remove(pos); else copy.put(pos, rollback);
        if (copy.isEmpty()) target.removeAttached(journal); else target.setAttached(journal, Map.copyOf(copy));
        chunk.markUnsaved();
    }

    private record Change(Rollback rollback, long until, boolean protectedTerrain) {}
    private record Rollback(BlockState before, BlockState after, boolean terrain) {
        private static final Codec<Rollback> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockState.CODEC.fieldOf("before").forGetter(Rollback::before),
                BlockState.CODEC.fieldOf("after").forGetter(Rollback::after),
                Codec.BOOL.fieldOf("terrain").forGetter(Rollback::terrain)
        ).apply(instance, Rollback::new));
        boolean matches(BlockState state) { return state == after || terrain && state.is(after.getBlock()); }
    }
}
