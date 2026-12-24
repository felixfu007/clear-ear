package com.clearear;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

/**
 * JVM tests for SessionGainState (backlog #13 phase 2 prerequisite; spec
 * docs/design/balance-and-safety-spec.md draft 1.3 §4.6, BS-21..BS-26, manager rulings
 * 2026-12-24 D-U1 = A, D-U2 = A, D-U3 = B).
 *
 * <p>Expected numbers come from the spec text and its worked examples (§4.3 2026-12-23
 * item 2, §4.6.6), not from the implementation. Constants below restate the spec values
 * (cap +12 / +18, gain 0..+18) so a drift in ControlLimits fails here too.
 */
public final class SessionGainStateTest {
    private static final int CAP = 12;      // spec §3: conservative "放大" cap +12 dB
    private static final int GAIN_MAX = 18; // spec: gain 0..+18 dB
    private static final int NONE = SessionGainState.NONE;

    private static int count;

    public static void main(String[] args) {
        testInitialState();
        testI1RunningShowsActual();
        testI2StoppedShowsSettingAfterStoppedOnly();
        testI3FeedbackPathHasNoPreferenceWrite();
        testI4RepeatedReductionsOnlyGoDown();
        testLateAndForeignEventsDropped();
        testUserDragDuringReductionDU1A();
        testFromResetsAfterDragSpecExample();
        testUserDragWhileStoppingOrStopped();
        testConservativeInteractionSpecExamples();
        testConservativeWithoutReduction();
        testStartClearsReductionAndShowsH5();
        testH5EndsOnDragReductionOrStop();
        testStopWithoutReductionHidesNote();
        testStaleStopReportsIgnored();
        testStartWhileRunningFinishesPreviousSession();
        testExtremeInputs();
        testRandomSequencesKeepInvariants();
        if (count != 18) throw new AssertionError("expected 18 test methods to run, ran " + count);
        System.out.println("SessionGainState tests passed");
    }

    // --- Basics -----------------------------------------------------------------

    private static void testInitialState() {
        SessionGainState s = SessionGainState.initial(8, true);
        check(s.phase() == SessionGainState.Phase.STOPPED, "initial phase");
        eq(s.settingGain(), 8, "initial setting");
        eq(s.actualGain(), 8, "initial actual");
        eq(s.gainCap(), CAP, "initial cap conservative");
        check(!s.isReducedThisSession(), "initial no reduction");
        check(!s.hasPreviousRecord(), "initial no previous");
        check(s.note() == SessionGainState.Note.HIDDEN, "initial note hidden (§4.6.5 process restart row)");
        eq(s.feedbackSeq(), 0, "initial seq");
        // Stored values out of range or above the conservative cap are normalized.
        eq(SessionGainState.initial(15, true).settingGain(), CAP, "initial capped when conservative");
        eq(SessionGainState.initial(15, false).settingGain(), 15, "initial uncapped when off");
        eq(SessionGainState.initial(99, false).settingGain(), GAIN_MAX, "initial clamped high");
        eq(SessionGainState.initial(-3, false).settingGain(), 0, "initial clamped low");
        eq(SessionGainState.initial(5, false).gainCap(), GAIN_MAX, "cap when off");
        count++;
    }

    // --- I-1 .. I-4 -------------------------------------------------------------

    /** I-1: while running (and stopping) the slider/Controls value is the actual gain. */
    private static void testI1RunningShowsActual() {
        SessionGainState s = SessionGainState.initial(0, true).onStart(12, true);
        check(s.phase() == SessionGainState.Phase.RUNNING, "running after start");
        eq(s.actualGain(), 12, "actual = setting before any event");
        SessionGainState.FeedbackResult r = s.onFeedbackReduced(s.session(), 6);
        check(r.accepted(), "event accepted while running");
        s = r.state;
        eq(s.actualGain(), 6, "I-1 actual = reduction");
        eq(s.settingGain(), 12, "I-1 setting unchanged by feedback");
        check(s.isReducedThisSession(), "G-3/G-4 apply");
        eq(s.reducedFromGain(), 12, "H-3a {from}");
        eq(s.reducedToGain(), 6, "H-3a {to}");
        check(s.note() == SessionGainState.Note.H3A, "N1 = H-3a");
        eq(s.gainCap(), CAP, "range unchanged by reduction (§4.6.3 item 1)");
        eq(s.feedbackSeq(), 1, "seq incremented");
        SessionGainState stopping = s.onStopping(s.session());
        check(stopping.phase() == SessionGainState.Phase.STOPPING, "stopping phase");
        eq(stopping.actualGain(), 6, "I-1 holds while stopping (BS-21)");
        check(stopping.note() == SessionGainState.Note.H3A, "N1 still H-3a while stopping (§4.6.4)");
        count++;
    }

    /** I-2 and D-U2 = A: the setting comes back only once the service reports stopped (BS-21). */
    private static void testI2StoppedShowsSettingAfterStoppedOnly() {
        SessionGainState s = SessionGainState.initial(12, true).onStart(12, true);
        long session = s.session();
        s = s.onFeedbackReduced(session, 6).state.onStopping(session);
        eq(s.actualGain(), 6, "still reduced while stopping");
        s = s.onStopped(session);
        check(s.phase() == SessionGainState.Phase.STOPPED, "stopped");
        eq(s.actualGain(), 12, "I-2 actual = setting after stopped");
        eq(s.settingGain(), 12, "setting kept");
        check(!s.isReducedThisSession(), "reduction cleared at stop");
        check(s.note() == SessionGainState.Note.H4, "N1 = H-4 after stop");
        eq(s.previousFromGain(), 12, "H-4 {from}");
        eq(s.previousToGain(), 6, "H-4 {to}");
        // I-2: the stopped display equals what the next start will really use.
        eq(s.onStart(s.settingGain(), s.conservative()).actualGain(), s.actualGain(),
                "I-2 display = next start value");
        // Auto stop (H-2) from RUNNING without a separate stopping step behaves the same.
        SessionGainState auto = SessionGainState.initial(10, false).onStart(10, false);
        auto = auto.onFeedbackReduced(auto.session(), 4).state.onStopped(auto.session());
        eq(auto.actualGain(), 10, "auto stop returns to setting");
        check(auto.note() == SessionGainState.Note.H4, "auto stop shows H-4");
        count++;
    }

    /** I-3 / BS-15: the feedback path cannot express a preference write (type check + behaviour). */
    private static void testI3FeedbackPathHasNoPreferenceWrite() {
        // Type level: FeedbackResult only carries the new state and the outcome.
        Set<String> fields = new TreeSet<>();
        for (Field f : SessionGainState.FeedbackResult.class.getDeclaredFields()) {
            if (!f.isSynthetic()) fields.add(f.getName() + ":" + f.getType().getSimpleName());
        }
        check(fields.equals(new TreeSet<>(Arrays.asList("outcome:Outcome", "state:SessionGainState"))),
                "FeedbackResult fields must be exactly {state, outcome}, got " + fields);
        for (Method m : SessionGainState.FeedbackResult.class.getDeclaredMethods()) {
            if (m.isSynthetic()) continue;
            check(m.getName().equals("accepted") && m.getReturnType() == boolean.class,
                    "FeedbackResult must expose only accepted(), found " + m);
        }
        // API lock: the only transitions, and only two of them can carry a preference write.
        Set<String> transitions = new TreeSet<>();
        for (Method m : SessionGainState.class.getDeclaredMethods()) {
            if (m.isSynthetic() || Modifier.isPrivate(m.getModifiers())) continue;
            Class<?> type = m.getReturnType();
            if (type == SessionGainState.class || type == SessionGainState.FeedbackResult.class
                    || type == SessionGainState.UserGainResult.class
                    || type == SessionGainState.ConservativeResult.class) {
                transitions.add(m.getName() + "->" + type.getSimpleName());
            }
        }
        Set<String> expected = new TreeSet<>(Arrays.asList(
                "initial->SessionGainState",
                "onStart->SessionGainState",
                "onFeedbackReduced->FeedbackResult",
                "onStopping->SessionGainState",
                "onStopped->SessionGainState",
                "onUserGain->UserGainResult",
                "onConservativeEnabled->ConservativeResult",
                "onConservativeDisabled->SessionGainState"));
        check(transitions.equals(expected), "transition API changed: " + transitions);
        // Behaviour: an accepted event leaves the setting (the preference value) untouched.
        SessionGainState s = SessionGainState.initial(18, false).onStart(18, false);
        for (int to : new int[] {12, 6, 0}) {
            SessionGainState before = s;
            s = s.onFeedbackReduced(s.session(), to).state;
            eq(s.settingGain(), before.settingGain(), "feedback keeps setting at " + to);
            check(s.conservative() == before.conservative(), "feedback keeps conservative");
        }
        eq(s.actualGain(), 0, "reduced to 0");
        eq(s.settingGain(), 18, "setting still 18");
        count++;
    }

    /** I-4: repeated reductions only go down; a higher or equal value never raises the gain. */
    private static void testI4RepeatedReductionsOnlyGoDown() {
        SessionGainState s = SessionGainState.initial(18, false).onStart(18, false);
        long session = s.session();
        int[] events = {12, 14, 12, 18, 6, 9, 6, 0, 3, 0};
        boolean[] accept = {true, false, false, false, true, false, false, true, false, false};
        int last = s.actualGain();
        for (int i = 0; i < events.length; i++) {
            SessionGainState.FeedbackResult r = s.onFeedbackReduced(session, events[i]);
            check(r.accepted() == accept[i], "event " + events[i] + " accepted=" + accept[i]);
            if (!r.accepted()) {
                check(r.outcome == SessionGainState.FeedbackResult.Outcome.DROPPED_NOT_LOWER,
                        "not-lower outcome for " + events[i]);
                check(r.state == s, "dropped event returns the same state");
            }
            s = r.state;
            check(s.actualGain() <= last, "I-4 never rises: " + last + " -> " + s.actualGain());
            last = s.actualGain();
        }
        eq(s.actualGain(), 0, "ends at 0");
        eq(s.reducedFromGain(), 18, "{from} keeps the value before the first reduction");
        eq(s.feedbackSeq(), 3, "three accepted events");
        // Disabling conservative mode is not a raise path either.
        SessionGainState c = SessionGainState.initial(12, true).onStart(12, true);
        c = c.onFeedbackReduced(c.session(), 6).state.onConservativeDisabled();
        eq(c.actualGain(), 6, "disable keeps actual");
        count++;
    }

    /** §4.6.4 late events / BS-18: dropped while stopping, stopped, before start or from another session. */
    private static void testLateAndForeignEventsDropped() {
        SessionGainState initial = SessionGainState.initial(12, true);
        SessionGainState.FeedbackResult r = initial.onFeedbackReduced(initial.session(), 6);
        dropped(r, initial, SessionGainState.FeedbackResult.Outcome.DROPPED_NOT_RUNNING, "before start");

        SessionGainState running = initial.onStart(12, true);
        long first = running.session();
        SessionGainState stopping = running.onStopping(first);
        dropped(stopping.onFeedbackReduced(first, 6), stopping,
                SessionGainState.FeedbackResult.Outcome.DROPPED_NOT_RUNNING, "while stopping");
        SessionGainState stopped = stopping.onStopped(first);
        dropped(stopped.onFeedbackReduced(first, 6), stopped,
                SessionGainState.FeedbackResult.Outcome.DROPPED_NOT_RUNNING, "after stopped");
        check(stopped.note() == SessionGainState.Note.HIDDEN, "no H-4 from a dropped event");
        check(!stopped.hasPreviousRecord(), "dropped event leaves no record");

        SessionGainState second = stopped.onStart(12, true);
        check(second.session() != first, "new session token");
        dropped(second.onFeedbackReduced(first, 6), second,
                SessionGainState.FeedbackResult.Outcome.DROPPED_OTHER_SESSION, "old session after restart");
        eq(second.actualGain(), 12, "restart unaffected by the late event");
        eq(second.feedbackSeq(), 0, "dropped events do not count");
        count++;
    }

    // --- D-U1 = A ---------------------------------------------------------------

    private static void testUserDragDuringReductionDU1A() {
        SessionGainState s = SessionGainState.initial(12, true).onStart(12, true);
        s = s.onFeedbackReduced(s.session(), 6).state;
        SessionGainState.UserGainResult u = s.onUserGain(7);
        check(u.writeGain, "drag writes the preference");
        eq(u.gain, 7, "writes the dragged value");
        eq(u.state.settingGain(), 7, "new setting");
        eq(u.state.actualGain(), 7, "actual = new setting");
        check(!u.state.isReducedThisSession(), "reduction cleared (BS-19)");
        check(u.restoreRunningStatus, "service may restore H-1a");
        check(u.state.note() == SessionGainState.Note.HIDDEN, "N1 hidden");
        eq(u.state.gainCap(), CAP, "range unchanged");
        // Dragging up past the old {from} is allowed up to the cap (D-U1 = A, no session cap).
        SessionGainState.UserGainResult up = s.onUserGain(12);
        eq(up.state.actualGain(), 12, "drag back to 12 allowed");
        eq(up.gain, 12, "writes 12");
        // A drag never exceeds the conservative cap or the gain range.
        eq(s.onUserGain(18).gain, CAP, "drag capped at 12 when conservative");
        eq(s.onUserGain(-4).gain, 0, "drag clamped at 0");
        // A drag with no reduction does not ask to restore the status.
        SessionGainState plain = SessionGainState.initial(5, true).onStart(5, true);
        check(!plain.onUserGain(6).restoreRunningStatus, "no restore without reduction");
        count++;
    }

    /** §4.3 2026-12-23 item 2 worked example: +12 -> +6, drag to +10, next event -> +4 shows from +10. */
    private static void testFromResetsAfterDragSpecExample() {
        SessionGainState s = SessionGainState.initial(12, true).onStart(12, true);
        long session = s.session();
        s = s.onFeedbackReduced(session, 6).state;
        eq(s.reducedFromGain(), 12, "first {from}");
        s = s.onUserGain(10).state;
        s = s.onFeedbackReduced(session, 4).state;
        eq(s.reducedFromGain(), 10, "{from} restarts at the dragged value");
        eq(s.reducedToGain(), 4, "{to}");
        eq(s.settingGain(), 10, "{pref}");
        check(s.note() == SessionGainState.Note.H3A, "H-3a again (§4.6.3 item 4)");
        count++;
    }

    private static void testUserDragWhileStoppingOrStopped() {
        SessionGainState s = SessionGainState.initial(12, true).onStart(12, true);
        long session = s.session();
        s = s.onFeedbackReduced(session, 6).state.onStopping(session);
        SessionGainState.UserGainResult u = s.onUserGain(8);
        check(u.writeGain, "drag while stopping writes");
        check(!u.restoreRunningStatus, "no status restore while stopping");
        check(!u.state.isReducedThisSession(), "reduction cleared while stopping");
        SessionGainState stopped = u.state.onStopped(session);
        check(stopped.note() == SessionGainState.Note.HIDDEN, "no H-4 after the reduction was cleared");
        eq(stopped.actualGain(), 8, "stopped at the dragged setting");

        // While stopped H-4 is kept until the next start (§4.6.4 table); {pref} follows the setting.
        SessionGainState h4 = SessionGainState.initial(12, true).onStart(12, true);
        h4 = h4.onFeedbackReduced(h4.session(), 6).state.onStopped(h4.session());
        SessionGainState.UserGainResult d = h4.onUserGain(5);
        check(d.writeGain, "drag while stopped writes");
        check(!d.restoreRunningStatus, "no status restore while stopped");
        check(d.state.note() == SessionGainState.Note.H4, "H-4 kept while stopped");
        eq(d.state.settingGain(), 5, "H-4 {pref} = new setting");
        eq(d.state.actualGain(), 5, "I-2 after drag");
        count++;
    }

    // --- Conservative mode (§4.6.6, BS-23) ----------------------------------------

    private static void testConservativeInteractionSpecExamples() {
        // Example 1: setting +15 (off), reduced to +9; enable -> setting +12, actual +9, C-4 old = 15.
        SessionGainState s = SessionGainState.initial(15, false).onStart(15, false);
        s = s.onFeedbackReduced(s.session(), 9).state;
        SessionGainState.ConservativeResult c = s.onConservativeEnabled();
        check(c.writeGain, "example 1 writes gain");
        eq(c.gain, 12, "example 1 writes the setting min(15, 12), not the actual gain");
        eq(c.loweredFromGain, 15, "C-4 {old} is the setting");
        eq(c.state.settingGain(), 12, "example 1 setting");
        eq(c.state.actualGain(), 9, "example 1 actual = min(12, 9)");
        eq(c.state.reducedFromGain(), 15, "example 1 H-3a {from}");
        eq(c.state.reducedToGain(), 9, "example 1 H-3a {to}");
        check(c.state.isReducedThisSession(), "example 1 reduction kept");
        eq(c.state.gainCap(), CAP, "example 1 cap 12");
        check(c.state.reducedFromGain() >= c.state.settingGain(), "{from} >= {pref}");

        // Example 2: setting +18 (off), reduced to +12; enable -> setting +12, actual +12, N1 still H-3a.
        SessionGainState t = SessionGainState.initial(18, false).onStart(18, false);
        t = t.onFeedbackReduced(t.session(), 12).state;
        SessionGainState.ConservativeResult c2 = t.onConservativeEnabled();
        eq(c2.gain, 12, "example 2 setting");
        eq(c2.loweredFromGain, 18, "example 2 C-4 {old}");
        eq(c2.state.actualGain(), 12, "example 2 actual");
        check(c2.state.note() == SessionGainState.Note.H3A, "example 2 H-3a kept");
        eq(c2.state.reducedFromGain(), 18, "example 2 {from}");

        // Disabling (after N4) changes neither setting, reduction nor actual gain.
        SessionGainState off = c.state.onConservativeDisabled();
        eq(off.settingGain(), 12, "disable keeps setting");
        eq(off.actualGain(), 9, "disable keeps actual");
        eq(off.reducedToGain(), 9, "disable keeps reduction");
        eq(off.gainCap(), GAIN_MAX, "disable raises only the cap");

        // After stop the actual gain is the capped setting (I-2), never the pre-cap 15.
        SessionGainState stopped = c.state.onStopped(c.state.session());
        eq(stopped.actualGain(), 12, "stopped at capped setting");
        check(stopped.note() == SessionGainState.Note.H4, "H-4 after stop");
        count++;
    }

    private static void testConservativeWithoutReduction() {
        SessionGainState.ConservativeResult c = SessionGainState.initial(8, false).onConservativeEnabled();
        check(!c.writeGain, "no write when the setting is already <= 12");
        eq(c.loweredFromGain, 0, "no C-4 note");
        eq(c.state.settingGain(), 8, "setting unchanged");
        SessionGainState running = SessionGainState.initial(16, false).onStart(16, false);
        SessionGainState.ConservativeResult r = running.onConservativeEnabled();
        check(r.writeGain, "write when lowered");
        eq(r.gain, 12, "lowered to 12");
        eq(r.state.actualGain(), 12, "actual follows the new setting");
        // Already on: nothing to write.
        check(!r.state.onConservativeEnabled().writeGain, "enable twice writes nothing");
        // Enabling while stopped with a previous record keeps H-4 and its {pref} follows.
        SessionGainState h4 = SessionGainState.initial(15, false).onStart(15, false);
        h4 = h4.onFeedbackReduced(h4.session(), 9).state.onStopped(h4.session());
        SessionGainState.ConservativeResult hc = h4.onConservativeEnabled();
        check(hc.state.note() == SessionGainState.Note.H4, "H-4 kept");
        eq(hc.state.settingGain(), 12, "H-4 {pref} = 12");
        eq(hc.state.previousFromGain(), 15, "H-4 {from} unchanged");
        count++;
    }

    // --- Start / stop (§4.6.4, BS-22, D-U3 = B) ----------------------------------

    private static void testStartClearsReductionAndShowsH5() {
        SessionGainState s = SessionGainState.initial(12, true).onStart(12, true);
        s = s.onFeedbackReduced(s.session(), 6).state.onStopped(s.session());
        SessionGainState next = s.onStart(12, true);
        check(!next.isReducedThisSession(), "BS-22 reduction cleared at start");
        eq(next.actualGain(), 12, "BS-22 actual = stored setting");
        check(next.note() == SessionGainState.Note.H5, "D-U3 = B: H-5 shown");
        // The new session uses storage exactly as ControlPreferences.load would (clamp, cap).
        eq(s.onStart(18, true).actualGain(), CAP, "start caps a stored 18 when conservative");
        eq(s.onStart(18, false).actualGain(), GAIN_MAX, "start keeps 18 when off");
        eq(s.onStart(-1, false).actualGain(), 0, "start clamps negative storage");
        count++;
    }

    private static void testH5EndsOnDragReductionOrStop() {
        SessionGainState base = SessionGainState.initial(12, true).onStart(12, true);
        base = base.onFeedbackReduced(base.session(), 6).state.onStopped(base.session());
        SessionGainState h5 = base.onStart(12, true);
        check(h5.note() == SessionGainState.Note.H5, "H-5 at start");
        // 1. drag
        check(h5.onUserGain(12).state.note() == SessionGainState.Note.HIDDEN, "drag hides H-5");
        check(!h5.onUserGain(12).state.hasPreviousRecord(), "drag clears the previous record");
        // 2. new reduction -> H-3a
        SessionGainState again = h5.onFeedbackReduced(h5.session(), 6).state;
        check(again.note() == SessionGainState.Note.H3A, "new reduction replaces H-5 with H-3a");
        check(!again.hasPreviousRecord(), "previous record cleared");
        check(again.onStopped(again.session()).note() == SessionGainState.Note.H4,
                "stop with a reduction -> H-4 about this session");
        // 3. stop without a reduction -> hidden, and no H-5 in the session after that
        SessionGainState stoppedClean = h5.onStopping(h5.session()).onStopped(h5.session());
        check(stoppedClean.note() == SessionGainState.Note.HIDDEN, "stop without reduction hides");
        check(stoppedClean.onStart(12, true).note() == SessionGainState.Note.HIDDEN,
                "H-5 only in the immediately following session");
        // H-5 survives a stopping step until stopped is reported.
        check(h5.onStopping(h5.session()).note() == SessionGainState.Note.H5, "H-5 while stopping");
        count++;
    }

    private static void testStopWithoutReductionHidesNote() {
        SessionGainState s = SessionGainState.initial(9, false).onStart(9, false);
        s = s.onStopping(s.session()).onStopped(s.session());
        check(s.note() == SessionGainState.Note.HIDDEN, "no reduction -> hidden");
        eq(s.actualGain(), 9, "setting");
        count++;
    }

    private static void testStaleStopReportsIgnored() {
        SessionGainState s = SessionGainState.initial(12, true).onStart(12, true);
        long first = s.session();
        s = s.onStopped(first).onStart(12, true);
        s = s.onFeedbackReduced(s.session(), 6).state;
        check(s.onStopping(first) == s, "stale stopping ignored");
        check(s.onStopped(first) == s, "stale stopped ignored");
        eq(s.actualGain(), 6, "current session unaffected");
        SessionGainState stopped = s.onStopped(s.session());
        check(stopped.onStopped(s.session()) == stopped, "double stopped ignored");
        check(stopped.onStopping(s.session()) == stopped, "stopping after stopped ignored");
        count++;
    }

    private static void testStartWhileRunningFinishesPreviousSession() {
        SessionGainState s = SessionGainState.initial(12, true).onStart(12, true);
        s = s.onFeedbackReduced(s.session(), 6).state;
        SessionGainState restarted = s.onStart(12, true);
        check(restarted.phase() == SessionGainState.Phase.RUNNING, "running");
        check(!restarted.isReducedThisSession(), "reduction cleared");
        check(restarted.note() == SessionGainState.Note.H5, "previous session's reduction kept for H-5");
        check(restarted.session() != s.session(), "new token");
        count++;
    }

    // --- Extremes ---------------------------------------------------------------

    /**
     * All inputs are int dB / long tokens (the slider and AudioProcessor.feedbackGainCapDb
     * are integers), so NaN cannot reach this class; extremes must not throw or escape the range.
     */
    private static void testExtremeInputs() {
        int[] values = {Integer.MIN_VALUE, -1, 0, 1, 12, 13, 18, 19, Integer.MAX_VALUE};
        long[] tokens = {Long.MIN_VALUE, -1L, 0L, 1L, Long.MAX_VALUE};
        boolean[] bools = {false, true};
        for (int stored : values) {
            for (boolean cons : bools) {
                SessionGainState s = SessionGainState.initial(stored, cons);
                checkInvariants(s, "initial " + stored);
                SessionGainState run = s.onStart(stored, cons);
                checkInvariants(run, "start " + stored);
                for (int event : values) {
                    SessionGainState.FeedbackResult r = run.onFeedbackReduced(run.session(), event);
                    checkInvariants(r.state, "event " + event);
                    check(r.state.actualGain() <= run.actualGain(), "extreme event never raises");
                    for (long token : tokens) {
                        if (token == run.session()) continue;
                        check(!run.onFeedbackReduced(token, event).accepted(), "foreign token " + token);
                        check(run.onStopped(token) == run, "foreign stop token " + token);
                    }
                    for (int drag : values) {
                        SessionGainState.UserGainResult u = r.state.onUserGain(drag);
                        checkInvariants(u.state, "drag " + drag);
                        check(u.gain >= 0 && u.gain <= (cons ? CAP : GAIN_MAX), "drag write in range");
                    }
                    checkInvariants(r.state.onConservativeEnabled().state, "enable after " + event);
                    checkInvariants(r.state.onConservativeDisabled(), "disable after " + event);
                    checkInvariants(r.state.onStopped(run.session()), "stop after " + event);
                }
            }
        }
        // A negative cap request means "lower to 0" (clamped), never "no change".
        SessionGainState z = SessionGainState.initial(6, false).onStart(6, false);
        eq(z.onFeedbackReduced(z.session(), Integer.MIN_VALUE).state.actualGain(), 0, "MIN -> 0");
        // Above-range request is not lower than the current gain: dropped.
        check(!z.onFeedbackReduced(z.session(), Integer.MAX_VALUE).accepted(), "MAX dropped");
        count++;
    }

    // --- Randomized sequences with a simulated preference store -------------------

    /**
     * Random operation sequences against a simulated SharedPreferences that is written only
     * from UserGainResult / ConservativeResult (the only results with a write member) and the
     * conservative flag the Activity writes itself. Checks after every step that the stored
     * gain equals the model's setting (so the actual gain never reached storage unless equal
     * to the setting), that feedback steps never change setting or storage and never raise
     * the actual gain, and the structural invariants.
     */
    private static void testRandomSequencesKeepInvariants() {
        Random random = new Random(20261224L);
        int steps = 0;
        int accepted = 0;
        Set<String> notesSeen = new HashSet<>();
        for (int run = 0; run < 2000; run++) {
            boolean storedCons = random.nextBoolean();
            int storedGain = ControlLimits.capGain(random.nextInt(GAIN_MAX + 1), storedCons);
            SessionGainState s = SessionGainState.initial(storedGain, storedCons);
            long staleSession = Long.MIN_VALUE;
            for (int i = 0; i < 60; i++) {
                SessionGainState before = s;
                int op = random.nextInt(8);
                String ctx = "run " + run + " step " + i + " op " + op + " " + before;
                switch (op) {
                    case 0: {
                        staleSession = s.session();
                        s = s.onStart(storedGain, storedCons);
                        check(!s.isReducedThisSession(), "start clears " + ctx);
                        eq(s.actualGain(), storedGain, "start uses storage " + ctx);
                        break;
                    }
                    case 1:
                    case 2: {
                        long token = random.nextInt(5) == 0 ? staleSession : s.session();
                        int requested = random.nextInt(GAIN_MAX + 9) - 4;
                        SessionGainState.FeedbackResult r = s.onFeedbackReduced(token, requested);
                        s = r.state;
                        if (r.accepted()) {
                            accepted++;
                            check(before.phase() == SessionGainState.Phase.RUNNING, "accepted only running " + ctx);
                            check(s.actualGain() < before.actualGain(), "accepted strictly lowers " + ctx);
                            eq(s.feedbackSeq(), before.feedbackSeq() + 1, "seq " + ctx);
                        } else {
                            check(s == before, "dropped leaves state " + ctx);
                        }
                        eq(s.settingGain(), before.settingGain(), "feedback keeps setting " + ctx);
                        check(s.actualGain() <= before.actualGain(), "feedback never raises " + ctx);
                        break;
                    }
                    case 3: {
                        long token = random.nextInt(5) == 0 ? staleSession : s.session();
                        s = s.onStopping(token);
                        eq(s.actualGain(), before.actualGain(), "stopping keeps actual " + ctx);
                        break;
                    }
                    case 4: {
                        long token = random.nextInt(5) == 0 ? staleSession : s.session();
                        s = s.onStopped(token);
                        eq(s.settingGain(), before.settingGain(), "stopped keeps setting " + ctx);
                        if (s.phase() == SessionGainState.Phase.STOPPED) {
                            eq(s.actualGain(), storedGain, "I-2 stopped = stored setting " + ctx);
                        }
                        break;
                    }
                    case 5: {
                        SessionGainState.UserGainResult u = s.onUserGain(random.nextInt(GAIN_MAX + 5) - 2);
                        check(u.writeGain, "user writes " + ctx);
                        eq(u.gain, u.state.settingGain(), "user writes the setting " + ctx);
                        storedGain = u.gain;
                        s = u.state;
                        check(!s.isReducedThisSession(), "drag clears " + ctx);
                        break;
                    }
                    case 6: {
                        SessionGainState.ConservativeResult c = s.onConservativeEnabled();
                        storedCons = true;
                        if (c.writeGain) storedGain = c.gain;
                        eq(c.gain, c.state.settingGain(), "conservative writes the setting " + ctx);
                        check(c.writeGain == (before.settingGain() > CAP), "write iff lowered " + ctx);
                        eq(c.state.reducedToGain(), before.reducedToGain(), "reduction kept " + ctx);
                        s = c.state;
                        break;
                    }
                    default: {
                        s = s.onConservativeDisabled();
                        storedCons = false;
                        eq(s.settingGain(), before.settingGain(), "disable keeps setting " + ctx);
                        eq(s.actualGain(), before.actualGain(), "disable keeps actual " + ctx);
                        break;
                    }
                }
                eq(s.settingGain(), storedGain, "I-3 storage == setting " + ctx);
                check(s.conservative() == storedCons, "conservative in sync " + ctx);
                checkInvariants(s, ctx);
                notesSeen.add(s.note().name());
                steps++;
            }
        }
        check(steps == 2000 * 60, "steps " + steps);
        check(accepted > 1000, "sweep exercised accepted events: " + accepted);
        check(notesSeen.size() == SessionGainState.Note.values().length, "all notes reached: " + notesSeen);
        count++;
    }

    // --- Helpers ----------------------------------------------------------------

    /** Structural invariants derived from spec §4.6.1 and the N1 tables in §4.6.4/§4.6.5. */
    private static void checkInvariants(SessionGainState s, String ctx) {
        String c = ctx + " :: " + s;
        int setting = s.settingGain(), actual = s.actualGain();
        check(setting >= 0 && setting <= GAIN_MAX, "setting in range " + c);
        check(!s.conservative() || setting <= CAP, "setting <= 12 when conservative " + c);
        eq(s.gainCap(), s.conservative() ? CAP : GAIN_MAX, "cap " + c);
        check(actual >= 0 && actual <= setting && actual <= s.gainCap(), "0 <= actual <= setting, cap " + c);
        boolean reduced = s.isReducedThisSession();
        check(reduced == (s.reducedToGain() != NONE), "reduced flag " + c);
        check(reduced == (s.reducedFromGain() != NONE), "from present iff reduced " + c);
        if (reduced) {
            check(s.phase() != SessionGainState.Phase.STOPPED, "no reduction when stopped " + c);
            eq(actual, Math.min(setting, s.reducedToGain()), "I-1 actual = min " + c);
            check(s.reducedToGain() >= 0, "to >= 0 " + c);
            check(s.reducedFromGain() > s.reducedToGain(), "from > to " + c);
            check(s.reducedFromGain() >= setting, "{from} >= {pref} " + c);
            check(!s.hasPreviousRecord(), "H-5 record gone once reduced " + c);
        } else {
            eq(actual, setting, "actual = setting without reduction " + c);
        }
        boolean prev = s.hasPreviousRecord();
        check(prev == (s.previousToGain() != NONE) && prev == (s.previousFromGain() != NONE),
                "previous record both or none " + c);
        if (prev) check(s.previousFromGain() > s.previousToGain() && s.previousToGain() >= 0,
                "previous from > to >= 0 " + c);
        SessionGainState.Note expected;
        if (s.phase() == SessionGainState.Phase.STOPPED) {
            expected = prev ? SessionGainState.Note.H4 : SessionGainState.Note.HIDDEN;
        } else if (reduced) {
            expected = SessionGainState.Note.H3A;
        } else {
            expected = prev ? SessionGainState.Note.H5 : SessionGainState.Note.HIDDEN;
        }
        check(s.note() == expected, "note expected " + expected + " " + c);
    }

    private static void dropped(SessionGainState.FeedbackResult r, SessionGainState before,
            SessionGainState.FeedbackResult.Outcome outcome, String ctx) {
        check(!r.accepted(), ctx + ": must be dropped");
        check(r.outcome == outcome, ctx + ": outcome " + r.outcome + " expected " + outcome);
        check(r.state == before, ctx + ": state must be unchanged");
    }

    private static void eq(long got, long want, String message) {
        if (got != want) throw new AssertionError(message + ": expected " + want + " got " + got);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
