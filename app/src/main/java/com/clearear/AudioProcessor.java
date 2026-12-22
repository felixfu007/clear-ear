package com.clearear;

/**
 * Stateful PCM processor, owned by the audio thread. The DSP chain (high-pass, EQ,
 * gain, compressor) is mono and runs once per sample; {@link #processStereo} then
 * splits it into L/R with attenuation-only trim and balance and clips each channel
 * to the hard ceiling as the very last stage.
 */
final class AudioProcessor {
    /** Largest makeup gain accepted by {@link #process} in normal mode. */
    static final float GAIN_MAX_DB = 18f;
    /** Largest makeup gain accepted by {@link #process} in conservative mode. */
    static final float GAIN_MAX_CONSERVATIVE_DB = 12f;
    /** Each EQ band is clamped to [-EQ_LIMIT_DB, +EQ_LIMIT_DB]. */
    static final float EQ_LIMIT_DB = 12f;
    /** Balance is clamped to [-BALANCE_LIMIT_DB, +BALANCE_LIMIT_DB]; attenuation only. */
    static final float BALANCE_LIMIT_DB = 12f;
    /**
     * Level trim applied to BOTH stereo channels. Some platforms up-mix a mono track
     * at -3 dB per channel, so switching to a stereo track may make each ear up to
     * 3 dB louder than the former mono output. Conservative default (user decision
     * 2026-12-17): -3 dB, so the worst case is 3 dB quieter than mono, never louder.
     * May be changed back to 0 only after the device-checklist section 9 S-LVL
     * measurement. It may only attenuate: {@link #effectiveStereoTrimDb} clamps any
     * value above 0 dB to 0, so a positive value can never take effect.
     */
    static final float STEREO_TRIM_DB = -3f;
    /** Lowest trim accepted by {@link #effectiveStereoTrimDb}. */
    static final float STEREO_TRIM_MIN_DB = -12f;

    /**
     * Immutable control snapshot published by the UI. Values are stored as given;
     * {@link #process} clamps them when applying: gain to [0, GAIN_MAX_DB] (or
     * [0, GAIN_MAX_CONSERVATIVE_DB] when {@link #conservative}), EQ to
     * [-EQ_LIMIT_DB, EQ_LIMIT_DB], balance to [-BALANCE_LIMIT_DB, BALANCE_LIMIT_DB],
     * and NaN/Inf to 0 dB.
     */
    static final class Controls {
        final float lowDb, midDb, highDb, gainDb;
        final boolean noiseSuppressionTestEnabled;
        /** Conservative mode: makeup gain is capped at GAIN_MAX_CONSERVATIVE_DB. */
        final boolean conservative;
        /**
         * Left/right balance in dB. Positive = right louder: the left channel is
         * attenuated by balanceDb and the right stays at 0 dB; negative = the right
         * channel is attenuated by |balanceDb|. Never amplifies either channel.
         */
        final float balanceDb;

        Controls(float lowDb, float midDb, float highDb, float gainDb) {
            this(lowDb, midDb, highDb, gainDb, false);
        }

        Controls(float lowDb, float midDb, float highDb, float gainDb,
                boolean noiseSuppressionTestEnabled) {
            this(lowDb, midDb, highDb, gainDb, noiseSuppressionTestEnabled, false);
        }

        Controls(float lowDb, float midDb, float highDb, float gainDb,
                boolean noiseSuppressionTestEnabled, boolean conservative) {
            this(lowDb, midDb, highDb, gainDb, noiseSuppressionTestEnabled, conservative, 0f);
        }

        Controls(float lowDb, float midDb, float highDb, float gainDb,
                boolean noiseSuppressionTestEnabled, boolean conservative, float balanceDb) {
            this.lowDb = lowDb;
            this.midDb = midDb;
            this.highDb = highDb;
            this.gainDb = gainDb;
            this.noiseSuppressionTestEnabled = noiseSuppressionTestEnabled;
            this.conservative = conservative;
            this.balanceDb = balanceDb;
        }
    }

    private static final float CEILING = 0.25f;
    private final int sampleRate;
    private final Biquad highPass = new Biquad();
    private final Biquad low = new Biquad();
    private final Biquad mid = new Biquad();
    private final Biquad high = new Biquad();
    private final float attack;
    private final float release;
    private Controls previous;
    private float envelope;
    private float gain;
    /** Linear per-channel gains, always in (0, 1]; recomputed only on a new snapshot. */
    private float leftGain = 1f;
    private float rightGain = 1f;

    AudioProcessor(int sampleRate) {
        this.sampleRate = sampleRate;
        highPass.highPass(sampleRate, 100);
        attack = (float) Math.exp(-1.0 / (0.005 * sampleRate));
        release = (float) Math.exp(-1.0 / (0.120 * sampleRate));
    }

    /**
     * Mono processing in place. Reference path: the stereo path is verified against it
     * sample-for-sample in the JVM tests. Not used by AudioEngine.
     */
    void process(short[] samples, int count, Controls controls) {
        applyControls(controls);
        for (int i = 0; i < count; i++) {
            float value = shape(samples[i]);
            value = Math.max(-CEILING, Math.min(CEILING, value));
            samples[i] = (short) Math.round(value * 32767);
        }
    }

    /**
     * Runs the mono chain once per input sample (one shared compressor envelope), then
     * writes interleaved L,R frames into {@code stereo[0 .. 2*count)}. Each channel is
     * only attenuated (linear gain <= 1) and then clipped to +-CEILING independently as
     * the final stage. {@code mono} is not modified. Allocation-free.
     */
    void processStereo(short[] mono, int count, Controls controls, short[] stereo) {
        if (mono == stereo || count < 0 || count > mono.length || stereo.length < 2 * count) {
            throw new IllegalArgumentException("invalid stereo buffers");
        }
        applyControls(controls);
        for (int i = 0, j = 0; i < count; i++, j += 2) {
            float value = shape(mono[i]);
            float left = Math.max(-CEILING, Math.min(CEILING, value * leftGain));
            float right = Math.max(-CEILING, Math.min(CEILING, value * rightGain));
            stereo[j] = (short) Math.round(left * 32767);
            stereo[j + 1] = (short) Math.round(right * 32767);
        }
    }

    private void applyControls(Controls controls) {
        if (previous == controls) return;
        // Clamp every new snapshot: the processor never trusts the caller's ranges.
        low.peak(sampleRate, 250, clampDb(controls.lowDb, -EQ_LIMIT_DB, EQ_LIMIT_DB));
        mid.peak(sampleRate, 1000, clampDb(controls.midDb, -EQ_LIMIT_DB, EQ_LIMIT_DB));
        high.peak(sampleRate, 4000, clampDb(controls.highDb, -EQ_LIMIT_DB, EQ_LIMIT_DB));
        float gainLimit = controls.conservative ? GAIN_MAX_CONSERVATIVE_DB : GAIN_MAX_DB;
        gain = (float) Math.pow(10, clampDb(controls.gainDb, 0f, gainLimit) / 20);
        float balance = clampDb(controls.balanceDb, -BALANCE_LIMIT_DB, BALANCE_LIMIT_DB);
        float trim = effectiveStereoTrimDb(STEREO_TRIM_DB);
        leftGain = attenuation(trim - Math.max(balance, 0f));
        rightGain = attenuation(trim - Math.max(-balance, 0f));
        previous = controls;
    }

    /** High-pass, EQ, gain and compressor for one sample; callers apply the ceiling. */
    private float shape(short sample) {
        float value = sample / 32768f;
        value = high.process(mid.process(low.process(highPass.process(value)))) * gain;
        float magnitude = Math.abs(value);
        float coefficient = magnitude > envelope ? attack : release;
        envelope = coefficient * envelope + (1 - coefficient) * magnitude;
        // Above -18 dBFS, compress at 4:1; the final clip is independent of the envelope.
        float threshold = 0.1259f;
        if (envelope > threshold) {
            value *= (float) Math.pow(envelope / threshold, -0.75);
        }
        return value;
    }

    /** Stereo trim actually applied: clamped to [STEREO_TRIM_MIN_DB, 0]; NaN/Inf become 0. */
    static float effectiveStereoTrimDb(float trimDb) {
        return clampDb(trimDb, STEREO_TRIM_MIN_DB, 0f);
    }

    /** Linear gain for a dB value; anything at or above 0 dB (or NaN) is forced to 1. */
    private static float attenuation(float db) {
        if (!(db < 0f)) return 1f;
        return Math.min(1f, (float) Math.pow(10, db / 20));
    }

    /** Clamps {@code db} to [min, max]; NaN and infinities become 0 dB. Allocation-free. */
    private static float clampDb(float db, float min, float max) {
        if (Float.isNaN(db) || Float.isInfinite(db)) return 0f;
        return Math.max(min, Math.min(max, db));
    }

    private static final class Biquad {
        private double b0, b1, b2, a1, a2, x1, x2, y1, y2;

        void highPass(int rate, double frequency) {
            double w = 2 * Math.PI * frequency / rate;
            double cos = Math.cos(w);
            double alpha = Math.sin(w) / (2 * Math.sqrt(0.5));
            set((1 + cos) / 2, -(1 + cos), (1 + cos) / 2,
                    1 + alpha, -2 * cos, 1 - alpha);
        }

        void peak(int rate, double frequency, double db) {
            double a = Math.pow(10, db / 40);
            double w = 2 * Math.PI * frequency / rate;
            double alpha = Math.sin(w) / 2;
            double cos = Math.cos(w);
            set(1 + alpha * a, -2 * cos, 1 - alpha * a,
                    1 + alpha / a, -2 * cos, 1 - alpha / a);
        }

        private void set(double b0, double b1, double b2, double a0, double a1, double a2) {
            this.b0 = b0 / a0;
            this.b1 = b1 / a0;
            this.b2 = b2 / a0;
            this.a1 = a1 / a0;
            this.a2 = a2 / a0;
        }

        float process(float input) {
            double output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1;
            x1 = input;
            y2 = y1;
            y1 = output;
            return (float) output;
        }
    }
}
