package dev.mcharry.arcana.decor.material;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.block.state.BlockState;

/** Runs the actual Hub chunk DataFixer on isolated raw NBT samples. Never writes an Anvil region. */
public final class LegacyHubChunkEvidence {
    static final String HUB = "minecraft:witchcraft_and_wizardry";
    static final String GENERATOR = "minecraft:flat";

    static ResourceKey<net.minecraft.world.level.Level> hubLevel() {
        return ResourceKey.create(Registries.DIMENSION, Identifier.parse(HUB));
    }

    static CompoundTag hubContext() {
        return ChunkMap.getChunkDataFixContextTag(hubLevel(), Optional.of(Identifier.parse(GENERATOR)));
    }

    static CompoundTag upgrade(SimpleRegionStorage storage, CompoundTag tag, CompoundTag context, int target,
            int cx, int cz) {
        if (tag.contains("__context")) throw new IllegalStateException("Unexpected persisted DataFixer context");
        CompoundTag fixed = storage.upgradeChunkTag(tag, -1, context.copy(), target);
        if (fixed.getInt("xPos").orElseThrow() != cx || fixed.getInt("zPos").orElseThrow() != cz
                || NbtUtils.getDataVersion(fixed, -1) != target || fixed.contains("__context")) {
            throw new IllegalStateException("Native upgrade did not preserve the chunk address or set the target version");
        }
        return fixed;
    }

    private LegacyHubChunkEvidence() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected isolated chunk requests and a fresh receipt path");
        Path input = Path.of(args[0]).toRealPath();
        Path files = input.getParent();
        if (!files.getFileName().toString().startsWith("arcana-hub17-chunk-proof-")) {
            throw new IllegalArgumentException("Raw chunk witnesses must be in a dedicated disposable directory");
        }
        var requestBytes = Files.readAllBytes(input);
        var requests = JsonParser.parseString(new String(requestBytes, StandardCharsets.UTF_8)).getAsJsonObject();
        if (!"arcana-hub17-raw-chunk-witness-v1".equals(requests.get("schema").getAsString())
                || !HUB.equals(requests.get("dimension").getAsString())
                || !GENERATOR.equals(requests.get("generator").getAsString())) {
            throw new IllegalArgumentException("Expected raw samples from the registered flat Hub dimension");
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var version = SharedConstants.getCurrentVersion();
        int target = version.dataVersion().version();
        var level = hubLevel();
        var context = hubContext();
        var rows = new JsonArray();
        try (var storage = new SimpleRegionStorage(new RegionStorageInfo("arcana-witness", level, "chunk"),
                Files.createTempDirectory(files, "unused-region-"), DataFixers.getDataFixer(), false, DataFixTypes.CHUNK)) {
            for (var element : requests.getAsJsonArray("samples")) {
                var sample = element.getAsJsonObject();
                String filename = sample.get("file").getAsString();
                if (!filename.matches("chunk-[0-9]+\\.nbt")) throw new IllegalArgumentException("Invalid raw witness filename");
                var raw = files.resolve(filename).toRealPath();
                if (!raw.getParent().equals(files)) throw new IllegalArgumentException("Raw witness leaves its directory");
                int old = sample.get("data_version").getAsInt();
                var bytes = Files.readAllBytes(raw);
                String digest = sha(bytes);
                if (old >= target || !digest.equals(sample.get("sha256").getAsString())) {
                    throw new IllegalArgumentException("Changed or non-legacy raw witness: " + filename);
                }
                var tag = NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes)));
                if (NbtUtils.getDataVersion(tag, -1) != old) throw new IllegalArgumentException("Incorrect raw DataVersion");
                var receipt = new JsonObject();
                receipt.addProperty("file", filename);
                receipt.addProperty("raw_sha256", digest);
                receipt.addProperty("data_version", old);
                try {
                    int x = sample.get("x").getAsInt(), y = sample.get("y").getAsInt(), z = sample.get("z").getAsInt();
                    CompoundTag fixed = upgrade(storage, tag, context, target, x >> 4, z >> 4);
                    var state = select(fixed, x, y, z);
                    receipt.addProperty("native_state", state);
                    receipt.addProperty("matches_individual_state_evidence", state.equals(sample.get("expected").getAsString()));
                } catch (RuntimeException error) {
                    receipt.addProperty("unresolved", error.getMessage() == null ? error.getClass().getName() : error.getMessage());
                }
                rows.add(receipt);
            }
        } finally {
            Util.shutdownExecutors();
        }
        var report = new JsonObject();
        report.addProperty("schema", "arcana-hub17-native-chunk-sample-evidence-v1");
        report.addProperty("requests_sha256", sha(requestBytes));
        report.addProperty("dimension", HUB);
        report.addProperty("target_data_version", target);
        report.addProperty("candidate_write_authority", false);
        report.add("samples", rows);
        Files.writeString(Path.of(args[1]), new GsonBuilder().setPrettyPrinting().create().toJson(report) + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static String select(CompoundTag fixed, int x, int y, int z) {
        for (var entry : fixed.getListOrEmpty("sections")) {
            if (!(entry instanceof CompoundTag section) || section.getInt("Y").orElse(Integer.MIN_VALUE) != y >> 4) continue;
            var cells = section.getCompound("block_states").orElseThrow();
            var palette = cells.getListOrEmpty("palette");
            if (palette.isEmpty()) throw new IllegalStateException("Missing native palette");
            int index = 0;
            if (palette.size() != 1) {
                int width = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
                index = new SimpleBitStorage(width, 4096, cells.getLongArray("data").orElseThrow())
                        .get(((y & 15) << 8) | ((z & 15) << 4) | (x & 15));
            }
            if (index >= palette.size()) throw new IllegalStateException("Native palette index outside defined values");
            return nativeState(palette.get(index));
        }
        throw new IllegalStateException("The requested section did not survive the native upgrade");
    }

    static String nativeState(net.minecraft.nbt.Tag tag) {
        BlockState state = BlockState.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
        var props = new TreeMap<String, String>();
        state.getValues().forEach(v -> props.put(v.property().getName(), v.valueName()));
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        return props.isEmpty() ? id : id + props.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(",", "[", "]"));
    }

    static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
}
