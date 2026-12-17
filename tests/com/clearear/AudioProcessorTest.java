package com.clearear;

public final class AudioProcessorTest {
    private static final int RATE = 48000;

    public static void main(String[] args) {
        AudioProcessor.Controls flat = new AudioProcessor.Controls(0, 0, 0, 0);
        require(!flat.noiseSuppressionTestEnabled, "NoiseSuppressor test must be disabled by default");
        require(new AudioProcessor.Controls(0, 0, 0, 0, true).noiseSuppressionTestEnabled,
                "NoiseSuppressor test option must be retained");
        double lowFrequency = level(30, 0.02, flat);
        double speechFrequency = level(1000, 0.02, flat);
        require(lowFrequency < speechFrequency * 0.2, "high-pass filter must reduce rumble");

        double flatHigh = level(4000, 0.02, flat);
        double boostedHigh = level(4000, 0.02, new AudioProcessor.Controls(0, 0, 6, 0));
        require(boostedHigh > flatHigh * 1.8, "high EQ should boost high frequencies");

        double quiet = level(1000, 0.02, flat);
        double loud = level(1000, 0.5, flat);
        require(loud / quiet < 15, "compressor should reduce the loud-to-quiet ratio");

        AudioProcessor processor = new AudioProcessor(RATE);
        short[] samples = new short[4096];
        for (int i = 0; i < samples.length; i++) samples[i] = i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
        processor.process(samples, samples.length, new AudioProcessor.Controls(12, 12, 12, 18));
        for (short sample : samples) require(Math.abs((int) sample) <= 8192, "hard ceiling exceeded");

        short[] noiseSuppressionSamples = new short[4096];
        for (int i = 0; i < noiseSuppressionSamples.length; i++) {
            noiseSuppressionSamples[i] = i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
        }
        processor.process(noiseSuppressionSamples, noiseSuppressionSamples.length,
                new AudioProcessor.Controls(12, 12, 12, 18, true));
        for (short sample : noiseSuppressionSamples) {
            require(Math.abs((int) sample) <= 8192, "NoiseSuppressor test bypassed the hard ceiling");
        }
        testInvalidSession();
        testUnsupported();
        testAvailabilityThrows();
        testCreateReturnsNull();
        testCreateThrows();
        testEnableFailure();
        testEnabledStateNotConfirmed();
        testReleaseFailureOnSetupFailure();
        testSuccessfulSetup();
        testCleanupContinuesAfterFailure();
        testSetupFailureKinds();
        testReleaseAfterSuccessfulSetupIsNotSetupFailure();
        testSetupExceptionRequiresConcreteFailure();
        testCleanupLogsRuntimeFailures();
        testBrokenLoggerDoesNotAbortCleanup();
        testCleanupErrorIsRecordedAndRethrown();
        testStopCallbackPostedWhenCleanupThrowsError();
        testThenAlwaysKeepsPrimaryFailure();
        testAppendIgnoresNull();
        testReleaseOutputOrder();
        testReleaseOutputFlushesBeforeDetachError();
        testPauseAndFlushErrorIsFatal();
        testStopMessageWithoutSetupFailureUnchanged();
        testStopMessageDropsSetupFailureSentence();
        System.out.println("AudioProcessor tests passed");
    }

    private static void testInvalidSession() {
        FakeFactory factory = new FakeFactory();
        expectSetupFailure(0, factory);
        expectSetupFailure(-1, factory);
        require(factory.availabilityCalls == 0 && factory.createCalls == 0,
                "invalid sessions must be rejected before accessing the factory");
    }

    private static void testUnsupported() {
        FakeFactory factory = new FakeFactory();
        factory.available = false;
        expectSetupFailure(42, factory);
        require(factory.availabilityCalls == 1 && factory.createCalls == 0,
                "unsupported effects must not be created");
    }

    private static void testAvailabilityThrows() {
        FakeFactory factory = new FakeFactory();
        RuntimeException cause = new RuntimeException("availability failed");
        factory.availabilityFailure = cause;
        IllegalStateException failure = expectSetupFailure(42, factory);
        require(failure.getCause() == cause, "availability failure cause must be retained");
        require(factory.createCalls == 0, "availability failure must not create an effect");
    }

    private static void testCreateReturnsNull() {
        FakeFactory factory = new FakeFactory();
        factory.effect = null;
        expectSetupFailure(42, factory);
        require(factory.createCalls == 1 && factory.lastSession == 42,
                "creation must use the requested session");
    }

    private static void testCreateThrows() {
        FakeFactory factory = new FakeFactory();
        RuntimeException cause = new RuntimeException("creation failed");
        factory.createFailure = cause;
        IllegalStateException failure = expectSetupFailure(42, factory);
        require(failure.getCause() == cause, "creation failure cause must be retained");
        require(factory.createCalls == 1, "creation must be attempted once");
    }

    private static void testEnableFailure() {
        FakeFactory factory = new FakeFactory();
        FakeEffect effect = factory.effect;
        effect.enableResult = -1;
        expectSetupFailure(42, factory);
        require(effect.enableCalls == 1, "disabled effect must be asked to enable");
        require(effect.releaseCalls == 1, "effect must be released after enable failure");
    }

    private static void testEnabledStateNotConfirmed() {
        FakeFactory factory = new FakeFactory();
        FakeEffect effect = factory.effect;
        effect.confirmEnable = false;
        expectSetupFailure(42, factory);
        require(effect.enableCalls == 1 && effect.enabledChecks == 2,
                "successful enable request must be followed by an enabled-state check");
        require(effect.releaseCalls == 1, "unconfirmed effect must be released");
    }

    private static void testReleaseFailureOnSetupFailure() {
        FakeFactory factory = new FakeFactory();
        FakeEffect effect = factory.effect;
        RuntimeException setupFailure = new RuntimeException("enable threw");
        effect.enableFailure = setupFailure;
        effect.releaseFailure = new RuntimeException("release threw");
        IllegalStateException failure = expectSetupFailure(42, factory);
        require(effect.releaseCalls == 1, "release must be attempted after setup throws");
        require(failure.getCause() == setupFailure, "release failure must not replace setup failure");
        require(failure.getMessage().contains("NoiseSuppressor 資源清理失敗。"),
                "release failure must be reported");
        require(failure.getCause().getSuppressed().length == 1
                        && failure.getCause().getSuppressed()[0] == effect.releaseFailure,
                "release exception must be retained as suppressed on the setup cause");
    }

    private static void testSuccessfulSetup() {
        FakeFactory factory = new FakeFactory();
        FakeEffect effect = factory.effect;
        require(NoiseSuppressorController.createEnabled(42, 0, factory) == effect,
                "successful setup must return the created effect");
        require(effect.enableCalls == 1 && effect.enabledChecks == 2 && effect.enabled,
                "successful setup must enable and confirm the effect");
        require(effect.releaseCalls == 0, "successful setup must retain the effect");

        FakeFactory alreadyEnabled = new FakeFactory();
        alreadyEnabled.effect.enabled = true;
        require(NoiseSuppressorController.createEnabled(42, 0, alreadyEnabled)
                        == alreadyEnabled.effect,
                "already-enabled effect must be returned");
        require(alreadyEnabled.effect.enableCalls == 0 && alreadyEnabled.effect.releaseCalls == 0,
                "already-enabled effect must not be re-enabled or released");
    }

    private static void testCleanupContinuesAfterFailure() {
        StringBuilder order = new StringBuilder();
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        cleanup.run("first failure", () -> {
            order.append('1');
            throw new RuntimeException("first");
        });
        cleanup.run("unused", () -> order.append('2'));
        cleanup.run("third failure", () -> {
            order.append('3');
            throw new RuntimeException("third");
        });
        cleanup.run("unused", () -> order.append('4'));
        require("1234".contentEquals(order), "all cleanup actions must run in order");
        require("first failure third failure".equals(cleanup.message()),
                "cleanup must retain and append failures without adding successful actions");
        require(!cleanup.fatal(), "RuntimeExceptions must not mark cleanup as fatal");

        AudioCleanup.Failures clean = new AudioCleanup.Failures(null);
        clean.run("unused", () -> { });
        require(clean.message() == null, "successful cleanup must report no failure");
    }

    private static void testSetupFailureKinds() {
        require(expectSetupFailure(0, new FakeFactory()).failure
                        == NoiseSuppressorController.Failure.SETUP_FAILED,
                "invalid session must be a setup failure");
        FakeFactory unsupported = new FakeFactory();
        unsupported.available = false;
        require(expectSetupFailure(42, unsupported).failure
                        == NoiseSuppressorController.Failure.UNSUPPORTED,
                "unavailable effect must be reported as unsupported");
        FakeFactory availabilityThrows = new FakeFactory();
        availabilityThrows.availabilityFailure = new RuntimeException("x");
        require(expectSetupFailure(42, availabilityThrows).failure
                        == NoiseSuppressorController.Failure.SETUP_FAILED,
                "availability exception must be a setup failure, not unsupported");
        FakeFactory nullEffect = new FakeFactory();
        nullEffect.effect = null;
        require(expectSetupFailure(42, nullEffect).failure
                        == NoiseSuppressorController.Failure.SETUP_FAILED,
                "null effect must be a setup failure");
        FakeFactory enableFails = new FakeFactory();
        enableFails.effect.enableResult = -1;
        require(expectSetupFailure(42, enableFails).failure
                        == NoiseSuppressorController.Failure.SETUP_FAILED,
                "enable failure must be a setup failure");
    }

    private static void testReleaseAfterSuccessfulSetupIsNotSetupFailure() {
        // Mirrors AudioEngine: a successfully enabled effect is released through
        // AudioCleanup.Failures; a release exception is recorded as a cleanup message,
        // logged, and never surfaces as a SetupException.
        FakeFactory factory = new FakeFactory();
        NoiseSuppressorController.Effect effect = NoiseSuppressorController.createEnabled(42, 0, factory);
        factory.effect.releaseFailure = new RuntimeException("release threw");
        Throwable[] logged = new Throwable[1];
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures((message, error) -> logged[0] = error);
        cleanup.run("NoiseSuppressor 資源清理失敗。", effect::release);
        require(factory.effect.releaseCalls == 1, "release must be attempted");
        require(logged[0] == factory.effect.releaseFailure
                        && !(logged[0] instanceof NoiseSuppressorController.SetupException),
                "release failure must be logged and must not be a SetupException");
        require("NoiseSuppressor 資源清理失敗。".equals(cleanup.message()) && !cleanup.fatal(),
                "release failure must be a non-fatal cleanup message with a full-width period");
    }

    private static void testSetupExceptionRequiresConcreteFailure() {
        try {
            new NoiseSuppressorController.SetupException(NoiseSuppressorController.Failure.NONE, "x");
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("SetupException must reject Failure.NONE");
    }

    private static void testCleanupLogsRuntimeFailures() {
        RuntimeException thrown = new RuntimeException("boom");
        String[] loggedMessage = new String[1];
        Throwable[] loggedError = new Throwable[1];
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures((message, error) -> {
            loggedMessage[0] = message;
            loggedError[0] = error;
        });
        cleanup.run("清理失敗。", () -> {
            throw thrown;
        });
        require("清理失敗。".equals(loggedMessage[0]) && loggedError[0] == thrown,
                "swallowed cleanup exceptions must be logged with their cause");
    }

    private static void testBrokenLoggerDoesNotAbortCleanup() {
        StringBuilder order = new StringBuilder();
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures((message, error) -> {
            throw new RuntimeException("logger broken");
        });
        cleanup.run("first", () -> {
            throw new RuntimeException("x");
        });
        cleanup.run("second", () -> order.append('2'));
        require("2".contentEquals(order), "a throwing logger must not abort later cleanup");
        require("first".equals(cleanup.message()), "failure must still be recorded");
    }

    private static void testCleanupErrorIsRecordedAndRethrown() {
        Error thrown = new AssertionError("fatal");
        Throwable[] logged = new Throwable[1];
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures((message, error) -> logged[0] = error);
        boolean propagated = false;
        try {
            cleanup.run("致命清理錯誤。", () -> {
                throw thrown;
            });
        } catch (AssertionError e) {
            require(e == thrown, "the original Error must propagate unchanged");
            propagated = true;
        }
        require(propagated, "Error must propagate out of cleanup");
        require(cleanup.fatal(), "an escaped Error must mark cleanup as fatal");
        require("致命清理錯誤。".equals(cleanup.message()), "the failing step must be recorded");
        require(logged[0] == thrown, "the Error must be logged before propagating");
    }

    private static void testStopCallbackPostedWhenCleanupThrowsError() {
        // Same nesting as AudioEngine.run(): inputs -> output (pause/flush) -> post stop callback.
        StringBuilder order = new StringBuilder();
        Error thrown = new AssertionError("input release died");
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        boolean propagated = false;
        try {
            AudioCleanup.thenAlways(
                    () -> AudioCleanup.thenAlways(
                            () -> {
                                order.append('I');
                                cleanup.run("輸入清理失敗。", () -> {
                                    throw thrown;
                                });
                                order.append('x');
                            },
                            () -> {
                                order.append('O');
                                cleanup.run("輸出清理。", () -> order.append('f'));
                            }),
                    () -> order.append('P'));
        } catch (AssertionError e) {
            require(e == thrown, "cleanup Error must propagate unchanged after posting");
            propagated = true;
        }
        require(propagated, "cleanup Error must not be swallowed");
        require("IOfP".contentEquals(order),
                "output pause/flush and the stop callback must run after an input cleanup Error");
        require(cleanup.fatal() && "輸入清理失敗。".equals(cleanup.message()),
                "the stop message must reflect the fatal cleanup step");

        StringBuilder outputDies = new StringBuilder();
        Error outputError = new AssertionError("output release died");
        boolean outputPropagated = false;
        try {
            AudioCleanup.thenAlways(
                    () -> AudioCleanup.thenAlways(() -> outputDies.append('I'), () -> {
                        throw outputError;
                    }),
                    () -> outputDies.append('P'));
        } catch (AssertionError e) {
            require(e == outputError, "output cleanup Error must propagate unchanged");
            outputPropagated = true;
        }
        require(outputPropagated && "IP".contentEquals(outputDies),
                "the stop callback must be posted when output cleanup throws an Error");

        StringBuilder okOrder = new StringBuilder();
        AudioCleanup.thenAlways(() -> okOrder.append('1'), () -> okOrder.append('2'));
        require("12".contentEquals(okOrder), "normal path must run both actions in order");
    }

    private static void testThenAlwaysKeepsPrimaryFailure() {
        Error primary = new AssertionError("primary");
        RuntimeException secondary = new RuntimeException("secondary");
        boolean propagated = false;
        try {
            AudioCleanup.thenAlways(() -> {
                throw primary;
            }, () -> {
                throw secondary;
            });
        } catch (AssertionError e) {
            require(e == primary, "a failing always-action must not replace the primary Error");
            require(e.getSuppressed().length == 1 && e.getSuppressed()[0] == secondary,
                    "secondary failure must be kept as suppressed");
            propagated = true;
        }
        require(propagated, "primary Error must propagate");
    }

    /** Records P(ause) F(lush) D(etach listener) R(elease); fails the step named by failAt. */
    private static AudioCleanup.Output recordingOutput(StringBuilder order, char failAt, Throwable failure) {
        return new AudioCleanup.Output() {
            private void step(char name) {
                order.append(name);
                if (name == failAt) {
                    if (failure instanceof Error) throw (Error) failure;
                    throw (RuntimeException) failure;
                }
            }

            @Override public void pause() {
                step('P');
            }

            @Override public void flush() {
                step('F');
            }

            @Override public void removeRoutingListener() {
                step('D');
            }

            @Override public void release() {
                step('R');
            }
        };
    }

    private static void testReleaseOutputOrder() {
        StringBuilder order = new StringBuilder();
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.releaseOutput(cleanup, recordingOutput(order, '-', null));
        require("PFDR".contentEquals(order), "output release must be pause -> flush -> detach -> release");
        require(cleanup.message() == null && !cleanup.fatal(), "clean release must record nothing");

        StringBuilder runtimeOrder = new StringBuilder();
        AudioCleanup.Failures runtimeCleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.releaseOutput(runtimeCleanup,
                recordingOutput(runtimeOrder, 'D', new IllegalStateException("detach")));
        require("PFDR".contentEquals(runtimeOrder), "a RuntimeException on detach must not skip release");
        require(AudioCleanup.DETACH_FAILED.equals(runtimeCleanup.message()) && !runtimeCleanup.fatal(),
                "detach RuntimeException must be recorded as non-fatal");
    }

    private static void testReleaseOutputFlushesBeforeDetachError() {
        StringBuilder order = new StringBuilder();
        Error thrown = new AssertionError("detach died");
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        boolean propagated = false;
        try {
            AudioCleanup.releaseOutput(cleanup, recordingOutput(order, 'D', thrown));
        } catch (AssertionError e) {
            require(e == thrown, "detach Error must propagate unchanged");
            propagated = true;
        }
        require(propagated, "detach Error must not be swallowed");
        require("PFD".contentEquals(order), "pause and flush must already have run when detach throws an Error");
        require(cleanup.fatal() && AudioCleanup.DETACH_FAILED.equals(cleanup.message()),
                "detach Error must be recorded as fatal");
    }

    private static void testPauseAndFlushErrorIsFatal() {
        StringBuilder order = new StringBuilder();
        AudioCleanup.Failures ok = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.pauseAndFlush(ok, recordingOutput(order, '-', null));
        require("PF".contentEquals(order), "stop must pause then flush and touch nothing else");

        StringBuilder flushOrder = new StringBuilder();
        Error thrown = new AssertionError("flush died");
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        boolean propagated = false;
        try {
            AudioCleanup.pauseAndFlush(cleanup, recordingOutput(flushOrder, 'F', thrown));
        } catch (AssertionError e) {
            require(e == thrown, "flush Error must propagate unchanged");
            propagated = true;
        }
        require(propagated && "PF".contentEquals(flushOrder), "flush Error must propagate after pausing");
        require(cleanup.fatal() && AudioCleanup.FLUSH_FAILED.equals(cleanup.message()),
                "stop's flush Error must be observable as fatal");
    }

    private static void testAppendIgnoresNull() {
        require("a".equals(AudioCleanup.append("a", null)), "appending null must not add 'null'");
        require("b".equals(AudioCleanup.append(null, "b")), "append to null must return the message");
        require(AudioCleanup.append(null, null) == null, "null + null must stay null");
        require("a b".equals(AudioCleanup.append("a", "b")), "append must join with a space");
    }

    private static void testStopMessageWithoutSetupFailureUnchanged() {
        // Historical concatenation: runFailure, cleanup, fatal notice, stopReason.
        require(AudioCleanup.stopMessage(null, false, null, false, null) == null,
                "a clean stop must report no reason");
        require("run clean".equals(AudioCleanup.stopMessage("run", false, "clean", false, null)),
                "run failure must precede cleanup messages");
        require(("run clean " + AudioCleanup.FATAL_CLEANUP + " stop").equals(
                        AudioCleanup.stopMessage("run", false, "clean", true, "stop")),
                "order must stay run -> cleanup -> fatal -> stopReason");
        require("耳機已斷線，已停止播放。".equals(
                        AudioCleanup.stopMessage(null, false, null, false, "耳機已斷線，已停止播放。")),
                "a stop reason alone must pass through unchanged");
    }

    private static void testStopMessageDropsSetupFailureSentence() {
        String setup = "NoiseSuppressor 內部測試只能在 Debug 版本使用。";
        require(AudioCleanup.stopMessage(setup, true, null, false, null) == null,
                "setup failure without extra messages must report a null reason");
        String extra = AudioCleanup.stopMessage(setup, true, "麥克風資源清理失敗。", true, "stop");
        require(("麥克風資源清理失敗。 " + AudioCleanup.FATAL_CLEANUP + " stop").equals(extra),
                "setup failure must keep cleanup, fatal and stop messages in order");
        require(!extra.contains("NoiseSuppressor"), "setup failure sentence must not reach the reason");
        require(AudioCleanup.FATAL_CLEANUP.equals(AudioCleanup.stopMessage(setup, true, null, true, null)),
                "fatal cleanup must still be reported on setup failure");
    }

    private static NoiseSuppressorController.SetupException expectSetupFailure(
            int session, FakeFactory factory) {
        try {
            NoiseSuppressorController.createEnabled(session, 0, factory);
        } catch (NoiseSuppressorController.SetupException expected) {
            return expected;
        }
        throw new AssertionError("NoiseSuppressor setup must fail for this scenario");
    }

    private static final class FakeFactory implements NoiseSuppressorController.Factory {
        boolean available = true;
        RuntimeException availabilityFailure;
        RuntimeException createFailure;
        FakeEffect effect = new FakeEffect();
        int availabilityCalls;
        int createCalls;
        int lastSession;

        @Override public boolean isAvailable() {
            availabilityCalls++;
            if (availabilityFailure != null) throw availabilityFailure;
            return available;
        }

        @Override public NoiseSuppressorController.Effect create(int sessionId) {
            createCalls++;
            lastSession = sessionId;
            if (createFailure != null) throw createFailure;
            return effect;
        }
    }

    private static final class FakeEffect implements NoiseSuppressorController.Effect {
        boolean enabled;
        boolean confirmEnable = true;
        int enableResult;
        RuntimeException enableFailure;
        RuntimeException releaseFailure;
        int enabledChecks;
        int enableCalls;
        int releaseCalls;

        @Override public boolean isEnabled() {
            enabledChecks++;
            return enabled;
        }

        @Override public int setEnabled(boolean enable) {
            enableCalls++;
            require(enable, "setup must request enabling the effect");
            if (enableFailure != null) throw enableFailure;
            if (enableResult == 0 && confirmEnable) enabled = enable;
            return enableResult;
        }

        @Override public void release() {
            releaseCalls++;
            if (releaseFailure != null) throw releaseFailure;
        }
    }

    private static double level(double frequency, double amplitude, AudioProcessor.Controls controls) {
        short[] samples = new short[RATE];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (short) Math.round(32767 * amplitude * Math.sin(2 * Math.PI * frequency * i / RATE));
        }
        new AudioProcessor(RATE).process(samples, samples.length, controls);
        double sum = 0;
        for (int i = RATE / 2; i < samples.length; i++) sum += (double) samples[i] * samples[i];
        return Math.sqrt(sum / (RATE / 2));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
