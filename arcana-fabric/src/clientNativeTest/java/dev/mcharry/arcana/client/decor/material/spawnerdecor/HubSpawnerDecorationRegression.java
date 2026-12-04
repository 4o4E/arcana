package dev.mcharry.arcana.client.decor.material.spawnerdecor;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcharry.arcana.decor.material.spawnerdecor.HubSpawnerPreview;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/** Standalone, read-only proof against the full typed audit; does not start Minecraft or load a world. */
public final class HubSpawnerDecorationRegression {
    public static void main(String[] args) throws Exception {
        Path project = Path.of(args[0]);
        JsonObject root = readJson(Path.of(args[1]));
        int cells = 0;
        var seen = new HashSet<HubSpawnerPreview>();
        for (var row : root.getAsJsonObject("replacement_profiles").entrySet()) {
            var profile = row.getValue().getAsJsonObject();
            cells += profile.get("count").getAsInt();
            var original = profile.getAsJsonObject("typed_block_entity_without_xyz").getAsJsonObject("value");
            for (String key : new String[]{"RequiredPlayerRange", "MaxNearbyEntities", "Delay"}) {
                var disabled = original.getAsJsonObject(key);
                require("Short".equals(disabled.get("type").getAsString()) && disabled.get("value").getAsInt() == 0,
                        "source was not disabled: " + key + " in " + row.getKey());
            }
            var slot = profile.getAsJsonArray("slots").get(0).getAsJsonObject();
            var storage = new CompoundTag();
            storage.putString("item", slot.get("native_item").getAsString());
            storage.putString("model", slot.get("native_item_model").getAsString());
            storage.putInt("damage", slot.get("damage").getAsInt());
            var codecRoundTrip = CompoundTag.CODEC.parse(NbtOps.INSTANCE,
                    CompoundTag.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow()).getOrThrow();
            var preview = HubSpawnerPreview.decode(codecRoundTrip).orElseThrow();
            require(seen.add(preview) && preview.encode().equals(storage), "preview did not round-trip: " + row.getKey());
            var expected = (CompoundTag) tag(original.getAsJsonObject("SpawnData"));
            var potentials = (ListTag) tag(original.getAsJsonObject("SpawnPotentials"));
            require(potentials.size() == 1 && potentials.get(0) instanceof CompoundTag potential
                    && IntTag.valueOf(1).equals(potential.get("weight")) && expected.equals(potential.get("data")),
                    "source has a second pose or item: " + row.getKey());
            require(HubSpawnerDecorationRenderer.armorStandTag(preview).equals(expected.get("entity")),
                    "renderer template differs from the native spawner preview: " + row.getKey());
            var assetProof = profile.getAsJsonObject("next_real_block_profile");
            for (String key : new String[]{"item_definition", "item_geometry"}) {
                var asset = assetProof.getAsJsonObject(key);
                Path file = project.resolve("src/main/resources").resolve(asset.get("source").getAsString());
                String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
                require(digest.equals(asset.get("sha256").getAsString()), "original item asset changed: " + file);
            }
            var bad = storage.copy();
            bad.putShort("damage", (short) preview.damage());
            require(HubSpawnerPreview.decode(bad).isEmpty(), "accepted wrong damage tag type");
            bad = storage.copy();
            bad.put("Passengers", new ListTag());
            require(HubSpawnerPreview.decode(bad).isEmpty(), "accepted injected entity data");
            bad = storage.copy();
            bad.putString("item", "minecraft:command_block");
            require(HubSpawnerPreview.decode(bad).isEmpty(), "accepted non-audited item");
        }
        require(seen.size() == 36 && cells == 501, "did not check every audited profile and cell");
        Path assets = project.resolve("src/main/resources/assets/arcana");
        var variants = readJson(assets.resolve("blockstates/hub_material/spawner_decoration.json")).getAsJsonObject("variants");
        require(variants.size() == 1 && "arcana:hub_material/spawner_decoration".equals(
                variants.getAsJsonObject("").get("model").getAsString()), "wrong cage-free blockstate model");
        var model = readJson(assets.resolve("models/hub_material/spawner_decoration.json"));
        require(!model.has("parent") && model.getAsJsonArray("elements").isEmpty(), "block model adds visible cage geometry");
        System.out.println("ARCANA_HUB_SPAWNER_DECOR_NATIVE_PREVIEW_OK profiles=" + seen.size() + " cells=" + cells);
    }

    private static Tag tag(JsonObject field) {
        var value = field.get("value");
        return switch (field.get("type").getAsString()) {
            case "String" -> StringTag.valueOf(value.getAsString());
            case "Int" -> IntTag.valueOf(value.getAsInt());
            case "Byte" -> ByteTag.valueOf(value.getAsByte());
            case "Float" -> FloatTag.valueOf(Float.intBitsToFloat(Integer.parseUnsignedInt(field.get("hex").getAsString(), 16)));
            case "List" -> {
                var list = new ListTag();
                for (var child : value.getAsJsonArray()) list.add(tag(child.getAsJsonObject()));
                yield list;
            }
            case "Compound" -> {
                var compound = new CompoundTag();
                for (var child : value.getAsJsonObject().entrySet()) compound.put(child.getKey(), tag(child.getValue().getAsJsonObject()));
                yield compound;
            }
            default -> throw new AssertionError("unexpected native NBT: " + field);
        };
    }

    private static JsonObject readJson(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    private static void require(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }
}
