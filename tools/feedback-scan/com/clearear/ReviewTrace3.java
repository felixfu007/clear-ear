// Imported from safety-reviewer round 4 (2026-12-24) reproduction programs; logic unchanged.
package com.clearear;

import java.util.*;

public final class ReviewTrace3 {
    static Object f(Object o, String n) { try { java.lang.reflect.Field x = AudioProcessor.class.getDeclaredField(n); x.setAccessible(true); return x.get(o); } catch (Exception e) { return "?"; } }
    public static void main(String[] a) {
        int seed = Integer.parseInt(a[0]);
        double hop = Double.parseDouble(a[1]);
        float gain = a.length > 2 ? Float.parseFloat(a[2]) : 18;
        double from = a.length > 3 ? Double.parseDouble(a[3]) : 0;
        Random r = new Random(seed);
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
            int k = (int) (n / 48000.0 / hop) % freqs.length;
            return level[0] * Math.sin(2 * Math.PI * freqs[k] * n / 48000.0);
        };
        int last = -1, le = 0, lv = 0;
        while (loop.n < 180L * 48000 && !loop.p.feedbackStopRequested()) {
            loop.block(s);
            int st = loop.p.feedbackState();
            int v = loop.p.feedbackVerifyCount();
            if (loop.n / 48000.0 >= from && true) {
                int k = (int) (loop.n / 48000.0 / hop) % freqs.length;
                System.out.print(f(loop.p,"verifyLag")+"/"+f(loop.p,"verifySegment")+"/"+f(loop.p,"verifyPhase2")+"/"+f(loop.p,"verifyFrame")+"/"+f(loop.p,"verifyMute2")+" "); System.out.printf(Locale.ROOT, "%8.3f s st %d ev %d cap %d duck %.3f mute %.3f D^ %d verif %d ext %d f %.0f lvl %.1f dB%n",
                        loop.n / 48000.0, st, loop.p.feedbackEventCount(), loop.p.feedbackGainCapDb(), loop.p.duckGain(),
                        loop.p.muteGain(), loop.p.feedbackLoopDelayFrames(), v, loop.p.feedbackVerifyExternalCount(), freqs[k], 20 * Math.log10(level[0]));
            }
            last = st; le = loop.p.feedbackEventCount(); lv = v;
        }
        System.out.printf(Locale.ROOT, "end %.3f stop %s cause %d%n", loop.n / 48000.0, loop.p.feedbackStopRequested(), loop.p.feedbackStopCause());
    }
}
