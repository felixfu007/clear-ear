package com.clearear;

/** Stateful mono PCM processor, owned by the audio thread. */
final class AudioProcessor {
    /** Largest makeup gain accepted by {@link #process} in normal mode. */
    static final float GAIN_MAX_DB = 18f;
    /** Largest makeup gain accepted by {@link #process} in conservative mode. */
    static final float GAIN_MAX_CONSERVATIVE_DB = 12f;
    /** Each EQ band is clamped to [-EQ_LIMIT_DB, +EQ_LIMIT_DB]. */
    static final float EQ_LIMIT_DB = 12f;

    /**
     * Immutable control snapshot published by the UI. Values are stored as given;
     * {@link #process} clamps them when applying: gain to [0, GAIN_MAX_DB] (or
     * [0, GAIN_MAX_CONSERVATIVE_DB] when {@link #conservative}), EQ to
     * [-EQ_LIMIT_DB, EQ_LIMIT_DB], and NaN/Inf to 0 dB.
     */
    static final class Controls {
        final float lowDb, midDb, highDb, gainDb;
        final boolean noiseSuppressionTestEnabled;
        /** Conservative mode: makeup gain is capped at GAIN_MAX_CONSERVATIVE_DB. */
        final boolean conservative;

        Controls(float lowDb, float midDb, float highDb, float gainDb) {
            this(lowDb, midDb, highDb, gainDb, false);
        }

        Controls(float lowDb, float midDb, float highDb, float gainDb,
                boolean noiseSuppressionTestEnabled) {
            this(lowDb, midDb, highDb, gainDb, noiseSuppressionTestEnabled, false);
        }

        Controls(float lowDb, float midDb, float highDb, float gainDb,
                boolean noiseSuppressionTestEnabled, boolean conservative) {
            this.lowDb = lowDb;
            this.midDb = midDb;
            this.highDb = highDb;
            this.gainDb = gainDb;
            this.noiseSuppressionTestEnabled = noiseSuppressionTestEnabled;
            this.conservative = conservative;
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

    AudioProcessor(int sampleRate) {
        this.sampleRate = sampleRate;
        highPass.highPass(sampleRate, 100);
        attack = (float) Math.exp(-1.0 / (0.005 * sampleRate));
        release = (float) Math.exp(-1.0 / (0.120 * sampleRate));
    }

    void process(short[] samples, int count, Controls controls) {
        if (previous != controls) {
            // Clamp every new snapshot: the processor never trusts the caller's ranges.
            low.peak(sampleRate, 250, clampDb(controls.lowDb, -EQ_LIMIT_DB, EQ_LIMIT_DB));
            mid.peak(sampleRate, 1000, clampDb(controls.midDb, -EQ_LIMIT_DB, EQ_LIMIT_DB));
            high.peak(sampleRate, 4000, clampDb(controls.highDb, -EQ_LIMIT_DB, EQ_LIMIT_DB));
            float gainLimit = controls.conservative ? GAIN_MAX_CONSERVATIVE_DB : GAIN_MAX_DB;
            gain = (float) Math.pow(10, clampDb(controls.gainDb, 0f, gainLimit) / 20);
            previous = controls;
        }
        for (int i = 0; i < count; i++) {
            float value = samples[i] / 32768f;
            value = high.process(mid.process(low.process(highPass.process(value)))) * gain;
            float magnitude = Math.abs(value);
            float coefficient = magnitude > envelope ? attack : release;
            envelope = coefficient * envelope + (1 - coefficient) * magnitude;
            // Above -18 dBFS, compress at 4:1; the final clip is independent of the envelope.
            float threshold = 0.1259f;
            if (envelope > threshold) {
                value *= (float) Math.pow(envelope / threshold, -0.75);
            }
            value = Math.max(-CEILING, Math.min(CEILING, value));
            samples[i] = (short) Math.round(value * 32767);
        }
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
