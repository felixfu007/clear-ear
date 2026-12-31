package com.clearear;

/**
 * JVM tests for MicSilenceGuard (backlog #20). User-facing strings are copied verbatim
 * from docs/系統規格書.md §3.3, not from the implementation's constants.
 */
public final class MicSilenceGuardTest {
    private static final String SILENCED_STOP = "麥克風正被其他 App 或通話使用，或已被系統關閉，已停止收音。";
    private static final String REGISTER_FAILED = "無法監看麥克風使用狀態。";

    private static final class FakeSource implements MicSilenceGuard.Source {
        MicSilenceGuard.Observer observer;
        MicSilenceGuard.State state = MicSilenceGuard.State.UNKNOWN;
        RuntimeException registerError;
        RuntimeException unregisterError;
        Runnable duringUnregister;
        int unregisters;

        @Override public void register(MicSilenceGuard.Observer value) {
            if (registerError != null) throw registerError;
            observer = value;
        }

        @Override public void unregister() {
            unregisters++;
            if (duringUnregister != null) duringUnregister.run();
            if (unregisterError != null) throw unregisterError;
        }

        @Override public MicSilenceGuard.State query() {
            return state;
        }
    }

    private static int count;
    private static int stops;

    public static void main(String[] args) {
        testCallbackStopsOnce();
        testRecoveryNeverRevives();
        testUnknownAndActiveDoNotStop();
        testAlreadySilencedAtStart();
        testCheckWhileCallbackStopIsPending();
        testReportsWhileClosingAreIgnored();
        testUnsupportedPlatformDoesNothing();
        testRegisterFailureFailsClosed();
        testUnregisterFailureIsRecorded();
        testFinalStatusWording();
        if (count != 10) throw new AssertionError("expected 10 test methods to run, ran " + count);
        System.out.println("MicSilenceGuard tests passed");
    }

    private static MicSilenceGuard guard(MicSilenceGuard.Source source) {
        stops = 0;
        return new MicSilenceGuard(source, () -> stops++);
    }

    private static void testCallbackStopsOnce() {
        FakeSource source = new FakeSource();
        guard(source).start();
        require(stops == 0, "registering alone must not stop");
        source.observer.onState(MicSilenceGuard.State.SILENCED);
        require(stops == 1, "a silenced report must stop immediately");
        source.observer.onState(MicSilenceGuard.State.SILENCED);
        require(stops == 1, "repeated reports must stop only once");
        count++;
    }

    private static void testRecoveryNeverRevives() {
        FakeSource source = new FakeSource();
        MicSilenceGuard guard = guard(source);
        guard.start();
        source.observer.onState(MicSilenceGuard.State.SILENCED);
        source.observer.onState(MicSilenceGuard.State.ACTIVE);
        require(stops == 1, "a brief silence must still stop, even if it already ended");
        count++;
    }

    private static void testUnknownAndActiveDoNotStop() {
        FakeSource source = new FakeSource();
        MicSilenceGuard guard = guard(source);
        guard.start();
        source.observer.onState(MicSilenceGuard.State.UNKNOWN);
        source.observer.onState(MicSilenceGuard.State.ACTIVE);
        require(guard.checkNow() == MicSilenceGuard.State.UNKNOWN, "missing configuration is UNKNOWN");
        source.state = MicSilenceGuard.State.ACTIVE;
        require(guard.checkNow() == MicSilenceGuard.State.ACTIVE, "active must be reported as ACTIVE");
        require(stops == 0, "unknown/active must never stop");
        source.observer.onState(MicSilenceGuard.State.SILENCED);
        require(stops == 1, "a later silenced report must still stop after unknown/active");
        count++;
    }

    private static void testAlreadySilencedAtStart() {
        FakeSource source = new FakeSource();
        source.state = MicSilenceGuard.State.SILENCED;
        MicSilenceGuard guard = guard(source);
        guard.start();
        require(guard.checkNow() == MicSilenceGuard.State.SILENCED, "query must report SILENCED");
        require(stops == 1, "a microphone silenced before registration must stop at the check");
        source.observer.onState(MicSilenceGuard.State.SILENCED);
        require(stops == 1, "check and callback together must stop only once");
        count++;
    }

    /**
     * The callback has claimed the report but its stop has not taken effect yet when the
     * warm-up check runs. The check must still say SILENCED: that return value is what
     * lets AudioEngine stop by itself instead of going on to onStarted.
     */
    private static void testCheckWhileCallbackStopIsPending() {
        FakeSource source = new FakeSource();
        source.state = MicSilenceGuard.State.SILENCED;
        MicSilenceGuard[] guard = new MicSilenceGuard[1];
        MicSilenceGuard.State[] seen = new MicSilenceGuard.State[1];
        int[] entered = {0};
        boolean[] stopped = {false};
        guard[0] = new MicSilenceGuard(source, () -> {
            entered[0]++;
            seen[0] = guard[0].checkNow();
            require(!stopped[0], "the check must run before the pending stop takes effect");
            stopped[0] = true;
        });
        guard[0].start();
        source.observer.onState(MicSilenceGuard.State.SILENCED);
        require(seen[0] == MicSilenceGuard.State.SILENCED,
                "check must report SILENCED even though the callback already claimed the report");
        require(entered[0] == 1, "the check must not run the callback's stop a second time");
        count++;
    }

    private static void testReportsWhileClosingAreIgnored() {
        FakeSource source = new FakeSource();
        MicSilenceGuard guard = guard(source);
        guard.start();
        source.duringUnregister = () -> source.observer.onState(MicSilenceGuard.State.SILENCED);
        guard.close();
        source.observer.onState(MicSilenceGuard.State.SILENCED);
        require(stops == 0, "reports during or after close must be ignored");
        guard.close();
        require(source.unregisters == 1, "must unregister exactly once");
        count++;
    }

    private static void testUnsupportedPlatformDoesNothing() {
        MicSilenceGuard guard = guard(null);
        guard.start();
        require(guard.checkNow() == MicSilenceGuard.State.UNKNOWN, "no platform support is UNKNOWN");
        guard.close();
        require(stops == 0, "no platform support must never stop");
        count++;
    }

    private static void testRegisterFailureFailsClosed() {
        FakeSource source = new FakeSource();
        source.registerError = new RuntimeException("test");
        MicSilenceGuard guard = guard(source);
        try {
            guard.start();
            throw new AssertionError("start must fail when the callback cannot be registered");
        } catch (IllegalStateException e) {
            equal(REGISTER_FAILED, e.getMessage(), "register failure wording");
            require(e.getCause() == source.registerError, "cause must be kept");
        }
        guard.close();
        require(source.unregisters == 0, "must not unregister what was never registered");
        count++;
    }

    private static void testUnregisterFailureIsRecorded() {
        FakeSource source = new FakeSource();
        source.unregisterError = new IllegalArgumentException("test");
        MicSilenceGuard guard = guard(source);
        guard.start();
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        boolean[] released = {false};
        cleanup.run("麥克風使用狀態監聽器清理失敗。", guard::close);
        cleanup.run("麥克風資源清理失敗。", () -> released[0] = true);
        equal("麥克風使用狀態監聽器清理失敗。", cleanup.message(), "unregister failure must be recorded");
        require(released[0], "unregister failure must not skip the recorder release");
        source.observer.onState(MicSilenceGuard.State.SILENCED);
        require(stops == 0, "guard must stay closed even if unregistering failed");
        count++;
    }

    private static void testFinalStatusWording() {
        NoiseSuppressorController.Failure none = NoiseSuppressorController.Failure.NONE;
        String reason = AudioCleanup.stopMessage(null, false, null, false, MicSilenceGuard.STOPPED);
        equal(SILENCED_STOP, StopMessages.compose(reason, none, false, null).status,
                "status after an engine stop caused by silencing");
        equal("音訊焦點已中斷，已停止播放。 " + SILENCED_STOP,
                StopMessages.compose(reason, none, true, "音訊焦點已中斷，已停止播放。").status,
                "silencing followed by focus loss (incoming call) must show both");
        count++;
    }

    private static void equal(String expected, String actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + "\n  expected: " + expected + "\n  actual:   " + actual);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
