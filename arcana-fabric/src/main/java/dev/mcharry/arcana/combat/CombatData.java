package dev.mcharry.arcana.combat;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.mcharry.arcana.book.BookProfile;
import dev.mcharry.arcana.entity.PatronusForm;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** World-local native persistence. Cooldown deadlines are on the saved overworld clock. */
final class CombatData extends SavedData {
    static final double MAX_MANA = 100;
    static final long REGEN_DELAY = 60;
    static final double REGEN_AMOUNT = 5;

    private static final Codec<CombatData> CODEC = Codec.unboundedMap(UUIDUtil.STRING_CODEC, Profile.CODEC)
            .fieldOf("players").codec().xmap(CombatData::new, data -> data.players);
    // MC 26.3 requires a fixer for native SavedData; command storage allows arbitrary mod-owned NBT.
    static final SavedDataType<CombatData> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath("arcana", "combat"), CombatData::new, CODEC, DataFixTypes.SAVED_DATA_COMMAND_STORAGE);

    private final Map<UUID, Profile> players;

    private CombatData() { this(Map.of()); }
    private CombatData(Map<UUID, Profile> players) {
        this.players = new HashMap<>(players);
        this.players.values().forEach(this::bindBook);
    }
    static CombatData get(MinecraftServer server) { return server.overworld().getDataStorage().computeIfAbsent(TYPE); }
    Profile profile(UUID id) { return players.computeIfAbsent(id, ignored -> bindBook(new Profile())); }

    private Profile bindBook(Profile profile) {
        profile.spellBook.onChange(this::setDirty);
        return profile;
    }

    static final class Profile {
        private static final Codec<Profile> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.DOUBLE.optionalFieldOf("mana", MAX_MANA).forGetter(p -> p.mana),
                Codec.LONG.optionalFieldOf("last_spend", -REGEN_DELAY).forGetter(p -> p.lastSpend),
                Codec.unboundedMap(Codec.STRING, Codec.intRange(1, SpellCatalog.MAX_RANK))
                        .optionalFieldOf("ranks", Map.of()).forGetter(p -> p.ranks),
                Codec.unboundedMap(Codec.STRING, Codec.LONG).optionalFieldOf("cooldowns", Map.of()).forGetter(p -> p.cooldowns),
                BookProfile.CODEC.optionalFieldOf("spell_book").forGetter(p -> Optional.of(p.spellBook)),
                Codec.STRING.optionalFieldOf("patronus").forGetter(p -> Optional.ofNullable(p.patronus).map(PatronusForm::id))
        ).apply(instance, Profile::new));

        double mana;
        long lastSpend;
        final Map<String, Integer> ranks;
        final Map<String, Long> cooldowns;
        final BookProfile spellBook;
        PatronusForm patronus;

        private Profile() { this(MAX_MANA, -REGEN_DELAY, Map.of(), Map.of(), Optional.of(BookProfile.fresh()), Optional.empty()); }

        private Profile(double mana, long lastSpend, Map<String, Integer> ranks, Map<String, Long> cooldowns,
                        Optional<BookProfile> spellBook, Optional<String> patronus) {
            this.mana = Double.isFinite(mana) ? Math.clamp(mana, 0, MAX_MANA) : MAX_MANA;
            this.lastSpend = lastSpend;
            this.ranks = new LinkedHashMap<>(ranks);
            this.cooldowns = new HashMap<>(cooldowns);
            this.spellBook = spellBook.orElseGet(BookProfile::legacy);
            this.patronus = patronus.map(PatronusForm::byId).orElse(null);
        }
    }
}
