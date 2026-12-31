package com.clearear;

/**
 * Backlog #22 M2 (user decision A): after one narrow-band tone has lasted about 5 s
 * ({@link SustainedToneMonitor#longState}), lowers the makeup gain to 0 dB for the rest of
 * the run, until the user restores it. It cannot tell feedback from a continuous alarm.
 * It never mutes, never stops and never changes the user's setting.
 *
 * <p>Rule after a restore: at most {@link #MAX_LOWERINGS} automatic reductions per run.
 * The user can always restore; restoring the last one leaves the gain alone until the
 * next start.
 *
 * <p>One instance per run. {@link #requestRestore} may be called from any thread,
 * {@link #step} only on the audio thread. No locks, no allocation.
 */
final class AutoLower {
    /** The first reduction plus one more after a restore. */
    static final int MAX_LOWERINGS = 2;

    enum Event {
        NONE,
        /** The gain is now ramping down to 0 dB. */
        LOWERED,
        /** The tone reached 5 s but the gain setting is already 0 dB: nothing was changed. */
        ALREADY_ZERO,
        /** The gain is now ramping back to the current setting. */
        RESTORED
    }

    private volatile boolean restoreRequested;
    private boolean lowered;
    private int lowerings;
    /** ALREADY_ZERO was reported for the tone that is still sounding. */
    private boolean waitingAtZero;

    /** Any thread. Ignored unless the gain is automatically lowered. */
    void requestRestore() {
        restoreRequested = true;
    }

    /** Audio thread, once per block after the monitor; {@code changed} is the monitor's result. */
    Event step(AudioProcessor processor, SustainedToneMonitor monitor, int changed) {
        if (restoreRequested) {
            restoreRequested = false;
            if (lowered) {
                lowered = false;
                processor.setAutoLowered(false);
                monitor.restartLong(); // the same tone needs another full 5 s
                return Event.RESTORED;
            }
        }
        boolean sustained = monitor.longState() == SustainedToneMonitor.State.SUSTAINED;
        boolean zero = processor.userGainDb() <= 0f;
        if (waitingAtZero && !zero) {
            // The user raised the gain while the tone was still sounding: judge it anew.
            waitingAtZero = false;
            if (sustained) monitor.restartLong();
            return Event.NONE;
        }
        if (lowered || !sustained || (changed & SustainedToneMonitor.LONG_CHANGED) == 0) return Event.NONE;
        if (zero) {
            waitingAtZero = true;
            return Event.ALREADY_ZERO;
        }
        if (lowerings == MAX_LOWERINGS) return Event.NONE;
        lowerings++;
        lowered = true;
        processor.setAutoLowered(true);
        return Event.LOWERED;
    }

    /** Audio thread. False once the last automatic reduction of this run has been used. */
    boolean canLowerAgain() {
        return lowerings < MAX_LOWERINGS;
    }
}
