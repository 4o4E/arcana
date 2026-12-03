package dev.mcharry.arcana.book;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

public final class BookRegression {
    public static void main(String[] args) {
        migrationAndSave();
        accessAndValidation();
        wire();
        rateLimit();
        System.out.println("Spellbook regression passed");
    }

    private static void migrationAndSave() {
        var spellIds = IntStream.range(0, 10).mapToObj(i -> "spell_" + i).toList();
        var changes = new AtomicInteger();
        var book = BookProfile.legacy();
        book.onChange(changes::incrementAndGet);
        book.migrate(spellIds);
        check(book.visibleSlots(1, spellIds).equals(spellIds.subList(0, 8)), "Legacy seed must stop at eight learned spells");
        check(book.equip(0, 0, "", 1, spellIds), "Clearing a slot must work");
        var restored = roundTrip(book);
        restored.migrate(spellIds);
        check(restored.visibleSlots(1, spellIds).getFirst().isEmpty(), "Reload must not re-seed a cleared slot");
        check(changes.get() == 2, "Seed and clear must each mark the owner dirty");

        var emptyLegacy = BookProfile.CODEC.parse(JsonOps.INSTANCE, new JsonObject()).getOrThrow();
        emptyLegacy.migrate(List.of());
        var emptyReloaded = roundTrip(emptyLegacy);
        emptyReloaded.migrate(spellIds);
        check(emptyReloaded.visibleSlots(1, spellIds).stream().allMatch(String::isEmpty), "An empty legacy book migrates only once");
        var fresh = BookProfile.fresh();
        fresh.migrate(spellIds);
        check(fresh.visibleSlots(1, spellIds).stream().allMatch(String::isEmpty), "Fresh profiles are not legacy seeded");
    }

    private static void accessAndValidation() {
        var known = List.of("lumos", "leviosa");
        var book = BookProfile.fresh();
        check(BookProfile.resolvePages(book.fallbackPages(), n -> false) == 1, "Default is one page");
        check(BookProfile.resolvePages(2, n -> n == 3 || n == 5) == 5, "Highest exact grant wins");
        check(BookProfile.resolvePages(8, n -> n == 3) == 8, "An explicit local grant survives a lower permission");
        check(BookProfile.resolvePages(8, n -> n > BookProfile.MAX_PAGES) == 8, "Out-of-range permissions are not read");
        var changes = new AtomicInteger();
        book.onChange(changes::incrementAndGet);
        book.setFallbackPages(5);
        book.setFallbackPages(0);
        check(book.fallbackPages() == 5, "Invalid fallback cannot overwrite a valid count");
        check(book.equip(4, 7, "lumos", 5, known) && book.select(4, 5), "Last reachable slot and page must work");
        check(!book.equip(4, 7, "", 4, known), "Locked pages cannot be modified");
        check(!book.equip(0, 8, "lumos", 5, known) && !book.equip(-1, 0, "lumos", 5, known), "Out-of-range slots rejected");
        check(!book.equip(0, 1, "forged", 5, known), "Unlearned spell rejected");
        check(!book.select(4, 4) && !book.select(-2, 5) && !book.select(-1, 1), "Locked and invalid page inputs rejected");
        check(changes.get() == 3, "Only accepted changes update SavedData");

        var restored = roundTrip(book);
        check(restored.fallbackPages() == 5 && restored.activePage(1) == 0 && restored.activePage(5) == 4,
                "Fallback and selected page persist; locked view uses page zero");
        check(restored.visibleSlots(1, known).size() == 8 && restored.visibleSlots(5, known).getLast().equals("lumos"),
                "Locked slots stay hidden but preserved across save");
        check(restored.visibleSlots(5, List.of()).getLast().isEmpty(), "Stale unlearned spells do not go to clients");
        check(restored.select(-1, 5) && restored.activePage(5) == 0, "Next page wraps to zero");
    }

    private static void wire() {
        var known = new ArrayList<>(List.of("lumos"));
        var slots = new ArrayList<>(Collections.nCopies(16, ""));
        slots.set(15, "lumos");
        var snapshot = new BookNet.Snapshot(known, 1, 2, slots, true);
        known.clear();
        slots.clear();
        check(snapshot.known().size() == 1 && snapshot.slots().size() == 16, "Snapshot lists are defensive copies");
        roundTrip(BookNet.Snapshot.CODEC, snapshot);
        roundTrip(BookNet.Equip.CODEC, new BookNet.Equip(1, 7, ""));
        roundTrip(BookNet.Page.CODEC, new BookNet.Page(-1));
        roundTrip(BookNet.Request.CODEC, new BookNet.Request());
        expectInvalidSnapshot(129, 0, 1);
        expectInvalidSnapshot(0, 0, BookProfile.MAX_PAGES + 1);
        expectInvalidSnapshot(0, 1, 1);
    }

    private static void rateLimit() {
        var budget = new BookNet.Budget(100);
        for (int i = 0; i < 8; i++) check(budget.take(100), "Valid rapid edits may burst");
        check(!budget.take(100) && !budget.take(102), "Repeated requests cannot bypass rate limit");
        check(budget.take(103) && !budget.take(103), "Budget refills gradually");
        var wrappingBudget = new BookNet.Budget(Integer.MAX_VALUE - 1);
        for (int i = 0; i < 8; i++) check(wrappingBudget.take(Integer.MAX_VALUE - 1), "Wrap test setup");
        check(wrappingBudget.take(Integer.MIN_VALUE + 1), "Budget refills across tick-counter wrap");
    }

    private static BookProfile roundTrip(BookProfile book) {
        return BookProfile.CODEC.parse(JsonOps.INSTANCE, BookProfile.CODEC.encodeStart(JsonOps.INSTANCE, book).getOrThrow())
                .getOrThrow();
    }

    private static <T> void roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T value) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buffer, value);
            check(value.equals(codec.decode(buffer)) && !buffer.isReadable(), "Payload must round-trip cleanly: " + value);
        } finally {
            buffer.release();
        }
    }

    private static void expectInvalidSnapshot(int known, int active, int pages) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeVarInt(known).writeVarInt(active).writeVarInt(pages);
            try {
                BookNet.Snapshot.CODEC.decode(buffer);
                throw new AssertionError("Malformed snapshot accepted");
            } catch (IllegalArgumentException expected) {
                // It must be rejected from the header before allocating or reading slots.
            }
        } finally {
            buffer.release();
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
