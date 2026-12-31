package com.clearear;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/**
 * Long-running closed-loop scan harness for backlog #13 v0.5 (NOT part of CI).
 * Compiles against any AudioProcessor version (v0.3 / v0.4 / v0.5): v0.5-only views are
 * reached by reflection.
 *
 * Usage: java -cp <dir with AudioProcessor + this> com.clearear.FeedbackScan <mode> [policy]
 *   modes: pos (positive matrix), must (JVM must-stop matrix), neg (negative matrix),
 *          old (v0.3 negative scans: decay / fade / end / chime / reverb), trace <spec>
 *   policy (v0.5 only): keep | retract | noacc
 */
public final class FeedbackScan {
    static final int RATE = 48000;
    static final int BLOCK = 240;
    static final double TRIM = Math.pow(10, -3 / 20.0);
    /** -1 = processor default (RETRACT); 0 KEEP, 1 RETRACT, 2 NO_ACCUMULATE (v0.5 only). */
    static int policy = -1;
    /** Frequency memory seconds for v0.5 sweeps (NaN = processor default); mem=<s> or -Dmem=<s> (also for the Review* programs). */
    static float memory = Float.parseFloat(System.getProperty("mem", "NaN"));
    /** First-probe depth dB for candidate 2 (NaN = processor default 12). */
    static float firstProbeDepth = Float.NaN;
    static boolean ALL = Boolean.getBoolean("all");
    /** -Dstride=<k>: only every k-th case of the neg and alarm2 matrices (quick representative subset). */
    static final int STRIDE = Math.max(1, Integer.getInteger("stride", 1));
    /**
     * ">= 6 dB" threshold. The -6 dB steps of the processor (RELEASE stage, gain cap) are
     * exactly 6 dB, so a bare 10^(-6/20) comparison counted them or not depending on float
     * rounding (and on the gain setting). 0.05 dB of tolerance counts them always.
     */
    static final double ATT6 = Math.pow(10, -(6 - 0.05) / 20.0);

    static <T> List<T> subset(List<T> cases) {
        List<T> kept = new ArrayList<>();
        for (int i = 0; i < cases.size(); i += STRIDE) kept.add(cases.get(i));
        return kept;
    }

    static final List<Double> LOUDS = Collections.synchronizedList(new ArrayList<>());
    interface Source {
        double at(long n);
    }

    static final Source SILENT = n -> 0;

    /** Closed loop (same model as AudioProcessorTest.FeedbackLoop) with Q, EQ and exposure. */
    static final class Loop {
        final AudioProcessor p = new AudioProcessor(RATE, true);
        final AudioProcessor.Controls controls;
        final float[] ring;
        final double g;
        static final double[] NOISE = new double[RATE * 185];
        static { java.util.Random r = new java.util.Random(7); for (int i = 0; i < NOISE.length; i++) NOISE[i] = r.nextGaussian() * 3e-4; }
        final double b0, b2, a1, a2;
        double x1, x2, y1, y2;
        // Exposure: band-passed (same Q) left output, block peak.
        double ex1, ex2, ey1, ey2;
        final short[] mic = new short[BLOCK];
        final short[] out = new short[BLOCK * 2];
        int pos;
        long n;
        int maxAbs;
        boolean pathOn = true;
        static final double LOUD = Math.pow(10, -18 / 20.0);
        long loudSamples, loudAtConfirm = -1;
        long exposedSamples;
        long firstExposed = -1;
        long stopAt = -1;
        long lastExposed = -1;
        long firstProbe = -1;
        // Attenuation share (duck < 1, mute < 1 or makeup gain below the snapshot) and C-4 budget.
        long blocks, attenuated, attenuated6, onBlocks, onAttenuated, onAttenuated6, onCapped6, budgetFull;
        java.util.function.LongPredicate onTest;
        float gainLinear = 1f;
        static final Method MUTE_GAIN = find("muteGain");
        static final Method WINDOW = find("feedbackMuteWindowSamples");
        static final long BUDGET_WORST = (9 + 68) * 240L + 480;

        static Method find(String name) {
            try {
                Method m = AudioProcessor.class.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (ReflectiveOperationException e) {
                return null;
            }
        }
        long firstConfirm = -1;
        static final double EXPOSE = Math.pow(10, -30 / 20.0);

        Loop(AudioProcessor.Controls controls, int delay, double excessDb, double q) {
            this(controls, delay, excessDb, q, 3000);
        }

        Loop(AudioProcessor.Controls controls, int delay, double excessDb, double q, double centreHz) {
            this.controls = controls;
            ring = new float[delay];
            double w = 2 * Math.PI * centreHz / RATE;
            double alpha = Math.sin(w) / (2 * q);
            double a0 = 1 + alpha;
            b0 = alpha / a0;
            b2 = -alpha / a0;
            a1 = -2 * Math.cos(w) / a0;
            a2 = (1 - alpha) / a0;
            double cap = controls.conservative ? 12 : 18;
            double processorGain = Math.pow(10, Math.max(0, Math.min(cap, controls.gainDb)) / 20.0);
            g = Math.pow(10, excessDb / 20.0) / (processorGain * TRIM);
            gainLinear = (float) processorGain;
            if (!Float.isNaN(FeedbackScan.firstProbeDepth)) {
                try {
                    Method m = AudioProcessor.class.getDeclaredMethod("setFirstProbeDepthDb", float.class);
                    m.invoke(p, FeedbackScan.firstProbeDepth);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("first-probe depth needs the candidate-2 hook", e);
                }
            }
            if (!Float.isNaN(memory)) {
                try {
                    Method m = AudioProcessor.class.getDeclaredMethod("setFrequencyMemorySeconds", float.class);
                    m.invoke(p, memory);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("memory needs v0.5 with frequency memory", e);
                }
            }
            if (policy >= 0) {
                try {
                    Method m = AudioProcessor.class.getDeclaredMethod("setMuteCancelPolicy", int.class);
                    m.invoke(p, policy);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("policy needs v0.5", e);
                }
            }
        }

        void block(Source source) {
            for (int i = 0; i < BLOCK; i++) {
                double fed = ring[(pos + i) % ring.length];
                double y = b0 * fed + b2 * x2 - a1 * y1 - a2 * y2;
                x2 = x1;
                x1 = fed;
                y2 = y1;
                y1 = y;
                double v = source.at(n + i) + (pathOn ? g * y : 0) + NOISE[(int) n + i];
                mic[i] = (short) Math.max(-32768, Math.min(32767, Math.round(v * 32767)));
            }
            p.processStereo(mic, BLOCK, controls, out);
            double peak = 0;
            for (int i = 0; i < BLOCK; i++) {
                double o = out[2 * i] / 32768.0;
                ring[(pos + i) % ring.length] = (float) o;
                maxAbs = Math.max(maxAbs, Math.max(Math.abs((int) out[2 * i]), Math.abs((int) out[2 * i + 1])));
                double ey = b0 * o + b2 * ex2 - a1 * ey1 - a2 * ey2;
                ex2 = ex1;
                ex1 = o;
                ey2 = ey1;
                ey1 = ey;
                peak = Math.max(peak, Math.abs(ey));
            }
            if (peak > EXPOSE) {
                exposedSamples += BLOCK;
                if (firstExposed < 0) firstExposed = n;
                lastExposed = n;
            }
            if (peak > LOUD) loudSamples += BLOCK;
            pos = (pos + BLOCK) % ring.length;
            n += BLOCK;
            if (stopAt < 0 && p.feedbackStopRequested()) stopAt = n;
            if (firstProbe < 0 && p.feedbackProbeCount() > 0) firstProbe = p.feedbackLastProbeSample();
            // Combined attenuation at the end of the block: duck x mute x (makeup gain / snapshot).
            double factor = p.duckGain() * (p.smoothedGain() / (double) gainLinear);
            try {
                if (MUTE_GAIN != null) factor *= (Float) MUTE_GAIN.invoke(p);
                if (WINDOW != null && (Long) WINDOW.invoke(p) > 3L * RATE - BUDGET_WORST) budgetFull++;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            boolean att = factor < Math.pow(10, -1 / 20.0);
            boolean att6 = factor < ATT6;
            blocks++;
            if (att) attenuated++;
            if (att6) attenuated6++;
            if (onTest != null && onTest.test(n - BLOCK)) {
                onBlocks++;
                if (att) onAttenuated++;
                if (att6) onAttenuated6++;
                if (p.smoothedGain() / (double) gainLinear < ATT6) onCapped6++;
            }
            if (firstConfirm < 0 && (p.feedbackState() == 2 || p.feedbackState() == 4 || p.feedbackStopRequested())) { firstConfirm = n; loudAtConfirm = loudSamples; }
            if (onTest != null) { long g = (long) ((n - BLOCK) / (double) RATE / 5.8), b = (long) (((n - BLOCK) / (double) RATE % 5.8) / 0.2); if (g != grp) { grp = g; hit6 = 0; hit1 = 0; } if (b < 4 && onTest.test(n - BLOCK)) { if (att6) hit6 |= 1 << b; if (att) hit1 |= 1 << b; max6 = Math.max(max6, Integer.bitCount(hit6)); max1 = Math.max(max1, Integer.bitCount(hit1)); } }
        }
        long grp = -1; int hit6, hit1, max6, max1;

        void run(Source s, double seconds) {
            long end = n + Math.round(seconds * RATE);
            while (n < end && !p.feedbackStopRequested()) block(s);
        }
    }

    static Object view(AudioProcessor p, String name) {
        try {
            Method m = AudioProcessor.class.getDeclaredMethod(name);
            m.setAccessible(true);
            return m.invoke(p);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    static AudioProcessor.Controls controls(float gain, float eq) {
        return new AudioProcessor.Controls(eq, eq, eq, gain, false, false, 0);
    }

    // ---------------- positive matrices ----------------

    static final class PosResult {
        String label;
        boolean stopped;
        double stopSeconds = Double.NaN;
        double exposure;
        int cause;
        int events;
        boolean quietAtEnd;
        int verifies;
        int externals;
        int maxAbs;
        double q;
        double confirmMs = Double.NaN;
    }

    static PosResult runPos(float gain, float eq, int delay, double excess, double q, double seconds) {
        Loop loop = new Loop(controls(gain, eq), delay, excess, q);
        loop.run(SILENT, seconds);
        PosResult r = new PosResult();
        r.label = String.format(Locale.ROOT, "Q%.0f gain %.0f EQ %.0f loop %d ms X %.0f", q, gain, eq,
                delay * 1000 / RATE, excess);
        r.stopped = loop.p.feedbackStopRequested();
        r.stopSeconds = r.stopped ? loop.stopAt / (double) RATE : Double.NaN;
        r.exposure = loop.exposedSamples / (double) RATE;
        r.cause = loop.p.feedbackStopCause();
        r.events = loop.p.feedbackEventCount();
        LOUDS.add((loop.loudAtConfirm < 0 ? loop.loudSamples : loop.loudAtConfirm) / (double) RATE);
        r.quietAtEnd = r.stopped || loop.n - loop.lastExposed > RATE;
        Object v = view(loop.p, "feedbackVerifyCount");
        r.verifies = v == null ? -1 : (Integer) v;
        Object e = view(loop.p, "feedbackVerifyExternalCount");
        r.externals = e == null ? -1 : (Integer) e;
        r.maxAbs = loop.maxAbs;
        r.q = q;
        if (loop.firstConfirm >= 0 && loop.firstProbe >= 0) r.confirmMs = (loop.firstConfirm - loop.firstProbe) * 1000.0 / RATE;
        return r;
    }

    static void report(String title, List<PosResult> results) {
        int stops = 0, quiet = 0, unresolved = 0, over = 0;
        List<Double> exposure = new ArrayList<>();
        List<Double> stopTimes = new ArrayList<>();
        for (PosResult r : results) {
            if (r.stopped) {
                stops++;
                stopTimes.add(r.stopSeconds);
            } else if (r.quietAtEnd) {
                quiet++;
            } else {
                unresolved++;
            }
            if (r.maxAbs > 8192) over++;
            exposure.add(r.exposure);
        }
        System.out.printf(Locale.ROOT, "%s: n=%d stop=%d quiet(no stop, howl gone)=%d UNRESOLVED=%d ceiling>8192=%d%n",
                title, results.size(), stops, quiet, unresolved, over);
        System.out.printf(Locale.ROOT, "  exposure s (output band > -30 dBFS): median %.2f p90 %.2f max %.2f%n",
                pct(exposure, 50), pct(exposure, 90), pct(exposure, 100));
        for (double qq : new double[] {5, 15}) {
            List<Double> c = new ArrayList<>();
            int none = 0;
            for (PosResult r : results) if (r.q == qq) { if (Double.isNaN(r.confirmMs)) none++; else c.add(r.confirmMs); }
            System.out.printf(Locale.ROOT, "  first confirmation Q%.0f (ms after first probe): median %.0f p90 %.0f max %.0f, never confirmed %d%n", qq, pct(c, 50), pct(c, 90), pct(c, 100), none);
        }
        if (!stopTimes.isEmpty()) {
            System.out.printf(Locale.ROOT, "  stop time s: median %.2f p90 %.2f max %.2f%n",
                    pct(stopTimes, 50), pct(stopTimes, 90), pct(stopTimes, 100));
        }
        for (PosResult r : results) if (Double.isNaN(r.confirmMs)) System.out.println("  never confirmed: " + r.label + (r.stopped ? " (stopped)" : r.quietAtEnd ? " (quiet)" : " (UNRESOLVED)"));
        for (PosResult r : results) {
            if (ALL || !r.quietAtEnd || (r.exposure > 3)) {
                System.out.printf(Locale.ROOT, "  %s: %s stop=%s t=%.2f exp=%.2f cause=%d events=%d verif=%d ext=%d conf=%.0fms%n",
                        r.quietAtEnd ? "slow" : "UNRESOLVED", r.label, r.stopped, r.stopSeconds, r.exposure,
                        r.cause, r.events, r.verifies, r.externals, r.confirmMs);
            }
        }
    }

    static double pct(List<Double> values, double p) {
        if (values.isEmpty()) return Double.NaN;
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int i = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, i)));
    }

    static void positive(double seconds) {
        List<Object[]> cases = new ArrayList<>();
        for (double q : new double[] {5, 15}) {
            for (int ms : new int[] {5, 10, 20, 30, 100, 200, 250}) {
                for (double x : new double[] {2, 4, 8, 16, 24}) {
                    for (float gain : new float[] {0, 12, 18}) {
                        for (float eq : new float[] {0, 12}) {
                            cases.add(new Object[] {gain, eq, ms * RATE / 1000, x, q});
                        }
                    }
                }
            }
        }
        List<PosResult> results = Collections.synchronizedList(new ArrayList<>());
        IntStream.range(0, cases.size()).parallel().forEach(i -> {
            Object[] c = cases.get(i);
            results.add(runPos((Float) c[0], (Float) c[1], (Integer) c[2], (Double) c[3], (Double) c[4], seconds));
        });
        results.sort((a, b) -> a.label.compareTo(b.label));
        report("positive Q5+Q15 x 7 loops x X 2..24 x gain 0/12/18 x EQ 0/12, " + seconds + " s", results);
    }

    /** The JVM must-stop matrix: saturated / growing, gain 0/18, EQ 0/12, loops 5/100/200 ms. */
    static void mustStop(double seconds) {
        List<Object[]> cases = new ArrayList<>();
        for (double q : new double[] {5, 15}) {
            for (int ms : new int[] {5, 100, 200}) {
                for (double x : new double[] {6, 12, 18, 24}) {
                    for (float gain : new float[] {0, 18}) {
                        for (float eq : new float[] {0, 12}) {
                            cases.add(new Object[] {gain, eq, ms * RATE / 1000, x, q});
                        }
                    }
                }
            }
        }
        List<PosResult> results = Collections.synchronizedList(new ArrayList<>());
        IntStream.range(0, cases.size()).parallel().forEach(i -> {
            Object[] c = cases.get(i);
            results.add(runPos((Float) c[0], (Float) c[1], (Integer) c[2], (Double) c[3], (Double) c[4], seconds));
        });
        results.sort((a, b) -> a.label.compareTo(b.label));
        report("must-stop Q5/Q15 x loop 5/100/200 x X 6/12/18/24 x gain 0/18 x EQ 0/12, " + seconds + " s", results);
        for (PosResult r : results) {
            if (!r.stopped) System.out.println("  NOT STOPPED: " + r.label + " events " + r.events + " exp " + r.exposure);
        }
    }

    // ---------------- negative matrices ----------------

    static double sine(double f, long n) {
        return Math.sin(2 * Math.PI * f * n / RATE);
    }

    static final class NegCase {
        final String family;
        final String label;
        final Source source;
        final float gain;

        NegCase(String family, String label, Source source, float gain) {
            this.family = family;
            this.label = label;
            this.source = source;
            this.gain = gain;
        }
    }

    static List<NegCase> negativeCases() {
        List<NegCase> cases = new ArrayList<>();
        double[] rates = {10, 12, 14, 16, 18, 20, 22, 24};
        double[] depths = {12, 18, 24, 30, 40, 50, 60};
        double[] freqs = {1000, 2000, 3100};
        for (int sq = 0; sq < 2; sq++) {
            for (double rate : rates) {
                for (double depth : depths) {
                    for (double f : freqs) {
                        for (float gain : new float[] {0, 12, 18}) {
                            final boolean square = sq == 1;
                            final double ph = (rate * 7.3 + depth) % 1.0;
                            cases.add(new NegCase(square ? "AM square" : "AM sine",
                                    String.format(Locale.ROOT, "%s %.0f Hz %.0f dB %.0f Hz +%.0f", square ? "sq" : "sin", rate, depth, f, gain),
                                    n -> {
                                        double t = n / (double) RATE;
                                        double s = Math.sin(2 * Math.PI * (rate * t + ph));
                                        double m = square ? (s >= 0 ? 1 : 0) : 0.5 + 0.5 * s;
                                        return 0.1 * Math.pow(10, -depth / 20 * m) * sine(f, n);
                                    }, gain));
                        }
                    }
                }
            }
        }
        // Gated AM alarm: 0.5 s on / 0.5 s off, AM inside.
        for (int sq = 0; sq < 2; sq++) {
            for (double rate : new double[] {10, 14, 18, 24}) {
                for (double depth : new double[] {12, 24, 40, 60}) {
                    for (float gain : new float[] {0, 12, 18}) {
                        final boolean square = sq == 1;
                        cases.add(new NegCase("gated AM",
                                String.format(Locale.ROOT, "gated %s %.0f Hz %.0f dB +%.0f", square ? "sq" : "sin", rate, depth, gain),
                                n -> {
                                    double t = n / (double) RATE;
                                    if (t % 1.0 >= 0.5) return 0;
                                    double s = Math.sin(2 * Math.PI * rate * t);
                                    double m = square ? (s >= 0 ? 1 : 0) : 0.5 + 0.5 * s;
                                    return 0.1 * Math.pow(10, -depth / 20 * m) * sine(3100, n);
                                }, gain));
                    }
                }
            }
        }
        // Linear vibrato (amplitude), 6..24 Hz x index 0.5..1.0.
        for (double rate : new double[] {6, 8, 10, 12, 16, 20, 24}) {
            for (double index : new double[] {0.5, 0.75, 0.9, 1.0}) {
                for (float gain : new float[] {0, 18}) {
                    cases.add(new NegCase("linear vibrato",
                            String.format(Locale.ROOT, "linvib %.0f Hz idx %.2f +%.0f", rate, index, gain),
                            n -> {
                                double t = n / (double) RATE;
                                return 0.1 * (1 - index * (0.5 + 0.5 * Math.sin(2 * Math.PI * rate * t))) * sine(3100, n);
                            }, gain));
                }
            }
        }
        // Trill: Hann notes, 8..24 notes/s, alternating 2 pitches or single pitch.
        for (double rate : new double[] {8, 10, 12, 16, 20, 24}) {
            for (int alt = 0; alt < 2; alt++) {
                for (float gain : new float[] {0, 18}) {
                    final boolean two = alt == 1;
                    cases.add(new NegCase("trill",
                            String.format(Locale.ROOT, "trill %.0f/s %s +%.0f", rate, two ? "2 pitch" : "1 pitch", gain),
                            n -> {
                                double t = n / (double) RATE;
                                double phase = (t * rate) % 1.0;
                                long note = (long) (t * rate);
                                double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * phase);
                                double f = two && (note % 2 == 1) ? 3400 : 3100;
                                return 0.1 * w * sine(f, n);
                            }, gain));
                }
            }
        }
        // Random same-pitch level steps (seeded), 20..300 ms, -34..-8 dBFS.
        for (int seed = 0; seed < 24; seed++) {
            for (float gain : new float[] {0, 18}) {
                final java.util.Random random = new java.util.Random(1000 + seed);
                final double[] level = {0.1};
                final long[] next = {0};
                cases.add(new NegCase("random steps", "steps seed " + seed + " +" + gain, n -> {
                    if (n >= next[0]) {
                        next[0] = n + (long) ((0.02 + random.nextDouble() * 0.28) * RATE);
                        level[0] = Math.pow(10, (-34 + random.nextDouble() * 26) / 20);
                    }
                    return level[0] * sine(3100, n);
                }, gain));
            }
        }
        return cases;
    }

    static void negative(double seconds, String filter) {
        List<NegCase> all = negativeCases();
        if (filter != null) all.removeIf(c -> !c.label.contains(filter) && !c.family.contains(filter));
        List<NegCase> cases = subset(all);
        String[] fam = new String[cases.size()];
        int[][] stats = new int[cases.size()][5];
        float[] finalGain = new float[cases.size()];
        double[] attShare = new double[cases.size()];
        double[] attShare6 = new double[cases.size()];
        AtomicInteger done = new AtomicInteger();
        IntStream.range(0, cases.size()).parallel().forEach(i -> {
            NegCase c = cases.get(i);
            Loop loop = new Loop(controls(c.gain, 0), 480, -100, 5);
            loop.pathOn = false;
            loop.run(c.source, seconds);
            AudioProcessor p = loop.p;
            fam[i] = c.family;
            stats[i][0] = p.feedbackEventCount();
            stats[i][1] = p.feedbackStopRequested() ? 1 : 0;
            Object v = view(p, "feedbackVerifyCount");
            stats[i][2] = v == null ? 0 : (Integer) v;
            Object ms = view(p, "feedbackMutedSamples");
            stats[i][3] = ms == null ? 0 : (int) (((Long) ms) * 1000 / RATE);
            stats[i][4] = loop.maxAbs; if (Boolean.getBoolean("dbg") && p.feedbackEventCount() > 0) System.out.print("CASE " + c.label + " att6 " + 100.0 * loop.attenuated6 / Math.max(1, loop.blocks) + "\n" + field(p, "dbg"));
            attShare[i] = 100.0 * loop.attenuated / Math.max(1, loop.blocks);
            attShare6[i] = 100.0 * loop.attenuated6 / Math.max(1, loop.blocks);
            if (Boolean.getBoolean("cases")) System.out.printf(Locale.ROOT, "  CASE %s: >=6 dB %.1f %%, probes %d, confirmations %d, cap %d, verif %s, ext %s, suppressed %s, state %d%n", c.label, attShare6[i], p.feedbackProbeCount(), p.feedbackEventCount(), p.feedbackGainCapDb(), view(p, "feedbackVerifyCount"), view(p, "feedbackVerifyExternalCount"), view(p, "feedbackMemorySuppressedCount"), p.feedbackState());
            int cap = p.feedbackGainCapDb();
            finalGain[i] = cap < 0 ? c.gain : Math.min(c.gain, cap);
            if (p.feedbackStopRequested()) {
                System.out.printf(Locale.ROOT, "  FALSE STOP: %s cause %d at %.2f s events %d%n", c.label,
                        p.feedbackStopCause(), loop.stopAt / (double) RATE, p.feedbackEventCount());
            }
            done.incrementAndGet();
        });
        java.util.LinkedHashMap<String, int[]> byFamily = new java.util.LinkedHashMap<>();
        java.util.Map<String, List<Double>> gains = new java.util.HashMap<>();
        java.util.Map<String, List<Double>> shares = new java.util.HashMap<>();
        java.util.Map<String, List<Double>> shares6 = new java.util.HashMap<>();
        for (int i = 0; i < cases.size(); i++) {
            int[] agg = byFamily.computeIfAbsent(fam[i], k -> new int[7]);
            agg[0]++;
            agg[1] += stats[i][0] > 0 ? 1 : 0;
            agg[2] += stats[i][0];
            agg[3] += stats[i][1];
            agg[4] += stats[i][2];
            agg[5] = Math.max(agg[5], stats[i][3]);
            agg[6] += stats[i][4] > 8192 ? 1 : 0;
            shares.computeIfAbsent(fam[i], k -> new ArrayList<>()).add(attShare[i]);
            shares6.computeIfAbsent(fam[i], k -> new ArrayList<>()).add(attShare6[i]);
            if (cases.get(i).gain > 0) {
                gains.computeIfAbsent(fam[i], k -> new ArrayList<>()).add((double) (cases.get(i).gain - finalGain[i]));
            }
        }
        System.out.printf(Locale.ROOT, "negative scan %.0f s per case, n=%d%n", seconds, cases.size());
        for (java.util.Map.Entry<String, int[]> e : byFamily.entrySet()) {
            int[] a = e.getValue();
            List<Double> red = gains.getOrDefault(e.getKey(), new ArrayList<>());
            List<Double> sh = shares.get(e.getKey());
            List<Double> sh6 = shares6.get(e.getKey());
            System.out.printf(Locale.ROOT,
                    "  %-15s cases %4d  with false confirmation %4d  confirmations %5d  STOPS %d  verifications %d  max muted %d ms/case  >8192 %d  gain reduction dB (gain>0) median %.0f p90 %.0f max %.0f  time attenuated >=1 dB %% median %.1f p90 %.1f max %.1f, >=6 dB median %.1f p90 %.1f max %.1f%n",
                    e.getKey(), a[0], a[1], a[2], a[3], a[4], a[5], a[6], pct(red, 50), pct(red, 90), pct(red, 100),
                    pct(sh, 50), pct(sh, 90), pct(sh, 100), pct(sh6, 50), pct(sh6, 90), pct(sh6, 100));
        }
    }

    // ---------------- old v0.3 scans (must stay 0) ----------------

    static int oldRuns;
    static int oldBad;

    static void oldCheck(String label, Source s, double seconds, float gain) {
        Loop loop = new Loop(controls(gain, 0), 480, -100, 5);
        loop.pathOn = false;
        loop.run(s, seconds);
        synchronized (FeedbackScan.class) {
            oldRuns++;
            if (loop.p.feedbackEventCount() > 0 || loop.p.feedbackStopRequested() || loop.maxAbs > 8192) {
                oldBad++;
                System.out.println("  OLD-SCAN FAIL: " + label + " events " + loop.p.feedbackEventCount()
                        + " stop " + loop.p.feedbackStopRequested());
                if (Boolean.getBoolean("dbg")) System.out.print(field(loop.p, "dbg"));
            }
        }
    }

    static Source reverberant(java.util.function.DoublePredicate on, double rt60, double drrDb) {
        double perSample = Math.pow(10, -60.0 / 20 / (rt60 * RATE));
        double reverbAmplitude = 0.1 * Math.pow(10, -drrDb / 20);
        double[] envelope = {0};
        long[] last = {-1};
        return n -> {
            boolean active = on.test(n / (double) RATE);
            if (n != last[0]) {
                envelope[0] = active ? 1 - (1 - envelope[0]) * perSample : envelope[0] * perSample;
                last[0] = n;
            }
            return (active ? 0.1 * sine(3100, n) : 0)
                    + reverbAmplitude * envelope[0] * Math.sin(2 * Math.PI * 3100 * n / RATE + 1.3);
        };
    }

    static void old() {
        List<Runnable> jobs = new ArrayList<>();
        for (double rate : new double[] {30, 60, 100, 140, 190, 300, 500}) {
            for (double hold : new double[] {0.03, 0.05, 0.1, 0.2, 0.3}) {
                for (float gain : new float[] {6, 12, 18}) {
                    jobs.add(() -> oldCheck("decay " + rate + " " + hold + " +" + gain, n -> {
                        double t = n / (double) RATE;
                        return 0.1 * (t < hold ? 1 : Math.pow(10, -rate * (t - hold) / 20)) * sine(3100, n);
                    }, 2, gain));
                }
            }
        }
        for (double fade : new double[] {0.01, 0.02, 0.05, 0.1, 0.2, 0.3}) {
            for (double hold : new double[] {0.03, 0.05, 0.1, 0.2}) {
                for (float gain : new float[] {6, 12, 18}) {
                    jobs.add(() -> oldCheck("fade " + fade + " " + hold + " +" + gain, n -> {
                        double t = n / (double) RATE;
                        return 0.1 * (t < hold ? 1 : Math.max(0, 1 - (t - hold) / fade)) * sine(3100, n);
                    }, 2, gain));
                }
            }
        }
        for (float gain : new float[] {6, 12, 18}) {
            for (int offset = 0; offset < 480; offset += 7) {
                final int end = 4800 + offset;
                jobs.add(() -> oldCheck("end " + end + " +" + gain, n -> n < end ? 0.1 * sine(3100, n) : 0, 1, gain));
            }
        }
        for (double rate : new double[] {40, 60}) {
            jobs.add(() -> oldCheck("chime " + rate, n -> 0.1 * Math.pow(10, -rate * ((n / (double) RATE) % 5.0) / 20)
                    * sine(3100, n), 20, 18));
        }
        java.util.function.DoublePredicate[] gates = {
            t -> { double c = t % 4.0; return c < 3.0 && c % 1.0 < 0.5; },
            t -> { double c = t % 5.8; return c < 0.8 && c % 0.2 < 0.1; },
            t -> t % 3.0 < 0.02,
        };
        for (int k = 0; k < 3; k++) {
            final int kk = k;
            for (double rt60 : new double[] {0.2, 0.4, 0.6, 0.8, 1.2}) {
                for (double drr : new double[] {-10, -5, 0, 3, 6, 8, 10, 15, 20}) {
                    for (float gain : new float[] {6, 12, 18}) {
                        jobs.add(() -> oldCheck("reverb " + kk + " " + rt60 + " " + drr + " +" + gain,
                                reverberant(gates[kk], rt60, drr), 9, gain));
                    }
                }
            }
        }
        jobs.parallelStream().forEach(Runnable::run);
        System.out.println("old v0.3 negative scans: runs " + oldRuns + ", confirmations/stops/ceiling failures " + oldBad);
    }

    // ---------------- trace ----------------

    static void trace(float gain, float eq, int ms, double x, double q, double seconds) {
        Loop loop = new Loop(controls(gain, eq), ms * RATE / 1000, x, q);
        int lastState = -1, lastEvents = 0;
        long end = Math.round(seconds * RATE);
        while (loop.n < end && !loop.p.feedbackStopRequested()) {
            loop.block(SILENT);
            int st = loop.p.feedbackState();
            if (st != lastState || loop.p.feedbackEventCount() != lastEvents) {
                System.out.printf(Locale.ROOT, "%7.3f s state %d events %d cap %d duck %.3f mute %s D^ %s verif %s ext %s%n",
                        loop.n / (double) RATE, st, loop.p.feedbackEventCount(), loop.p.feedbackGainCapDb(),
                        loop.p.duckGain(), view(loop.p, "muteGain"), view(loop.p, "feedbackLoopDelayFrames"),
                        view(loop.p, "feedbackVerifyCount"), view(loop.p, "feedbackVerifyExternalCount"));
                lastState = st;
                lastEvents = loop.p.feedbackEventCount();
            }
        }
        System.out.printf(Locale.ROOT, "end %.3f s stop %s cause %d exposure %.2f s%n", loop.n / (double) RATE,
                loop.p.feedbackStopRequested(), loop.p.feedbackStopCause(), loop.exposedSamples / (double) RATE);
    }

    /** C-4 cost: a true howl whose every verification is masked by an external 3 kHz tone. */
    static void masked(double seconds) {
        double[][] cases = {{18, 0, 10, 24, 5}, {18, 12, 10, 12, 5}, {0, 0, 10, 12, 5}, {0, 0, 200, 12, 5}, {18, 12, 100, 18, 15}, {12, 12, 30, 8, 5}};
        for (double[] c : cases) {
            Loop loop = new Loop(controls((float) c[0], (float) c[1]), (int) (c[2] * RATE / 1000), c[3], c[4]);
            boolean[] on = {false};
            Source masker = n -> on[0] ? 0.3 * sine(3000, n) : 0;
            long firstVerify = -1, expAtFirst = 0;
            while (loop.n < seconds * RATE && !loop.p.feedbackStopRequested()) {
                loop.block(masker);
                on[0] = loop.p.feedbackState() == 4;
                if (firstVerify < 0 && on[0]) { firstVerify = loop.n; expAtFirst = loop.exposedSamples; }
            }
            System.out.printf(Locale.ROOT, "masked gain %.0f EQ %.0f loop %.0f ms X %.0f Q%.0f: first verification %.2f s, verifications %s (external %s), exposure %.2f s of %.0f s, exposure after first verification %.2f s, final gain cap %d dB, muted %s ms%n",
                    c[0], c[1], c[2], c[3], c[4], firstVerify / (double) RATE, view(loop.p, "feedbackVerifyCount"), view(loop.p, "feedbackVerifyExternalCount"),
                    loop.exposedSamples / (double) RATE, seconds, (loop.exposedSamples - expAtFirst) / (double) RATE, loop.p.feedbackGainCapDb(), ((Long) view(loop.p, "feedbackMutedSamples")) * 1000 / RATE);
        }
    }

    /** Ducked share of a continuous external 3.1 kHz tone (moderate -40 dBFS and loud -20 dBFS, +12 dB, 30 s). */
    static void duty() {
        for (double amp : new double[] {0.01, 0.1}) {
            Loop loop = new Loop(controls(12, 0), 480, -100, 5);
            loop.pathOn = false;
            long ducked = 0, deep = 0, blocks = 0;
            Source s = n -> amp * sine(3100, n);
            while (loop.n < 30L * RATE) {
                loop.block(s);
                blocks++;
                if (loop.p.duckGain() < 0.99f) ducked++;
                if (loop.p.duckGain() < 0.2511f) deep++;
            }
            System.out.printf(Locale.ROOT, "duty: continuous 3.1 kHz %.0f dBFS at +12 dB, 30 s: ducked %.1f %%, -24 dB %.1f %%, probes %d, events %d, stop %s%n",
                    20 * Math.log10(amp), 100.0 * ducked / blocks, 100.0 * deep / blocks, loop.p.feedbackProbeCount(), loop.p.feedbackEventCount(), loop.p.feedbackStopRequested());
        }
    }

    static Object field(AudioProcessor p, String name) {
        try {
            java.lang.reflect.Field x = AudioProcessor.class.getDeclaredField(name);
            x.setAccessible(true);
            return x.get(p);
        } catch (ReflectiveOperationException e) {
            return "?";
        }
    }

    /**
     * Review round 4 false-stop scan with the verification path of every stop: random
     * level steps (-34..-8 dBFS, 20..300 ms) on 12 rotating pitches (hop s per pitch;
     * 0 = same 3.1 kHz pitch), gain 18 (or as given). v0.5 only (reads private fields).
     */
    static void hop(double hopSeconds, int seeds, float gain, double seconds, int base) {
        AtomicInteger stops = new AtomicInteger(), events = new AtomicInteger(), verifs = new AtomicInteger();
        double[] freqs = {900, 1250, 1600, 2000, 2400, 2850, 3300, 3800, 4300, 4900, 5500, 6200};
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        IntStream.range(0, seeds).parallel().forEach(ci -> {
            java.util.Random r = new java.util.Random(base + ci);
            Loop loop = new Loop(controls(gain, 0), 480, -100, 5);
            loop.pathOn = false;
            double[] level = {0.1};
            long[] next = {0};
            Source s = n -> {
                if (n >= next[0]) {
                    next[0] = n + (long) ((0.02 + r.nextDouble() * 0.28) * RATE);
                    level[0] = Math.pow(10, (-34 + r.nextDouble() * 26) / 20);
                }
                double fr = hopSeconds > 0 ? freqs[(int) (n / (double) RATE / hopSeconds) % freqs.length] : 3100;
                return level[0] * Math.sin(2 * Math.PI * fr * n / RATE);
            };
            StringBuilder path = new StringBuilder();
            boolean wasVerify = false;
            String last = "";
            while (loop.n < seconds * RATE && !loop.p.feedbackStopRequested()) {
                loop.block(s);
                boolean v = loop.p.feedbackState() == 4;
                if (v) {
                    last = String.format(Locale.ROOT, "lag %s seg %s runStart %s phase2 %s afterGone %s",
                            field(loop.p, "verifyLag"), field(loop.p, "verifySegment"), field(loop.p, "verifyRunStart"),
                            field(loop.p, "verifyPhase2"), field(loop.p, "verifyAfterGone"));
                }
                if (wasVerify && !v && !loop.p.feedbackStopRequested()) {
                    path.append(String.format(Locale.ROOT, "[%.1fs %s -> %s] ", loop.n / (double) RATE, last,
                            ((Integer) field(loop.p, "armedBin")) >= 0 ? "GONE/armed" : "EXTERNAL"));
                }
                wasVerify = v;
            }
            events.addAndGet(loop.p.feedbackEventCount());
            verifs.addAndGet((Integer) view(loop.p, "feedbackVerifyCount"));
            if (loop.p.feedbackStopRequested()) {
                stops.incrementAndGet();
                lines.add(String.format(Locale.ROOT, "  STOP seed %d at %.2f s cause %d events %d D^conf %s last verification {%s} earlier %s",
                        base + ci, loop.stopAt / (double) RATE, loop.p.feedbackStopCause(), loop.p.feedbackEventCount(),
                        view(loop.p, "feedbackLoopDelayFrames"), last, path));
            }
        });
        Collections.sort(lines);
        lines.forEach(System.out::println);
        System.out.printf(Locale.ROOT, "hop %.1f s gain %.0f: %d seeds x %.0f s: stops %d, confirmations %d, verifications %d%n",
                hopSeconds, gain, seeds, seconds, stops.get(), events.get(), verifs.get());
    }

    /**
     * Advisor (2026-12-24) alarm corpus: T3 (0.5 s on / 0.5 s off x3, 1.5 s off) as a 3 kHz
     * sine and as a 520 Hz square, T4 CO (100 ms on / off x4, about 5 s off) as 3.1 kHz,
     * -20 dBFS, gain 0/12/18, 120 s. Reports stops, the share of alarm-on time under any
     * attenuation (duck x mute x makeup-gain ratio below -1 dB, and below -6 dB; advisor target <= 10 %) and the share of time
     * the C-4 budget is too full for one more short verification.
     */
    static void alarm(double seconds) {
        String[] names = {"T3 3 kHz sine", "T3 520 Hz square", "T4 3.1 kHz sine"};
        java.util.function.DoublePredicate t3 = t -> { double c = t % 4.0; return c < 3.0 && c % 1.0 < 0.5; };
        java.util.function.DoublePredicate t4 = t -> { double c = t % 5.8; return c < 0.8 && c % 0.2 < 0.1; };
        for (int k = 0; k < 3; k++) {
            for (float gain : new float[] {0, 12, 18}) {
                final int kk = k;
                java.util.function.DoublePredicate on = k == 2 ? t4 : t3;
                Source s = n -> {
                    double t = n / (double) RATE;
                    if (!on.test(t)) return 0;
                    if (kk == 1) return ((long) (n * 520 * 2 / (double) RATE)) % 2 == 0 ? 0.1 : -0.1;
                    return 0.1 * sine(kk == 0 ? 3000 : 3100, n);
                };
                Loop loop = new Loop(controls(gain, 0), 480, -100, 5);
                loop.pathOn = false;
                loop.onTest = n -> on.test(n / (double) RATE);
                loop.run(s, seconds);
                if (k == 2) System.out.printf("T4 group +%.0f: max beeps per group of 4 with >=6 dB %d, >=1 dB %d; probes %d pulses %s%n", gain, loop.max6, loop.max1, loop.p.feedbackProbeCount(), field(loop.p, "pulsesTotal"));
                System.out.printf(Locale.ROOT, "alarm %-17s +%2.0f dB %3.0f s: stop %s, probes %d, confirmations %d, verifications %s, muted %s ms, attenuated >=1 dB %.1f %% (>=6 dB %.1f %%) of alarm-on time, overall %.1f %%, budget too full %.1f %% of time%n",
                        names[k], gain, seconds, loop.p.feedbackStopRequested(), loop.p.feedbackProbeCount(), loop.p.feedbackEventCount(),
                        view(loop.p, "feedbackVerifyCount"), ((Long) view(loop.p, "feedbackMutedSamples")) * 1000 / RATE,
                        100.0 * loop.onAttenuated / Math.max(1, loop.onBlocks), 100.0 * loop.onAttenuated6 / Math.max(1, loop.onBlocks),
                        100.0 * loop.attenuated / Math.max(1, loop.blocks),
                        100.0 * loop.budgetFull / Math.max(1, loop.blocks));
            }
        }
    }

    /**
     * Section 0.5.4 (lead 2026-12-24): two smoke alarms of the same type (interconnected),
     * T3 pattern, carriers 3100 Hz and 3100 + delta Hz (delta 5..30 Hz: a deep beat inside
     * one detector bin). Synchronous (gating offset 0 / +-20 ms, carrier phase 0 / 90 deg)
     * and asynchronous (gating offset 0.25 / 0.5 / 1.0 / 2.0 s); second alarm 0 or -6 dB;
     * gain 0 / 12 / 18. No acoustic path. Reports stops, false confirmations and the share of alarm-on time
     * (either alarm sounding) under >= 6 dB attenuation (target <= 10 % per case).
     */
    static void alarm2(double seconds) {
        java.util.function.DoublePredicate t3 = t -> { if (t < 0) return false; double c = t % 4.0; return c < 3.0 && c % 1.0 < 0.5; };
        List<Object[]> matrix = new ArrayList<>();
        for (double delta : new double[] {5, 10, 15, 20, 30})
            for (double ratioDb : new double[] {0, -6})
                for (float gain : new float[] {0, 12, 18}) {
                    for (double offset : new double[] {0, 0.02, -0.02})
                        for (double phase : new double[] {0, 90}) matrix.add(new Object[] {delta, ratioDb, gain, offset, phase, "sync"});
                    for (double offset : new double[] {0.25, 0.5, 1.0, 2.0}) matrix.add(new Object[] {delta, ratioDb, gain, offset, 0.0, "async"});
                }
        List<Object[]> cases = subset(matrix);
        String[] lines = new String[cases.size()];
        double[] share = new double[cases.size()];
        double[] share1 = new double[cases.size()];
        double[] capped = new double[cases.size()];
        boolean[] stopped = new boolean[cases.size()];
        int[] confirmations = new int[cases.size()];
        IntStream.range(0, cases.size()).parallel().forEach(i -> {
            Object[] c = cases.get(i);
            double delta = (Double) c[0], ratio = Math.pow(10, (Double) c[1] / 20), offset = (Double) c[3];
            double phase = Math.toRadians((Double) c[4]);
            float gain = (Float) c[2];
            Source s = n -> {
                double t = n / (double) RATE;
                double v = 0;
                if (t3.test(t)) v += 0.1 * Math.sin(2 * Math.PI * 3100 * t);
                if (t3.test(t - offset)) v += 0.1 * ratio * Math.sin(2 * Math.PI * (3100 + delta) * t + phase);
                return v;
            };
            Loop loop = new Loop(controls(gain, 0), 480, -100, 5);
            loop.pathOn = false;
            loop.onTest = n -> t3.test(n / (double) RATE) || t3.test(n / (double) RATE - offset);
            loop.run(s, seconds);
            share[i] = 100.0 * loop.onAttenuated6 / Math.max(1, loop.onBlocks);
            share1[i] = 100.0 * loop.onAttenuated / Math.max(1, loop.onBlocks);
            capped[i] = 100.0 * loop.onCapped6 / Math.max(1, loop.onBlocks);
            stopped[i] = loop.p.feedbackStopRequested();
            confirmations[i] = loop.p.feedbackEventCount();
            lines[i] = String.format(Locale.ROOT, "  %s delta %2.0f Hz B %+.0f dB offset %+.2f s phase %2.0f +%2.0f: >=6 dB %.1f %% (>=1 dB %.1f %%) of alarm-on time, probes %d, confirmations %d, verifications %s, stop %s, suppressed %s, pulses " + field(loop.p, "pulsesTotal") + "",
                    c[5], delta, c[1], offset, c[4], gain, share[i], 100.0 * loop.onAttenuated / Math.max(1, loop.onBlocks),
                    loop.p.feedbackProbeCount(), confirmations[i], view(loop.p, "feedbackVerifyCount"), stopped[i],
                    view(loop.p, "feedbackMemorySuppressedCount"));
            if (confirmations[i] > 0 && Boolean.getBoolean("dbg")) System.out.print(lines[i] + "\n" + field(loop.p, "dbg"));
        });
        for (int i = 0; i < cases.size(); i++) if (ALL || Boolean.getBoolean("cases") || stopped[i]) System.out.println(lines[i]);
        alarm2Summary("sync", cases, share, share1, capped, stopped, confirmations, seconds);
        alarm2Summary("async", cases, share, share1, capped, stopped, confirmations, seconds);
        alarm2Summary("all", cases, share, share1, capped, stopped, confirmations, seconds);
    }

    static void alarm2Summary(String group, List<Object[]> cases, double[] share, double[] share1, double[] capped,
            boolean[] stopped, int[] confirmations, double seconds) {
        int n = 0, over = 0, stops = 0, conf = 0, confTotal = 0;
        List<Double> six = new ArrayList<>(), one = new ArrayList<>(), cap = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            if (!group.equals("all") && !group.equals(cases.get(i)[5])) continue;
            n++;
            if (share[i] > 10) over++;
            if (stopped[i]) stops++;
            if (confirmations[i] > 0) conf++;
            confTotal += confirmations[i];
            six.add(share[i]);
            one.add(share1[i]);
            cap.add(capped[i]);
        }
        System.out.printf(Locale.ROOT, "two detuned T3 %-5s (%d cases x %.0f s): STOPS %d, cases with false confirmation %d (confirmations %d); alarm-on time >=1 dB median %.1f p90 %.1f max %.1f %%; >=6 dB median %.1f p90 %.1f max %.1f %% (gain cap alone max %.1f %%), cases > 10 %%: %d%n",
                group, n, seconds, stops, conf, confTotal, pct(one, 50), pct(one, 90), pct(one, 100),
                pct(six, 50), pct(six, 90), pct(six, 100), pct(cap, 100), over);
    }

    /**
     * Candidate-1 worst case (lead 2026-12-24, item d): a T3 alarm at 3 kHz plays for 8 s
     * with no acoustic path (judged external, remembered), then stops while a 3 kHz howl
     * path opens. Reports, after the switch, time to the first confirmation, to the stop
     * and the exposure within 30 s.
     */
    static void alarmHowl() {
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        List<Double> confirm = Collections.synchronizedList(new ArrayList<>());
        List<Double> exposure = Collections.synchronizedList(new ArrayList<>());
        List<Object[]> cases = new ArrayList<>();
        for (double q : new double[] {5, 15}) for (int ms : new int[] {5, 100, 200})
            for (float gain : new float[] {12, 18}) for (double x : new double[] {8, 16}) cases.add(new Object[] {q, ms, gain, x});
        IntStream.range(0, cases.size()).parallel().forEach(i -> {
            Object[] c = cases.get(i);
            Loop loop = new Loop(controls((Float) c[2], 0), (Integer) c[1] * RATE / 1000, (Double) c[3], (Double) c[0]);
            loop.pathOn = false;
            Source alarm = n -> { double t = n / (double) RATE; double cy = t % 4.0; return cy < 3.0 && cy % 1.0 < 0.5 ? 0.1 * sine(3000, n) : 0; };
            loop.run(alarm, 8);
            long switchAt = loop.n, exposedBefore = loop.exposedSamples, loud0 = loop.loudSamples, loudC = 0;
            loop.pathOn = true;
            long firstConfirm = -1;
            while (loop.n < switchAt + 30L * RATE && !loop.p.feedbackStopRequested()) {
                loop.block(SILENT);
                int st = loop.p.feedbackState();
                if (firstConfirm < 0 && (st == 2 || st == 4 || loop.p.feedbackStopRequested())) { firstConfirm = loop.n; loudC = loop.loudSamples; }
            }
            LOUDS.add(((firstConfirm < 0 ? loop.loudSamples : loudC) - loud0) / (double) RATE);
            double conf = firstConfirm < 0 ? Double.NaN : (firstConfirm - switchAt) / (double) RATE;
            double exp = (loop.exposedSamples - exposedBefore) / (double) RATE;
            if (!Double.isNaN(conf)) confirm.add(conf);
            exposure.add(exp);
            lines.add(String.format(Locale.ROOT, "  Q%.0f loop %d ms gain %.0f X %.0f: first confirmation %.2f s, stop %s at %.2f s, exposure %.2f s, suppressed %s",
                    c[0], c[1], c[2], c[3], conf, loop.p.feedbackStopRequested(),
                    loop.stopAt < 0 ? Double.NaN : (loop.stopAt - switchAt) / (double) RATE, exp, view(loop.p, "feedbackMemorySuppressedCount")));
        });
        Collections.sort(lines);
        lines.forEach(System.out::println);
        System.out.printf(Locale.ROOT, "alarm then howl (%d cases): first confirmation after switch median %.2f p90 %.2f max %.2f s (never %d); exposure median %.2f p90 %.2f max %.2f s%n",
                cases.size(), pct(confirm, 50), pct(confirm, 90), pct(confirm, 100), cases.size() - confirm.size(),
                pct(exposure, 50), pct(exposure, 90), pct(exposure, 100));
    }

    /**
     * Section 0.5.4 acceptance: two detuned T3 alarms (3000 Hz and 3000 + 5 / 15 / 30 Hz, no
     * acoustic path) sound first; then they stop and a howl path at the SAME frequency opens.
     * Gating offset 0 (synchronous) or 0.25 / 0.5 / 2 s (asynchronous); switch at 8.0 s (after
     * a pause) or 10.5 s (directly after a beep, no gap); Q5/Q15 x loop 5/100/200 ms x gain
     * 12/18 x excess 8/16 dB: 576 cases. Reports, per group and after the switch, the first
     * confirmation, the exposure within 30 s, cases above 5 s and howls not resolved.
     */
    static void alarm2Howl() {
        java.util.function.DoublePredicate t3 = t -> { if (t < 0) return false; double c = t % 4.0; return c < 3.0 && c % 1.0 < 0.5; };
        List<double[]> matrix = new ArrayList<>();
        for (double delta : new double[] {5, 15, 30}) for (double offset : new double[] {0, 0.25, 0.5, 2.0})
            for (double switchS : new double[] {8.0, 10.5}) for (double q : new double[] {5, 15}) for (double ms : new double[] {5, 100, 200})
                for (double gain : new double[] {12, 18}) for (double x : new double[] {8, 16}) matrix.add(new double[] {delta, offset, switchS, q, ms, gain, x});
        List<double[]> cases = subset(matrix);
        double[] confirm = new double[cases.size()], exposure = new double[cases.size()];
        int[] before = new int[cases.size()];
        boolean[] stopBefore = new boolean[cases.size()], resolved = new boolean[cases.size()];
        IntStream.range(0, cases.size()).parallel().forEach(i -> {
            double[] c = cases.get(i);
            Loop loop = new Loop(controls((float) c[5], 0), (int) c[4] * RATE / 1000, c[6], c[3]);
            loop.pathOn = false;
            loop.run(n -> {
                double t = n / (double) RATE, v = 0;
                if (t3.test(t)) v += 0.1 * Math.sin(2 * Math.PI * 3000 * t);
                if (t3.test(t - c[1])) v += 0.1 * Math.sin(2 * Math.PI * (3000 + c[0]) * t);
                return v;
            }, c[2]);
            stopBefore[i] = loop.p.feedbackStopRequested();
            before[i] = loop.p.feedbackEventCount();
            long switchAt = loop.n, exposedBefore = loop.exposedSamples, loud0 = loop.loudSamples, loudC = 0;
            loop.pathOn = true;
            // A state left over from a false confirmation of the alarm is not a confirmation of the howl.
            boolean idleSeen = false;
            long first = -1;
            while (loop.n < switchAt + 30L * RATE && !loop.p.feedbackStopRequested()) {
                loop.block(SILENT);
                int st = loop.p.feedbackState();
                boolean conf = st == 2 || st == 4 || loop.p.feedbackStopRequested();
                if (!conf) idleSeen = true;
                if (first < 0 && idleSeen && conf) { first = loop.n; loudC = loop.loudSamples; }
            }
            LOUDS.add(((first < 0 ? loop.loudSamples : loudC) - loud0) / (double) RATE);
            confirm[i] = first < 0 ? Double.NaN : (first - switchAt) / (double) RATE;
            exposure[i] = (loop.exposedSamples - exposedBefore) / (double) RATE;
            resolved[i] = loop.p.feedbackStopRequested() || loop.n - loop.lastExposed > RATE;
        });
        for (String group : new String[] {"sync", "async", "all"}) {
            List<Double> conf = new ArrayList<>(), exp = new ArrayList<>();
            int n = 0, never = 0, over = 0, falseConf = 0, stops = 0, open = 0;
            for (int i = 0; i < cases.size(); i++) {
                if (!group.equals("all") && group.equals("sync") != (cases.get(i)[1] == 0)) continue;
                n++;
                if (Double.isNaN(confirm[i])) never++; else conf.add(confirm[i]);
                exp.add(exposure[i]);
                if (exposure[i] > 5) over++;
                if (before[i] > 0) falseConf++;
                if (stopBefore[i]) stops++;
                if (!resolved[i]) open++;
            }
            System.out.printf(Locale.ROOT, "two detuned alarms then howl %-5s (%d cases): first confirmation after switch median %.2f p90 %.2f max %.2f s (never %d); exposure median %.2f p90 %.2f max %.2f s, > 5 s: %d, unresolved %d; before the switch: false confirmation in %d cases, false stops %d%n",
                    group, n, pct(conf, 50), pct(conf, 90), pct(conf, 100), never, pct(exp, 50), pct(exp, 90), pct(exp, 100), over, open, falseConf, stops);
        }
        for (int i = 0; i < cases.size(); i++) {
            double[] c = cases.get(i);
            if (ALL || exposure[i] > 5 || !resolved[i]) System.out.printf(Locale.ROOT, "  delta %.0f Hz offset %.2f s switch %.1f s Q%.0f loop %.0f ms gain %.0f X %.0f: first confirmation %.2f s, exposure %.2f s, resolved %s, earlier false confirmations %d%n",
                    c[0], c[1], c[2], c[3], c[4], c[5], c[6], confirm[i], exposure[i], resolved[i], before[i]);
        }
    }

    public static void main(String[] args) {
        String mode = args.length > 0 ? args[0] : "pos";
        for (String a : args) {
            if (a.equals("keep")) policy = 0;
            if (a.startsWith("mem=")) memory = Float.parseFloat(a.substring(4));
            if (a.startsWith("first=")) firstProbeDepth = Float.parseFloat(a.substring(6));
            if (a.equals("retract")) policy = 1;
            if (a.equals("noacc")) policy = 2;
        }
        long t0 = System.nanoTime();
        switch (mode) {
            case "pos": positive(Double.parseDouble(args.length > 1 && !args[1].matches("[a-z]+") ? args[1] : "30")); break;
            case "must": mustStop(Double.parseDouble(args.length > 1 && !args[1].matches("[a-z]+") ? args[1] : "15")); break;
            case "neg": negative(args.length > 1 && !args[1].matches("[a-z]+") ? Double.parseDouble(args[1]) : 30,
                    args.length > 2 && !args[2].matches("keep|retract|noacc|mem=.*|first=.*") ? args[2] : null); break;
            case "old": old(); break;
            case "masked": masked(90); break;
            case "duty": duty(); break;
            case "holdout": Holdout.run(); break;
            case "alarmhowl": alarmHowl(); break;
            case "alarm2howl": alarm2Howl(); break;
            case "alarm": alarm(args.length > 1 ? Double.parseDouble(args[1]) : 120); break;
            case "alarm2": alarm2(args.length > 1 && !args[1].matches("[a-z]+.*") ? Double.parseDouble(args[1]) : 60); break;
            case "hop": hop(Double.parseDouble(args[1]), Integer.parseInt(args[2]), Float.parseFloat(args[3]), Double.parseDouble(args[4]), Integer.parseInt(args[5])); break;
            case "trace": trace(Float.parseFloat(args[1]), Float.parseFloat(args[2]), Integer.parseInt(args[3]),
                    Double.parseDouble(args[4]), Double.parseDouble(args[5]), Double.parseDouble(args[6])); break;
            default: throw new IllegalArgumentException(mode);
        }
        if (!LOUDS.isEmpty()) System.out.printf(Locale.ROOT, "LOUD unconfirmed howl above -18 dBFS: p90 %.2f max %.2f s, > 3 s: %d of %d%n", pct(LOUDS, 90), pct(LOUDS, 100), LOUDS.stream().filter(v -> v > 3).count(), LOUDS.size());
        System.out.printf(Locale.ROOT, "(%.0f s wall)%n", (System.nanoTime() - t0) / 1e9);
    }
}
