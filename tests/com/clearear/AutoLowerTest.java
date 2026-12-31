package com.clearear;

import java.util.Arrays;

/** JVM tests for the automatic lowering (backlog #22 M2): AutoLower, the ramp in AudioProcessor, scenarios. */
public final class AutoLowerTest {
    private static final int RATE = 48000;
    private static final int BLOCK = 240;
    private static int count;

    public static void main(String[] args) {
        testIdleIsBitIdentical();
        testNeverLouderAndExactAfterRestore();
        testRampSlopes();
        testLowersContinuousToneOnce();
        testRestoreRule();
        testRestoreFollowsCurrentSettingAndConservativeCap();
        testAlreadyZero();
        testLoweringIsNotAnEnd();
        testNoAllocation();
        testRandomAlarmsNeverLower();
        testRandomHowlsAreLowered();
        if (count != 11) throw new AssertionError("expected 11 test methods to run, ran " + count);
        System.out.println("AutoLower tests passed");
    }

    private static AudioProcessor.Controls gain(float db) {
        return new AudioProcessor.Controls(0, 0, 0, db);
    }

    /** The AudioEngine order: processStereo, monitor, AutoLower; plus the same input without lowering. */
    private static final class Run {
        final AudioProcessor processor = new AudioProcessor(RATE);
        final AudioProcessor plain = new AudioProcessor(RATE);
        final SustainedToneMonitor monitor = new SustainedToneMonitor(RATE);
        final AutoLower autoLower = new AutoLower();
        final short[] mic = new short[BLOCK];
        final short[] out = new short[2 * BLOCK];
        final short[] reference = new short[2 * BLOCK];
        final StringBuilder events = new StringBuilder();
        final double[] at = new double[20];
        int noticeStarts;
        int noticeEnds;
        long n;

        void run(SustainedToneTest.Source source, double seconds, AudioProcessor.Controls c) {
            for (long end = n + Math.round(seconds * RATE); n < end; ) {
                for (int i = 0; i < BLOCK; i++) mic[i] = SustainedToneTest.pcm(source.at(n + i));
                n += BLOCK;
                processor.processStereo(mic, BLOCK, c, out);
                plain.processStereo(mic, BLOCK, c, reference);
                for (int i = 0; i < out.length; i++) {
                    require(Math.abs((int) out[i]) <= 8192, "ceiling");
                    require(Math.abs((int) out[i]) <= Math.abs((int) reference[i]), "never louder, at " + now());
                }
                int changed = monitor.process(mic, out, BLOCK, c.gainDb, processor.autoLoweredDb());
                if ((changed & SustainedToneMonitor.NOTICE_CHANGED) != 0) {
                    if (monitor.state() == SustainedToneMonitor.State.SUSTAINED) noticeStarts++;
                    else noticeEnds++;
                }
                AutoLower.Event event = autoLower.step(processor, monitor, changed);
                if (event != AutoLower.Event.NONE) {
                    at[events.length()] = now();
                    events.append(event.name().charAt(0));
                }
            }
        }

        double now() {
            return n / (double) RATE;
        }
    }

    private static final SustainedToneTest.Source TONE = SustainedToneTest.tone(3000, 0.05);

    private static void testIdleIsBitIdentical() {
        Run r = new Run();
        r.autoLower.requestRestore(); // must do nothing
        SustainedToneTest.Source speech = SustainedToneTest.speech(140, 0.2, 3);
        for (float g : new float[] {0, 18, 12, 18}) {
            for (int k = 0; k < 40; k++) {
                r.run(speech, 0.1, gain(g));
                require(Arrays.equals(r.out, r.reference), "bit-identical when nothing was lowered");
            }
        }
        require(r.events.length() == 0, "no event for speech or an unneeded restore");
        count++;
    }

    /** Lowering and restoring at arbitrary times over loud speech, bursts and gain changes. */
    private static void testNeverLouderAndExactAfterRestore() {
        SustainedToneTest.Source[] sources = {SustainedToneTest.speech(120, 0.3, 5),
            SustainedToneTest.gated(SustainedToneTest.noise(0.4, 6), t -> t % 0.31 < 0.07),
            SustainedToneTest.tone(700, 0.9)};
        for (SustainedToneTest.Source source : sources) {
            Run r = new Run();
            java.util.Random random = new java.util.Random(9);
            for (int k = 0; k < 24; k++) {
                r.processor.setAutoLowered(k % 2 == 0);
                r.run(source, 0.2 + 1.2 * random.nextDouble(), gain(new float[] {18, 6, 18, 12, 0}[k / 3 % 5]));
            }
            r.processor.setAutoLowered(false);
            r.run(source, 1.01, gain(18));
            for (int k = 0; k < 20; k++) {
                r.run(source, 0.05, gain(18));
                require(Arrays.equals(r.out, r.reference), "exactly the normal output after a restore");
            }
        }
        count++;
    }

    private static void testRampSlopes() {
        for (float g : new float[] {6, 18}) {
            Run r = new Run();
            r.run(n -> 0, 0.5, gain(g));
            for (int direction = 0; direction < 2; direction++) {
                r.processor.setAutoLowered(direction == 0);
                for (int step = 1; step <= 10; step++) {
                    r.run(n -> 0, 0.1, gain(g));
                    double expected = g * (direction == 0 ? step : 10 - step) / 10.0;
                    require(Math.abs(r.processor.autoLoweredDb() - expected) < 0.01,
                            "linear in dB over 1 s: " + r.processor.autoLoweredDb() + " instead of " + expected);
                }
            }
        }
        // The same slope measured on the signal, below the compressor threshold.
        Run r = new Run();
        SustainedToneTest.Source quiet = SustainedToneTest.tone(1000, 0.005);
        r.run(quiet, 1.5, gain(18));
        double full = rms(r.out);
        r.processor.setAutoLowered(true);
        r.run(quiet, 0.5, gain(18));
        require(Math.abs(20 * Math.log10(full / rms(r.out)) - 9) < 0.2, "9 dB after 0.5 s");
        r.run(quiet, 0.6, gain(18));
        require(Math.abs(20 * Math.log10(full / rms(r.out)) - 18) < 0.2, "18 dB, i.e. 0 dB gain");
        count++;
    }

    private static double rms(short[] v) {
        double sum = 0;
        for (int i = 0; i < v.length; i += 2) sum += (double) v[i] * v[i];
        return Math.sqrt(sum / (v.length / 2));
    }

    private static void testLowersContinuousToneOnce() {
        for (float g : new float[] {1, 12, 18}) {
            Run r = new Run();
            r.run(TONE, 30, gain(g));
            require(r.events.toString().equals("L") && r.at[0] >= 5 && r.at[0] <= 5.75 /* fade-in included */, "one lowering at " + r.at[0]);
            require(Math.abs(r.processor.autoLoweredDb() - g) < 0.01, "stays at 0 dB");
            r.run(n -> 0, 20, gain(g));
            r.run(TONE, 10, gain(g));
            require(r.events.toString().equals("L") && Math.abs(r.processor.autoLoweredDb() - g) < 0.01,
                    "kept for the run, also for the next tone");
        }
        count++;
    }

    private static void testRestoreRule() {
        Run r = new Run();
        r.run(TONE, 8, gain(18));
        r.autoLower.requestRestore();
        require(r.autoLower.canLowerAgain(), "one more is allowed");
        r.run(TONE, 1.1, gain(18));
        require(r.events.toString().equals("LR") && r.processor.autoLoweredDb() == 0, "restored within 1.1 s");
        r.run(TONE, 8, gain(18));
        require(r.events.toString().equals("LRL") && r.at[2] - r.at[1] >= 5 && r.at[2] - r.at[1] <= 5.5,
                "lowered again only after another 5 s: " + (r.at[2] - r.at[1]));
        require(!r.autoLower.canLowerAgain(), "that was the last one");
        r.autoLower.requestRestore();
        r.run(TONE, 20, gain(18));
        r.autoLower.requestRestore(); // stale
        r.run(n -> 0, 3, gain(18));
        r.run(TONE, 20, gain(18));
        require(r.events.toString().equals("LRLR") && r.processor.autoLoweredDb() == 0,
                "the last restore stays: " + r.events);
        count++;
    }

    private static void testRestoreFollowsCurrentSettingAndConservativeCap() {
        Run r = new Run();
        r.run(TONE, 7, gain(18));
        r.run(TONE, 1, gain(5)); // slider moved while lowered: still 0 dB
        require(Math.abs(r.processor.smoothedGain() - Math.pow(10, 5 / 20.0)) < 1e-3
                && Math.abs(r.processor.autoLoweredDb() - 5) < 0.01, "setting moves, applied gain stays 0 dB");
        AudioProcessor.Controls conservative = new AudioProcessor.Controls(0, 0, 0, 18, false, true);
        r.run(TONE, 1, conservative);
        r.autoLower.requestRestore();
        for (int k = 0; k < 30; k++) {
            r.run(TONE, 0.05, conservative);
            double applied = 20 * Math.log10(r.processor.smoothedGain()) - r.processor.autoLoweredDb();
            require(applied <= 12.001, "conservative cap holds during the restore: " + applied);
        }
        require(r.processor.autoLoweredDb() == 0 && Math.abs(r.processor.userGainDb() - 12) < 1e-3, "back at the cap");
        count++;
    }

    private static void testAlreadyZero() {
        Run r = new Run();
        r.run(TONE, 15, gain(0));
        require(r.events.toString().equals("A") && r.processor.autoLoweredDb() == 0
                && Arrays.equals(r.out, r.reference), "reported once, nothing changed");
        require(r.autoLower.canLowerAgain(), "not counted");
        r.run(TONE, 8, gain(12)); // raised while the tone goes on
        require(r.events.toString().equals("AL") && r.at[1] >= 20 && r.at[1] <= 20.5, "judged anew: " + r.at[1]);
        count++;
    }

    /** A tone that only passes the level gate thanks to the gain must not look ended when lowered. */
    private static void testLoweringIsNotAnEnd() {
        for (double level : new double[] {-40, -20, -6}) {
            Run r = new Run();
            SustainedToneTest.Source tone = SustainedToneTest.tone(2000, Math.pow(10, level / 20));
            r.run(tone, 12, gain(18));
            r.autoLower.requestRestore();
            r.run(tone, 12, gain(18));
            require(r.events.toString().equals("LRL") && r.noticeStarts == 1 && r.noticeEnds == 0,
                    level + " dBFS: " + r.events + " notice " + r.noticeStarts + "/" + r.noticeEnds);
            require(r.monitor.longState() == SustainedToneMonitor.State.SUSTAINED,
                    "still followed at " + level + " dBFS: " + r.monitor.longState());
            r.run(n -> 0, 2, gain(18));
            require(r.noticeEnds == 1 && r.monitor.longState() == SustainedToneMonitor.State.ENDED, "a real end is reported");
        }
        count++;
    }

    private static void testNoAllocation() {
        com.sun.management.ThreadMXBean bean =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        bean.setThreadAllocatedMemoryEnabled(true);
        short[] mic = new short[BLOCK];
        short[] out = new short[2 * BLOCK];
        AudioProcessor.Controls c = gain(18);
        for (int pass = 0; pass < 2; pass++) { // first pass warms up
            AudioProcessor processor = new AudioProcessor(RATE);
            SustainedToneMonitor monitor = new SustainedToneMonitor(RATE);
            AutoLower autoLower = new AutoLower();
            bean.getCurrentThreadAllocatedBytes();
            long before = bean.getCurrentThreadAllocatedBytes();
            long overhead = bean.getCurrentThreadAllocatedBytes() - before;
            int events = 0;
            before = bean.getCurrentThreadAllocatedBytes();
            for (int b = 0; b < 3000; b++) {
                for (int i = 0; i < BLOCK; i++) mic[i] = (short) (((b * BLOCK + i) % 16 < 8) ? 1500 : -1500);
                processor.processStereo(mic, BLOCK, c, out);
                int changed = monitor.process(mic, out, BLOCK, c.gainDb, processor.autoLoweredDb());
                if (b == 1500) autoLower.requestRestore();
                if (autoLower.step(processor, monitor, changed) != AutoLower.Event.NONE) events++;
            }
            long allocated = bean.getCurrentThreadAllocatedBytes() - before - overhead;
            require(events == 3, "the measured run lowers, restores and lowers: " + events);
            if (pass == 1) require(allocated == 0, "allocated " + allocated + " bytes");
        }
        count++;
    }

    private static void testRandomAlarmsNeverLower() {
        String[] label = new String[1];
        float[][] defaults = {AutoLowerScenarios.DEFAULTS};
        int[] cases = {10, 8, 50, 8, 25};
        for (int family = 0; family < 5; family++) {
            for (int seed = 0; seed < cases[family]; seed++) {
                double at = AutoLowerScenarios.alarm(family, seed, defaults, label)[0];
                require(at < 0, "temporal alarms must not reach the 5 s point, " + at + " s: " + label[0]);
            }
        }
        // Found by a longer scan: reached the 5 s point with a 6 dB pause threshold.
        require(AutoLowerScenarios.alarm(2, 20172, defaults, label)[0] < 0, label[0]);
        count++;
    }

    /** Feedback at least 10 dB above the speech at the microphone, with the lowering in the loop. */
    private static void testRandomHowlsAreLowered() {
        int howls = 0;
        int late = 0;
        for (int seed = 0; seed < 45; seed++) {
            AutoLowerScenarios.Howl h = AutoLowerScenarios.howl(seed, true, new float[][] {AutoLowerScenarios.DEFAULTS});
            require(h.peak <= 8192, "ceiling");
            if (h.before < h.speechDb + 10) continue;
            howls++;
            require(h.first[0] > 0, "missed: " + h.label);
            require(h.gain == 0 || h.loweredAt - h.first[0] < 1.05, "not lowered in 1 s: " + h.label);
            require(h.gain == 0 || h.after <= h.before + 1, "louder after lowering: " + h.label);
            if (h.first[0] - h.onset > 5.5) late++;
        }
        System.out.println("  howls: " + howls + ", later than 5.5 s: " + late);
        require(howls >= 25 && late <= howls / 8, "late " + late + " of " + howls);
        count++;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
