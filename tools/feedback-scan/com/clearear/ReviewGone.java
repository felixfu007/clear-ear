// Imported from safety-reviewer round 4 (2026-12-24) reproduction programs; logic unchanged.
package com.clearear;

import java.util.*;

/** Reviewer scratch: for one seed, log every verification's end: lag, seg, run start, phase2, outcome. */
public final class ReviewGone {
    static Object f(Object o, String n) { try { java.lang.reflect.Field x = AudioProcessor.class.getDeclaredField(n); x.setAccessible(true); return x.get(o); } catch (Exception e) { return "?"; } }
    public static void main(String[] a) {
        double hop = Double.parseDouble(a[0]);
        for (int ai = 1; ai < a.length; ai++) {
            int seed = Integer.parseInt(a[ai]);
            Random r = new Random(seed);
            FeedbackScan.Loop loop = new FeedbackScan.Loop(FeedbackScan.controls(18, 0), 480, -100, 5);
            loop.pathOn = false;
            double[] freqs = {900, 1250, 1600, 2000, 2400, 2850, 3300, 3800, 4300, 4900, 5500, 6200};
            double[] level = {0.1};
            long[] next = {0};
            FeedbackScan.Source s = n -> {
                if (n >= next[0]) {
                    next[0] = n + (long) ((0.02 + r.nextDouble() * 0.28) * 48000);
                    level[0] = Math.pow(10, (-34 + r.nextDouble() * 26) / 20);
                }
                return level[0] * Math.sin(2 * Math.PI * freqs[(int) (n / 48000.0 / hop) % freqs.length] * n / 48000.0);
            };
            String lastInfo = "";
            boolean wasVerify = false;
            int armedPrev = -1;
            while (loop.n < 180 * 48000 && !loop.p.feedbackStopRequested()) {
                loop.block(s);
                boolean v = loop.p.feedbackState() == 4;
                if (v) lastInfo = String.format(Locale.ROOT, "t %.3f lag %s seg %s runStart %s run %s frame %s phase2 %s afterGone %s cause %s",
                        loop.n / 48000.0, f(loop.p, "verifyLag"), f(loop.p, "verifySegment"), f(loop.p, "verifyRunStart"), f(loop.p, "verifyRun"),
                        f(loop.p, "verifyFrame"), f(loop.p, "verifyPhase2"), f(loop.p, "verifyAfterGone"), f(loop.p, "verifyCause"));
                if (wasVerify && !v) {
                    int armed = (Integer) f(loop.p, "armedBin");
                    System.out.println("  seed " + seed + " verification ended: " + lastInfo + " -> armed " + armed + " ext " + loop.p.feedbackVerifyExternalCount());
                }
                wasVerify = v;
            }
            if (loop.p.feedbackStopRequested()) System.out.println("  seed " + seed + " STOP: " + lastInfo);
        }
    }
}
