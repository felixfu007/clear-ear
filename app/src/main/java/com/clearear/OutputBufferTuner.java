package com.clearear;

/**
 * Pure-Java decision logic for the AudioTrack output buffer size (no Android imports,
 * so it is JVM-testable). It only decides sizes; {@code AudioEngine} applies them with
 * {@code AudioTrack.setBufferSizeInFrames()} on the audio thread under {@code trackLock}
 * and reports the value the system actually granted back through {@link #onApplied}.
 *
 * <p>Invariants (all sizes in output frames):
 * <ul>
 *   <li>The ceiling is the size the track had right after creation, i.e. the pre-tuning
 *       behaviour. Nothing here ever requests more than the ceiling, so output buffer
 *       latency can only stay equal or get lower than before tuning existed.</li>
 *   <li>The floor is {@code max(processing block, device burst)}, clamped to the ceiling.
 *       Nothing here ever requests less than the floor.</li>
 *   <li>Warm-up phase (silence only, before audio starts): sizes only go down. After an
 *       underrun at a trial size it settles on {@code min(lastSafe + step, ceiling)} and
 *       stops searching. An underrun at the initial size stops the search with no change.</li>
 *   <li>Main-loop phase: sizes only go up, one step at a time, and only after underruns in
 *       {@link #MAIN_LOOP_STRIKES} consecutive windows; never above the ceiling.</li>
 *   <li>Buffer size never changes sample values, so no decision here can raise volume.</li>
 * </ul>
 * Not thread-safe: used only by the audio thread. No allocation after construction.
 */
final class OutputBufferTuner {
    static final int NO_CHANGE = -1;
    /** Step used when the device burst is unknown: 96 frames = 2 ms at 48 kHz. */
    static final int DEFAULT_STEP_FRAMES = 96;
    /** Consecutive main-loop windows with underruns required before growing one step. */
    static final int MAIN_LOOP_STRIKES = 2;

    private static final int SEARCHING_BASELINE = 0;
    private static final int SEARCHING_TRIAL = 1;
    private static final int WARMUP_DONE = 2;

    private static final int PENDING_NONE = 0;
    private static final int PENDING_SHRINK = 1;
    private static final int PENDING_SETTLE = 2;
    private static final int PENDING_GROW = 3;

    private final int ceiling;
    private final int floor;
    private final int step;
    /** Above this size trials halve the size; at or below it they go down one step. */
    private final int linearRegion;
    private int current;
    private int lastSafe;
    private int state = SEARCHING_BASELINE;
    private int pending = PENDING_NONE;
    private int strikes;
    private boolean growthExhausted;

    /**
     * @param initialFrames size the track reported right after creation (min of buffer size
     *     and capacity); becomes the ceiling
     * @param blockFrames processing block size (240); the floor is never below it unless
     *     the ceiling itself is smaller
     * @param burstFrames device burst hint ({@code PROPERTY_OUTPUT_FRAMES_PER_BUFFER}), 0 if
     *     unknown
     */
    OutputBufferTuner(int initialFrames, int blockFrames, int burstFrames) {
        if (initialFrames <= 0 || blockFrames <= 0) {
            throw new IllegalArgumentException("frames must be positive");
        }
        int burst = Math.max(burstFrames, 0);
        ceiling = initialFrames;
        floor = Math.min(ceiling, Math.max(blockFrames, burst));
        step = burst > 0 ? burst : DEFAULT_STEP_FRAMES;
        linearRegion = 2 * blockFrames;
        current = initialFrames;
        lastSafe = initialFrames;
    }

    /** Parses {@code AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER}; 0 when absent or invalid. */
    static int parseFrames(String value) {
        if (value == null) return 0;
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    int ceilingFrames() {
        return ceiling;
    }

    int floorFrames() {
        return floor;
    }

    int stepFrames() {
        return step;
    }

    /** Size the track currently has, as last reported through {@link #onApplied}. */
    int currentFrames() {
        return current;
    }

    boolean isWarmupDone() {
        return state == WARMUP_DONE;
    }

    /**
     * Warm-up only. Called after one observation window at {@link #currentFrames()} with the
     * number of underruns that happened during that window. Returns the next size to apply
     * (the caller must then call {@link #onApplied}) or {@link #NO_CHANGE}.
     */
    int onWarmupWindow(int underrunDelta) {
        if (state == WARMUP_DONE) return NO_CHANGE;
        if (underrunDelta > 0) {
            boolean baseline = state == SEARCHING_BASELINE;
            state = WARMUP_DONE;
            if (baseline) return NO_CHANGE;
            return request(Math.min(lastSafe + step, ceiling), PENDING_SETTLE);
        }
        lastSafe = current;
        int next = nextTrial(current);
        if (next == NO_CHANGE) {
            state = WARMUP_DONE;
            return NO_CHANGE;
        }
        state = SEARCHING_TRIAL;
        return request(next, PENDING_SHRINK);
    }

    /**
     * Ends the warm-up search (time budget used up or caller stopping early). An unvalidated
     * trial size is abandoned in favour of the last validated size; returns that size to
     * apply, or {@link #NO_CHANGE}.
     */
    int finishWarmup() {
        boolean trial = state == SEARCHING_TRIAL;
        state = WARMUP_DONE;
        if (!trial) return NO_CHANGE;
        return request(lastSafe, PENDING_SETTLE);
    }

    /**
     * Main loop only. Called once per window with the underruns seen in that window. Returns
     * a larger size to apply (the caller must then call {@link #onApplied}) or
     * {@link #NO_CHANGE}.
     */
    int onMainWindow(int underrunDelta) {
        state = WARMUP_DONE;
        strikes = underrunDelta > 0 ? strikes + 1 : 0;
        if (strikes < MAIN_LOOP_STRIKES) return NO_CHANGE;
        strikes = 0;
        if (growthExhausted || current >= ceiling) return NO_CHANGE;
        return request(Math.min(current + step, ceiling), PENDING_GROW);
    }

    /**
     * Reports the return value of {@code setBufferSizeInFrames()} for the last requested size:
     * the granted size, or a value {@code <= 0} for an error (the track keeps its old size).
     * The system value is authoritative even when it differs from the request.
     */
    void onApplied(int actualFrames) {
        int kind = pending;
        pending = PENDING_NONE;
        if (actualFrames <= 0) {
            if (kind == PENDING_SHRINK) state = WARMUP_DONE;
            if (kind == PENDING_GROW) growthExhausted = true;
            return;
        }
        int previous = current;
        current = actualFrames;
        if (kind == PENDING_SHRINK && actualFrames >= previous) {
            // The system would not go lower; its value is at least the validated one.
            state = WARMUP_DONE;
        }
        if (kind == PENDING_GROW && actualFrames <= previous) growthExhausted = true;
    }

    private int nextTrial(int from) {
        int target = Math.min(from - step, Math.max(linearRegion, from / 2));
        target = Math.max(floor, target);
        return target < from ? target : NO_CHANGE;
    }

    private int request(int frames, int kind) {
        if (frames == current) {
            pending = PENDING_NONE;
            return NO_CHANGE;
        }
        pending = kind;
        return frames;
    }
}
