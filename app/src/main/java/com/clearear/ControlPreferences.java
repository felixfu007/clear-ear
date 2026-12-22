package com.clearear;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Single source for reading the stored audio controls (backlog #16). MainActivity and
 * HearingService both read through here so keys, ranges and the safe defaults for a
 * missing or wrongly typed value cannot drift apart. Reading never writes; the
 * one-time conservative-mode migration stays in MainActivity.
 */
final class ControlPreferences {
    static final String FILE = "controls";
    static final String KEY_LOW = "low";
    static final String KEY_MID = "mid";
    static final String KEY_HIGH = "high";
    static final String KEY_GAIN = "gain";
    static final String KEY_CONSERVATIVE = "conservative_mode";
    static final String KEY_BALANCE = "balance";
    static final String KEY_NOISE_SUPPRESSION_TEST = "noise_suppression_test";

    static final int EQ_MIN = -12, EQ_MAX = 12;
    static final int GAIN_MIN = 0, GAIN_MAX = 18;
    /** Spec balance-and-safety §3: "放大" cap while conservative mode is on. */
    static final int GAIN_CONSERVATIVE_MAX = 12;
    /** Spec balance-and-safety §2.1: b in -12..+12 dB; b > 0 attenuates left, b < 0 right. */
    static final int BALANCE_LIMIT = 12;

    static final int DEFAULT_LOW = 0, DEFAULT_MID = 0, DEFAULT_HIGH = 4, DEFAULT_GAIN = 0;
    static final int DEFAULT_BALANCE = 0;

    private ControlPreferences() {}

    static SharedPreferences open(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /**
     * Builds Controls from stored values without writing anything. A missing or
     * corrupt conservative flag counts as on, and gain is then capped at +12 dB here
     * as well; AudioProcessor still clamps gain on its own side.
     */
    static AudioProcessor.Controls load(SharedPreferences preferences, boolean debugBuild) {
        int low = clamp(readInt(preferences, KEY_LOW, DEFAULT_LOW), EQ_MIN, EQ_MAX);
        int mid = clamp(readInt(preferences, KEY_MID, DEFAULT_MID), EQ_MIN, EQ_MAX);
        int high = clamp(readInt(preferences, KEY_HIGH, DEFAULT_HIGH), EQ_MIN, EQ_MAX);
        int gain = clamp(readInt(preferences, KEY_GAIN, DEFAULT_GAIN), GAIN_MIN, GAIN_MAX);
        boolean conservative = readBoolean(preferences, KEY_CONSERVATIVE, true);
        if (conservative) gain = Math.min(gain, GAIN_CONSERVATIVE_MAX);
        int balance = clamp(readInt(preferences, KEY_BALANCE, DEFAULT_BALANCE),
                -BALANCE_LIMIT, BALANCE_LIMIT);
        boolean noiseSuppressionTest = debugBuild
                && readBoolean(preferences, KEY_NOISE_SUPPRESSION_TEST, false);
        return new AudioProcessor.Controls(low, mid, high, gain,
                noiseSuppressionTest, conservative, balance);
    }

    /** Reads an int preference; a value stored with the wrong type yields the default. */
    static int readInt(SharedPreferences preferences, String key, int fallback) {
        try {
            return preferences.getInt(key, fallback);
        } catch (ClassCastException e) {
            return fallback;
        }
    }

    /** Reads a boolean preference; a value stored with the wrong type yields the default. */
    static boolean readBoolean(SharedPreferences preferences, String key, boolean fallback) {
        try {
            return preferences.getBoolean(key, fallback);
        } catch (ClassCastException e) {
            return fallback;
        }
    }

    static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
