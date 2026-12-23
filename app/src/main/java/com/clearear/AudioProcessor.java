package com.clearear;

/**
 * Stateful PCM processor, owned by the audio thread. The DSP chain (high-pass, EQ,
 * gain, compressor) is mono and runs once per sample; {@link #processStereo} then
 * splits it into L/R with attenuation-only trim and balance and clips each channel
 * to the hard ceiling as the very last stage.
 *
 * <p>Backlog #13 step 2 (fade-in and control smoothing):
 * <ul>
 * <li>Every user control change (makeup gain, L/R attenuation, EQ dB) moves the
 *     applied value towards the new target with a one-pole filter: slow when the
 *     result gets louder (tau {@link #SMOOTH_RISE_SECONDS}), fast when it gets quieter
 *     (tau {@link #SMOOTH_FALL_SECONDS}). The applied value always lies between the
 *     previous applied value and the target (no overshoot) and never above the
 *     processor clamp of the current snapshot.</li>
 * <li>{@link #processStereo} multiplies both channels by a raised-cosine fade-in
 *     (0 -> 1 over {@link #FADE_IN_SECONDS}) that starts at 0 for a new processor
 *     and again after {@link #startFadeIn}.</li>
 * <li>Stage order per channel: compressor -> x smoothed channel gain x fade ->
 *     +-CEILING hard clip (still the final stage).</li>
 * </ul>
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
    /** Fade-in length after each confirmed start (raised cosine, 0 -> 1). */
    static final float FADE_IN_SECONDS = 0.75f;
    /** One-pole time constant when a control change makes the output louder. */
    static final float SMOOTH_RISE_SECONDS = 0.050f;
    /** One-pole time constant when a control change makes the output quieter. */
    static final float SMOOTH_FALL_SECONDS = 0.010f;
    /**
     * While an EQ band is moving, its peak coefficients are re-derived from the
     * smoothed dB value every this many samples (0.67 ms at 48 kHz).
     */
    static final int EQ_UPDATE_INTERVAL = 32;
    /** Linear gains closer than this to their target snap to it (about -120 dB). */
    private static final float GAIN_SNAP = 1e-6f;
    /** EQ dB values closer than this to their target snap to it. */
    private static final float EQ_SNAP_DB = 1e-3f;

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
    private final PeakBand low;
    private final PeakBand mid;
    private final PeakBand high;
    private final float attack;
    private final float release;
    /** Per-sample one-pole coefficients: 1 - exp(-1 / (tau * fs)). */
    private final float riseStep;
    private final float fallStep;
    /** Per-EQ-update coefficients: 1 - exp(-EQ_UPDATE_INTERVAL / (tau * fs)). */
    private final float eqRiseStep;
    private final float eqFallStep;
    /** Fade-in length in samples; the fade reaches exactly 1 at this sample index. */
    private final int fadeLength;
    private Controls previous;
    private float envelope;
    /** Makeup gain (linear): target from the snapshot and the smoothed applied value. */
    private float gainTarget = 1f;
    private float gain = 1f;
    /** Linear per-channel gains, always in (0, 1]: targets and smoothed applied values. */
    private float leftTarget = 1f;
    private float rightTarget = 1f;
    private float leftGain = 1f;
    private float rightGain = 1f;
    private boolean eqMoving;
    private int eqCountdown;
    /** Samples already faded since the last (re)start; >= fadeLength means fade done. */
    private int fadePosition;

    AudioProcessor(int sampleRate) {
        this.sampleRate = sampleRate;
        highPass.highPass(sampleRate, 100);
        low = new PeakBand(250);
        mid = new PeakBand(1000);
        high = new PeakBand(4000);
        attack = (float) Math.exp(-1.0 / (0.005 * sampleRate));
        release = (float) Math.exp(-1.0 / (0.120 * sampleRate));
        riseStep = onePoleStep(1, SMOOTH_RISE_SECONDS, sampleRate);
        fallStep = onePoleStep(1, SMOOTH_FALL_SECONDS, sampleRate);
        eqRiseStep = onePoleStep(EQ_UPDATE_INTERVAL, SMOOTH_RISE_SECONDS, sampleRate);
        eqFallStep = onePoleStep(EQ_UPDATE_INTERVAL, SMOOTH_FALL_SECONDS, sampleRate);
        fadeLength = Math.max(1, Math.round(FADE_IN_SECONDS * sampleRate));
        fadePosition = 0; // a new processor always starts silent and fades in
    }

    /**
     * Restarts the fade-in from 0. AudioEngine calls this every time it starts
     * sending processed microphone audio after the routes were confirmed. Filter,
     * compressor and smoothing state are kept.
     */
    void startFadeIn() {
        fadePosition = 0;
    }

    /**
     * Mono processing in place. TEST REFERENCE PATH ONLY: AudioEngine never calls it.
     * It shares the mono chain (including gain/EQ smoothing) with {@link #processStereo}
     * but applies no fade-in and no L/R gains, so the JVM tests can verify the stereo
     * path against it sample-for-sample. Before deleting this method,
     * testStereoWorstCaseStaysUnderMonoAndCeiling must first be rewritten to assert
     * directly that every stereo sample is <= 8192 and that each channel is attenuated
     * by the absolute expected ratio (instead of "no louder than mono").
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
     * only attenuated (smoothed linear gain <= 1), multiplied by the fade-in (in [0, 1])
     * and then clipped to +-CEILING independently as the final stage. {@code mono} is
     * not modified. Allocation-free.
     */
    void processStereo(short[] mono, int count, Controls controls, short[] stereo) {
        if (mono == stereo || count < 0 || count > mono.length || stereo.length < 2 * count) {
            throw new IllegalArgumentException("invalid stereo buffers");
        }
        applyControls(controls);
        for (int i = 0, j = 0; i < count; i++, j += 2) {
            float value = shape(mono[i]);
            float fade = nextFade();
            leftGain = Math.min(1f, approach(leftGain, leftTarget, riseStep, fallStep, GAIN_SNAP));
            rightGain = Math.min(1f, approach(rightGain, rightTarget, riseStep, fallStep, GAIN_SNAP));
            float left = Math.max(-CEILING, Math.min(CEILING, value * (leftGain * fade)));
            float right = Math.max(-CEILING, Math.min(CEILING, value * (rightGain * fade)));
            stereo[j] = (short) Math.round(left * 32767);
            stereo[j + 1] = (short) Math.round(right * 32767);
        }
    }

    private void applyControls(Controls controls) {
        if (previous == controls) return;
        // Clamp every new snapshot: the processor never trusts the caller's ranges.
        low.target = clampDb(controls.lowDb, -EQ_LIMIT_DB, EQ_LIMIT_DB);
        mid.target = clampDb(controls.midDb, -EQ_LIMIT_DB, EQ_LIMIT_DB);
        high.target = clampDb(controls.highDb, -EQ_LIMIT_DB, EQ_LIMIT_DB);
        float gainLimit = controls.conservative ? GAIN_MAX_CONSERVATIVE_DB : GAIN_MAX_DB;
        gainTarget = (float) Math.pow(10, clampDb(controls.gainDb, 0f, gainLimit) / 20);
        float balance = clampDb(controls.balanceDb, -BALANCE_LIMIT_DB, BALANCE_LIMIT_DB);
        float trim = effectiveStereoTrimDb(STEREO_TRIM_DB);
        leftTarget = attenuation(trim - Math.max(balance, 0f));
        rightTarget = attenuation(trim - Math.max(-balance, 0f));
        if (previous == null) {
            // First snapshot: nothing to smooth from (the fade-in covers the start).
            gain = gainTarget;
            leftGain = leftTarget;
            rightGain = rightTarget;
            low.snap();
            mid.snap();
            high.snap();
            eqMoving = false;
        } else {
            // The applied gain may never exceed the cap of the current snapshot, even
            // while smoothing: e.g. turning conservative mode on drops 18 dB to 12 dB
            // at once (only ever quieter). Gain targets never exceed their cap.
            gain = Math.min(gain, (float) Math.pow(10, gainLimit / 20));
            eqMoving = true;
            eqCountdown = 0;
        }
        previous = controls;
    }

    /** High-pass, EQ, gain and compressor for one sample; callers apply the ceiling. */
    private float shape(short sample) {
        if (eqMoving && --eqCountdown <= 0) {
            eqCountdown = EQ_UPDATE_INTERVAL;
            boolean lowMoving = low.step();
            boolean midMoving = mid.step();
            boolean highMoving = high.step();
            eqMoving = lowMoving || midMoving || highMoving;
        }
        gain = approach(gain, gainTarget, riseStep, fallStep, GAIN_SNAP);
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

    /**
     * Raised-cosine fade-in multiplier for the next sample, then advances:
     * 0.5 * (1 - cos(pi * n / N)) for n in [0, N), exactly 1 from n = N on.
     * Always in [0, 1] and non-decreasing (Math.cos is semi-monotonic on [0, pi]).
     */
    private float nextFade() {
        float fade = fadeAt(fadePosition);
        if (fadePosition < fadeLength) fadePosition++;
        return fade;
    }

    /**
     * Single source of the fade curve, shared by {@link #nextFade} (audio path) and
     * {@link #fadeGain} (test view) so the two can never drift apart.
     */
    private float fadeAt(int position) {
        if (position >= fadeLength) return 1f;
        float fade = (float) (0.5 * (1 - Math.cos(Math.PI * position / fadeLength)));
        return Math.max(0f, Math.min(1f, fade));
    }

    /**
     * One one-pole step from {@code actual} towards {@code target}: coefficient
     * {@code rise} when moving up (louder), {@code fall} when moving down. The result
     * always lies in [min(actual, target), max(actual, target)] (explicitly clamped,
     * so float rounding can never overshoot) and snaps to the target once closer than
     * {@code snap}, or when float rounding stalls the step (next == actual; the gap is
     * then below ulp / (2 * step), e.g. about 0.0006 dB at +18 dB with the 50 ms rise).
     * Allocation-free.
     */
    static float approach(float actual, float target, float rise, float fall, float snap) {
        if (actual == target) return target;
        if (target > actual) {
            float next = actual + (target - actual) * rise;
            return (next >= target || next <= actual || target - next < snap) ? target : next;
        }
        float next = actual + (target - actual) * fall;
        return (next <= target || next >= actual || next - target < snap) ? target : next;
    }

    /** 1 - exp(-samples / (tau * fs)): one-pole step for {@code samples} samples. */
    private static float onePoleStep(int samples, float tauSeconds, int rate) {
        return (float) (1 - Math.exp(-samples / (tauSeconds * (double) rate)));
    }

    // Read-only views for the JVM tests (no side effects).
    float fadeGain() {
        return fadeAt(fadePosition);
    }

    float smoothedGain() {
        return gain;
    }

    float smoothedLeftGain() {
        return leftGain;
    }

    float smoothedRightGain() {
        return rightGain;
    }

    /** Applied (smoothed) EQ dB: band 0 = 250 Hz, 1 = 1 kHz, 2 = 4 kHz. */
    float smoothedEqDb(int band) {
        return band == 0 ? low.current : band == 1 ? mid.current : high.current;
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

    /**
     * Peak EQ band whose applied dB ({@link #current}) follows {@link #target} in
     * one-pole steps of EQ_UPDATE_INTERVAL samples; coefficients are re-derived only
     * when {@link #current} changes. Both values always stay within +-EQ_LIMIT_DB
     * because current only moves between its previous value and a clamped target.
     * sin(w) / 2 and cos(w) depend only on the fixed centre frequency, so they are
     * computed once here; a coefficient update only evaluates Math.pow for the gain.
     */
    private final class PeakBand {
        private final Biquad filter = new Biquad();
        /** sin(w) / 2 with w = 2 * pi * frequency / sampleRate (Q = 1). */
        private final double alpha;
        /** cos(w). */
        private final double cos;
        float target;
        float current;

        PeakBand(double frequency) {
            double w = 2 * Math.PI * frequency / sampleRate;
            alpha = Math.sin(w) / 2;
            cos = Math.cos(w);
            filter.peak(alpha, cos, 0);
        }

        void snap() {
            current = target;
            filter.peak(alpha, cos, current);
        }

        /** Advances one EQ update; returns true while still moving. */
        boolean step() {
            if (current == target) return false;
            current = approach(current, target, eqRiseStep, eqFallStep, EQ_SNAP_DB);
            filter.peak(alpha, cos, current);
            return current != target;
        }

        float process(float input) {
            return filter.process(input);
        }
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

        /** RBJ peak with precomputed alpha = sin(w) / 2 and cos = cos(w). */
        void peak(double alpha, double cos, double db) {
            double a = Math.pow(10, db / 40);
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
