package com.clearear;

/**
 * JVM tests for ControlLimits.migrateConservative (backlog #15, spec §3.5 conservative
 * mode one-time migration).
 *
 * <p>Expected values are derived independently from the pre-refactor
 * MainActivity.loadConservativeMode (commit abfb0b0), not from the new implementation:
 * <ul>
 *   <li>Caller first clamps gain to 0..18 (MainActivity line "gain = clampGain(readInt(...))").</li>
 *   <li>No conservative key: conservative = true and the key is written; if gain > 12,
 *       migratedFromGain = gain, gain = 12, gain written. Saved state is ignored (early return).</li>
 *   <li>Key present: conservative = stored flag; if on and gain > 12, gain = 12 and gain written
 *       (key never written); migratedFromGain = restored only when on and restored > 12.</li>
 * </ul>
 * {@link #oracle} re-implements exactly that and the exhaustive sweep compares against it.
 */
public final class ControlLimitsMigrationTest {
    private static final int CAP = 12;  // spec §3: conservative "放大" cap +12 dB
    private static final int GAIN_MAX = 18; // spec: gain 0..+18 dB

    private static int count;

    public static void main(String[] args) {
        testFirstUpgradeAboveCap18();
        testFirstUpgradeAboveCap13();
        testFirstUpgradeAtCap();
        testFirstUpgradeZero();
        testFirstUpgradeOutOfRangeHigh();
        testFirstUpgradeOutOfRangeLow();
        testFirstUpgradeIgnoresStoredAndRestored();
        testKeyOnDefensiveCap();
        testKeyOffKeepsGain();
        testKeyOnAtCapNoWrite();
        testKeyOnRestoresNote();
        testKeyOnRestoredAtCapNoNote();
        testKeyOffDropsRestoredNote();
        testExtremeValues();
        testInvariantsAndOracleSweep();
        if (count != 15) throw new AssertionError("expected 15 test methods to run, ran " + count);
        System.out.println("ControlLimitsMigration tests passed");
    }

    // --- First upgrade (no conservative key) -----------------------------------

    private static void testFirstUpgradeAboveCap18() {
        expect(ControlLimits.migrateConservative(18, false, false, 0), true, 12, 18, true, true, "case1");
        expect(ControlLimits.migrateConservative(18, false, true, 0), true, 12, 18, true, true, "case1 stored=true");
        count++;
    }

    private static void testFirstUpgradeAboveCap13() {
        expect(ControlLimits.migrateConservative(13, false, false, 0), true, 12, 13, true, true, "case2");
        count++;
    }

    private static void testFirstUpgradeAtCap() {
        expect(ControlLimits.migrateConservative(12, false, false, 0), true, 12, 0, true, false, "case3");
        count++;
    }

    private static void testFirstUpgradeZero() {
        expect(ControlLimits.migrateConservative(0, false, false, 0), true, 0, 0, true, false, "case4");
        count++;
    }

    private static void testFirstUpgradeOutOfRangeHigh() {
        // Clamped to 18 first, so the C-5 note reports +18 (never an out-of-range number).
        expect(ControlLimits.migrateConservative(99, false, false, 0), true, 12, 18, true, true, "case5");
        count++;
    }

    private static void testFirstUpgradeOutOfRangeLow() {
        expect(ControlLimits.migrateConservative(-5, false, false, 0), true, 0, 0, true, false, "case6");
        count++;
    }

    private static void testFirstUpgradeIgnoresStoredAndRestored() {
        expect(ControlLimits.migrateConservative(18, false, false, 15), true, 12, 18, true, true, "case7a");
        expect(ControlLimits.migrateConservative(18, false, true, 15), true, 12, 18, true, true, "case7b");
        // Restored note must not appear when nothing was migrated this time.
        expect(ControlLimits.migrateConservative(5, false, false, 18), true, 5, 0, true, false, "case7c");
        count++;
    }

    // --- Key present ------------------------------------------------------------

    private static void testKeyOnDefensiveCap() {
        expect(ControlLimits.migrateConservative(18, true, true, 0), true, 12, 0, false, true, "case8");
        count++;
    }

    private static void testKeyOffKeepsGain() {
        expect(ControlLimits.migrateConservative(18, true, false, 0), false, 18, 0, false, false, "case9");
        count++;
    }

    private static void testKeyOnAtCapNoWrite() {
        expect(ControlLimits.migrateConservative(12, true, true, 0), true, 12, 0, false, false, "case10");
        count++;
    }

    private static void testKeyOnRestoresNote() {
        expect(ControlLimits.migrateConservative(5, true, true, 18), true, 5, 18, false, false, "case11");
        expect(ControlLimits.migrateConservative(5, true, true, 13), true, 5, 13, false, false, "case11 restored=13");
        count++;
    }

    private static void testKeyOnRestoredAtCapNoNote() {
        expect(ControlLimits.migrateConservative(5, true, true, 12), true, 5, 0, false, false, "case12");
        count++;
    }

    private static void testKeyOffDropsRestoredNote() {
        expect(ControlLimits.migrateConservative(5, true, false, 18), false, 5, 0, false, false, "case13");
        count++;
    }

    // --- Extremes ---------------------------------------------------------------

    private static void testExtremeValues() {
        int max = Integer.MAX_VALUE, min = Integer.MIN_VALUE;
        expect(ControlLimits.migrateConservative(max, false, false, 0), true, 12, 18, true, true, "MAX first");
        expect(ControlLimits.migrateConservative(min, false, false, 0), true, 0, 0, true, false, "MIN first");
        expect(ControlLimits.migrateConservative(max, true, true, 0), true, 12, 0, false, true, "MAX key on");
        expect(ControlLimits.migrateConservative(max, true, false, 0), false, 18, 0, false, false, "MAX key off");
        expect(ControlLimits.migrateConservative(min, true, true, 0), true, 0, 0, false, false, "MIN key on");
        expect(ControlLimits.migrateConservative(min, true, false, 0), false, 0, 0, false, false, "MIN key off");
        expect(ControlLimits.migrateConservative(5, true, true, min), true, 5, 0, false, false, "restored MIN");
        expect(ControlLimits.migrateConservative(max, false, true, max), true, 12, 18, true, true,
                "MAX first restored MAX");
        // Original behaviour: a restored value > 12 is passed through unchanged (display only).
        expect(ControlLimits.migrateConservative(5, true, true, max), true, 5, max, false, false, "restored MAX");
        count++;
    }

    // --- Invariants + independent oracle ----------------------------------------

    private static void testInvariantsAndOracleSweep() {
        int[] restoreds = {0, 12, 13, 18};
        boolean[] bools = {false, true};
        int checked = 0;
        for (int gain = -100; gain <= 100; gain++) {
            for (boolean hasKey : bools) {
                for (boolean stored : bools) {
                    for (int restored : restoreds) {
                        String ctx = "gain=" + gain + " hasKey=" + hasKey + " stored=" + stored
                                + " restored=" + restored;
                        ControlLimits.ConservativeMigration m =
                                ControlLimits.migrateConservative(gain, hasKey, stored, restored);
                        check(m.gain >= 0 && m.gain <= GAIN_MAX, "gain in [0,18] " + ctx);
                        check(!m.conservative || m.gain <= CAP, "conservative -> gain <= 12 " + ctx);
                        int clampedIn = Math.max(0, Math.min(GAIN_MAX, gain));
                        check(m.gain <= clampedIn, "never raises gain " + ctx);
                        check(!hasKey || !m.writeConservative, "hasKey -> never writes key " + ctx);
                        check(hasKey || (m.conservative && m.writeConservative),
                                "!hasKey -> conservative and writes key " + ctx);
                        check(!m.writeGain || m.gain == CAP, "writeGain -> gain == 12 " + ctx);
                        check(m.migratedFromGain == 0 || m.migratedFromGain > CAP,
                                "migratedFromGain 0 or > 12 " + ctx);
                        check(!m.writeGain || clampedIn > CAP, "writeGain only when input above cap " + ctx);
                        int[] o = oracle(gain, hasKey, stored, restored);
                        expect(m, o[0] != 0, o[1], o[2], o[3] != 0, o[4] != 0, "oracle " + ctx);
                        checked++;
                    }
                }
            }
        }
        if (checked != 201 * 2 * 2 * 4) throw new AssertionError("sweep size " + checked);
        count++;
    }

    /**
     * Pre-refactor MainActivity.onCreate gain clamp + loadConservativeMode, transcribed with
     * storage replaced by flags. Returns {conservative, gain, migratedFromGain,
     * writeConservative, writeGain} with booleans as 0/1.
     */
    private static int[] oracle(int rawGain, boolean hasKey, boolean stored, int restored) {
        int gain = Math.max(0, Math.min(GAIN_MAX, rawGain)); // onCreate clampGain
        int migratedFromGain = 0; // fresh Activity field
        boolean conservative;
        boolean writeKey = false, writeGain = false;
        if (!hasKey) {
            conservative = true;
            writeKey = true;
            if (gain > CAP) {
                migratedFromGain = gain;
                gain = CAP;
                writeGain = true;
            }
            return new int[] {1, gain, migratedFromGain, 1, writeGain ? 1 : 0};
        }
        conservative = stored;
        if (conservative && gain > CAP) {
            gain = CAP;
            writeGain = true;
        }
        if (conservative && restored > CAP) migratedFromGain = restored;
        return new int[] {conservative ? 1 : 0, gain, migratedFromGain, writeKey ? 1 : 0, writeGain ? 1 : 0};
    }

    // --- Helpers ----------------------------------------------------------------

    private static void expect(ControlLimits.ConservativeMigration m, boolean conservative, int gain,
            int migratedFrom, boolean writeConservative, boolean writeGain, String ctx) {
        String got = describe(m.conservative, m.gain, m.migratedFromGain, m.writeConservative, m.writeGain);
        String want = describe(conservative, gain, migratedFrom, writeConservative, writeGain);
        if (!got.equals(want)) throw new AssertionError(ctx + ": expected " + want + " got " + got);
    }

    private static String describe(boolean c, int g, int mf, boolean wc, boolean wg) {
        return c + "/" + g + "/" + mf + "/" + wc + "/" + wg;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
