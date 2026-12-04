package dev.mcharry.arcana.decor.material;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;

/** Internal worker: consumes exact raw NBT on stdin, never a world or region path. */
public final class LegacyHubChunkBulkEvidence {
    private static final int CELLS = 4096;
    private static final int PADDED_SINCE = 2529;
    private static final int MAX_NBT = 32 * 1024 * 1024;

    private LegacyHubChunkBulkEvidence() {}

    private record Form(int version, CompoundTag tag) {}

    /** Distinct source and target packings; never infer old packing from an array length. */
    private record Cells(ListTag palette, long[] data, boolean padded, int width) {
        static Cells read(CompoundTag section, boolean target, int version) {
            boolean nested = section.contains("block_states");
            if (target && !nested) throw new IllegalStateException("No fixed block_states in section");
            CompoundTag fields = nested ? section.getCompound("block_states").orElseThrow() : section;
            String key = fields.contains("palette") ? "palette" : "Palette";
            ListTag palette = fields.getList(key).orElseThrow();
            if (palette.isEmpty() || palette.size() > CELLS) throw new IllegalStateException("Invalid palette size");
            String packed = fields.contains("data") ? "data" : "BlockStates";
            long[] data = fields.contains(packed) ? fields.getLongArray(packed).orElseThrow() : null;
            boolean padded = nested || version >= PADDED_SINCE;
            int width = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
            int perLong = Long.SIZE / width;
            int words = padded ? (CELLS + perLong - 1) / perLong : CELLS * width / Long.SIZE;
            if (data == null ? palette.size() != 1 : data.length != words) {
                throw new IllegalStateException("Invalid palette packing");
            }
            return new Cells(palette, data, padded, width);
        }

        int at(int cell) {
            int index = paletteIndex(data, padded, width, cell);
            if (index >= palette.size()) throw new IllegalStateException("Palette index outside defined values");
            return index;
        }
    }

    static int paletteIndex(long[] data, boolean padded, int width, int cell) {
        if (data == null) return 0;
        int perLong = Long.SIZE / width;
        int word = padded ? cell / perLong : cell * width / Long.SIZE;
        int offset = padded ? cell % perLong * width : cell * width % Long.SIZE;
        long value = data[word] >>> offset;
        if (!padded && offset + width > Long.SIZE) value |= data[word + 1] << (Long.SIZE - offset);
        return (int) (value & ((1L << width) - 1));
    }

    private static Map<Integer, CompoundTag> sections(CompoundTag chunk, boolean target) {
        var result = new HashMap<Integer, CompoundTag>();
        String key = target || chunk.contains("sections") ? "sections" : "Sections";
        for (var entry : chunk.getList(key).orElseThrow()) {
            if (!(entry instanceof CompoundTag section)) throw new IllegalStateException("Invalid section entry");
            int y = section.getInt(!target && section.contains("y") ? "y" : "Y").orElseThrow();
            if (result.put(y, section) != null) throw new IllegalStateException("Duplicate section Y");
        }
        return result;
    }

    private static final class NativeSection {
        private final Cells cells;
        private final String[] values;
        private final String[] errors;

        NativeSection(CompoundTag section, int target) {
            if (section == null) throw new IllegalStateException("Fixed section is absent");
            cells = Cells.read(section, true, target);
            values = new String[cells.palette.size()];
            errors = new String[values.length];
        }

        void observe(JsonObject buckets, int cell, int cx, int sy, int cz) {
            int index = cells.at(cell);
            if (values[index] == null && errors[index] == null) {
                try {
                    values[index] = LegacyHubChunkEvidence.nativeState(cells.palette.get(index));
                } catch (RuntimeException failure) {
                    errors[index] = reason(failure);
                }
            }
            if (errors[index] == null) tally(buckets, "states", values[index], cell, cx, sy, cz);
            else tally(buckets, "unresolved", errors[index], cell, cx, sy, cz);
        }
    }

    private static String reason(Exception failure) {
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null ? "" : ": " + message.substring(0, Math.min(300, message.length())));
    }

    private static JsonObject bucket(JsonObject root, String name) {
        if (!root.has(name)) root.add(name, new JsonObject());
        return root.getAsJsonObject(name);
    }

    private static void tally(JsonObject form, String kind, String label, int cell, int cx, int sy, int cz) {
        var group = bucket(form, kind);
        var row = bucket(group, label);
        if (!row.has("cells")) {
            row.addProperty("cells", 1);
            var xyz = new JsonArray();
            xyz.add(cx * 16 + (cell & 15));
            xyz.add(sy * 16 + (cell >> 8));
            xyz.add(cz * 16 + ((cell >> 4) & 15));
            row.add("example", xyz);
        } else row.addProperty("cells", row.get("cells").getAsInt() + 1);
    }

    private static int number(JsonObject o, String key) { return o.get(key).getAsInt(); }
    private static String text(JsonObject o, String key) { return o.get(key).getAsString(); }

    private static JsonObject compare(InputStream raw, JsonObject row, Map<String, Form> forms, SimpleRegionStorage storage,
            CompoundTag context, int target) throws Exception {
        int slot = number(row, "slot"), cx = number(row, "x"), cz = number(row, "z"), version = number(row, "version");
        int length = number(row, "bytes");
        if (slot < 0 || slot >= 1024 || version < 1451 || version >= target || length < 1 || length > MAX_NBT) {
            throw new IllegalArgumentException("Invalid chunk input");
        }
        byte[] bytes = raw.readNBytes(length);
        String sha = LegacyHubChunkEvidence.sha(bytes);
        if (bytes.length != length || !sha.equals(text(row, "sha256"))) throw new IllegalArgumentException("Changed raw chunk payload");
        var stream = new DataInputStream(new ByteArrayInputStream(bytes));
        var tag = NbtIo.read(stream, NbtAccounter.create(4L * MAX_NBT));
        var level = tag.contains("Level") ? tag.getCompound("Level").orElseThrow() : tag;
        if (stream.available() != 0 || NbtUtils.getDataVersion(tag, -1) != version
                || level.getInt("xPos").orElseThrow() != cx || level.getInt("zPos").orElseThrow() != cz) {
            throw new IllegalArgumentException("Incorrect source NBT header");
        }
        var oldSections = sections(level, false);
        // DFU may mutate its input; capture source section references from a separate NBT tree.
        Map<Integer, CompoundTag> newSections;
        String chunkError = null;
        try {
            newSections = sections(LegacyHubChunkEvidence.upgrade(storage, tag.copy(), context, target, cx, cz), true);
        } catch (RuntimeException failure) {
            newSections = Map.of();
            chunkError = reason(failure);
        }
        var result = new JsonObject();
        result.addProperty("slot", slot);
        result.addProperty("sha256", sha);
        var out = bucket(result, "forms");
        for (var spec : row.getAsJsonObject("sections").entrySet()) {
            int sy = Integer.parseInt(spec.getKey());
            var oldCells = Cells.read(oldSections.get(sy), false, version);
            var ids = new String[oldCells.palette.size()];
            for (var entry : spec.getValue().getAsJsonObject().entrySet()) {
                int index = Integer.parseInt(entry.getKey());
                String id = entry.getValue().getAsString();
                Form form = forms.get(id);
                if (form.version != version || !form.tag.equals(oldCells.palette.get(index))) {
                    throw new IllegalStateException("Exact old palette compound does not match request");
                }
                ids[index] = id;
            }
            NativeSection upgraded = null;
            String error = chunkError;
            if (error == null) {
                try {
                    upgraded = new NativeSection(newSections.get(sy), target);
                } catch (RuntimeException failure) {
                    error = reason(failure);
                }
            }
            for (int cell = 0; cell < CELLS; cell++) {
                String id = ids[oldCells.at(cell)];
                if (id == null) continue;
                var form = bucket(out, id);
                if (error != null) tally(form, "unresolved", error, cell, cx, sy, cz);
                else {
                    try {
                        upgraded.observe(form, cell, cx, sy, cz);
                    } catch (RuntimeException failure) {
                        tally(form, "unresolved", reason(failure), cell, cx, sy, cz);
                    }
                }
            }
        }
        return result;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected a verifier-owned scratch directory");
        var scratch = Path.of(args[0]).toRealPath();
        if (!scratch.getFileName().toString().startsWith("legacy-chunk-worker-")) throw new IllegalArgumentException("Invalid scratch directory");
        byte[] requests = Files.readAllBytes(scratch.resolve("requests.json"));
        var input = JsonParser.parseString(new String(requests, StandardCharsets.UTF_8)).getAsJsonObject();
        SharedConstants.tryDetectVersion();
        int target = SharedConstants.getCurrentVersion().dataVersion().version();
        if (!"arcana-legacy-chunk-bulk-worker-v1".equals(text(input, "schema")) || target != number(input, "target")
                || input.getAsJsonArray("chunks").size() > 1024) throw new IllegalArgumentException("Invalid bulk chunk requests");
        Bootstrap.bootStrap();
        var result = new JsonObject();
        result.addProperty("requests_sha256", LegacyHubChunkEvidence.sha(requests));
        result.addProperty("target", target);
        var expected = bucket(result, "individual");
        var rows = new JsonArray();
        result.add("chunks", rows);
        var nowhere = Files.createDirectory(scratch.resolve("unused-region-storage"));
        try (var storage = new SimpleRegionStorage(new RegionStorageInfo("arcana-bulk-proof", LegacyHubChunkEvidence.hubLevel(), "chunk"),
                nowhere, DataFixers.getDataFixer(), false, DataFixTypes.CHUNK)) {
            var context = LegacyHubChunkEvidence.hubContext();
            var forms = new HashMap<String, Form>();
            for (var entry : input.getAsJsonObject("forms").entrySet()) {
                var spec = entry.getValue().getAsJsonObject();
                var tag = TagParser.parseCompoundFully(text(spec, "snbt"));
                int version = number(spec, "version");
                var outcome = bucket(expected, entry.getKey());
                String state = null;
                try {
                    state = LegacyMaterialStates.resolve(LegacyMaterialStates.fix(tag.copy(), version, target));
                    outcome.addProperty("state", state);
                } catch (Exception failure) {
                    outcome.addProperty("unresolved", reason(failure));
                }
                if (spec.has("pinned_expected") && !text(spec, "pinned_expected").equals(state)) {
                    throw new IllegalStateException("Individual BLOCK_STATE comparator drifted: " + spec);
                }
                forms.put(entry.getKey(), new Form(version, tag));
            }
            for (var row : input.getAsJsonArray("chunks")) rows.add(compare(System.in, row.getAsJsonObject(), forms, storage, context, target));
            if (System.in.read() != -1) throw new IllegalArgumentException("Trailing data after the requested raw chunks");
        } finally {
            Util.shutdownExecutors();
        }
        try (var files = Files.list(nowhere)) {
            if (files.findAny().isPresent()) throw new IllegalStateException("Unexpected write to scratch region storage");
        }
        Files.writeString(scratch.resolve("result.json"), new Gson().toJson(result), StandardOpenOption.CREATE_NEW);
    }
}
