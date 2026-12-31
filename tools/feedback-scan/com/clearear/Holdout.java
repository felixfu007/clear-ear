package com.clearear;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.DoublePredicate;
import java.util.stream.IntStream;

/**
 * Independent validation set (backlog #13 round 3), written BEFORE the candidate was frozen and
 * run once on the frozen version. No parameter value here (carrier, detuning, gating offset, gain,
 * RT60, loop delay, excess, Q) may be used for tuning. -Dsmoke=true runs a few seconds of every
 * case and prints only that they executed, never a verdict.
 */
final class Holdout {
    static final int RATE = FeedbackScan.RATE;
    static final boolean SMOKE = Boolean.getBoolean("smoke");

    static final class Case {
        String group, label;
        FeedbackScan.Source source;
        DoublePredicate on; // null: whole duration counts as "sounding"
        float gain;
        // howl cases only
        boolean howl;
        double f, q, x;
        int ms;
        // results
        double att6, att1, exposure, loud, end;
        int confirmations, probes, max4;
        boolean stopped, quiet, over;
    }

    static final DoublePredicate T3 = t -> { if (t < 0) return false; double c = t % 4.0; return c < 3.0 && c % 1.0 < 0.5; };
    static final DoublePredicate T4 = t -> { if (t < 0) return false; double c = t % 5.8; return c < 0.8 && c % 0.2 < 0.1; };

    static double db(double v) { return Math.pow(10, v / 20); }

    static double tone(double f, double t, boolean square) {
        double s = Math.sin(2 * Math.PI * f * t);
        return square ? (s >= 0 ? 1 : -1) : s;
    }

    static Case external(String group, String label, FeedbackScan.Source s, DoublePredicate on, float gain) {
        Case c = new Case();
        c.group = group; c.label = label + " +" + (int) gain; c.source = s; c.on = on; c.gain = gain;
        return c;
    }

    /** Dry signal plus a reverberant tail of 7 damped room modes within +-15 Hz of the carrier (beating decay). */
    static FeedbackScan.Source reverb(FeedbackScan.Source dry, double carrier, double rt60, double drrDb, long seed) {
        Random r = new Random(seed);
        int m = 7;
        double decay = Math.pow(10, -3.0 / (rt60 * RATE));
        double[] cos = new double[m], sin = new double[m], re = new double[m], im = new double[m], w = new double[m];
        double norm = 0;
        for (int k = 0; k < m; k++) {
            double a = 2 * Math.PI * (carrier - 15 + 30 * r.nextDouble()) / RATE;
            cos[k] = decay * Math.cos(a); sin[k] = decay * Math.sin(a);
            w[k] = r.nextGaussian(); norm += w[k] * w[k];
        }
        double level = db(-drrDb) * 2 * (1 - decay) * 3 / Math.sqrt(norm);
        return n -> {
            double x = dry.at(n), sum = 0;
            for (int k = 0; k < m; k++) {
                double a = re[k] * cos[k] - im[k] * sin[k] + x;
                im[k] = re[k] * sin[k] + im[k] * cos[k];
                re[k] = a;
                sum += w[k] * a;
            }
            return Math.max(-1, Math.min(1, x + level * sum));
        };
    }

    /** Synthetic speech-like signal: gliding f0, harmonics shaped by 3 formants, syllables, pauses, fricative noise. */
    static FeedbackScan.Source speech(long seed, double levelDb) {
        Random r = new Random(seed);
        double base = 95 + 130 * r.nextDouble();
        double[][] vowels = {{730, 1090, 2440}, {270, 2290, 3010}, {300, 870, 2240}, {530, 1840, 2480}, {570, 840, 2410}, {440, 1020, 2240}};
        double[] st = new double[8]; // 0 start, 1 end, 2 f0 start, 3 f0 end, 4 kind, 5 phase, 6 previous noise
        double[] amp = new double[40];
        int[] harmonics = {0};
        return n -> {
            double t = n / (double) RATE;
            if (t >= st[1]) {
                st[0] = t;
                double kind = r.nextDouble();
                st[4] = kind < 0.16 ? 2 : kind < 0.30 ? 1 : 0; // pause, fricative, vowel
                st[1] = t + (st[4] == 2 ? 0.12 + 0.6 * r.nextDouble() : st[4] == 1 ? 0.05 + 0.09 * r.nextDouble() : 0.09 + 0.24 * r.nextDouble());
                st[2] = base * (0.85 + 0.4 * r.nextDouble());
                st[3] = st[2] * (0.8 + 0.4 * r.nextDouble());
                double[] v = vowels[r.nextInt(vowels.length)];
                harmonics[0] = (int) Math.min(39, 4200 / Math.max(st[2], st[3]));
                double sum = 0;
                for (int h = 1; h <= harmonics[0]; h++) {
                    double f = h * st[2], a = 0;
                    for (int k = 0; k < 3; k++) { double d = (f - v[k]) / (60 + 40 * k); a += (k == 0 ? 1 : k == 1 ? 0.6 : 0.35) / (1 + d * d); }
                    amp[h] = a + 0.02; sum += amp[h] * amp[h];
                }
                for (int h = 1; h <= harmonics[0]; h++) amp[h] /= Math.sqrt(sum);
            }
            if (st[4] == 2) return 0;
            double u = (t - st[0]) / (st[1] - st[0]), env = Math.min(1, Math.min(u, 1 - u) * 6);
            if (st[4] == 1) { double w = r.nextGaussian(), o = w - st[6]; st[6] = w; return 0.25 * db(levelDb) * env * o; }
            st[5] += (st[2] + (st[3] - st[2]) * u) / RATE;
            double s = 0;
            for (int h = 1; h <= harmonics[0]; h++) s += amp[h] * Math.sin(2 * Math.PI * ((h * st[5]) % 1.0));
            return db(levelDb) * env * s;
        };
    }

    /** Chords (3-4 notes, 6 harmonics): style 0 plucked, 1 organ (sustained), 2 sung vowel-like line with vibrato. */
    static FeedbackScan.Source music(long seed, int style, double levelDb) {
        Random r = new Random(seed);
        int[][] chords = {{0, 4, 7, 12}, {5, 9, 12, 17}, {7, 11, 14, 19}, {-3, 0, 4, 9}};
        double[] st = new double[4];
        double[] f = new double[4];
        int[] notes = {1};
        double root = 220 * Math.pow(2, r.nextInt(12) / 12.0);
        double[] phase = new double[4];
        return n -> {
            double t = n / (double) RATE;
            if (t >= st[1]) {
                st[0] = t;
                st[1] = t + (style == 0 ? 0.25 + 0.5 * r.nextDouble() : style == 1 ? 1 + 2 * r.nextDouble() : 0.3 + 1.2 * r.nextDouble());
                int[] c = chords[r.nextInt(4)];
                int octave = r.nextInt(3);
                notes[0] = style == 2 ? 1 : 3 + r.nextInt(2);
                for (int k = 0; k < 4; k++) f[k] = root * Math.pow(2, octave + c[style == 2 ? r.nextInt(4) : k] / 12.0);
            }
            double age = t - st[0], left = st[1] - t;
            double env = Math.min(1, Math.min(age / 0.008, left / 0.03)) * (style == 0 ? Math.exp(-age * 4) : 1);
            double vib = style == 2 ? 1 + 0.012 * Math.sin(2 * Math.PI * 5.5 * t) : 1, s = 0;
            for (int k = 0; k < notes[0]; k++) {
                phase[k] = (phase[k] + f[k] * vib / RATE) % 1.0;
                for (int h = 1; h <= 6; h++) s += Math.sin(2 * Math.PI * h * phase[k]) / (h * (style == 1 ? 1 : h));
            }
            return db(levelDb) * env * s / notes[0];
        };
    }

    /** Human whistle: notes 0.15-1.2 s at 900-2900 Hz with glide, slight vibrato and level drift. */
    static FeedbackScan.Source whistle(long seed, double levelDb) {
        Random r = new Random(seed);
        double[] st = new double[6];
        return n -> {
            double t = n / (double) RATE;
            if (t >= st[1] + st[4]) {
                st[0] = t; st[1] = t + 0.15 + 1.05 * r.nextDouble(); st[4] = r.nextDouble() < 0.4 ? 0.05 + 0.5 * r.nextDouble() : 0.02;
                st[2] = 900 * Math.pow(2, 1.68 * r.nextDouble()); st[3] = r.nextDouble() < 0.5 ? st[2] : st[2] * (0.88 + 0.24 * r.nextDouble());
            }
            if (t >= st[1]) return 0;
            double u = (t - st[0]) / (st[1] - st[0]), env = Math.min(1, Math.min(t - st[0], st[1] - t) / 0.02);
            st[5] = (st[5] + (st[2] + (st[3] - st[2]) * u) * (1 + 0.006 * Math.sin(2 * Math.PI * 5 * t)) / RATE) % 1.0;
            return db(levelDb) * env * (0.85 + 0.15 * Math.sin(2 * Math.PI * 1.7 * t)) * Math.sin(2 * Math.PI * st[5]);
        };
    }

    static List<Case> cases() {
        List<Case> all = new ArrayList<>();
        float[] gains = {6, 15};
        double[] carriers = {520, 2700, 2900, 3400};
        for (double f : carriers) for (int p = 0; p < 2; p++) for (double level : new double[] {-20, -31}) for (float g : new float[] {6, 15, 18}) {
            DoublePredicate on = p == 0 ? T3 : T4;
            all.add(external("alarm single", String.format(Locale.ROOT, "%s %.0f Hz%s %.0f dBFS", p == 0 ? "T3" : "T4", f, f < 1000 ? " square" : "", level),
                    n -> on.test(n / (double) RATE) ? db(level) * tone(f, n / (double) RATE, f < 1000) : 0, on, g));
        }
        for (double f : new double[] {520, 2900, 3400}) for (double delta : new double[] {7, 12, 25}) for (double off : new double[] {0, 0.13, 0.37, 0.7, 1.3})
            for (double ratio : new double[] {-1.5, -4}) for (int p = 0; p < 2; p++) for (float g : gains) {
                DoublePredicate on = p == 0 ? T3 : T4;
                all.add(external("alarm pair", String.format(Locale.ROOT, "%s %.0f Hz +%.0f Hz offset %.2f s B %.1f dB", p == 0 ? "T3" : "T4", f, delta, off, ratio),
                        n -> {
                            double t = n / (double) RATE, v = 0;
                            if (on.test(t)) v += 0.1 * tone(f, t, f < 1000);
                            if (on.test(t - off)) v += 0.1 * db(ratio) * tone(f + delta, t + 0.0001, f < 1000);
                            return v;
                        }, t -> on.test(t) || on.test(t - off), g));
            }
        for (double f : new double[] {2700, 3400}) for (double rt : new double[] {0.3, 0.5, 0.9, 1.6}) for (double drr : new double[] {-3, 4, 12}) for (int p = 0; p < 2; p++) for (float g : gains) {
            DoublePredicate on = p == 0 ? T3 : T4;
            all.add(external("alarm reverb", String.format(Locale.ROOT, "%s %.0f Hz RT60 %.1f DRR %.0f", p == 0 ? "T3" : "T4", f, rt, drr),
                    reverb(n -> on.test(n / (double) RATE) ? 0.08 * tone(f, n / (double) RATE, false) : 0, f, rt, drr, (long) (f + rt * 100 + drr)), on, g));
        }
        for (double f : new double[] {1000, 1250, 2050, 2800}) for (double period : new double[] {0.6, 1.0, 1.7}) for (double rt : new double[] {0, 0.7}) for (float g : gains) {
            DoublePredicate on = t -> t % period < period / 2;
            FeedbackScan.Source dry = n -> on.test(n / (double) RATE) ? 0.08 * tone(f, n / (double) RATE, false) : 0;
            all.add(external("reversing beep", String.format(Locale.ROOT, "%.0f Hz period %.1f s RT60 %.1f", f, period, rt), rt > 0 ? reverb(dry, f, rt, 5, (long) f) : dry, on, g));
        }
        for (double[] d : new double[][] {{660, 550}, {830, 660}, {1320, 1050}, {2100, 1680}}) for (double decay : new double[] {3, 7}) for (double rt : new double[] {0, 0.6}) for (float g : gains) {
            FeedbackScan.Source dry = n -> {
                double t = (n / (double) RATE) % 4.5, v = 0;
                for (int k = 0; k < 2; k++) { double a = t - 0.7 * k; if (a >= 0) v += Math.exp(-decay * a) * Math.min(1, a / 0.002) * (Math.sin(2 * Math.PI * d[k] * a) + 0.4 * Math.sin(2 * Math.PI * d[k] * 2.76 * a) * Math.exp(-decay * a)); }
                return 0.12 * v;
            };
            all.add(external("doorbell", String.format(Locale.ROOT, "%.0f/%.0f Hz decay %.0f RT60 %.1f", d[0], d[1], decay, rt), rt > 0 ? reverb(dry, d[0], rt, 5, (long) d[0]) : dry, null, g));
        }
        for (int seed = 0; seed < 12; seed++) for (double level : new double[] {-24, -14}) for (float g : gains) {
            all.add(external("speech", "seed " + seed + " " + level + " dBFS", speech(7100 + seed, level), null, g));
            all.add(external("whistle", "seed " + seed + " " + level + " dBFS", whistle(7300 + seed, level), null, g));
            all.add(external("music " + new String[] {"plucked", "organ", "sung"}[seed % 3], "seed " + seed + " " + level + " dBFS", music(7200 + seed, seed % 3, level), null, g));
        }
        for (double f : new double[] {800, 1300, 2200, 3600, 5000}) for (int ms : new int[] {40, 75, 150, 180, 220, 250}) for (double x : new double[] {3, 6, 12})
            for (double q : new double[] {8, 20}) for (float g : gains) all.add(howl("howl quiet room", f, ms, x, q, g, null));
        for (double f : new double[] {1300, 3600}) for (int ms : new int[] {40, 75, 150, 180, 220, 250}) for (double x : new double[] {3, 6, 12})
            for (float g : gains) all.add(howl("howl + speech", f, ms, x, 8, g, speech(7400 + ms, -32)));
        return all;
    }

    static Case howl(String group, double f, int ms, double x, double q, float gain, FeedbackScan.Source background) {
        Case c = new Case();
        c.howl = true; c.group = group; c.f = f; c.ms = ms; c.x = x; c.q = q; c.gain = gain;
        c.source = background == null ? FeedbackScan.SILENT : background;
        c.label = String.format(Locale.ROOT, "%.0f Hz loop %d ms X %.0f Q%.0f +%.0f", f, ms, x, q, gain);
        return c;
    }

    static void runCase(Case c, double seconds) {
        FeedbackScan.Loop loop = c.howl
                ? new FeedbackScan.Loop(FeedbackScan.controls(c.gain, 0), c.ms * RATE / 1000, c.x, c.q, c.f)
                : new FeedbackScan.Loop(FeedbackScan.controls(c.gain, 0), 480, -100, 5);
        loop.pathOn = c.howl;
        loop.onTest = n -> c.on == null || c.on.test(n / (double) RATE);
        loop.run(c.source, seconds);
        c.att6 = 100.0 * loop.onAttenuated6 / Math.max(1, loop.onBlocks);
        c.att1 = 100.0 * loop.onAttenuated / Math.max(1, loop.onBlocks);
        c.confirmations = loop.p.feedbackEventCount();
        c.probes = loop.p.feedbackProbeCount();
        c.stopped = loop.p.feedbackStopRequested();
        c.end = loop.n / (double) RATE;
        c.exposure = loop.exposedSamples / (double) RATE;
        c.loud = (loop.loudAtConfirm < 0 ? loop.loudSamples : loop.loudAtConfirm) / (double) RATE;
        c.quiet = c.stopped || loop.n - loop.lastExposed > RATE;
        c.over = loop.maxAbs > 8192;
    }

    static void howlLine(String title, List<Case> cases) {
        int stop = 0, quiet = 0, open = 0;
        List<Double> exposure = new ArrayList<>(), loud = new ArrayList<>();
        for (Case c : cases) { if (c.stopped) stop++; else if (c.quiet) quiet++; else open++; exposure.add(c.exposure); loud.add(c.loud); }
        System.out.printf(Locale.ROOT, "  %-34s n %3d: stop %3d gone %3d UNRESOLVED %2d (%.1f %% solved); exposure s median %.2f p90 %.2f max %.2f; unconfirmed > -18 dBFS p90 %.2f max %.2f s, > 3 s: %d%n",
                title, cases.size(), stop, quiet, open, 100.0 * (stop + quiet) / Math.max(1, cases.size()), FeedbackScan.pct(exposure, 50), FeedbackScan.pct(exposure, 90), FeedbackScan.pct(exposure, 100),
                FeedbackScan.pct(loud, 90), FeedbackScan.pct(loud, 100), loud.stream().filter(v -> v > 3).count());
    }

    static List<Case> pick(List<Case> all, java.util.function.Predicate<Case> p) {
        List<Case> r = new ArrayList<>();
        for (Case c : all) if (p.test(c)) r.add(c);
        return r;
    }

    static void run() {
        List<Case> all = cases();
        int[] order = IntStream.range(0, all.size()).toArray();
        IntStream.of(order).parallel().forEach(i -> { Case c = all.get(i); runCase(c, SMOKE ? 1.5 : c.howl ? 30 : 60); });
        if (SMOKE) { System.out.println("holdout smoke: executed " + all.size() + " cases, no verdict printed"); return; }
        List<String> groups = new ArrayList<>();
        for (Case c : all) if (!groups.contains(c.group)) groups.add(c.group);
        System.out.println("HOLDOUT external sounds, 60 s each");
        for (String g : groups) {
            List<Case> cs = pick(all, c -> c.group.equals(g) && !c.howl);
            if (cs.isEmpty()) continue;
            List<Double> six = new ArrayList<>(), one = new ArrayList<>();
            int conf = 0, total = 0, stops = 0, over = 0, ceiling = 0;
            for (Case c : cs) { six.add(c.att6); one.add(c.att1); if (c.confirmations > 0) conf++; total += c.confirmations; if (c.stopped) stops++; if (c.att6 > 10) over++; if (c.over) ceiling++; }
            System.out.printf(Locale.ROOT, "  %-15s n %3d: FALSE STOPS %d, cases with false confirmation %d (%d); sounding time >=6 dB %% median %.1f p90 %.1f max %.1f, > 10 %%: %d; >=1 dB max %.1f; ceiling>8192 %d%n",
                    g, cs.size(), stops, conf, total, FeedbackScan.pct(six, 50), FeedbackScan.pct(six, 90), FeedbackScan.pct(six, 100), over, FeedbackScan.pct(one, 100), ceiling);
        }
        System.out.println("HOLDOUT howls, 30 s each");
        List<Case> h = pick(all, c -> c.howl);
        for (String g : groups) { List<Case> cs = pick(h, c -> c.group.equals(g)); if (!cs.isEmpty()) howlLine(g, cs); }
        for (int ms : new int[] {40, 75, 150, 180, 220, 250}) howlLine("loop " + ms + " ms", pick(h, c -> c.ms == ms));
        howlLine("BLUETOOTH 150-250 ms", pick(h, c -> c.ms >= 150));
        for (double x : new double[] {3, 6, 12}) howlLine(String.format(Locale.ROOT, "BLUETOOTH 150-250 ms, X %.0f dB", x), pick(h, c -> c.ms >= 150 && c.x == x));
        for (double f : new double[] {800, 1300, 2200, 3600, 5000}) howlLine(String.format(Locale.ROOT, "%.0f Hz", f), pick(h, c -> c.f == f));
        System.out.println("  ceiling > 8192 in howls: " + pick(h, c -> c.over).size());
        for (Case c : all) {
            if (!c.howl && (c.stopped || c.confirmations > 0 || c.att6 > 10)) System.out.printf(Locale.ROOT, "  EXTERNAL %s | %s: stop %s (%.1f s), confirmations %d, probes %d, >=6 dB %.1f %%%n", c.group, c.label, c.stopped, c.end, c.confirmations, c.probes, c.att6);
            if (c.howl && (!c.quiet || c.exposure > 5)) System.out.printf(Locale.ROOT, "  HOWL %s | %s: %s, exposure %.2f s, confirmations %d, probes %d%n", c.group, c.label, c.quiet ? "slow" : "UNRESOLVED", c.exposure, c.confirmations, c.probes);
        }
    }

    private Holdout() { }
}
