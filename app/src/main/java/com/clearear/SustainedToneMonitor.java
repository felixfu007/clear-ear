package com.clearear;

/**
 * Read-only side chain for backlog #22: reports that one narrow-band tone has kept
 * sounding in the output. It never changes the sound itself and cannot tell acoustic feedback
 * from a continuous alarm, a whistle or a kettle; it is not an alarm detector.
 *
 * <p>It analyses the final interleaved stereo output (after compressor, L/R gains,
 * fade-in and the +-0.25 FS clip), because that is what reaches the user's ears. L and R
 * carry the same waveform at different levels, so the sample of larger magnitude is
 * simply the louder ear.
 *
 * <p>Every {@link #HOP} frames the latest {@link #N} are transformed (Hann, real FFT).
 * A frame "matches" when the strongest peak holds {@link #MIN_PURITY} of the band power
 * and is at least {@link #MIN_LEVEL_DB}. Matching frames near one frequency for
 * {@link #HOLD_SECONDS} make {@link #state} SUSTAINED (the notice).
 *
 * <p>A second, independent timer uses the same spectra: {@link #longState} becomes
 * SUSTAINED after {@link #LONG_HOLD_SECONDS} of accumulated tone; {@link AutoLower} acts on
 * it. The two timers differ in how they recognise a pause. The notice restarts at the
 * first {@link #DROP_DB} fall at the output. The long timer restarts when the tone has been
 * {@link #LONG_DROP_DB} down for {@link #LONG_PAUSE_SECONDS} in the MICROPHONE signal: at
 * high gain the compressor holds a decaying room tail up at the output (4:1, so a 10 dB
 * fall becomes 2.5 dB), which made two staggered alarms in a reverberant room look like
 * one continuous tone. The microphone sees the real decay. Dropped time is not counted.
 *
 * <p>Audio thread only. No allocation after construction (except when an internal
 * exception is caught), no locks, no added latency. Work is bounded: at most one FFT per
 * HOP frames, plus one of the microphone while a tone is being followed.
 */
final class SustainedToneMonitor {
    enum State { NONE, SUSTAINED, ENDED }

    /** {@link #process} result bits: which state changed. */
    static final int NOTICE_CHANGED = 1;
    static final int LONG_CHANGED = 2;

    // ---- Decision parameters (all "needs device tuning") ----
    /** How long the tone must last. Longer than nearly all syllables, notes and T3/T4 beeps. */
    static final float HOLD_SECONDS = 2.5f;
    /** Accumulated duration for {@link #longState} (user decision for M2: about 5 s). */
    static final float LONG_HOLD_SECONDS = 5f;
    /**
     * Tolerated masking (speech over the tone, ripple). Also the look-back of the drop test.
     */
    static final float GAP_SECONDS = 0.3f;
    /** A fall by this much within GAP_SECONDS is a real interruption: the tone has ended. */
    static final float DROP_DB = 10f;
    /**
     * Long timer: a pause is a fall by this much at the microphone lasting LONG_PAUSE_SECONDS.
     * Two T3 alarms always leave a pause of about 0.5 s every 4 s. At RT60 2 s (30 dB/s)
     * the tail is 5 dB down after 0.17 s, which leaves 0.33 s. 6 dB let 1 of about 2000
     * simulated alarm scenarios through; a smaller fall delays more howls under speech.
     */
    static final float LONG_DROP_DB = 5f;
    static final float LONG_PAUSE_SECONDS = 0.25f;
    /**
     * Share of the band power in the peak. Above 0.5 nothing else can be as strong;
     * below 0.81, the fundamental's share of a square wave (a fully clipped howl).
     */
    static final float MIN_PURITY = 0.65f;
    /**
     * Peak amplitude in dBFS at the output (ceiling: -12). A howl only settles where the
     * compressor (threshold -18 dBFS mean = -14 dBFS sine peak, -3 dB trim) or a clipper
     * limits it, i.e. at about -17 dBFS or more in the louder ear: 13 dB of margin.
     */
    static final float MIN_LEVEL_DB = -30f;
    /** Allowed deviation from the tone's first frequency; one semitone (5.9 %) is another note. */
    static final float FREQUENCY_TOLERANCE = 0.05f;

    // ---- Analysis grid (fixed, not a tuning knob) ----
    /** 42.7 ms and 23.4 Hz per bin at 48 kHz: resolves the harmonics of a voice. */
    static final int N = 2048;
    /** 25 ms at 48 kHz; a 100 ms pause always contains a whole window. */
    static final int HOP = 1200;
    static final float BAND_LOW_HZ = 200f;
    static final float BAND_HIGH_HZ = 10000f;
    /**
     * Smallest half-width of the peak: Hann main lobe (+-2 bins) plus one bin of drift.
     * Higher up it is half the frequency tolerance (+-2.5 %), because a howl with a long
     * loop delay first alternates between neighbouring modes (tens of Hz apart).
     */
    private static final int LOBE = 3;
    private static final int HALF = N / 2;
    private static final float SILENCE_DB = -200f;
    /** Lobe power of a full-scale sine: 1.5 * (N / 4)^2 for a Hann window. */
    private static final double FULL_SCALE_POWER = 1.5 * (N / 4.0) * (N / 4.0);

    private final double binHz;
    private final int bandLow;
    private final int bandHigh;
    private final int gapFrames;
    private final float minPurity;
    private final float minLevelDb;
    private final float tolerance;
    /** The louder ear of the output, and the microphone over the same frames. */
    private final float[] ring = new float[N];
    private final float[] micRing = new float[N];
    private final float[] window = new float[N];
    /** Packed real FFT: HALF complex points. Twiddles are exp(-2 pi i k / N). */
    private final float[] re = new float[HALF];
    private final float[] im = new float[HALF];
    private final float[] cos = new float[HALF];
    private final float[] sin = new float[HALF];
    private final int[] reverse = new int[HALF];
    private final float[] power = new float[HALF];
    private final Timer notice;
    private final Timer longTone;
    private int ringPos;
    private int hopCount;

    private RuntimeException failure;

    SustainedToneMonitor(int sampleRate) {
        this(sampleRate, HOLD_SECONDS, LONG_HOLD_SECONDS, GAP_SECONDS, DROP_DB, LONG_PAUSE_SECONDS,
                LONG_DROP_DB, MIN_PURITY, MIN_LEVEL_DB, FREQUENCY_TOLERANCE);
    }

    /** All decision parameters settable; the product uses the constants above. */
    SustainedToneMonitor(int sampleRate, float holdSeconds, float longHoldSeconds,
            float gapSeconds, float dropDb, float longPauseSeconds, float longDropDb,
            float minPurity, float minLevelDb, float tolerance) {
        binHz = sampleRate / (double) N;
        bandLow = Math.max(LOBE + 1, (int) Math.ceil(BAND_LOW_HZ / binHz));
        bandHigh = Math.min((int) (HALF / (1 + tolerance)) - 1 - LOBE,
                (int) Math.floor(BAND_HIGH_HZ / binHz));
        gapFrames = Math.max(1, Math.round(gapSeconds * sampleRate / HOP));
        this.minPurity = minPurity;
        this.minLevelDb = minLevelDb;
        this.tolerance = tolerance;
        notice = new Timer(Math.round(holdSeconds * sampleRate / HOP), 1, dropDb);
        longTone = new Timer(Math.round(longHoldSeconds * sampleRate / HOP),
                Math.max(1, Math.round(longPauseSeconds * sampleRate / HOP)), longDropDb);
        for (int i = 0; i < N; i++) window[i] = (float) (0.5 * (1 - Math.cos(2 * Math.PI * i / N)));
        int bits = Integer.numberOfTrailingZeros(HALF);
        for (int k = 0; k < HALF; k++) {
            cos[k] = (float) Math.cos(2 * Math.PI * k / N);
            sin[k] = (float) Math.sin(2 * Math.PI * k / N);
            reverse[k] = Integer.reverse(k) >>> (32 - bits);
        }
    }

    /**
     * Reads {@code frames} microphone samples and the interleaved L,R frames made from
     * them; never writes to either. {@code gainDb} is the user's makeup gain and
     * {@code loweredDb} (>= 0) how far it is automatically lowered right now: they only
     * keep a gain change from looking like the end of the tone. Returns NOTICE_CHANGED
     * and / or LONG_CHANGED, or 0.
     *
     * <p>A RuntimeException never reaches the caller: the monitor switches itself off for
     * the rest of the run (reporting ENDED if a tone was active) and keeps the exception
     * for {@link #takeFailure}. An Error propagates.
     */
    int process(short[] mic, short[] stereo, int frames, float gainDb, float loweredDb) {
        if (ringPos < 0) return 0;
        State noticeBefore = notice.state;
        State longBefore = longTone.state;
        try {
            for (int i = 0, j = 0; i < frames; i++, j += 2) {
                int left = stereo[j];
                int right = stereo[j + 1];
                ring[ringPos] = (Math.abs(left) >= Math.abs(right) ? left : right) / 32768f;
                micRing[ringPos] = mic[i] / 32768f;
                ringPos = (ringPos + 1) & (N - 1);
                if (++hopCount == HOP) {
                    hopCount = 0;
                    analyse(gainDb, loweredDb);
                }
            }
        } catch (RuntimeException e) {
            failure = e;
            ringPos = -1; // off for the rest of the run
            notice.end();
            longTone.end();
        }
        return (notice.state != noticeBefore ? NOTICE_CHANGED : 0)
                | (longTone.state != longBefore ? LONG_CHANGED : 0);
    }

    /** The 2.5 s notice. */
    State state() {
        return notice.state;
    }

    /** The 5 s accumulated tone, see {@link AutoLower}. */
    State longState() {
        return longTone.state;
    }

    /** Starts the 5 s from zero, also for a tone that is still sounding. The notice is unaffected. */
    void restartLong() {
        longTone.anchorHz = 0f;
        longTone.state = State.NONE;
    }

    /** Frequency of the last tone that reached the 5 s point, in Hz. */
    int longFrequencyHz() {
        return longTone.reportedHz;
    }

    /** Frequency of the last noticed tone (its first measured value), in Hz. */
    int frequencyHz() {
        return notice.reportedHz;
    }

    /** The exception that switched the monitor off, once; then null. */
    RuntimeException takeFailure() {
        RuntimeException taken = failure;
        failure = null;
        return taken;
    }

    private void analyse(float userGainDb, float loweredDb) {
        // NaN / infinite counts as 0 dB, as in the processor.
        float gainDb = (Float.isNaN(userGainDb) || Float.isInfinite(userGainDb) ? 0f : userGainDb) - loweredDb;
        spectrum(ring);
        int best = strongest(bandLow, bandHigh);
        float peak = lobe(best);
        double total = 0;
        for (int k = bandLow - LOBE; k <= bandHigh + halfWidth(bandHigh); k++) total += power[k];
        float level = levelDb(peak);
        // The local-maximum test rejects leakage from a hum just outside the band.
        boolean pure = peak >= minPurity * total
                && power[best] >= power[best - 1] && power[best] >= power[best + 1];
        // A tone already followed may be quieter by what the app itself took away.
        boolean follows = pure && level >= minLevelDb - loweredDb;
        boolean starts = pure && level >= minLevelDb;
        float hz = follows ? interpolatedHz(best) : 0f;
        notice.update(starts, follows, hz, level, gainDb);
        if (longTone.anchorHz == 0 && !starts) return;
        // Same analysis of the microphone, for the level of the tone only.
        spectrum(micRing);
        longTone.update(starts, follows, hz, follows ? levelNear(hz) : SILENCE_DB, gainDb);
    }

    /** Follows one tone and counts how long it lasts. */
    private final class Timer {
        final int holdFrames;
        /** Consecutive frames at least dropDb down that end the tone. */
        final int dropFrames;
        final float dropDb;
        /** Level of the tone and makeup gain over the last GAP_SECONDS (dropped frames excluded). */
        final float[] recentLevel = new float[gapFrames];
        final float[] recentGain = new float[gapFrames];
        State state = State.NONE;
        int reportedHz;
        /** First frequency of the followed tone; 0 = none. */
        float anchorHz;
        int counted;
        int droppedRun;
        /** Masked frames not yet made good by matched ones. */
        int missed;

        Timer(int holdFrames, int dropFrames, float dropDb) {
            this.holdFrames = holdFrames;
            this.dropDb = dropDb;
            this.dropFrames = dropFrames;
        }

        /** {@code level} is that of the tone at {@code hz} in the spectrum now in {@link #power}. */
        void update(boolean starts, boolean follows, float hz, float peakLevel, float gainDb) {
            if (anchorHz > 0) {
                boolean match = follows && Math.abs(hz - anchorHz) <= tolerance * anchorHz;
                float level = match ? peakLevel : levelNear(anchorHz);
                // A gain reduction within the look-back explains a fall of up to its own size.
                float explained = Math.max(0f, max(recentGain) - gainDb);
                if (level <= max(recentLevel) - dropDb - explained) {
                    if (++droppedRun < dropFrames) return;
                } else {
                    droppedRun = 0;
                    missed = match ? Math.max(0, missed - 1) : missed + 1;
                    if (missed <= gapFrames) {
                        counted++;
                        remember(level, gainDb);
                        if (state != State.SUSTAINED && match && counted >= holdFrames) {
                            state = State.SUSTAINED;
                            reportedHz = Math.round(anchorHz);
                        }
                        return;
                    }
                }
                end();
            }
            if (starts) {
                anchorHz = hz;
                counted = 0;
                droppedRun = 0;
                missed = 0;
                java.util.Arrays.fill(recentLevel, SILENCE_DB);
                java.util.Arrays.fill(recentGain, SILENCE_DB);
                remember(peakLevel, gainDb);
            }
        }

        void end() {
            anchorHz = 0f;
            if (state == State.SUSTAINED) state = State.ENDED;
        }

        private void remember(float level, float gainDb) {
            int slot = counted % gapFrames;
            recentLevel[slot] = level;
            recentGain[slot] = gainDb;
        }
    }

    /** Strongest level within the frequency tolerance around {@code hz}. */
    private float levelNear(float hz) {
        int from = (int) Math.floor(hz * (1 - tolerance) / binHz);
        int to = (int) Math.ceil(hz * (1 + tolerance) / binHz);
        return levelDb(lobe(strongest(Math.max(bandLow, from), Math.min(bandHigh, to))));
    }

    private static float max(float[] values) {
        float m = values[0];
        for (int i = 1; i < values.length; i++) m = Math.max(m, values[i]);
        return m;
    }

    private int strongest(int from, int to) {
        int best = from;
        for (int k = from + 1; k <= to; k++) if (power[k] > power[best]) best = k;
        return best;
    }

    private int halfWidth(int bin) {
        return Math.max(LOBE, Math.round(bin * tolerance / 2));
    }

    private float lobe(int bin) {
        float sum = 0f;
        int half = halfWidth(bin);
        for (int k = bin - half; k <= bin + half; k++) sum += power[k];
        return sum;
    }

    private static float levelDb(float lobePower) {
        return lobePower <= 0f ? SILENCE_DB
                : (float) Math.max(SILENCE_DB, 10 * Math.log10(lobePower / FULL_SCALE_POWER));
    }

    /** Parabola through the log power of the three bins around the peak. */
    private float interpolatedHz(int k) {
        double a = Math.log(power[k - 1] + 1e-20);
        double b = Math.log(power[k] + 1e-20);
        double c = Math.log(power[k + 1] + 1e-20);
        double curve = a - 2 * b + c;
        double offset = curve < 0 ? 0.5 * (a - c) / curve : 0;
        return (float) ((k + offset) * binHz);
    }

    /** Power spectrum of the latest N samples: one HALF-point complex FFT, then unpacked. */
    private void spectrum(float[] samples) {
        for (int i = 0; i < HALF; i++) {
            int p = (ringPos + 2 * i) & (N - 1);
            int slot = reverse[i];
            re[slot] = samples[p] * window[2 * i];
            im[slot] = samples[(p + 1) & (N - 1)] * window[2 * i + 1];
        }
        for (int size = 2; size <= HALF; size <<= 1) {
            int half = size >> 1;
            int step = N / size;
            for (int start = 0; start < HALF; start += size) {
                for (int a = start, t = 0; a < start + half; a++, t += step) {
                    int b = a + half;
                    float tr = re[b] * cos[t] + im[b] * sin[t];
                    float ti = im[b] * cos[t] - re[b] * sin[t];
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                }
            }
        }
        power[0] = 0f;
        for (int k = 1; k < HALF; k++) {
            int m = HALF - k;
            float er = 0.5f * (re[k] + re[m]);
            float ei = 0.5f * (im[k] - im[m]);
            float or = 0.5f * (im[k] + im[m]);
            float oi = 0.5f * (re[m] - re[k]);
            float xr = er + or * cos[k] + oi * sin[k];
            float xi = ei + oi * cos[k] - or * sin[k];
            power[k] = xr * xr + xi * xi;
        }
    }
}
