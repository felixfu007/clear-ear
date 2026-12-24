// Imported from safety-reviewer round 4 (2026-12-24) reproduction programs; logic unchanged.
package com.clearear;

import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.*;

/** Reviewer scratch: false stops on external stepped / hopping tones. args: hopSeconds(0=same pitch) seeds gain seconds seedBase */
public final class ReviewFalseStop {
    static Object f(Object o, String n) { try { java.lang.reflect.Field x = AudioProcessor.class.getDeclaredField(n); x.setAccessible(true); return x.get(o); } catch (Exception e) { return "?"; } }
    public static void main(String[] a) {
        double hop = Double.parseDouble(a[0]);
        int seeds = Integer.parseInt(a[1]);
        float gain = Float.parseFloat(a[2]);
        double seconds = Double.parseDouble(a[3]);
        int base = Integer.parseInt(a[4]);
        AtomicInteger stops = new AtomicInteger(), events = new AtomicInteger(), verifs = new AtomicInteger();
        IntStream.range(0, seeds).parallel().forEach(ci -> {
            Random r = new Random(base + ci);
            FeedbackScan.Loop loop = new FeedbackScan.Loop(FeedbackScan.controls(gain, 0), 480, -100, 5);
            loop.pathOn = false;
            double[] freqs = {900, 1250, 1600, 2000, 2400, 2850, 3300, 3800, 4300, 4900, 5500, 6200};
            double[] level = {0.1};
            long[] next = {0};
            FeedbackScan.Source s = n -> {
                if (n >= next[0]) {
                    next[0] = n + (long) ((0.02 + r.nextDouble() * 0.28) * 48000);
                    level[0] = Math.pow(10, (-34 + r.nextDouble() * 26) / 20);
                }
                double fr = hop > 0 ? freqs[(int) (n / 48000.0 / hop) % freqs.length] : 3100;
                return level[0] * Math.sin(2 * Math.PI * fr * n / 48000.0);
            };
            int lastPhase2Lag = -1;
            boolean searched = false;
            while (loop.n < seconds * 48000 && !loop.p.feedbackStopRequested()) {
                loop.block(s);
                Object v = f(loop.p, "verifySearching");
                if (Boolean.TRUE.equals(v)) searched = true;
                if (Boolean.TRUE.equals(f(loop.p, "verifyPhase2"))) lastPhase2Lag = (Integer) f(loop.p, "verifyLag");
            }
            events.addAndGet(loop.p.feedbackEventCount());
            verifs.addAndGet(loop.p.feedbackVerifyCount());
            if (loop.p.feedbackStopRequested()) {
                stops.incrementAndGet();
                System.out.printf(Locale.ROOT, "  STOP seed %d at %.2f s cause %d events %d verif %d ext %d D^conf %d phase2 lag %d searchedFlagSeen %s%n",
                        base + ci, loop.stopAt / 48000.0, loop.p.feedbackStopCause(), loop.p.feedbackEventCount(),
                        loop.p.feedbackVerifyCount(), loop.p.feedbackVerifyExternalCount(), loop.p.feedbackLoopDelayFrames(), lastPhase2Lag, searched);
            }
        });
        System.out.printf(Locale.ROOT, "hop %.1f gain %.0f %d seeds x %.0f s (%.1f h): stops %d, confirmations %d, verifications %d%n",
                hop, gain, seeds, seconds, seeds * seconds / 3600, stops.get(), events.get(), verifs.get());
    }
}
