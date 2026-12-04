package dev.mcharry.arcana.decor.material.spawnerdecor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.Identifier;

/** Only the exact audited inert main-hand previews; this is not an entity or an ItemStack codec. */
public record HubSpawnerPreview(Identifier item, Identifier model, int damage) {
    public static final String NBT_KEY = "preview";
    private static final String ITEM_PREFIX = "arcana:decor/";
    private static final String MODEL_PREFIX = "arcana:hub/item/custom/";

    // The source of truth for this deliberately closed format is the 36 distinct native profiles
    // in the hub spawner audit. In particular, rotated models need not use the similarly named item.
    private static final Map<String, Equipment> EQUIPMENT = Map.ofEntries(
            entry("statues/pig_statue0", "statues/pig_statue0", 1552),
            entry("statues/pig_statue90", "statues/pig_statue0", 1551),
            entry("statues/pig_statue180", "statues/pig_statue0", 1550),
            entry("statues/pig_statue270", "statues/pig_statue0", 1549),
            entry("statues/gold_owl", "statues/gold_owl", 1548),
            entry("statues/knight0", "statues/knight0", 1547),
            entry("statues/knight90", "statues/knight180", 1546),
            entry("statues/knight180", "statues/knight180", 1545),
            entry("statues/knight270", "statues/knight180", 1544),
            entry("mannequin/mannequin0", "mannequin/mannequin0", 1534),
            entry("mannequin/mannequin45", "mannequin/mannequin0", 1533),
            entry("mannequin/mannequin90", "mannequin/mannequin0", 1532),
            entry("mannequin/mannequin135", "mannequin/mannequin0", 1531),
            entry("mannequin/mannequin180", "mannequin/mannequin0", 1530),
            entry("mannequin/mannequin225", "mannequin/mannequin0", 1529),
            entry("mannequin/mannequin270", "mannequin/mannequin0", 1528),
            entry("mannequin/mannequin315", "mannequin/mannequin0", 1527),
            entry("mannequin/mannequin_gryffindor0", "mannequin/mannequin_gryffindor0", 1526),
            entry("mannequin/mannequin_gryffindor90", "mannequin/mannequin_gryffindor0", 1525),
            entry("mannequin/mannequin_gryffindor180", "mannequin/mannequin_gryffindor0", 1524),
            entry("mannequin/mannequin_gryffindor270", "mannequin/mannequin_gryffindor0", 1523),
            entry("mannequin/mannequin_hufflepuff0", "mannequin/mannequin_hufflepuff0", 1522),
            entry("mannequin/mannequin_hufflepuff90", "mannequin/mannequin_hufflepuff0", 1521),
            entry("mannequin/mannequin_hufflepuff180", "mannequin/mannequin_hufflepuff0", 1520),
            entry("mannequin/mannequin_hufflepuff270", "mannequin/mannequin_hufflepuff0", 1519),
            entry("mannequin/mannequin_ravenclaw0", "mannequin/mannequin_ravenclaw0", 1518),
            entry("mannequin/mannequin_ravenclaw90", "mannequin/mannequin_ravenclaw0", 1517),
            entry("mannequin/mannequin_ravenclaw180", "mannequin/mannequin_ravenclaw0", 1516),
            entry("mannequin/mannequin_ravenclaw270", "mannequin/mannequin_ravenclaw0", 1515),
            entry("mannequin/mannequin_slytherin0", "mannequin/mannequin_slytherin0", 1514),
            entry("mannequin/mannequin_slytherin90", "mannequin/mannequin_slytherin0", 1513),
            entry("mannequin/mannequin_slytherin180", "mannequin/mannequin_slytherin0", 1512),
            entry("mannequin/mannequin_slytherin270", "mannequin/mannequin_slytherin0", 1511),
            entry("dumbledore/dumbledoredesk", "dumbledore/dumbledoredesk", 1487),
            entry("dumbledore/dumbledorechair", "dumbledore/dumbledorechair", 1486),
            entry("dumbledore/dumbledorechair_90", "dumbledore/dumbledorechair", 1269));

    public static Optional<HubSpawnerPreview> decode(CompoundTag tag) {
        if (tag.size() != 3 || !(tag.get("item") instanceof StringTag item)
                || !(tag.get("model") instanceof StringTag model) || !(tag.get("damage") instanceof IntTag damage)) {
            return Optional.empty();
        }
        Equipment expected = EQUIPMENT.get(model.value());
        if (expected == null || !expected.item().equals(item.value()) || expected.damage() != damage.value()) {
            return Optional.empty();
        }
        return Optional.of(new HubSpawnerPreview(Identifier.parse(item.value()), Identifier.parse(model.value()), damage.value()));
    }

    static List<HubSpawnerPreview> auditedProfiles() {
        return EQUIPMENT.entrySet().stream().map(entry -> new HubSpawnerPreview(
                Identifier.parse(entry.getValue().item()), Identifier.parse(entry.getKey()), entry.getValue().damage())).toList();
    }

    public CompoundTag encode() {
        CompoundTag result = new CompoundTag();
        result.putString("item", item.toString());
        result.putString("model", model.toString());
        result.putInt("damage", damage);
        return result;
    }

    private static Map.Entry<String, Equipment> entry(String model, String item, int damage) {
        return Map.entry(MODEL_PREFIX + model, new Equipment(ITEM_PREFIX + item, damage));
    }

    private record Equipment(String item, int damage) {}
}
