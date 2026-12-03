package dev.mcharry.arcana;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Catalog {
    private static JsonObject load(String file) {
        try (var stream = Objects.requireNonNull(Catalog.class.getResourceAsStream("/arcana/" + file + ".json"), file);
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
    }
    static final JsonObject rules = load("rules"), wands = load("wands");
    static double number(String group, String key) { return rules.getAsJsonObject(group).get(key).getAsDouble(); }
    enum Delivery { BOLT, AIM, SELF }
    record Spell(String id, String name, String description, Delivery delivery, double mana, int cooldown, double damage, int duration, int color, double speed, double range) {
        Spell(String id, JsonObject o) { this(id, o.get("name").getAsString(), o.get("description").getAsString(), Delivery.valueOf(o.get("delivery").getAsString()), o.get("mana").getAsDouble(), o.get("cooldown").getAsInt(), o.get("damage").getAsDouble(), o.get("duration").getAsInt(), Integer.parseInt(o.get("color").getAsString().substring(1),16), o.get("speed").getAsDouble(), o.get("range").getAsDouble()); }
        double damage(int level) { return damage * (1 + Math.min(2, (level-1) * number("progression","damage-per-level"))); }
        int duration(int level) { return (int)Math.round(duration * (1 + Math.min(2, (level-1) * number("progression","duration-per-level")))); }
        int cooldown(int level) { return Math.max(1,(int)Math.ceil(cooldown * (1 - Math.min(.5,(level-1) * number("progression","cooldown-reduction-per-level"))) - 1e-8)); }
    }
    static final Map<String,Spell> spells;
    static {
        var map = new LinkedHashMap<String,Spell>();
        load("catalog").entrySet().forEach(e -> map.put(e.getKey(),new Spell(e.getKey(), e.getValue().getAsJsonObject())));
        spells = Collections.unmodifiableMap(map);
    }
}
