package dev.mcharry.arcana.book;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;

/** Saved independently of page access: permission changes never rewrite or resize these slots. */
public final class BookProfile {
    public static final int SLOTS_PER_PAGE = 8;
    public static final int MAX_PAGES = 16;
    static final int MAX_SLOTS = MAX_PAGES * SLOTS_PER_PAGE;
    static final int MAX_ID_LENGTH = 64;

    private static final Codec<List<String>> SLOT_CODEC = Codec.STRING.listOf().validate(slots ->
            slots.size() <= MAX_SLOTS && slots.stream().allMatch(id -> id.length() <= MAX_ID_LENGTH)
                    ? DataResult.success(slots) : DataResult.error(() -> "Invalid spellbook slots"));
    public static final Codec<BookProfile> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.BOOL.optionalFieldOf("initialized", false).forGetter(p -> p.initialized),
            Codec.intRange(0, MAX_PAGES - 1).optionalFieldOf("active_page", 0).forGetter(p -> p.activePage),
            Codec.intRange(1, MAX_PAGES).optionalFieldOf("fallback_pages", 1).forGetter(p -> p.fallbackPages),
            SLOT_CODEC.optionalFieldOf("slots", List.of()).forGetter(BookProfile::storedSlots)
    ).apply(instance, BookProfile::new));

    private final String[] slots = new String[MAX_SLOTS];
    private boolean initialized;
    private int activePage;
    private int fallbackPages;
    private Runnable onChange = () -> {};

    private BookProfile(boolean initialized, int activePage, int fallbackPages, List<String> stored) {
        this.initialized = initialized;
        this.activePage = activePage;
        this.fallbackPages = fallbackPages;
        Arrays.fill(slots, "");
        for (int i = 0; i < stored.size(); i++) slots[i] = stored.get(i);
    }

    public static BookProfile legacy() { return new BookProfile(false, 0, 1, List.of()); }
    public static BookProfile fresh() { return new BookProfile(true, 0, 1, List.of()); }

    /** Bound by the owner when this profile joins its server's SavedData. */
    public void onChange(Runnable onChange) { this.onChange = onChange; }

    void migrate(List<String> known) {
        if (initialized) return;
        int slot = 0;
        for (String spell : known) {
            if (spell.isEmpty() || spell.length() > MAX_ID_LENGTH) continue;
            slots[slot++] = spell;
            if (slot == SLOTS_PER_PAGE) break;
        }
        initialized = true;
        onChange.run();
    }

    int fallbackPages() { return fallbackPages; }

    void setFallbackPages(int count) {
        if (!validPageCount(count) || count == fallbackPages) return;
        fallbackPages = count;
        onChange.run();
    }

    int activePage(int pageCount) { return activePage < pageCount ? activePage : 0; }

    boolean select(int requested, int pageCount) {
        if (!validPageCount(pageCount)) return false;
        if (requested == -1) {
            if (pageCount == 1) return false;
            requested = (activePage(pageCount) + 1) % pageCount;
        }
        if (requested < 0 || requested >= pageCount || requested == activePage) return false;
        activePage = requested;
        onChange.run();
        return true;
    }

    boolean equip(int page, int slot, String spell, int pageCount, List<String> known) {
        if (!validPageCount(pageCount) || page < 0 || page >= pageCount || slot < 0 || slot >= SLOTS_PER_PAGE
                || spell.length() > MAX_ID_LENGTH || !spell.isEmpty() && !known.contains(spell)) return false;
        int index = page * SLOTS_PER_PAGE + slot;
        if (spell.equals(slots[index])) return false;
        slots[index] = spell;
        onChange.run();
        return true;
    }

    List<String> visibleSlots(int pageCount, List<String> known) {
        Set<String> learned = Set.copyOf(known);
        int length = pageCount * SLOTS_PER_PAGE;
        List<String> visible = new ArrayList<>(length);
        for (int i = 0; i < length; i++) visible.add(learned.contains(slots[i]) ? slots[i] : "");
        return List.copyOf(visible);
    }

    private List<String> storedSlots() {
        int length = slots.length;
        while (length > 0 && slots[length - 1].isEmpty()) length--;
        return Arrays.asList(slots).subList(0, length);
    }

    static int resolvePages(int fallback, IntPredicate granted) {
        int localPages = Math.clamp(fallback, 1, MAX_PAGES);
        for (int count = MAX_PAGES; count > localPages; count--) {
            if (granted.test(count)) return count;
        }
        return localPages;
    }

    static boolean validPageCount(int count) { return count >= 1 && count <= MAX_PAGES; }
}
