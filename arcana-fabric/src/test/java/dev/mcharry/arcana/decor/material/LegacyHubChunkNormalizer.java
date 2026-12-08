package dev.mcharry.arcana.decor.material;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagType;
import net.minecraft.nbt.visitors.CollectToTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;

/** A raw, offline CHUNK DFU worker. Its only path argument is an isolated scratch directory. */
public final class LegacyHubChunkNormalizer {
    private static final String REQUEST = "arcana-hub-native-chunk-normalize-request-v1";
    private static final String RECEIPT = "arcana-hub-native-chunk-normalize-receipt-v2";
    private static final String TYPED_SECTIONS = "typed_section_list";
    private static final String ABSENT_EMPTY_SECTIONS = "absent_empty_protochunk";
    private static final Set<String> TERRAIN_KEYS = Set.of("Sections", "sections", "Blocks", "blocks", "Add", "Data",
            "Palette", "palette", "BlockStates", "block_states");
    private static final int TARGET = 5023;
    private static final int MIN_VERSION = 1451;
    private static final int PADDED_SINCE = 2529;
    private static final int CELLS = 4096;
    private static final int MAX_NBT = 32 * 1024 * 1024;
    private static final long MAX_BATCH = 512L * 1024 * 1024;
    private static final int MAX_REQUEST = 512 * 1024;
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern RESOURCE = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_/.-]+");
    private static final Pattern PROPERTY = Pattern.compile("[a-z0-9_]+");
    private static final Pattern VALUE = Pattern.compile("[a-z0-9_+.-]+");
    private static final Set<String> EMPTY_SECTION = Set.of("Y", "BlockLight", "SkyLight", "block_light", "sky_light", "biomes");

    private LegacyHubChunkNormalizer() {}

    /** Use the native parser, but refuse duplicate decoded keys instead of its usual last-wins behavior. */
    private static final class UniqueKeys extends CollectToTag {
        private final ArrayDeque<Set<String>> keys = new ArrayDeque<>();

        private void enter(TagType<?> type) {
            if (type == CompoundTag.TYPE) keys.push(new HashSet<>());
            if (type == ListTag.TYPE) keys.push(Set.of());
            require(keys.size() <= 64, "excessive NBT nesting");
        }

        @Override public ValueResult visitRootEntry(TagType<?> type) {
            require(type == CompoundTag.TYPE, "NBT root is not a compound");
            enter(type);
            return super.visitRootEntry(type);
        }

        @Override public EntryResult visitEntry(TagType<?> type, String key) {
            require(keys.element().add(key), "duplicate NBT key: " + key);
            enter(type);
            return super.visitEntry(type, key);
        }

        @Override public EntryResult visitElement(TagType<?> type, int index) {
            enter(type);
            return super.visitElement(type, index);
        }

        @Override public ValueResult visitList(TagType<?> type, int count) {
            require(count >= 0 && count <= 2_000_000 && (count == 0 || type != EndTag.TYPE), "invalid NBT list type or length");
            return super.visitList(type, count);
        }

        @Override public ValueResult visitContainerEnd() {
            keys.pop();
            return super.visitContainerEnd();
        }
    }

    private static CompoundTag readTag(byte[] raw) throws IOException {
        var stream = new DataInputStream(new ByteArrayInputStream(raw));
        var visitor = new UniqueKeys();
        NbtIo.parse(stream, visitor, NbtAccounter.create(4L * MAX_NBT));
        require(stream.available() == 0, "trailing bytes after raw NBT root");
        return (CompoundTag) visitor.getResult();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    private static <T extends Tag> T typed(CompoundTag at, String key, Class<T> type) {
        var tag = at.get(key);
        require(type.isInstance(tag), "expected exact " + type.getSimpleName() + " at " + key);
        return type.cast(tag);
    }

    private static CompoundTag header(CompoundTag root, Spec spec, boolean after) {
        require(typed(root, "DataVersion", IntTag.class).value() == (after ? TARGET : spec.version), "NBT DataVersion differs from the request");
        require(!root.contains("__context"), "persisted DataFixer context is forbidden");
        CompoundTag level = root;
        if (root.contains("Level")) {
            require(!after && !root.contains("xPos") && !root.contains("zPos") && !root.contains("sections")
                    && !root.contains("Sections"), "ambiguous legacy Level wrapper");
            level = typed(root, "Level", CompoundTag.class);
            require(!level.contains("__context") && !level.contains("DataVersion"), "unexpected context or version inside Level");
        }
        require(typed(level, "xPos", IntTag.class).value() == spec.x && typed(level, "zPos", IntTag.class).value() == spec.z,
                "NBT xPos/zPos do not match the occupied slot");
        if (after || level.contains("Status")) require(!typed(level, "Status", StringTag.class).value().isEmpty(), "empty chunk Status");
        return level;
    }

    private static boolean hasNoTerrainTags(CompoundTag fields) {
        return TERRAIN_KEYS.stream().noneMatch(fields::contains);
    }

    private static boolean isSectionlessEmptySource(CompoundTag root, CompoundTag level) {
        return level.get("Status") instanceof StringTag status
                && (status.value().equals("empty") || status.value().equals("minecraft:empty"))
                && hasNoTerrainTags(level) && (root == level || hasNoTerrainTags(root));
    }

    /** A registry-independent name+properties comparison. A vanilla codec alone cannot attest unknown Arcana IDs. */
    private record State(String name, Map<String, String> properties) {
        boolean nonVanilla() { return !name.startsWith("minecraft:"); }

        static State read(Tag entry, boolean after) {
            // ListTag's native parser has already unwrapped mixed-list string entries.
            if (entry instanceof StringTag text) {
                require(after, "legacy string/wrapped-string palette cannot be proven as a CHUNK DFU input");
                return textState(text.value());
            }
            require(entry instanceof CompoundTag, "unsupported state palette entry (expected an exact compound or normalized text)");
            var compound = (CompoundTag) entry;
            String idKey = after ? "id" : "Name";
            String propsKey = after ? "properties" : "Properties";
            require(compound.keySet().equals(Set.of(idKey)) || compound.keySet().equals(Set.of(idKey, propsKey)),
                    "cannot prove palette compound wire (expected only " + idKey + " and optional " + propsKey + ", found " + compound.keySet() + ")");
            String name = typed(compound, idKey, StringTag.class).value();
            require(RESOURCE.matcher(name).matches(), "invalid compound palette block ID: " + name);
            var props = new HashMap<String, String>();
            if (compound.contains(propsKey)) {
                var values = typed(compound, propsKey, CompoundTag.class);
                for (String key : values.keySet()) property(props, key, typed(values, key, StringTag.class).value());
            }
            return new State(name, Map.copyOf(props));
        }

        private static State textState(String text) {
            int bracket = text.indexOf('[');
            String name = bracket < 0 ? text : text.substring(0, bracket);
            require(RESOURCE.matcher(name).matches(), "invalid normalized text state ID: " + text);
            var props = new HashMap<String, String>();
            if (bracket >= 0) {
                require(text.endsWith("]") && bracket + 2 < text.length(), "invalid normalized text properties: " + text);
                for (String pair : text.substring(bracket + 1, text.length() - 1).split(",", -1)) {
                    int separator = pair.indexOf('=');
                    require(separator > 0, "invalid normalized text property: " + pair);
                    property(props, pair.substring(0, separator), pair.substring(separator + 1));
                }
            }
            return new State(name, Map.copyOf(props));
        }

        private static void property(Map<String, String> props, String key, String value) {
            require(PROPERTY.matcher(key).matches() && VALUE.matcher(value).matches() && props.putIfAbsent(key, value) == null,
                    "invalid or duplicate block property " + key + "=" + value);
        }
    }

    private record Partition(State[] states, int[] indexes, int textEntries, int nonVanillaCells) {
        State at(int cell) { return states[indexes == null ? 0 : indexes[cell]]; }

        static Partition read(ListTag palette, Tag data, boolean padded, boolean after) {
            require(!palette.isEmpty() && palette.size() <= CELLS, "invalid block-state palette length");
            var states = new State[palette.size()];
            int text = 0;
            for (int i = 0; i < states.length; i++) {
                Tag entry = palette.get(i);
                states[i] = State.read(entry, after);
                if (entry instanceof StringTag) text++;
            }
            if (data == null) {
                require(states.length == 1, "multi-entry palette has no packed block-state data");
                return new Partition(states, null, text, states[0].nonVanilla() ? CELLS : 0);
            }
            require(data instanceof LongArrayTag, "expected a typed block-state long array");
            long[] longs = ((LongArrayTag) data).getAsLongArray();
            int width = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(states.length - 1));
            int perLong = Long.SIZE / width;
            int words = padded ? (CELLS + perLong - 1) / perLong : CELLS * width / Long.SIZE;
            require(longs.length == words, "unsupported block-state packing length");
            int[] indexes = new int[CELLS];
            int nonVanilla = 0;
            for (int cell = 0; cell < CELLS; cell++) {
                int word = padded ? cell / perLong : cell * width / Long.SIZE;
                int offset = padded ? cell % perLong * width : cell * width % Long.SIZE;
                long value = longs[word] >>> offset;
                if (!padded && offset + width > Long.SIZE) value |= longs[word + 1] << (Long.SIZE - offset);
                int index = (int) (value & ((1 << width) - 1));
                require(index < states.length, "packed block-state index outside the palette");
                indexes[cell] = index;
                if (states[index].nonVanilla()) nonVanilla++;
            }
            return new Partition(states, indexes, text, nonVanilla);
        }
    }

    private record Sections(Map<Integer, Partition> palettes, int total) {
        static Sections read(CompoundTag level, int version, boolean after) {
            var sections = new HashMap<Integer, Partition>();
            var seen = new HashSet<Integer>();
            require(!(level.contains("sections") && level.contains("Sections")), "conflicting section lists");
            var entries = typed(level, after || level.contains("sections") ? "sections" : "Sections", ListTag.class);
            for (Tag entry : entries) {
                require(entry instanceof CompoundTag, "non-compound chunk section");
                var section = (CompoundTag) entry;
                var height = section.get("Y");
                require(!section.contains("y") && (height instanceof ByteTag || height instanceof IntTag), "expected typed section Y");
                int y = height instanceof ByteTag b ? b.value() : ((IntTag) height).value();
                require(seen.add(y), "duplicate section Y: " + y);
                try {
                    boolean nested = section.contains("block_states");
                    require(!section.contains("palette") && !section.contains("data") && !section.contains("Blocks")
                            && !section.contains("Add") && !section.contains("Data"), "unsupported section palette layout");
                    if (nested) {
                        require(!section.contains("Palette") && !section.contains("BlockStates"), "mixed legacy and nested palettes");
                        var blockStates = typed(section, "block_states", CompoundTag.class);
                        require(Set.of("palette", "data").containsAll(blockStates.keySet()), "unknown nested block-state fields");
                        sections.put(y, Partition.read(typed(blockStates, "palette", ListTag.class), blockStates.get("data"), true, after));
                    } else if (!after && section.contains("Palette")) {
                        sections.put(y, Partition.read(typed(section, "Palette", ListTag.class), section.get("BlockStates"),
                                version >= PADDED_SINCE, false));
                    } else {
                        require(EMPTY_SECTION.containsAll(section.keySet()), "unknown fields on section without a supported block-state palette");
                    }
                } catch (IllegalArgumentException error) {
                    throw new IllegalArgumentException("section Y=" + y + ": " + error.getMessage(), error);
                }
            }
            return new Sections(sections, seen.size());
        }

        JsonObject coverage() {
            int entries = 0, text = 0, nonVanillaEntries = 0, nonVanillaCells = 0;
            for (Partition part : palettes.values()) {
                entries += part.states.length;
                text += part.textEntries;
                nonVanillaCells += part.nonVanillaCells;
                for (State state : part.states) if (state.nonVanilla()) nonVanillaEntries++;
            }
            var out = new JsonObject();
            out.addProperty("sections_with_palettes", palettes.size());
            out.addProperty("sections_without_palettes", total - palettes.size());
            out.addProperty("stored_cells", palettes.size() * CELLS);
            out.addProperty("compound_palette_entries", entries - text);
            out.addProperty("text_palette_entries", text);
            out.addProperty("non_vanilla_palette_entries", nonVanillaEntries);
            out.addProperty("non_vanilla_cells", nonVanillaCells);
            return out;
        }
    }

    private static int verifyNonVanilla(Sections source, Sections target) {
        int checked = 0;
        for (var entry : source.palettes.entrySet()) {
            int y = entry.getKey();
            var before = entry.getValue();
            var after = target.palettes.get(y);
            require(after != null, "native output lost the stored block-state section at Y=" + y);
            Set<State> targetStates = null;
            for (State state : before.states) {
                if (!state.nonVanilla()) continue;
                if (targetStates == null) targetStates = new HashSet<>(java.util.Arrays.asList(after.states));
                require(targetStates.contains(state), "native output lost or changed non-vanilla palette state " + state + " at Y=" + y);
            }
            if (before.nonVanillaCells == 0) continue;
            if (before.indexes == null && after.indexes == null) {
                // Palette membership already compared both single entries.
                checked += CELLS;
                continue;
            }
            for (int cell = 0; cell < CELLS; cell++) {
                State state = before.at(cell);
                if (state.nonVanilla()) {
                    if (!state.equals(after.at(cell))) {
                        throw new IllegalArgumentException("native output changed non-vanilla state " + state + " at section Y=" + y + ", cell=" + cell);
                    }
                    checked++;
                }
            }
        }
        return checked;
    }

    private record Spec(int slot, int x, int z, int version, int bytes, String sha256) {
        static Spec read(JsonObject row, int rx, int rz) {
            require(row.keySet().equals(Set.of("slot", "x", "z", "version", "bytes", "sha256")), "unknown or missing chunk request fields");
            var spec = new Spec(number(row, "slot"), number(row, "x"), number(row, "z"), number(row, "version"), number(row, "bytes"), sha(row, "sha256"));
            require(spec.slot >= 0 && spec.slot < 1024 && spec.x >> 5 == rx && spec.z >> 5 == rz
                    && spec.slot == ((spec.z & 31) << 5 | (spec.x & 31)), "chunk is not at the requested occupied region slot");
            require(spec.version >= MIN_VERSION && spec.version < TARGET, "unsupported source DataVersion (legacy, post-flattening only)");
            require(spec.bytes > 0 && spec.bytes <= MAX_NBT, "invalid raw input byte count");
            return spec;
        }
    }

    private static int number(JsonObject row, String key) {
        var value = row.getAsJsonPrimitive(key);
        require(value != null && value.isNumber() && value.getAsString().matches("-?(0|[1-9][0-9]*)"), "expected an exact integer for " + key);
        return Integer.parseInt(value.getAsString());
    }

    private static String text(JsonObject row, String key) {
        var value = row.getAsJsonPrimitive(key);
        require(value != null && value.isString(), "expected text for " + key);
        return value.getAsString();
    }

    private static String sha(JsonObject row, String key) {
        String value = text(row, key);
        require(SHA.matcher(value).matches(), "invalid SHA-256 for " + key);
        return value;
    }

    private static int normalize(InputStream in, JsonObject row, Spec spec, SimpleRegionStorage storage,
            CompoundTag context, JsonArray rows, long outputBudget, Path output) throws Exception {
        byte[] before = in.readNBytes(spec.bytes);
        require(before.length == spec.bytes && LegacyHubChunkEvidence.sha(before).equals(spec.sha256), "raw input does not match byte count and SHA-256");
        CompoundTag tag = readTag(before);
        var sourceLevel = header(tag, spec, false);
        boolean sectionlessSource = isSectionlessEmptySource(tag, sourceLevel);
        var source = sectionlessSource ? new Sections(Map.of(), 0) : Sections.read(sourceLevel, spec.version, false);
        CompoundTag fixed = LegacyHubChunkEvidence.upgrade(storage, tag, context, TARGET, spec.x, spec.z);
        var buffer = new ByteArrayOutputStream();
        NbtIo.write(fixed, new DataOutputStream(buffer));
        require(buffer.size() > 0 && buffer.size() <= MAX_NBT && buffer.size() <= outputBudget, "normalized NBT exceeds the output budget");
        byte[] after = buffer.toByteArray();
        var serialized = readTag(after);
        var targetLevel = header(serialized, spec, true);
        var target = sectionlessSource && isSectionlessEmptySource(serialized, targetLevel)
                ? new Sections(Map.of(), 0) : Sections.read(targetLevel, TARGET, true);
        int protectedCells = verifyNonVanilla(source, target);
        String name = "chunk-" + spec.slot + ".nbt";
        Files.write(output.resolve(name), after, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        var receipt = row.deepCopy();
        receipt.addProperty("normalized_file", name);
        receipt.addProperty("normalized_data_version", TARGET);
        receipt.addProperty("normalized_bytes", after.length);
        receipt.addProperty("normalized_sha256", LegacyHubChunkEvidence.sha(after));
        receipt.addProperty("non_vanilla_cells_verified_in_place", protectedCells);
        receipt.addProperty("source_section_layout", sectionlessSource ? ABSENT_EMPTY_SECTIONS : TYPED_SECTIONS);
        receipt.add("source_state_coverage", source.coverage());
        receipt.add("native_state_coverage", target.coverage());
        rows.add(receipt);
        return after.length;
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 1 && "--batch-loop".equals(args[0]), "expected the normalizer batch protocol");
        SharedConstants.tryDetectVersion();
        var version = SharedConstants.getCurrentVersion();
        require("26.3".equals(version.name()) && version.dataVersion().version() == TARGET,
                "worker must run against native Minecraft 26.3 (DataVersion 5023)");
        var cwd = Path.of("").toRealPath();
        require(cwd.getFileName().toString().startsWith("hub-native-compile-"), "invalid worker directory");
        try (var commands = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII))) {
            Bootstrap.bootStrap();
            String batch;
            while ((batch = commands.readLine()) != null) {
                require(batch.matches("legacy-chunk-normalizer-[a-z0-9_]+"), "invalid scratch directory name");
                processBatch(cwd, batch, version.name());
            }
        } finally {
            Util.shutdownExecutors();
        }
    }

    private static void processBatch(Path cwd, String batch, String version) throws Exception {
        Path requested = cwd.resolve(batch);
        Path scratch = requested.toRealPath();
        require(requested.equals(scratch) && Files.isDirectory(scratch, LinkOption.NOFOLLOW_LINKS)
                && cwd.equals(scratch.getParent()) && cwd.getFileName().toString().startsWith("hub-native-compile-")
                && scratch.getFileName().toString().startsWith("legacy-chunk-normalizer-"), "invalid normalizer scratch directory");
        Path manifest = scratch.resolve("requests.json");
        require(Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS), "expected a normalizer request file");
        byte[] requestBytes;
        try (var input = Files.newInputStream(manifest, LinkOption.NOFOLLOW_LINKS)) {
            requestBytes = input.readNBytes(MAX_REQUEST + 1);
        }
        require(requestBytes.length <= MAX_REQUEST, "request manifest too large");
        var gson = new GsonBuilder().setStrictness(Strictness.STRICT).create();
        var request = gson.fromJson(new String(requestBytes, StandardCharsets.UTF_8), JsonObject.class);
        require(request.keySet().equals(Set.of("schema", "target", "dimension", "generator", "context_proof_sha256", "region_x", "region_z", "chunks"))
                && REQUEST.equals(text(request, "schema")) && number(request, "target") == TARGET
                && LegacyHubChunkEvidence.HUB.equals(text(request, "dimension"))
                && LegacyHubChunkEvidence.GENERATOR.equals(text(request, "generator")), "unsupported normalization request or non-flat Hub context");
        String contextProof = sha(request, "context_proof_sha256");
        int rx = number(request, "region_x"), rz = number(request, "region_z");
        var chunks = request.getAsJsonArray("chunks");
        require(chunks != null && !chunks.isEmpty() && chunks.size() <= 1024, "invalid number of chunks in a region batch");
        var specs = new Spec[chunks.size()];
        long inputBytes = 0;
        int previousSlot = -1;
        for (int i = 0; i < specs.length; i++) {
            var spec = Spec.read(chunks.get(i).getAsJsonObject(), rx, rz);
            require(spec.slot > previousSlot, "chunk slots must be unique and in increasing order");
            previousSlot = spec.slot;
            inputBytes += spec.bytes;
            specs[i] = spec;
        }
        require(inputBytes <= MAX_BATCH, "raw NBT batch exceeds the input budget");
        var rows = new JsonArray();
        Path output = Files.createDirectory(scratch.resolve("normalized"));
        Path nowhere = Files.createDirectory(scratch.resolve("unused-region-storage"));
        try (var input = Files.newInputStream(scratch.resolve("input.nbt"), LinkOption.NOFOLLOW_LINKS);
             var storage = new SimpleRegionStorage(new RegionStorageInfo("arcana-offline-normalization", LegacyHubChunkEvidence.hubLevel(), "chunk"),
                     nowhere, DataFixers.getDataFixer(), false, DataFixTypes.CHUNK)) {
            var context = LegacyHubChunkEvidence.hubContext();
            require(LegacyHubChunkEvidence.HUB.equals(typed(context, "dimension", StringTag.class).value())
                    && LegacyHubChunkEvidence.GENERATOR.equals(typed(context, "generator", StringTag.class).value()), "native context drifted");
            long budget = MAX_BATCH;
            for (int i = 0; i < specs.length; i++) {
                var spec = specs[i];
                try {
                    budget -= normalize(input, chunks.get(i).getAsJsonObject(), spec, storage, context, rows, budget, output);
                } catch (Exception failure) {
                    throw new IllegalArgumentException("chunk (" + spec.x + "," + spec.z + "), slot " + spec.slot + ", DataVersion "
                            + spec.version + ": " + failure.getMessage(), failure);
                }
            }
            require(input.read() == -1, "unexpected raw bytes after the last chunk");
        }
        try (var leftovers = Files.list(nowhere)) {
            require(leftovers.findAny().isEmpty(), "unexpected native region-storage output");
        }
        var receipt = new JsonObject();
        receipt.addProperty("schema", RECEIPT);
        receipt.addProperty("requests_sha256", LegacyHubChunkEvidence.sha(requestBytes));
        receipt.addProperty("minecraft_version", version);
        receipt.addProperty("target_data_version", TARGET);
        receipt.addProperty("dimension", LegacyHubChunkEvidence.HUB);
        receipt.addProperty("generator", LegacyHubChunkEvidence.GENERATOR);
        receipt.addProperty("context_proof_sha256", contextProof);
        receipt.addProperty("context_proof_verified_by_worker", false);
        receipt.addProperty("candidate_write_authority", false);
        receipt.addProperty("region_x", rx);
        receipt.addProperty("region_z", rz);
        receipt.add("chunks", rows);
        Path pending = scratch.resolve("receipt.tmp");
        Files.writeString(pending, gson.toJson(receipt) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        Files.move(pending, scratch.resolve("receipt.json"), StandardCopyOption.ATOMIC_MOVE);
    }
}
