package dev.mcharry.arcana.decor.material;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Util;
import net.minecraft.world.level.block.state.BlockState;

/** Emits exact defaults and valid states from the unmodified engine without opening a world. */
public final class VanillaMaterialStates {
    private VanillaMaterialStates() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected a fresh JSON output path");
        var output = Path.of(args[0]);
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        try {
            var list = new JsonObject();
            var version = SharedConstants.getCurrentVersion();
            var blocks = new JsonObject();
            int total = 0;
            for (var id : BuiltInRegistries.BLOCK.keySet().stream().sorted(Comparator.comparing(Object::toString)).toList()) {
                if (!id.getNamespace().equals("minecraft")) throw new IllegalStateException("Non-vanilla block in native export: " + id);
                var block = BuiltInRegistries.BLOCK.getValue(id);
                var entry = new JsonObject();
                var states = new JsonArray();
                var values = block.getStateDefinition().getPossibleStates().stream().map(VanillaMaterialStates::state).sorted().toList();
                values.forEach(states::add);
                entry.addProperty("class", block.getClass().getName());
                entry.addProperty("default_state", state(block.defaultBlockState()));
                entry.addProperty("has_block_entity", block.defaultBlockState().hasBlockEntity());
                entry.addProperty("has_fluid_state", !block.defaultBlockState().getFluidState().isEmpty());
                entry.addProperty("is_signal_source", block.defaultBlockState().isSignalSource());
                entry.addProperty("has_analog_output", block.defaultBlockState().hasAnalogOutputSignal());
                entry.addProperty("randomly_ticks", block.defaultBlockState().isRandomlyTicking());
                entry.add("states", states);
                blocks.add(id.toString(), entry);
                total += values.size();
            }
            list.addProperty("schema", "arcana-vanilla-block-states-v1");
            list.addProperty("minecraft", version.id());
            list.addProperty("data_version", version.dataVersion().version());
            list.addProperty("state_count", total);
            list.add("blocks", blocks);
            Files.writeString(output, new GsonBuilder().setPrettyPrinting().create().toJson(list) + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            System.out.println("ARCANA_VANILLA_STATE_EXPORT " + blocks.size() + " blocks " + total + " states");
        } finally {
            Util.shutdownExecutors();
        }
    }

    private static String state(BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        var properties = new TreeMap<String, String>();
        state.getValues().forEach(value -> properties.put(value.property().getName(), value.valueName()));
        return properties.isEmpty() ? id : id + properties.entrySet().stream()
                .map(value -> value.getKey() + "=" + value.getValue()).collect(Collectors.joining(",", "[", "]"));
    }
}
