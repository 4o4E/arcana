package dev.mcharry.arcana.entity;

import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import net.minecraft.network.chat.Component;

public enum PatronusForm {
    CAT(Shape.CAT, .59f, Gift.AGILITY), DOG(Shape.HOUND, .72f, Gift.GUARD), RABBIT(Shape.HARE, .59f, Gift.AGILITY),
    FOX(Shape.FOX, .69f, Gift.CONFUSE), HORSE(Shape.HORSE, 1.05f, Gift.SPEED),
    STAG(Shape.STAG, 1.12f, Gift.CHARGE), DOE(Shape.DEER, .97f, Gift.MEND), SHEEP(Shape.SHEEP, .8f, Gift.GUARD),
    GOAT(Shape.GOAT, .79f, Gift.CHARGE), SQUIRREL(Shape.SQUIRREL, .45f, Gift.AGILITY), RAT(Shape.RAT, .42f, Gift.SCOUT),
    BOAR(Shape.BOAR, .79f, Gift.CHARGE), HEDGEHOG(Shape.HEDGEHOG, .49f, Gift.GUARD),
    WEASEL(Shape.MUSTELID, .46f, Gift.SPEED), OTTER(Shape.MUSTELID, .66f, Gift.WATER),
    WOLF(Shape.HOUND, .91f, Gift.HUNT), LYNX(Shape.LYNX, .76f, Gift.SCOUT), SWAN(Shape.SWAN, .78f, Gift.CLEANSE),
    OWL(Shape.OWL, .71f, Gift.SCOUT), EAGLE(Shape.RAPTOR, .91f, Gift.SCOUT), RAVEN(Shape.RAVEN, .66f, Gift.CONFUSE),
    MAGPIE(Shape.RAVEN, .52f, Gift.SCOUT), CHEETAH(Shape.CAT, .96f, Gift.SPEED),
    PANTHER(Shape.CAT, 1.04f, Gift.HUNT), SNOW_LEOPARD(Shape.LYNX, .98f, Gift.SLOW),
    LION(Shape.LION, 1.18f, Gift.CHARGE), TIGER(Shape.CAT, 1.2f, Gift.HUNT), BROWN_BEAR(Shape.BEAR, 1.2f, Gift.GUARD),
    POLAR_BEAR(Shape.BEAR, 1.28f, Gift.SLOW), RHINO(Shape.RHINO, 1.11f, Gift.CHARGE), ELEPHANT(Shape.ELEPHANT, 1.25f, Gift.GUARD),
    UNICORN(Shape.UNICORN, 1.13f, Gift.CLEANSE), THESTRAL(Shape.THESTRAL, 1.09f, Gift.SCOUT),
    HIPPOGRIFF(Shape.HIPPOGRIFF, 1.05f, Gift.HUNT), THUNDERBIRD(Shape.RAPTOR, 1.23f, Gift.LIGHT),
    SALAMANDER(Shape.LIZARD, .7f, Gift.LIGHT), MAMMOTH(Shape.MAMMOTH, 1.36f, Gift.CHARGE),
    PHOENIX(Shape.PHOENIX, 1.08f, Gift.REBIRTH), DRAGON(Shape.DRAGON, 1.21f, Gift.LIGHT),
    CERBERUS(Shape.CERBERUS, 1.15f, Gift.HUNT);

    public enum Shape {
        CAT, HOUND, HARE, FOX, HORSE, STAG, DEER, SHEEP, GOAT, SQUIRREL, RAT, BOAR, HEDGEHOG, MUSTELID,
        LYNX, SWAN, OWL, RAPTOR, RAVEN, LION, BEAR, RHINO, ELEPHANT, UNICORN, THESTRAL, HIPPOGRIFF,
        LIZARD, MAMMOTH, PHOENIX, DRAGON, CERBERUS
    }

    public enum Gift { AGILITY, GUARD, CONFUSE, SPEED, CHARGE, MEND, SCOUT, WATER, HUNT, CLEANSE, SLOW, LIGHT, REBIRTH }

    private static final PatronusForm[] FORMS = values();
    private static final List<Pool> POOLS = List.of(
            new Pool(500, CAT, WOLF), new Pool(800, WOLF, LION), new Pool(950, LION, UNICORN),
            new Pool(995, UNICORN, PHOENIX), new Pool(1000, PHOENIX, null));
    private final Shape shape;
    private final float scale;
    private final Gift gift;
    private final String id;

    PatronusForm(Shape shape, float scale, Gift gift) {
        this.shape = shape;
        this.scale = scale;
        this.gift = gift;
        id = name().toLowerCase(Locale.ROOT);
    }

    public Shape shape() { return shape; }
    public float scale() { return scale; }
    public Gift gift() { return gift; }
    public String id() { return id; }
    public Component title() { return Component.translatable("arcana.patronus.form." + id); }

    public static PatronusForm byId(String id) {
        for (PatronusForm form : FORMS) if (form.id.equals(id)) return form;
        return null;
    }

    public static PatronusForm byNetworkId(int index) { return FORMS[Math.clamp(index, 0, FORMS.length - 1)]; }

    public static PatronusForm initial(UUID player) {
        var random = new Random(player.getMostSignificantBits() ^ Long.rotateLeft(player.getLeastSignificantBits(), 17));
        int roll = random.nextInt(1000);
        for (Pool pool : POOLS) {
            if (roll < pool.limit) {
                int start = pool.start.ordinal();
                int end = pool.end == null ? FORMS.length : pool.end.ordinal();
                return FORMS[start + random.nextInt(end - start)];
            }
        }
        throw new IllegalStateException("Incomplete Patronus rarity table");
    }

    private record Pool(int limit, PatronusForm start, PatronusForm end) {}
}
