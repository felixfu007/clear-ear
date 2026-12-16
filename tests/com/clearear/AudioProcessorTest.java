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
        String failure = AudioCleanup.run(null, "first failure", () -> {
            order.append('1');
            throw new RuntimeException("first");
        });
        failure = AudioCleanup.run(failure, "unused", () -> order.append('2'));
        failure = AudioCleanup.run(failure, "third failure", () -> {
            order.append('3');
            throw new RuntimeException("third");
        });
        failure = AudioCleanup.run(failure, "unused", () -> order.append('4'));
        require("1234".contentEquals(order), "all cleanup actions must run in order");
        require("first failure third failure".equals(failure),
                "cleanup must retain and append failures without adding successful actions");
    }

    private static IllegalStateException expectSetupFailure(int session, FakeFactory factory) {
        try {
            NoiseSuppressorController.createEnabled(session, 0, factory);
        } catch (IllegalStateException expected) {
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
