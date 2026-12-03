package dev.mcharry.arcana.client.book;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcharry.arcana.client.SpellMotionCatalog;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Instance-local spell shortcuts, deliberately independent of the game's KeyMapping registry. */
public final class SpellKeyBindings {
    private static final Logger LOGGER = LoggerFactory.getLogger(SpellKeyBindings.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;
    private final Map<String, InputConstants.Key> bindings = new LinkedHashMap<>();

    public SpellKeyBindings(Path configDirectory, Path options) {
        file = configDirectory.resolve("arcana-spell-keys.json");
        if (Files.exists(file)) {
            try (var reader = Files.newBufferedReader(file)) {
                var json = JsonParser.parseReader(reader).getAsJsonObject();
                for (var spell : SpellMotionCatalog.SPELLS.values()) {
                    var entry = json.get(spell.id());
                    if (entry != null && entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString()) {
                        addLoaded(spell.id(), entry.getAsString());
                    }
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Could not read Arcana spell shortcuts from {}", file, e);
            }
            return;
        }
        try {
            if (Files.exists(options)) {
                var legacy = new HashMap<String, String>();
                try (var reader = Files.newBufferedReader(options)) {
                    for (String line; (line = reader.readLine()) != null;) {
                        if (!line.startsWith("key_key.arcana_client.spell.")) continue;
                        int split = line.indexOf(':');
                        if (split > 0) legacy.put(line.substring(0, split), line.substring(split + 1).strip());
                    }
                }
                for (var spell : SpellMotionCatalog.SPELLS.values()) {
                    addLoaded(spell.id(), legacy.get("key_" + spell.translationKey()));
                }
            }
            // Even an empty file records migration, so clearing the last shortcut does not restore it later.
            save(bindings);
        } catch (IOException e) {
            LOGGER.warn("Could not migrate Arcana spell shortcuts from {}", options, e);
        }
    }

    public InputConstants.Key key(String spell) {
        return bindings.get(spell);
    }

    public String spell(InputConstants.Key key) {
        for (var entry : bindings.entrySet()) {
            if (entry.getValue().equals(key)) return entry.getKey();
        }
        return null;
    }

    /** Leave both the running shortcuts and the previous file intact if a write fails. */
    public boolean set(String spell, InputConstants.Key key) {
        if (!SpellMotionCatalog.SPELLS.containsKey(spell)) return false;
        if (key != null && (key.equals(InputConstants.UNKNOWN) || (spell(key) != null && !spell.equals(spell(key))))) {
            return false;
        }
        var next = new LinkedHashMap<>(bindings);
        if (key == null) next.remove(spell);
        else next.put(spell, key);
        try {
            save(next);
            bindings.clear();
            bindings.putAll(next);
            return true;
        } catch (IOException e) {
            LOGGER.warn("Could not save Arcana spell shortcuts to {}", file, e);
            return false;
        }
    }

    private void addLoaded(String spell, String name) {
        if (name == null) return;
        try {
            InputConstants.Key key = InputConstants.getKey(name);
            if (!key.equals(InputConstants.UNKNOWN) && spell(key) == null) bindings.put(spell, key);
        } catch (IllegalArgumentException ignored) {
            // An old/unknown key does not invalidate the other shortcuts.
        }
    }

    private void save(Map<String, InputConstants.Key> values) throws IOException {
        var json = new JsonObject();
        values.forEach((spell, key) -> json.addProperty(spell, key.getName()));
        Path parent = file.getParent();
        Files.createDirectories(parent);
        Path pending = Files.createTempFile(parent, "arcana-spell-keys-", ".tmp");
        try {
            Files.writeString(pending, GSON.toJson(json) + "\n");
            try {
                Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(pending);
        }
    }
}
