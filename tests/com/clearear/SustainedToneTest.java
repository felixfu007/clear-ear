package com.clearear;

import java.util.Arrays;
import java.util.Random;

/**
 * JVM tests for the notice-only sustained tone side chain (backlog #22):
 * SustainedToneMonitor (audio thread) and SustainedToneNotice (rules).
 * Run with the argument "sensitivity" or "stagger" to print those tables instead.
 */
public final class SustainedToneTest {
    private static final int RATE = 48000;
    private static final int BLOCK = 240;
    private static final AudioProcessor.Controls GAIN0 = new AudioProcessor.Controls(0, 0, 0, 0);
    private static final AudioProcessor.Controls GAIN12 = new AudioProcessor.Controls(0, 0, 0, 12);
    private static final AudioProcessor.Controls GAIN18 = new AudioProcessor.Controls(0, 0, 0, 18);
    private static int count;

    /** Microphone signal in [-1, 1]; called once per sample in order. */
    interface Source {
        double at(long n);
    }

    private interface Monitors {
        SustainedToneMonitor create();
    }

    private static Monitors factory = () -> new SustainedToneMonitor(RATE);

    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("sensitivity")) {
            sensitivity();
            return;
        }
        if (args.length > 0 && args[0].equals("stagger")) {
            stagger();
            return;
        }
        testParameters();
        testOutputIsBitIdentical();
        testSteadyTonesStartInTime();
        testClosedLoopHowlsStartInTime();
        testDriftVibratoAndShortMasking();
        testLevelGateAndBalance();
        testGainChangeIsNotAnEnd();
        testEndIsReportedOnce();
        testLongTonePoint();
        testLongToneWithAlarms();
        testAlarmBeepsNeverStart();
        testSpeechMusicAndNoiseNeverStart();
        testKnownExternalTriggers();
        testExceptionSwitchesOffOnlyTheMonitor();
        testNoAllocationAndBoundedWork();
        testNoticeOncePerContinuousSound();
        testNoticeSameSoundInterval();
        testNoticeMinuteInterval();
        testNoticeLimitAndReset();
        testNoticeSharesVisibleCard();
        testNoticeHidesAfterEnd();
        if (count != 21) throw new AssertionError("expected 21 test methods to run, ran " + count);
        System.out.println("SustainedTone tests passed");
    }

    // ---- Harness: the AudioEngine order (processStereo, then the monitor) ----

    private static final class Chain {
        final AudioProcessor processor = new AudioProcessor(RATE);
        final SustainedToneMonitor monitor = factory.create();
        final short[] mic = new short[BLOCK];
        final short[] out = new short[2 * BLOCK];
        long n;
        int starts;
        int ends;
        double firstStart = -1;
        int longStarts;
        double firstLong = -1;
        double lastEnd = -1;
        /** Left output, for closed loops. */
        final short[] history = new short[1 << 14];
        /** Time since which the output peak has stayed above the monitor's level gate. */
        double loudSince = 0;
        /** First time the output peak exceeded the gate (a howl may still pulse with its loop delay). */
        double firstLoud = -1;

        void run(Source source, double seconds, AudioProcessor.Controls controls) {
            long end = n + Math.round(seconds * RATE);
            while (n < end) {
                for (int i = 0; i < BLOCK; i++) mic[i] = pcm(source.at(n + i));
                processor.processStereo(mic, BLOCK, controls, out);
                int peak = 0;
                for (int i = 0; i < BLOCK; i++) {
                    history[(int) ((n + i) & (history.length - 1))] = out[2 * i];
                    peak = Math.max(peak, Math.abs((int) out[2 * i]));
                }
                n += BLOCK;
                if (peak < 1036) loudSince = n / (double) RATE; // -30 dBFS
                else if (firstLoud < 0) firstLoud = n / (double) RATE;
                int changed = monitor.process(mic, out, BLOCK, controls.gainDb, 0);
                if ((changed & SustainedToneMonitor.LONG_CHANGED) != 0
                        && monitor.longState() == SustainedToneMonitor.State.SUSTAINED) {
                    longStarts++;
                    if (firstLong < 0) firstLong = n / (double) RATE;
                }
                if ((changed & SustainedToneMonitor.NOTICE_CHANGED) != 0) {
                    if (monitor.state() == SustainedToneMonitor.State.SUSTAINED) {
                        starts++;
                        if (firstStart < 0) firstStart = n / (double) RATE;
                    } else {
                        ends++;
                        lastEnd = n / (double) RATE;
                    }
                }
            }
        }
    }

    static short pcm(double v) {
        return (short) Math.max(-32768, Math.min(32767, Math.round(v * 32767)));
    }

    static Source tone(double hz, double amplitude) {
        return n -> amplitude * Math.sin(2 * Math.PI * hz * n / RATE);
    }

    static Source gated(Source source, java.util.function.DoublePredicate on) {
        return n -> {
            double v = source.at(n);
            return on.test(n / (double) RATE) ? v : 0;
        };
    }

    static Source plus(Source a, Source b) {
        return n -> a.at(n) + b.at(n);
    }

    static Source noise(double sigma, int seed) {
        Random random = new Random(seed);
        return n -> sigma * random.nextGaussian();
    }

    /** Paul Kellet's pink filter. */
    static Source pink(double scale, int seed) {
        Random r = new Random(seed);
        double[] b = new double[3];
        return n -> {
            double w = r.nextGaussian();
            b[0] = 0.99765 * b[0] + w * 0.0990460;
            b[1] = 0.96300 * b[1] + w * 0.2965164;
            b[2] = 0.57000 * b[2] + w * 1.0526913;
            return scale * (b[0] + b[1] + b[2] + w * 0.1848);
        };
    }

    /** Frequency-modulated tone; the phase is integrated so the sweep is exact. */
    private static Source fm(java.util.function.DoubleUnaryOperator hz, double amplitude) {
        double[] phase = new double[1];
        return n -> {
            phase[0] += 2 * Math.PI * hz.applyAsDouble(n / (double) RATE) / RATE;
            return amplitude * Math.sin(phase[0]);
        };
    }

    /**
     * Connected speech: syllables of 120-350 ms with random vowels (three formants),
     * gliding pitch, a noise consonant between them and a pause every few syllables.
     */
    static Source speech(double pitch, double amplitude, int seed) {
        double[][] vowels = {{730, 1090, 2440}, {270, 2290, 3010}, {300, 870, 2240}, {530, 1840, 2480}, {570, 840, 2410}};
        Random r = new Random(seed);
        double[] s = new double[6]; // phase, syllable length, position, f0 start, f0 end, pause
        double[][] formants = {vowels[0]};
        double[] amps = new double[60];
        return n -> {
            if (s[2] >= s[1]) {
                s[2] = 0;
                s[1] = RATE * (0.12 + 0.23 * r.nextDouble());
                s[3] = s[4] > 0 ? s[4] : pitch;
                s[4] = pitch * (0.8 + 0.4 * r.nextDouble());
                s[5] = r.nextInt(8) == 0 ? 1 : 0;
                formants[0] = vowels[r.nextInt(vowels.length)];
            }
            double x = s[2]++ / s[1];
            double f0 = s[3] + (s[4] - s[3]) * x;
            s[0] += f0 / RATE;
            if (s[5] == 1) return 0;
            if (x < 0.15) return amplitude * 0.1 * r.nextGaussian();
            int harmonics = (int) Math.min(amps.length - 1, 4500 / f0);
            if (n % 48 == 0 || amps[1] == 0) {
                for (int h = 1; h <= harmonics; h++) {
                    double g = 0;
                    for (int k = 0; k < 3; k++) {
                        double d = (h * f0 - formants[0][k]) / (60 + 30 * k);
                        g += Math.pow(0.6, k) / Math.sqrt(1 + d * d);
                    }
                    amps[h] = g;
                }
            }
            double v = 0;
            for (int h = 1; h <= harmonics; h++) v += amps[h] * Math.sin(2 * Math.PI * h * s[0]);
            return amplitude * v * Math.sin(Math.PI * (x - 0.15) / 0.85);
        };
    }

    /** Three-note chords with four harmonics each; changeSeconds = 0 holds one chord. */
    private static Source chords(double changeSeconds, double amplitude) {
        double[][] chords = {{261.6, 329.6, 392.0}, {220.0, 261.6, 329.6}, {349.2, 440.0, 523.3}, {392.0, 493.9, 587.3}};
        return n -> {
            double t = n / (double) RATE;
            int index = changeSeconds == 0 ? 0 : (int) (t / changeSeconds) % chords.length;
            double v = 0;
            for (double f : chords[index]) {
                for (int h = 1; h <= 4; h++) v += Math.sin(2 * Math.PI * f * h * t) / h;
            }
            return amplitude * v / 3;
        };
    }

    /** Single-voice melody, 0.4 s notes a semitone or more apart, slight decay. */
    private static Source melody(double amplitude) {
        int[] steps = {0, 2, 4, 5, 7, 5, 4, 2, 0, 1, 0, 12, 11, 7};
        return n -> {
            double t = n / (double) RATE;
            int i = (int) (t / 0.4);
            double f = 440 * Math.pow(2, steps[i % steps.length] / 12.0);
            double v = Math.sin(2 * Math.PI * f * t) + 0.3 * Math.sin(4 * Math.PI * f * t);
            return amplitude * v * Math.exp(-3 * (t - i * 0.4));
        };
    }

    static boolean t3(double t) {
        double c = t % 4.0;
        return c < 3.0 && c % 1.0 < 0.5;
    }

    static boolean t4(double t) {
        double c = t % 5.8;
        return c < 0.8 && c % 0.2 < 0.1;
    }

    /** Synthetic exponential room tail (direct sound plus 24 random reflections). */
    private static Source room(Source dry, double rt60, int seed) {
        Random r = new Random(seed);
        int taps = 24;
        int[] delay = new int[taps];
        double[] gain = new double[taps];
        double energy = 0;
        for (int i = 0; i < taps; i++) {
            double t = 0.005 + rt60 * 0.8 * r.nextDouble();
            delay[i] = (int) (t * RATE);
            gain[i] = Math.pow(10, -3 * t / rt60) * (r.nextBoolean() ? 1 : -1);
            energy += gain[i] * gain[i];
        }
        double scale = 1 / Math.sqrt(energy); // tail as strong as the direct sound
        double[] line = new double[1 << 17];
        return n -> {
            double x = dry.at(n);
            line[(int) (n & (line.length - 1))] = x;
            double v = x;
            for (int i = 0; i < taps; i++) {
                if (n >= delay[i]) v += scale * gain[i] * line[(int) ((n - delay[i]) & (line.length - 1))];
            }
            return v;
        };
    }

    /**
     * Closed loop: mic = background + g * bandpass(louder output, delayed). The loop gain
     * exceeds 1 by excessDb at the resonance, so the howl builds up and settles by itself.
     */
    private static Chain howl(double hz, double q, double delayMs, double excessDb,
            AudioProcessor.Controls controls, double seconds, Source background) {
        Chain chain = new Chain();
        int delay = (int) (delayMs * RATE / 1000); // >= BLOCK
        double w = 2 * Math.PI * hz / RATE;
        double alpha = Math.sin(w) / (2 * q);
        double a0 = 1 + alpha;
        double b0 = alpha / a0, a1 = -2 * Math.cos(w) / a0, a2 = (1 - alpha) / a0;
        double g = Math.pow(10, (excessDb - controls.gainDb - AudioProcessor.STEREO_TRIM_DB) / 20);
        double[] z = new double[4];
        Source loop = n -> {
            double x = n < delay ? 0 : chain.history[(int) ((n - delay) & (chain.history.length - 1))] / 32768.0;
            double y = b0 * (x - z[1]) - a1 * z[2] - a2 * z[3];
            z[1] = z[0];
            z[0] = x;
            z[3] = z[2];
            z[2] = y;
            return background.at(n) + g * y;
        };
        chain.run(loop, seconds, controls);
        return chain;
    }

    // ---- Monitor ----

    private static void testParameters() {
        require(SustainedToneMonitor.HOLD_SECONDS == 2.5f && SustainedToneMonitor.GAP_SECONDS == 0.3f
                && SustainedToneMonitor.DROP_DB == 10f, "timing follows the task and design spec");
        require(SustainedToneMonitor.HOP * 1000 / RATE == 25 && SustainedToneMonitor.HOP >= BLOCK,
                "at most one FFT per block");
        require(new Chain().monitor.state() == SustainedToneMonitor.State.NONE, "starts clean");
        count++;
    }

    private static void testOutputIsBitIdentical() {
        Source[] sources = {tone(3000, 0.1), speech(140, 0.2, 1), noise(0.3, 2)};
        AudioProcessor plain = new AudioProcessor(RATE);
        AudioProcessor watched = new AudioProcessor(RATE);
        SustainedToneMonitor monitor = new SustainedToneMonitor(RATE);
        short[] mic = new short[BLOCK];
        short[] a = new short[2 * BLOCK];
        short[] b = new short[2 * BLOCK];
        boolean started = false;
        long n = 0;
        for (Source source : sources) {
            for (int block = 0; block < 800; block++) {
                for (int i = 0; i < BLOCK; i++) mic[i] = pcm(source.at(n++));
                AudioProcessor.Controls c = block < 600 ? GAIN18 : GAIN12;
                plain.processStereo(mic, BLOCK, c, a);
                watched.processStereo(mic, BLOCK, c, b);
                monitor.process(mic, b, BLOCK, c.gainDb, 0);
                started |= monitor.state() == SustainedToneMonitor.State.SUSTAINED;
                require(Arrays.equals(a, b), "output must be bit-identical with the monitor");
                for (short v : b) require(Math.abs((int) v) <= 8192, "ceiling");
            }
        }
        require(started, "the comparison must include a reported tone");
        count++;
    }

    private static void requireStart(Chain c, double hz, String label) {
        require(c.starts == 1 && c.firstStart >= 2.5 && c.firstStart <= 3.5,
                label + ": starts " + c.starts + " at " + c.firstStart + " s");
        require(Math.abs(c.monitor.frequencyHz() - hz) <= 0.05 * hz,
                label + ": reported " + c.monitor.frequencyHz() + " Hz");
    }

    private static void testSteadyTonesStartInTime() {
        for (double hz : new double[] {250, 315, 500, 777, 1000, 2000, 3150, 4000, 6000, 8000}) {
            Chain c = new Chain();
            c.run(plus(tone(hz, 0.1), noise(0.001, 3)), 5, GAIN12);
            requireStart(c, hz, "tone " + hz);
        }
        count++;
    }

    private static final double[][] HOWLS = { // Hz, Q, loop delay ms, excess dB
        {300, 30, 20, 6}, {300, 60, 200, 10}, {500, 15, 20, 6}, {1000, 10, 40, 10},
        {3000, 5, 10, 6}, {3000, 15, 200, 12}, {6000, 10, 20, 10}};

    private static void testClosedLoopHowlsStartInTime() {
        for (double[] h : HOWLS) {
            for (AudioProcessor.Controls c : new AudioProcessor.Controls[] {GAIN0, GAIN18}) {
                Chain chain = howl(h[0], h[1], h[2], h[3], c, 12, noise(0.001, 4));
                String label = "howl " + Arrays.toString(h) + " gain " + c.gainDb;
                require(chain.starts == 1 && chain.ends == 0, label + ": starts " + chain.starts + " ends " + chain.ends);
                double after = chain.firstStart - chain.loudSince;
                System.out.printf("  %s: %.2f s after first / %.2f s after last crossing the gate, %d Hz%n", label,
                        chain.firstStart - chain.firstLoud, after, chain.monitor.frequencyHz());
                require(chain.firstStart - chain.firstLoud >= 2.4 && after <= 3.5, label + ": " + after + " s after becoming loud");
            }
        }
        count++;
    }

    private static void testDriftVibratoAndShortMasking() {
        Chain drift = new Chain();
        drift.run(fm(t -> 3000 * (1 + 0.01 * t), 0.1), 4, GAIN12);
        requireStart(drift, 3000, "drift 1 %/s");
        Chain low = new Chain();
        low.run(fm(t -> 400 * (1 - 0.008 * t), 0.1), 4, GAIN12);
        requireStart(low, 400, "low drift");
        Chain vibrato = new Chain();
        vibrato.run(fm(t -> 2000 * (1 + 0.02 * Math.sin(2 * Math.PI * 5 * t)), 0.1), 5, GAIN12);
        requireStart(vibrato, 2000, "vibrato 2 %");
        // 250 ms bursts of louder noise over the tone; the tone itself never drops 10 dB.
        Chain masked = new Chain();
        Source bursts = gated(noise(0.12, 5), t -> t > 0.5 && t % 1.0 < 0.25);
        masked.run(plus(tone(1000, 0.1), bursts), 6, GAIN0);
        requireStart(masked, 1000, "masked for 250 ms");
        // The same burst for 600 ms breaks it: no start while bursts keep coming.
        Chain broken = new Chain();
        broken.run(plus(tone(1000, 0.1), gated(noise(0.2, 6), t -> t % 1.2 < 0.7)), 10, GAIN0);
        require(broken.starts == 0, "masked for 700 ms must not count as one tone");
        count++;
    }

    private static void testLevelGateAndBalance() {
        // -3 dB trim: 0 dB gain, amplitude a gives a - 3 dB at the output.
        Chain quiet = new Chain();
        quiet.run(tone(2000, Math.pow(10, -29 / 20.0)), 6, GAIN0);
        require(quiet.starts == 0, "-32 dBFS output is below the gate");
        Chain loud = new Chain();
        loud.run(tone(2000, Math.pow(10, -25 / 20.0)), 6, GAIN0);
        require(loud.starts == 1, "-28 dBFS output is above the gate");
        for (float balance : new float[] {-12, 12}) {
            Chain c = new Chain();
            c.run(tone(2000, Math.pow(10, -25 / 20.0)), 6,
                    new AudioProcessor.Controls(0, 0, 0, 0, false, false, balance));
            require(c.starts == 1, "the louder ear decides, balance " + balance);
        }
        count++;
    }

    private static void testGainChangeIsNotAnEnd() {
        for (double amplitude : new double[] {0.06, 0.6}) {
            Chain c = new Chain();
            Source s = tone(1500, amplitude);
            c.run(s, 4, GAIN18);
            c.run(s, 3, GAIN0);
            c.run(s, 3, GAIN18);
            c.run(s, 3, new AudioProcessor.Controls(0, 0, 0, Float.NaN));
            require(c.starts == 1 && c.ends == 0, "gain changes: starts " + c.starts + " ends " + c.ends);
        }
        count++;
    }

    private static void testEndIsReportedOnce() {
        Chain c = new Chain();
        Source s = gated(tone(3000, 0.1), t -> t < 4 || (t > 10 && t < 14));
        c.run(s, 9, GAIN12);
        require(c.starts == 1 && c.ends == 1 && c.lastEnd > 4 && c.lastEnd < 4.4, "end at " + c.lastEnd);
        require(c.monitor.state() == SustainedToneMonitor.State.ENDED, "state ENDED");
        c.run(s, 7, GAIN12);
        require(c.starts == 2 && c.ends == 2, "a returning tone is a new start");
        require(new SustainedToneMonitor(RATE).state() == SustainedToneMonitor.State.NONE, "a new run starts clean");
        count++;
    }

    private static void requireNever(Source source, double seconds, AudioProcessor.Controls c, String label) {
        Chain chain = new Chain();
        chain.run(source, seconds, c);
        require(chain.longStarts == 0, label + " (gain " + c.gainDb + ") reached the 5 s point at " + chain.firstLong);
        require(chain.starts == 0, label + " (gain " + c.gainDb + ") started at " + chain.firstStart
                + " s, " + chain.monitor.frequencyHz() + " Hz");
    }

    /** The second, independent time point (M2, report only): 5 s of accumulated tone. */
    private static void testLongTonePoint() {
        Chain steady = new Chain();
        steady.run(tone(3000, 0.1), 12, GAIN12);
        require(steady.longStarts == 1 && steady.firstLong >= 5 && steady.firstLong <= 5.5
                && steady.firstStart < 3, "steady tone: 5 s point at " + steady.firstLong);
        // 200 ms pauses do not restart it and are not counted; the notice does restart.
        Chain shortGaps = new Chain();
        shortGaps.run(gated(tone(3000, 0.1), t -> t % 1.2 < 1.0), 12, GAIN12);
        require(shortGaps.starts == 0 && shortGaps.longStarts == 1 && shortGaps.firstLong > 5.5
                && shortGaps.firstLong < 7, "200 ms gaps: 5 s point at " + shortGaps.firstLong);
        Chain longGaps = new Chain();
        longGaps.run(gated(tone(3000, 0.1), t -> t % 1.5 < 1.0), 20, GAIN12);
        require(longGaps.longStarts == 0, "500 ms gaps restart it");
        // Settable: 1 s notice, 3 s long point.
        SustainedToneMonitor custom = new SustainedToneMonitor(RATE, 1f, 3f, 0.3f, 10f, SustainedToneMonitor.LONG_PAUSE_SECONDS,
                        SustainedToneMonitor.LONG_DROP_DB, 0.65f, -30f, 0.05f);
        short[] mic = new short[BLOCK];
        short[] out = new short[2 * BLOCK];
        double notice = 0;
        double longPoint = 0;
        for (int b = 0; b < 1000; b++) {
            for (int i = 0; i < BLOCK; i++) mic[i] = out[2 * i] = pcm(0.1 * Math.sin(0.3 * (b * BLOCK + i)));
            int changed = custom.process(mic, out, BLOCK, 0, 0);
            if ((changed & SustainedToneMonitor.NOTICE_CHANGED) != 0) notice = b * 0.005;
            if ((changed & SustainedToneMonitor.LONG_CHANGED) != 0) longPoint = b * 0.005;
        }
        require(Math.abs(notice - 1) < 0.1 && Math.abs(longPoint - 3) < 0.1, "settable points");
        count++;
    }

    /** Two alarms at nearly the same frequency (1 % apart), the second one offset by {@code offset} s. */
    private static Source alarmPair(boolean temporal3, double offset) {
        java.util.function.DoublePredicate on = temporal3 ? SustainedToneTest::t3 : SustainedToneTest::t4;
        return plus(gated(tone(3100, 0.1), on), gated(tone(3131, 0.1), t -> t >= offset && on.test(t - offset)));
    }

    private static Chain runAlarm(Source dry, double rt60, AudioProcessor.Controls c) {
        Chain chain = new Chain();
        chain.run(rt60 == 0 ? dry : room(dry, rt60, 33), 24, c);
        return chain;
    }

    /**
     * Temporal alarms, alone or as an offset pair, never add up to 5 s, also with a long room
     * tail and high gain. AutoLowerTest covers many more randomised combinations.
     */
    private static void testLongToneWithAlarms() {
        for (AudioProcessor.Controls c : new AudioProcessor.Controls[] {GAIN0, GAIN18}) {
            for (double rt60 : new double[] {0, 0.8, 2.0}) {
                String label = ", RT60 " + rt60 + ", gain " + c.gainDb;
                require(runAlarm(gated(tone(3100, 0.1), SustainedToneTest::t3), rt60, c).longStarts == 0, "T3" + label);
                require(runAlarm(gated(tone(3100, 0.1), SustainedToneTest::t4), rt60, c).longStarts == 0, "T4" + label);
                require(runAlarm(alarmPair(false, 0.8), rt60, c).longStarts == 0, "two T4" + label);
            }
            for (double offset : new double[] {0.25, 0.5, 2}) {
                require(runAlarm(alarmPair(true, offset), 0, c).longStarts == 0, "two T3, no room, +" + offset);
            }
        }
        // Was a known limit while the pause was measured at the compressed output.
        for (double offset = 0.25; offset < 4; offset += 0.25) {
            require(runAlarm(alarmPair(true, offset), 1.2, GAIN18).longStarts == 0,
                    "two T3 alarms, RT60 1.2 s, +18 dB, offset " + offset);
        }
        count++;
    }

    /** Report only: two T3 alarms over all offsets. */
    private static void stagger() {
        for (AudioProcessor.Controls c : new AudioProcessor.Controls[] {GAIN0, GAIN12, GAIN18}) {
            for (double rt60 : new double[] {0, 0.4, 0.8, 1.2}) {
                StringBuilder reached = new StringBuilder();
                StringBuilder noticed = new StringBuilder();
                for (double offset = 0.25; offset < 4; offset += 0.25) {
                    Chain chain = runAlarm(alarmPair(true, offset), rt60, c);
                    if (chain.longStarts > 0) reached.append(String.format(" +%.2f(%.1fs)", offset, chain.firstLong));
                    if (chain.starts > 0) noticed.append(String.format(" +%.2f", offset));
                }
                System.out.println("two T3, gain " + c.gainDb + ", RT60 " + rt60 + ": 5 s point:" + reached + "; notice:" + noticed);
            }
        }
    }

    private static Source alarm(int kind) {
        Source square = n -> ((long) (n * 520 * 2 / (double) RATE)) % 2 == 0 ? 0.1 : -0.1;
        switch (kind) {
            case 0: return gated(tone(3100, 0.1), SustainedToneTest::t3);
            case 1: return gated(square, SustainedToneTest::t3);
            case 2: return gated(tone(3100, 0.1), SustainedToneTest::t4);
            case 3: return gated(tone(3100, 0.5), SustainedToneTest::t3);
            case 4: return room(gated(tone(3100, 0.1), SustainedToneTest::t3), 0.8, 7);
            default: return room(gated(tone(3100, 0.1), SustainedToneTest::t4), 0.8, 8);
        }
    }

    private static void testAlarmBeepsNeverStart() {
        for (int kind = 0; kind < 6; kind++) {
            requireNever(alarm(kind), 60, GAIN0, "alarm " + kind);
            requireNever(alarm(kind), 60, GAIN18, "alarm " + kind);
        }
        count++;
    }

    private static Source everyday(int kind) {
        switch (kind) {
            case 0: return speech(110, 0.05, 11);
            case 1: return speech(210, 0.05, 12);
            case 2: return speech(300, 0.05, 13);
            case 3: return chords(2, 0.2);
            case 4: return chords(0, 0.2);
            case 5: return melody(0.2);
            case 6: return noise(0.1, 14);
            case 7: return pink(0.05, 15);
            default: return n -> 0;
        }
    }

    private static void testSpeechMusicAndNoiseNeverStart() {
        for (int kind = 0; kind < 9; kind++) {
            requireNever(everyday(kind), 60, GAIN0, "everyday " + kind);
            requireNever(everyday(kind), 60, GAIN18, "everyday " + kind);
        }
        count++;
    }

    /** Expected by design: the monitor cannot tell these from a howl; the text says so. */
    private static void testKnownExternalTriggers() {
        Chain whistle = new Chain();
        whistle.run(fm(t -> 1800 * (1 + 0.01 * Math.sin(2 * Math.PI * 6 * t)), 0.05), 4, GAIN12);
        require(whistle.starts == 1, "a long whistle is reported");
        Chain alarm = new Chain();
        alarm.run(tone(3100, 0.1), 4, GAIN0);
        require(alarm.starts == 1, "a continuous alarm is reported");
        count++;
    }

    private static void testExceptionSwitchesOffOnlyTheMonitor() {
        Chain c = new Chain();
        c.run(tone(3000, 0.1), 4, GAIN12);
        require(c.monitor.process(new short[BLOCK], new short[10], BLOCK, 0, 0) == SustainedToneMonitor.NOTICE_CHANGED, "a failure ends an active tone");
        require(c.monitor.state() == SustainedToneMonitor.State.ENDED, "ENDED after a failure");
        require(c.monitor.takeFailure() instanceof ArrayIndexOutOfBoundsException, "failure kept for the log");
        require(c.monitor.takeFailure() == null, "logged once");
        c.run(tone(3000, 0.1), 4, GAIN12);
        require(c.starts == 1, "stays off for the rest of the run");
        SustainedToneMonitor idle = new SustainedToneMonitor(RATE);
        require(idle.process(null, null, BLOCK, 0, 0) == 0 && idle.takeFailure() != null, "no event without a tone");
        count++;
    }

    private static void testNoAllocationAndBoundedWork() {
        Source s = plus(gated(tone(3000, 0.1), t -> t % 5 < 4), noise(0.01, 20));
        int blocks = 4000;
        short[][] mic = new short[blocks][BLOCK];
        short[][] out = new short[blocks][2 * BLOCK];
        for (int b = 0; b < blocks; b++) {
            for (int i = 0; i < BLOCK; i++) mic[b][i] = out[b][2 * i] = out[b][2 * i + 1] = pcm(s.at((long) b * BLOCK + i));
        }
        SustainedToneMonitor warm = new SustainedToneMonitor(RATE);
        for (int b = 0; b < blocks; b++) warm.process(mic[b], out[b], BLOCK, 0, 0);
        SustainedToneMonitor monitor = new SustainedToneMonitor(RATE);
        com.sun.management.ThreadMXBean bean =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        bean.setThreadAllocatedMemoryEnabled(true);
        bean.getCurrentThreadAllocatedBytes();
        long before = bean.getCurrentThreadAllocatedBytes();
        long overhead = bean.getCurrentThreadAllocatedBytes() - before;
        int changes = 0;
        long cpu = System.nanoTime();
        before = bean.getCurrentThreadAllocatedBytes();
        for (int b = 0; b < blocks; b++) if (monitor.process(mic[b], out[b], BLOCK, 0, 0) != 0) changes++;
        long allocated = bean.getCurrentThreadAllocatedBytes() - before - overhead;
        double micros = (System.nanoTime() - cpu) / 1000.0 / blocks;
        require(changes >= 6, "the measured run includes starts and ends (" + changes + ")");
        require(allocated == 0, "monitor allocated " + allocated + " bytes");
        // Loose on purpose (shared CI machines): 5 % of a 5 ms block on average.
        require(micros < 250, "average " + micros + " us per 5 ms block");
        System.out.printf("  monitor: 0 bytes allocated, average %.1f us per 5 ms block (%.0f us per FFT frame)%n",
                micros, micros * SustainedToneMonitor.HOP / BLOCK);
        count++;
    }

    // ---- Notice rules (design spec section 4) ----

    private static final SustainedToneNotice.Action SHOW = SustainedToneNotice.Action.SHOW;
    private static final SustainedToneNotice.Action HIDE = SustainedToneNotice.Action.HIDE;
    private static final SustainedToneNotice.Action NOTHING = SustainedToneNotice.Action.NONE;

    private static void expect(SustainedToneNotice.Action expected, SustainedToneNotice.Action actual, String label) {
        require(expected == actual, label + ": expected " + expected + ", got " + actual);
    }

    private static void testNoticeOncePerContinuousSound() {
        SustainedToneNotice n = new SustainedToneNotice();
        expect(SHOW, n.onToneStarted(1000, 3000), "first");
        n.onDismissed();
        expect(NOTHING, n.poll(3_600_000), "a sound that never stops is announced once");
        require(n.nextCheckMs(3_600_000) == SustainedToneNotice.NO_CHECK, "nothing to wait for");
        // Short interruptions (absent < 10 s) are still the same sound, even after 5 minutes.
        n.onToneEnded(3_600_000);
        expect(NOTHING, n.onToneStarted(3_612_499, 3100), "absent 9.999 s");
        expect(NOTHING, n.poll(9_000_000), "still the same sound");
        count++;
    }

    private static void testNoticeSameSoundInterval() {
        SustainedToneNotice n = new SustainedToneNotice();
        expect(SHOW, n.onToneStarted(0, 3000), "first");
        n.onToneEnded(5000);
        n.onDismissed();
        expect(NOTHING, n.onToneStarted(17_500, 3190), "ended (10 s), but within 5 minutes");
        require(n.nextCheckMs(17_500) == 282_500, "waits for the 5 minutes");
        expect(NOTHING, n.poll(299_999), "1 ms early");
        expect(SHOW, n.poll(300_000), "still sounding after 5 minutes");
        // Blocked sounds are not queued: gone before the time is up means no notice.
        SustainedToneNotice gone = new SustainedToneNotice();
        gone.onToneStarted(0, 3000);
        gone.onDismissed();
        gone.onToneEnded(5000);
        gone.onToneStarted(100_000, 3000);
        gone.onToneEnded(290_000);
        expect(NOTHING, gone.poll(300_000), "not queued");
        count++;
    }

    private static void testNoticeMinuteInterval() {
        SustainedToneNotice n = new SustainedToneNotice();
        expect(SHOW, n.onToneStarted(0, 1000), "first");
        n.onDismissed();
        n.onToneEnded(1000);
        expect(NOTHING, n.onToneStarted(20_000, 1191), "another sound within 60 s");
        require(n.nextCheckMs(20_000) == 40_000, "waits for the minute");
        expect(NOTHING, n.poll(59_999), "1 ms early");
        expect(SHOW, n.poll(60_000), "another sound after 60 s");
        count++;
    }

    private static void testNoticeLimitAndReset() {
        SustainedToneNotice n = new SustainedToneNotice();
        for (int i = 0; i < 5; i++) {
            require(!n.isLastNotice(), "not the last before " + (i + 1));
            expect(SHOW, n.onToneStarted(i * 60_000, 500 + 200 * i), "notice " + (i + 1));
            n.onToneEnded(i * 60_000 + 1000);
            n.onDismissed();
        }
        require(n.isLastNotice(), "fifth is the last");
        expect(NOTHING, n.onToneStarted(10_000_000, 4000), "sixth");
        require(n.nextCheckMs(10_000_000) == SustainedToneNotice.NO_CHECK, "limit reached");
        n.reset();
        require(!n.isLastNotice() && !n.isVisible(), "reset clears");
        expect(NOTHING, n.poll(10_000_001), "reset forgets the sounding tone");
        expect(SHOW, n.onToneStarted(10_000_002, 500), "a new run starts from zero");
        n.reset();
        require(!n.isVisible() && n.nextCheckMs(10_000_003) == SustainedToneNotice.NO_CHECK, "stop clears a visible notice");
        count++;
    }

    private static void testNoticeSharesVisibleCard() {
        SustainedToneNotice n = new SustainedToneNotice();
        expect(SHOW, n.onToneStarted(0, 1000), "first");
        n.onToneEnded(1000);
        expect(NOTHING, n.onToneStarted(30_000, 3000), "shares the visible notice");
        n.onDismissed();
        expect(NOTHING, n.poll(1_000_000), "the shared sound counts as announced");
        n.onToneEnded(1_000_000);
        for (int i = 0; i < 4; i++) {
            require(!n.isLastNotice(), "the shared sound was not counted");
            expect(SHOW, n.onToneStarted(2_000_000 + i * 60_000, 4000 + 200 * i), "remaining " + i);
            n.onDismissed();
            n.onToneEnded(2_000_000 + i * 60_000 + 1);
        }
        require(n.isLastNotice(), "five in total");
        count++;
    }

    private static void testNoticeHidesAfterEnd() {
        SustainedToneNotice n = new SustainedToneNotice();
        n.onToneStarted(0, 1000);
        expect(NOTHING, n.poll(500_000), "stays while sounding");
        n.onToneEnded(500_000);
        require(n.nextCheckMs(500_000) == 40_000, "10 s to end plus 30 s");
        expect(NOTHING, n.poll(539_999), "1 ms early");
        n.onToneStarted(539_999, 3000);
        expect(NOTHING, n.poll(600_000), "another sound keeps it");
        n.onToneEnded(600_000);
        expect(HIDE, n.poll(640_000), "all sounds ended");
        require(!n.isVisible(), "hidden");
        expect(NOTHING, n.poll(640_001), "hidden once");
        count++;
    }

    // ---- +-25 % sensitivity (report only) ----

    private static void sensitivity() {
        float[] base = {SustainedToneMonitor.HOLD_SECONDS, SustainedToneMonitor.GAP_SECONDS,
            SustainedToneMonitor.DROP_DB, SustainedToneMonitor.MIN_PURITY,
            (float) Math.pow(10, SustainedToneMonitor.MIN_LEVEL_DB / 20), SustainedToneMonitor.FREQUENCY_TOLERANCE};
        String[] names = {"hold", "gap", "drop", "purity", "level", "frequency"};
        for (int p = -1; p < base.length; p++) {
            for (float factor : p < 0 ? new float[] {1f} : new float[] {0.75f, 1.25f}) {
                float[] v = base.clone();
                if (p >= 0) v[p] *= factor;
                factory = () -> new SustainedToneMonitor(RATE, v[0], 2 * v[0], v[1], v[2], SustainedToneMonitor.LONG_PAUSE_SECONDS,
                        SustainedToneMonitor.LONG_DROP_DB, v[3],
                        (float) (20 * Math.log10(v[4])), v[5]);
                StringBuilder missed = new StringBuilder();
                StringBuilder falseStarts = new StringBuilder();
                double latest = 0;
                for (double[] h : HOWLS) {
                    Chain c = howl(h[0], h[1], h[2], h[3], GAIN18, 8, noise(0.001, 4));
                    if (c.starts == 0) missed.append(' ').append((int) h[0]);
                    else latest = Math.max(latest, c.firstStart - c.loudSince);
                }
                Chain vibrato = new Chain();
                vibrato.run(fm(t -> 2000 * (1 + 0.02 * Math.sin(2 * Math.PI * 5 * t)), 0.1), 5, GAIN12);
                if (vibrato.starts == 0) missed.append(" vibrato");
                Chain masked = new Chain();
                masked.run(plus(tone(1000, 0.1), gated(noise(0.12, 5), t -> t > 0.5 && t % 1.0 < 0.25)), 6, GAIN0);
                if (masked.starts == 0) missed.append(" masked");
                for (int k = 0; k < 14; k++) {
                    Chain c = new Chain();
                    c.run(k < 6 ? alarm(k) : everyday(k - 6), 20, GAIN18);
                    if (c.starts > 0) falseStarts.append(k < 6 ? " alarm" + k : " everyday" + (k - 6)).append('x').append(c.starts);
                }
                System.out.printf("%-10s x%.2f latest howl start %.2f s; missed:%s; false:%s%n",
                        p < 0 ? "base" : names[p], factor, latest,
                        missed.length() == 0 ? " none" : missed, falseStarts.length() == 0 ? " none" : falseStarts);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
