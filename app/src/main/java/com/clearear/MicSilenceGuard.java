package com.clearear;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Decides when a microphone the system has silenced must end the run (backlog #20).
 *
 * <p>Since Android 10 a capture client can keep "recording" while receiving only zeros
 * because another app, a call or a privacy control has the microphone. The policy is
 * latching: the first confirmed SILENCED report stops the engine, and a later ACTIVE
 * report never revives it. An unknown state is never treated as silenced.
 *
 * <p>Free of android.* imports so it can be JVM-tested; the API 29 calls live in
 * {@link MicSilenceSource29}. {@link #start}, {@link #checkNow} and {@link #close} belong
 * to the audio thread; reports may arrive on any thread.
 */
final class MicSilenceGuard {
    static final String STOPPED = "麥克風正被其他 App 或通話使用，或已被系統關閉，已停止收音。";
    static final String REGISTER_FAILED = "無法監看麥克風使用狀態。";

    enum State { UNKNOWN, ACTIVE, SILENCED }

    interface Observer {
        void onState(State state);
    }

    /** Platform side; exists only where the platform can report silencing (API 29+). */
    interface Source {
        void register(Observer observer);

        void unregister();

        /** Current state; UNKNOWN when the platform has no configuration to report. */
        State query();
    }

    private final Source source;
    private final Runnable onSilenced;
    private final AtomicBoolean reported = new AtomicBoolean();
    private volatile boolean closed;
    private boolean registered;

    /**
     * @param source null when the platform cannot report silencing (API 26-28): the guard
     *        then does nothing and reports UNKNOWN; it never guesses from sample values.
     * @param onSilenced run at most once, on whichever thread delivered the report.
     */
    MicSilenceGuard(Source source, Runnable onSilenced) {
        this.source = source;
        this.onSilenced = onSilenced;
    }

    /** Fails closed: without the callback the main loop would have no detection at all. */
    void start() {
        if (source == null) return;
        try {
            source.register(this::report);
        } catch (RuntimeException e) {
            throw new IllegalStateException(REGISTER_FAILED, e);
        }
        registered = true;
    }

    /**
     * Synchronous check for a microphone that was already silenced when the callback was
     * registered. May be a binder call: warm-up only, never in the per-buffer loop.
     * On SILENCED the caller must itself make sure the run is stopped: another thread may
     * have claimed the report and not finished {@code onSilenced} yet.
     */
    State checkNow() {
        if (source == null) return State.UNKNOWN;
        State state = source.query();
        report(state);
        return state;
    }

    /** Ignores all later reports, then unregisters (only if registration succeeded). */
    void close() {
        closed = true;
        if (!registered) return;
        registered = false;
        source.unregister();
    }

    private void report(State state) {
        if (closed || state != State.SILENCED) return;
        if (reported.compareAndSet(false, true)) onSilenced.run();
    }
}
