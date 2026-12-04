package dev.mcharry.arcana.combat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.Random;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.storage.SavedDataStorage;
import net.minecraft.world.phys.Vec3;

/** Standalone headless verification, no external test framework required. */
public final class CombatRegression {
    public static void main(String[] args) throws IOException {
        try {
            catalog();
            persistence();
            combo();
            finisher();
            geometry();
            qte();
            System.out.println("Arcana combat regressions passed");
        } finally {
            Util.shutdownExecutors(); // SavedDataStorage starts a non-daemon Minecraft IO worker.
        }
    }

    private static void catalog() {
        check(SpellCatalog.all().size() == 44, "exactly 44 learnable spells");
        check(SpellCatalog.all().stream().noneMatch(spell -> spell.id().equals("basic")), "basic excluded from learned catalog");
        check(SpellCatalog.get("basic") == SpellCatalog.basic() && SpellCatalog.basic().damage() == 3, "separate basic attack");
        var avada = SpellCatalog.get("avada_kedavra");
        check(avada.cooldown() == 380 && avada.mana() == 80 && avada.color() == 0x44FF59, "Avada source balance");
        check(avada.cooldown(20) == 190 && avada.damage(20) > avada.damage(1), "rank scaling");
        check(SpellCatalog.get("accio_broom").range() == 48, "extended Broom range");
    }

    private static void persistence() throws IOException {
        SharedConstants.tryDetectVersion();
        var first = UUID.fromString("00000000-0000-0000-0000-000000000001");
        var second = UUID.fromString("00000000-0000-0000-0000-000000000002");
        var dir = Files.createTempDirectory("arcana-combat-saved-data-");
        var fixer = DataFixers.getDataFixer();
        try {
            try (var storage = new SavedDataStorage(dir, fixer, RegistryAccess.EMPTY)) {
                var initial = storage.computeIfAbsent(CombatData.TYPE);
                var profile = initial.profile(first);
                check(profile.mana == 100 && profile.ranks.isEmpty(), "new profile defaults");
                profile.mana = 21.5;
                profile.lastSpend = 2025;
                profile.ranks.put("crucio", 7);
                profile.cooldowns.put("crucio", 2100L);
                profile.cooldowns.put("basic", 2050L);
                initial.setDirty();
            }
            check(Files.isRegularFile(dir.resolve("arcana").resolve("combat.dat")), "native Arcana world data created");
            try (var storage = new SavedDataStorage(dir, fixer, RegistryAccess.EMPTY)) {
                var loaded = storage.get(CombatData.TYPE);
                check(loaded != null, "restore from a fresh vanilla data storage instance");
                var restored = loaded.profile(first);
                check(restored.mana == 21.5 && restored.lastSpend == 2025, "mana and regen deadline round-trip");
                check(restored.ranks.get("crucio") == 7, "learned rank round-trip");
                check(restored.cooldowns.get("crucio") == 2100L && restored.cooldowns.get("basic") == 2050L, "world-clock cooldowns round-trip");
                check(loaded.profile(second).mana == 100 && loaded.profile(second).ranks.isEmpty(), "profiles isolated by UUID");
            }
        } finally {
            try (var files = Files.walk(dir)) {
                var paths = files.sorted(Comparator.reverseOrder()).toList();
                for (var path : paths) Files.delete(path);
            }
        }
    }

    private static void combo() {
        CombatMath.Combo combo = CombatMath.Combo.INITIAL;
        for (int i = 0; i < 9; i++) {
            long tick = i * 8L;
            check(combo.index(tick) == i % 4, "basic attack advances through all four phases");
            combo = combo.advance(tick);
        }
        check(combo.index(94) == 0, "expired combo restarts at phase zero");
    }

    private static void finisher() {
        var timing = new Combat.FinisherTiming(100);
        check(Combat.FinisherTiming.DURATION == 8, "eight tick finishers");
        for (long tick = 100; tick < 106; tick++) {
            check(timing.step(tick, true) == Combat.FinisherTiming.Step.WAIT && timing.pending(),
                    "windup keeps its reserved projectile and does not launch");
        }
        check(timing.step(106, true) == Combat.FinisherTiming.Step.LAUNCH && !timing.pending(), "one real launch at t+6");
        check(timing.step(106, true) == Combat.FinisherTiming.Step.WAIT, "rechecking the release tick does not launch twice");
        check(timing.step(107, true) == Combat.FinisherTiming.Step.WAIT, "recovery continues after launch");
        check(timing.step(108, true) == Combat.FinisherTiming.Step.FINISH, "recovery ends at t+8");
        for (int age = 0; age <= 6; age++) {
            var canceled = new Combat.FinisherTiming(100);
            check(canceled.step(100 + age, false) == Combat.FinisherTiming.Step.CANCEL && !canceled.pending(),
                    "an invalid caster drops its reserved shot, including at the release tick");
            check(canceled.step(106, true) == Combat.FinisherTiming.Step.CANCEL, "restoring the caster cannot resurrect the shot");
        }
    }

    private static void geometry() {
        Vec3 east = new Vec3(1, 0, 0);
        Vec3 west = east.scale(-1);
        Vec3 a = Vec3.ZERO;
        Vec3 b = new Vec3(2, 0, 0);
        check(CombatMath.headOn(a, east, b, west), "incoming opposed trajectories qualify");
        check(!CombatMath.headOn(a, west, b, east), "opposed but separating trajectories rejected");
        check(!CombatMath.headOn(a, east, b, east), "same-direction trajectories rejected");
        check(!CombatMath.headOn(a, east, b, new Vec3(0, 0, -1)), "crossing non-opposed trajectories rejected");
        Vec3 motion = east.scale(4);
        check(close(CombatMath.contactTime(a.subtract(b), motion, .48, 1), .38), "detect crossing between samples");
        check(Double.isNaN(CombatMath.contactTime(a.subtract(b), motion, .48, .30)), "nearer wall/entity prevents later contact");
        check(Double.isNaN(CombatMath.contactTime(new Vec3(-2, .5, 0), motion, .48, 1)), "lateral near miss stays a miss");
        check(close(CombatMath.interceptTime(b, west.scale(.95), .95), 2 / 1.9), "priority intercept accounts for opposing motion");
        check(Double.isNaN(CombatMath.interceptTime(b, east.scale(.95), .95)), "equal-speed escaping shot cannot be intercepted");
        check(CombatMath.assistDirection(east, new Vec3(11, 0, .8)) != null, "bounded correction within cone");
        check(CombatMath.assistDirection(east, new Vec3(11, 0, 1.4)) == null, "outside assist cone stays unaided");
        check(CombatMath.assistDirection(east, new Vec3(12.01, 0, 0)) == null, "no correction outside assist range");
        check(CombatMath.assistDirection(east, west) == null, "no correction behind the caster");
    }

    private static void qte() {
        check(ClashRounds.WINDOW_NANOS == 3_000_000_000L, "each window lasts three monotonic seconds");
        qteEdges();
        qteRounds();
        qteDummy();
    }

    private static void qteEdges() {
        var rounds = new ClashRounds(new Random(602));
        long start = Long.MAX_VALUE - 1_000_000_000L; // Cross signed nanoTime wrap during the round.
        long deadline = start + ClashRounds.WINDOW_NANOS;
        long pace = ClashRounds.MIN_PRESS_INTERVAL_NANOS;
        check(!rounds.submit(0, 0, 0, 1, true, start - 1), "reject input before the first round");
        check(rounds.remainingNanos(start) == 0, "no countdown before the first window");
        check(rounds.advance(start), "open the first window");
        check(rounds.remainingNanos(start) == ClashRounds.WINDOW_NANOS, "snapshot starts at the shared opening");
        check(rounds.remainingNanos(start + 1_500_000_000L) == 1_500_000_000L, "snapshot follows monotonic time across wrap");
        check(rounds.remainingNanos(deadline - 1) == 1 && rounds.remainingNanos(deadline) == 0
                && rounds.remainingNanos(deadline + 10) == 0, "snapshot reaches zero at the same exclusive deadline, even if a tick is delayed");
        int key = rounds.key();
        check(!rounds.submit(0, 0, key, 500, true, start - 1), "reject input before opening");
        check(!rounds.submit(0, 1, key, 500, true, start), "reject a future round");
        check(!rounds.submit(0, 0, 4, 500, true, start), "reject invalid direction without consuming sequence");
        check(!rounds.submit(0, 0, key, 0, true, start), "reject nonpositive sequence");
        check(!rounds.submit(0, 0, (key + 1) & 3, 1, true, start), "wrong direction never scores");
        check(rounds.submit(0, 0, key, 2, true, start), "correct edge scores exactly at window opening");
        check(rounds.submit(1, 0, key, 1, true, start), "both sides share the opening instant and independent sequences");
        check(!rounds.submit(0, 0, key, 2, false, start + 1), "replayed sequence cannot release a held key");
        check(!rounds.submit(0, 0, key, 3, true, start + 2), "new sequence without release is still a hold");
        check(!rounds.submit(0, 0, key, 4, false, start + 3), "release unlocks but never scores");
        check(!rounds.submit(0, 0, key, 5, true, start + pace - 1), "too-fast down edge is rate limited");
        check(!rounds.submit(0, 0, key, 6, true, start + pace), "a rate-limited press remains held until release");
        check(!rounds.submit(0, 0, key, 7, false, start + pace), "real release unlocks the next press");
        check(!rounds.submit(0, 0, key, 5, true, start + pace), "out-of-order press cannot be replayed");
        check(rounds.submit(0, 0, key, 8, true, start + pace), "inclusive minimum interval counts a fresh edge");
        check(!rounds.submit(1, 0, key, 2, false, start + pace), "the opponent's release never scores");
        check(rounds.submit(1, 0, key, 3, true, deadline - 1), "the last nanosecond before expiry counts");
        check(!rounds.submit(0, 0, key, 500, false, deadline), "the same deadline is exclusive for both sides");
        check(!rounds.submit(1, 0, key, 500, false, deadline), "expired edges neither score nor consume a sequence");
        check(!rounds.advance(deadline - 1) && rounds.score() == 0, "no early settlement");
        check(rounds.advance(deadline) && rounds.score() == 0, "equal counts tie despite different timing");
        int next = rounds.key();
        check(next != key, "a new window has a visible arrow change");
        check(!rounds.submit(0, 0, next, 500, true, deadline), "the previous round cannot change the new one");
        check(!rounds.submit(0, 1, next, 8, true, deadline), "sequence persists across rounds");
        check(rounds.submit(0, 1, next, 9, true, deadline), "fresh round and sequence score");
    }

    private static void qteRounds() {
        var rounds = new ClashRounds(new Random(602));
        var mirror = new ClashRounds(new Random(602));
        long now = 100;
        long pace = ClashRounds.MIN_PRESS_INTERVAL_NANOS;
        check(rounds.advance(now) && mirror.advance(now), "open shared first round");
        for (int i = 0; i < ClashRounds.WIN_SCORE; i++) {
            int key = rounds.key();
            long sequence = 3L * i + 1;
            check(rounds.index() == i && mirror.index() == i && mirror.key() == key, "deterministic prompt sequence");
            for (int side = 0; side < 2; side++) {
                var match = side == 0 ? rounds : mirror;
                check(match.submit(1 - side, i, key, sequence, true, now), "slower side scores the first tap");
                check(match.submit(side, i, key, sequence, true, now + pace), "faster side starts later");
                match.submit(side, i, key, sequence + 1, false, now + 2 * pace);
                check(match.submit(side, i, key, sequence + 2, true, now + 3 * pace), "faster side makes more taps");
            }
            now += ClashRounds.WINDOW_NANOS;
            check(rounds.advance(now) && mirror.advance(now), "settle both mirrored rounds");
            check(rounds.score() == i + 1 && mirror.score() == -i - 1, "higher count advances exactly one step");
        }
        check(rounds.finished() && rounds.progress() == 1 && mirror.finished() && mirror.progress() == -1, "signed wins mirror perfectly");
        check(!rounds.advance(now + ClashRounds.WINDOW_NANOS)
                && !rounds.submit(0, rounds.index(), rounds.key(), 100, true, now), "finished matches ignore input and ticks");
        var draw = new ClashRounds(new Random(20));
        draw.advance(0);
        for (int i = 0; i < ClashRounds.ROUND_LIMIT; i++) {
            long open = i * ClashRounds.WINDOW_NANOS;
            int key = draw.key();
            if (i % 2 == 0) {
                check(draw.submit(0, i, key, i + 1L, true, open) && draw.submit(1, i, key, i + 1L, true, open + 2),
                        "same number of taps from both sides");
            }
            check(draw.advance(open + ClashRounds.WINDOW_NANOS) && draw.score() == 0, "equal or zero counts are ties");
        }
        check(draw.finished(), "a tie terminates after the round limit");
    }

    private static void qteDummy() {
        for (int humanTaps : new int[]{8, 9, 10}) {
            var rounds = new ClashRounds(new Random(32));
            long start = -5_000_000_000L;
            long deadline = start + ClashRounds.WINDOW_NANOS;
            rounds.advance(start);
            for (int i = 0; i < humanTaps; i++) {
                long now = start + i * 200_000_000L;
                check(rounds.submit(0, 0, rounds.key(), i * 2L + 1, true, now), "human presses count against the dummy");
                rounds.submit(0, 0, rounds.key(), i * 2L + 2, false, now + 60_000_000L);
            }
            if (humanTaps != 10) {
                // Vary update frequency; replayed ticks do not replay edges.
                rounds.simulateNpc(1, start + 800_000_000L);
                rounds.simulateNpc(1, start + 800_000_000L);
            }
            rounds.simulateNpc(1, deadline + 120_000_000L);
            rounds.advance(deadline + 120_000_000L);
            check(rounds.score() == Integer.compare(humanTaps, 9), "dummy schedules exactly nine legal taps regardless of tick timing");
        }
    }

    private static boolean close(double a, double b) { return Math.abs(a - b) < 1e-8; }
    private static void check(boolean condition, String problem) {
        if (!condition) throw new AssertionError(problem);
    }
}
