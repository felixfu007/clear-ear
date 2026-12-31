package com.clearear;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * JVM tests for SustainedToneCard (backlog #22). Texts are compared with the table in
 * docs/design/howl-notice-spec.md section 3, so run from the repository root.
 */
public final class SustainedToneCardTest {
    private static int count;
    private static int changes;
    private static int visibilityChanges;
    private static String spec;

    public static void main(String[] args) throws Exception {
        spec = new String(Files.readAllBytes(Paths.get("docs/design/howl-notice-spec.md")),
                StandardCharsets.UTF_8);
        testWordingMatchesSpec();
        testLowerNeverRaises();
        testLoweredTextNumbers();
        testShowDismissHide();
        testNothingBeforeStartOrAfterStop();
        testStopClearsWithoutCallback();
        testLoweredOncePerCard();
        testGainChange();
        testTalkBackKeepsCardOpen();
        testLastNoticeAndRestart();
        if (count != 10) throw new AssertionError("expected 10 test methods to run, ran " + count);
        System.out.println("SustainedToneCard tests passed");
    }

    /** The text cell of a table row such as "| T-1 | ... | text |". */
    private static String row(String id) {
        for (String line : spec.split("\n")) {
            if (line.startsWith("| " + id + " |")) {
                String[] cells = line.split("\\|");
                return cells[3].trim();
            }
        }
        throw new AssertionError("no row " + id);
    }

    private static SustainedToneCard card() {
        changes = 0;
        visibilityChanges = 0;
        SustainedToneCard c = new SustainedToneCard();
        c.start(visibility -> {
            changes++;
            if (visibility) visibilityChanges++;
        });
        return c;
    }

    private static SustainedToneCard shown() {
        SustainedToneCard c = card();
        c.onTone(0, true, 3000);
        require(c.current() != null && changes == 1 && visibilityChanges == 1, "card shown");
        return c;
    }

    private static void testWordingMatchesSpec() {
        SustainedToneCard c = shown();
        SustainedToneCard.View tone = c.current();
        same("T-1", SustainedToneCard.T1);
        same("T-2", SustainedToneCard.T2);
        same("T-3", SustainedToneCard.firstText(tone));
        for (int g = 0; g <= 18; g++) {
            same(g == 0 ? "T-4z" : "T-4", SustainedToneCard.secondText(tone, g));
            String button = SustainedToneCard.lowerButton(tone, g);
            if (g == 0) require(button == null, "no button at 0 dB");
            else same(g >= 6 ? "T-6" : "T-6b", button);
        }
        same("T-5", SustainedToneCard.T5);
        same("T-7", SustainedToneCard.T7);
        same("T-7a", SustainedToneCard.T7A);
        same("T-10", SustainedToneCard.T10);
        same("T-11", SustainedToneCard.T11);
        c.onLowered(12, 6);
        same("T-9", SustainedToneCard.secondText(c.current(), 6));
        require(SustainedToneCard.lowerButton(c.current(), 6) == null, "one press per card");
        count++;
    }

    private static void testLowerNeverRaises() {
        for (int g = 0; g <= 18; g++) {
            require(SustainedToneCard.loweredGain(g) == Math.max(0, g - 6), "lowered from " + g);
        }
        for (int g : new int[] {-20, -1, 0}) {
            require(SustainedToneCard.loweredGain(g) == g, "never raises " + g);
        }
        // A stale screen: the result is never above the screen's value nor the live one.
        for (int screen = 0; screen <= 18; screen++) {
            for (int live = 0; live <= 18; live++) {
                int base = SustainedToneCard.gainInEffect(screen, live);
                int lowered = SustainedToneCard.loweredGain(base);
                require(base == Math.min(screen, live) && lowered <= screen && lowered <= live,
                        "screen " + screen + ", live " + live);
            }
        }
        for (float bad : new float[] {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            require(SustainedToneCard.gainInEffect(12, bad) == 0, "not finite: " + bad);
        }
        count++;
    }

    private static void testLoweredTextNumbers() {
        for (int from = 1; from <= 18; from++) {
            SustainedToneCard c = shown();
            int to = SustainedToneCard.loweredGain(from);
            c.onLowered(from, to);
            String expected = row("T-8").replace("{from}", "" + from)
                    .replace("{to}", to > 0 ? "+" + to + " dB" : "0 dB");
            require(expected.equals(SustainedToneCard.firstText(c.current())), "T-8 from " + from);
        }
        count++;
    }

    private static void testShowDismissHide() {
        SustainedToneCard c = shown();
        require(c.nextCheckMs(1000, false) == SustainedToneNotice.NO_CHECK, "still sounding");
        c.onTone(5000, false, 3000);
        require(c.nextCheckMs(5000, false) == 40_000, "10 s until ended + 30 s");
        c.poll(44_999, false);
        require(c.current() != null, "not yet");
        c.poll(45_000, false);
        require(c.current() == null && visibilityChanges == 2, "hidden");

        SustainedToneCard d = shown();
        d.dismiss();
        require(d.current() == null && visibilityChanges == 2, "dismissed");
        d.dismiss();
        d.poll(3_600_000, false);
        require(changes == 2, "the same uninterrupted sound is not announced again");
        count++;
    }

    private static void testNothingBeforeStartOrAfterStop() {
        SustainedToneCard c = new SustainedToneCard();
        c.onTone(0, true, 3000);
        c.poll(0, false);
        c.dismiss();
        c.onLowered(12, 6);
        c.onGainChanged();
        require(c.current() == null && c.nextCheckMs(0, false) == SustainedToneNotice.NO_CHECK, "before start");
        SustainedToneCard d = shown();
        d.stop();
        d.stop();
        d.onTone(100_000, true, 5000);
        d.onTone(200_000, false, 5000);
        d.poll(300_000, false);
        d.dismiss();
        d.onLowered(12, 6);
        require(d.current() == null && changes == 1, "late events are dropped");
        require(d.nextCheckMs(300_000, true) == SustainedToneNotice.NO_CHECK, "no timer after stop");
        count++;
    }

    private static void testStopClearsWithoutCallback() {
        SustainedToneCard c = shown();
        c.stop();
        require(c.current() == null && changes == 1, "stop never leads to notify()");
        count++;
    }

    private static void testLoweredOncePerCard() {
        SustainedToneCard c = shown();
        c.onLowered(6, 6);
        c.onLowered(6, 7);
        require(c.current().kind == SustainedToneCard.Kind.TONE && changes == 1, "only a lower gain counts");
        c.onLowered(18, 12);
        SustainedToneCard.View v = c.current();
        require(v.kind == SustainedToneCard.Kind.LOWERED && changes == 2 && visibilityChanges == 1,
                "content changed, visibility did not");
        c.onLowered(12, 6);
        require(c.current() == v, "once per card");
        c.onTone(1000, true, 6000);
        require(c.current() == v, "another sound shares the card");
        count++;
    }

    private static void testGainChange() {
        SustainedToneCard c = shown();
        c.onGainChanged();
        require(c.current() != null, "S1 stays");
        c.onLowered(12, 6);
        c.onGainChanged();
        require(c.current() == null && visibilityChanges == 2, "S2 closes");
        count++;
    }

    private static void testTalkBackKeepsCardOpen() {
        SustainedToneCard c = shown();
        c.onTone(1000, false, 3000);
        require(c.nextCheckMs(1000, true) == 40_000, "normal delay first");
        c.poll(41_000, true);
        require(c.current() != null, "kept open");
        require(c.nextCheckMs(41_000, true) == SustainedToneCard.KEPT_OPEN_CHECK_MS, "no busy loop");
        c.poll(71_000, false);
        require(c.current() == null, "TalkBack switched off");
        SustainedToneCard d = card();
        d.onTone(0, true, 3000);
        d.dismiss();
        d.onTone(1000, true, 6000);
        d.poll(60_000, true);
        require(d.current() != null, "TalkBack does not delay a new card");
        count++;
    }

    private static void testLastNoticeAndRestart() {
        SustainedToneCard c = card();
        for (int i = 0; i < 5; i++) {
            c.onTone(i * 100_000L, true, 1000 + i * 1000);
            require(c.current() != null && c.current().last == (i == 4), "last only on the fifth: " + (i + 1));
            if (i == 4) {
                c.onLowered(12, 6);
                require(c.current().last, "T-10 stays after lowering");
            }
            c.dismiss();
            c.onTone(i * 100_000L + 1000, false, 0);
        }
        c.onTone(900_000, true, 9000);
        require(c.current() == null, "limit");
        c.start(visibility -> { });
        c.onTone(900_001, true, 9000);
        require(c.current() != null && !c.current().last, "a new run starts from zero");
        count++;
    }

    private static void same(String id, String actual) {
        require(row(id).equals(actual), id + ": " + actual);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
