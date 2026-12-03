package dev.mcharry.arcana.decor.migration;

import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.physical.HubPhysicalDecorations;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One-off native block writer, intentionally unavailable outside the disposable Hub candidate. */
public final class HubPhysicalMigration {
    public static final String STARTED = "ARCANA_HUB_BLOCKS_STARTED";
    public static final String PROGRESS = "ARCANA_HUB_BLOCKS_PROGRESS";
    public static final String COMPLETE = "ARCANA_HUB_BLOCKS_COMPLETE";
    public static final String FAILED = "ARCANA_HUB_BLOCKS_FAILED";
    public static final String BULK_PAIR = "ARCANA_HUB_BLOCKS_BULK_PAIR";
    public static final String BULK_VERIFIED = "ARCANA_HUB_BLOCKS_BULK_VERIFIED";
    private static final String BULK_MAP = "/arcana/hub-physical-map.json";
    private static final String PREFIX = "arcana.hubBlocks.";
    private static final Logger LOGGER = LoggerFactory.getLogger(HubPhysicalMigration.class);

    private HubPhysicalMigration() {}

    public static void init() {
        String plan = System.getProperty(PREFIX + "plan");
        String expected = System.getProperty(PREFIX + "expected");
        String sha256 = System.getProperty(PREFIX + "sha256");
        String bulk = System.getProperty(PREFIX + "verifyBulk");
        boolean hasWriterProperty = plan != null || expected != null || sha256 != null;
        if (!hasWriterProperty && (bulk == null || bulk.equals("false"))) return;
        try {
            boolean verifyBulk = "true".equals(bulk);
            if (bulk != null && !verifyBulk && !bulk.equals("false")) throw new IllegalArgumentException("verifyBulk must be true or false");
            if (verifyBulk && hasWriterProperty) throw new IllegalArgumentException("verifyBulk is mutually exclusive with write-plan properties");
            var session = new Session(verifyBulk ? null : HubBlockPlan.Args.parse(plan, expected, sha256));
            ServerLifecycleEvents.SERVER_STARTING.register(session::starting);
            ServerLifecycleEvents.SERVER_STARTED.register(session::start);
            ServerTickEvents.END_SERVER_TICK.register(session::tick);
            ServerLifecycleEvents.SERVER_STOPPING.register(session::stopping);
        } catch (RuntimeException e) {
            LOGGER.error("{} changed=0 expected={} reason={}", FAILED, expected, e.getMessage());
        }
    }

    static BlockState exactState(String text) throws Exception {
        var state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, false).blockState();
        // Do not accept omitted default properties, trailing data, or a noncanonical ordering.
        if (!BlockStateParser.serialize(state).equals(text)) throw new IllegalArgumentException("state is not canonical");
        if (state.hasBlockEntity()) throw new IllegalArgumentException("block-entity-capable state is forbidden");
        return state;
    }

    private static final class Session {
        private static final Path STAGE = Path.of("E:/MCharry/fabric-block-stage");
        private static final String MARKER_NAME = ".arcana-native-block-candidate";
        private static final String MARKER = "arcana-hub-native-blocks-v1";
        private static final ResourceKey<Level> DIMENSION = ResourceKey.create(Registries.DIMENSION,
                Identifier.fromNamespaceAndPath("minecraft", "witchcraft_and_wizardry"));
        // Load but do not persist or request simulation. Release tickets after the batch's lighting drains.
        private static final TicketType MIGRATION = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);
        private static final int FULL_RADIUS = 1;
        private static final int COPY_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE
                | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_SKIP_ON_PLACE;
        // Vanilla's 512-deep shape recursion is not useful for this migration; keep a full chunk halo resident.
        private static final int SHAPE_DEPTH = 8;
        private static final int BATCH_CHUNKS = 16;
        private static final int MAX_TICK_OPERATIONS = 16_384;
        private static final long TICK_NANOS = Duration.ofMillis(15).toNanos();
        private static final long PROGRESS_NANOS = Duration.ofSeconds(15).toNanos();
        private static final long STALL_NANOS = Duration.ofSeconds(90).toNanos();
        private static final long MAX_NANOS = Duration.ofHours(2).toNanos();
        private static final Direction[] DIRECTIONS = Direction.values();

        private enum Phase { PLAN, DISK, LOAD, CHECK, WRITE, VERIFY, LIGHT, DONE }
        private record Scan(ChunkPos pos, CollectFields collector, CompletableFuture<Void> future) {}

        private final HubBlockPlan.Args args;
        private final Map<ChunkPos, ChunkStatus> admitted = new HashMap<>();
        private final HashSet<Path> checkedRegions = new HashSet<>();
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private Phase phase = Phase.PLAN;
        private CompletableFuture<List<HubBlockPlan.Group<BlockState>>> planFuture;
        private CompletableFuture<?> pending;
        private List<HubBlockPlan.Group<BlockState>> groups;
        private List<Scan> scans;
        private Map<ChunkPos, ChunkStatus> needs;
        private Map<ChunkPos, LevelChunk> full;
        private int nextGroup, batchEnd, group, row, run, index = -1;
        private int changed, fast, completedChunks, ticketEnd;
        private long startedAt, stageAt, lastProgress;
        private Path regionDir;
        private ServerLevel level;
        private ServerChunkCache chunks;
        private boolean launched;

        Session(HubBlockPlan.Args args) { this.args = args; }

        void starting(MinecraftServer server) {
            try {
                if (!server.isDedicatedServer() || !STAGE.isAbsolute()) throw problem("not the dedicated Windows candidate server");
                Path expectedWorld = STAGE.resolve("world");
                requireExactDirectory(Path.of(""), STAGE);
                requireExactDirectory(server.getServerDirectory(), STAGE);
                requireExactDirectory(server.getWorldPath(LevelResource.ROOT), expectedWorld);
                Path marker = expectedWorld.resolve(MARKER_NAME);
                requireExactFile(marker);
                try (var file = Files.newInputStream(marker)) {
                    String content = new String(file.readNBytes(64), StandardCharsets.UTF_8);
                    if (!(content.equals(MARKER) || content.equals(MARKER + "\n") || content.equals(MARKER + "\r\n"))) {
                        throw problem("incorrect candidate marker contents");
                    }
                }
                regionDir = DimensionType.getStorageFolder(DIMENSION, expectedWorld).resolve("region");
                requireExactDirectory(regionDir, regionDir);
            } catch (Exception e) {
                fail(e);
            }
        }

        private static void requireExactDirectory(Path actual, Path expected) throws IOException {
            if (!actual.toAbsolutePath().normalize().equals(expected) || !actual.toRealPath().equals(expected)
                    || !Files.isDirectory(expected, LinkOption.NOFOLLOW_LINKS)) {
                throw problem("refusing non-candidate directory " + actual.toAbsolutePath().normalize() + "; expected " + expected);
            }
        }

        private static void requireExactFile(Path path) throws IOException {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !path.toRealPath().equals(path)) {
                throw problem("missing or linked candidate file " + path);
            }
        }

        void start(MinecraftServer server) {
            if (phase == Phase.DONE || launched) return;
            launched = true;
            try {
                level = server.getLevel(DIMENSION);
                if (regionDir == null || level == null || !DIMENSION.equals(level.dimension()) || level.isDebug() || level.noSave()) {
                    throw problem("missing or unwritable dimension " + DIMENSION.identifier());
                }
                requireEmpty(server);
                if (args == null) {
                    verifyBulk();
                    cleanUp();
                    return;
                }
                chunks = level.getChunkSource();
                int minSection = level.getMinY() >> 4;
                int maxSection = (level.getMinY() + level.getHeight() - 1) >> 4;
                startedAt = stageAt = lastProgress = System.nanoTime();
                LOGGER.info("{} changed=0 expected={} dimension={} plan={}", STARTED, args.expected(), DIMENSION.identifier(), args.path());
                planFuture = new CompletableFuture<>();
                var future = planFuture;
                Thread.ofVirtual().name("arcana-hub-block-plan").start(() -> {
                    try {
                        future.complete(HubBlockPlan.read(args, minSection, maxSection, HubPhysicalMigration::exactState));
                    } catch (Exception e) {
                        future.completeExceptionally(e);
                    }
                });
            } catch (Exception e) {
                fail(e);
            }
        }

        void tick(MinecraftServer server) {
            if (!launched || phase == Phase.DONE) return;
            try {
                requireEmpty(server);
                if (level.noSave()) throw problem("saving was disabled during migration");
                long now = System.nanoTime();
                if (now - startedAt > MAX_NANOS) throw problem("migration exceeded its two-hour limit");
                if (now - stageAt > STALL_NANOS) throw problem("timed out during " + phase + " at chunk group " + group);
                if (now - lastProgress >= PROGRESS_NANOS) reportProgress(now);
                switch (phase) {
                    case PLAN -> {
                        if (!planFuture.isDone()) return;
                        groups = planFuture.join();
                        planFuture = null;
                        prepareBatch();
                    }
                    case DISK -> {
                        if (!pending.isDone()) return;
                        pending.join();
                        requestTickets();
                    }
                    case LOAD -> loadBatch();
                    case CHECK, WRITE, VERIFY -> process(now, phase);
                    case LIGHT -> {
                        if (!pending.isDone()) return;
                        pending.join();
                        completedChunks = batchEnd;
                        releaseTickets();
                        nextGroup = batchEnd;
                        if (nextGroup == groups.size()) complete();
                        else prepareBatch();
                    }
                    default -> throw problem("unexpected migration phase " + phase);
                }
            } catch (Exception e) {
                fail(e);
            }
        }

        private void requireEmpty(MinecraftServer server) {
            if (server.getPlayerList().getPlayerCount() != 0) throw problem("candidate must run without connected players");
        }

        private void prepareBatch() throws IOException {
            batchEnd = Math.min(nextGroup + BATCH_CHUNKS, groups.size());
            group = ticketEnd = nextGroup;
            needs = new LinkedHashMap<>();
            full = new LinkedHashMap<>();
            // A radius-one loading ticket requests FULL for the target and its immediate halo. Check
            // the LOADING pyramid for EACH of those FULL requests, before allowing any ticket.
            for (int i = nextGroup; i < batchEnd; i++) {
                var target = groups.get(i);
                for (int x = -FULL_RADIUS; x <= FULL_RADIUS; x++) {
                    for (int z = -FULL_RADIUS; z <= FULL_RADIUS; z++) {
                        full.put(new ChunkPos(target.cx() + x, target.cz() + z), null);
                    }
                }
            }
            for (ChunkPos chunk : full.keySet()) {
                requirePersisted(chunk, ChunkStatus.FULL);
                // ChunkMap.prepareAccessibleChunk also schedules the generation pyramid's radius-one
                // status for holders neighboring each FULL holder. Admit those requests explicitly.
                for (int x = -1; x <= 1; x++) {
                    for (int z = -1; z <= 1; z++) {
                        if (x == 0 && z == 0) continue;
                        var neighbor = new ChunkPos(chunk.x() + x, chunk.z() + z);
                        if (!full.containsKey(neighbor)) requirePersisted(neighbor, ChunkLevel.getStatusAroundFullChunk(1));
                    }
                }
            }
            scans = new ArrayList<>();
            for (ChunkPos chunk : needs.keySet()) {
                if (admitted.containsKey(chunk)) continue;
                Path region = regionDir.resolve("r." + (chunk.x() >> 5) + "." + (chunk.z() >> 5) + ".mca");
                if (checkedRegions.add(region)) requireExactFile(region);
                Path external = regionDir.resolve("c." + chunk.x() + "." + chunk.z() + ".mcc");
                if (Files.exists(external, LinkOption.NOFOLLOW_LINKS)) requireExactFile(external);
                var fields = new CollectFields(new FieldSelector(StringTag.TYPE, "Status"),
                        new FieldSelector(IntTag.TYPE, "DataVersion"),
                        new FieldSelector(IntTag.TYPE, "xPos"), new FieldSelector(IntTag.TYPE, "zPos"));
                scans.add(new Scan(chunk, fields, chunks.chunkScanner().scanChunk(chunk, fields)));
            }
            pending = CompletableFuture.allOf(scans.stream().map(Scan::future).toArray(CompletableFuture[]::new));
            changePhase(Phase.DISK);
        }

        private void requirePersisted(ChunkPos chunk, ChunkStatus request) {
            needs.merge(chunk, request, ChunkStatus::max);
            var dependencies = ChunkPyramid.LOADING_PYRAMID.getStepTo(request).accumulatedDependencies();
            int radius = dependencies.getRadius();
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    int distance = Math.max(Math.abs(dx), Math.abs(dz));
                    if (distance > 0) {
                        needs.merge(new ChunkPos(chunk.x() + dx, chunk.z() + dz), dependencies.get(distance), ChunkStatus::max);
                    }
                }
            }
        }

        private void requestTickets() {
            int currentVersion = SharedConstants.getCurrentVersion().dataVersion().version();
            for (var scan : scans) {
                if (!(scan.collector().getResult() instanceof CompoundTag tag)
                        || tag.getIntOr("xPos", Integer.MIN_VALUE) != scan.pos().x()
                        || tag.getIntOr("zPos", Integer.MIN_VALUE) != scan.pos().z()
                        || tag.getIntOr("DataVersion", -1) < 1 || tag.getIntOr("DataVersion", -1) > currentVersion) {
                    throw problem("missing, invalid or incompatible persisted chunk " + scan.pos());
                }
                admitted.put(scan.pos(), SerializableChunkData.getChunkStatusFromTag(tag));
            }
            for (var entry : needs.entrySet()) {
                ChunkStatus present = admitted.get(entry.getKey());
                if (present == null || present.isBefore(entry.getValue())) {
                    throw problem("refusing to load/generate " + entry.getKey() + ": persisted " + present
                            + ", requires " + entry.getValue());
                }
            }
            needs = null;
            scans = null;
            var loads = new CompletableFuture<?>[batchEnd - ticketEnd];
            while (ticketEnd < batchEnd) {
                int i = ticketEnd++;
                var target = groups.get(i);
                loads[i - nextGroup] = chunks.addTicketAndLoadWithRadius(MIGRATION, new ChunkPos(target.cx(), target.cz()), FULL_RADIUS);
            }
            pending = CompletableFuture.allOf(loads);
            changePhase(Phase.LOAD);
        }

        private void loadBatch() {
            if (!pending.isDone()) return;
            pending.join();
            for (var entry : full.entrySet()) {
                if (entry.getValue() != null) continue;
                var at = entry.getKey();
                LevelChunk chunk = chunks.getChunkNow(at.x(), at.z());
                if (chunk == null) return;
                entry.setValue(chunk);
            }
            pending = null;
            resetCursor(Phase.CHECK);
        }

        private void resetCursor(Phase next) {
            group = nextGroup;
            row = run = 0;
            index = -1;
            changePhase(next);
        }

        private void process(long now, Phase action) {
            long deadline = now + TICK_NANOS;
            int operations = 0;
            while (group < batchEnd) {
                var target = groups.get(group);
                var data = target.rows().get(row);
                var chunk = full.get(new ChunkPos(target.cx(), target.cz()));
                int packed = data.runs()[run];
                if (index == -1) index = HubBlockPlan.start(packed);
                int end = HubBlockPlan.end(packed);
                int x = target.cx() << 4, y = data.sy() << 4, z = target.cz() << 4;
                if (action == Phase.CHECK) requirePhysicalCopy(data.source(), data.target());
                do {
                    pos.set(x + (index & 15), y + (index >>> 8), z + ((index >> 4) & 15));
                    apply(action, data, chunk);
                    ++index;
                    ++operations;
                    if ((operations & 63) == 0 && (operations >= MAX_TICK_OPERATIONS || System.nanoTime() >= deadline)) {
                        stageAt = System.nanoTime();
                        if (index < end) return;
                        break;
                    }
                } while (index < end);
                index = -1;
                if (++run == data.runs().length) {
                    run = 0;
                    if (++row == target.rows().size()) {
                        row = 0;
                        ++group;
                    }
                }
                if (operations >= MAX_TICK_OPERATIONS || ((operations & 63) == 0 && System.nanoTime() >= deadline)) {
                    stageAt = System.nanoTime();
                    return;
                }
            }
            switch (action) {
                case CHECK -> resetCursor(Phase.WRITE);
                case WRITE -> resetCursor(Phase.VERIFY);
                case VERIFY -> {
                    var light = chunks.getLightEngine();
                    pending = CompletableFuture.allOf(full.keySet().stream()
                            .map(chunk -> light.waitForPendingTasks(chunk.x(), chunk.z())).toArray(CompletableFuture[]::new));
                    changePhase(Phase.LIGHT);
                }
                default -> throw problem("invalid per-block action " + action);
            }
        }

        private static void requirePhysicalCopy(BlockState source, BlockState target) {
            if (HubPhysicalDecorations.sources().get(BuiltInRegistries.BLOCK.getKey(target.getBlock())) != source
                    || source.hasBlockEntity() || target.hasBlockEntity() || source.isSignalSource() || target.isSignalSource()
                    || source.hasAnalogOutputSignal() || target.hasAnalogOutputSignal()
                    || !source.getFluidState().isEmpty() || !target.getFluidState().isEmpty()) {
                throw problem("refusing a non-equivalent physical copy " + BlockStateParser.serialize(source)
                        + " -> " + BlockStateParser.serialize(target));
            }
        }

        private void apply(Phase action, HubBlockPlan.Row<BlockState> data, LevelChunk chunk) {
            if (action == Phase.CHECK && (!level.isInValidBounds(pos) || !level.getWorldBorder().isWithinBounds(pos))) {
                throw problem("invalid migration position " + pos.toShortString());
            }
            var actual = chunk.getBlockState(pos);
            var expected = action == Phase.VERIFY ? data.target() : data.source();
            if (actual != expected) {
                throw problem(action + " position " + pos.toShortString() + " expected "
                        + BlockStateParser.serialize(expected) + " but found " + BlockStateParser.serialize(actual));
            }
            // The live BE and the not-yet-materialized NBT are both protected, even for non-BE states.
            if (actual.hasBlockEntity() || chunk.getBlockEntities().containsKey(pos) || chunk.getBlockEntityNbt(pos) != null) {
                throw problem("refusing to modify block entity at " + pos.toShortString());
            }
            if (action != Phase.WRITE) return;
            // A checked copy delegates the original variant's shapes and light.
            // Store it through the normal chunk/heightmap/light pipeline without
            // rescanning neighboring survival rules for legacy decorative carriers.
            if (!level.setBlock(pos, data.target(), COPY_FLAGS, SHAPE_DEPTH)
                    || chunk.getBlockState(pos) != data.target()) {
                throw problem("native setBlock did not install target state at " + pos.toShortString());
            }
            ++changed;
            ++fast;
        }

        private static void verifyBulk() throws Exception {
            var accepted = new LinkedHashMap<String, String>();
            var destinations = new HashSet<String>();
            var stream = HubPhysicalMigration.class.getResourceAsStream(BULK_MAP);
            if (stream == null) throw problem("missing built-in bulk map " + BULK_MAP);
            try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                var blocks = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("blocks");
                for (var entry : blocks.entrySet()) {
                    var definition = entry.getValue().getAsJsonObject();
                    var bulk = definition.get("bulk");
                    if (bulk == null) continue;
                    if (!bulk.isJsonPrimitive() || !bulk.getAsJsonPrimitive().isBoolean()) {
                        throw problem("invalid bulk marker for " + entry.getKey());
                    }
                    if (!bulk.getAsBoolean()) continue;
                    String source = entry.getKey();
                    String target = definition.get("name").getAsString();
                    var exactSource = definition.get("source");
                    if (!source.startsWith("minecraft:") || source.contains("[") || !target.startsWith("arcana:hub_block/")
                            || !definition.getAsJsonObject("properties").isEmpty() || !destinations.add(target)
                            || (exactSource != null && (!exactSource.isJsonPrimitive()
                                || !exactSource.getAsJsonPrimitive().isString() || !source.equals(exactSource.getAsString())))) {
                        throw problem("invalid ID-only bulk pair " + source + " -> " + target);
                    }
                    String problem = staticPairIssue(exactState(source), exactState(target));
                    if (problem != null) throw problem("unproven runtime bulk pair " + source + " -> " + target + ": " + problem);
                    accepted.put(source, target);
                }
            }
            if (accepted.isEmpty()) throw problem("no bulk pairs declared in " + BULK_MAP);
            // A partial proof must never look actionable to the offline consumer.
            accepted.forEach((source, target) -> LOGGER.info("{} {} {}", BULK_PAIR, source, target));
            LOGGER.info("{} {}", BULK_VERIFIED, accepted.size());
        }

        private static boolean isStaticPair(BlockState source, BlockState target) {
            return staticPairIssue(source, target) == null;
        }

        private static String staticPairIssue(BlockState source, BlockState target) {
            if (source.getBlock().getClass() != Block.class) return "source is not a plain Block";
            if (HubPhysicalDecorations.sources().get(BuiltInRegistries.BLOCK.getKey(target.getBlock())) != source) {
                return "target is not registered against the exact persisted source";
            }
            if (!isPassiveCube(source) || !isPassiveCube(target)) return "not two passive full opaque cubes";
            // In 26.3 several of these predicates are tag-based rather than collision-based.
            for (var heightmap : Heightmap.Types.values()) {
                if (heightmap.isOpaque().test(source) != heightmap.isOpaque().test(target)) return "heightmap differs: " + heightmap;
            }
            if (LightEngine.hasDifferentLightProperties(source, target)
                    || source.emissiveRendering() != target.emissiveRendering()
                    || source.isLightPermeable() != target.isLightPermeable()) return "light behavior differs";
            if (!PoiTypes.forState(source).isEmpty() || !PoiTypes.forState(target).isEmpty()) return "POI state";
            if (source.instrument() != target.instrument() || source.getPistonPushReaction() != target.getPistonPushReaction()
                    || source.isRedstoneConductor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                        != target.isRedstoneConductor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) return "neighbor behavior differs";
            return null;
        }

        private static boolean isPassiveCube(BlockState state) {
            var at = BlockPos.ZERO;
            var getter = EmptyBlockGetter.INSTANCE;
            if (state.isAir() || !state.isSolid() || !state.isSolidRender() || !state.canOcclude()
                    || state.isRandomlyTicking() || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                    || state.isSignalSource() || state.hasAnalogOutputSignal() || state.hasOffsetFunction()
                    || state.getLightEmission() != 0 || state.propagatesSkylightDown()
                    || !state.isCollisionShapeFullBlock(getter, at) || !Block.isShapeFullBlock(state.getShape(getter, at))
                    || !Block.isShapeFullBlock(state.getOcclusionShape())
                    || !Block.isShapeFullBlock(state.getBlockSupportShape(getter, at))) return false;
            for (Direction dir : DIRECTIONS) if (!state.isFaceSturdy(getter, at, dir, SupportType.FULL)) return false;
            return true;
        }

        private void changePhase(Phase next) {
            phase = next;
            stageAt = System.nanoTime();
        }

        private void releaseTickets() {
            if (chunks == null || groups == null) return;
            for (int i = nextGroup; i < ticketEnd; i++) {
                var target = groups.get(i);
                chunks.removeTicketWithRadius(MIGRATION, new ChunkPos(target.cx(), target.cz()), FULL_RADIUS);
            }
            ticketEnd = nextGroup;
            full = null;
        }

        private void reportProgress(long now) {
            lastProgress = now;
            LOGGER.info("{} changed={} expected={} fast={} chunks={} totalChunks={} phase={} seconds={}", PROGRESS,
                    changed, args.expected(), fast, completedChunks, groups == null ? 0 : groups.size(), phase,
                    Duration.ofNanos(now - startedAt).toSeconds());
        }

        private void complete() {
            if (changed != args.expected()) throw problem("mismatch in final changed count");
            int total = groups.size();
            cleanUp();
            LOGGER.info("{} changed={} expected={} fast={} chunks={} seconds={} save=graceful-stop-required", COMPLETE,
                    changed, args.expected(), fast, total, Duration.ofNanos(System.nanoTime() - startedAt).toSeconds());
        }

        void stopping(MinecraftServer server) {
            if (launched && phase != Phase.DONE) fail(problem("server stopped before migration completed"));
        }

        private void fail(Exception error) {
            if (phase == Phase.DONE) return;
            Exception cause = error;
            if (error instanceof CompletionException ce && ce.getCause() instanceof Exception e) cause = e;
            Phase during = phase;
            cleanUp();
            LOGGER.error("{} changed={} expected={} phase={} reason={}", FAILED, changed,
                    args == null ? 0 : args.expected(), args == null ? "VERIFY_BULK" : during, cause.toString());
            LOGGER.debug("Hub physical migration failed", cause);
        }

        private void cleanUp() {
            releaseTickets();
            changePhase(Phase.DONE);
            if (planFuture != null) planFuture.cancel(false);
            planFuture = null;
            groups = null;
            scans = null;
            needs = null;
            pending = null;
            admitted.clear();
            checkedRegions.clear();
            chunks = null;
            level = null;
        }

        private static IllegalStateException problem(String detail) { return new IllegalStateException(detail); }
    }
}
