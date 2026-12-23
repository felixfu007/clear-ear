package com.clearear;

/**
 * Pure-Java ranges, safe defaults and clamping for the stored audio controls
 * (backlog #15). Deliberately free of any android.* import so the clamp and the
 * conservative gain cap can be exercised by plain JVM tests together with
 * AudioProcessor.
 *
 * <p>Two callers apply these rules: {@link ControlPreferences#load} (used by
 * HearingService) goes through {@link #resolve}, while MainActivity does not call
 * load because it must run the one-time conservative-mode migration between reading
 * gain and reading the conservative flag; it uses {@link #clampEq}, {@link #clampGain},
 * {@link #capGain} and {@link #clampBalance} directly and delegates the migration decision to
 * {@link #migrateConservative} (MainActivity only reads and writes preferences). When
 * changing any rule here, keep both paths in sync.
 */
final class ControlLimits {
    static final int EQ_MIN = -12, EQ_MAX = 12;
    static final int GAIN_MIN = 0, GAIN_MAX = 18;
    /** Spec balance-and-safety §3: "放大" cap while conservative mode is on. */
    static final int GAIN_CONSERVATIVE_MAX = 12;
    /** Spec balance-and-safety §2.1: b in -12..+12 dB; b > 0 attenuates left, b < 0 right. */
    static final int BALANCE_LIMIT = 12;

    static final int DEFAULT_LOW = 0, DEFAULT_MID = 0, DEFAULT_HIGH = 4, DEFAULT_GAIN = 0;
    static final int DEFAULT_BALANCE = 0;
    /** A missing or corrupt conservative flag counts as on. */
    static final boolean DEFAULT_CONSERVATIVE = true;
    static final boolean DEFAULT_NOISE_SUPPRESSION_TEST = false;

    private ControlLimits() {}

    static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    static int clampEq(int db) {
        return clamp(db, EQ_MIN, EQ_MAX);
    }

    static int clampGain(int db) {
        return clamp(db, GAIN_MIN, GAIN_MAX);
    }

    /** Applies the +12 dB conservative cap; never raises gain. */
    static int capGain(int db, boolean conservative) {
        return conservative ? Math.min(db, GAIN_CONSERVATIVE_MAX) : db;
    }

    static int clampBalance(int db) {
        return clamp(db, -BALANCE_LIMIT, BALANCE_LIMIT);
    }

    /**
     * Outcome of {@link #migrateConservative}: the values MainActivity adopts and which
     * preferences it must write back. Immutable.
     */
    static final class ConservativeMigration {
        /** Conservative mode to use. */
        final boolean conservative;
        /** Gain to use (clamped, and capped at +12 dB when conservative). */
        final int gain;
        /** Pre-migration gain for the C-5 note; 0 means no note. */
        final int migratedFromGain;
        /** Write conservative_mode = true (only on the one-time first-upgrade path). */
        final boolean writeConservative;
        /** Write {@link #gain} back to the gain key. */
        final boolean writeGain;

        ConservativeMigration(boolean conservative, int gain, int migratedFromGain,
                boolean writeConservative, boolean writeGain) {
            this.conservative = conservative;
            this.gain = gain;
            this.migratedFromGain = migratedFromGain;
            this.writeConservative = writeConservative;
            this.writeGain = writeGain;
        }
    }

    /**
     * Decides MainActivity's conservative-mode load and one-time migration (spec §3.5)
     * without touching storage, so the rule can be JVM-tested.
     *
     * <ul>
     *   <li>No stored conservative key (first launch since the feature shipped): mode on,
     *       write the key; if gain > +12 dB lower it to +12 once, write it back and report
     *       the old value for the C-5 note. {@code storedConservative} and
     *       {@code restoredMigratedFrom} are ignored.</li>
     *   <li>Key present: use {@code storedConservative} (the caller reads it with the
     *       corrupt-type-safe reader, default on). If on and gain > +12, cap to +12 and
     *       write gain back (defensive; never writes the key). The C-5 note survives a
     *       configuration change only when on and {@code restoredMigratedFrom} > +12.</li>
     * </ul>
     *
     * @param gain stored gain; clamped to the gain range here (idempotent for callers
     *     that already clamped)
     * @param hasConservativeKey whether the conservative key exists in storage
     * @param storedConservative stored flag, meaningful only when the key exists
     * @param restoredMigratedFrom value saved in the instance state, or 0 when there is
     *     no saved state
     */
    static ConservativeMigration migrateConservative(int gain, boolean hasConservativeKey,
            boolean storedConservative, int restoredMigratedFrom) {
        int clamped = clampGain(gain);
        if (!hasConservativeKey) {
            if (clamped > GAIN_CONSERVATIVE_MAX) {
                return new ConservativeMigration(true, GAIN_CONSERVATIVE_MAX, clamped, true, true);
            }
            return new ConservativeMigration(true, clamped, 0, true, false);
        }
        boolean conservative = storedConservative;
        boolean overCap = conservative && clamped > GAIN_CONSERVATIVE_MAX;
        int migratedFrom = conservative && restoredMigratedFrom > GAIN_CONSERVATIVE_MAX
                ? restoredMigratedFrom : 0;
        return new ConservativeMigration(conservative,
                overCap ? GAIN_CONSERVATIVE_MAX : clamped, migratedFrom, false, overCap);
    }

    /**
     * Builds Controls from raw (possibly out-of-range) values: EQ, gain and balance
     * are clamped, gain is then capped at +12 dB when conservative, and the noise
     * suppression test flag survives only on debug builds. AudioProcessor still
     * clamps gain on its own side.
     */
    static AudioProcessor.Controls resolve(int low, int mid, int high, int gain,
            boolean conservative, int balance, boolean noiseSuppressionTest, boolean debugBuild) {
        return new AudioProcessor.Controls(clampEq(low), clampEq(mid), clampEq(high),
                capGain(clampGain(gain), conservative),
                debugBuild && noiseSuppressionTest, conservative, clampBalance(balance));
    }
}
