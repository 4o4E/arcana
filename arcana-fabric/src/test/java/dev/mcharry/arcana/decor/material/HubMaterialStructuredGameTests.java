package dev.mcharry.arcana.decor.material;

import com.google.gson.JsonObject;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Same isolated release as the registry observer; does not open a Hub save. */
public final class HubMaterialStructuredGameTests {
    private static final String PREFIX = "ARCANA_HUB_MATERIAL_STRUCTURED_NATIVE ";
    private static final String MATERIAL = "arcana:hub_material/";
    private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static final int COOLDOWN = 7;

    @GameTest(maxTicks = 50)
    public void hubMaterialStructuredNative(GameTestHelper test) throws Exception {
        if (!Boolean.getBoolean("arcana.hub.native.registry")) {
            test.succeed();
            return;
        }
        var loader = FabricLoader.getInstance();
        var arcana = loader.getModContainer("arcana").orElseThrow();
        var origin = arcana.getOrigin();
        require(!loader.isDevelopmentEnvironment() && origin.getKind() == ModOrigin.Kind.PATH
                && origin.getPaths().size() == 1, "Expected one packaged Arcana release");
        Path candidate = origin.getPaths().getFirst().toRealPath();
        require(Files.isRegularFile(candidate) && candidate.getFileName().toString().endsWith(".jar"), "Expected a release JAR");
        for (Class<?> owner : new Class<?>[]{Arcana.class, HubMaterialBlocks.class, HubMaterialBlockEntities.class}) {
            var code = owner.getProtectionDomain().getCodeSource();
            require(code != null && code.getLocation().getProtocol().equals("file")
                    && Files.isSameFile(Path.of(code.getLocation().toURI()), candidate), "Wrong code origin for " + owner.getName());
        }
        var sha = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(Files.newInputStream(candidate), sha)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        var version = SharedConstants.getCurrentVersion();
        require(version.name().equals("26.3") && version.dataVersion().version() == 5023, "Expected 26.3 / DataVersion 5023");
        var hopperId = Identifier.parse(MATERIAL + "hopper");
        var doorId = Identifier.parse(MATERIAL + "spruce_door");
        var hopper = (HopperBlock) registered(hopperId);
        var door = (DoorBlock) registered(doorId);
        require(HubMaterialBlockEntities.sources().get(hopperId) == Blocks.HOPPER
                && HubMaterialBlocks.sources().get(doorId) == Blocks.SPRUCE_DOOR
                && door.type() == ((DoorBlock) Blocks.SPRUCE_DOOR).type(), "Wrong native construction source or door type");

        var receipt = new JsonObject();
        receipt.addProperty("minecraft", version.name());
        receipt.addProperty("data_version", version.dataVersion().version());
        receipt.addProperty("arcana_version", arcana.getMetadata().getVersion().getFriendlyString());
        receipt.addProperty("jar_sha256", HexFormat.of().formatHex(sha.digest()));
        var pairs = new JsonObject();
        var hopperPairs = stateProduct(Blocks.HOPPER, hopper);
        var doorPairs = stateProduct(Blocks.SPRUCE_DOOR, door);
        require(hopperPairs.size() == 10 && doorPairs.size() == 64, "Wrong 26.3 structured state products");
        pairs.add("minecraft:hopper", hopperPairs);
        pairs.add("minecraft:spruce_door", doorPairs);
        receipt.add("pairs", pairs);

        var level = test.getLevel();
        var registries = level.registryAccess();
        BlockPos hopperPos = test.absolutePos(new BlockPos(2, 1, 1));
        // Hold relative to the actual structure rotation, rather than assuming an absolute east.
        BlockPos barrelPos = test.absolutePos(new BlockPos(3, 1, 1));
        Direction facing = Direction.getNearest(barrelPos.subtract(hopperPos), Direction.DOWN);
        require(hopperPos.relative(facing).equals(barrelPos), "Missing hopper output direction");
        var empty = ItemStack.EMPTY;
        var stock = new ItemStack(Items.DIAMOND, 2);
        stock.set(DataComponents.CUSTOM_NAME, Component.literal("Typed hopper fixture"));
        var second = new ItemStack(Items.AMETHYST_SHARD, 1);
        int hopperSaves = 0;
        for (BlockState old : Blocks.HOPPER.getStateDefinition().getPossibleStates()) {
            for (boolean stocked : new boolean[]{false, true}) {
                var source = (HopperBlockEntity) ((HopperBlock) Blocks.HOPPER).newBlockEntity(hopperPos, old);
                var targetState = hopper.withPropertiesOf(old);
                var target = hopper.newBlockEntity(hopperPos, targetState);
                require(source != null && target != null && source.getType() == BlockEntityTypes.HOPPER
                        && target.getType() == BlockEntityTypes.HOPPER && target.getClass() == source.getClass()
                        && target.getType().isValid(old) && target.getType().isValid(targetState)
                        && !target.getType().isValid(Blocks.STONE.defaultBlockState()), "Hopper native type or state membership changed");
                if (stocked) {
                    source.setItem(0, stock.copy());
                    source.setItem(4, second.copy());
                }
                CompoundTag saved = source.saveWithFullMetadata(registries);
                // Emulate the exact persisted TAG_Int after a partial transfer interval, not a new entity's default.
                saved.putInt("TransferCooldown", COOLDOWN);
                require(saved.getString("id").orElseThrow().equals("minecraft:hopper")
                        && saved.get("TransferCooldown") instanceof IntTag
                        && saved.getList("Items").orElseThrow().size() == (stocked ? 2 : 0), "Wrong native saved hopper wire");
                var loaded = (HopperBlockEntity) BlockEntity.loadStatic(hopperPos, targetState, saved, registries);
                require(loaded != null && loaded.getType() == BlockEntityTypes.HOPPER && loaded.getBlockState() == targetState
                        && ItemStack.matches(loaded.getItem(0), stocked ? stock : empty)
                        && ItemStack.matches(loaded.getItem(4), stocked ? second : empty)
                        && saved.equals(loaded.saveWithFullMetadata(registries)), "Hopper inventory/components/typed metadata failed exact resave");
                hopperSaves++;
            }
        }

        BlockPos lower = test.absolutePos(new BlockPos(1, 2, 3));
        BlockPos upper = lower.above();
        level.setBlock(lower.below(), Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
        int installedPairs = 0;
        for (BlockState before : Blocks.SPRUCE_DOOR.getStateDefinition().getPossibleStates()) {
            if (before.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER) continue;
            BlockState beforeUpper = before.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
            install(level, lower, before, beforeUpper);
            checkPair(test, lower, before);
            var next = door.withPropertiesOf(before);
            install(level, lower, next, door.withPropertiesOf(beforeUpper));
            checkPair(test, lower, next);
            require(next.updateShape(level, level, lower, Direction.UP, upper, level.getBlockState(upper), level.getRandom()) == next
                    && next.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER).updateShape(level, level, upper, Direction.DOWN,
                        lower, level.getBlockState(lower), level.getRandom()) == level.getBlockState(upper),
                    "Native pair update changed a coherent saved door");
            installedPairs++;
        }
        require(installedPairs == 32, "Not all coherent door groups were placed");
        var closed = door.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                .setValue(DoorBlock.OPEN, false).setValue(DoorBlock.POWERED, false);
        install(level, lower, closed, closed.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        var player = test.makeMockServerPlayerInLevel();
        player.setPos(Vec3.atCenterOf(lower));
        var opened = closed.setValue(DoorBlock.OPEN, true);
        for (BlockPos clicked : new BlockPos[]{upper, lower}) {
            require(level.getBlockState(clicked).useWithoutItem(level, player,
                    new BlockHitResult(Vec3.atCenterOf(clicked), Direction.NORTH, clicked, false)).consumesAction(), "Door ignores hand use");
            checkPair(test, lower, clicked.equals(upper) ? opened : closed);
        }
        level.setBlock(upper.east(), Blocks.REDSTONE_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
        checkPair(test, lower, opened.setValue(DoorBlock.POWERED, true));
        level.setBlock(upper.east(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        checkPair(test, lower, closed);
        for (BlockPos removed : new BlockPos[]{upper, lower}) {
            install(level, lower, closed, closed.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
            level.setBlock(removed, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            require(level.getBlockState(lower).isAir() && level.getBlockState(upper).isAir(), "Partner survived a broken half");
        }

        level.setBlock(barrelPos, Blocks.BARREL.defaultBlockState(), Block.UPDATE_ALL);
        var barrel = (Container) level.getBlockEntity(barrelPos);
        require(barrel != null && barrel.isEmpty(), "Missing empty recipient barrel");
        var sourceState = Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, facing).setValue(HopperBlock.ENABLED, true);
        level.setBlock(hopperPos, sourceState, Block.UPDATE_ALL);
        var liveSource = (HopperBlockEntity) level.getBlockEntity(hopperPos);
        require(liveSource != null, "Missing vanilla world hopper");
        liveSource.setItem(0, stock.copy());
        var saved = liveSource.saveWithFullMetadata(registries);
        saved.putInt("TransferCooldown", COOLDOWN);
        level.removeBlockEntity(hopperPos);
        var hopperState = hopper.withPropertiesOf(sourceState);
        level.setBlock(hopperPos, hopperState, Block.UPDATE_ALL);
        var loaded = (HopperBlockEntity) BlockEntity.loadStatic(hopperPos, hopperState, saved, registries);
        require(loaded != null, "Could not reload vanilla data against the replacement world state");
        level.setBlockEntity(loaded);
        require(level.getBlockEntity(hopperPos) == loaded && saved.equals(loaded.saveWithFullMetadata(registries)),
                "World did not accept exact loaded hopper data");
        test.runAtTickTime(2, () -> {
            int cooldown = loaded.saveWithFullMetadata(registries).getInt("TransferCooldown").orElseThrow();
            require(cooldown > 0 && cooldown < COOLDOWN && barrel.isEmpty() && ItemStack.matches(loaded.getItem(0), stock),
                    "Loaded cooldown did not progress without premature transfer");
        });
        test.runAtTickTime(10, () -> require(ItemStack.matches(barrel.getItem(0), stock.copyWithCount(1))
                && ItemStack.matches(loaded.getItem(0), stock.copyWithCount(1)), "First transfer did not honor the persisted interval"));
        require(hopperSaves == hopperPairs.size() * 2, "Missing empty or stocked native hopper cases");
        int observedHopperSaves = hopperSaves;
        int observedDoorPairs = installedPairs;
        test.runAtTickTime(28, () -> {
            require(ItemStack.matches(barrel.getItem(0), stock) && loaded.isEmpty(), "Real replacement ticker did not finish native transfer");
            var checks = new JsonObject();
            checks.addProperty("hopper_typed_save_load_resaves", observedHopperSaves);
            checks.addProperty("hopper_cooldown_native_transfer", true);
            checks.addProperty("door_placed_coherent_groups", observedDoorPairs);
            checks.addProperty("door_manual_redstone_and_break", true);
            receipt.add("checks", checks);
            System.out.println(PREFIX + receipt);
            test.succeed();
        });
    }

    private static void install(net.minecraft.server.level.ServerLevel level, BlockPos lower, BlockState first, BlockState second) {
        // Model the simultaneous palette replacement of two existing saved halves, with no intermediate neighbor event.
        level.setBlock(lower, first, QUIET);
        level.setBlock(lower.above(), second, QUIET);
    }

    private static void checkPair(GameTestHelper test, BlockPos lower, BlockState first) {
        var level = test.getLevel();
        BlockPos upper = lower.above();
        BlockState second = first.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
        require(level.getBlockState(lower) == first && level.getBlockState(upper) == second
                && first.canSurvive(level, lower) && second.canSurvive(level, upper)
                && level.getBlockEntity(lower) == null && level.getBlockEntity(upper) == null, "Wrong saved or synchronized door pair: " + first);
    }

    private static JsonObject stateProduct(Block source, Block target) {
        require(source != target && source.getClass() == target.getClass(), "Native class identity changed");
        var sourceStates = source.getStateDefinition().getPossibleStates();
        var targetStates = new HashSet<>(target.getStateDefinition().getPossibleStates());
        require(properties(source.defaultBlockState()).equals(properties(target.defaultBlockState())), "Native default changed");
        var pairs = new JsonObject();
        for (var old : sourceStates) {
            var next = target.withPropertiesOf(old);
            require(targetStates.remove(next) && properties(old).equals(properties(next)), "Native property product changed");
            pairs.addProperty(exactCodec(old), exactCodec(next));
        }
        require(targetStates.isEmpty() && pairs.size() == sourceStates.size(), "Native property product is not bijective");
        return pairs;
    }

    private static TreeMap<String, String> properties(BlockState state) {
        var values = new TreeMap<String, String>();
        state.getValues().forEach(value -> values.put(value.property().getName(), value.valueName()));
        return values;
    }

    private static String exactCodec(BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        var values = properties(state);
        var full = new CompoundTag();
        full.putString(StateHolder.ID_TAG, id);
        var props = new CompoundTag();
        values.forEach(props::putString);
        full.put(StateHolder.PROPERTIES_TAG, props);
        var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
        require(BlockState.CODEC.parse(NbtOps.INSTANCE, full).getOrThrow() == state
                && BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow() == state, "Native block state codec changed " + state);
        return id + values.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static Block registered(Identifier id) {
        var block = BuiltInRegistries.BLOCK.getOptional(id).orElseThrow();
        require(id.equals(BuiltInRegistries.BLOCK.getKey(block)), "Wrong registry ID " + id);
        return block;
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new IllegalStateException(detail);
    }
}
