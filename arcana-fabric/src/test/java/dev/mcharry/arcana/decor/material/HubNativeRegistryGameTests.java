package dev.mcharry.arcana.decor.material;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcharry.arcana.Arcana;
import dev.mcharry.arcana.decor.HubDecorations;
import dev.mcharry.arcana.decor.extension.HubExtendedBlocks;
import dev.mcharry.arcana.decor.material.barrier.HubMaterialBarrier;
import dev.mcharry.arcana.decor.material.circuit.HubMaterialCircuits;
import dev.mcharry.arcana.decor.material.fixture.HubMaterialFixtures;
import dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPlants;
import dev.mcharry.arcana.decor.material.plants.HubMaterialPots;
import dev.mcharry.arcana.decor.material.sample.HubMaterialSamples;
import dev.mcharry.arcana.decor.material.sapling.HubMaterialSaplings;
import dev.mcharry.arcana.decor.material.surface.HubMaterialSurfaces;
import dev.mcharry.arcana.decor.material.tiles.HubMaterialBlockEntities;
import dev.mcharry.arcana.decor.material.utility.HubMaterialUtilities;
import dev.mcharry.arcana.decor.physical.HubPhysicalDecorations;
import dev.mcharry.arcana.decor.restored.HubRestoredBlocks;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateHolder;

/** Registry and codec observer only. Does not place blocks, read Hub saves, or inspect rendering. */
public final class HubNativeRegistryGameTests {
    private static final String PREFIX = "ARCANA_HUB_NATIVE_REGISTRY_";
    private static final String CODEC = "BlockState.CODEC/NbtOps";
    private static final int MAP_LIMIT = 4 * 1024 * 1024;

    private record Family(String file, Class<?> owner, Map<Identifier, Block> sources, String kind) {}
    private record Construction(String map, String source, String kind) {
        JsonObject observation() {
            var row = new JsonObject();
            row.addProperty("map", map);
            row.addProperty("source", source);
            row.addProperty("kind", kind);
            return row;
        }
    }

    @GameTest
    public void exactPackagedArcanaBlockRegistry(GameTestHelper test) throws Exception {
        if (!Boolean.getBoolean("arcana.hub.native.registry")) {
            test.succeed(); // A normal dev suite is not a package receipt producer.
            return;
        }
        var loader = FabricLoader.getInstance();
        var arcana = loader.getModContainer("arcana").orElseThrow();
        var origin = arcana.getOrigin();
        require(!loader.isDevelopmentEnvironment() && origin.getKind() == ModOrigin.Kind.PATH
                && origin.getPaths().size() == 1, "Arcana must be loaded from one packaged candidate");
        Path candidate = origin.getPaths().getFirst().toRealPath();
        require(Files.isRegularFile(candidate) && candidate.getFileName().toString().endsWith(".jar"),
                "Arcana origin is not a regular candidate JAR");
        requirePackaged(Arcana.class, candidate);
        var version = SharedConstants.getCurrentVersion();
        require(version.name().equals("26.3") && version.dataVersion().version() == 5023,
                "Expected Minecraft 26.3 / DataVersion 5023");
        var maps = new JsonObject();
        var construction = new TreeMap<Identifier, Construction>();
        try (var archive = new JarFile(candidate.toFile())) {
            for (var family : List.of(
                    new Family("extended", HubExtendedBlocks.class, HubExtendedBlocks.sources(), "runtime_declaration"),
                    new Family("restored", HubRestoredBlocks.class, HubRestoredBlocks.sources(), "runtime_declaration"),
                    new Family("material-barrier", HubMaterialBarrier.class, HubMaterialBarrier.sources(), "runtime_map"),
                    new Family("material-blocks", HubMaterialBlocks.class, HubMaterialBlocks.sources(), "runtime_map"),
                    new Family("material-circuits", HubMaterialCircuits.class, HubMaterialCircuits.sources(), "runtime_map"),
                    new Family("material-fixtures", HubMaterialFixtures.class, HubMaterialFixtures.sources(), "runtime_map"),
                    new Family("material-fluids", HubMaterialFluids.class, HubMaterialFluids.sources(), "runtime_declaration"),
                    new Family("material-plants", HubMaterialPlants.class, HubMaterialPlants.sources(), "runtime_map"),
                    new Family("material-pots", HubMaterialPots.class, HubMaterialPots.sources(), "runtime_map"),
                    new Family("material-samples", HubMaterialSamples.class, HubMaterialSamples.sources(), "runtime_map"),
                    new Family("material-saplings", HubMaterialSaplings.class, HubMaterialSaplings.sources(), "runtime_map"),
                    new Family("material-surfaces", HubMaterialSurfaces.class, HubMaterialSurfaces.sources(), "runtime_map"),
                    new Family("material-tiles", HubMaterialBlockEntities.class, HubMaterialBlockEntities.sources(), "runtime_declaration"),
                    new Family("material-utility", HubMaterialUtilities.class, HubMaterialUtilities.sources(), "runtime_map"))) {
                observeFamily(archive, candidate, family, maps, construction);
            }
            observeLegacy(archive, candidate, maps, construction);
            var members = archive.stream().map(entry -> entry.getName())
                    .filter(name -> name.matches("arcana/hub-[a-z-]+-map\\.json")).sorted().toList();
            require(members.equals(maps.keySet().stream().sorted().toList()), "Unexpected or duplicate packaged Hub maps");
        }
        var ids = arcanaIds();
        for (var prefix : List.of("hub_block/", "hub_state/", "hub_restored/", "hub_extended/", "hub_material/")) {
            var expected = construction.keySet().stream().filter(id -> id.getPath().startsWith(prefix))
                    .collect(Collectors.toCollection(TreeSet::new));
            if (prefix.equals("hub_material/")) {
                // This block has a code registration and intentionally has no construction map.
                expected.add(Identifier.parse("arcana:hub_material/spawner_decoration"));
            }
            require(expected.equals(ids.stream().filter(id -> id.getPath().startsWith(prefix))
                    .collect(Collectors.toSet())), "Unexplained or missing registrations in " + prefix);
        }

        require(!ids.isEmpty(), "No Arcana blocks registered");
        var sha = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(Files.newInputStream(candidate), sha)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        var header = new JsonObject();
        header.addProperty("minecraft", version.name());
        header.addProperty("data_version", version.dataVersion().version());
        header.addProperty("arcana_version", arcana.getMetadata().getVersion().getFriendlyString());
        header.addProperty("jar_sha256", HexFormat.of().formatHex(sha.digest()));
        header.addProperty("block_count", ids.size());
        header.add("maps", maps);
        emit("HEADER", header);
        var candidateClasses = new java.util.HashSet<Class<?>>();
        for (var id : ids) {
            var block = registered(id);
            if (block.getClass().getName().startsWith("dev.mcharry.arcana.") && candidateClasses.add(block.getClass())) {
                requirePackaged(block.getClass(), candidate);
            }
            emit("BLOCK", observeBlock(id, block, construction.get(id)));
        }
        var end = new JsonObject();
        end.addProperty("block_count", ids.size());
        emit("END", end);
        test.succeed();
    }

    private static void observeFamily(JarFile archive, Path candidate, Family family, JsonObject maps,
                                      Map<Identifier, Construction> construction) throws Exception {
        String member = member(family.file());
        var map = packagedMap(archive, candidate, member, family.owner(), maps);
        var declared = family.file().equals("material-circuits") ? map : map.getAsJsonObject("sources");
        var expected = new TreeMap<Identifier, Block>();
        for (var entry : declared.entrySet()) {
            var source = Identifier.parse(entry.getKey());
            var target = Identifier.parse(entry.getValue().getAsString());
            var sourceBlock = registered(source);
            require(source.getNamespace().equals("minecraft") && registered(target) != sourceBlock
                    && expected.putIfAbsent(target, sourceBlock) == null, "Invalid source/target in " + member);
            add(construction, target, member, source.toString(), family.kind());
        }
        require(!expected.isEmpty() && expected.equals(family.sources()), "Packaged declarations disagree with runtime owner: " + member);
        if (family.file().equals("material-samples")) {
            var decorations = map.getAsJsonObject("decorations");
            String pottery = "arcana:hub_material/cocoa_pottery";
            String cocoa = "arcana:hub_material/cocoa";
            var id = Identifier.parse(pottery);
            var block = registered(id);
            require(decorations.keySet().equals(Set.of(pottery)) && decorations.get(pottery).getAsString().equals(cocoa)
                    && expected.containsKey(Identifier.parse(cocoa)) && block != registered(Identifier.parse(cocoa))
                    && block.getClass().getName().equals(family.owner().getPackageName() + ".HubCocoaPotteryBlock")
                    && family.sources().get(id) == null, "Cocoa pottery is a separate decoration, not the native crop");
            add(construction, id, member, cocoa, "runtime_decoration");
        }
    }

    private static void observeLegacy(JarFile archive, Path candidate, JsonObject maps,
                                      Map<Identifier, Construction> construction) throws Exception {
        String member = member("physical");
        var map = packagedMap(archive, candidate, member, HubPhysicalDecorations.class, maps);
        var sources = HubPhysicalDecorations.sources();
        var seen = new TreeSet<Identifier>();
        for (var entry : map.getAsJsonObject("blocks").entrySet()) {
            var row = entry.getValue().getAsJsonObject();
            var id = Identifier.parse(row.get("name").getAsString());
            String source = row.has("source") ? row.get("source").getAsString() : entry.getKey();
            var fixed = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, source, false).blockState();
            require(id.getPath().startsWith("hub_block/") && row.getAsJsonObject("properties").isEmpty()
                    && sources.get(id) == fixed && registered(id).getClass().getName()
                        .equals(HubPhysicalDecorations.class.getPackageName() + ".HubFixedBlock"),
                    "Physical map disagrees with the actual fixed-block owner: " + id);
            add(construction, id, member, source, "runtime_fixed_source");
            seen.add(id);
        }
        require(!seen.isEmpty() && seen.equals(sources.keySet()), "Physical map does not cover exactly the constructed blocks");
        member = member("decoration");
        map = packagedMap(archive, candidate, member, HubDecorations.class, maps);
        for (var entry : map.getAsJsonObject("blocks").entrySet()) {
            var row = entry.getValue().getAsJsonObject();
            var id = Identifier.parse(row.get("name").getAsString());
            if (!id.getPath().startsWith("hub_state/")) continue; // Not a construction entry for this owner.
            var block = registered(id);
            require(row.getAsJsonObject("properties").isEmpty() && block.getClass() == Block.class
                    && block.getStateDefinition().getProperties().isEmpty(), "Invalid registered display proxy: " + id);
            // Many legacy selectors can share this stateless proxy; its constructor has no source state.
            add(construction, id, member, null, "runtime_proxy");
        }
    }

    private static JsonObject packagedMap(JarFile archive, Path candidate, String name, Class<?> owner,
                                          JsonObject maps) throws Exception {
        requirePackaged(owner, candidate);
        var entry = archive.getJarEntry(name);
        require(entry != null && entry.getSize() > 0 && entry.getSize() <= MAP_LIMIT, "Missing or oversized map: " + name);
        try (var packaged = archive.getInputStream(entry); var resolved = owner.getResourceAsStream("/" + name)) {
            require(resolved != null, "Unresolved runtime map: " + name);
            var bytes = packaged.readNBytes(MAP_LIMIT + 1);
            require(bytes.length <= MAP_LIMIT && Arrays.equals(bytes, resolved.readNBytes(MAP_LIMIT + 1)),
                    "Runtime resource and candidate archive differ: " + name);
            var provenance = new JsonObject();
            provenance.addProperty("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            provenance.addProperty("owner_class", owner.getName());
            maps.add(name, provenance);
            return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static JsonObject observeBlock(Identifier id, Block block, Construction construction) {
        var defaultState = block.defaultBlockState();
        var nameOnly = new CompoundTag();
        nameOnly.putString(StateHolder.ID_TAG, id.toString());
        require(BlockState.CODEC.parse(NbtOps.INSTANCE, nameOnly).getOrThrow() == defaultState
                && BlockState.CODEC.parse(NbtOps.INSTANCE, StringTag.valueOf(id.toString())).getOrThrow() == defaultState,
                "Incorrect native default: " + id);
        var domain = new TreeMap<String, TreeSet<String>>();
        var observed = new TreeSet<String>();
        for (var state : block.getStateDefinition().getPossibleStates()) {
            var values = properties(state);
            require(state.getBlock() == block && values.size() == block.getStateDefinition().getProperties().size(),
                    "Incomplete native state shape: " + id);
            var encoded = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
            require(BlockState.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow() == state,
                    "Native encoded state failed registry identity: " + id + " " + values);
            if (encoded instanceof StringTag scalar) {
                require(state == defaultState && scalar.value().equals(id.toString()), "Invalid compact native state: " + id);
            } else if (encoded instanceof CompoundTag tag) {
                require(tag.getStringOr(StateHolder.ID_TAG, "").equals(id.toString()), "Incorrect native encoded ID: " + id);
                var props = tag.getCompoundOrEmpty(StateHolder.PROPERTIES_TAG);
                for (String key : props.keySet()) {
                    require(props.getString(key).orElseThrow().equals(values.get(key)), "Incorrect encoded property: " + id + " " + key);
                }
            } else {
                throw new IllegalStateException("Unexpected native encoded type: " + id + " " + values);
            }
            var explicit = new CompoundTag();
            explicit.putString(StateHolder.ID_TAG, id.toString());
            if (!values.isEmpty()) {
                var props = new CompoundTag();
                values.forEach(props::putString);
                explicit.put(StateHolder.PROPERTIES_TAG, props);
            }
            require(BlockState.CODEC.parse(NbtOps.INSTANCE, explicit).getOrThrow() == state,
                    "Native explicit NBT shape changed decoded state: " + id + " " + values);
            values.forEach((name, value) -> domain.computeIfAbsent(name, key -> new TreeSet<>()).add(value));
            require(observed.add(canonical(id, values)), "Duplicate canonical state: " + id + " " + values);
        }
        String defaultText = canonical(id, properties(defaultState));
        require(observed.remove(defaultText), "Default missing from registered native states: " + id);
        var states = new JsonArray();
        states.add(defaultText);
        observed.forEach(states::add);
        var domains = new JsonObject();
        domain.forEach((name, values) -> {
            var allowed = new JsonArray();
            values.forEach(allowed::add);
            domains.add(name, allowed);
        });
        var row = new JsonObject();
        row.addProperty("id", id.toString());
        row.addProperty("native_class", block.getClass().getName());
        row.addProperty("codec", CODEC);
        row.addProperty("codec_roundtrip", true);
        row.addProperty("default_state", defaultText);
        row.add("properties", domains);
        row.add("states", states);
        if (construction != null) row.add("construction", construction.observation());
        return row;
    }

    private static TreeMap<String, String> properties(BlockState state) {
        var values = new TreeMap<String, String>();
        state.getValues().forEach(value -> values.put(value.property().getName(), value.valueName()));
        return values;
    }

    private static String canonical(Identifier id, Map<String, String> values) {
        if (values.isEmpty()) return id.toString();
        return id + values.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static List<Identifier> arcanaIds() {
        return BuiltInRegistries.BLOCK.keySet().stream().filter(id -> id.getNamespace().equals("arcana"))
                .sorted(java.util.Comparator.comparing(Identifier::toString)).toList();
    }

    private static Block registered(Identifier id) {
        var block = BuiltInRegistries.BLOCK.getOptional(id).orElseThrow(() -> new IllegalStateException("Missing " + id));
        require(id.equals(BuiltInRegistries.BLOCK.getKey(block)), "Wrong native registry identity for " + id);
        return block;
    }

    private static void add(Map<Identifier, Construction> observations, Identifier target, String member,
                            String source, String kind) {
        require(target.getNamespace().equals("arcana"), "Non-Arcana construction target: " + target);
        var row = new Construction(member, source, kind);
        var previous = observations.putIfAbsent(target, row);
        require(previous == null || previous.equals(row), "Duplicate construction owners for " + target);
    }

    private static void requirePackaged(Class<?> type, Path candidate) throws Exception {
        var source = type.getProtectionDomain().getCodeSource();
        require(source != null && source.getLocation().getProtocol().equals("file")
                && Files.isSameFile(Path.of(source.getLocation().toURI()), candidate),
                "Class not loaded from the isolated candidate archive: " + type.getName());
    }

    private static String member(String name) {
        return "arcana/hub-" + name + "-map.json";
    }

    private static void emit(String marker, JsonObject row) {
        System.out.println(PREFIX + marker + " " + row);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
