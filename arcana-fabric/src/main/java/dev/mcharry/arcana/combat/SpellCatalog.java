package dev.mcharry.arcana.combat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Built-in spell balance shared by the server, effects, and client presentation. */
public final class SpellCatalog {
    public static final int MAX_RANK = 20;
    private static final String RESOURCE = "/arcana/spells.json";
    private static final Map<String, Spell> SPELLS;
    private static final Spell BASIC;

    static {
        try (var input = SpellCatalog.class.getResourceAsStream(RESOURCE)) {
            if (input == null) throw new IllegalStateException("Missing " + RESOURCE);
            var root = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
            var spells = new LinkedHashMap<String, Spell>();
            for (var entry : root.getAsJsonObject("spells").entrySet()) {
                String id = entry.getKey();
                if (!id.matches("[a-z][a-z_]*") || id.equals("basic")) throw new IllegalArgumentException("Invalid spell ID " + id);
                spells.put(id, read(id, entry.getValue().getAsJsonObject()));
            }
            if (spells.isEmpty()) throw new IllegalStateException("Empty spell catalog");
            SPELLS = Collections.unmodifiableMap(spells);
            BASIC = read("basic", root.getAsJsonObject("basic"));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + RESOURCE, e);
        }
    }

    private SpellCatalog() {}

    /** The public learnable catalog, in the original order. Basic is separate. */
    public static Collection<Spell> all() { return SPELLS.values(); }

    public static Spell get(String id) { return "basic".equals(id) ? BASIC : SPELLS.get(id); }

    public static Spell basic() { return BASIC; }

    private static Spell read(String id, JsonObject json) {
        String color = json.get("color").getAsString();
        if (!color.matches("#[0-9A-Fa-f]{6}")) throw new IllegalArgumentException("Invalid color for " + id);
        return new Spell(id, json.get("name").getAsString(), json.get("description").getAsString(),
                Delivery.valueOf(json.get("delivery").getAsString()), json.get("mana").getAsDouble(),
                json.get("cooldown").getAsInt(), json.get("damage").getAsDouble(), json.get("duration").getAsInt(),
                Integer.parseInt(color.substring(1), 16), json.get("speed").getAsDouble(), json.get("range").getAsDouble());
    }

    public enum Delivery { BOLT, AIM, SELF }

    public record Spell(String id, String name, String description, Delivery delivery, double mana, int cooldown,
                        double damage, int duration, int color, double speed, double range) {
        public Spell {
            if (!Double.isFinite(mana) || mana < 0 || !Double.isFinite(damage) || damage < 0 || cooldown < 0
                    || duration < 0 || !Double.isFinite(speed) || speed <= 0 || !Double.isFinite(range) || range <= 0) {
                throw new IllegalArgumentException("Invalid balance for " + id);
            }
        }

        public double damage(int rank) { return damage * (1 + Math.min(2, extra(rank) * .06)); }
        public int duration(int rank) { return (int) Math.round(duration * (1 + Math.min(2, extra(rank) * .055))); }
        public int cooldown(int rank) { return Math.max(1, (int) Math.round(cooldown * (1 - Math.min(.5, extra(rank) * .027)))); }
        private static int extra(int rank) { return Math.clamp(rank, 1, MAX_RANK) - 1; }
    }
}
