package com.clearear;

/**
 * Stateful PCM processor, owned by the audio thread. The DSP chain (high-pass, EQ,
 * gain, compressor) is mono and runs once per sample; {@link #processStereo} then
 * splits it into L/R with attenuation-only trim and balance and clips each channel
 * to the hard ceiling as the very last stage.
 *
 * <p>Backlog #13 step 2 (fade-in and control smoothing):
 * <ul>
 * <li>Every user control change (makeup gain, L/R attenuation, EQ dB) moves the
 *     applied value towards the new target with a one-pole filter: slow when the
 *     result gets louder (tau {@link #SMOOTH_RISE_SECONDS}), fast when it gets quieter
 *     (tau {@link #SMOOTH_FALL_SECONDS}). The applied value always lies between the
 *     previous applied value and the target (no overshoot) and never above the
 *     processor clamp of the current snapshot.</li>
 * <li>{@link #processStereo} multiplies both channels by a raised-cosine fade-in
 *     (0 -> 1 over {@link #FADE_IN_SECONDS}) that starts at 0 for a new processor
 *     and again after {@link #startFadeIn}.</li>
 * <li>Stage order per channel: compressor -> x feedback duck -> x smoothed channel
 *     gain x fade -> +-CEILING hard clip (still the final stage).</li>
 * </ul>
 *
 * <p>Backlog #13 step 3 (feedback detection, proposal v0.3 "confirm before permanent"
 * with causal evidence, docs/design/feedback-detection-proposal.md): a side-chain
 * {@link FeedbackDetector} analyses the high-passed input. On a detection the duck
 * multiplier (after the compressor, before the clip; always in [0, 1]) ramps to -12 dB
 * within 2 ms. Two-stage probe: (DOWN) the loop-difference L[s] - L[s - D^] of the
 * tracked tone must step down by about the duck depth at some lag D^; (RELEASE) the
 * duck partly reopens to -6 dB and the same loop-difference must step up by about 6 dB
 * exactly D^ (+-1 frame) later. Only then is it feedback: the makeup gain is capped
 * 6 dB lower and the confirmation counts towards S-a / S-b / S-c. Otherwise the sound
 * is external (also any natural decay, fade or reverberant tail): the duck recovers
 * and nothing is reduced, counted or stopped. Everything runs on the
 * audio thread; no allocation, no locks, no extra buffering (0 ms added latency).
 *
 * <p>v0.5 stop verification (proposal section 0.5): S-a / S-b / S-c no longer stop at
 * once. The stop needs a mute probe: the output is muted (5 ms raised-cosine ramps) for
 * D^ + 40 ms, restored to at most the confirmed level for D^ + 40 ms and muted again
 * (advisor C-1..C-3). With no output, no loop signal can reach the microphone between
 * D^ and the end of the mute + D^, however saturated or fast-growing the feedback is;
 * anything still there is external and cancels the stop (C-4 back-off). A tone that
 * dips by itself in the 100 ms before (amplitude-modulated alarms, ringers) is never
 * muted at all. The mute multiplier lies in [0, 1] before the final clip: only ever
 * quieter; the +-0.25 FS clip is unchanged.
 */
final class AudioProcessor {
    /** Largest makeup gain accepted by {@link #process} in normal mode. */
    static final float GAIN_MAX_DB = 18f;
    /** Largest makeup gain accepted by {@link #process} in conservative mode. */
    static final float GAIN_MAX_CONSERVATIVE_DB = 12f;
    /** Each EQ band is clamped to [-EQ_LIMIT_DB, +EQ_LIMIT_DB]. */
    static final float EQ_LIMIT_DB = 12f;
    /** Balance is clamped to [-BALANCE_LIMIT_DB, +BALANCE_LIMIT_DB]; attenuation only. */
    static final float BALANCE_LIMIT_DB = 12f;
    /**
     * Level trim applied to BOTH stereo channels. Some platforms up-mix a mono track
     * at -3 dB per channel, so switching to a stereo track may make each ear up to
     * 3 dB louder than the former mono output. Conservative default (user decision
     * 2026-12-17): -3 dB, so the worst case is 3 dB quieter than mono, never louder.
     * May be changed back to 0 only after the device-checklist section 9 S-LVL
     * measurement. It may only attenuate: {@link #effectiveStereoTrimDb} clamps any
     * value above 0 dB to 0, so a positive value can never take effect.
     */
    static final float STEREO_TRIM_DB = -3f;
    /** Lowest trim accepted by {@link #effectiveStereoTrimDb}. */
    static final float STEREO_TRIM_MIN_DB = -12f;
    /** Fade-in length after each confirmed start (raised cosine, 0 -> 1). */
    static final float FADE_IN_SECONDS = 0.75f;
    /** One-pole time constant when a control change makes the output louder. */
    static final float SMOOTH_RISE_SECONDS = 0.050f;
    /** One-pole time constant when a control change makes the output quieter. */
    static final float SMOOTH_FALL_SECONDS = 0.010f;
    /**
     * While an EQ band is moving, its peak coefficients are re-derived from the
     * smoothed dB value every this many samples (0.67 ms at 48 kHz).
     */
    static final int EQ_UPDATE_INTERVAL = 32;
    /** Linear gains closer than this to their target snap to it (about -120 dB). */
    private static final float GAIN_SNAP = 1e-6f;
    /** EQ dB values closer than this to their target snap to it. */
    private static final float EQ_SNAP_DB = 1e-3f;

    // ---- Backlog #13 step 3: feedback ducking and confirmation (all "needs device tuning") ----
    /** Temporary duck depth while probing / after a confirmation. */
    static final float DUCK_DB = -12f;
    /** Linear duck floor, 10^(-12/20) = 0.2512. */
    static final float DUCK_GAIN = (float) Math.pow(10, DUCK_DB / 20);
    /**
     * D-6 (decided 2026-12-23, adopted with changes): duck depth when the SAME persistent
     * tone is probed again after an "external" verdict, used only if the tone is very
     * loud (input peak >= DEEP_INPUT_MIN_DB or estimated output >= DEEP_OUTPUT_MIN_DB);
     * otherwise a re-probe stays at -12 dB. A howl whose loop gain exceeds 1 by more than
     * 12 dB can stay saturated under -12 dB and show no drop; -24 dB still exposes it.
     */
    static final float DUCK_REPROBE_DB = -24f;
    static final float DUCK_REPROBE_GAIN = (float) Math.pow(10, DUCK_REPROBE_DB / 20);
    /** D-6: deep re-probe only at or above this input peak (dBFS)... */
    static final float DEEP_INPUT_MIN_DB = -6f;
    /** ...or at or above this estimated pre-duck output (dBFS). */
    static final float DEEP_OUTPUT_MIN_DB = -18f;
    /** The duck reaches its floor within this time after a detection (linear ramp). */
    static final float DUCK_RAMP_SECONDS = 0.002f;
    /**
     * DOWN stage: the step drop must start within this time after the probe started.
     * Conservative fixed upper bound covering loop delays up to about 280 ms (300 ms
     * minus 10.7 ms analysis window, 5 ms hop and the 2 ms ramp). D-7 (per route type)
     * waits for the R-4 device measurement.
     */
    static final float DROP_WINDOW_SECONDS = 0.300f;
    /**
     * Longest whole two-stage probe (DOWN + RELEASE): RELEASE ends at the latest one
     * measured loop delay (<= DROP_WINDOW) plus a few frames after the release.
     */
    static final float PROBE_WINDOW_SECONDS = 0.650f;
    /**
     * DOWN stage, -12 dB probe: the loop-difference e_j = L[s] - L[s - j] must drop by at
     * least this (the ruling's ">= 6 dB") and at most depth + DOWN_EXCESS_DB, at s = j.
     * Scales with the probe depth (half the depth).
     */
    static final float CONFIRM_DROP_DB = 6f;
    /** DOWN stage upper bound: drop <= depth + this (a vanished tone drops far more). */
    static final float DOWN_EXCESS_DB = 4f;
    /** The tracked bin must stay this far above the band mean (tone still present). */
    static final float CONFIRM_TONAL_DB = 6f;
    /**
     * RELEASE stage: the duck partly reopens by half the probe depth (-12 -> -6 dB,
     * advisor: not back to 0 dB); e_j must then jump up by that reopening
     * (+-RELEASE_TOLERANCE_DB) exactly at release + D^ (+-RISE_TOLERANCE_FRAMES).
     */
    static final float RELEASE_FRACTION = 0.5f;
    static final float RELEASE_TOLERANCE_DB = 3f;
    /** Analysis frames skipped after a boundary (the 10.7 ms window smears a step). */
    static final int SMEAR_FRAMES = 2;
    /** Frames averaged on each side of a boundary (fewer for lags below this). */
    static final int SEGMENT_FRAMES = 3;
    /** At least this many frames per segment, so the spread check means something. */
    static final int MIN_SEGMENT_FRAMES = 2;
    /** Max spread of e_j within a segment; beating at a wrong lag exceeds it. */
    static final float SEGMENT_SPREAD_DB = 4.5f;
    /** At the rise the level must still be this far below the probe-start level. */
    static final float RECOVERY_MARGIN_DB = 1f;
    /** Detection frames kept from before the probe (lag comparisons reach back this far). */
    static final int PRE_FRAMES = 3;
    /** Allowed deviation of the rise from release + D^, in analysis frames (+-5 ms). */
    static final int RISE_TOLERANCE_FRAMES = 1;
    /** D-9 back-off: failed (re-)probes of one tone double the wait (1 -> 2 -> 4 s), up to this. */
    static final float REPROBE_MAX_SECONDS = 4.0f;
    /** D-3: after a confirmation, hold the duck this long after the last detection. */
    static final float CONFIRMED_HOLD_SECONDS = 0.100f;
    /** Permanent makeup gain reduction per confirmed event (whole dB). */
    static final int FEEDBACK_GAIN_STEP_DB = 6;
    /** S-a: still detected this long after a confirmation (plus the loop allowance). */
    static final float STOP_PERSISTENT_SECONDS = 0.5f;
    /** Loop-delay allowance added to S-a (Bluetooth loops are 150-250 ms or more). */
    static final float LOOP_ALLOWANCE_SECONDS = 0.3f;
    /** S-b: the third confirmation within this window stops. */
    static final float STOP_REPEAT_WINDOW_SECONDS = 60f;
    /** After an "external" verdict the same tone may be re-probed after this time. */
    static final float REPROBE_SECONDS = 1.0f;
    /** Bins around a locked (external) tone that are ignored until it ends. */
    static final int LOCK_BIN_TOLERANCE = 2;
    /** Frames without a candidate near the locked bin before the lock is released. */
    static final int LOCK_MISS_FRAMES = 2;
    /** Stop reason passed to the UI (ux-designer D-4, no "已停止。" prefix). */
    static final String FEEDBACK_STOP_REASON =
            "持續偵測到疑似嘯叫，已自動停止收音。請確認耳機戴好，再重新開始。";
    static final int STOP_NONE = 0;
    /** S-a: still detected >= 0.5 s + loop allowance after a confirmation, duck never released. */
    static final int STOP_PERSISTENT = 1;
    /** S-b: third confirmation within 60 s. */
    static final int STOP_REPEATED = 2;
    /** S-c: confirmation while the makeup gain is already 0 dB. */
    static final int STOP_GAIN_ZERO = 3;
    static final int FEEDBACK_IDLE = 0;
    static final int FEEDBACK_PROBE = 1;
    static final int FEEDBACK_CONFIRMED = 2;
    /** Second probe stage: duck partly reopened, waiting for the timed rise. */
    static final int FEEDBACK_PROBE_RELEASE = 3;
    /** v0.5: stop verification by mute probe running (mute / restore / mute). */
    static final int FEEDBACK_VERIFY = 4;

    // ---- v0.5 stop verification by mute probe (proposal section 0.5; advisor C-1..C-7) ----
    /**
     * C-1: each mute segment (and the restore segment between the two mutes) lasts
     * D^ + this. During a mute no loop signal can reach the microphone from D^ until the
     * end of the mute + D^, whatever the loop gain (saturated or growing feedback alike).
     */
    static final float MUTE_EXTRA_SECONDS = 0.040f;
    /** C-1: absolute upper bound of one mute / restore segment. */
    static final float MUTE_MAX_SECONDS = 0.400f;
    /** C-3: raised-cosine ramp into and out of every mute (no hard cut). */
    static final float MUTE_RAMP_SECONDS = 0.005f;
    /**
     * A frame counts as "silent" when the tracked bin is at least this far below its
     * level at the start of the mute, or is no longer tonal. Needs device tuning (a real
     * room's reverberant tail lies about the direct-to-reverberant ratio below).
     */
    static final float MUTE_DROP_DB = 15f;
    /**
     * Pre-window: the tracked tone must not have dipped by this much (fall from an
     * earlier frame in the window) during the PRE_WINDOW_FRAMES frames before the
     * verification. Any amplitude modulation >= 10 Hz with >= 10 dB dips shows a dip in
     * 100 ms, so such an external tone is never even muted.
     */
    static final float PRE_DIP_DB = 10f;
    /** Pre-window length: 20 frames = 100 ms (one period of any modulation >= 10 Hz). */
    static final int PRE_WINDOW_FRAMES = 20;
    /** S-a waits at most this long for a steady pre-window, then releases (no stop). */
    static final float PRE_WAIT_SECONDS = 1.0f;
    /**
     * After a verification ended "gone" (the tone vanished exactly at D^ and did not
     * come back under the restore level), the stop stays armed this long: the next
     * detection of the same tone runs a second verification at once.
     */
    static final float ARM_SECONDS = 60f;
    /** C-4: back-off after an "external" verdict: starts at 4 s, doubles, cap 16 s (lead's ruling 2026-12-24 after the advisor; was 60 s). */
    static final float MUTE_BACKOFF_MIN_SECONDS = 4f;
    static final float MUTE_BACKOFF_MAX_SECONDS = 16f;
    /** C-4: the back-off resets when the tone (+-2 bins) has been absent this long. */
    static final float MUTE_BACKOFF_RESET_SECONDS = 1f;
    /** C-4: global budget: muted time within any MUTE_BUDGET_WINDOW_SECONDS. */
    static final float MUTE_BUDGET_SECONDS = 3f;
    static final float MUTE_BUDGET_WINDOW_SECONDS = 60f;
    /**
     * Policy for the -6 dB of a confirmation whose stop verification said "external".
     * Product default RETRACT (lead's ruling 2026-12-24); KEEP and NO_ACCUMULATE remain only
     * for harness comparison through {@link #setMuteCancelPolicy}.
     */
    static final int MUTE_CANCEL_KEEP = 0;
    static final int MUTE_CANCEL_RETRACT = 1;
    static final int MUTE_CANCEL_NO_ACCUMULATE = 2;

    // ---- v0.5 frequency memory (proposal section 0.5.2; lead 2026-12-24, candidate 1) ----
    /**
     * After an "external" verdict the frequency (+-2 bins) is remembered; a new onset there
     * is not probed (no -12 dB duck) while remembered. The memory clears after the
     * frequency has been absent this long (covers the T4 CO alarm's ~5 s pause).
     */
    static final float FREQ_MEMORY_SECONDS = 10f;
    /**
     * Section 0.5.3 growth escape: during a suppressed onset of a remembered frequency, a
     * level this far above the lowest level since the onset means a growing (feedback)
     * tone: it is probed at once. An alarm beep has a constant level.
     */
    static final float FREQ_RISE_ESCAPE_DB = 6f;
    /** A suppressed onset ends after this many frames without the tone (200 ms; T3 gaps are 500 ms). */
    static final int FREQ_ONSET_GAP_FRAMES = 40;
    /** Only an external tone that ended within this time of its onset is remembered (T3 0.5 s, T4 0.1 s). */
    static final float FREQ_BEEP_MAX_SECONDS = 1.0f;
    /** Fixed number of remembered frequencies (allocated in the constructor). */
    static final int FREQ_MEMORY_SLOTS = 4;
    /**
     * Safety escape: a remembered frequency present (candidate) for at least this share of
     * recent time (one-pole average, tau FREQ_PRESENCE_TAU_SECONDS) is probed as before.
     * A continuous howl reaches it in about 0.76 s; a 0.5 s on / 0.5 s off alarm peaks at
     * about 0.78, a 100 ms beep far lower.
     */
    static final float FREQ_PRESENCE_ESCAPE = 0.85f;
    static final float FREQ_PRESENCE_TAU_SECONDS = 0.4f;

    /**
     * Immutable control snapshot published by the UI. Values are stored as given;
     * {@link #process} clamps them when applying: gain to [0, GAIN_MAX_DB] (or
     * [0, GAIN_MAX_CONSERVATIVE_DB] when {@link #conservative}), EQ to
     * [-EQ_LIMIT_DB, EQ_LIMIT_DB], balance to [-BALANCE_LIMIT_DB, BALANCE_LIMIT_DB],
     * and NaN/Inf to 0 dB.
     */
    static final class Controls {
        final float lowDb, midDb, highDb, gainDb;
        final boolean noiseSuppressionTestEnabled;
        /** Conservative mode: makeup gain is capped at GAIN_MAX_CONSERVATIVE_DB. */
        final boolean conservative;
        /**
         * Left/right balance in dB. Positive = right louder: the left channel is
         * attenuated by balanceDb and the right stays at 0 dB; negative = the right
         * channel is attenuated by |balanceDb|. Never amplifies either channel.
         */
        final float balanceDb;

        Controls(float lowDb, float midDb, float highDb, float gainDb) {
            this(lowDb, midDb, highDb, gainDb, false);
        }

        Controls(float lowDb, float midDb, float highDb, float gainDb,
                boolean noiseSuppressionTestEnabled) {
            this(lowDb, midDb, highDb, gainDb, noiseSuppressionTestEnabled, false);
        }

        Controls(float lowDb, float midDb, float highDb, float gainDb,
                boolean noiseSuppressionTestEnabled, boolean conservative) {
            this(lowDb, midDb, highDb, gainDb, noiseSuppressionTestEnabled, conservative, 0f);
        }

        Controls(float lowDb, float midDb, float highDb, float gainDb,
                boolean noiseSuppressionTestEnabled, boolean conservative, float balanceDb) {
            this.lowDb = lowDb;
            this.midDb = midDb;
            this.highDb = highDb;
            this.gainDb = gainDb;
            this.noiseSuppressionTestEnabled = noiseSuppressionTestEnabled;
            this.conservative = conservative;
            this.balanceDb = balanceDb;
        }
    }

    private static final float CEILING = 0.25f;
    private final int sampleRate;
    private final Biquad highPass = new Biquad();
    private final PeakBand low;
    private final PeakBand mid;
    private final PeakBand high;
    private final float attack;
    private final float release;
    /** Per-sample one-pole coefficients: 1 - exp(-1 / (tau * fs)). */
    private final float riseStep;
    private final float fallStep;
    /** Per-EQ-update coefficients: 1 - exp(-EQ_UPDATE_INTERVAL / (tau * fs)). */
    private final float eqRiseStep;
    private final float eqFallStep;
    /** Fade-in length in samples; the fade reaches exactly 1 at this sample index. */
    private final int fadeLength;
    private Controls previous;
    private float envelope;
    /** Makeup gain (linear): target from the snapshot and the smoothed applied value. */
    private float gainTarget = 1f;
    private float gain = 1f;
    /** Linear per-channel gains, always in (0, 1]: targets and smoothed applied values. */
    private float leftTarget = 1f;
    private float rightTarget = 1f;
    private float leftGain = 1f;
    private float rightGain = 1f;
    private boolean eqMoving;
    private int eqCountdown;
    /** Samples already faded since the last (re)start; >= fadeLength means fade done. */
    private int fadePosition;
    /** Clamped makeup gain target of the current snapshot in dB (after the feedback cap). */
    private float gainTargetDb;

    // Feedback state (audio thread only; plain fields, no cross-thread access).
    private final boolean feedbackProtection;
    private final FeedbackDetector detector;
    private final int rampSamples;
    /** Current duck floor and linear ramp step (floor reached in DUCK_RAMP_SECONDS from 1). */
    private float duckFloor = DUCK_GAIN;
    private float duckStep;
    /** Bin of a locked tone whose lock ran out by time (same tone still present), or -1. */
    private int reprobeBin = -1;
    /** D-9 back-off: consecutive failed (re-)probes of the current tone (reset when it stops). */
    private int reprobeFailures;
    /** D-9 M1: whether the last failed probe of the locked tone was a deep (-24 dB) one. */
    private boolean lastProbeWasDeep;
    /** D-9 M1: when the current lock started (the first wait is measured from here). */
    private long lockSince;
    private boolean probeDeep;
    /** Duck may ramp UP to duckFloor (RELEASE stage only); otherwise ducking never rises. */
    private boolean duckRampUp;
    private final long dropWindowSamples;
    private final long probeWindowSamples;
    private final long holdSamples;
    private final long persistentStopSamples;
    private final long repeatWindowSamples;
    private final long reprobeSamples;
    /** Samples processed by the mono chain (audio-time clock; never wall time). */
    private long clock;
    private float duck = 1f;
    private boolean duckDown;
    private int feedbackState = FEEDBACK_IDLE;
    private int trackBin = -1;
    // Two-stage causal probe (DOWN, then RELEASE).
    private float probeDepthDb;
    /** Measured loop delay D^ (samples): half-step crossing minus probe start. */
    private long loopDelay;
    /** Tracked-bin level per frame: PRE_FRAMES before the probe, then s = 0, 1, ... */
    private final float[] probeLevels;
    private int probeFrames;
    private int releaseFrame;
    private final int maxLagFrames;
    private long probeStart = -1;
    private long confirmTime = -1;
    private long holdUntil;
    private int lockBin = -1;
    private long lockUntil;
    private int lockMisses;
    /** Sample times of the two most recent confirmations (older first); -1 = none. */
    private long confirmOlder = -1;
    private long confirmNewer = -1;
    private int eventCount;
    private int probeCount;
    private int externalCount;
    private boolean capActive;
    private int capDb = -1;
    private boolean stopRequested;
    private int stopCause = STOP_NONE;

    // v0.5 stop verification (audio thread only).
    /** Per analysis frame: candidate bin (-1 if none), peak level, band mean level. */
    private final int[] histBin;
    private final float[] histPeak;
    private final float[] histMean;
    private long frameIndex = -1;
    private long probeStartFrame;
    /** Raised-cosine mute ramp, 1 -> 0 over MUTE_RAMP_SECONDS (computed once). */
    private final float[] muteRamp;
    private int mutePos;
    private boolean muted;
    private final int muteExtraFrames;
    private final int muteMaxFrames;
    private int verifyFrame;
    private int verifyLag;
    private int verifySegment;
    private int verifyMute2;
    private boolean verifyPhase2;
    private float verifyRef;
    private int verifyCause = STOP_NONE;
    private boolean verifyAfterGone;
    /** S-b / S-c confirmation not yet counted (counted unless the stop happens). */
    private boolean pendingEvent;
    /** C-2: makeup gain clamp while a S-b / S-c confirmation is pending (-1 = none). */
    private int verifyCapDb = -1;
    private int armedBin = -1;
    private long armedUntil;
    private int armedCause = STOP_NONE;
    private int armedLag;
    private boolean armedGone;
    private long persistentSince = -1;
    // C-4 back-off (one tone) and global budget.
    private int backoffBin = -1;
    private long backoffUntil;
    private long backoffLastSeen;
    private int backoffExponent;
    /** C4-a: actual muted samples per analysis frame over the last 60 s, and their sum. */
    private final short[] muteWindow;
    private int muteWindowPos;
    private long muteWindowSum;
    private int mutedThisFrame;
    private final long backoffMinSamples;
    private final long backoffMaxSamples;
    private final long backoffResetSamples;
    private final long budgetSamples;
    private final long budgetWindowSamples;
    private final long armSamples;
    private final long preWaitSamples;
    private int cancelPolicy = MUTE_CANCEL_RETRACT;
    private int prevCapDb = -1;
    private boolean prevCapActive;
    /** Clamped snapshot makeup gain before any feedback cap (dB). */
    private float snapshotGainDb;
    private int verifyCount;
    private int verifyExternalCount;
    private long mutedSamples;
    // Frequency memory (audio thread only).
    private final int[] memBin = new int[FREQ_MEMORY_SLOTS];
    private final long[] memLastSeen = new long[FREQ_MEMORY_SLOTS];
    private final float[] memPresence = new float[FREQ_MEMORY_SLOTS];
    private final float memAlpha;
    private long memorySamples;
    private int memorySuppressed;
    private final boolean[] memOnset = new boolean[FREQ_MEMORY_SLOTS];
    private final float[] memOnsetMin = new float[FREQ_MEMORY_SLOTS];
    private final int[] memMisses = new int[FREQ_MEMORY_SLOTS];
    /** Bin of the latest confirmation if it was a remembered frequency (strict verification), else -1. */
    private int strictBin = -1;
    /** Section 0.5.3: external tone waiting to prove beep-like before it is remembered. */
    private int pendingMemBin = -1;
    private long toneOnset;
    private final long beepMaxSamples;
    /** First-probe depth in dB (positive); test / harness hook for candidate 2 (default -DUCK_DB). */
    private float firstProbeDepthDb = -DUCK_DB;

    /**
     * Processor WITHOUT feedback detection (duck stays 1, never stops): the pre-#13-step-3
     * behaviour, kept for the JVM reference tests that measure exact steady-tone levels.
     * Production (AudioEngine) must use {@code AudioProcessor(rate, true)}.
     */
    AudioProcessor(int sampleRate) {
        this(sampleRate, false);
    }

    /**
     * @param feedbackProtection true enables the feedback detector, the duck and the
     *        confirmation / stop state machine (backlog #13 step 3). It can only make
     *        the output quieter or request a stop; it never makes anything louder.
     */
    AudioProcessor(int sampleRate, boolean feedbackProtection) {
        this(sampleRate, feedbackProtection, false);
    }

    /**
     * @param frequencyMemory section 0.5.3: remember frequencies judged external and do not
     *        probe their new onsets (alarm beeps) unless they persist or grow. Only takes
     *        effect with {@code feedbackProtection}. The 2-argument constructor keeps it off
     *        (the v0.3 JVM tests assert that every alarm beep is probed); production should
     *        use {@code AudioProcessor(rate, true, true)}.
     */
    AudioProcessor(int sampleRate, boolean feedbackProtection, boolean frequencyMemory) {
        this.feedbackProtection = feedbackProtection;
        this.sampleRate = sampleRate;
        highPass.highPass(sampleRate, 100);
        low = new PeakBand(250);
        mid = new PeakBand(1000);
        high = new PeakBand(4000);
        attack = (float) Math.exp(-1.0 / (0.005 * sampleRate));
        release = (float) Math.exp(-1.0 / (0.120 * sampleRate));
        riseStep = onePoleStep(1, SMOOTH_RISE_SECONDS, sampleRate);
        fallStep = onePoleStep(1, SMOOTH_FALL_SECONDS, sampleRate);
        eqRiseStep = onePoleStep(EQ_UPDATE_INTERVAL, SMOOTH_RISE_SECONDS, sampleRate);
        eqFallStep = onePoleStep(EQ_UPDATE_INTERVAL, SMOOTH_FALL_SECONDS, sampleRate);
        fadeLength = Math.max(1, Math.round(FADE_IN_SECONDS * sampleRate));
        fadePosition = 0; // a new processor always starts silent and fades in
        detector = new FeedbackDetector(sampleRate);
        rampSamples = Math.max(1, Math.round(DUCK_RAMP_SECONDS * sampleRate));
        duckStep = (1f - DUCK_GAIN) / rampSamples;
        dropWindowSamples = Math.round(DROP_WINDOW_SECONDS * (double) sampleRate);
        probeWindowSamples = Math.round(PROBE_WINDOW_SECONDS * (double) sampleRate);
        maxLagFrames = (int) (dropWindowSamples / detector.hop);
        probeLevels = new float[PRE_FRAMES + (int) (probeWindowSamples / detector.hop) + 8];
        holdSamples = Math.round(CONFIRMED_HOLD_SECONDS * (double) sampleRate);
        persistentStopSamples = Math.round(
                (STOP_PERSISTENT_SECONDS + LOOP_ALLOWANCE_SECONDS) * (double) sampleRate);
        repeatWindowSamples = Math.round(STOP_REPEAT_WINDOW_SECONDS * (double) sampleRate);
        reprobeSamples = Math.round(REPROBE_SECONDS * (double) sampleRate);
        int histFrames = PRE_WINDOW_FRAMES + probeLevels.length + 8;
        histBin = new int[histFrames];
        histPeak = new float[histFrames];
        histMean = new float[histFrames];
        java.util.Arrays.fill(histBin, -1);
        java.util.Arrays.fill(histPeak, -200f);
        java.util.Arrays.fill(histMean, -200f);
        int muteRampSamples = Math.max(1, Math.round(MUTE_RAMP_SECONDS * sampleRate));
        muteRamp = new float[muteRampSamples + 1];
        for (int i = 0; i <= muteRampSamples; i++) {
            muteRamp[i] = (float) (0.5 * (1 + Math.cos(Math.PI * i / muteRampSamples)));
        }
        muteRamp[muteRampSamples] = 0f;
        muteExtraFrames = (int) Math.round(MUTE_EXTRA_SECONDS * (double) sampleRate / detector.hop);
        muteMaxFrames = (int) Math.floor(MUTE_MAX_SECONDS * (double) sampleRate / detector.hop);
        backoffMinSamples = Math.round(MUTE_BACKOFF_MIN_SECONDS * (double) sampleRate);
        backoffMaxSamples = Math.round(MUTE_BACKOFF_MAX_SECONDS * (double) sampleRate);
        backoffResetSamples = Math.round(MUTE_BACKOFF_RESET_SECONDS * (double) sampleRate);
        budgetSamples = Math.round(MUTE_BUDGET_SECONDS * (double) sampleRate);
        budgetWindowSamples = Math.round(MUTE_BUDGET_WINDOW_SECONDS * (double) sampleRate);
        armSamples = Math.round(ARM_SECONDS * (double) sampleRate);
        preWaitSamples = Math.round(PRE_WAIT_SECONDS * (double) sampleRate);
        muteWindow = new short[(int) (budgetWindowSamples / detector.hop)];
        java.util.Arrays.fill(memBin, -1);
        memAlpha = (float) (1 - Math.exp(-detector.hop / (FREQ_PRESENCE_TAU_SECONDS * (double) sampleRate)));
        memorySamples = frequencyMemory ? Math.round(FREQ_MEMORY_SECONDS * (double) sampleRate) : 0;
        beepMaxSamples = Math.round(FREQ_BEEP_MAX_SECONDS * (double) sampleRate);
    }

    /**
     * Restarts the fade-in from 0. AudioEngine calls this every time it starts
     * sending processed microphone audio after the routes were confirmed. Filter,
     * compressor and smoothing state are kept.
     */
    void startFadeIn() {
        fadePosition = 0;
    }

    /**
     * Mono processing in place. TEST REFERENCE PATH ONLY: AudioEngine never calls it.
     * It shares the mono chain (including gain/EQ smoothing) with {@link #processStereo}
     * but applies no fade-in and no L/R gains, so the JVM tests can verify the stereo
     * path against it sample-for-sample. Before deleting this method,
     * testStereoWorstCaseStaysUnderMonoAndCeiling must first be rewritten to assert
     * directly that every stereo sample is <= 8192 and that each channel is attenuated
     * by the absolute expected ratio (instead of "no louder than mono").
     */
    void process(short[] samples, int count, Controls controls) {
        applyControls(controls);
        for (int i = 0; i < count; i++) {
            float value = shape(samples[i]);
            value = Math.max(-CEILING, Math.min(CEILING, value));
            samples[i] = (short) Math.round(value * 32767);
        }
    }

    /**
     * Runs the mono chain once per input sample (one shared compressor envelope), then
     * writes interleaved L,R frames into {@code stereo[0 .. 2*count)}. Each channel is
     * only attenuated (smoothed linear gain <= 1), multiplied by the fade-in (in [0, 1])
     * and then clipped to +-CEILING independently as the final stage. {@code mono} is
     * not modified. Allocation-free.
     */
    void processStereo(short[] mono, int count, Controls controls, short[] stereo) {
        if (mono == stereo || count < 0 || count > mono.length || stereo.length < 2 * count) {
            throw new IllegalArgumentException("invalid stereo buffers");
        }
        applyControls(controls);
        for (int i = 0, j = 0; i < count; i++, j += 2) {
            float value = shape(mono[i]);
            float fade = nextFade();
            leftGain = Math.min(1f, approach(leftGain, leftTarget, riseStep, fallStep, GAIN_SNAP));
            rightGain = Math.min(1f, approach(rightGain, rightTarget, riseStep, fallStep, GAIN_SNAP));
            float left = Math.max(-CEILING, Math.min(CEILING, value * (leftGain * fade)));
            float right = Math.max(-CEILING, Math.min(CEILING, value * (rightGain * fade)));
            stereo[j] = (short) Math.round(left * 32767);
            stereo[j + 1] = (short) Math.round(right * 32767);
        }
    }

    private void applyControls(Controls controls) {
        if (previous == controls) return;
        // Clamp every new snapshot: the processor never trusts the caller's ranges.
        low.target = clampDb(controls.lowDb, -EQ_LIMIT_DB, EQ_LIMIT_DB);
        mid.target = clampDb(controls.midDb, -EQ_LIMIT_DB, EQ_LIMIT_DB);
        high.target = clampDb(controls.highDb, -EQ_LIMIT_DB, EQ_LIMIT_DB);
        float gainLimit = controls.conservative ? GAIN_MAX_CONSERVATIVE_DB : GAIN_MAX_DB;
        float gainDb = clampDb(controls.gainDb, 0f, gainLimit);
        snapshotGainDb = gainDb;
        if (capActive) {
            // Feedback cap: a snapshot at or below the cap means the UI (or the user)
            // adopted it, so the cap is released; anything above stays at the cap.
            if (gainDb <= capDb) {
                capActive = false;
            } else {
                gainDb = capDb;
            }
        }
        // C-2: while a S-b / S-c confirmation is being verified, its pending -6 dB applies.
        if (verifyCapDb >= 0) gainDb = Math.min(gainDb, verifyCapDb);
        gainTargetDb = gainDb;
        gainTarget = (float) Math.pow(10, gainDb / 20);
        float balance = clampDb(controls.balanceDb, -BALANCE_LIMIT_DB, BALANCE_LIMIT_DB);
        float trim = effectiveStereoTrimDb(STEREO_TRIM_DB);
        leftTarget = attenuation(trim - Math.max(balance, 0f));
        rightTarget = attenuation(trim - Math.max(-balance, 0f));
        if (previous == null) {
            // First snapshot: nothing to smooth from (the fade-in covers the start).
            gain = gainTarget;
            leftGain = leftTarget;
            rightGain = rightTarget;
            low.snap();
            mid.snap();
            high.snap();
            eqMoving = false;
        } else {
            // The applied gain may never exceed the cap of the current snapshot, even
            // while smoothing: e.g. turning conservative mode on drops 18 dB to 12 dB
            // at once (only ever quieter). Gain targets never exceed their cap.
            gain = Math.min(gain, (float) Math.pow(10, gainLimit / 20));
            if (capActive || verifyCapDb >= 0) gain = Math.min(gain, gainTarget);
            eqMoving = true;
            eqCountdown = 0;
        }
        previous = controls;
    }

    /**
     * High-pass, feedback side chain, EQ, gain, compressor and feedback duck for one
     * sample; callers apply the ceiling.
     */
    private float shape(short sample) {
        if (eqMoving && --eqCountdown <= 0) {
            eqCountdown = EQ_UPDATE_INTERVAL;
            boolean lowMoving = low.step();
            boolean midMoving = mid.step();
            boolean highMoving = high.step();
            eqMoving = lowMoving || midMoving || highMoving;
        }
        float value = sample / 32768f;
        float highPassed = highPass.process(value);
        clock++;
        // Side chain (read-only on the signal): analyses every hop; a decision made
        // here takes effect on this very sample (duck, gain cap).
        if (feedbackProtection && detector.push(highPassed)) onAnalysis();
        gain = approach(gain, gainTarget, riseStep, fallStep, GAIN_SNAP);
        value = high.process(mid.process(low.process(highPassed))) * gain;
        float magnitude = Math.abs(value);
        float coefficient = magnitude > envelope ? attack : release;
        envelope = coefficient * envelope + (1 - coefficient) * magnitude;
        // Above -18 dBFS, compress at 4:1; the final clip is independent of the envelope.
        if (envelope > COMPRESSOR_THRESHOLD) {
            value *= (float) Math.pow(envelope / COMPRESSOR_THRESHOLD, -0.75);
        }
        // Feedback duck: after the compressor (so the compressor cannot undo it), before
        // the channel gains and the final clip. Always in [0, 1]: only ever quieter.
        if (duckDown) {
            // Never moves up while ducking (already below a shallower new floor: stay),
            // except the controlled 2 ms partial reopening of the RELEASE probe stage.
            if (duck > duckFloor) {
                duck = Math.max(duckFloor, duck - duckStep);
            } else if (duckRampUp && duck < duckFloor) {
                duck = Math.min(duckFloor, duck + duckStep);
            }
        } else {
            duck = Math.min(1f, approach(duck, 1f, riseStep, fallStep, GAIN_SNAP));
        }
        // v0.5 mute probe (C-3: raised-cosine ramp, never a hard cut). The multiplier is
        // a table value in [0, 1]: only ever quieter; 1 exactly when not muting.
        if (muted) {
            if (mutePos < muteRamp.length - 1) mutePos++;
        } else if (mutePos > 0) {
            mutePos--;
        }
        if (mutePos > 0) {
            mutedSamples++; // multiplier below 1 (ramps included): C4-a counts these
            mutedThisFrame++;
        }
        return value * duck * muteRamp[mutePos];
    }

    private static final float COMPRESSOR_THRESHOLD = 0.1259f;

    /** Feedback state machine; called once per analysis frame (every 5 ms). */
    private void onAnalysis() {
        if (stopRequested) return;
        FeedbackDetector d = detector;
        int bin = d.peakBin();
        boolean candidate = d.shapeOk()
                && d.peakLevelDb() >= FeedbackDetector.INPUT_GATE_DB
                && d.peakLevelDb() + outputOffsetDb(bin) >= FeedbackDetector.OUTPUT_GATE_DB;
        boolean judged = d.track(candidate, bin);
        // v0.5: per-frame history (candidate bin, peak, band mean) for the pre-window.
        frameIndex++;
        int h = (int) (frameIndex % histBin.length);
        histBin[h] = candidate ? bin : -1;
        histPeak[h] = d.peakLevelDb();
        histMean[h] = d.meanLevelDb();
        // C4-a: slide the 60 s window of actual muted samples by one analysis frame.
        muteWindowSum += mutedThisFrame - muteWindow[muteWindowPos];
        muteWindow[muteWindowPos] = (short) mutedThisFrame;
        muteWindowPos = (muteWindowPos + 1) % muteWindow.length;
        mutedThisFrame = 0;
        // C-4: the back-off of one tone resets after it has been absent for 1 s.
        if (backoffBin >= 0) {
            if (candidate && Math.abs(bin - backoffBin) <= LOCK_BIN_TOLERANCE) {
                backoffLastSeen = clock;
            } else if (clock - backoffLastSeen >= backoffResetSamples) {
                backoffBin = -1;
                backoffExponent = 0;
            }
        }
        if (armedBin >= 0 && clock >= armedUntil && feedbackState != FEEDBACK_VERIFY) disarm();
        // Frequency memory: presence average per slot; clear after FREQ_MEMORY_SECONDS absent.
        for (int i = 0; i < FREQ_MEMORY_SLOTS; i++) {
            if (memBin[i] < 0) continue;
            boolean present = candidate && Math.abs(bin - memBin[i]) <= LOCK_BIN_TOLERANCE;
            memPresence[i] += ((present ? 1f : 0f) - memPresence[i]) * memAlpha;
            if (present) {
                memLastSeen[i] = clock;
                memMisses[i] = 0;
            } else if (++memMisses[i] >= FREQ_ONSET_GAP_FRAMES) {
                memOnset[i] = false; // the onset ended: the next one starts a new rise window
            }
            if (!present && clock - memLastSeen[i] >= memorySamples) {
                memBin[i] = -1;
            }
        }
        switch (feedbackState) {
            case FEEDBACK_IDLE:
                if (judged && armedBin >= 0 && Math.abs(bin - armedBin) <= LOCK_BIN_TOLERANCE
                        && verificationAllowed(bin, armedLag) && tonePresent(d, bin)
                        && preWindowSteady(bin, frameIndex, armedLag)) {
                    // Armed stop (after a "gone" verification, or a S-b / S-c that waited
                    // for a steady pre-window): verify at once, no new probe.
                    trackBin = bin;
                    startVerification(armedCause, armedLag, armedGone);
                    break;
                }
                if (lockBin >= 0) {
                    boolean nearLock = candidate && Math.abs(bin - lockBin) <= LOCK_BIN_TOLERANCE;
                    lockMisses = nearLock ? 0 : lockMisses + 1;
                    if (lockMisses >= LOCK_MISS_FRAMES) {
                        // Section 0.5.3: remember only a beep-like external tone (it ended
                        // within FREQ_BEEP_MAX_SECONDS of its onset); a persisting tone (e.g. a
                        // saturated howl whose probe failed) is not remembered.
                        if (pendingMemBin >= 0 && Math.abs(lockBin - pendingMemBin) <= LOCK_BIN_TOLERANCE
                                && clock - toneOnset <= beepMaxSamples) {
                            remember(pendingMemBin);
                        }
                        pendingMemBin = -1;
                        lockBin = -1; // the tone ended: a later tone is a new first probe
                        reprobeBin = -1;
                        reprobeFailures = 0;
                    } else if (clock >= lockUntil) {
                        pendingMemBin = -1; // persisting tone: not beep-like
                        reprobeBin = lockBin; // same tone still present: re-probe
                        lockBin = -1;
                    } else if (nearLock && !lastProbeWasDeep && deepEligible(d, bin)) {
                        // D-9 M1: the tone got loud enough for the deep re-probe: the next
                        // wait is reset to the first (1 s) one; a failure of that deep
                        // re-probe then doubles it to 2 s.
                        reprobeFailures = Math.min(reprobeFailures, 1);
                        lockUntil = Math.min(lockUntil, lockSince + reprobeSamples);
                    }
                } else if (reprobeBin >= 0 && !(candidate
                        && Math.abs(bin - reprobeBin) <= LOCK_BIN_TOLERANCE)) {
                    reprobeBin = -1;
                    reprobeFailures = 0;
                }
                if (judged && (lockBin < 0 || Math.abs(bin - lockBin) > LOCK_BIN_TOLERANCE)
                        && rememberedQuiet(d, bin)) {
                    // Frequency memory: a new onset of a recently external frequency that is
                    // not (yet) persistently present: no probe, no duck.
                    memorySuppressed++;
                    break;
                }
                if (judged && (lockBin < 0 || Math.abs(bin - lockBin) > LOCK_BIN_TOLERANCE)) {
                    boolean reprobe = reprobeBin >= 0 && Math.abs(bin - reprobeBin) <= LOCK_BIN_TOLERANCE;
                    if (!reprobe) {
                        reprobeFailures = 0;
                        toneOnset = clock;
                    }
                    // D-6: the deeper re-probe only for a very loud tone.
                    probeDeep = reprobe && deepEligible(d, bin);
                    reprobeBin = -1;
                    feedbackState = FEEDBACK_PROBE;
                    trackBin = bin;
                    probeDepthDb = probeDeep ? -DUCK_REPROBE_DB : firstProbeDepthDb;
                    // Probe level record: PRE_FRAMES detection frames before, then s = 0 here.
                    for (int back = 1; back <= PRE_FRAMES; back++) {
                        probeLevels[PRE_FRAMES - back] = d.historyLevelDb(back);
                    }
                    probeLevels[PRE_FRAMES] = d.binLevelDb(bin);
                    probeFrames = 1;
                    probeStart = clock;
                    probeStartFrame = frameIndex;
                    duckRampUp = false;
                    setDuckFloor(probeDeep ? DUCK_REPROBE_GAIN : (float) Math.pow(10, -firstProbeDepthDb / 20));
                    duckDown = true;
                    probeCount++;
                }
                break;
            case FEEDBACK_PROBE: {
                // DOWN stage. In a feedback loop L(t) = L(t - D) + loop gain, so at lag j = D
                // the loop-difference e_j[s] = L[s] - L[s - j] is smooth (multi-mode beating
                // has period D and cancels) and drops by the duck depth exactly at s = j.
                // A natural decay (reverberation, chime, fade) has a constant e_j: no jump.
                int s = recordProbeLevel(d);
                if (s < 0) {
                    probeExternal();
                    break;
                }
                // Test each lag exactly once: when its post-step segment has just completed.
                for (int lag = 1; lag <= maxLagFrames; lag++) {
                    int m = segmentFrames(lag);
                    if (lag + SMEAR_FRAMES + m - 1 != s) continue;
                    float jump = loopJump(lag, lag, m);
                    if (!Float.isNaN(jump) && jump <= -CONFIRM_DROP_DB * (probeDepthDb / -DUCK_DB)
                            && jump >= -(probeDepthDb + DOWN_EXCESS_DB)
                            && d.binTonal(trackBin, CONFIRM_TONAL_DB)) {
                        // Step at lag D^ = lag frames. Partly reopen the duck now.
                        loopDelay = lag;
                        releaseFrame = s;
                        feedbackState = FEEDBACK_PROBE_RELEASE;
                        float releaseDb = -probeDepthDb * (1f - RELEASE_FRACTION);
                        setDuckFloor((float) Math.pow(10, releaseDb / 20));
                        duckRampUp = true;
                        break;
                    }
                }
                if (feedbackState == FEEDBACK_PROBE && clock - probeStart >= dropWindowSamples) {
                    probeExternal();
                }
                break;
            }
            case FEEDBACK_PROBE_RELEASE: {
                // RELEASE stage: causal evidence. At the same lag D^, e_j must jump UP by the
                // reopening (6 dB, +-RELEASE_TOLERANCE_DB) at release + D^ (+-1 frame).
                int s = recordProbeLevel(d);
                if (s < 0) {
                    probeExternal();
                    break;
                }
                int lag = (int) loopDelay;
                int m = segmentFrames(lag);
                float reopenDb = RELEASE_FRACTION * probeDepthDb;
                boolean confirmed = false;
                for (int k = -RISE_TOLERANCE_FRAMES; k <= RISE_TOLERANCE_FRAMES; k++) {
                    int boundary = releaseFrame + lag + k;
                    if (boundary + SMEAR_FRAMES + m - 1 != s) continue;
                    float jump = loopJump(lag, boundary, m);
                    // Still ducked by depth - reopen: a feedback tone cannot regain its
                    // pre-probe level (it would need > 9 dB growth per loop); a sound that
                    // resumes (next beep) does.
                    boolean stillBelow = probeLevels[PRE_FRAMES + s]
                            <= probeLevels[PRE_FRAMES] - RECOVERY_MARGIN_DB;
                    if (!Float.isNaN(jump) && jump >= reopenDb - RELEASE_TOLERANCE_DB
                            && jump <= reopenDb + RELEASE_TOLERANCE_DB && stillBelow
                            && d.binTonal(trackBin, CONFIRM_TONAL_DB)) {
                        confirmed = true;
                    }
                }
                if (confirmed) {
                    duckRampUp = false;
                    setDuckFloor(probeDeep ? DUCK_REPROBE_GAIN : DUCK_GAIN);
                    confirm();
                } else if (s >= releaseFrame + lag + RISE_TOLERANCE_FRAMES + SMEAR_FRAMES + m - 1
                        || clock - probeStart >= probeWindowSamples) {
                    probeExternal();
                }
                break;
            }
            case FEEDBACK_VERIFY:
                verifyStep(d);
                break;
            default: // FEEDBACK_CONFIRMED
                // NIT1: only detections of the confirmed tone extend the hold / count for S-a.
                if (judged && Math.abs(bin - trackBin) <= LOCK_BIN_TOLERANCE) {
                    holdUntil = clock + holdSamples;
                    duckDown = true;
                    if (armedBin >= 0 && Math.abs(bin - armedBin) <= LOCK_BIN_TOLERANCE
                            && verificationAllowed(bin, armedLag) && tonePresent(d, bin)
                        && preWindowSteady(bin, frameIndex, armedLag)) {
                        startVerification(armedCause, armedLag, armedGone);
                    } else if (clock - confirmTime >= persistentStopSamples) {
                        // S-a condition: detected without any gap >= the hold since the
                        // confirmation and still detected 0.5 s + loop allowance later.
                        // v0.5: the stop needs the mute verification (only after a steady
                        // 100 ms pre-window, outside the C-4 back-off and budget).
                        if (persistentSince < 0) persistentSince = clock;
                        if (verificationAllowed(trackBin, (int) loopDelay) && tonePresent(d, trackBin)
                                && preWindowSteady(trackBin, frameIndex, (int) loopDelay)) {
                            startVerification(STOP_PERSISTENT, (int) loopDelay, false);
                        } else if (clock - persistentSince >= preWaitSamples && !pendingEvent
                                && armedBin < 0) {
                            // Self-modulated (or backed-off) tone: no stop; let the duck
                            // recover so an alarm stays audible.
                            probeDeep = false;
                            probeExternal();
                        }
                    }
                } else if (clock >= holdUntil) {
                    // Hold over: recover (tau 50 ms) towards 1; the gain cap stays. A later
                    // detection starts a new PROBE and, if confirmed, a new event.
                    duckDown = false;
                    feedbackState = FEEDBACK_IDLE;
                }
                break;
        }
    }

    /** Records the tracked-bin level of this frame; returns its index s, or -1 if full. */
    private int recordProbeLevel(FeedbackDetector d) {
        int s = probeFrames;
        if (PRE_FRAMES + s >= probeLevels.length) return -1;
        probeLevels[PRE_FRAMES + s] = d.binLevelDb(trackBin);
        probeFrames++;
        return s;
    }

    private static int segmentFrames(int lag) {
        return Math.max(MIN_SEGMENT_FRAMES, Math.min(SEGMENT_FRAMES, lag));
    }

    /**
     * Jump of the loop-difference e[i] = L[i] - L[i - lag] across {@code boundary}: mean
     * over [boundary + SMEAR_FRAMES, + m) minus mean over [boundary - m, boundary). NaN if
     * either segment spreads by more than SEGMENT_SPREAD_DB (not a clean step at this lag).
     * Allocation-free.
     */
    private float loopJump(int lag, int boundary, int m) {
        float before = 0f, after = 0f;
        float bMin = Float.MAX_VALUE, bMax = -Float.MAX_VALUE;
        float aMin = Float.MAX_VALUE, aMax = -Float.MAX_VALUE;
        for (int k = 0; k < m; k++) {
            int i = boundary - m + k;
            float e = probeLevels[PRE_FRAMES + i] - probeLevels[PRE_FRAMES + i - lag];
            before += e;
            bMin = Math.min(bMin, e);
            bMax = Math.max(bMax, e);
            int ia = boundary + SMEAR_FRAMES + k;
            float ea = probeLevels[PRE_FRAMES + ia] - probeLevels[PRE_FRAMES + ia - lag];
            after += ea;
            aMin = Math.min(aMin, ea);
            aMax = Math.max(aMax, ea);
        }
        if (bMax - bMin > SEGMENT_SPREAD_DB || aMax - aMin > SEGMENT_SPREAD_DB) return Float.NaN;
        return (after - before) / m;
    }

    /** D-6: input peak >= -6 dBFS or estimated output >= -18 dBFS. */
    private boolean deepEligible(FeedbackDetector d, int bin) {
        float levelDb = d.peakLevelDb();
        return levelDb >= DEEP_INPUT_MIN_DB || levelDb + outputOffsetDb(bin) >= DEEP_OUTPUT_MIN_DB;
    }

    /**
     * True if {@code bin} is remembered as external and its current onset should not be
     * probed: not persistently present (presence escape) and not growing (growth escape:
     * FREQ_RISE_ESCAPE_DB above the lowest level since the onset started).
     */
    private boolean rememberedQuiet(FeedbackDetector d, int bin) {
        for (int i = 0; i < FREQ_MEMORY_SLOTS; i++) {
            if (memBin[i] >= 0 && Math.abs(bin - memBin[i]) <= LOCK_BIN_TOLERANCE) {
                if (memPresence[i] >= FREQ_PRESENCE_ESCAPE) return false;
                float level = d.binLevelDb(bin);
                if (!memOnset[i]) {
                    memOnset[i] = true;
                    memOnsetMin[i] = level;
                    return true;
                }
                memOnsetMin[i] = Math.min(memOnsetMin[i], level);
                return level < memOnsetMin[i] + FREQ_RISE_ESCAPE_DB;
            }
        }
        return false;
    }

    private boolean isRemembered(int bin) {
        for (int i = 0; i < FREQ_MEMORY_SLOTS; i++) {
            if (memBin[i] >= 0 && Math.abs(bin - memBin[i]) <= LOCK_BIN_TOLERANCE) return true;
        }
        return false;
    }

    /** Remembers {@code bin} as external (refreshes a matching slot, else the oldest). */
    private void remember(int bin) {
        if (memorySamples <= 0 || bin < 0) return;
        int slot = -1;
        for (int i = 0; i < FREQ_MEMORY_SLOTS; i++) {
            if (memBin[i] >= 0 && Math.abs(bin - memBin[i]) <= LOCK_BIN_TOLERANCE) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            slot = 0;
            for (int i = 0; i < FREQ_MEMORY_SLOTS; i++) {
                if (memBin[i] < 0) {
                    slot = i;
                    break;
                }
                if (memLastSeen[i] < memLastSeen[slot]) slot = i;
            }
            memPresence[slot] = 0f;
            memOnset[slot] = false;
        }
        memBin[slot] = bin;
        memLastSeen[slot] = clock;
    }

    /** A confirmation on {@code bin}: it is feedback, so forget it as external. */
    private void forget(int bin) {
        for (int i = 0; i < FREQ_MEMORY_SLOTS; i++) {
            if (memBin[i] >= 0 && Math.abs(bin - memBin[i]) <= LOCK_BIN_TOLERANCE) memBin[i] = -1;
        }
    }

    /**
     * No causal evidence: external sound. Recover quickly (tau 50 ms), reduce nothing,
     * count nothing; ignore this tone until it ends, or until the re-probe wait passes.
     * D-9 (decided 2026-12-23): every failed (re-)probe of the same tone (-12 or -24 dB)
     * doubles the wait, 1 -> 2 -> 4 s (cap 4 s); an interruption of the tone (>= 2 frames
     * without a candidate near it) resets it. v0.5: a stop verification that ends
     * "external" and an S-a release also end here (same tone lock and back-off).
     */
    private void probeExternal() {
        pendingMemBin = trackBin; // remembered only if it ends soon (beep-like), see IDLE
        feedbackState = FEEDBACK_IDLE;
        duckDown = false;
        duckRampUp = false;
        long wait = reprobeSamples << Math.min(reprobeFailures, 30);
        reprobeFailures++;
        lastProbeWasDeep = probeDeep;
        lockBin = trackBin;
        lockSince = clock;
        lockUntil = clock + Math.min(wait, Math.round(REPROBE_MAX_SECONDS * (double) sampleRate));
        lockMisses = 0;
        externalCount++;
    }

    /**
     * Confirmed feedback. S-b (third confirmation within 60 s), S-c (makeup gain already
     * 0 dB) or a confirmation of an armed tone no longer stop at once (v0.5): the
     * confirmation becomes pending (its -6 dB applies as a clamp, C-2) and the stop needs
     * the mute verification. Otherwise: count and cap the makeup gain 6 dB lower.
     */
    private void confirm() {
        // Section 0.5.3: a confirmation of a remembered (once external) frequency is verified
        // strictly: no D^ re-search, no D^/2 branch.
        strictBin = isRemembered(trackBin) ? trackBin : -1;
        forget(trackBin);
        int cause = STOP_NONE;
        if (confirmOlder >= 0 && clock - confirmOlder <= repeatWindowSamples) {
            cause = STOP_REPEATED;
        } else if (gainTargetDb <= 1e-3f) {
            cause = STOP_GAIN_ZERO;
        }
        boolean armedTone = armedBin >= 0 && Math.abs(trackBin - armedBin) <= LOCK_BIN_TOLERANCE;
        if (cause == STOP_NONE && armedTone) cause = armedCause;
        if (cause != STOP_NONE && (pendingEvent || verificationAllowed(trackBin, (int) loopDelay))) {
            if (!pendingEvent) {
                pendingEvent = true;
                verifyCapDb = Math.max(0, (int) Math.floor(gainTargetDb - FEEDBACK_GAIN_STEP_DB + 1e-3f));
                recomputeGainTarget();
            }
            boolean gone = armedTone && armedGone;
            enterHold();
            if (verificationAllowed(trackBin, (int) loopDelay) && tonePresent(detector, trackBin)
                    && preWindowSteady(trackBin, probeStartFrame, (int) loopDelay)) {
                startVerification(cause, (int) loopDelay, gone);
            } else {
                arm(cause, (int) loopDelay, gone);
            }
            return;
        }
        // C-4 back-off / budget blocks the verification: a normal event (reviewer (3): a
        // cancelled S-b / S-c still takes its -6 dB).
        countEvent();
        enterHold();
    }

    /** Counts a confirmed event and caps the makeup gain 6 dB lower (policy permitting). */
    private void countEvent() {
        prevCapDb = capDb;
        prevCapActive = capActive;
        confirmOlder = confirmNewer;
        confirmNewer = clock;
        eventCount++;
        if (cancelPolicy == MUTE_CANCEL_NO_ACCUMULATE && backoffActive(trackBin)) return;
        capDb = Math.max(0, (int) Math.floor(gainTargetDb - FEEDBACK_GAIN_STEP_DB + 1e-3f));
        capActive = true;
        recomputeGainTarget();
    }

    private void enterHold() {
        feedbackState = FEEDBACK_CONFIRMED;
        confirmTime = clock;
        holdUntil = clock + holdSamples;
        duckDown = true;
        persistentSince = -1;
    }

    /**
     * Makeup gain target from the clamped snapshot, the feedback cap and the pending
     * clamp. The applied gain drops at once; a higher target (retracted cap) is reached
     * by the normal tau 50 ms rise.
     */
    private void recomputeGainTarget() {
        float db = snapshotGainDb;
        if (capActive) db = Math.min(db, capDb);
        if (verifyCapDb >= 0) db = Math.min(db, verifyCapDb);
        gainTargetDb = db;
        gainTarget = (float) Math.pow(10, db / 20f);
        gain = Math.min(gain, gainTarget);
    }

    private void arm(int cause, int lag, boolean gone) {
        armedBin = trackBin;
        armedCause = cause;
        armedLag = lag;
        armedGone = gone;
        armedUntil = clock + armSamples;
    }

    /** Arm time over (feedback solved or never verifiable): a pending confirmation counts. */
    private void disarm() {
        armedBin = -1;
        armedGone = false;
        if (pendingEvent) resolvePending(false);
    }

    /** Ends a pending S-b / S-c confirmation that did not stop: count it (policy permitting). */
    private void resolvePending(boolean external) {
        pendingEvent = false;
        verifyCapDb = -1;
        recomputeGainTarget();
        if (external && cancelPolicy == MUTE_CANCEL_RETRACT) return;
        countEvent();
    }

    /**
     * v0.5 stop verification. Mute 1 now (5 ms raised cosine), restore after D^ + 40 ms
     * to at most the confirmed level (the duck stays at its floor, C-2), mute 2 after
     * another D^ + 40 ms (C-1). Allocation-free.
     */
    private void startVerification(int cause, int lag, boolean afterGone) {
        verifyCause = cause;
        verifyLag = Math.max(1, lag);
        verifySegment = Math.min(verifyLag + muteExtraFrames, muteMaxFrames);
        verifyMute2 = 2 * verifySegment;
        verifyFrame = 0;
        verifyPhase2 = false;
        verifyReappeared = false;
        verifyOtherTone = false;
        verifySearching = false;
        verifyRun = 0;
        verifyRef = detector.binLevelDb(trackBin);
        verifyAfterGone = afterGone;
        feedbackState = FEEDBACK_VERIFY;
        duckRampUp = false;
        if (duckFloor > DUCK_GAIN) setDuckFloor(DUCK_GAIN);
        duckDown = true;
        muted = true;
        verifyCount++;
    }

    /**
     * One analysis frame of the verification (frame s after its start). For a mute
     * starting at frame a and D^ = L frames, allowing +-1 frame on D^, the 10.7 ms window
     * and the 5 ms ramp:
     * <ul>
     * <li>frames a+L+5 .. a+seg+L-1 cannot hear any loop signal whatever the loop gain:
     *     they must ALL be silent (anything there is external);</li>
     * <li>causal onset (B-2, review round 4): the continuous silence that covers them must
     *     have STARTED at a+L-1 .. a+L+5. A tone that fell silent earlier (before the mute
     *     could act, or before the verification) is external. Frames before a+L-1 are not
     *     required to be loud: in long loops the probe's own -12 / -6 dB steps recirculate
     *     every D, so a short dip there is not evidence of anything.</li>
     * </ul>
     * Mute 2 runs only if the tone came back ("present"); if the causal silence of mute 1
     * simply continued until mute 2 ("gone", e.g. a short loop whose loop gain at the
     * restore level is below 1), the stop is armed and the next detection verifies again.
     * D^ re-measurement (B-1): if the D^ window is not silent, a later notch (onset - 3
     * >= D^ + 2, within 300 ms, at least seg - 5 frames long) is accepted as the true loop
     * delay; an earlier one never is (a measured D^ cannot be too long: the DOWN stage
     * cannot see a step before the loop delay).
     */
    private void verifyStep(FeedbackDetector d) {
        int s = ++verifyFrame;
        float level = d.binLevelDb(trackBin);
        boolean silent = level <= verifyRef - MUTE_DROP_DB || !d.binTonal(trackBin, CONFIRM_TONAL_DB);
        int lag = verifyLag;
        int seg = verifySegment;
        int rel = verifyPhase2 ? s - verifyMute2 : s;
        // Continuous silent run of the current mute (frames relative to its start).
        int notch = -1;
        if (silent) {
            if (verifyRun++ == 0) verifyRunStart = rel;
        } else {
            if (verifyRun >= seg - 5) notch = verifyRunStart;
            verifyRun = 0;
        }
        boolean causalOnset = verifyRun > 0 && onsetNear(verifyRunStart, lag);
        if (!verifyPhase2 && silent && d.shapeOk() && Math.abs(d.peakBin() - trackBin) > LOCK_BIN_TOLERANCE
                && d.peakLevelDb() >= verifyRef - MUTE_DROP_DB) {
            verifyOtherTone = true;
        }
        // The DOWN stage can lock onto twice the loop delay (e_j also steps at j = 2 D):
        // in mute 1 of a first verification, an onset at D^ / 2 is causal for D = D^ / 2.
        int half = (lag + 1) / 2;
        // Section 0.5.3: with frequency memory on, every verification is strict (no D^
        // re-search, no D^/2 branch): the scans showed the re-search as the path of all
        // new coincidental stops.
        boolean strict = memorySamples > 0 || (strictBin >= 0 && Math.abs(trackBin - strictBin) <= LOCK_BIN_TOLERANCE);
        boolean halfOnset = !strict && !verifyPhase2 && !verifyAfterGone && lag >= 4 && verifyRun > 0
                && !causalOnset && onsetNear(verifyRunStart, half);
        if (!verifyPhase2) {
            if (s == seg) muted = false;
            if (verifySearching) {
                if (notch >= 0 && notch - 3 >= lag + 2 && notch - 3 <= maxLagFrames) {
                    startMute2(notch - 3, level);
                } else if (s > maxLagFrames + seg + 5) {
                    verifyEnd(VERIFY_EXTERNAL);
                }
                return;
            }
            if (s == verifyMute2) {
                if (!silent) {
                    startMute2(lag, level);
                } else {
                    // Gone only if the causal silence of mute 1 never ended.
                    if (halfOnset && !verifyReappeared) verifyLag = half; // armed with the true D
                    // Section 0.5.3 (memory on): another tone appearing while the tracked one
                    // is silent means a sound that changed pitch, not a dying howl.
                    boolean otherTone = memorySamples > 0 && verifyOtherTone;
                    verifyEnd((causalOnset || halfOnset) && !verifyReappeared && !otherTone ? VERIFY_GONE : VERIFY_EXTERNAL);
                }
                return;
            }
            if (s >= lag + 5 && s <= seg + lag - 1) {
                if (!silent) {
                    // Not silent where the loop cannot reach the microphone at D^: external,
                    // unless the notch shows up later (D^ measured too short). Strict
                    // (remembered frequency): no re-search, external.
                    if (strict) {
                        verifyEnd(VERIFY_EXTERNAL);
                    } else {
                        verifySearching = true;
                    }
                } else if (s == seg + lag - 1) {
                    if (halfOnset) {
                        verifyLag = half; // mute 2 / re-verification use the true D
                    } else if (!causalOnset) {
                        verifyEnd(VERIFY_EXTERNAL); // fell silent before the causal time
                    }
                }
                return;
            }
            if (s > seg + lag - 1 && !silent) verifyReappeared = true;
            return;
        }
        if (s == verifyMute2 + seg) muted = false;
        if (rel >= lag + 5 && rel <= seg + lag - 1) {
            if (!silent) {
                verifyEnd(VERIFY_EXTERNAL);
            } else if (rel == seg + lag - 1) {
                verifyEnd(causalOnset ? VERIFY_PASS : VERIFY_EXTERNAL);
            }
        }
    }

    /** Causal onset: the continuous silence began at D - 1 .. D + 5 frames after the mute started. */
    private static boolean onsetNear(int start, int lag) {
        return start >= lag - 1 && start <= lag + 5;
    }

    /** The tracked tone is there to be tested: tonal and above the input gate (-60 dBFS). */
    private static boolean tonePresent(FeedbackDetector d, int bin) {
        return d.binTonal(bin, CONFIRM_TONAL_DB) && d.binLevelDb(bin) >= FeedbackDetector.INPUT_GATE_DB;
    }

    private boolean verifySearching;
    private int verifyRun;
    private int verifyRunStart;

    /** Starts mute 2 now (the tone is present) for loop delay {@code lag} frames (C-1). */
    private void startMute2(int lag, float level) {
        verifyPhase2 = true;
        verifySearching = false;
        verifyLag = lag;
        verifySegment = Math.min(lag + muteExtraFrames, muteMaxFrames);
        verifyMute2 = verifyFrame;
        verifyRef = level;
        verifyRun = 0;
        muted = true;
    }

    private static final int VERIFY_PASS = 0;
    private static final int VERIFY_GONE = 1;
    private static final int VERIFY_EXTERNAL = 2;
    private boolean verifyReappeared;
    /** Section 0.5.3: a different tonal peak (within MUTE_DROP_DB of the reference) seen while silent. */
    private boolean verifyOtherTone;

    private void verifyEnd(int result) {
        if (result == VERIFY_PASS || (result == VERIFY_GONE && verifyAfterGone)) {
            // Causal silence shown twice: the stop is justified. A pending confirmation is
            // not counted (as in v0.3, the stopping confirmation never is).
            pendingEvent = false;
            requestStop(verifyCause);
            return;
        }
        muted = false;
        if (result == VERIFY_GONE) {
            // Vanished exactly at D^ and stayed away: arm, hold, and verify again the next
            // time the same tone is detected (it regrows once the duck recovers).
            arm(verifyCause, verifyLag, true);
            enterHold();
            return;
        }
        // External: no stop. Policy for this confirmation's -6 dB (default RETRACT, lead's
        // ruling 2026-12-24). C4-c: the duck is released by probeExternal() with the D-3 tau
        // 50 ms rise (no step); the mute already ramped out (5 ms raised cosine).
        verifyExternalCount++;
        armedBin = -1;
        armedGone = false;
        if (pendingEvent) {
            resolvePending(true);
        } else if (cancelPolicy == MUTE_CANCEL_RETRACT) {
            capDb = prevCapDb;
            capActive = prevCapActive;
            recomputeGainTarget();
        }
        // C-4 back-off for this tone: 4 s, doubling, cap MUTE_BACKOFF_MAX_SECONDS (16 s).
        if (backoffBin >= 0 && Math.abs(trackBin - backoffBin) <= LOCK_BIN_TOLERANCE) {
            backoffExponent = Math.min(backoffExponent + 1, 20);
        } else {
            backoffExponent = 0;
        }
        backoffBin = trackBin;
        backoffLastSeen = clock;
        backoffUntil = clock + Math.min(backoffMinSamples << backoffExponent, backoffMaxSamples);
        probeDeep = false;
        probeExternal();
    }

    private boolean backoffActive(int bin) {
        return backoffBin >= 0 && Math.abs(bin - backoffBin) <= LOCK_BIN_TOLERANCE && clock < backoffUntil;
    }

    /**
     * C-4 / C4-a: not backed off for this tone, and the global budget allows one more
     * verification at loop delay {@code lag}. The budget counts the ACTUAL samples with
     * the mute multiplier below 1 (ramps included) in a sliding 60 s window; the next
     * verification is counted at its worst case (mute 1 plus the longest mute 2 the D^
     * search may choose, plus both ramps out). A long D^ is therefore postponed by the
     * budget, never shortened; a refused verification only postpones (C4-b: no stop
     * without verification, duck and clip unchanged).
     */
    private boolean verificationAllowed(int bin, int lag) {
        if (backoffActive(bin)) return false;
        long planned = (long) (Math.min(Math.max(1, lag) + muteExtraFrames, muteMaxFrames)
                + Math.min(maxLagFrames + muteExtraFrames, muteMaxFrames)) * detector.hop
                + 2L * (muteRamp.length - 1);
        return muteWindowSum + planned <= budgetSamples;
    }

    /**
     * True if the tone at {@code bin} did not dip by PRE_DIP_DB or more (a fall from an
     * earlier frame) within the last PRE_WINDOW_FRAMES - D^ frames ending at
     * {@code endFrame} (the silent window of the verification, D^ + 3 frames, covers the
     * rest of 100 ms). Each frame's level is the maximum over itself and the D^ frames
     * before it: multi-mode feedback beats with period D^ (mode spacing 1 / D), which this
     * removes; an external dip long enough to fill the silent window (>= D^ + 3 frames) is
     * at least 2 frames longer than this maximum and still shows. A frame without a
     * candidate near the bin counts at the band mean level (absent), so growth (absent,
     * then present) is not a dip. Allocation-free.
     *
     * <p>N2 (review round 4): for D^ >= PRE_WINDOW_FRAMES (100 ms) no pre-window frame is
     * evaluated and this returns true BY DESIGN: the silent window alone (D^ + 3 frames
     * >= 115 ms of continuous silence with a causal onset) already exceeds one period of
     * any modulation >= 10 Hz. If a needed history frame is missing (only right after the
     * processor started) this returns false (no verification yet).
     */
    private boolean preWindowSteady(int bin, long endFrame, int lag) {
        int span = Math.max(1, lag);
        float runMax = -Float.MAX_VALUE;
        for (long k = endFrame - Math.max(0, PRE_WINDOW_FRAMES - lag) + 1; k <= endFrame; k++) {
            float level = -Float.MAX_VALUE;
            for (long j = k - span; j <= k; j++) {
                if (j < 0 || frameIndex - j >= histBin.length) return false;
                level = Math.max(level, toneLevel(j, bin));
            }
            runMax = Math.max(runMax, level);
            if (runMax - level >= PRE_DIP_DB) return false;
        }
        return true;
    }

    /** History level of the tone at {@code bin} in frame {@code k} (band mean if absent). */
    private float toneLevel(long k, int bin) {
        int i = (int) (k % histBin.length);
        return histBin[i] >= 0 && Math.abs(histBin[i] - bin) <= LOCK_BIN_TOLERANCE ? histPeak[i] : histMean[i];
    }

    /** Latches the stop request; the duck then ramps to 0 (only ever quieter). */
    private void requestStop(int cause) {
        stopRequested = true;
        stopCause = cause;
        duckRampUp = false;
        setDuckFloor(0f);
        duckDown = true;
    }

    /** New duck floor in (0, 1); the linear ramp from 1 to it takes DUCK_RAMP_SECONDS. */
    private void setDuckFloor(float floor) {
        duckFloor = floor;
        duckStep = (1f - floor) / rampSamples;
    }

    /**
     * Estimated gain from the analysed (high-passed) input to the pre-duck output at
     * {@code bin}: current EQ response + smoothed makeup gain + current compressor gain.
     * The stereo trim (-3 dB) and balance are deliberately left out (overestimates the
     * output, i.e. errs towards probing). Allocation-free; once per analysis frame.
     */
    private float outputOffsetDb(int bin) {
        double c1 = detector.cos(bin), s1 = detector.sin(bin);
        double c2 = detector.cos(2 * bin), s2 = detector.sin(2 * bin);
        double eq = low.filter.magnitudeSquared(c1, s1, c2, s2)
                * mid.filter.magnitudeSquared(c1, s1, c2, s2)
                * high.filter.magnitudeSquared(c1, s1, c2, s2);
        double db = 10 * Math.log10(Math.max(eq, 1e-30)) + 20 * Math.log10(Math.max(gain, 1e-9f));
        if (envelope > COMPRESSOR_THRESHOLD) {
            db += -0.75 * 20 * Math.log10(envelope / COMPRESSOR_THRESHOLD);
        }
        return (float) db;
    }

    /**
     * Raised-cosine fade-in multiplier for the next sample, then advances:
     * 0.5 * (1 - cos(pi * n / N)) for n in [0, N), exactly 1 from n = N on.
     * Always in [0, 1] and non-decreasing (Math.cos is semi-monotonic on [0, pi]).
     */
    private float nextFade() {
        float fade = fadeAt(fadePosition);
        if (fadePosition < fadeLength) fadePosition++;
        return fade;
    }

    /**
     * Single source of the fade curve, shared by {@link #nextFade} (audio path) and
     * {@link #fadeGain} (test view) so the two can never drift apart.
     */
    private float fadeAt(int position) {
        if (position >= fadeLength) return 1f;
        float fade = (float) (0.5 * (1 - Math.cos(Math.PI * position / fadeLength)));
        return Math.max(0f, Math.min(1f, fade));
    }

    /**
     * One one-pole step from {@code actual} towards {@code target}: coefficient
     * {@code rise} when moving up (louder), {@code fall} when moving down. The result
     * always lies in [min(actual, target), max(actual, target)] (explicitly clamped,
     * so float rounding can never overshoot) and snaps to the target once closer than
     * {@code snap}, or when float rounding stalls the step (next == actual; the gap is
     * then below ulp / (2 * step), e.g. about 0.0006 dB at +18 dB with the 50 ms rise).
     * Allocation-free.
     */
    static float approach(float actual, float target, float rise, float fall, float snap) {
        if (actual == target) return target;
        if (target > actual) {
            float next = actual + (target - actual) * rise;
            return (next >= target || next <= actual || target - next < snap) ? target : next;
        }
        float next = actual + (target - actual) * fall;
        return (next <= target || next >= actual || next - target < snap) ? target : next;
    }

    /** 1 - exp(-samples / (tau * fs)): one-pole step for {@code samples} samples. */
    private static float onePoleStep(int samples, float tauSeconds, int rate) {
        return (float) (1 - Math.exp(-samples / (tauSeconds * (double) rate)));
    }

    // Read-only views for the JVM tests (no side effects).
    float fadeGain() {
        return fadeAt(fadePosition);
    }

    float smoothedGain() {
        return gain;
    }

    float smoothedLeftGain() {
        return leftGain;
    }

    float smoothedRightGain() {
        return rightGain;
    }

    /** Applied (smoothed) EQ dB: band 0 = 250 Hz, 1 = 1 kHz, 2 = 4 kHz. */
    float smoothedEqDb(int band) {
        return band == 0 ? low.current : band == 1 ? mid.current : high.current;
    }

    // ---- Feedback query interface (audio thread; allocation-free; no side effects) ----
    // Intended for the next stage: AudioEngine polls these after processStereo on the
    // audio thread and hands the result to the main thread itself.

    /**
     * Number of confirmed feedback events so far (each one asked for a permanent 6 dB
     * makeup gain reduction). Monotonic; does not increase on the stopping confirmation.
     */
    int feedbackEventCount() {
        return eventCount;
    }

    /**
     * Makeup gain (whole dB, >= 0) requested by the latest confirmed event, or -1 if
     * none yet. The processor already applies it as a cap until a snapshot at or
     * below it arrives.
     */
    int feedbackGainCapDb() {
        return capDb;
    }

    /** True once S-a, S-b or S-c fired; latched. The output then ramps to silence. */
    boolean feedbackStopRequested() {
        return stopRequested;
    }

    /** {@link #STOP_NONE}, {@link #STOP_PERSISTENT}, {@link #STOP_REPEATED} or {@link #STOP_GAIN_ZERO}. */
    int feedbackStopCause() {
        return stopCause;
    }

    // Test views.
    float duckGain() {
        return duck;
    }

    int feedbackState() {
        return feedbackState;
    }

    int feedbackProbeCount() {
        return probeCount;
    }

    int feedbackExternalCount() {
        return externalCount;
    }

    /** Sample index (1-based clock) at which the latest PROBE started, or -1. */
    long feedbackLastProbeSample() {
        return probeStart;
    }

    /** v0.5: mute verifications started / ended "external"; samples spent muted. */
    int feedbackVerifyCount() {
        return verifyCount;
    }

    int feedbackVerifyExternalCount() {
        return verifyExternalCount;
    }

    long feedbackMutedSamples() {
        return mutedSamples;
    }

    /** C4-a: actual muted samples in the current sliding 60 s window. */
    long feedbackMuteWindowSamples() {
        return muteWindowSum;
    }

    /** Loop delay D^ (analysis frames) measured by the latest DOWN stage. */
    int feedbackLoopDelayFrames() {
        return (int) loopDelay;
    }

    /** Onsets not probed because their frequency was remembered as external. */
    int feedbackMemorySuppressedCount() {
        return memorySuppressed;
    }

    /**
     * TEST / HARNESS ONLY (AudioEngine never calls it): frequency memory length in seconds
     * (0 = off) for parameter sweeps. Default FREQ_MEMORY_SECONDS.
     */
    void setFrequencyMemorySeconds(float seconds) {
        memorySamples = Math.round(Math.max(0f, seconds) * (double) sampleRate);
        if (memorySamples <= 0) java.util.Arrays.fill(memBin, -1);
    }

    /** TEST / HARNESS ONLY (candidate 2 evaluation): first -12 dB probe depth, positive dB. */
    void setFirstProbeDepthDb(float db) {
        firstProbeDepthDb = db;
    }

    /** Current mute multiplier (1 when not muting). */
    float muteGain() {
        return muteRamp[mutePos];
    }

    /**
     * TEST / HARNESS ONLY (AudioEngine never calls it): policy for the -6 dB of a
     * confirmation whose stop verification ended "external". Default RETRACT (lead's ruling 2026-12-24).
     */
    void setMuteCancelPolicy(int policy) {
        cancelPolicy = policy;
    }

    /** Samples processed so far by the mono chain. */
    long processedSamples() {
        return clock;
    }

    /** FFT bin of the latest probed tone, or -1 (bin width = sampleRate / 512). */
    int feedbackTrackBin() {
        return trackBin;
    }

    /** Stereo trim actually applied: clamped to [STEREO_TRIM_MIN_DB, 0]; NaN/Inf become 0. */
    static float effectiveStereoTrimDb(float trimDb) {
        return clampDb(trimDb, STEREO_TRIM_MIN_DB, 0f);
    }

    /** Linear gain for a dB value; anything at or above 0 dB (or NaN) is forced to 1. */
    private static float attenuation(float db) {
        if (!(db < 0f)) return 1f;
        return Math.min(1f, (float) Math.pow(10, db / 20));
    }

    /** Clamps {@code db} to [min, max]; NaN and infinities become 0 dB. Allocation-free. */
    private static float clampDb(float db, float min, float max) {
        if (Float.isNaN(db) || Float.isInfinite(db)) return 0f;
        return Math.max(min, Math.min(max, db));
    }

    /**
     * Peak EQ band whose applied dB ({@link #current}) follows {@link #target} in
     * one-pole steps of EQ_UPDATE_INTERVAL samples; coefficients are re-derived only
     * when {@link #current} changes. Both values always stay within +-EQ_LIMIT_DB
     * because current only moves between its previous value and a clamped target.
     * sin(w) / 2 and cos(w) depend only on the fixed centre frequency, so they are
     * computed once here; a coefficient update only evaluates Math.pow for the gain.
     */
    private final class PeakBand {
        private final Biquad filter = new Biquad();
        /** sin(w) / 2 with w = 2 * pi * frequency / sampleRate (Q = 1). */
        private final double alpha;
        /** cos(w). */
        private final double cos;
        float target;
        float current;

        PeakBand(double frequency) {
            double w = 2 * Math.PI * frequency / sampleRate;
            alpha = Math.sin(w) / 2;
            cos = Math.cos(w);
            filter.peak(alpha, cos, 0);
        }

        void snap() {
            current = target;
            filter.peak(alpha, cos, current);
        }

        /** Advances one EQ update; returns true while still moving. */
        boolean step() {
            if (current == target) return false;
            current = approach(current, target, eqRiseStep, eqFallStep, EQ_SNAP_DB);
            filter.peak(alpha, cos, current);
            return current != target;
        }

        float process(float input) {
            return filter.process(input);
        }
    }

    private static final class Biquad {
        private double b0, b1, b2, a1, a2, x1, x2, y1, y2;

        void highPass(int rate, double frequency) {
            double w = 2 * Math.PI * frequency / rate;
            double cos = Math.cos(w);
            double alpha = Math.sin(w) / (2 * Math.sqrt(0.5));
            set((1 + cos) / 2, -(1 + cos), (1 + cos) / 2,
                    1 + alpha, -2 * cos, 1 - alpha);
        }

        /** RBJ peak with precomputed alpha = sin(w) / 2 and cos = cos(w). */
        void peak(double alpha, double cos, double db) {
            double a = Math.pow(10, db / 40);
            set(1 + alpha * a, -2 * cos, 1 - alpha * a,
                    1 + alpha / a, -2 * cos, 1 - alpha / a);
        }

        /** |H(e^jw)|^2 given cos/sin of w and 2w. Allocation-free. */
        double magnitudeSquared(double c1, double s1, double c2, double s2) {
            double nr = b0 + b1 * c1 + b2 * c2, ni = b1 * s1 + b2 * s2;
            double dr = 1 + a1 * c1 + a2 * c2, di = a1 * s1 + a2 * s2;
            return (nr * nr + ni * ni) / (dr * dr + di * di);
        }

        private void set(double b0, double b1, double b2, double a0, double a1, double a2) {
            this.b0 = b0 / a0;
            this.b1 = b1 / a0;
            this.b2 = b2 / a0;
            this.a1 = a1 / a0;
            this.a2 = a2 / a0;
        }

        float process(float input) {
            double output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1;
            x1 = input;
            y2 = y1;
            y1 = output;
            return (float) output;
        }
    }

    /**
     * Side-chain spectral peak detector (proposal v0.2 section 1). Every {@link #HOP}
     * samples it windows the latest {@link #N} high-passed input samples (Hann), runs an
     * in-place radix-2 FFT and evaluates, in 300 Hz..10 kHz: peak-to-average (PAPR),
     * peak-to-neighbour (PNPR, +-3..+-12 bins) and peak-to-harmonic (PHPR: 2nd harmonic
     * and sub-harmonic) ratios. {@link #track} adds the persistence (M frames within
     * +-1 bin) and non-decay conditions. All arrays are allocated in the constructor;
     * {@link #push} and every query are allocation-free. Thresholds need device tuning.
     */
    static final class FeedbackDetector {
        static final int N = 512;
        static final float PAPR_DB = 10f;
        static final float PNPR_DB = 20f;
        static final float PHPR_DB = 12f;
        static final int NEIGHBOUR_MIN = 3;
        static final int NEIGHBOUR_MAX = 12;
        static final int PERSIST_FRAMES = 4;
        static final int FREQUENCY_TOLERANCE_BINS = 1;
        static final float NON_DECAY_DB = 3f;
        /** B-1: input floor (dBFS peak amplitude at the analysed input). */
        static final float INPUT_GATE_DB = -60f;
        /** B-1: estimated pre-duck output level gate (dBFS); ceiling is -12 dBFS. */
        static final float OUTPUT_GATE_DB = -30f;
        /** 10 * log10 of the amplitude scale (N / 4)^2 for a Hann window. */
        private static final float AMPLITUDE_DB = (float) (20 * Math.log10(N / 4.0));

        final int hop;
        private final int bandLow;
        private final int bandHigh;
        private final float[] ring = new float[N];
        private final float[] window = new float[N];
        private final float[] re = new float[N];
        private final float[] im = new float[N];
        private final float[] power = new float[N / 2 + 1];
        private final float[] cosTable = new float[N / 2];
        private final float[] sinTable = new float[N / 2];
        private final int[] reverse = new int[N];
        /**
         * The zero-initialised ring counts as already full: a fresh detector behaves
         * exactly like one that has seen digital silence (keeps the "silence prefix is
         * bit-identical to a fresh processor" property the JVM tests rely on).
         */
        private int ringPos;
        private int hopCount;
        // Latest analysis frame.
        private float mean;
        private int peakBin = -1;
        private float peakLevelDb = -200f;
        private boolean shapeOk;
        // Persistence; non-decay compares with the level PERSIST_FRAMES - 1 frames ago.
        private int persist;
        private int persistBin = -1;
        private final float[] history = new float[PERSIST_FRAMES];
        private int historyPos;

        FeedbackDetector(int sampleRate) {
            hop = Math.max(1, Math.round(0.005f * sampleRate));
            bandLow = Math.max(NEIGHBOUR_MIN + 1, (int) Math.ceil(300.0 * N / sampleRate));
            // 2 * bandHigh + 1 must stay inside the twiddle and power tables.
            bandHigh = Math.min(N / 4 - 1, (int) Math.floor(10000.0 * N / sampleRate));
            for (int i = 0; i < N; i++) window[i] = (float) (0.5 * (1 - Math.cos(2 * Math.PI * i / N)));
            for (int k = 0; k < N / 2; k++) {
                cosTable[k] = (float) Math.cos(2 * Math.PI * k / N);
                sinTable[k] = (float) Math.sin(2 * Math.PI * k / N);
            }
            int bits = Integer.numberOfTrailingZeros(N);
            for (int i = 0; i < N; i++) reverse[i] = Integer.reverse(i) >>> (32 - bits);
        }

        /** Adds one sample; returns true when a new analysis frame was computed. */
        boolean push(float sample) {
            ring[ringPos] = sample;
            ringPos = (ringPos + 1) & (N - 1);
            if (++hopCount < hop) return false;
            hopCount = 0;
            analyse();
            return true;
        }

        private void analyse() {
            for (int i = 0, p = ringPos; i < N; i++, p = (p + 1) & (N - 1)) {
                re[i] = ring[p] * window[i];
                im[i] = 0f;
            }
            fft();
            for (int k = 0; k <= N / 2; k++) power[k] = re[k] * re[k] + im[k] * im[k];
            double sum = 0;
            int best = bandLow;
            for (int k = bandLow; k <= bandHigh; k++) {
                sum += power[k];
                if (power[k] > power[best]) best = k;
            }
            mean = (float) (sum / (bandHigh - bandLow + 1));
            peakBin = best;
            float peak = power[best];
            peakLevelDb = levelDb(peak);
            float neighbour = 0f;
            for (int d = NEIGHBOUR_MIN; d <= NEIGHBOUR_MAX; d++) {
                if (best - d >= 1) neighbour = Math.max(neighbour, power[best - d]);
                if (best + d <= N / 2) neighbour = Math.max(neighbour, power[best + d]);
            }
            float second = max3(2 * best);
            float sub = 0f;
            if (best / 2 >= bandLow) sub = Math.max(max3(best / 2), max3((best + 1) / 2));
            shapeOk = peak > 0f
                    && peak >= mean * dbToPower(PAPR_DB)
                    && peak >= neighbour * dbToPower(PNPR_DB)
                    && peak >= second * dbToPower(PHPR_DB)
                    && peak >= sub * dbToPower(PHPR_DB);
        }

        /**
         * Persistence and non-decay: returns true ("detected") when the gated candidate
         * has held within +-1 bin for PERSIST_FRAMES frames and its level has not fallen
         * by more than NON_DECAY_DB over the last PERSIST_FRAMES - 1 frames (15 ms).
         * The comparison slides, so a tone that steps down and then holds steady at the
         * lower level is detected again after PERSIST_FRAMES - 1 frames.
         */
        boolean track(boolean candidate, int bin) {
            if (!candidate) {
                persist = 0;
                persistBin = -1;
                return false;
            }
            if (persist > 0 && Math.abs(bin - persistBin) <= FREQUENCY_TOLERANCE_BINS) {
                persist++;
            } else {
                persist = 1;
            }
            persistBin = bin;
            // Ring of the last PERSIST_FRAMES candidate levels; after the write the next
            // slot holds the level PERSIST_FRAMES - 1 frames ago (same track once
            // persist >= PERSIST_FRAMES, because only candidate frames are written).
            history[historyPos] = peakLevelDb;
            historyPos = (historyPos + 1) % PERSIST_FRAMES;
            float earlier = history[historyPos];
            return persist >= PERSIST_FRAMES && peakLevelDb >= earlier - NON_DECAY_DB;
        }

        /**
         * Peak level of the candidate frame {@code back} frames before the latest one
         * (0 = latest; valid for back < PERSIST_FRAMES once detected, since detection
         * requires PERSIST_FRAMES consecutive candidate frames).
         */
        float historyLevelDb(int back) {
            return history[((historyPos - 1 - back) % PERSIST_FRAMES + 2 * PERSIST_FRAMES) % PERSIST_FRAMES];
        }

        /** Level (dBFS peak amplitude) of the strongest of bins k-1..k+1. */
        float binLevelDb(int k) {
            return levelDb(max3(k));
        }

        /** True if the strongest of bins k-1..k+1 is at least {@code db} above the band mean. */
        boolean binTonal(int k, float db) {
            return max3(k) >= mean * dbToPower(db) && max3(k) > 0f;
        }

        int peakBin() {
            return peakBin;
        }

        float peakLevelDb() {
            return peakLevelDb;
        }

        /** Band mean level (dBFS per bin, same scale as binLevelDb). */
        float meanLevelDb() {
            return levelDb(mean);
        }

        boolean shapeOk() {
            return shapeOk;
        }

        /** cos(2 pi k / N) for 0 <= k < N / 2. */
        double cos(int k) {
            return cosTable[k];
        }

        double sin(int k) {
            return sinTable[k];
        }

        private float max3(int k) {
            float m = 0f;
            for (int i = k - 1; i <= k + 1; i++) {
                if (i >= 1 && i <= N / 2) m = Math.max(m, power[i]);
            }
            return m;
        }

        private static float levelDb(float p) {
            return (float) (10 * Math.log10(Math.max(p, 1e-30f))) - AMPLITUDE_DB;
        }

        private static float dbToPower(float db) {
            return (float) Math.pow(10, db / 10);
        }

        /** In-place iterative radix-2 FFT of re/im (length N). */
        private void fft() {
            for (int i = 0; i < N; i++) {
                int j = reverse[i];
                if (j > i) {
                    float t = re[i]; re[i] = re[j]; re[j] = t;
                    t = im[i]; im[i] = im[j]; im[j] = t;
                }
            }
            for (int size = 2; size <= N; size <<= 1) {
                int half = size >> 1;
                int step = N / size;
                for (int start = 0; start < N; start += size) {
                    for (int k = 0, t = 0; k < half; k++, t += step) {
                        float c = cosTable[t], s = sinTable[t];
                        int a = start + k, b = a + half;
                        float tr = re[b] * c + im[b] * s;
                        float ti = im[b] * c - re[b] * s;
                        re[b] = re[a] - tr;
                        im[b] = im[a] - ti;
                        re[a] += tr;
                        im[a] += ti;
                    }
                }
            }
        }
    }
}
