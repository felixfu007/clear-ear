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
 * {@link #capGain} and {@link #clampBalance} directly. When changing any rule here,
 * keep both paths in sync.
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
