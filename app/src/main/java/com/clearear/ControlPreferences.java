package com.clearear;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Single source for reading the stored audio controls (backlog #16). MainActivity and
 * HearingService both read through here so keys, ranges and the safe defaults for a
 * missing or wrongly typed value cannot drift apart. Reading never writes; the
 * one-time conservative-mode migration stays in MainActivity.
 *
 * <p>Ranges, defaults and clamping live in the android-free {@link ControlLimits}
 * (backlog #15) so they can be JVM-tested; the constants below are aliases. Note that
 * MainActivity does not call {@link #load} (it must migrate conservative mode between
 * reading gain and the flag) but applies the same ControlLimits rules itself; when
 * changing the read order or rules, update both places.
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

    static final int EQ_MIN = ControlLimits.EQ_MIN, EQ_MAX = ControlLimits.EQ_MAX;
    static final int GAIN_MIN = ControlLimits.GAIN_MIN, GAIN_MAX = ControlLimits.GAIN_MAX;
    static final int GAIN_CONSERVATIVE_MAX = ControlLimits.GAIN_CONSERVATIVE_MAX;
    static final int BALANCE_LIMIT = ControlLimits.BALANCE_LIMIT;

    static final int DEFAULT_LOW = ControlLimits.DEFAULT_LOW, DEFAULT_MID = ControlLimits.DEFAULT_MID;
    static final int DEFAULT_HIGH = ControlLimits.DEFAULT_HIGH, DEFAULT_GAIN = ControlLimits.DEFAULT_GAIN;
    static final int DEFAULT_BALANCE = ControlLimits.DEFAULT_BALANCE;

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
        // Read order unchanged from backlog #16; clamping and capping are in ControlLimits.
        int low = readInt(preferences, KEY_LOW, DEFAULT_LOW);
        int mid = readInt(preferences, KEY_MID, DEFAULT_MID);
        int high = readInt(preferences, KEY_HIGH, DEFAULT_HIGH);
        int gain = readInt(preferences, KEY_GAIN, DEFAULT_GAIN);
        boolean conservative = readBoolean(preferences, KEY_CONSERVATIVE,
                ControlLimits.DEFAULT_CONSERVATIVE);
        int balance = readInt(preferences, KEY_BALANCE, DEFAULT_BALANCE);
        // Short-circuit kept: release builds never read the test flag.
        boolean noiseSuppressionTest = debugBuild && readBoolean(preferences,
                KEY_NOISE_SUPPRESSION_TEST, ControlLimits.DEFAULT_NOISE_SUPPRESSION_TEST);
        return ControlLimits.resolve(low, mid, high, gain, conservative, balance,
                noiseSuppressionTest, debugBuild);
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
        return ControlLimits.clamp(value, min, max);
    }
}
