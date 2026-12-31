package com.clearear;

import java.util.Random;

/**
 * Randomised scenarios (fixed seeds) for backlog #22 M2, shared by AutoLowerTest and the
 * printed tables: {@code java com.clearear.AutoLowerScenarios alarms|howls cases [firstSeed
 * [families]]}, families being digits of {@link #alarm}.
 */
final class AutoLowerScenarios {
    static final int RATE = 48000;
    static final int BLOCK = 240;
    private static final float[] GAINS = {0, 12, 18};

    /** hold, pause s, drop dB, purity, level dB, frequency tolerance. */
    static final float[] DEFAULTS = {SustainedToneMonitor.LONG_HOLD_SECONDS, SustainedToneMonitor.LONG_PAUSE_SECONDS,
            SustainedToneMonitor.LONG_DROP_DB, SustainedToneMonitor.MIN_PURITY, SustainedToneMonitor.MIN_LEVEL_DB,
            SustainedToneMonitor.FREQUENCY_TOLERANCE, SustainedToneMonitor.GAP_SECONDS};
    private static final String[] NAMES = {"hold", "pause", "drop", "purity", "level", "tolerance", "masking"};

    static SustainedToneMonitor monitor(float[] p) {
        return new SustainedToneMonitor(RATE, SustainedToneMonitor.HOLD_SECONDS, p[0], p[6],
                SustainedToneMonitor.DROP_DB, p[1], p[2], p[3], p[4], p[5]);
    }

    /** One temporal alarm in a room: complex envelope at 1 kHz, 400 random reflections. */
    private static final class Alarm {
        final double[][] re;
        final double[][] im;
        final double[] hz;
        final double amplitude;

        Alarm(Random r, boolean temporal3, double hz, boolean square, double offset, double pace,
                double rt60, double drrDb, double amplitude, int seconds) {
            this.amplitude = amplitude;
            this.hz = square ? new double[] {hz, 3 * hz, 5 * hz, 7 * hz} : new double[] {hz};
            int length = seconds * 1000 + 2;
            re = new double[this.hz.length][length];
            im = new double[this.hz.length][length];
            boolean[] on = new boolean[length];
            for (int i = 0; i < length; i++) {
                double t = i / 1000.0 - offset;
                on[i] = t >= 0 && (temporal3 ? SustainedToneTest.t3(t * pace) : SustainedToneTest.t4(t * pace));
            }
            int taps = rt60 == 0 ? 0 : 400;
            for (int h = 0; h < this.hz.length; h++) {
                double[] gr = new double[taps];
                double[] gi = new double[taps];
                int[] delay = new int[taps];
                double energy = 0;
                for (int k = 0; k < taps; k++) {
                    double t = 0.003 + 1.2 * rt60 * r.nextDouble();
                    delay[k] = (int) (1000 * t);
                    double g = Math.pow(10, -3 * t / rt60);
                    gr[k] = g * r.nextGaussian();
                    gi[k] = g * r.nextGaussian();
                    energy += gr[k] * gr[k] + gi[k] * gi[k];
                }
                double scale = Math.pow(10, -drrDb / 20) / Math.sqrt(Math.max(1e-30, energy)) / (2 * h + 1);
                for (int i = 0; i < length; i++) {
                    double a = on[i] ? 1.0 / (2 * h + 1) : 0;
                    double b = 0;
                    for (int k = 0; k < taps; k++) {
                        if (i >= delay[k] && on[i - delay[k]]) {
                            a += scale * gr[k];
                            b += scale * gi[k];
                        }
                    }
                    re[h][i] = a;
                    im[h][i] = b;
                }
            }
        }

        double at(long n) {
            int i = (int) (n / 48);
            double f = n % 48 / 48.0;
            double v = 0;
            for (int h = 0; h < hz.length; h++) {
                double w = 2 * Math.PI * hz[h] * n / RATE;
                v += (re[h][i] * (1 - f) + re[h][i + 1] * f) * Math.cos(w)
                        - (im[h][i] * (1 - f) + im[h][i + 1] * f) * Math.sin(w);
            }
            return amplitude * v;
        }
    }

    static final int ALARM_SECONDS = 30;

    /**
     * Family 0: one T3, 1: one T4, 2: two T3, 3: two T4, 4: T3 + T4. Rooms RT60 0-2 s,
     * direct-to-reverberant -10..+6 dB, offset 0-4 s in 0.25 s steps, 0-30 Hz apart, on/off
     * times within +-10 % (NFPA 72 tolerance), +-6 dB level difference. Returns the first time
     * each monitor reached its 5 s point, or -1. {@code label} receives a description.
     */
    static double[] alarm(int family, int seed, float[][] settings, String[] label) {
        Random r = new Random(1_000_003L * family + seed);
        float gain = GAINS[r.nextInt(3)];
        double rt60 = r.nextInt(8) == 0 ? 0 : 2 * r.nextDouble();
        double drr = -10 + 16 * r.nextDouble();
        boolean square = r.nextInt(4) == 0;
        double hz = square ? 500 + 40 * r.nextDouble() : 2900 + 500 * r.nextDouble();
        double offset = 0.25 * r.nextInt(17);
        double detune = r.nextInt(6) == 0 ? 0 : 30 * r.nextDouble();
        double amplitude = Math.pow(10, (-45 + 35 * r.nextDouble()) / 20);
        double other = amplitude * Math.pow(10, (-6 + 12 * r.nextDouble()) / 20);
        // Half the pairs run in step (like interconnected units), so the offset stays put.
        double pace = 0.9 + 0.2 * r.nextDouble();
        double pace2 = r.nextBoolean() ? pace : 0.9 + 0.2 * r.nextDouble();
        Alarm a = new Alarm(r, family == 0 || family == 2 || family == 4, hz, square, 0, pace, rt60, drr,
                amplitude, ALARM_SECONDS);
        Alarm b = family < 2 ? null : new Alarm(r, family == 2, hz + detune, square, offset, pace2, rt60, drr,
                other, ALARM_SECONDS);
        SustainedToneTest.Source noise = SustainedToneTest.pink(
                Math.pow(10, (-65 + 20 * r.nextDouble()) / 20) / 3, seed);
        if (label != null) {
            label[0] = String.format("family %d seed %d gain %.0f RT60 %.2f DRR %.0f %s offset %.2f detune %.1f pace %.2f/%.2f level %.0f/%.0f",
                    family, seed, gain, rt60, drr, square ? "520 Hz" : "3 kHz", offset, detune, pace, pace2,
                    20 * Math.log10(amplitude), 20 * Math.log10(other));
        }
        return openLoop(n -> a.at(n) + (b == null ? 0 : b.at(n)) + noise.at(n), gain, ALARM_SECONDS, settings);
    }

    static double[] openLoop(SustainedToneTest.Source source, float gain, int seconds, float[][] settings) {
        AudioProcessor processor = new AudioProcessor(RATE);
        AudioProcessor.Controls controls = new AudioProcessor.Controls(0, 0, 0, gain);
        SustainedToneMonitor[] monitors = new SustainedToneMonitor[settings.length];
        double[] first = new double[settings.length];
        for (int m = 0; m < monitors.length; m++) {
            monitors[m] = monitor(settings[m]);
            first[m] = -1;
        }
        short[] mic = new short[BLOCK];
        short[] out = new short[2 * BLOCK];
        for (long n = 0; n < (long) seconds * RATE; n += BLOCK) {
            for (int i = 0; i < BLOCK; i++) mic[i] = SustainedToneTest.pcm(source.at(n + i));
            processor.processStereo(mic, BLOCK, controls, out);
            for (int m = 0; m < monitors.length; m++) {
                monitors[m].process(mic, out, BLOCK, gain, 0);
                if (first[m] < 0 && monitors[m].longState() == SustainedToneMonitor.State.SUSTAINED) {
                    first[m] = (n + BLOCK) / (double) RATE;
                }
            }
        }
        return first;
    }

    static final class Howl {
        String label;
        /** When the howl became established (within 6 dB of its median level); -1 = none. */
        double onset;
        /** First 5 s point per setting, or -1. */
        double[] first;
        /** Only with lowering: when the gain was 0 dB, and median howl level before / after (dBFS). */
        double loweredAt = -1;
        double before;
        double after;
        double speechDb;
        float gain;
        int peak;
    }

    static final int HOWL_SECONDS = 20;

    /**
     * Closed loop: mic = background + g * bandpass(delayed louder output), loop gain above 1 by
     * 3-15 dB at 300 Hz - 6 kHz, Q 10-60, delay 5-300 ms. Two thirds contain connected
     * speech at -55..-25 dBFS RMS at the microphone.
     */
    static Howl howl(int seed, boolean lower, float[][] settings) {
        Random r = new Random(77_000_000L + seed);
        float gain = GAINS[r.nextInt(3)];
        double hz = 300 * Math.pow(20, r.nextDouble());
        double q = 10 * Math.pow(6, r.nextDouble());
        double delayMs = 5 * Math.pow(60, r.nextDouble());
        double excess = 3 + 12 * r.nextDouble();
        double speechDb = seed % 3 == 0 ? -200 : -55 + 30 * r.nextDouble();
        // speech(.., 1, ..) has an RMS of about 0.5 (measured over 30 s).
        SustainedToneTest.Source speech = SustainedToneTest.speech(100 + 150 * r.nextDouble(),
                2 * Math.pow(10, speechDb / 20), seed);
        SustainedToneTest.Source noise = SustainedToneTest.noise(0.0005, seed);
        Howl result = new Howl();
        result.speechDb = speechDb;
        result.gain = gain;
        result.label = String.format("howl seed %d gain %.0f %.0f Hz Q %.0f delay %.0f ms excess %.1f speech %.0f dBFS",
                seed, gain, hz, q, delayMs, excess, speechDb);
        AudioProcessor processor = new AudioProcessor(RATE);
        AudioProcessor.Controls controls = new AudioProcessor.Controls(0, 0, 0, gain);
        AutoLower autoLower = new AutoLower();
        SustainedToneMonitor[] monitors = new SustainedToneMonitor[settings.length];
        result.first = new double[settings.length];
        for (int m = 0; m < monitors.length; m++) {
            monitors[m] = monitor(settings[m]);
            result.first[m] = -1;
        }
        int delay = Math.max(BLOCK, (int) (delayMs * RATE / 1000));
        double w = 2 * Math.PI * hz / RATE;
        double alpha = Math.sin(w) / (2 * q);
        double a0 = 1 + alpha, b0 = alpha / a0, a1 = -2 * Math.cos(w) / a0, a2 = (1 - alpha) / a0;
        double g = Math.pow(10, (excess - gain - AudioProcessor.STEREO_TRIM_DB) / 20);
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        double[] history = new double[1 << 14];
        short[] mic = new short[BLOCK];
        short[] out = new short[2 * BLOCK];
        int windows = HOWL_SECONDS * 10; // 100 ms RMS of the loop component
        double[] level = new double[windows];
        for (int b = 0; b < windows * 20; b++) {
            long n = (long) b * BLOCK;
            for (int i = 0; i < BLOCK; i++) {
                double x = n + i < delay ? 0 : history[(int) ((n + i - delay) & (history.length - 1))];
                double y = b0 * (x - x2) - a1 * y1 - a2 * y2;
                x2 = x1;
                x1 = x;
                y2 = y1;
                y1 = y;
                level[b / 20] += g * y * g * y / (20 * BLOCK);
                mic[i] = SustainedToneTest.pcm(speech.at(n + i) + noise.at(n + i) + g * y);
            }
            processor.processStereo(mic, BLOCK, controls, out);
            for (int i = 0; i < BLOCK; i++) {
                history[(int) ((n + i) & (history.length - 1))] = out[2 * i] / 32768.0;
                result.peak = Math.max(result.peak, Math.abs((int) out[2 * i]));
            }
            double now = (n + BLOCK) / (double) RATE;
            for (int m = 0; m < monitors.length; m++) {
                int changed = monitors[m].process(mic, out, BLOCK, gain, processor.autoLoweredDb());
                if (result.first[m] < 0 && monitors[m].longState() == SustainedToneMonitor.State.SUSTAINED) {
                    result.first[m] = now;
                }
                if (lower && m == 0) autoLower.step(processor, monitors[0], changed);
            }
            if (lower && result.loweredAt < 0 && gain > 0 && processor.autoLoweredDb() >= gain - 1e-3) {
                result.loweredAt = now;
            }
        }
        double end = lower && result.first[0] > 0 ? result.first[0] : HOWL_SECONDS;
        result.before = median(level, (int) Math.max(0, 10 * (end - 5)), (int) (10 * end));
        result.after = median(level, windows - 40, windows);
        result.onset = -1;
        for (int k = 0; k < windows && result.onset < 0; k++) {
            if (level[k] >= result.before / 4) result.onset = k / 10.0;
        }
        result.before = 10 * Math.log10(result.before + 1e-12);
        result.after = 10 * Math.log10(result.after + 1e-12);
        return result;
    }

    private static double median(double[] v, int from, int to) {
        double[] part = java.util.Arrays.copyOfRange(v, from, to);
        java.util.Arrays.sort(part);
        return part[part.length / 2];
    }

    private static float[][] variants() {
        float[][] all = new float[1 + 2 * DEFAULTS.length][];
        all[0] = DEFAULTS;
        for (int p = 0; p < DEFAULTS.length; p++) {
            for (int s = 0; s < 2; s++) {
                float[] v = DEFAULTS.clone();
                // Level: +-25 % of the distance to the -12 dBFS ceiling would be 4.5 dB.
                v[p] = p == 4 ? v[p] + (s == 0 ? -4.5f : 4.5f) : v[p] * (s == 0 ? 0.75f : 1.25f);
                all[1 + 2 * p + s] = v;
            }
        }
        return all;
    }

    private static String name(int v) {
        return v == 0 ? "default" : NAMES[(v - 1) / 2] + (v % 2 == 1 ? " -25 %" : " +25 %");
    }

    /** Reports: alarms / howls with the defaults and every parameter +-25 %. */
    public static void main(String[] args) {
        int cases = Integer.parseInt(args[1]);
        int from = args.length > 2 ? Integer.parseInt(args[2]) : 0;
        String families = args.length > 3 ? args[3] : "01234";
        float[][] settings = variants();
        String[] label = new String[1];
        if (args[0].equals("alarms")) {
            for (int family = 0; family < 5; family++) {
                if (families.indexOf('0' + family) < 0) continue;
                int[] hits = new int[settings.length];
                for (int seed = from; seed < from + cases; seed++) {
                    double[] first = alarm(family, seed, settings, label);
                    for (int m = 0; m < first.length; m++) if (first[m] >= 0) hits[m]++;
                    if (first[0] >= 0) System.out.printf("  %.1f s: %s%n", first[0], label[0]);
                }
                StringBuilder line = new StringBuilder("alarm family " + family + ", " + cases + " cases:");
                for (int m = 0; m < hits.length; m++) line.append(' ').append(name(m)).append('=').append(hits[m]).append(';');
                System.out.println(line);
            }
            return;
        }
        // Median howl level against the speech level at the microphone.
        String[] groups = {"no speech", "howl >= 10 dB above speech", "0-10 dB above", "below speech"};
        int[] total = new int[4];
        int zeroGain = 0, lowered = 0, lowLate = 0, barely = 0;
        double maxTime = 0;
        int[][] missed = new int[4][settings.length];
        int[][] late = new int[4][settings.length];
        for (int seed = from; seed < from + cases; seed++) {
            Howl h = howl(seed, false, settings);
            double above = h.before - h.speechDb;
            int group = h.speechDb < -100 ? 0 : above >= 10 ? 1 : above >= 0 ? 2 : 3;
            total[group]++;
            for (int m = 0; m < settings.length; m++) {
                if (h.first[m] < 0) missed[group][m]++;
                else if (h.first[m] - h.onset > 5.5) late[group][m]++;
            }
            if (group < 2) {
                Howl low = howl(seed, true, new float[][] {DEFAULTS});
                if (low.gain == 0) zeroGain++;
                else if (low.loweredAt >= 0) {
                    lowered++;
                    if (low.loweredAt - h.onset > 6.5) lowLate++;
                    if (low.before - low.after < 6) barely++;
                }
                maxTime = Math.max(maxTime, h.first[0] - h.onset);
            }
            if (group > 0 && group < 3 && h.first[0] < 0 || h.first[0] - h.onset > 5.5) {
                System.out.printf("  %s: onset %.1f, level %.0f dBFS, 5 s point %.2f%n", h.label, h.onset, h.before, h.first[0]);
            }
        }
        for (int group = 0; group < 4; group++) {
            System.out.println("howls, " + groups[group] + ", " + total[group] + " cases (missed/later than 5.5 s):");
            StringBuilder line = new StringBuilder(" ");
            for (int m = 0; m < settings.length; m++) {
                line.append(' ').append(name(m)).append('=').append(missed[group][m]).append('/').append(late[group][m]).append(';');
            }
            System.out.println(line);
        }
        System.out.printf("howls without or >= 10 dB above speech: %d lowered (%d at 0 dB later than 6.5 s after onset, "
                + "%d fell by less than 6 dB at the microphone), %d had 0 dB gain; latest 5 s point %.1f s after onset%n",
                lowered, lowLate, barely, zeroGain, maxTime);
    }
}
