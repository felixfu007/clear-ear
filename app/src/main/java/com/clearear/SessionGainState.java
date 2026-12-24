package com.clearear;

/**
 * Pure-Java model of the "放大" gain across listening sessions (backlog #13 phase 2,
 * spec balance-and-safety §4.6, user ruling 2026-12-23: a feedback reduction lasts
 * for the current session only and is never written back to the gain preference).
 * Deliberately free of any android.* import so the transitions can be JVM-tested;
 * ranges and caps come from {@link ControlLimits} and are not redefined here.
 *
 * <p>Three values (spec §4.6.1):
 * <ul>
 *   <li><b>setting</b> ({@link #settingGain}): the user's own "放大", the only value
 *       that may be written to the gain preference;</li>
 *   <li><b>session reduction</b> ({@link #reducedToGain}): the gain after the most recent
 *       confirmed feedback in this session, memory only, {@link #NONE} when absent;</li>
 *   <li><b>actual</b> ({@link #actualGain}): {@code min(setting, reduction)}, or the setting
 *       when there is no reduction. This is what goes into Controls, the slider and the
 *       label.</li>
 * </ul>
 *
 * <p>Instances are immutable; every transition returns a new instance (or {@code this}
 * when nothing changes), so the state can be published through an AtomicReference in
 * the same way as {@code HearingService.CONTROLS}. Transitions that can change the
 * setting return a result carrying an explicit preference write ({@link UserGainResult},
 * {@link ConservativeResult}). The feedback path returns {@link FeedbackResult}, which
 * has no preference-write member at all, and the start/stop transitions return a plain
 * state: invariant I-3 ("the feedback path never writes the gain preference") is a
 * property of the types.
 *
 * <p>The model has no clock input: nothing raises the actual gain over time (I-4).
 * The actual gain grows only through {@link #onUserGain} or when {@link #onStopped}
 * returns to the setting, by which time the engine has stopped.
 *
 * <p>The setting is always kept within ControlLimits' gain range and, while conservative
 * mode is on, at or below the conservative cap. The display text ({@code {pref}} in
 * H-3a/H-4/H-5) is always the current {@link #settingGain}, so it cannot go stale after
 * a conservative-mode change or a drag while stopped.
 */
final class SessionGainState {
    /** "No value" for the session reduction, its starting point and the previous record. */
    static final int NONE = -1;

    enum Phase {
        /** No session (also the state after the service reports it has stopped). */
        STOPPED,
        /** Session running (from the service start, including its "starting" step). */
        RUNNING,
        /** The service is stopping; the engine may still output until it reports stopped. */
        STOPPING
    }

    /** Which N1 text applies (spec §4.3 2026-12-24, §4.6.4, §4.6.5). */
    enum Note {
        HIDDEN,
        /** H-3a: running or stopping with a session reduction. */
        H3A,
        /** H-4: stopped, the last session had a reduction. */
        H4,
        /** H-5: running or stopping without a reduction, right after a session that had one. */
        H5
    }

    private final Phase phase;
    /** Process-wide session token, incremented by {@link #onStart}. */
    private final long session;
    private final boolean conservative;
    private final int setting;
    /** Session reduction (0..GAIN_MAX) or NONE. */
    private final int reduction;
    /** {from} of H-3a: actual gain before the first reduction since the last clear; NONE without a reduction. */
    private final int from;
    /** {from}/{to} of the last session's reduction, for H-4 and H-5; NONE when there is no record. */
    private final int previousFrom, previousTo;
    /** Count of accepted feedback events in this process; never decreases. */
    private final long feedbackSeq;

    private SessionGainState(Phase phase, long session, boolean conservative, int setting,
            int reduction, int from, int previousFrom, int previousTo, long feedbackSeq) {
        this.phase = phase;
        this.session = session;
        this.conservative = conservative;
        this.setting = setting;
        this.reduction = reduction;
        this.from = from;
        this.previousFrom = previousFrom;
        this.previousTo = previousTo;
        this.feedbackSeq = feedbackSeq;
    }

    /** Setting as stored: clamped to the gain range, then capped when conservative. */
    private static int normalizeSetting(int storedGain, boolean conservative) {
        return ControlLimits.capGain(ControlLimits.clampGain(storedGain), conservative);
    }

    /**
     * Process start, or no state exists yet: stopped, no reduction, no previous record
     * (spec §4.6.5 last row: the record is lost when the process is gone).
     *
     * @param storedGain gain read from preferences (clamped and capped here)
     * @param conservative stored conservative mode
     */
    static SessionGainState initial(int storedGain, boolean conservative) {
        return new SessionGainState(Phase.STOPPED, 0L, conservative,
                normalizeSetting(storedGain, conservative), NONE, NONE, NONE, NONE, 0L);
    }

    // --- Transitions --------------------------------------------------------------

    /**
     * Service starts a session, before the AudioEngine is created (spec §4.6.4,
     * BS-22): the session reduction is cleared, the setting is re-read from storage
     * (the same values ControlPreferences.load uses), and a fresh session token is
     * issued; the service passes {@link #session} to the later events of this session.
     * If the last session had a reduction, {@link #note} is {@link Note#H5} (D-U3 = B)
     * until the user drags "放大", a new reduction is accepted or this session stops.
     * Called while not stopped (should not happen), the current session is first
     * finished as if {@link #onStopped} had been reported.
     */
    SessionGainState onStart(int storedGain, boolean conservative) {
        SessionGainState base = phase == Phase.STOPPED ? this : onStopped(session);
        return new SessionGainState(Phase.RUNNING, base.session + 1, conservative,
                normalizeSetting(storedGain, conservative), NONE, NONE,
                base.previousFrom, base.previousTo, base.feedbackSeq);
    }

    /**
     * Feedback was confirmed and the processor lowered "放大" to {@code newGainDb}
     * (absolute dB, AudioProcessor.feedbackGainCapDb). Accepted only while running and
     * for the current session; events while stopping, stopped or from another session
     * are dropped without any change (spec §4.6.4 late events, BS-18). The actual gain
     * only goes down: a value not below the current actual gain (a race with a user
     * drag) is dropped too. Never writes the gain preference; the result type has no
     * way to ask for it.
     */
    FeedbackResult onFeedbackReduced(long eventSession, int newGainDb) {
        if (phase != Phase.RUNNING) {
            return new FeedbackResult(this, FeedbackResult.Outcome.DROPPED_NOT_RUNNING);
        }
        if (eventSession != session) {
            return new FeedbackResult(this, FeedbackResult.Outcome.DROPPED_OTHER_SESSION);
        }
        int current = actualGain();
        int requested = ControlLimits.clampGain(newGainDb);
        if (requested >= current) {
            return new FeedbackResult(this, FeedbackResult.Outcome.DROPPED_NOT_LOWER);
        }
        // {from} keeps the value before the first reduction since the last clear (§4.3).
        // The previous record ends here: N1 switches from H-5 to H-3a (§4.6.4).
        int newFrom = reduction == NONE ? current : from;
        return new FeedbackResult(new SessionGainState(phase, session, conservative, setting,
                requested, newFrom, NONE, NONE, feedbackSeq + 1),
                FeedbackResult.Outcome.ACCEPTED);
    }

    /**
     * The service began stopping. The actual gain and N1 stay as they are until the
     * service reports stopped (D-U2 = A, BS-21). Ignored unless running in
     * {@code stopSession}.
     */
    SessionGainState onStopping(long stopSession) {
        if (phase != Phase.RUNNING || stopSession != session) return this;
        return new SessionGainState(Phase.STOPPING, session, conservative, setting,
                reduction, from, previousFrom, previousTo, feedbackSeq);
    }

    /**
     * The service reported stopped (D-U2 = A). The session reduction becomes the
     * previous record for H-4/H-5 (or the record is cleared when this session had no
     * reduction), and the actual gain returns to the setting. Ignored when already
     * stopped or for another session. Writes nothing.
     */
    SessionGainState onStopped(long stopSession) {
        if (phase == Phase.STOPPED || stopSession != session) return this;
        boolean reduced = reduction != NONE;
        return new SessionGainState(Phase.STOPPED, session, conservative, setting,
                NONE, NONE, reduced ? from : NONE, reduced ? reduction : NONE, feedbackSeq);
    }

    /**
     * The user moved "放大" ({@code fromUser == true}, including TalkBack and keyboard).
     * D-U1 = A: the value becomes the new setting and must be written to preferences;
     * a session reduction is cleared. While running or stopping, a pending H-5 also ends
     * (§4.6.4). While stopped, H-4 is kept until the next start (§4.6.4 table) and its
     * {pref} follows the new setting. The slider range is not changed.
     */
    UserGainResult onUserGain(int db) {
        int newSetting = normalizeSetting(db, conservative);
        boolean cleared = reduction != NONE;
        boolean stopped = phase == Phase.STOPPED;
        SessionGainState next = new SessionGainState(phase, session, conservative, newSetting,
                NONE, NONE, stopped ? previousFrom : NONE, stopped ? previousTo : NONE,
                feedbackSeq);
        return new UserGainResult(next, newSetting, cleared && phase == Phase.RUNNING);
    }

    /**
     * Conservative mode off -> on (spec §3.3, §4.6.6, BS-23). The setting is capped at
     * +12 dB and written only when it changed; the session reduction stays, so the
     * actual gain is {@code min(new setting, reduction)}. The C-4 {old} value is the
     * setting, not the actual gain.
     */
    ConservativeResult onConservativeEnabled() {
        int newSetting = ControlLimits.capGain(setting, true);
        boolean changed = newSetting != setting;
        SessionGainState next = new SessionGainState(phase, session, true, newSetting,
                reduction, from, previousFrom, previousTo, feedbackSeq);
        return new ConservativeResult(next, changed, newSetting, changed ? setting : 0);
    }

    /**
     * Conservative mode on -> off after the N4 confirmation (§3.4, §4.6.6): setting,
     * session reduction and actual gain are all unchanged; only the cap changes.
     */
    SessionGainState onConservativeDisabled() {
        if (!conservative) return this;
        return new SessionGainState(phase, session, false, setting, reduction, from,
                previousFrom, previousTo, feedbackSeq);
    }

    // --- Queries ------------------------------------------------------------------

    Phase phase() {
        return phase;
    }

    /** Token of the current (or last) session; pass it to events and stop reports. */
    long session() {
        return session;
    }

    boolean conservative() {
        return conservative;
    }

    /** Value for the gain preference and for {pref} in H-3a/H-4/H-5. */
    int settingGain() {
        return setting;
    }

    /**
     * Value for Controls, the slider position, the label and its content description
     * (I-1 while running or stopping; equals the setting once stopped, I-2).
     */
    int actualGain() {
        int base = reduction == NONE ? setting : Math.min(setting, reduction);
        return ControlLimits.capGain(base, conservative);
    }

    /** Slider max for "放大" ({cap} in G-1..G-4); a session reduction never changes it. */
    int gainCap() {
        return conservative ? ControlLimits.GAIN_CONSERVATIVE_MAX : ControlLimits.GAIN_MAX;
    }

    /** Whether a session reduction exists (G-3/G-4 instead of G-1/G-2). */
    boolean isReducedThisSession() {
        return reduction != NONE;
    }

    /** {from} of H-3a, or NONE. Never below {@link #settingGain} while a reduction exists. */
    int reducedFromGain() {
        return from;
    }

    /** {to} of H-3a (the session reduction), or NONE. */
    int reducedToGain() {
        return reduction;
    }

    boolean hasPreviousRecord() {
        return previousTo != NONE;
    }

    /** {from} of H-4, or NONE. */
    int previousFromGain() {
        return previousFrom;
    }

    /** {to} of H-4, or NONE. */
    int previousToGain() {
        return previousTo;
    }

    /** Number of accepted feedback events so far in this process (for sequence checks). */
    long feedbackSeq() {
        return feedbackSeq;
    }

    /** N1 content per the §4.6.4/§4.6.5 tables. */
    Note note() {
        if (phase == Phase.STOPPED) return previousTo != NONE ? Note.H4 : Note.HIDDEN;
        if (reduction != NONE) return Note.H3A;
        return previousTo != NONE ? Note.H5 : Note.HIDDEN;
    }

    @Override public String toString() {
        return "SessionGainState{" + phase + " session=" + session + " conservative=" + conservative
                + " setting=" + setting + " reduction=" + reduction + " from=" + from
                + " previous=" + previousFrom + "->" + previousTo + " seq=" + feedbackSeq
                + " actual=" + actualGain() + " note=" + note() + "}";
    }

    // --- Results ------------------------------------------------------------------

    /**
     * Result of {@link #onFeedbackReduced}. Intentionally has no preference-write member:
     * the feedback path cannot request a gain preference write (I-3, BS-15).
     */
    static final class FeedbackResult {
        enum Outcome { ACCEPTED, DROPPED_NOT_RUNNING, DROPPED_OTHER_SESSION, DROPPED_NOT_LOWER }

        /** New state; the same instance as before when the event was dropped. */
        final SessionGainState state;
        final Outcome outcome;

        FeedbackResult(SessionGainState state, Outcome outcome) {
            this.state = state;
            this.outcome = outcome;
        }

        /**
         * Accepted: the service updates Controls to {@code state.actualGain()} and
         * publishes H-1a. Dropped: nothing is published or changed.
         */
        boolean accepted() {
            return outcome == Outcome.ACCEPTED;
        }
    }

    /** Result of {@link #onUserGain}. Immutable. */
    static final class UserGainResult {
        final SessionGainState state;
        /** Always true: a user drag is a new setting and is written (D-U1 = A). */
        final boolean writeGain;
        /** Value to write to the gain key; equals {@code state.settingGain()}. */
        final int gain;
        /**
         * A session reduction was cleared while running: the service restores H-1a to
         * "正在收音並播放", but only if H-1a is the current status (spec §4.2 item 6).
         */
        final boolean restoreRunningStatus;

        UserGainResult(SessionGainState state, int gain, boolean restoreRunningStatus) {
            this.state = state;
            this.writeGain = true;
            this.gain = gain;
            this.restoreRunningStatus = restoreRunningStatus;
        }
    }

    /** Result of {@link #onConservativeEnabled}. Immutable. */
    static final class ConservativeResult {
        final SessionGainState state;
        /** Write {@link #gain} to the gain key (only when the setting was lowered). */
        final boolean writeGain;
        /** The new setting (never the actual gain). */
        final int gain;
        /** C-4 {old}: the setting before capping; 0 means no C-4 note. */
        final int loweredFromGain;

        ConservativeResult(SessionGainState state, boolean writeGain, int gain, int loweredFromGain) {
            this.state = state;
            this.writeGain = writeGain;
            this.gain = gain;
            this.loweredFromGain = loweredFromGain;
        }
    }
}
