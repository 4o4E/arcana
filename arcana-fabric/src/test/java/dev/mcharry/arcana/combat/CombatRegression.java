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
        check(rounds.score() == 1 && close(rounds.progress(), 1.0 / ClashRounds.WIN_SCORE),
                "the first edge immediately moves the clash one step");
        check(rounds.submit(1, 0, key, 1, true, start), "both sides share the opening instant and independent sequences");
        check(rounds.score() == 0, "an opposing edge pushes one step back immediately");
        check(!rounds.submit(0, 0, key, 2, false, start + 1), "replayed sequence cannot release a held key");
        check(!rounds.submit(0, 0, key, 3, true, start + 2), "new sequence without release is still a hold");
        check(!rounds.submit(0, 0, key, 4, false, start + 3), "release unlocks but never scores");
        check(!rounds.submit(0, 0, key, 5, true, start + pace - 1), "too-fast down edge is rate limited");
        check(!rounds.submit(0, 0, key, 6, true, start + pace), "a rate-limited press remains held until release");
        check(!rounds.submit(0, 0, key, 7, false, start + pace), "real release unlocks the next press");
        check(!rounds.submit(0, 0, key, 5, true, start + pace), "out-of-order press cannot be replayed");
        check(rounds.score() == 0, "invalid edges and releases leave the clash in place");
        check(rounds.submit(0, 0, key, 8, true, start + pace) && rounds.score() == 1,
                "a fresh edge at the inclusive minimum interval pushes again");
        check(!rounds.submit(1, 0, key, 2, false, start + pace), "the opponent's release never scores");
        check(rounds.submit(1, 0, key, 3, true, deadline - 1), "the last nanosecond before expiry counts");
        check(!rounds.submit(0, 0, key, 500, false, deadline), "the same deadline is exclusive for both sides");
        check(!rounds.submit(1, 0, key, 500, false, deadline), "expired edges neither score nor consume a sequence");
        check(!rounds.advance(deadline - 1) && rounds.score() == 0, "a tied clash keeps the prompt until the deadline");
        check(rounds.advance(deadline) && rounds.score() == 0, "opening the next window does not score again");
        int next = rounds.key();
        check(next != key, "a new window has a visible arrow change");
        check(!rounds.submit(0, 0, next, 500, true, deadline), "the previous round cannot change the new one");
        check(!rounds.submit(0, 1, next, 8, true, deadline), "sequence persists across rounds");
        check(rounds.submit(0, 1, next, 9, true, deadline), "fresh round and sequence score");
    }

    private static void qteRounds() {
        long start = 100;
        long pace = ClashRounds.MIN_PRESS_INTERVAL_NANOS;
        for (int side = 0; side < 2; side++) {
            var rounds = new ClashRounds(new Random(602));
            int sign = side == 0 ? 1 : -1;
            check(rounds.advance(start), "open the first window");
            int originalKey = rounds.key();
            check(rounds.submit(side, 0, originalKey, 1, true, start), "the leading side scores");
            rounds.submit(side, 0, originalKey, 2, false, start + 1);
            check(rounds.submit(side, 0, originalKey, 3, true, start + pace), "two presses make two pushes in one window");
            check(rounds.score() == sign * 2, "a double lead moves two steps before the deadline");
            long next = start + ClashRounds.WINDOW_NANOS;
            check(rounds.advance(next) && rounds.key() != originalKey && rounds.score() == sign * 2,
                    "direction changes carry the full signed lead into the new window");

            int key = rounds.key();
            long now = next;
            long sequence = 4;
            for (int score = 3; score <= ClashRounds.WIN_SCORE; score++) {
                check(rounds.submit(side, 1, key, sequence++, true, now) && rounds.score() == sign * score,
                        "each accepted press moves one step toward the side's endpoint");
                if (score == ClashRounds.WIN_SCORE) break;
                check(!rounds.advance(now), "a lead short of the endpoint does not finish early");
                rounds.submit(side, 1, key, sequence++, false, now + 1);
                now += pace;
            }
            check(!rounds.submit(1 - side, 1, key, 1, true, now),
                    "an endpoint cannot be taken back by another input before the next server tick");
            check(now - next < ClashRounds.WINDOW_NANOS && rounds.advance(now)
                    && rounds.finished() && rounds.progress() == sign, "the endpoint wins within the current window");
            check(!rounds.advance(now + ClashRounds.WINDOW_NANOS)
                    && !rounds.submit(side, 1, key, sequence, true, now), "finished matches ignore input and ticks");
        }
        var draw = new ClashRounds(new Random(20));
        draw.advance(0);
        for (int i = 0; i < ClashRounds.ROUND_LIMIT; i++) {
            long open = i * ClashRounds.WINDOW_NANOS;
            int key = draw.key();
            if (i % 2 == 0) {
                check(draw.submit(0, i, key, i + 1L, true, open) && draw.submit(1, i, key, i + 1L, true, open + 2),
                        "same number of taps from both sides");
            }
            check(draw.advance(open + ClashRounds.WINDOW_NANOS) && draw.score() == 0, "opposing pushes cancel across windows");
        }
        check(draw.finished(), "a tie terminates after the round limit");
    }

    private static void qteDummy() {
        for (int humanTaps : new int[]{6, 9, 12}) {
            var rounds = new ClashRounds(new Random(32));
            long start = -5_000_000_000L;
            long deadline = start + ClashRounds.WINDOW_NANOS;
            rounds.advance(start);
            for (int i = 0; i < humanTaps; i++) {
                long now = start + i * 200_000_000L;
                check(rounds.submit(0, 0, rounds.key(), i * 2L + 1, true, now), "human presses count against the dummy");
                rounds.submit(0, 0, rounds.key(), i * 2L + 2, false, now + 60_000_000L);
            }
            rounds.simulateNpc(1, start + 800_000_000L);
            check(rounds.score() == humanTaps - 2, "each due dummy press pushes back before the window closes");
            rounds.simulateNpc(1, start + 800_000_000L);
            check(rounds.score() == humanTaps - 2, "repeated ticks cannot replay dummy presses");
            rounds.simulateNpc(1, deadline + 120_000_000L);
            check(rounds.score() == humanTaps - 9, "a delayed tick only applies the nine presses inside the window");
            rounds.advance(deadline + 120_000_000L);
            check(rounds.score() == humanTaps - 9, "prompt rotation preserves the net lead against the dummy");
        }
    }

    private static boolean close(double a, double b) { return Math.abs(a - b) < 1e-8; }
    private static void check(boolean condition, String problem) {
        if (!condition) throw new AssertionError(problem);
    }
}
