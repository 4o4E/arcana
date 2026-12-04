package dev.mcharry.arcana.decor.material;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.Dynamic;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;

/** Native BlockState DataFixer evidence only; not a substitute for decoding the containing chunk. */
public final class LegacyMaterialStates {
    private LegacyMaterialStates() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected an input report and a fresh output report");
        var requests = JsonParser.parseString(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8)).getAsJsonObject();
        if (!requests.get("schema").getAsString().equals("arcana-legacy-material-state-input-v1")) {
            throw new IllegalArgumentException("Incorrect legacy state receipt input");
        }
        var cases = requests.getAsJsonArray("cases");
        if (cases.isEmpty() || cases.size() > 100_000) throw new IllegalArgumentException("Unexpected legacy state case count");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        try {
            var version = SharedConstants.getCurrentVersion();
            int target = version.dataVersion().version();
            var receipts = new JsonArray();
            var keys = new HashSet<String>();
            for (var value : cases) {
                var item = value.getAsJsonObject();
                String key = item.get("key").getAsString();
                int source = item.get("data_version").getAsInt();
                String raw = item.get("snbt").getAsString();
                if (key.isBlank() || !keys.add(key) || source < 1 || source >= target || raw.length() > 16384) {
                    throw new IllegalArgumentException("Invalid or repeated exact input: " + key);
                }
                var row = new JsonObject();
                row.addProperty("key", key);
                row.addProperty("data_version", source);
                row.addProperty("snbt", raw);
                try {
                    Tag fixed = fix(TagParser.parseCompoundFully(raw), source, target);
                    row.addProperty("normalized_snbt", fixed.toString());
                    row.addProperty("native_state", resolve(fixed));
                } catch (Exception failure) {
                    row.addProperty("unresolved", failure.getMessage() == null ? failure.getClass().getName() : failure.getMessage());
                }
                receipts.add(row);
            }
            var output = new JsonObject();
            output.addProperty("schema", "arcana-legacy-material-state-evidence-v1");
            output.addProperty("scope", "individual_block_state_dfu_only");
            output.addProperty("candidate_write_authority", false);
            output.addProperty("minecraft", version.id());
            output.addProperty("target_data_version", target);
            output.add("cases", receipts);
            Files.writeString(Path.of(args[1]), new GsonBuilder().setPrettyPrinting().create().toJson(output) + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            System.out.println("ARCANA_LEGACY_STATE_EVIDENCE " + receipts.size() + " exact palette entries (no writes authorized)");
        } finally {
            Util.shutdownExecutors();
        }
    }

    static Tag fix(CompoundTag tag, int source, int target) {
        if (!tag.getString("Name").orElseThrow().startsWith("minecraft:")) {
            throw new IllegalArgumentException("Expected a native legacy block ID");
        }
        Dynamic<Tag> input = new Dynamic<>(NbtOps.INSTANCE, tag);
        return DataFixers.getDataFixer().update(References.BLOCK_STATE, input, source, target).getValue();
    }

    static String resolve(Tag fixed) throws Exception {
        String id;
        var props = new TreeMap<String, String>();
        if (fixed instanceof CompoundTag normalized) {
            id = normalized.getString("id").or(() -> normalized.getString("Name")).orElseThrow();
            var states = normalized.getCompound("properties").or(() -> normalized.getCompound("Properties"))
                    .orElseGet(CompoundTag::new);
            for (String name : states.keySet()) props.put(name, states.getString(name).orElseThrow());
        } else if (fixed instanceof StringTag scalar) {
            id = scalar.value();
        } else {
            throw new IllegalStateException("Fixer did not normalize to a native palette entry");
        }
        if (!id.startsWith("minecraft:")) throw new IllegalStateException("Fixer did not produce a known vanilla ID");
        var state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, describe(id, props), false).blockState();
        if (!BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(id)) {
            throw new IllegalStateException("Registry coerced the native slot to a different block");
        }
        var exact = new TreeMap<String, String>();
        state.getValues().forEach(v -> exact.put(v.property().getName(), v.valueName()));
        return describe(id, exact);
    }

    private static String describe(String id, TreeMap<String, String> props) {
        return props.isEmpty() ? id : id + props.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(",", "[", "]"));
    }
}
