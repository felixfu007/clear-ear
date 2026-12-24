package com.clearear;

import java.util.Arrays;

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
        testControlsConstructorsDefaultToNormalMode();
        testConservativeGainIsCappedAt12Db();
        testGainIsCappedAt18Db();
        testEqIsCappedAt12Db();
        testNonFiniteControlsBecomeZero();
        testConservativeWorstCaseStaysUnderCeiling();
        testBalanceControlsAndLimits();
        testControlLimitsGainCap();
        testControlLimitsEqAndBalance();
        testControlLimitsNoiseSuppressionTestDebugOnly();
        testControlLimitsResolveNeverRaises();
        testControlLimitsExtremeValues();
        testStereoTrimCanOnlyAttenuate();
        testStereoCenterIsTrimmedMono();
        testStereoBalanceAttenuatesOneSide();
        testStereoInterleavingAndBounds();
        testStereoWorstCaseStaysUnderMonoAndCeiling();
        testSmoothingConstants();
        testFadeInStartsAtZeroRisesAndReachesOne();
        testFadeInOutputNeverLouderThanSteadyState();
        testFadeInRestarts();
        testGainRiseIsSmoothAndNeverOvershoots();
        testGainFallIsFast();
        testConservativeOnCapsSmoothedGainImmediately();
        testBalanceJumpIsSmooth();
        testEqJumpIsSmooth();
        testSmoothingStaysBetweenPreviousAndTargetUnderRandomJumps();
        testExtremeControlsWithFadeAndSmoothingStayUnderCeiling();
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
        testPauseErrorStillFlushes();
        testReleaseOutputAfterPauseError();
        testStopMessageWithoutSetupFailureUnchanged();
        testStopMessageDropsSetupFailureSentence();
        testStopMessageDeduplicatesRepeatedPauseFailure();
        testStopMessageDeduplicatesRepeatedFlushFailure();
        testStopMessageKeepsDistinctSentences();
        testFeedbackConstants();
        testFeedbackDisabledByDefaultConstructor();
        testFeedbackClosedLoopConfirmsAndReducesOnce();
        testFeedbackClosedLoopBluetoothDelayConfirmsWithinWindow();
        testFeedbackDuckTimingAndRange();
        testFeedbackExternalSteadyToneOnlyDucks();
        testFeedbackTemporal3AlarmOnlyDucks();
        testFeedbackTemporal4AlarmOnlyDucks();
        testFeedbackWhistleOnlyDucks();
        testFeedbackSquareWave520HzNotProbed();
        testFeedbackSpeechLikeAndNoiseNotProbed();
        testFeedbackRecoveryNeverExceedsNewCap();
        testFeedbackStopPersistent();
        testFeedbackStopRepeatedAndWindow();
        testFeedbackStopGainZero();
        testFeedbackExtremeStaysUnderCeiling();
        testFeedbackLoopAllocatesNothing();
        testFeedbackCausalTimingMatchesLoopDelay();
        testFeedbackExponentialDecayNeverConfirms();
        testFeedbackLinearFadeAndAbruptEndNeverConfirm();
        testFeedbackRepeatedChimeAtPlus18NeverConfirms();
        testFeedbackReverberantAlarmsAndKnockNeverConfirm();
        testFeedbackDeepReprobeGatingBackoffAndDuty();
        testFeedbackPersistentStopCountsOnlyConfirmedTone();
        testFeedbackMuteVerifyConstantsMeetAdvisorLimits();
        testFeedbackMuteVerifyRampRestoreAndSequenceLimits();
        testFeedbackSaturatedOrGrowingHowlAlwaysStops();
        testFeedbackModulatedExternalTonesNeverStop();
        testFeedbackMuteVerifyExternalBacksOffAndBudget();
        testFeedbackAllReprobesBackOffAndLoudResets();
        testFeedbackExternalVerdictRetractsAndReleasesDuckSmoothly();
        testFeedbackFrequencyMemoryOffByDefaultAndCutsAlarmDucking();
        testFeedbackFrequencyMemoryLetsGrowingHowlThrough();
        testFeedbackFrequencyMemoryHoppingStepsNeverStop();
        System.out.println("AudioProcessor tests passed");
    }

    /** Well below the -18 dBFS compressor threshold even after +18 dB gain or +12 dB EQ. */
    private static final double SMALL = 0.002;

    private static void testControlsConstructorsDefaultToNormalMode() {
        require(!new AudioProcessor.Controls(12, 12, 12, 18).conservative,
                "4-argument Controls must default to normal (non-conservative) mode");
        require(!new AudioProcessor.Controls(12, 12, 12, 18, true).conservative,
                "5-argument Controls must default to normal (non-conservative) mode");
        AudioProcessor.Controls six = new AudioProcessor.Controls(1, 2, 3, 4, true, true);
        require(six.conservative && six.noiseSuppressionTestEnabled
                        && six.lowDb == 1 && six.midDb == 2 && six.highDb == 3 && six.gainDb == 4,
                "6-argument Controls must retain every value");
        require(AudioProcessor.GAIN_MAX_DB == 18f && AudioProcessor.GAIN_MAX_CONSERVATIVE_DB == 12f
                        && AudioProcessor.EQ_LIMIT_DB == 12f,
                "processor limits must be +18 dB / +12 dB conservative / +-12 dB EQ");
    }

    private static void testConservativeGainIsCappedAt12Db() {
        double conservative18 = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 18, false, true));
        double conservative12 = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 12, false, true));
        double normal12 = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 12));
        double normal18 = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 18));
        double flat = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 0, false, true));
        requireRatio(conservative18 / conservative12, 1.0, 0.01,
                "conservative mode must cap gain 18 dB at 12 dB");
        requireRatio(conservative12 / normal12, 1.0, 0.01,
                "conservative mode must not change gains already within 12 dB");
        requireRatio(normal18 / conservative18, Math.pow(10, 6.0 / 20), 0.05,
                "normal mode 18 dB must stay 6 dB above the conservative cap");
        requireRatio(conservative12 / flat, Math.pow(10, 12.0 / 20), 0.05,
                "conservative mode must still apply up to 12 dB of gain");
        double conservative40 = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 40, false, true));
        requireRatio(conservative40 / conservative12, 1.0, 0.01, "conservative gain 40 must equal 12");
    }

    private static void testGainIsCappedAt18Db() {
        double normal40 = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 40));
        double normal18 = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 18));
        requireRatio(normal40 / normal18, 1.0, 0.01, "normal mode gain 40 must equal 18");
        double negative = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, -20));
        double zero = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 0));
        requireRatio(negative / zero, 1.0, 0.01, "gain must be clamped to a 0 dB floor");
    }

    private static void testEqIsCappedAt12Db() {
        double[] frequencies = {250, 1000, 4000};
        for (int band = 0; band < 3; band++) {
            double frequency = frequencies[band];
            double boost30 = level(frequency, SMALL, bandControls(band, 30));
            double boost12 = level(frequency, SMALL, bandControls(band, 12));
            double cut30 = level(frequency, SMALL, bandControls(band, -30));
            double cut12 = level(frequency, SMALL, bandControls(band, -12));
            double flat = level(frequency, SMALL, bandControls(band, 0));
            requireRatio(boost30 / boost12, 1.0, 0.01, "EQ +30 dB must equal +12 dB at " + frequency + " Hz");
            requireRatio(cut30 / cut12, 1.0, 0.01, "EQ -30 dB must equal -12 dB at " + frequency + " Hz");
            require(boost12 > flat * 2.5, "EQ +12 dB must still boost at " + frequency + " Hz");
        }
    }

    private static AudioProcessor.Controls bandControls(int band, float db) {
        return new AudioProcessor.Controls(band == 0 ? db : 0, band == 1 ? db : 0, band == 2 ? db : 0, 0);
    }

    private static void testNonFiniteControlsBecomeZero() {
        double flat = level(1000, SMALL, new AudioProcessor.Controls(0, 0, 0, 0));
        require(flat > 0, "flat reference level must be non-zero");
        float[][] cases = {
            {Float.NaN, Float.NaN, Float.NaN, Float.NaN},
            {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY},
            {Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY},
        };
        for (float[] c : cases) {
            for (boolean conservative : new boolean[] {false, true}) {
                AudioProcessor.Controls controls =
                        new AudioProcessor.Controls(c[0], c[1], c[2], c[3], false, conservative);
                double value = level(1000, SMALL, controls);
                require(!Double.isNaN(value) && !Double.isInfinite(value), "non-finite controls produced NaN/Inf");
                requireRatio(value / flat, 1.0, 0.01, "non-finite controls must behave as 0 dB");
            }
        }
        // Processor state must stay finite after a NaN snapshot: a later valid snapshot still works.
        AudioProcessor processor = new AudioProcessor(RATE);
        short[] samples = sine(1000, 0.5, RATE / 10);
        processor.process(samples, samples.length,
                new AudioProcessor.Controls(Float.NaN, Float.NaN, Float.NaN, Float.NaN, false, true));
        short[] after = sine(1000, 0.5, RATE / 10);
        processor.process(after, after.length, new AudioProcessor.Controls(0, 0, 0, 0));
        long energy = 0;
        for (short s : after) energy += Math.abs((int) s);
        require(energy > 0, "processor must keep producing audio after a NaN snapshot");
    }

    private static void testConservativeWorstCaseStaysUnderCeiling() {
        AudioProcessor.Controls[] worst = {
            new AudioProcessor.Controls(12, 12, 12, 18, false, true),
            new AudioProcessor.Controls(12, 12, 12, 18, true, true),
            new AudioProcessor.Controls(30, 30, 30, 40, false, true),
            new AudioProcessor.Controls(30, 30, 30, 40, false, false),
        };
        for (AudioProcessor.Controls controls : worst) {
            AudioProcessor processor = new AudioProcessor(RATE);
            short[] square = new short[4096];
            for (int i = 0; i < square.length; i++) square[i] = i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
            processor.process(square, square.length, controls);
            for (short sample : square) require(Math.abs((int) sample) <= 8192, "hard ceiling exceeded (square)");
            for (double frequency : new double[] {250, 1000, 4000}) {
                short[] tone = sine(frequency, 1.0, RATE / 4);
                new AudioProcessor(RATE).process(tone, tone.length, controls);
                for (short sample : tone) {
                    require(Math.abs((int) sample) <= 8192, "hard ceiling exceeded at " + frequency + " Hz");
                }
            }
        }
    }

    private static void testBalanceControlsAndLimits() {
        require(AudioProcessor.BALANCE_LIMIT_DB == 12f, "balance limit must be +-12 dB");
        require(new AudioProcessor.Controls(1, 2, 3, 4).balanceDb == 0f
                        && new AudioProcessor.Controls(1, 2, 3, 4, true).balanceDb == 0f
                        && new AudioProcessor.Controls(1, 2, 3, 4, true, true).balanceDb == 0f,
                "4/5/6-argument Controls must default to balance 0 dB");
        AudioProcessor.Controls seven = new AudioProcessor.Controls(1, 2, 3, 4, true, true, -5);
        require(seven.balanceDb == -5f && seven.conservative && seven.noiseSuppressionTestEnabled
                        && seven.lowDb == 1 && seven.midDb == 2 && seven.highDb == 3 && seven.gainDb == 4,
                "7-argument Controls must retain every value");
    }

    private static void testControlLimitsGainCap() {
        require(ControlLimits.DEFAULT_CONSERVATIVE, "DEFAULT_CONSERVATIVE must be true");
        require(ControlLimits.capGain(18, true) == 12, "conservative must cap gain 18 -> 12");
        require(ControlLimits.capGain(18, false) == 18, "non-conservative must keep gain 18");
        require(ControlLimits.capGain(5, true) == 5, "conservative cap must not change gain below 12");
        require(ControlLimits.clampGain(99) == 18, "gain 99 must clamp to 18");
        require(ControlLimits.clampGain(-5) == 0, "gain -5 must clamp to 0");
        require(ControlLimits.resolve(0, 0, 0, 18, true, 0, false, true).gainDb == 12f,
                "resolve must cap gain 18 -> 12 when conservative");
        require(ControlLimits.resolve(0, 0, 0, 18, false, 0, false, true).gainDb == 18f,
                "resolve must keep gain 18 when not conservative");
        require(ControlLimits.resolve(0, 0, 0, 99, false, 0, false, true).gainDb == 18f,
                "resolve must clamp gain 99 -> 18");
        require(ControlLimits.resolve(0, 0, 0, 99, true, 0, false, true).gainDb == 12f,
                "resolve must clamp gain 99 -> 12 when conservative");
        require(ControlLimits.resolve(0, 0, 0, -5, true, 0, false, true).gainDb == 0f,
                "resolve must clamp gain -5 -> 0");
    }

    private static void testControlLimitsEqAndBalance() {
        require(ControlLimits.clampEq(99) == 12 && ControlLimits.clampEq(-99) == -12,
                "EQ +-99 must clamp to +-12");
        require(ControlLimits.clampBalance(99) == 12 && ControlLimits.clampBalance(-99) == -12,
                "balance +-99 must clamp to +-12");
        AudioProcessor.Controls high = ControlLimits.resolve(99, 99, 99, 0, false, 99, false, true);
        require(high.lowDb == 12f && high.midDb == 12f && high.highDb == 12f && high.balanceDb == 12f,
                "resolve must clamp EQ/balance +99 -> +12");
        AudioProcessor.Controls low = ControlLimits.resolve(-99, -99, -99, 0, false, -99, false, true);
        require(low.lowDb == -12f && low.midDb == -12f && low.highDb == -12f && low.balanceDb == -12f,
                "resolve must clamp EQ/balance -99 -> -12");
    }

    private static void testControlLimitsNoiseSuppressionTestDebugOnly() {
        require(!ControlLimits.resolve(0, 0, 0, 0, true, 0, true, false).noiseSuppressionTestEnabled,
                "nsTest must be false on non-debug builds");
        require(!ControlLimits.resolve(0, 0, 0, 0, true, 0, false, false).noiseSuppressionTestEnabled,
                "nsTest off must stay off on non-debug builds");
        require(!ControlLimits.resolve(0, 0, 0, 0, true, 0, false, true).noiseSuppressionTestEnabled,
                "nsTest off must stay off on debug builds");
        require(ControlLimits.resolve(0, 0, 0, 0, true, 0, true, true).noiseSuppressionTestEnabled,
                "nsTest on must survive on debug builds");
        require(!ControlLimits.DEFAULT_NOISE_SUPPRESSION_TEST, "DEFAULT_NOISE_SUPPRESSION_TEST must be false");
        require(ControlLimits.resolve(0, 0, 0, 0, true, 0, false, false).conservative
                        && !ControlLimits.resolve(0, 0, 0, 0, false, 0, false, false).conservative,
                "resolve must pass the conservative flag through");
        // Catches swapping the adjacent conservative / noiseSuppressionTest booleans.
        AudioProcessor.Controls consOnly = ControlLimits.resolve(0, 0, 0, 18, true, 0, false, true);
        require(consOnly.gainDb == 12f && consOnly.conservative && !consOnly.noiseSuppressionTestEnabled,
                "conservative=true, nsTest=false must give gain 12, conservative, NS off");
        AudioProcessor.Controls nsOnly = ControlLimits.resolve(0, 0, 0, 18, false, 0, true, true);
        require(nsOnly.gainDb == 18f && !nsOnly.conservative && nsOnly.noiseSuppressionTestEnabled,
                "conservative=false, nsTest=true must give gain 18, not conservative, NS on");
    }

    /** resolve may lower an in-range-or-above value but never raise it (only below-minimum values rise to the minimum). */
    private static void testControlLimitsResolveNeverRaises() {
        for (int v = -30; v <= 30; v++) {
            for (int c = 0; c < 2; c++) {
                boolean conservative = c == 1;
                AudioProcessor.Controls r = ControlLimits.resolve(v, v, v, v, conservative, v, false, true);
                if (v >= ControlLimits.EQ_MIN) {
                    require(r.lowDb <= v && r.midDb <= v && r.highDb <= v, "resolve raised EQ " + v);
                }
                if (v >= -ControlLimits.BALANCE_LIMIT) {
                    require(r.balanceDb <= v, "resolve raised balance " + v);
                }
                if (v >= ControlLimits.GAIN_MIN) {
                    require(r.gainDb <= v, "resolve raised gain " + v);
                }
                require(r.lowDb >= -12f && r.lowDb <= 12f && r.midDb >= -12f && r.midDb <= 12f
                                && r.highDb >= -12f && r.highDb <= 12f
                                && r.balanceDb >= -12f && r.balanceDb <= 12f
                                && r.gainDb >= 0f && r.gainDb <= (conservative ? 12f : 18f),
                        "resolve output out of range for " + v);
                if (v >= -12 && v <= 12) {
                    require(r.lowDb == v && r.midDb == v && r.highDb == v && r.balanceDb == v,
                            "resolve must keep in-range EQ/balance " + v);
                }
                for (int g = 0; g <= 18; g++) {
                    float expected = conservative ? Math.min(g, 12) : g;
                    require(ControlLimits.resolve(0, 0, 0, g, conservative, 0, false, true).gainDb == expected,
                            "resolve gain " + g + " conservative=" + conservative);
                }
            }
        }
    }

    private static void testControlLimitsExtremeValues() {
        int max = Integer.MAX_VALUE, min = Integer.MIN_VALUE;
        require(ControlLimits.clampEq(max) == 12 && ControlLimits.clampEq(min) == -12, "EQ MIN/MAX_VALUE");
        require(ControlLimits.clampGain(max) == 18 && ControlLimits.clampGain(min) == 0, "gain MIN/MAX_VALUE");
        require(ControlLimits.clampBalance(max) == 12 && ControlLimits.clampBalance(min) == -12,
                "balance MIN/MAX_VALUE");
        require(ControlLimits.capGain(max, true) == 12, "capGain MAX_VALUE conservative");
        AudioProcessor.Controls hi = ControlLimits.resolve(max, max, max, max, true, max, true, false);
        require(hi.lowDb == 12f && hi.midDb == 12f && hi.highDb == 12f && hi.gainDb == 12f
                        && hi.balanceDb == 12f && !hi.noiseSuppressionTestEnabled && hi.conservative,
                "resolve MAX_VALUE conservative");
        AudioProcessor.Controls hiNormal = ControlLimits.resolve(max, max, max, max, false, max, false, true);
        require(hiNormal.gainDb == 18f, "resolve MAX_VALUE non-conservative gain must be 18");
        AudioProcessor.Controls lo = ControlLimits.resolve(min, min, min, min, false, min, false, true);
        require(lo.lowDb == -12f && lo.midDb == -12f && lo.highDb == -12f && lo.gainDb == 0f
                        && lo.balanceDb == -12f,
                "resolve MIN_VALUE");
        short[] out = processMono(sine(1000, 0.9, RATE), hi);
        for (short sample : out) {
            require(Math.abs((int) sample) <= 8192, "resolve(MAX_VALUE) controls exceeded hard ceiling");
        }
    }

    private static void testStereoTrimCanOnlyAttenuate() {
        require(AudioProcessor.STEREO_TRIM_DB <= 0f, "STEREO_TRIM_DB must never be above 0 dB");
        require(AudioProcessor.effectiveStereoTrimDb(AudioProcessor.STEREO_TRIM_DB)
                        == AudioProcessor.STEREO_TRIM_DB,
                "the configured stereo trim must be applied as-is");
        float[] positive = {0.001f, 3f, 12f, 1000f, Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.NaN};
        for (float trim : positive) {
            require(AudioProcessor.effectiveStereoTrimDb(trim) == 0f,
                    "a positive / non-finite stereo trim must never take effect: " + trim);
        }
        require(AudioProcessor.effectiveStereoTrimDb(-3f) == -3f, "negative trim must be kept");
        require(AudioProcessor.effectiveStereoTrimDb(-40f) == AudioProcessor.STEREO_TRIM_MIN_DB,
                "trim must not go below its floor");
        require(AudioProcessor.effectiveStereoTrimDb(Float.NEGATIVE_INFINITY) == 0f,
                "-Inf trim must become 0 dB");
    }

    /** Linear factor of the configured stereo trim (0.7071 at -3 dB). */
    private static double trimFactor() {
        return Math.pow(10, AudioProcessor.effectiveStereoTrimDb(AudioProcessor.STEREO_TRIM_DB) / 20.0);
    }

    /**
     * Steady-state stereo output: the processor first runs FADE_IN_SECONDS of exact
     * digital silence with the same snapshot, so the fade-in has completed. Zero input
     * keeps every filter state and the compressor envelope at exactly 0, so the result
     * is bit-identical to a fresh processor without fade-in (backlog #13). The fade
     * itself is covered by the dedicated fade-in tests.
     */
    private static short[] processStereo(short[] input, AudioProcessor.Controls controls) {
        short[] mono = input.clone();
        short[] stereo = new short[mono.length * 2];
        AudioProcessor processor = warmedUpStereo(controls);
        processor.processStereo(mono, mono.length, controls, stereo);
        require(Arrays.equals(mono, input), "processStereo must not modify its mono input");
        return stereo;
    }

    private static AudioProcessor warmedUpStereo(AudioProcessor.Controls controls) {
        AudioProcessor processor = new AudioProcessor(RATE);
        int frames = fadeSamples();
        short[] silence = new short[frames];
        short[] out = new short[frames * 2];
        processor.processStereo(silence, frames, controls, out);
        for (short s : out) require(s == 0, "silence must stay silent during the fade-in");
        require(processor.fadeGain() == 1f, "fade-in must be complete after FADE_IN_SECONDS");
        return processor;
    }

    private static int fadeSamples() {
        return Math.round(AudioProcessor.FADE_IN_SECONDS * RATE);
    }

    private static short[] processMono(short[] input, AudioProcessor.Controls controls) {
        short[] mono = input.clone();
        new AudioProcessor(RATE).process(mono, mono.length, controls);
        return mono;
    }

    private static double channelRms(short[] stereo, int channel) {
        int frames = stereo.length / 2;
        double sum = 0;
        for (int i = frames / 2; i < frames; i++) {
            double v = stereo[2 * i + channel];
            sum += v * v;
        }
        return Math.sqrt(sum / (frames - frames / 2));
    }

    private static void testStereoCenterIsTrimmedMono() {
        double g = trimFactor();
        AudioProcessor.Controls[] centered = {
            new AudioProcessor.Controls(0, 0, 0, 0),
            new AudioProcessor.Controls(0, 0, 4, 6, false, true, 0),
            new AudioProcessor.Controls(-3, 2, 5, 12, false, false, 0),
        };
        for (AudioProcessor.Controls controls : centered) {
            // Where the mono path is below the ceiling: L = R = mono * trim (+-1 LSB of
            // quantization). Samples clipped by mono (compressor attack transient at the
            // start, envelope starting at 0) are only required to be no louder.
            short[] input = sine(1000, 0.05, RATE / 2);
            for (int i = 0; i < input.length; i++) input[i] += (short) Math.round(800 * Math.sin(i * 0.37));
            short[] mono = processMono(input, controls);
            short[] stereo = processStereo(input, controls);
            int unclipped = 0;
            int maxMono = 0;
            for (int i = 0; i < mono.length; i++) {
                short l = stereo[2 * i];
                short r = stereo[2 * i + 1];
                require(l == r, "balance 0 must give identical L and R at sample " + i);
                require(Math.abs((int) l) <= Math.abs((int) mono[i]), "stereo must not exceed mono");
                if (Math.abs((int) mono[i]) >= 8192) continue;
                unclipped++;
                maxMono = Math.max(maxMono, Math.abs((int) mono[i]));
                require(Math.abs(l - mono[i] * g) <= 1.0,
                        "balance 0 must equal mono x trim at sample " + i + " (L " + l + ", mono " + mono[i] + ")");
            }
            require(unclipped > mono.length * 0.99, "test signal must be mostly unclipped (" + unclipped + ")");
            require(maxMono > 1000, "test signal must be audible");
        }
    }

    private static void testStereoBalanceAttenuatesOneSide() {
        short[] input = sine(1000, SMALL, RATE);
        double centerRms = channelRms(processStereo(input, new AudioProcessor.Controls(0, 0, 0, 0, false, false, 0)), 0);
        require(centerRms > 0, "centered stereo level must be non-zero");
        double expected6 = Math.pow(10, -6.0 / 20);
        double expected12 = Math.pow(10, -12.0 / 20);

        short[] right6 = processStereo(input, new AudioProcessor.Controls(0, 0, 0, 0, false, false, 6));
        requireRatio(channelRms(right6, 0) / channelRms(right6, 1), expected6, 0.02,
                "balance +6 must give L/R = 0.501");
        requireRatio(channelRms(right6, 1) / centerRms, 1.0, 0.01, "balance +6 must leave the right channel unchanged");

        short[] left6 = processStereo(input, new AudioProcessor.Controls(0, 0, 0, 0, false, false, -6));
        requireRatio(channelRms(left6, 1) / channelRms(left6, 0), expected6, 0.02,
                "balance -6 must give R/L = 0.501");
        requireRatio(channelRms(left6, 0) / centerRms, 1.0, 0.01, "balance -6 must leave the left channel unchanged");

        for (float over : new float[] {12, 30, Float.MAX_VALUE}) {
            short[] s = processStereo(input, new AudioProcessor.Controls(0, 0, 0, 0, false, false, over));
            requireRatio(channelRms(s, 0) / centerRms, expected12, 0.03, "balance " + over + " must clamp to 12 dB");
            requireRatio(channelRms(s, 1) / centerRms, 1.0, 0.01, "balance " + over + " must not boost the right");
        }
        for (float over : new float[] {-12, -30, -Float.MAX_VALUE}) {
            short[] s = processStereo(input, new AudioProcessor.Controls(0, 0, 0, 0, false, false, over));
            requireRatio(channelRms(s, 1) / centerRms, expected12, 0.03, "balance " + over + " must clamp to -12 dB");
            requireRatio(channelRms(s, 0) / centerRms, 1.0, 0.01, "balance " + over + " must not boost the left");
        }
        for (float bad : new float[] {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            short[] s = processStereo(input, new AudioProcessor.Controls(0, 0, 0, 0, false, false, bad));
            for (int i = 0; i < s.length; i += 2) require(s[i] == s[i + 1], "non-finite balance must behave as 0 dB");
            requireRatio(channelRms(s, 0) / centerRms, 1.0, 0.01, "non-finite balance must behave as 0 dB");
        }
    }

    private static void testStereoInterleavingAndBounds() {
        // Balance +12: the left (even index) must be the attenuated channel.
        short[] s = processStereo(sine(1000, SMALL, RATE), new AudioProcessor.Controls(0, 0, 0, 0, false, false, 12));
        require(channelRms(s, 0) < channelRms(s, 1) * 0.3, "interleaving must be L,R (left at even indices)");

        short[] mono = sine(1000, 0.1, 100);
        short[] stereo = new short[400];
        Arrays.fill(stereo, (short) 12345);
        new AudioProcessor(RATE).processStereo(mono, 60, new AudioProcessor.Controls(0, 0, 0, 0), stereo);
        for (int i = 120; i < stereo.length; i++) require(stereo[i] == 12345, "must write only 2*count shorts");

        AudioProcessor processor = new AudioProcessor(RATE);
        AudioProcessor.Controls flat = new AudioProcessor.Controls(0, 0, 0, 0);
        expectIllegalArgument(() -> processor.processStereo(stereo, 10, flat, stereo), "same buffer");
        expectIllegalArgument(() -> processor.processStereo(mono, 101, flat, new short[202]), "count > mono");
        expectIllegalArgument(() -> processor.processStereo(mono, 100, flat, new short[199]), "short stereo");
        expectIllegalArgument(() -> processor.processStereo(mono, -1, flat, new short[2]), "negative count");
    }

    private static void expectIllegalArgument(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("expected IllegalArgumentException: " + message);
    }

    private static void testStereoWorstCaseStaysUnderMonoAndCeiling() {
        float[] balances = {0, 1, -1, 6, -6, 12, -12, 30, -30, Float.MAX_VALUE, -Float.MAX_VALUE,
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY};
        for (boolean conservative : new boolean[] {false, true}) {
            for (float[] eqGain : new float[][] {{12, 12, 12, 18}, {30, 30, 30, 40}}) {
                for (float balance : balances) {
                    AudioProcessor.Controls controls = new AudioProcessor.Controls(
                            eqGain[0], eqGain[1], eqGain[2], eqGain[3], false, conservative, balance);
                    short[] square = new short[4096];
                    for (int i = 0; i < square.length; i++) square[i] = i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
                    requireStereoUnderMono(square, controls, "square, balance " + balance);
                    for (double frequency : new double[] {250, 1000, 4000}) {
                        requireStereoUnderMono(sine(frequency, 1.0, RATE / 4), controls,
                                frequency + " Hz, balance " + balance);
                    }
                }
            }
        }
    }

    // ---- Backlog #13 step 2: fade-in and control smoothing ----

    private static final double TRIM = Math.pow(10, AudioProcessor.STEREO_TRIM_DB / 20.0);

    private static void testSmoothingConstants() {
        require(AudioProcessor.FADE_IN_SECONDS == 0.75f, "fade-in must be 0.75 s");
        require(AudioProcessor.SMOOTH_RISE_SECONDS == 0.050f, "rise tau must be 50 ms");
        require(AudioProcessor.SMOOTH_FALL_SECONDS == 0.010f, "fall tau must be 10 ms");
        require(fadeSamples() == 36000, "fade-in must be 36000 samples at 48 kHz");
    }

    /** Processes one mono sample into one stereo frame, returning the frame buffer. */
    private static short[] stepStereo(AudioProcessor p, short sample, AudioProcessor.Controls c,
            short[] mono1, short[] frame) {
        mono1[0] = sample;
        p.processStereo(mono1, 1, c, frame);
        return frame;
    }

    private static void testFadeInStartsAtZeroRisesAndReachesOne() {
        AudioProcessor p = new AudioProcessor(RATE);
        require(p.fadeGain() == 0f, "fade-in must start at exactly 0");
        AudioProcessor.Controls c = new AudioProcessor.Controls(12, 12, 12, 18, false, false, 0);
        int n = fadeSamples();
        short[] mono1 = new short[1];
        short[] frame = new short[2];
        float prev = 0f;
        for (int i = 0; i < n + 4800; i++) {
            float fade = p.fadeGain();
            require(fade >= 0f && fade <= 1f, "fade-in out of [0, 1] at " + i + ": " + fade);
            require(fade >= prev, "fade-in must be non-decreasing at " + i);
            // The last few samples may round to 1.0f (true value 1 - 1e-8); 1 ms before must not.
            if (i < n - 48) require(fade < 1f, "fade-in reached 1 too early at " + i);
            if (i >= n) require(fade == 1f, "fade-in must be exactly 1 from 0.75 s on (sample " + i + ")");
            if (i == n / 2) require(Math.abs(fade - 0.5f) < 1e-4f, "raised cosine must be 0.5 at mid-point");
            short s = i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
            stepStereo(p, s, c, mono1, frame);
            if (i == 0) require(frame[0] == 0 && frame[1] == 0, "first faded frame must be silent");
            require(Math.abs((int) frame[0]) <= 8192 && Math.abs((int) frame[1]) <= 8192,
                    "hard ceiling exceeded during fade-in");
            prev = fade;
        }
    }

    /** Faded output is never louder than the steady-state output and equals it after 0.75 s. */
    private static void testFadeInOutputNeverLouderThanSteadyState() {
        AudioProcessor.Controls c = new AudioProcessor.Controls(0, 0, 4, 6, false, true, 3);
        short[] input = sine(1000, 0.3, RATE * 3 / 2);
        for (int i = 0; i < input.length; i++) input[i] += (short) Math.round(900 * Math.sin(i * 0.37));
        short[] faded = new short[input.length * 2];
        new AudioProcessor(RATE).processStereo(input.clone(), input.length, c, faded);
        short[] steady = processStereo(input, c);
        int n = fadeSamples();
        for (int i = 0; i < faded.length; i++) {
            require(Math.abs((int) faded[i]) <= Math.abs((int) steady[i]),
                    "fade-in output louder than steady state at " + i);
            require(Math.abs((int) faded[i]) <= 8192, "hard ceiling exceeded during fade-in");
            if (i / 2 >= n) require(faded[i] == steady[i], "after 0.75 s output must equal steady state at " + i);
        }
        require(faded[0] == 0 && faded[1] == 0, "faded output must start at 0");
        // 0.1 s in: raised cosine = 0.5 * (1 - cos(pi * 4800 / 36000)) = 0.0432.
        double early = 0, full = 0;
        for (int i = 4800; i < 4848; i++) {
            early = Math.max(early, Math.abs((int) faded[2 * i]));
            full = Math.max(full, Math.abs((int) steady[2 * i]));
        }
        require(full > 1000 && early < full * 0.06, "output at 0.1 s must still be heavily faded");
    }

    private static void testFadeInRestarts() {
        AudioProcessor.Controls c = new AudioProcessor.Controls(0, 0, 0, 6, false, true, 0);
        AudioProcessor p = warmedUpStereo(c);
        short[] loud = sine(1000, 0.5, RATE);
        short[] out = new short[loud.length * 2];
        p.processStereo(loud, loud.length, c, out);
        require(p.fadeGain() == 1f, "fade-in must stay complete while running");
        for (int round = 0; round < 2; round++) {
            p.startFadeIn();
            require(p.fadeGain() == 0f, "startFadeIn must reset the fade to 0 (round " + round + ")");
            short[] square = new short[RATE];
            for (int i = 0; i < square.length; i++) square[i] = i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
            short[] restarted = new short[square.length * 2];
            p.processStereo(square, fadeSamples() / 2, c, restarted);
            require(restarted[0] == 0 && restarted[1] == 0, "restarted output must begin silent");
            require(Math.abs(p.fadeGain() - 0.5f) < 1e-4f, "restarted fade must be 0.5 after 0.375 s");
            p.processStereo(square, fadeSamples() - fadeSamples() / 2, c, restarted);
            require(p.fadeGain() == 1f, "restarted fade must reach 1 after 0.75 s");
            for (short s : restarted) require(Math.abs((int) s) <= 8192, "hard ceiling exceeded after restart");
        }
    }

    private static void testGainRiseIsSmoothAndNeverOvershoots() {
        AudioProcessor.Controls c0 = new AudioProcessor.Controls(0, 0, 0, 0, false, true, 0);
        AudioProcessor.Controls c12 = new AudioProcessor.Controls(0, 0, 0, 12, false, true, 0);
        AudioProcessor p = warmedUpStereo(c0);
        short[] input = sine(1000, 0.01, RATE * 2); // 0.04 FS after +12 dB: below the compressor
        int pre = RATE / 5;
        short[] out = new short[input.length * 2];
        p.processStereo(input, pre, c0, out);
        require(p.smoothedGain() == 1f, "gain 0 dB must be applied as 1");
        double prePeak = 0;
        for (int i = pre - 48; i < pre; i++) prePeak = Math.max(prePeak, Math.abs((int) out[2 * i]));
        float target = (float) Math.pow(10, 12f / 20);
        short[] mono1 = new short[1];
        short[] frame = new short[2];
        float prev = p.smoothedGain();
        double firstMsPeak = 0;
        for (int k = 0; k < RATE; k++) {
            stepStereo(p, input[pre + k], c12, mono1, frame);
            float g = p.smoothedGain();
            require(g >= prev && g <= Math.max(prev, target), "gain rise must be monotone without overshoot at " + k);
            require(g <= target, "gain must never exceed its 12 dB target");
            if (k == 0) require(g < 1.01f, "gain must not jump on the first sample (" + g + ")");
            if (k < 48) firstMsPeak = Math.max(firstMsPeak, Math.abs((int) frame[0]));
            if (k == 2399) {
                double expected = 1 + (target - 1) * (1 - Math.exp(-1));
                requireRatio(g, expected, 0.01, "gain after 50 ms must have covered 63% (tau 50 ms)");
            }
            prev = g;
        }
        require(p.smoothedGain() == target, "gain must reach the target exactly within 1 s");
        // Unsmoothed, the first millisecond would be 3.98x the previous peak.
        require(prePeak > 50 && firstMsPeak <= prePeak * 1.08,
                "first ms after a +12 dB step must stay near the old level (" + firstMsPeak + " vs " + prePeak + ")");
    }

    private static void testGainFallIsFast() {
        AudioProcessor.Controls c0 = new AudioProcessor.Controls(0, 0, 0, 0, false, true, 0);
        AudioProcessor.Controls c12 = new AudioProcessor.Controls(0, 0, 0, 12, false, true, 0);
        AudioProcessor p = warmedUpStereo(c12);
        short[] input = sine(1000, SMALL, RATE);
        short[] out = new short[input.length * 2];
        p.processStereo(input, RATE / 5, c12, out);
        float start = p.smoothedGain();
        require(start == (float) Math.pow(10, 12f / 20), "gain 12 dB must be applied");
        short[] mono1 = new short[1];
        short[] frame = new short[2];
        float prev = start;
        for (int k = 0; k < RATE / 2; k++) {
            stepStereo(p, input[k], c0, mono1, frame);
            float g = p.smoothedGain();
            require(g <= prev && g >= 1f, "gain fall must be monotone without undershoot at " + k);
            if (k == 479) {
                double expected = 1 + (start - 1) * Math.exp(-1);
                requireRatio(g, expected, 0.01, "gain after 10 ms must have covered 63% (tau 10 ms)");
            }
            if (k == 2399) require(g < 1 + (start - 1) * 0.01, "gain must be within 1% of the drop after 50 ms");
            prev = g;
        }
        require(p.smoothedGain() == 1f, "gain must reach 0 dB exactly within 0.5 s");
    }

    private static void testConservativeOnCapsSmoothedGainImmediately() {
        AudioProcessor.Controls normal18 = new AudioProcessor.Controls(0, 0, 0, 18, false, false, 0);
        AudioProcessor.Controls conservative18 = new AudioProcessor.Controls(0, 0, 0, 18, false, true, 0);
        AudioProcessor p = warmedUpStereo(normal18);
        require(p.smoothedGain() == (float) Math.pow(10, 18f / 20), "gain 18 dB must be applied in normal mode");
        float cap = (float) Math.pow(10, 12f / 20);
        short[] mono1 = new short[1];
        short[] frame = new short[2];
        for (int k = 0; k < RATE / 10; k++) {
            stepStereo(p, (short) 1000, conservative18, mono1, frame);
            require(p.smoothedGain() <= cap, "smoothed gain exceeded the conservative cap at " + k);
        }
    }

    private static void testBalanceJumpIsSmooth() {
        AudioProcessor.Controls center = new AudioProcessor.Controls(0, 0, 0, 0, false, true, 0);
        AudioProcessor.Controls right12 = new AudioProcessor.Controls(0, 0, 0, 0, false, true, 12);
        AudioProcessor.Controls left12 = new AudioProcessor.Controls(0, 0, 0, 0, false, true, -12);
        AudioProcessor p = warmedUpStereo(center);
        float trim = (float) TRIM;
        float low = (float) Math.pow(10, (AudioProcessor.STEREO_TRIM_DB - 12) / 20);
        require(Math.abs(p.smoothedLeftGain() - trim) < 1e-6f && p.smoothedRightGain() == p.smoothedLeftGain(),
                "centered balance must apply trim to both channels");
        short[] mono1 = new short[1];
        short[] frame = new short[2];
        // 0 -> +12: left falls fast (tau 10 ms), right unchanged.
        float prevL = p.smoothedLeftGain();
        float right = p.smoothedRightGain();
        for (int k = 0; k < RATE / 2; k++) {
            stepStereo(p, (short) 500, right12, mono1, frame);
            float l = p.smoothedLeftGain();
            require(l <= prevL && l >= low, "left must fall monotonically to its target at " + k);
            require(p.smoothedRightGain() == right, "right must stay unchanged when attenuating the left");
            if (k == 0) require(l > prevL - 0.01f, "left must not jump on the first sample");
            if (k == 479) {
                requireRatio(l, low + (trim - low) * Math.exp(-1), 0.01, "left after 10 ms (tau 10 ms)");
            }
            prevL = l;
        }
        require(Math.abs(p.smoothedLeftGain() - low) < 1e-6f, "left must reach -15 dB");
        // +12 -> -12: left rises slowly (tau 50 ms) back to trim, right falls fast.
        float l0 = p.smoothedLeftGain();
        float prevR = p.smoothedRightGain();
        prevL = l0;
        for (int k = 0; k < RATE; k++) {
            stepStereo(p, (short) 500, left12, mono1, frame);
            float l = p.smoothedLeftGain();
            float r = p.smoothedRightGain();
            require(l >= prevL && l <= trim, "left must rise monotonically without overshoot at " + k);
            require(r <= prevR && r >= low * 0.999999f, "right must fall monotonically to its target at " + k);
            require(l <= 1f && r <= 1f && l > 0f && r > 0f, "channel gains must stay in (0, 1]");
            if (k == 2399) requireRatio(l, trim - (trim - l0) * Math.exp(-1), 0.01, "left after 50 ms (tau 50 ms)");
            if (k == 479) requireRatio(r, low + (trim - low) * Math.exp(-1), 0.01, "right after 10 ms (tau 10 ms)");
            prevL = l;
            prevR = r;
        }
        require(Math.abs(p.smoothedLeftGain() - trim) < 1e-6f, "left must reach trim");
        require(Math.abs(p.smoothedRightGain() - low) < 1e-6f, "right must reach -15 dB");
    }

    private static void testEqJumpIsSmooth() {
        AudioProcessor.Controls flat = new AudioProcessor.Controls(0, 0, 0, 0, false, true, 0);
        AudioProcessor.Controls boost = new AudioProcessor.Controls(0, 0, 12, 0, false, true, 0);
        AudioProcessor.Controls cut = new AudioProcessor.Controls(0, 0, -12, 0, false, true, 0);
        AudioProcessor p = warmedUpStereo(flat);
        short[] input = sine(4000, SMALL, RATE * 3);
        int pre = RATE / 5;
        short[] out = new short[input.length * 2];
        p.processStereo(input, pre, flat, out);
        double prePeak = 0;
        for (int i = pre - 48; i < pre; i++) prePeak = Math.max(prePeak, Math.abs((int) out[2 * i]));
        short[] mono1 = new short[1];
        short[] frame = new short[2];
        float prev = p.smoothedEqDb(2);
        require(prev == 0f, "flat EQ must start at 0 dB");
        double firstMsPeak = 0;
        int index = pre;
        for (int k = 0; k < RATE; k++, index++) {
            stepStereo(p, input[index], boost, mono1, frame);
            float db = p.smoothedEqDb(2);
            require(db >= prev && db <= 12f, "EQ rise must be monotone without overshoot at " + k);
            require(p.smoothedEqDb(0) == 0f && p.smoothedEqDb(1) == 0f, "untouched EQ bands must stay at 0 dB");
            if (k == 31) require(db < 0.2f, "EQ must not jump on the first update (" + db + " dB)");
            if (k < 48) firstMsPeak = Math.max(firstMsPeak, Math.abs((int) frame[0]));
            if (k == 2399) {
                require(Math.abs(db - 12 * (1 - Math.exp(-1))) < 0.3, "EQ after 50 ms (tau 50 ms): " + db);
            }
            prev = db;
        }
        require(p.smoothedEqDb(2) == 12f, "EQ must reach +12 dB exactly within 1 s");
        require(prePeak > 30 && firstMsPeak <= prePeak * 1.1,
                "first ms after a +12 dB EQ step must stay near the old level (" + firstMsPeak + " vs " + prePeak + ")");
        for (int k = 0; k < RATE / 2; k++, index++) {
            stepStereo(p, input[index], cut, mono1, frame);
            float db = p.smoothedEqDb(2);
            require(db <= prev && db >= -12f, "EQ fall must be monotone without undershoot at " + k);
            if (k == 479) require(Math.abs(db - (-12 + 24 * Math.exp(-1))) < 0.6, "EQ after 10 ms (tau 10 ms): " + db);
            prev = db;
        }
        require(p.smoothedEqDb(2) == -12f, "EQ must reach -12 dB exactly within 0.5 s");
    }

    private static float expectedGainTarget(AudioProcessor.Controls c) {
        float db = c.gainDb;
        if (Float.isNaN(db) || Float.isInfinite(db)) db = 0f;
        float cap = c.conservative ? 12f : 18f;
        return (float) Math.pow(10, Math.max(0f, Math.min(cap, db)) / 20);
    }

    private static float expectedChannelTarget(AudioProcessor.Controls c, boolean left) {
        float b = c.balanceDb;
        if (Float.isNaN(b) || Float.isInfinite(b)) b = 0f;
        b = Math.max(-12f, Math.min(12f, b));
        float db = AudioProcessor.STEREO_TRIM_DB - Math.max(left ? b : -b, 0f);
        return Math.min(1f, (float) Math.pow(10, db / 20));
    }

    private static float expectedEq(float db) {
        if (Float.isNaN(db) || Float.isInfinite(db)) return 0f;
        return Math.max(-12f, Math.min(12f, db));
    }

    private static boolean between(float value, float a, float b, float tolerance) {
        return value >= Math.min(a, b) - tolerance && value <= Math.max(a, b) + tolerance;
    }

    /**
     * Random control jumps every few ms: each smoothed value must stay between its
     * previous value and the current target, gain within the current cap, L/R in (0, 1]
     * and EQ within +-12 dB; output always within the hard ceiling.
     */
    private static void testSmoothingStaysBetweenPreviousAndTargetUnderRandomJumps() {
        java.util.Random random = new java.util.Random(20261223L);
        AudioProcessor p = new AudioProcessor(RATE);
        short[] mono1 = new short[1];
        short[] frame = new short[2];
        AudioProcessor.Controls c = new AudioProcessor.Controls(0, 0, 0, 0);
        stepStereo(p, (short) 0, c, mono1, frame);
        float[] values = {-40, -15, -12, -6, 0, 3, 6, 12, 13, 18, 25, 40, Float.NaN,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY};
        final float eps = 1e-5f;
        for (int block = 0; block < 300; block++) {
            c = new AudioProcessor.Controls(values[random.nextInt(values.length)],
                    values[random.nextInt(values.length)], values[random.nextInt(values.length)],
                    values[random.nextInt(values.length)], false, random.nextBoolean(),
                    values[random.nextInt(values.length)]);
            float gainTarget = expectedGainTarget(c);
            float gainCap = (float) Math.pow(10, (c.conservative ? 12f : 18f) / 20);
            float leftTarget = expectedChannelTarget(c, true);
            float rightTarget = expectedChannelTarget(c, false);
            float[] eqTarget = {expectedEq(c.lowDb), expectedEq(c.midDb), expectedEq(c.highDb)};
            int length = 1 + random.nextInt(480);
            for (int k = 0; k < length; k++) {
                float g0 = p.smoothedGain();
                float l0 = p.smoothedLeftGain();
                float r0 = p.smoothedRightGain();
                float[] e0 = {p.smoothedEqDb(0), p.smoothedEqDb(1), p.smoothedEqDb(2)};
                short s = (short) (random.nextInt(65536) - 32768);
                stepStereo(p, s, c, mono1, frame);
                float g = p.smoothedGain();
                require(g <= gainCap * (1 + eps), "smoothed gain above the current cap");
                require(g <= Math.max(Math.min(g0, gainCap), gainTarget) * (1 + eps) && g >= 1f - eps,
                        "smoothed gain overshoot (" + g + ", previous " + g0 + ", target " + gainTarget + ")");
                require(between(p.smoothedLeftGain(), l0, leftTarget, eps)
                                && between(p.smoothedRightGain(), r0, rightTarget, eps),
                        "channel gain left its [previous, target] range");
                require(p.smoothedLeftGain() > 0f && p.smoothedLeftGain() <= 1f
                                && p.smoothedRightGain() > 0f && p.smoothedRightGain() <= 1f,
                        "channel gain out of (0, 1]");
                for (int band = 0; band < 3; band++) {
                    float db = p.smoothedEqDb(band);
                    require(db >= -12f && db <= 12f && between(db, e0[band], eqTarget[band], eps),
                            "EQ band " + band + " left its [previous, target] range");
                }
                require(!Float.isNaN(g) && !Float.isNaN(p.smoothedLeftGain()), "smoothing produced NaN");
                require(Math.abs((int) frame[0]) <= 8192 && Math.abs((int) frame[1]) <= 8192,
                        "hard ceiling exceeded under random control jumps");
            }
        }
    }

    /** Red line under fade-in and smoothing: extreme jumps, restarts, both paths <= 8192. */
    private static void testExtremeControlsWithFadeAndSmoothingStayUnderCeiling() {
        float max = Float.MAX_VALUE;
        AudioProcessor.Controls[] cycle = {
            new AudioProcessor.Controls(12, 12, 12, 18, false, false, 0),
            new AudioProcessor.Controls(30, 30, 30, 40, false, false, max),
            new AudioProcessor.Controls(-30, -30, -30, 0, false, true, -max),
            new AudioProcessor.Controls(30, 30, 30, 40, true, false, -12),
            new AudioProcessor.Controls(Float.NaN, Float.NaN, Float.NaN, Float.NaN, false, false, Float.NaN),
            new AudioProcessor.Controls(max, max, max, max, false, false, 12),
            new AudioProcessor.Controls(12, 12, 12, 18, false, true, 6),
        };
        short[] square = new short[240];
        for (int i = 0; i < square.length; i++) square[i] = i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
        short[][] signals = {square, sine(250, 1.0, 240), sine(1000, 1.0, 240), sine(4000, 1.0, 240)};
        AudioProcessor stereoPath = new AudioProcessor(RATE);
        AudioProcessor monoPath = new AudioProcessor(RATE);
        short[] stereo = new short[480];
        short[] mono = new short[240];
        int blocks = RATE * 3 / 240;
        for (int block = 0; block < blocks; block++) {
            if (block == blocks / 2) stereoPath.startFadeIn();
            AudioProcessor.Controls c = cycle[(block / 3) % cycle.length];
            short[] input = signals[block % signals.length];
            stereoPath.processStereo(input, input.length, c, stereo);
            for (short s : stereo) require(Math.abs((int) s) <= 8192, "stereo hard ceiling exceeded (block " + block + ")");
            System.arraycopy(input, 0, mono, 0, mono.length);
            monoPath.process(mono, mono.length, c);
            for (short s : mono) require(Math.abs((int) s) <= 8192, "mono hard ceiling exceeded (block " + block + ")");
        }
    }

    private static void requireStereoUnderMono(short[] input, AudioProcessor.Controls controls, String label) {
        short[] mono = processMono(input, controls);
        short[] stereo = processStereo(input, controls);
        for (int i = 0; i < mono.length; i++) {
            int limit = Math.abs((int) mono[i]);
            int l = Math.abs((int) stereo[2 * i]);
            int r = Math.abs((int) stereo[2 * i + 1]);
            require(l <= 8192 && r <= 8192, "stereo hard ceiling exceeded (" + label + ")");
            require(l <= limit && r <= limit, "stereo channel louder than mono (" + label + ") at " + i);
        }
    }

    private static short[] sine(double frequency, double amplitude, int length) {
        short[] samples = new short[length];
        for (int i = 0; i < length; i++) {
            samples[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE,
                    Math.round(32767 * amplitude * Math.sin(2 * Math.PI * frequency * i / RATE))));
        }
        return samples;
    }

    private static void requireRatio(double actual, double expected, double tolerance, String message) {
        require(Math.abs(actual / expected - 1) <= tolerance,
                message + " (ratio " + actual + ", expected " + expected + ")");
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

    private static void testPauseErrorStillFlushes() {
        StringBuilder order = new StringBuilder();
        Error thrown = new AssertionError("pause died");
        Throwable[] logged = new Throwable[1];
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures((message, error) -> logged[0] = error);
        boolean propagated = false;
        try {
            AudioCleanup.pauseAndFlush(cleanup, recordingOutput(order, 'P', thrown));
        } catch (AssertionError e) {
            require(e == thrown, "pause Error must propagate unchanged");
            require(e.getSuppressed().length == 0, "a successful flush must add nothing to the pause Error");
            propagated = true;
        }
        require(propagated, "pause Error must not be swallowed");
        require("PF".contentEquals(order), "flush must still run when pause throws an Error (red line 3)");
        require(cleanup.fatal() && AudioCleanup.PAUSE_FAILED.equals(cleanup.message()),
                "pause Error must be recorded as fatal, and a successful flush must record nothing");
        require(logged[0] == thrown, "pause Error must be logged");

        // Pause Error followed by a flush RuntimeException: both recorded, pause Error wins.
        StringBuilder bothOrder = new StringBuilder();
        RuntimeException flushFailure = new IllegalStateException("flush failed");
        AudioCleanup.Failures both = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.Output output = new AudioCleanup.Output() {
            @Override public void pause() {
                bothOrder.append('P');
                throw thrown;
            }

            @Override public void flush() {
                bothOrder.append('F');
                throw flushFailure;
            }

            @Override public void removeRoutingListener() {
                bothOrder.append('D');
            }

            @Override public void release() {
                bothOrder.append('R');
            }
        };
        boolean bothPropagated = false;
        try {
            AudioCleanup.pauseAndFlush(both, output);
        } catch (AssertionError e) {
            require(e == thrown, "flush RuntimeException must not replace the pause Error");
            bothPropagated = true;
        }
        require(bothPropagated && "PF".contentEquals(bothOrder), "flush must be attempted after a pause Error");
        require(both.fatal() && (AudioCleanup.PAUSE_FAILED + " " + AudioCleanup.FLUSH_FAILED).equals(both.message()),
                "pause Error and flush failure must both be recorded in order");

        // Pause Error followed by a flush Error: the flush Error is kept as suppressed.
        StringBuilder doubleOrder = new StringBuilder();
        Error flushError = new AssertionError("flush died");
        AudioCleanup.Failures doubleFatal = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.Output dying = new AudioCleanup.Output() {
            @Override public void pause() {
                doubleOrder.append('P');
                throw thrown;
            }

            @Override public void flush() {
                doubleOrder.append('F');
                throw flushError;
            }

            @Override public void removeRoutingListener() {
                doubleOrder.append('D');
            }

            @Override public void release() {
                doubleOrder.append('R');
            }
        };
        Error caught = null;
        try {
            AudioCleanup.pauseAndFlush(doubleFatal, dying);
        } catch (AssertionError e) {
            caught = e;
        }
        require(caught == thrown, "the pause Error must stay the primary throwable");
        require(Arrays.asList(caught.getSuppressed()).contains(flushError),
                "a flush Error after a pause Error must be attached as suppressed");
        require("PF".contentEquals(doubleOrder)
                        && (AudioCleanup.PAUSE_FAILED + " " + AudioCleanup.FLUSH_FAILED).equals(doubleFatal.message()),
                "both fatal steps must be attempted and recorded");
    }

    private static void testReleaseOutputAfterPauseError() {
        // Defined policy: pause Error -> flush still runs -> Error rethrown; listener
        // removal and release are not attempted (same as an Error on detach skipping release).
        StringBuilder order = new StringBuilder();
        Error thrown = new AssertionError("pause died");
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        boolean propagated = false;
        try {
            AudioCleanup.releaseOutput(cleanup, recordingOutput(order, 'P', thrown));
        } catch (AssertionError e) {
            require(e == thrown, "pause Error must propagate unchanged out of releaseOutput");
            propagated = true;
        }
        require(propagated, "pause Error must not be swallowed by releaseOutput");
        require("PF".contentEquals(order),
                "releaseOutput must flush after a pause Error and then stop before detach/release");
        require(cleanup.fatal() && AudioCleanup.PAUSE_FAILED.equals(cleanup.message()),
                "releaseOutput pause Error must be recorded as fatal");

        StringBuilder runtimeOrder = new StringBuilder();
        AudioCleanup.Failures runtimeCleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.releaseOutput(runtimeCleanup,
                recordingOutput(runtimeOrder, 'P', new IllegalStateException("pause")));
        require("PFDR".contentEquals(runtimeOrder), "a pause RuntimeException must not skip any later step");
        require(AudioCleanup.PAUSE_FAILED.equals(runtimeCleanup.message()) && !runtimeCleanup.fatal(),
                "pause RuntimeException must be recorded as non-fatal");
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

    private static int occurrences(String text, String sentence) {
        int count = 0;
        for (int at = text.indexOf(sentence); at >= 0; at = text.indexOf(sentence, at + 1)) count++;
        return count;
    }

    /**
     * Mirrors AudioEngine: stop(reason) pauses/flushes under trackLock and folds its
     * failures into stopReason; the audio thread's finally then runs releaseOutput()
     * on the same track and records the same failure again. The reported reason must
     * contain each sentence once, while every pause/flush call still happens.
     */
    private static void testStopMessageDeduplicatesRepeatedPauseFailure() {
        String disconnected = "耳機已斷線，已停止播放。";
        Error pauseError = new AssertionError("pause died");
        StringBuilder order = new StringBuilder();
        AudioCleanup.Output output = recordingOutput(order, 'P', pauseError);

        AudioCleanup.Failures stopFailures = new AudioCleanup.Failures(AudioCleanup.SILENT);
        boolean stopThrew = false;
        try {
            AudioCleanup.pauseAndFlush(stopFailures, output);
        } catch (AssertionError e) {
            stopThrew = e == pauseError;
        }
        String stopReason = AudioCleanup.append(disconnected, stopFailures.message());
        boolean stopFatal = stopFailures.fatal();

        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        boolean releaseThrew = false;
        try {
            AudioCleanup.releaseOutput(cleanup, output);
        } catch (AssertionError e) {
            releaseThrew = e == pauseError;
        }
        require(stopThrew && releaseThrew, "pause Error must still propagate from both stop and release");
        require("PFPF".contentEquals(order),
                "de-duplication must not remove any pause/flush call or change their order");
        require(stopFatal && cleanup.fatal(), "both pause Errors must still be fatal");
        require(AudioCleanup.PAUSE_FAILED.equals(cleanup.message()),
                "the cleanup record itself is unchanged (only the report is de-duplicated)");

        String reason = AudioCleanup.stopMessage(null, false, cleanup.message(),
                cleanup.fatal() || stopFatal, stopReason);
        require(occurrences(reason, AudioCleanup.PAUSE_FAILED) == 1,
                "pause failure must be reported exactly once: " + reason);
        require(occurrences(reason, AudioCleanup.FATAL_CLEANUP) == 1, "fatal notice must appear once");
        require(occurrences(reason, disconnected) == 1, "the stop reason must still be reported");
        require((AudioCleanup.PAUSE_FAILED + " " + AudioCleanup.FATAL_CLEANUP + " " + disconnected)
                        .equals(reason),
                "first occurrence keeps its place: cleanup -> fatal -> stop reason");
    }

    private static void testStopMessageDeduplicatesRepeatedFlushFailure() {
        // Pause and flush both throw RuntimeExceptions: non-fatal, every step still runs.
        String routeChanged = "音訊輸出路由已變更，已停止播放。";
        RuntimeException failure = new IllegalStateException("dead track");
        StringBuilder order = new StringBuilder();
        AudioCleanup.Output output = new AudioCleanup.Output() {
            @Override public void pause() {
                order.append('P');
                throw failure;
            }

            @Override public void flush() {
                order.append('F');
                throw failure;
            }

            @Override public void removeRoutingListener() {
                order.append('D');
            }

            @Override public void release() {
                order.append('R');
            }
        };
        AudioCleanup.Failures stopFailures = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.pauseAndFlush(stopFailures, output);
        String stopReason = AudioCleanup.append(routeChanged, stopFailures.message());
        // A second stop(null) (e.g. from the audio thread's finally) repeats the record.
        AudioCleanup.Failures secondStop = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.pauseAndFlush(secondStop, output);
        stopReason = AudioCleanup.append(stopReason, secondStop.message());
        AudioCleanup.Failures cleanup = new AudioCleanup.Failures(AudioCleanup.SILENT);
        AudioCleanup.releaseOutput(cleanup, output);

        require("PFPFPFDR".contentEquals(order), "every pause/flush/detach/release call must still run in order");
        require(!stopFailures.fatal() && !secondStop.fatal() && !cleanup.fatal(),
                "RuntimeExceptions must stay non-fatal");
        String reason = AudioCleanup.stopMessage(null, false, cleanup.message(), false, stopReason);
        require((AudioCleanup.PAUSE_FAILED + " " + AudioCleanup.FLUSH_FAILED + " " + routeChanged)
                        .equals(reason),
                "pause and flush failures must each be reported once: " + reason);
    }

    private static void testStopMessageKeepsDistinctSentences() {
        // Only identical whole sentences are merged; a sentence that merely contains
        // another one (or differs slightly) is kept.
        String a = "輸出資源清理失敗。";
        String b = AudioCleanup.RELEASE_FAILED; // "音訊輸出資源清理失敗。" contains a
        require((b + " " + a).equals(AudioCleanup.stopMessage(null, false, b, false, a)),
                "a sentence that is only a substring of another must not be dropped");
        require((AudioCleanup.PAUSE_FAILED + " " + AudioCleanup.FLUSH_FAILED + " "
                        + AudioCleanup.DETACH_FAILED).equals(AudioCleanup.stopMessage(
                        AudioCleanup.PAUSE_FAILED, false,
                        AudioCleanup.PAUSE_FAILED + " " + AudioCleanup.FLUSH_FAILED, false,
                        AudioCleanup.FLUSH_FAILED + " " + AudioCleanup.DETACH_FAILED)),
                "duplicates across run failure, cleanup and stop reason must collapse in first-seen order");
        String fatalTwice = AudioCleanup.stopMessage(null, false, AudioCleanup.FATAL_CLEANUP, true, null);
        require(AudioCleanup.FATAL_CLEANUP.equals(fatalTwice), "the fatal notice must not repeat");
        require("".equals(AudioCleanup.stopMessage(null, false, null, false, "")),
                "an empty stop reason must pass through unchanged");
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

    // ---- Backlog #13 step 3: feedback detection ("confirm before permanent", v0.2) ----

    private static final int BLOCK = 240;

    /** External (open-loop) test signal in [-1, 1] at sample n. */
    private interface Source {
        double at(long n);
    }

    private static final Source SILENT = n -> 0;

    /**
     * Closed acoustic loop: mic = external + g * bandpass3k(left output delayed by
     * {@code delay} samples) + mic noise (-70 dBFS). g is chosen so the small-signal loop
     * gain at 3 kHz exceeds 1 by {@code excessDb} at the snapshot gain (flat EQ, -3 dB
     * stereo trim). Allocation-free per block. {@code pathOn} lets a test remove the
     * acoustic path (earphone moved away from the mic).
     */
    private static final class FeedbackLoop {
        final AudioProcessor processor = new AudioProcessor(RATE, true);
        AudioProcessor.Controls controls;
        final float[] ring;
        final double g;
        final java.util.Random noise = new java.util.Random(7);
        final double b0, b2, a1, a2;
        double x1, x2, y1, y2;
        final short[] mic = new short[BLOCK];
        final short[] out = new short[BLOCK * 2];
        int pos;
        long n;
        int maxAbs;
        boolean pathOn = true;
        /** v0.5: peak of the band-passed fed-back output (the acoustic path, before g) in the last block. */
        double bandPeak;

        FeedbackLoop(AudioProcessor.Controls controls, int delay, double excessDb) {
            this(controls, delay, excessDb, 5.0);
        }

        /** v0.5: same loop with a band-pass of quality factor {@code q} (5 wide, 15 narrow). */
        FeedbackLoop(AudioProcessor.Controls controls, int delay, double excessDb, double q) {
            this.controls = controls;
            ring = new float[delay];
            double w = 2 * Math.PI * 3000 / RATE;
            double alpha = Math.sin(w) / (2 * q);
            double a0 = 1 + alpha;
            b0 = alpha / a0;
            b2 = -alpha / a0;
            a1 = -2 * Math.cos(w) / a0;
            a2 = (1 - alpha) / a0;
            double cap = controls.conservative ? 12 : 18;
            double processorGain = Math.pow(10, Math.max(0, Math.min(cap, controls.gainDb)) / 20.0);
            g = Math.pow(10, excessDb / 20.0) / (processorGain * TRIM);
        }

        void block(Source source) {
            bandPeak = 0;
            for (int i = 0; i < BLOCK; i++) {
                double fed = ring[(pos + i) % ring.length];
                double y = b0 * fed + b2 * x2 - a1 * y1 - a2 * y2;
                x2 = x1;
                x1 = fed;
                y2 = y1;
                y1 = y;
                double v = source.at(n + i) + (pathOn ? g * y : 0) + noise.nextGaussian() * 3e-4;
                bandPeak = Math.max(bandPeak, Math.abs(y));
                mic[i] = (short) Math.max(-32768, Math.min(32767, Math.round(v * 32767)));
            }
            processor.processStereo(mic, BLOCK, controls, out);
            for (int i = 0; i < BLOCK; i++) {
                ring[(pos + i) % ring.length] = out[2 * i] / 32768f;
                maxAbs = Math.max(maxAbs, Math.max(Math.abs((int) out[2 * i]), Math.abs((int) out[2 * i + 1])));
            }
            pos = (pos + BLOCK) % ring.length;
            n += BLOCK;
        }

        /** One sample (same model as {@link #block}), for per-sample checks. */
        void sample(Source source) {
            double fed = ring[pos];
            double y = b0 * fed + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1;
            x1 = fed;
            y2 = y1;
            y1 = y;
            double v = source.at(n) + (pathOn ? g * y : 0) + noise.nextGaussian() * 3e-4;
            mic[0] = (short) Math.max(-32768, Math.min(32767, Math.round(v * 32767)));
            processor.processStereo(mic, 1, controls, out);
            ring[pos] = out[0] / 32768f;
            maxAbs = Math.max(maxAbs, Math.max(Math.abs((int) out[0]), Math.abs((int) out[1])));
            pos = (pos + 1) % ring.length;
            n++;
        }

        /** Runs until {@code seconds} of audio have passed or a stop was requested. */
        void run(Source source, double seconds) {
            long end = n + Math.round(seconds * RATE);
            while (n < end && !processor.feedbackStopRequested()) block(source);
        }

        /** Runs until the event count changes, a stop is requested or the time is up. */
        boolean runUntilEvent(Source source, double seconds) {
            int events = processor.feedbackEventCount();
            long end = n + Math.round(seconds * RATE);
            while (n < end && !processor.feedbackStopRequested()) {
                block(source);
                if (processor.feedbackEventCount() != events) return true;
            }
            return false;
        }
    }

    private static Source tone(double frequency, double amplitude) {
        return n -> amplitude * Math.sin(2 * Math.PI * frequency * n / RATE);
    }

    private static final AudioProcessor.Controls GAIN12 = new AudioProcessor.Controls(0, 0, 0, 12, false, false, 0);
    private static final AudioProcessor.Controls GAIN18 = new AudioProcessor.Controls(0, 0, 0, 18, false, false, 0);

    private static void requireNoFeedbackChange(AudioProcessor p, String label) {
        require(p.feedbackEventCount() == 0, label + ": must not count a confirmed event");
        require(p.feedbackGainCapDb() == -1, label + ": must not reduce the gain");
        require(!p.feedbackStopRequested(), label + ": must not stop");
    }

    private static void testFeedbackConstants() {
        require(AudioProcessor.DUCK_DB == -12f, "duck must be -12 dB");
        require(Math.abs(AudioProcessor.DUCK_GAIN - 0.25119f) < 1e-4f, "duck gain must be 10^(-12/20)");
        require(AudioProcessor.DUCK_REPROBE_DB <= AudioProcessor.DUCK_DB, "re-probe may only be deeper");
        require(AudioProcessor.DUCK_RAMP_SECONDS == 0.002f, "duck ramp must be 2 ms");
        require(AudioProcessor.CONFIRMED_HOLD_SECONDS == 0.100f, "D-3: hold 100 ms");
        require(AudioProcessor.SMOOTH_RISE_SECONDS == 0.050f, "D-3: recovery tau 50 ms");
        require(AudioProcessor.FEEDBACK_GAIN_STEP_DB == 6, "permanent step must be 6 dB");
        require(AudioProcessor.CONFIRM_DROP_DB == 6f, "confirmation drop must be 6 dB");
        require(AudioProcessor.PROBE_WINDOW_SECONDS >= 0.25f, "probe window must cover Bluetooth loops");
        require(AudioProcessor.STOP_PERSISTENT_SECONDS + AudioProcessor.LOOP_ALLOWANCE_SECONDS >= 0.75f,
                "S-a must add the loop allowance to 0.5 s");
        require(AudioProcessor.STOP_REPEAT_WINDOW_SECONDS == 60f, "S-b window must be 60 s");
        require(AudioProcessor.FeedbackDetector.INPUT_GATE_DB <= -60f, "B-1: input gate about -60 dBFS");
        require(AudioProcessor.FEEDBACK_STOP_REASON.equals(
                "持續偵測到疑似嘯叫，已自動停止收音。請確認耳機戴好，再重新開始。"), "D-4 stop text verbatim");
        require(!AudioProcessor.FEEDBACK_STOP_REASON.startsWith(StopMessagesPrefix.STOPPED), "no 已停止。 prefix");
    }

    /** Local copy of the StopMessages prefix (StopMessages is not on this javac list). */
    private static final class StopMessagesPrefix {
        static final String STOPPED = "已停止。";
    }

    private static void testFeedbackDisabledByDefaultConstructor() {
        AudioProcessor p = new AudioProcessor(RATE);
        short[] in = sine(3100, 0.1, RATE * 2);
        short[] out = new short[in.length * 2];
        p.processStereo(in, in.length, GAIN12, out);
        require(p.feedbackProbeCount() == 0 && p.duckGain() == 1f,
                "the 1-arg constructor must keep feedback detection off");
        requireNoFeedbackChange(p, "detection off");
    }

    /** Wired-like loop (10 ms), +4 dB excess at +12 dB: one confirmation, 12 -> 6 dB, then quiet. */
    private static void testFeedbackClosedLoopConfirmsAndReducesOnce() {
        FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, 4);
        require(loop.runUntilEvent(SILENT, 5), "growing feedback must be confirmed");
        AudioProcessor p = loop.processor;
        require(p.feedbackEventCount() == 1 && p.feedbackGainCapDb() == 6, "first event must cap 12 -> 6 dB");
        long confirmedAt = loop.n;
        require(p.smoothedGain() <= (float) Math.pow(10, 6 / 20.0) * 1.0001f, "gain must be capped at once");
        loop.run(SILENT, 10);
        require(p.feedbackEventCount() == 1 && !p.feedbackStopRequested(),
                "after -6 dB the loop gain is below 1: no further event, no stop");
        int late = 0;
        for (int i = 0; i < 50; i++) {
            loop.block(SILENT);
            for (int k = 0; k < BLOCK; k++) late = Math.max(late, Math.abs((int) loop.out[2 * k]));
        }
        require(late < 200, "feedback must have died out after the reduction (peak " + late + ")");
        require(p.duckGain() == 1f, "duck must have recovered to exactly 1");
        require(loop.maxAbs <= 8192, "hard ceiling exceeded");
        System.out.println("  feedback wired: confirmed at " + (confirmedAt * 1000 / RATE) + " ms, probes "
                + p.feedbackProbeCount());
    }

    /** Bluetooth-like loops (200 / 250 ms): confirmation arrives within the probe window. */
    private static void testFeedbackClosedLoopBluetoothDelayConfirmsWithinWindow() {
        for (int delay : new int[] {9600, 12000}) {
            FeedbackLoop loop = new FeedbackLoop(GAIN12, delay, 4);
            AudioProcessor p = loop.processor;
            long probeAt = -1;
            while (loop.n < 10L * RATE && p.feedbackEventCount() == 0) {
                loop.block(SILENT);
                if (probeAt < 0 && p.feedbackProbeCount() > 0) probeAt = p.feedbackLastProbeSample();
            }
            require(p.feedbackEventCount() >= 1, "Bluetooth loop " + delay + " must be confirmed");
            require(p.feedbackExternalCount() == 0, "Bluetooth loop must not be judged external first");
            double waited = (p.processedSamples() - probeAt) / (double) RATE;
            require(waited <= AudioProcessor.PROBE_WINDOW_SECONDS + 0.006,
                    "confirmation must come within the probe window (" + waited + " s)");
            // Not asserted: waited >= one loop delay. In long loops adjacent modes (4-5 Hz
            // apart) beat, and a beat null can meet the drop test earlier (documented
            // limitation, proposal v0.2 section 1.6).
            System.out.println("  feedback loop " + (delay * 1000 / RATE) + " ms: confirmed "
                    + Math.round(waited * 1000) + " ms after the probe started");
        }
    }

    /** Duck: within 2 ms after the detection sample at -12 dB, monotone, always in [floor, 1]. */
    private static void testFeedbackDuckTimingAndRange() {
        AudioProcessor p = new AudioProcessor(RATE, true);
        short[] mono1 = new short[1];
        short[] frame = new short[2];
        Source s = tone(3100, 0.1);
        float prev = 1f;
        long probeAt = -1;
        int rampSamples = Math.round(AudioProcessor.DUCK_RAMP_SECONDS * RATE);
        for (int i = 0; i < RATE; i++) {
            stepStereo(p, (short) Math.round(32767 * s.at(i)), GAIN12, mono1, frame);
            float d = p.duckGain();
            require(d <= 1f && d >= AudioProcessor.DUCK_GAIN - 1e-6f, "duck out of [-12 dB, 1] at " + i);
            if (probeAt < 0 && p.feedbackProbeCount() > 0) {
                probeAt = p.feedbackLastProbeSample();
                require(probeAt == p.processedSamples(), "duck must start on the detection sample");
            }
            if (probeAt >= 0 && p.feedbackState() == AudioProcessor.FEEDBACK_PROBE) {
                require(d <= prev, "duck must not rise while probing (sample " + i + ")");
                long since = p.processedSamples() - probeAt;
                if (since >= rampSamples - 1) {
                    require(Math.abs(d - AudioProcessor.DUCK_GAIN) < 1e-5f,
                            "duck must be at -12 dB within 2 ms (" + since + " samples: " + d + ")");
                }
            }
            prev = d;
        }
        require(probeAt > 0 && probeAt < RATE / 20, "a loud steady tone must be probed within 50 ms");
        require(rampSamples == 96, "2 ms = 96 samples at 48 kHz");
    }

    /** Continuous external 3.1 kHz tone (5 s): probes (incl. deeper re-probes), never counts. */
    private static void testFeedbackExternalSteadyToneOnlyDucks() {
        FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, -100);
        AudioProcessor p = loop.processor;
        float minDuck = 1f;
        Source s = tone(3100, 0.1);
        while (loop.n < 5L * RATE) {
            loop.block(s);
            minDuck = Math.min(minDuck, p.duckGain());
            require(p.smoothedGain() == (float) Math.pow(10, 12f / 20), "external tone must not change the gain");
        }
        require(p.feedbackProbeCount() >= 2 && p.feedbackExternalCount() == p.feedbackProbeCount(),
                "every probe of an external tone must end as external");
        require(minDuck >= AudioProcessor.DUCK_REPROBE_GAIN - 1e-6f, "duck never below the re-probe floor");
        requireNoFeedbackChange(p, "steady external tone");
    }

    /** Smoke alarm temporal-3 (0.5 s on / 0.5 s off x3, 1.5 s off), 3.1 kHz, 13 s. */
    private static void testFeedbackTemporal3AlarmOnlyDucks() {
        FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, -100);
        loop.run(n -> {
            double t = n / (double) RATE;
            double cycle = t % 4.0;
            return cycle < 3.0 && cycle % 1.0 < 0.5 ? 0.1 * Math.sin(2 * Math.PI * 3100 * t) : 0;
        }, 13);
        AudioProcessor p = loop.processor;
        require(p.feedbackProbeCount() >= 9, "each beep is probed (" + p.feedbackProbeCount() + ")");
        require(p.feedbackExternalCount() == p.feedbackProbeCount(), "every beep must be judged external");
        requireNoFeedbackChange(p, "temporal-3 alarm");
    }

    /** CO alarm temporal-4 (4 x 100 ms beeps, 5 s pause): beeps end inside the probe window. */
    private static void testFeedbackTemporal4AlarmOnlyDucks() {
        FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, -100);
        loop.run(n -> {
            double t = n / (double) RATE;
            double cycle = t % 5.8;
            return cycle < 0.8 && cycle % 0.2 < 0.1 ? 0.1 * Math.sin(2 * Math.PI * 3100 * t) : 0;
        }, 20);
        AudioProcessor p = loop.processor;
        require(p.feedbackProbeCount() >= 4, "beeps are probed (" + p.feedbackProbeCount() + ")");
        requireNoFeedbackChange(p, "temporal-4 alarm (a tone that vanishes is not a drop)");
    }

    /** Whistle: 2 kHz, 5 Hz vibrato +-2 %, 1.5 s, gap, 1.2 s, abrupt ends. */
    private static void testFeedbackWhistleOnlyDucks() {
        FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, -100);
        loop.run(n -> {
            double t = n / (double) RATE;
            if ((t > 1.5 && t < 2.0) || t > 3.2) return 0;
            double phase = 2 * Math.PI * 2000 * t - 0.02 * 2000 / 5 * Math.cos(2 * Math.PI * 5 * t);
            return 0.05 * Math.sin(phase);
        }, 4);
        AudioProcessor p = loop.processor;
        require(p.feedbackProbeCount() >= 2, "a whistle is probed (known: indistinguishable for 20 ms)");
        requireNoFeedbackChange(p, "whistle");
    }

    /** 520 Hz square wave (low-frequency alarm): odd harmonics within +-12 bins fail PNPR. */
    private static void testFeedbackSquareWave520HzNotProbed() {
        FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, -100);
        loop.run(n -> ((long) (n * 520 * 2 / (double) RATE)) % 2 == 0 ? 0.1 : -0.1, 5);
        require(loop.processor.feedbackProbeCount() == 0, "520 Hz square wave must not be probed");
        requireNoFeedbackChange(loop.processor, "520 Hz square");
    }

    /** Speech-like harmonic complexes and white noise: never probed. */
    private static void testFeedbackSpeechLikeAndNoiseNotProbed() {
        // Formant-shaped harmonic series with vibrato, gliding f0 and 4 Hz syllables.
        double[] f0s = {100, 150, 220, 300};
        for (double base : f0s) {
            for (boolean glide : new boolean[] {false, true}) {
                FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, -100);
                final double f0 = base;
                final boolean gliding = glide;
                double[] phase = new double[40];
                loop.run(n -> {
                    double t = n / (double) RATE;
                    double f = f0 * (1 + 0.03 * Math.sin(2 * Math.PI * 5 * t)) * (gliding ? 1 + 0.3 * Math.sin(2 * Math.PI * 0.5 * t) : 1);
                    double syllable = gliding ? 0.5 * (1 - Math.cos(2 * Math.PI * 4 * t)) : 1;
                    double v = 0;
                    for (int h = 1; h <= phase.length; h++) {
                        double fh = f * h;
                        if (fh > 8000) break;
                        phase[h - 1] += 2 * Math.PI * fh / RATE;
                        double a = formant(fh, 500, 100) + 0.5 * formant(fh, 1500, 150) + 0.3 * formant(fh, 2500, 200);
                        v += a * Math.sin(phase[h - 1]);
                    }
                    return 0.03 * syllable * v;
                }, 3);
                require(loop.processor.feedbackProbeCount() == 0,
                        "speech-like f0 " + f0 + (glide ? " gliding" : " sustained") + " must not be probed");
                requireNoFeedbackChange(loop.processor, "speech-like");
            }
        }
        // High voice: f0 800 Hz, 2nd harmonic -6 dB.
        FeedbackLoop high = new FeedbackLoop(GAIN12, 480, -100);
        high.run(n -> 0.05 * Math.sin(2 * Math.PI * 800 * n / RATE) + 0.025 * Math.sin(2 * Math.PI * 1600 * n / RATE), 3);
        require(high.processor.feedbackProbeCount() == 0, "high voice (800 Hz + 2nd harmonic) must not be probed");
        // White noise at -20 dBFS for 30 s.
        java.util.Random random = new java.util.Random(20261223L);
        FeedbackLoop noisy = new FeedbackLoop(GAIN12, 480, -100);
        noisy.run(n -> random.nextGaussian() * 0.1, 30);
        require(noisy.processor.feedbackProbeCount() == 0, "white noise must not be probed");
        requireNoFeedbackChange(noisy.processor, "white noise");
    }

    private static double formant(double f, double centre, double bandwidth) {
        double x = (f - centre) / bandwidth;
        return 1 / (1 + x * x);
    }

    /**
     * After a confirmation the applied gain and the recovering duck never exceed the new
     * cap while the snapshot still asks for the old gain; a snapshot at the cap releases
     * it and a later user increase rises smoothly (tau 50 ms).
     */
    private static void testFeedbackRecoveryNeverExceedsNewCap() {
        FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, 4);
        require(loop.runUntilEvent(SILENT, 5), "feedback must be confirmed");
        AudioProcessor p = loop.processor;
        float cap = (float) Math.pow(10, p.feedbackGainCapDb() / 20.0);
        for (int i = 0; i < 2000; i++) {
            loop.block(SILENT);
            require(p.smoothedGain() <= cap * 1.0001f, "gain above the new cap while recovering");
            require(p.duckGain() <= 1f, "duck above 1");
        }
        require(p.duckGain() == 1f, "duck must be back at 1");
        // UI adopts the new value (6 dB): cap released, gain stays 6 dB.
        loop.controls = new AudioProcessor.Controls(0, 0, 0, p.feedbackGainCapDb(), false, false, 0);
        loop.pathOn = false;
        loop.block(SILENT);
        require(Math.abs(p.smoothedGain() - cap) < 1e-4f, "adopted cap keeps the gain");
        // User raises to 9 dB afterwards: allowed, smooth (no jump).
        loop.controls = new AudioProcessor.Controls(0, 0, 0, 9, false, false, 0);
        float before = p.smoothedGain();
        loop.block(SILENT);
        float after = p.smoothedGain();
        require(after > before && after < before * 1.1f, "user increase after adoption must be smooth");
    }

    /** S-a: feedback still detected 0.5 s + loop allowance after a confirmation (Bluetooth loop). */
    private static void testFeedbackStopPersistent() {
        FeedbackLoop loop = new FeedbackLoop(GAIN18, 9600, 30);
        AudioProcessor p = loop.processor;
        long lastConfirm = -1;
        int events = 0;
        while (loop.n < 10L * RATE && !p.feedbackStopRequested()) {
            loop.block(SILENT);
            if (p.feedbackEventCount() != events) {
                events = p.feedbackEventCount();
                lastConfirm = p.processedSamples();
            }
        }
        require(p.feedbackStopRequested() && p.feedbackStopCause() == AudioProcessor.STOP_PERSISTENT,
                "persistent feedback must stop with S-a (cause " + p.feedbackStopCause() + ")");
        require(events >= 1, "S-a only after a confirmation");
        double after = (p.processedSamples() - lastConfirm) / (double) RATE;
        require(after >= AudioProcessor.STOP_PERSISTENT_SECONDS + AudioProcessor.LOOP_ALLOWANCE_SECONDS - 0.006,
                "S-a must not fire before 0.5 s + loop allowance (" + after + " s)");
        requireFadesToSilence(loop);
    }

    /** After a stop request the output ramps to silence (the engine stops before writing). */
    private static void requireFadesToSilence(FeedbackLoop loop) {
        loop.block(SILENT);
        loop.block(SILENT);
        for (short s : loop.out) require(s == 0, "output must be silent after a stop request");
        require(loop.processor.duckGain() == 0f, "duck must be 0 after a stop request");
    }

    /**
     * S-b: three short confirmed episodes 2 s apart stop on the third; spaced 31 s apart
     * (first and third 62 s apart) they do not, and the fourth at 0 dB stops with S-c.
     */
    private static void testFeedbackStopRepeatedAndWindow() {
        FeedbackLoop close = new FeedbackLoop(GAIN18, 480, 24);
        for (int episode = 0; episode < 3; episode++) {
            close.pathOn = true;
            boolean event = close.runUntilEvent(SILENT, 5);
            close.pathOn = false;
            if (episode < 2) {
                require(event, "episode " + episode + " must be confirmed");
                close.run(SILENT, 2);
            }
        }
        AudioProcessor p = close.processor;
        require(p.feedbackStopRequested() && p.feedbackStopCause() == AudioProcessor.STOP_REPEATED,
                "third confirmation within 60 s must stop with S-b (cause " + p.feedbackStopCause() + ")");
        require(p.feedbackEventCount() == 2, "the stopping confirmation is not counted as an event");
        require(p.feedbackGainCapDb() == 6, "18 -> 12 -> 6 before the stop");
        requireFadesToSilence(close);

        FeedbackLoop spaced = new FeedbackLoop(GAIN18, 480, 24);
        AudioProcessor q = spaced.processor;
        int[] expectedCaps = {12, 6, 0};
        for (int episode = 0; episode < 3; episode++) {
            spaced.pathOn = true;
            require(spaced.runUntilEvent(SILENT, 5), "spaced episode " + episode + " must be confirmed");
            spaced.pathOn = false;
            require(!q.feedbackStopRequested(), "first and third 62 s apart must not stop (episode " + episode + ")");
            require(q.feedbackGainCapDb() == expectedCaps[episode], "cap after episode " + episode);
            spaced.run(SILENT, 31);
        }
        spaced.pathOn = true;
        spaced.run(SILENT, 5);
        require(q.feedbackStopRequested() && q.feedbackStopCause() == AudioProcessor.STOP_GAIN_ZERO,
                "confirmation at 0 dB must stop with S-c (cause " + q.feedbackStopCause() + ")");
        require(q.feedbackEventCount() == 3, "three counted events before S-c");
        require(spaced.maxAbs <= 8192 && close.maxAbs <= 8192, "hard ceiling exceeded");
    }

    /** S-c: confirmed feedback with the makeup gain already at 0 dB stops at once. */
    private static void testFeedbackStopGainZero() {
        FeedbackLoop loop = new FeedbackLoop(new AudioProcessor.Controls(0, 0, 0, 0, false, false, 0), 480, 6);
        loop.run(SILENT, 5);
        AudioProcessor p = loop.processor;
        require(p.feedbackStopRequested() && p.feedbackStopCause() == AudioProcessor.STOP_GAIN_ZERO,
                "confirmation at 0 dB must stop with S-c (cause " + p.feedbackStopCause() + ")");
        require(p.feedbackEventCount() == 0 && p.feedbackGainCapDb() == -1, "S-c does not count or cap");
        requireFadesToSilence(loop);
        // Not before a confirmation: the same tone injected externally never stops.
        FeedbackLoop external = new FeedbackLoop(new AudioProcessor.Controls(0, 0, 0, 0, false, false, 0), 480, -100);
        external.run(tone(3000, 0.3), 5);
        requireNoFeedbackChange(external.processor, "external tone at 0 dB");
    }

    /** Red line: extreme gain/EQ, saturated loops, full-scale inputs: every sample <= 8192. */
    private static void testFeedbackExtremeStaysUnderCeiling() {
        AudioProcessor.Controls max = new AudioProcessor.Controls(12, 12, 12, 18, false, false, 0);
        java.util.Random random = new java.util.Random(99);
        for (double excess : new double[] {6, 24, 60}) {
            for (int delay : new int[] {240, 9600}) {
                FeedbackLoop loop = new FeedbackLoop(max, delay, excess);
                loop.run(n -> (n / RATE) % 3 == 1 ? (random.nextBoolean() ? 1.0 : -1.0)
                        : (n / RATE) % 3 == 2 ? Math.sin(2 * Math.PI * 3000 * n / RATE) : 0, 6);
                require(loop.maxAbs <= 8192, "hard ceiling exceeded (excess " + excess + ", delay " + delay + ")");
            }
        }
        // Mono reference path with detection on, full-scale square and tone.
        AudioProcessor p = new AudioProcessor(RATE, true);
        short[] buf = new short[RATE * 3];
        for (int i = 0; i < buf.length; i++) {
            buf[i] = i < RATE ? (i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE)
                    : (short) Math.round(32767 * Math.sin(2 * Math.PI * 3000 * i / RATE));
        }
        p.process(buf, buf.length, max);
        for (short s : buf) require(Math.abs((int) s) <= 8192, "mono path with detection exceeded the ceiling");
        require(p.duckGain() <= 1f, "duck above 1");
    }

    /** Zero allocation in the audio loop (detector, duck, confirmation and stop paths included). */
    private static void testFeedbackLoopAllocatesNothing() {
        java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean)) {
            System.out.println("  feedback zero-allocation: NOT VERIFIED (no com.sun.management.ThreadMXBean)");
            return;
        }
        com.sun.management.ThreadMXBean hotspot = (com.sun.management.ThreadMXBean) bean;
        if (!hotspot.isThreadAllocatedMemorySupported()) {
            System.out.println("  feedback zero-allocation: NOT VERIFIED (allocation counting unsupported)");
            return;
        }
        hotspot.setThreadAllocatedMemoryEnabled(true);
        // Warm up the JIT on a separate loop, then measure a fresh loop that probes an
        // external tone, confirms feedback, caps the gain and finally requests a stop.
        FeedbackLoop warm = new FeedbackLoop(GAIN18, 480, 24);
        warm.run(tone(3100, 0.1), 3);
        FeedbackLoop loop = new FeedbackLoop(GAIN18, 480, 24);
        Source external = tone(3100, 0.1);
        long[] marks = new long[2];
        marks[0] = hotspot.getCurrentThreadAllocatedBytes();
        marks[1] = hotspot.getCurrentThreadAllocatedBytes();
        long overhead = marks[1] - marks[0];
        loop.pathOn = false;
        for (int i = 0; i < 400; i++) loop.block(external);
        loop.pathOn = true;
        for (int i = 0; i < 4000 && !loop.processor.feedbackStopRequested(); i++) loop.block(SILENT);
        marks[1] = hotspot.getCurrentThreadAllocatedBytes();
        long allocated = marks[1] - marks[0] - overhead;
        require(loop.processor.feedbackProbeCount() >= 2 && loop.processor.feedbackEventCount() >= 1,
                "measured run must include probes and a confirmation");
        require(allocated == 0, "audio loop allocated " + allocated + " bytes");
        System.out.println("  feedback zero-allocation: verified (0 bytes over "
                + loop.n + " samples, probes " + loop.processor.feedbackProbeCount()
                + ", events " + loop.processor.feedbackEventCount()
                + ", stop " + loop.processor.feedbackStopRequested() + ")");
    }

    // ---- B-3 (2026-12-23): confirmation needs causal evidence synchronised with the duck ----

    /** Open loop (no acoustic path): external source + mic noise; returns the processor. */
    private static AudioProcessor runOpen(Source source, double seconds, float gainDb) {
        FeedbackLoop loop = new FeedbackLoop(
                new AudioProcessor.Controls(0, 0, 0, gainDb, false, false, 0), 480, -100);
        loop.pathOn = false;
        loop.run(source, seconds);
        require(loop.maxAbs <= 8192, "hard ceiling exceeded");
        return loop.processor;
    }

    private static double sine3100(long n) {
        return Math.sin(2 * Math.PI * 3100 * n / RATE);
    }

    /**
     * Causality: with the two-stage probe a loop of delay D confirms only after the step
     * (D) and the timed rise after the partial reopening (another D), i.e. >= 2 D after the
     * probe started; wired loops confirm within about 100 ms.
     */
    private static void testFeedbackCausalTimingMatchesLoopDelay() {
        for (int delay : new int[] {240, 480, 1440, 4800, 9600, 12000}) {
            FeedbackLoop loop = new FeedbackLoop(GAIN12, delay, 4);
            require(loop.runUntilEvent(SILENT, 10), "loop " + delay + " must be confirmed");
            AudioProcessor p = loop.processor;
            double waited = (p.processedSamples() - p.feedbackLastProbeSample()) / (double) RATE;
            double loopSeconds = delay / (double) RATE;
            require(waited >= 2 * loopSeconds - 0.006, "confirmation before 2 D cannot be causal (loop "
                    + delay + ": " + waited + " s)");
            require(waited <= 2 * loopSeconds + 0.1, "confirmation too late (loop " + delay + ": " + waited + " s)");
            System.out.println("  causal probe, loop " + Math.round(loopSeconds * 1000) + " ms: confirmed "
                    + Math.round(waited * 1000) + " ms after its probe started (probes " + p.feedbackProbeCount() + ")");
        }
    }

    /** Steady 3.1 kHz tone, then exponential decay 30..190 dB/s: never confirmed (+6/12/18 dB). */
    private static void testFeedbackExponentialDecayNeverConfirms() {
        for (double rate : new double[] {30, 60, 100, 140, 190}) {
            for (double hold : new double[] {0.03, 0.05, 0.1, 0.2, 0.3}) {
                for (float gain : new float[] {6, 12, 18}) {
                    AudioProcessor p = runOpen(n -> {
                        double t = n / (double) RATE;
                        return 0.1 * (t < hold ? 1 : Math.pow(10, -rate * (t - hold) / 20)) * sine3100(n);
                    }, 2, gain);
                    requireNoFeedbackChange(p, "exponential decay " + rate + " dB/s after " + hold + " s, +" + gain);
                }
            }
        }
    }

    /** Linear fade-out over 20..300 ms, and an abrupt end at every sub-frame offset. */
    private static void testFeedbackLinearFadeAndAbruptEndNeverConfirm() {
        for (double fade : new double[] {0.02, 0.05, 0.1, 0.2, 0.3}) {
            for (double hold : new double[] {0.03, 0.05, 0.1, 0.2}) {
                for (float gain : new float[] {6, 12, 18}) {
                    AudioProcessor p = runOpen(n -> {
                        double t = n / (double) RATE;
                        return 0.1 * (t < hold ? 1 : Math.max(0, 1 - (t - hold) / fade)) * sine3100(n);
                    }, 2, gain);
                    requireNoFeedbackChange(p, "linear fade " + fade + " s after " + hold + " s, +" + gain);
                }
            }
        }
        for (int offset = 0; offset < 480; offset += 7) {
            final int end = 4800 + offset;
            AudioProcessor p = runOpen(n -> n < end ? 0.1 * sine3100(n) : 0, 1, 12);
            requireNoFeedbackChange(p, "abrupt end at sample " + end);
        }
    }

    /** A chime every 5 s decaying 40 / 60 dB/s at +18 dB (v0.2 stopped on this within 15 s). */
    private static void testFeedbackRepeatedChimeAtPlus18NeverConfirms() {
        for (double rate : new double[] {40, 60}) {
            AudioProcessor p = runOpen(n -> {
                double t = n / (double) RATE;
                return 0.1 * Math.pow(10, -rate * (t % 5.0) / 20) * sine3100(n);
            }, 20, 18);
            require(p.feedbackProbeCount() >= 4, "each chime is probed");
            requireNoFeedbackChange(p, "chime " + rate + " dB/s every 5 s at +18");
        }
    }

    /**
     * 3.1 kHz source gated as temporal-3, temporal-4 or a single 20 ms knock (every 3 s),
     * plus a reverberant tail (energy builds and decays with RT60; direct-to-reverberant
     * ratio DRR): RT60 0.2/0.4/0.6/0.8 s x DRR -10/0/+10 dB x gain +6/+12/+18 dB.
     */
    private static void testFeedbackReverberantAlarmsAndKnockNeverConfirm() {
        String[] names = {"temporal-3", "temporal-4", "knock"};
        java.util.function.DoublePredicate[] gates = {
            t -> { double c = t % 4.0; return c < 3.0 && c % 1.0 < 0.5; },
            t -> { double c = t % 5.8; return c < 0.8 && c % 0.2 < 0.1; },
            t -> t % 3.0 < 0.02,
        };
        int runs = 0;
        for (int k = 0; k < gates.length; k++) {
            for (double rt60 : new double[] {0.2, 0.4, 0.6, 0.8}) {
                for (double drr : new double[] {-10, 0, 10}) {
                    for (float gain : new float[] {6, 12, 18}) {
                        AudioProcessor p = runOpen(reverberant(gates[k], rt60, drr), 9, gain);
                        requireNoFeedbackChange(p, names[k] + " RT60 " + rt60 + " DRR " + drr + " +" + gain);
                        runs++;
                    }
                }
            }
        }
        require(runs == 108, "reverberation matrix must cover 108 cases");
    }

    /** Direct gated tone + reverberant tone whose envelope follows the gate with RT60. */
    private static Source reverberant(java.util.function.DoublePredicate on, double rt60, double drrDb) {
        double perSample = Math.pow(10, -60.0 / 20 / (rt60 * RATE));
        double reverbAmplitude = 0.1 * Math.pow(10, -drrDb / 20);
        double[] envelope = {0};
        long[] last = {-1};
        return n -> {
            boolean active = on.test(n / (double) RATE);
            if (n != last[0]) {
                envelope[0] = active ? 1 - (1 - envelope[0]) * perSample : envelope[0] * perSample;
                last[0] = n;
            }
            return (active ? 0.1 * sine3100(n) : 0)
                    + reverbAmplitude * envelope[0] * Math.sin(2 * Math.PI * 3100 * n / RATE + 1.3);
        };
    }

    /**
     * D-6 (decided): -24 dB re-probe only when the tone is very loud; failed deep re-probes
     * of one tone back off 1 -> 2 -> 4 s (cap 4 s); an interruption resets. NIT4: duty
     * limits for a continuous loud external tone.
     */
    private static void testFeedbackDeepReprobeGatingBackoffAndDuty() {
        // Moderate tone (input -40 dBFS, +12 dB: estimated output -28 dBFS): never deeper than -12 dB.
        AudioProcessor quiet = runOpen(n -> 0.01 * sine3100(n), 6, 12);
        requireNoFeedbackChange(quiet, "moderate continuous tone");
        require(quiet.feedbackProbeCount() >= 3, "moderate tone is re-probed");
        float[] minDuck = {1f};
        // Loud tone (input -20 dBFS, +12 dB: estimated output -8 dBFS): deep re-probes with back-off.
        FeedbackLoop loud = new FeedbackLoop(GAIN12, 480, -100);
        loud.pathOn = false;
        long[] starts = new long[16];
        int count = 0;
        long deep = 0, ducked = 0, deepLate = 0;
        Source tone = n -> 0.1 * sine3100(n);
        while (loud.n < 30L * RATE) {
            loud.block(tone);
            AudioProcessor p = loud.processor;
            if (p.feedbackProbeCount() > count && count < starts.length) starts[count++] = p.feedbackLastProbeSample();
            float d = p.duckGain();
            minDuck[0] = Math.min(minDuck[0], d);
            if (d < AudioProcessor.DUCK_GAIN - 1e-4f) {
                deep += BLOCK;
                if (loud.n > 10L * RATE) deepLate += BLOCK;
            }
            if (d < 0.99f) ducked += BLOCK;
        }
        requireNoFeedbackChange(loud.processor, "loud continuous tone");
        require(minDuck[0] >= AudioProcessor.DUCK_REPROBE_GAIN - 1e-6f, "never below -24 dB");
        require(minDuck[0] < AudioProcessor.DUCK_GAIN - 1e-3f, "a loud tone gets the deep re-probe");
        require(count >= 6, "loud tone probes: " + count);
        double[] minGap = {1.0, 2.0, 4.0, 4.0, 4.0};
        for (int i = 1; i < 6; i++) {
            double gap = (starts[i] - starts[i - 1]) / (double) RATE;
            require(gap >= minGap[i - 1], "re-probe " + i + " too early: " + gap + " s");
            require(gap <= AudioProcessor.REPROBE_MAX_SECONDS + AudioProcessor.PROBE_WINDOW_SECONDS,
                    "back-off must be capped at 4 s: " + gap + " s");
        }
        double total = loud.n;
        double deepDuty = deep / total, deepDutyLate = deepLate / (total - 10.0 * RATE), duckDuty = ducked / total;
        // Asymptotic deep duty <= drop window / (4 s cap + drop window) = 0.07, plus ramps.
        require(deepDutyLate <= 0.09, "deep re-probe duty after 10 s " + deepDutyLate);
        require(deepDuty <= 0.10, "deep re-probe duty over 30 s " + deepDuty);
        require(duckDuty <= 0.20, "total ducked duty over 30 s " + duckDuty);
        System.out.println("  D-6 loud continuous tone 30 s: deep duty " + Math.round(deepDuty * 1000) / 10.0
                + " % (after 10 s " + Math.round(deepDutyLate * 1000) / 10.0 + " %), ducked "
                + Math.round(duckDuty * 1000) / 10.0 + " %");
        // An interruption (>= 2 frames) resets the back-off: the next onset is a first -12 dB probe.
        FeedbackLoop gap = new FeedbackLoop(GAIN12, 480, -100);
        gap.pathOn = false;
        gap.run(tone, 4);
        int before = gap.processor.feedbackProbeCount();
        gap.run(SILENT, 0.1);
        float lowest = 1f;
        long end = gap.n + RATE / 2;
        while (gap.n < end) {
            gap.block(tone);
            lowest = Math.min(lowest, gap.processor.duckGain());
        }
        require(gap.processor.feedbackProbeCount() == before + 1, "a new onset after a gap is probed at once");
        require(lowest >= AudioProcessor.DUCK_GAIN - 1e-6f, "after an interruption the probe is -12 dB again");
    }

    /**
     * NIT1: in CONFIRMED only detections of the confirmed tone (|bin - trackBin| <= 2) extend
     * the hold and count towards S-a; an unrelated external tone that starts right after
     * the confirmation must not keep the state alive or stop the processor.
     */
    private static void testFeedbackPersistentStopCountsOnlyConfirmedTone() {
        FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, 4);
        require(loop.runUntilEvent(SILENT, 5), "feedback must be confirmed");
        AudioProcessor p = loop.processor;
        int confirmedBin = p.feedbackTrackBin();
        Source other = n -> 0.1 * Math.sin(2 * Math.PI * 1500 * n / RATE);
        boolean leftConfirmed = false;
        long end = loop.n + 3L * RATE;
        while (loop.n < end) {
            loop.block(other);
            if (p.feedbackState() != AudioProcessor.FEEDBACK_CONFIRMED) leftConfirmed = true;
        }
        require(leftConfirmed, "an unrelated tone must not hold the CONFIRMED state");
        require(!p.feedbackStopRequested(), "an unrelated tone must not trigger S-a");
        require(p.feedbackEventCount() == 1, "the 1.5 kHz external tone is not a second event");
        require(Math.abs(confirmedBin - Math.round(3000 * 512.0 / RATE)) <= 2, "confirmed bin is the 3 kHz howl");
    }

    // ---- 2026-12-24 v0.5: stop verification by mute probe (advisor C-1..C-7) ----

    /** C-1..C-4 hard limits as constants (hearing-health-advisor, conditional acceptance). */
    private static void testFeedbackMuteVerifyConstantsMeetAdvisorLimits() {
        require(AudioProcessor.MUTE_EXTRA_SECONDS == 0.040f, "C-1: each mute = D^ + 40 ms");
        require(AudioProcessor.MUTE_MAX_SECONDS <= 0.400f, "C-1: one mute at most 400 ms");
        // The largest D^ the DOWN stage can measure is the drop window (300 ms <= 360 ms):
        // mute, restore and mute together stay <= 1.2 s, and D^ > 360 ms never lengthens a mute.
        double longest = Math.min(AudioProcessor.DROP_WINDOW_SECONDS + AudioProcessor.MUTE_EXTRA_SECONDS,
                AudioProcessor.MUTE_MAX_SECONDS);
        require(AudioProcessor.DROP_WINDOW_SECONDS <= 0.360f, "C-1: D^ never exceeds 360 ms");
        require(3 * longest <= 1.2 + 1e-6, "C-1: mute + restore + mute <= 1.2 s (" + 3 * longest + ")");
        require(AudioProcessor.MUTE_RAMP_SECONDS >= 0.002f && AudioProcessor.MUTE_RAMP_SECONDS == 0.005f,
                "C-3: 5 ms raised-cosine ramp (>= 2 ms)");
        require(AudioProcessor.MUTE_BACKOFF_MIN_SECONDS >= 4f, "C-4: back-off starts at >= 4 s");
        require(AudioProcessor.MUTE_BACKOFF_MAX_SECONDS <= 60f, "C-4: back-off cap 60 s");
        require(AudioProcessor.MUTE_BACKOFF_MAX_SECONDS == 16f, "C-4 (lead 2026-12-24 after the advisor): cap 16 s");
        require(AudioProcessor.MUTE_BACKOFF_RESET_SECONDS >= 1f, "C-4: reset only after the tone is gone >= 1 s");
        require(AudioProcessor.MUTE_BUDGET_SECONDS <= 3f && AudioProcessor.MUTE_BUDGET_WINDOW_SECONDS >= 60f,
                "C-4: <= 3 s of mute within any 60 s");
        require(AudioProcessor.MUTE_DROP_DB > AudioProcessor.PRE_DIP_DB,
                "silent-window drop must exceed the pre-window dip (no AM depth passes both)");
        require(AudioProcessor.PRE_WINDOW_FRAMES * 0.005 >= 0.1 - 1e-9,
                "pre-window + silent window cover >= 100 ms (one period of any AM >= 10 Hz)");
        require(AudioProcessor.ARM_SECONDS <= AudioProcessor.STOP_REPEAT_WINDOW_SECONDS, "arm <= S-b window");
    }

    /**
     * Per sample, on S-c (5 ms loop), S-b (100 ms loop, EQ +12) and S-a (200 ms loop) paths:
     * the mute multiplier moves by at most the raised-cosine slope (no hard cut, C-3), is
     * only below 1 inside a verification, at most 2 mute segments per verification, each
     * <= D^ + 40 ms + ramp, the whole sequence <= 1.2 s (C-1); during a verification the
     * duck stays <= -12 dB and the makeup gain never rises (C-2); every sample <= 8192.
     */
    private static void testFeedbackMuteVerifyRampRestoreAndSequenceLimits() {
        Object[][] cases = {
            {new AudioProcessor.Controls(0, 0, 0, 0, false, false, 0), 240, 12.0},
            {new AudioProcessor.Controls(12, 12, 12, 18, false, false, 0), 4800, 18.0},
            {GAIN18, 9600, 30.0},
        };
        int rampSamples = Math.round(AudioProcessor.MUTE_RAMP_SECONDS * RATE);
        double maxSlope = Math.PI / (2 * rampSamples) + 1e-5;
        for (Object[] c : cases) {
            FeedbackLoop loop = new FeedbackLoop((AudioProcessor.Controls) c[0], (Integer) c[1], (Double) c[2]);
            AudioProcessor p = loop.processor;
            float prevMute = 1f;
            boolean inVerify = false, muting = false;
            long verifyStart = -1, muteStart = -1, firstMute = -1, lastMuteEnd = -1;
            int segments = 0, verifications = 0;
            float gainAtVerify = 0f;
            int lag = 0;
            while (loop.n < 15L * RATE && !p.feedbackStopRequested()) {
                loop.sample(SILENT);
                float m = p.muteGain();
                require(m >= 0f && m <= 1f, "mute multiplier out of [0, 1]");
                require(Math.abs(m - prevMute) <= maxSlope, "C-3: mute step " + Math.abs(m - prevMute)
                        + " exceeds the 5 ms raised-cosine slope");
                boolean verifying = p.feedbackState() == AudioProcessor.FEEDBACK_VERIFY;
                if (verifying && !inVerify) {
                    inVerify = true;
                    verifications++;
                    verifyStart = loop.n;
                    segments = 0;
                    firstMute = -1;
                    gainAtVerify = p.smoothedGain();
                    lag = Math.max(1, p.feedbackLoopDelayFrames());
                } else if (!verifying && inVerify) {
                    inVerify = false;
                }
                if (verifying && loop.n - verifyStart > Math.round(AudioProcessor.DUCK_RAMP_SECONDS * RATE)) {
                    // After the 2 ms duck ramp (an armed verification may start from IDLE).
                    require(p.duckGain() <= AudioProcessor.DUCK_GAIN + 1e-6f, "C-2: restore above -12 dB");
                    require(p.smoothedGain() <= gainAtVerify * 1.0001f, "C-2: makeup gain rose during verification");
                }
                if (m < 1f && !muting) {
                    muting = true;
                    muteStart = loop.n;
                    require(verifying, "a mute may only start inside a verification");
                    segments++;
                    require(segments <= 2, "C-1: at most 2 mute segments per verification");
                    if (firstMute < 0) firstMute = loop.n;
                } else if (m == 1f && muting) {
                    muting = false;
                    lastMuteEnd = loop.n;
                    long length = lastMuteEnd - muteStart;
                    long limit = Math.min(Math.round((AudioProcessor.DROP_WINDOW_SECONDS
                            + AudioProcessor.MUTE_EXTRA_SECONDS) * RATE), Math.round(AudioProcessor.MUTE_MAX_SECONDS * RATE))
                            + 2L * rampSamples;
                    require(length <= limit, "C-1: mute segment " + length + " samples > " + limit);
                    require(lastMuteEnd - firstMute <= Math.round(1.2 * RATE) + 2L * rampSamples,
                            "C-1: mute sequence longer than 1.2 s");
                }
                prevMute = m;
            }
            require(p.feedbackStopRequested(), "case " + c[1] + ": the howl must stop");
            require(verifications >= 1, "case " + c[1] + ": the stop must come from a verification");
            require(loop.maxAbs <= 8192, "hard ceiling exceeded (mute path)");
            System.out.println("  mute verify per-sample limits, loop " + ((Integer) c[1] * 1000 / RATE) + " ms: stop cause "
                    + p.feedbackStopCause() + " at " + Math.round(loop.n * 1000.0 / RATE) + " ms, verifications "
                    + verifications + ", muted " + Math.round(p.feedbackMutedSamples() * 1000.0 / RATE) + " ms");
        }
    }

    /**
     * Hard requirement: saturated or growing feedback stops within N s. Gain 0 (S-c; the
     * makeup gain cannot be lowered any further), Q5 / Q15, loops 5 / 100 / 200 ms, EQ flat /
     * all +12, excess 6 / 12 dB: N = 10 s. Gain 18 (S-a / S-b), the saturated / growing cases
     * of the same grid that v0.3 confirms: N = 15 s. Excluded (documented, proposal 0.5):
     * cases whose microphone saturates so deeply that no confirmation ever happens (also in
     * v0.3; D-10, stop only after confirmation). Every sample <= 8192.
     */
    private static void testFeedbackSaturatedOrGrowingHowlAlwaysStops() {
        int[] delays = {240, 4800, 9600};
        double worst = 0;
        int runs = 0;
        for (double q : new double[] {5, 15}) {
            for (int delay : delays) {
                for (float eq : new float[] {0, 12}) {
                    for (double excess : new double[] {6, 12}) {
                        FeedbackLoop loop = new FeedbackLoop(new AudioProcessor.Controls(eq, eq, eq, 0, false, false, 0),
                                delay, excess, q);
                        loop.run(SILENT, 10);
                        String label = "gain 0 Q" + (int) q + " loop " + (delay * 1000 / RATE) + " ms EQ " + (int) eq
                                + " X " + (int) excess;
                        require(loop.processor.feedbackStopRequested(), label + ": must stop within 10 s");
                        require(loop.maxAbs <= 8192, label + ": hard ceiling exceeded");
                        worst = Math.max(worst, loop.n / (double) RATE);
                        runs++;
                    }
                }
            }
        }
        double worst0 = worst;
        // {Q, loop ms, EQ dB, excess dB} at gain 18.
        double[][] loud = {
            {5, 5, 0, 24}, {5, 5, 12, 12}, {5, 5, 12, 18}, {5, 5, 12, 24},
            {5, 100, 0, 24}, {5, 100, 12, 12}, {5, 100, 12, 18}, {5, 100, 12, 24},
            {5, 200, 0, 18}, {5, 200, 0, 24}, {5, 200, 12, 12}, {5, 200, 12, 18}, {5, 200, 12, 24},
            {15, 5, 0, 24}, {15, 5, 12, 12}, {15, 5, 12, 18}, {15, 5, 12, 24},
            {15, 100, 0, 18}, {15, 100, 12, 12}, {15, 200, 12, 12},
        };
        worst = 0;
        for (double[] c : loud) {
            float eq = (float) c[2];
            FeedbackLoop loop = new FeedbackLoop(new AudioProcessor.Controls(eq, eq, eq, 18, false, false, 0),
                    (int) (c[1] * RATE / 1000), c[3], c[0]);
            loop.run(SILENT, 15);
            String label = "gain 18 Q" + (int) c[0] + " loop " + (int) c[1] + " ms EQ " + (int) eq + " X " + (int) c[3];
            require(loop.processor.feedbackStopRequested(), label + ": must stop within 15 s");
            require(loop.maxAbs <= 8192, label + ": hard ceiling exceeded");
            worst = Math.max(worst, loop.n / (double) RATE);
            runs++;
        }
        System.out.println("  saturated / growing feedback: " + runs + " runs all stopped; latest stop gain 0 "
                + Math.round(worst0 * 100) / 100.0 + " s, gain 18 " + Math.round(worst * 100) / 100.0 + " s");
        // N3 (review round 4): over the whole grid Q5/Q15 x loop 5/100/200 ms x gain 0/18 x
        // EQ 0/+12 x excess 6/12/18/24, every case with at least one confirmation stops or is
        // gone (band-passed output below -30 dBFS for the last 2 s) within 15 s, or within 90 s for the slow ones;
        // the cases excluded from "must stop" are exactly the never-confirmed ones (deep
        // microphone saturation, D-10; identical in v0.3).
        java.util.Set<String> expectedNever = new java.util.TreeSet<>(java.util.Arrays.asList(
                "Q15 gain 0 EQ 0 loop 100 ms X 18", "Q15 gain 0 EQ 0 loop 100 ms X 24",
                "Q15 gain 0 EQ 0 loop 200 ms X 24", "Q15 gain 0 EQ 12 loop 100 ms X 18",
                "Q15 gain 0 EQ 12 loop 100 ms X 24", "Q15 gain 0 EQ 12 loop 200 ms X 24",
                "Q15 gain 0 EQ 12 loop 5 ms X 24", "Q15 gain 18 EQ 12 loop 100 ms X 24",
                "Q15 gain 18 EQ 12 loop 200 ms X 24", "Q5 gain 0 EQ 0 loop 5 ms X 24",
                "Q5 gain 0 EQ 12 loop 200 ms X 24"));
        java.util.Set<String> never = new java.util.TreeSet<>();
        int slow = 0;
        for (double q : new double[] {5, 15}) {
            for (int ms : new int[] {5, 100, 200}) {
                for (float g : new float[] {0, 18}) {
                    for (float eq : new float[] {0, 12}) {
                        for (double excess : new double[] {6, 12, 18, 24}) {
                            String label = "Q" + (int) q + " gain " + (int) g + " EQ " + (int) eq + " loop " + ms
                                    + " ms X " + (int) excess;
                            FeedbackLoop loop = new FeedbackLoop(new AudioProcessor.Controls(eq, eq, eq, g, false, false, 0),
                                    ms * RATE / 1000, excess, q);
                            AudioProcessor p = loop.processor;
                            boolean confirmed = false;
                            long lastActivity = 0;
                            long limit = 15L * RATE;
                            while (loop.n < limit && !p.feedbackStopRequested()) {
                                loop.block(SILENT);
                                int st = p.feedbackState();
                                if (st == AudioProcessor.FEEDBACK_CONFIRMED || st == AudioProcessor.FEEDBACK_VERIFY) confirmed = true;
                                // Howl present: the band-passed output (same Q as the acoustic path) above -30 dBFS.
                                if (loop.bandPeak > Math.pow(10, -30 / 20.0)) lastActivity = loop.n;
                                boolean gone = loop.n - lastActivity >= 2L * RATE;
                                if (loop.n >= limit && !gone && confirmed && limit == 15L * RATE) {
                                    limit = 90L * RATE; // slow case: allow up to 90 s
                                    slow++;
                                }
                            }
                            boolean gone = loop.n - lastActivity >= 2L * RATE;
                            require(loop.maxAbs <= 8192, label + ": hard ceiling exceeded");
                            if (p.feedbackStopRequested() || gone) continue;
                            require(!confirmed, label + ": confirmed but neither stopped nor gone within 90 s");
                            never.add(label);
                        }
                    }
                }
            }
        }
        require(never.equals(expectedNever), "N3: never-confirmed (excluded) set changed: " + never);
        System.out.println("  N3 grid: 96 runs; confirmed cases all stopped or gone (" + slow
                + " needed more than 15 s); excluded = " + never.size() + " never-confirmed cases");
    }

    /** dB amplitude modulation as in the v0.5 scan harness (phase offset from rate and depth). */
    private static Source amTone(double rate, double depth, boolean square, double f) {
        double ph = (rate * 7.3 + depth) % 1.0;
        return n -> {
            double t = n / (double) RATE;
            double s = Math.sin(2 * Math.PI * (rate * t + ph));
            double m = square ? (s >= 0 ? 1 : 0) : 0.5 + 0.5 * s;
            return 0.1 * Math.pow(10, -depth / 20 * m) * Math.sin(2 * Math.PI * f * n / RATE);
        };
    }

    /**
     * Hard requirement: external tones never stop (v0.3 stopped on every case below, v0.4
     * on the gated / step ones, 914cf4c on the review round 4 hopping-step seeds): dB-sine / square AM 10..24 Hz x 12..60 dB, gated AM alarms
     * (0.5 s on / 0.5 s off), linear vibrato, trills, random same-pitch level steps, at
     * +0 (S-c path), +12 and +18 dB. False confirmations (-6 dB, counted) are allowed by the
     * 2026-12-23 ruling and only reported. Every sample <= 8192.
     */
    private static void testFeedbackModulatedExternalTonesNeverStop() {
        java.util.List<Object[]> cases = new java.util.ArrayList<>();
        double[][] am = {
            {12, 24, 0, 0}, {12, 40, 0, 12}, {14, 60, 0, 0}, {14, 60, 0, 18}, {16, 12, 0, 0},
            {18, 18, 0, 18}, {22, 30, 0, 18}, {12, 60, 0, 12}, {14, 18, 0, 12}, {10, 60, 0, 0},
            {24, 12, 0, 0}, {12, 18, 1, 0}, {12, 18, 1, 12}, {12, 18, 1, 18},
        };
        for (double[] c : am) {
            cases.add(new Object[] {(c[2] == 1 ? "square" : "sine") + " AM " + c[0] + " Hz " + c[1] + " dB +" + c[3],
                    amTone(c[0], c[1], c[2] == 1, 3100), (float) c[3], 15.0});
        }
        double[][] gated = {
            {14, 12, 0, 0}, {14, 24, 0, 0}, {14, 40, 0, 0}, {14, 40, 0, 18}, {14, 60, 0, 0}, {14, 60, 0, 12},
            {10, 60, 0, 0}, {10, 60, 0, 12}, {10, 40, 0, 0}, {18, 24, 0, 18}, {14, 12, 1, 0},
        };
        for (double[] c : gated) {
            double rate = c[0], depth = c[1];
            boolean square = c[2] == 1;
            cases.add(new Object[] {"gated AM " + rate + " Hz " + depth + " dB +" + c[3], (Source) n -> {
                double t = n / (double) RATE;
                if (t % 1.0 >= 0.5) return 0;
                double s = Math.sin(2 * Math.PI * rate * t);
                double m = square ? (s >= 0 ? 1 : 0) : 0.5 + 0.5 * s;
                return 0.1 * Math.pow(10, -depth / 20 * m) * sine3100(n);
            }, (float) c[3], 27.0});
        }
        for (double rate : new double[] {6, 16, 24}) {
            cases.add(new Object[] {"linear vibrato " + rate + " Hz", (Source) n -> {
                double t = n / (double) RATE;
                return 0.1 * (1 - 0.75 * (0.5 + 0.5 * Math.sin(2 * Math.PI * rate * t))) * sine3100(n);
            }, 0f, 15.0});
        }
        for (double rate : new double[] {10, 16, 24}) {
            for (float gain : new float[] {0, 18}) {
                cases.add(new Object[] {"trill " + rate + "/s +" + gain, (Source) n -> {
                    double t = n / (double) RATE;
                    double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * ((t * rate) % 1.0));
                    double f = ((long) (t * rate)) % 2 == 1 ? 3400 : 3100;
                    return 0.1 * w * Math.sin(2 * Math.PI * f * n / RATE);
                }, gain, 15.0});
            }
        }
        // Review round 4: random level steps on 12 rotating pitches (every 0.6 s or 1.5 s),
        // gain 18: these seeds stopped v0.5 at 914cf4c (B-1 notch re-search 44 -> 1 frame,
        // B-2 "gone" with a silence that began before D^); run past the old stop time.
        double[][] hopping = {{5240, 0.6, 90}, {20024, 0.6, 160}, {20076, 0.6, 95}, {20060, 0.6, 75},
            {20172, 0.6, 70}, {20070, 0.6, 80}, {20020, 1.5, 85}};
        for (double[] c : hopping) {
            cases.add(new Object[] {"hopping steps seed " + (int) c[0] + " every " + c[1] + " s",
                    hoppingSteps((int) c[0], c[1]), 18f, c[2]});
        }
        int[][] steps = {{0, 0}, {2, 0}, {2, 18}, {3, 0}, {6, 0}, {6, 18}, {7, 0}, {7, 18}, {11, 0}, {20, 0}, {20, 18}};
        for (int[] c : steps) {
            java.util.Random random = new java.util.Random(1000 + c[0]);
            double[] level = {0.1};
            long[] next = {0};
            cases.add(new Object[] {"random steps seed " + c[0] + " +" + c[1], (Source) n -> {
                if (n >= next[0]) {
                    next[0] = n + (long) ((0.02 + random.nextDouble() * 0.28) * RATE);
                    level[0] = Math.pow(10, (-34 + random.nextDouble() * 26) / 20);
                }
                return level[0] * sine3100(n);
            }, (float) c[1], 24.0});
        }
        int events = 0, verifications = 0;
        for (Object[] c : cases) {
            FeedbackLoop loop = new FeedbackLoop(new AudioProcessor.Controls(0, 0, 0, (Float) c[2], false, false, 0),
                    480, -100);
            loop.pathOn = false;
            loop.run((Source) c[1], (Double) c[3]);
            AudioProcessor p = loop.processor;
            require(!p.feedbackStopRequested(), c[0] + " must not stop (cause " + p.feedbackStopCause() + ")");
            require(loop.maxAbs <= 8192, c[0] + ": hard ceiling exceeded");
            events += p.feedbackEventCount();
            verifications += p.feedbackVerifyCount();
        }
        require(verifications >= 1, "the set must reach the mute verification at least once");
        System.out.println("  modulated external tones: " + cases.size() + " runs, stops 0, false confirmations "
                + events + ", mute verifications " + verifications);
    }

    /** Review round 4 source: random level steps (-34..-8 dBFS, 20..300 ms) on 12 pitches rotating every {@code hop} s. */
    private static Source hoppingSteps(int seed, double hop) {
        java.util.Random r = new java.util.Random(seed);
        double[] freqs = {900, 1250, 1600, 2000, 2400, 2850, 3300, 3800, 4300, 4900, 5500, 6200};
        double[] level = {0.1};
        long[] next = {0};
        return n -> {
            if (n >= next[0]) {
                next[0] = n + (long) ((0.02 + r.nextDouble() * 0.28) * RATE);
                level[0] = Math.pow(10, (-34 + r.nextDouble() * 26) / 20);
            }
            return level[0] * Math.sin(2 * Math.PI * freqs[(int) (n / (double) RATE / hop) % freqs.length] * n / RATE);
        };
    }

    /**
     * C-4: a verification that ends "external" backs the same tone off 4 s, then 8 s, ...
     * 16 s (cap 16 s, lead 2026-12-24; was 60 s); the global budget keeps muting <= 3 s within
     * any 60 s; the product default RETRACT never ends lower than KEEP (set explicitly here
     * for the comparison). Scenario:
     * a real 3 kHz howl (gain 18, 10 ms loop, S-b path) and an external 3 kHz tone that
     * sounds exactly while a verification runs, so every verification sees sound in its
     * silent window.
     */
    private static void testFeedbackMuteVerifyExternalBacksOffAndBudget() {
        float[] finalGain = new float[2];
        for (int policy = 0; policy < 2; policy++) {
            FeedbackLoop loop = new FeedbackLoop(GAIN18, 480, 24);
            AudioProcessor p = loop.processor;
            // Product default is RETRACT (lead 2026-12-24); policy 0 forces KEEP for the comparison.
            if (policy == 0) p.setMuteCancelPolicy(AudioProcessor.MUTE_CANCEL_KEEP);
            boolean[] masked = {false};
            Source masker = n -> masked[0] ? 0.3 * Math.sin(2 * Math.PI * 3000 * n / RATE) : 0;
            long[] starts = new long[16];
            int count = 0;
            long[] mutedAt = new long[(int) (90L * RATE / BLOCK) + 2];
            int blocks = 0;
            while (loop.n < 90L * RATE && !p.feedbackStopRequested()) {
                loop.block(masker);
                if (p.feedbackVerifyCount() > count && count < starts.length) starts[count++] = loop.n;
                masked[0] = p.feedbackState() == AudioProcessor.FEEDBACK_VERIFY;
                mutedAt[blocks++] = p.feedbackMutedSamples();
            }
            require(!p.feedbackStopRequested(), "a masked verification must never stop");
            require(count >= 3, "verifications under the masker: " + count);
            for (int i = 1; i < count; i++) {
                double gap = (starts[i] - starts[i - 1]) / (double) RATE;
                double min = Math.min(AudioProcessor.MUTE_BACKOFF_MIN_SECONDS * Math.pow(2, i - 1),
                        AudioProcessor.MUTE_BACKOFF_MAX_SECONDS);
                require(gap >= min - 0.01, "C-4: verification " + i + " after " + gap + " s < " + min + " s");
            }
            int window = 60 * RATE / BLOCK;
            for (int b = window; b < blocks; b++) {
                double muted = (mutedAt[b] - mutedAt[b - window]) / (double) RATE;
                require(muted <= AudioProcessor.MUTE_BUDGET_SECONDS, "C-4: " + muted + " s muted within 60 s");
            }
            require(p.feedbackVerifyExternalCount() == count || p.feedbackVerifyExternalCount() == count - 1,
                    "every finished masked verification ends external");
            finalGain[policy] = p.smoothedGain();
            if (policy == 0) {
                StringBuilder gaps = new StringBuilder();
                for (int i = 1; i < count; i++) gaps.append(Math.round((starts[i] - starts[i - 1]) / (double) RATE * 10) / 10.0).append(' ');
                System.out.println("  C-4 back-off under a masker: verifications " + count + ", gaps s " + gaps
                        + "muted " + Math.round(p.feedbackMutedSamples() * 1000.0 / RATE) + " ms in 90 s");
            }
            require(loop.maxAbs <= 8192, "hard ceiling exceeded");
        }
        require(finalGain[1] >= finalGain[0] - 1e-6f, "RETRACT must never end quieter than KEEP");
    }

    // ---- D-9 (decided 2026-12-23), ported from v0.4 unchanged ----

    /**
     * D-9 (decided): every failed re-probe of the same tone backs off 1 -> 2 -> 4 s, also at
     * -12 dB; M1: a tone that becomes loud enough for the deep re-probe resets the wait to
     * 1 s and is then probed at -24 dB.
     */
    private static void testFeedbackAllReprobesBackOffAndLoudResets() {
        FeedbackLoop quiet = new FeedbackLoop(GAIN12, 480, -100);
        quiet.pathOn = false;
        long[] starts = new long[8];
        int count = 0;
        float lowest = 1f;
        while (quiet.n < 20L * RATE) {
            quiet.block(n -> 0.01 * sine3100(n));
            AudioProcessor p = quiet.processor;
            if (p.feedbackProbeCount() > count && count < starts.length) starts[count++] = p.feedbackLastProbeSample();
            lowest = Math.min(lowest, p.duckGain());
        }
        requireNoFeedbackChange(quiet.processor, "moderate continuous tone");
        require(lowest >= AudioProcessor.DUCK_GAIN - 1e-6f, "moderate tone stays at -12 dB");
        double[] minGap = {1.0, 2.0, 4.0, 4.0};
        for (int i = 1; i <= 4; i++) {
            double gap = (starts[i] - starts[i - 1]) / (double) RATE;
            require(gap >= minGap[i - 1] && gap <= AudioProcessor.REPROBE_MAX_SECONDS + AudioProcessor.PROBE_WINDOW_SECONDS,
                    "D-9 re-probe gap " + i + ": " + gap + " s");
        }
        // M1: moderate for 8 s (back-off grows to 4 s), then 10x louder: re-probed at -24 dB
        // no later than 1 s (+ one probe) after the change.
        FeedbackLoop rising = new FeedbackLoop(GAIN12, 480, -100);
        rising.pathOn = false;
        Source step = n -> (n < 8L * RATE ? 0.01 : 0.1) * sine3100(n);
        rising.run(step, 8);
        int before = rising.processor.feedbackProbeCount();
        float deepest = 1f;
        long firstNew = -1;
        while (rising.n < 10L * RATE) {
            rising.block(step);
            deepest = Math.min(deepest, rising.processor.duckGain());
            if (firstNew < 0 && rising.processor.feedbackProbeCount() > before) {
                firstNew = rising.processor.feedbackLastProbeSample();
            }
        }
        require(firstNew > 0 && firstNew - 8L * RATE <= (long) ((AudioProcessor.REPROBE_SECONDS
                + AudioProcessor.PROBE_WINDOW_SECONDS) * RATE), "M1: loud tone re-probed within about 1 s");
        require(deepest < AudioProcessor.DUCK_GAIN - 1e-3f, "M1: the re-probe after getting loud is -24 dB");
        requireNoFeedbackChange(rising.processor, "tone getting louder");
    }

    /**
     * C4-c (advisor 2026-12-24) with the product default RETRACT: when a stop verification
     * ends "external", the -6 dB of that confirmation is withdrawn (the cap returns to its
     * value before the verification) and the -12 dB duck is released without a step: the
     * duck rises by at most the D-3 one-pole step (tau 50 ms) per sample, the mute
     * multiplier is already back to 1, and the makeup gain rises smoothly (no jump).
     * Scenario: real howl (gain 18, 10 ms loop, S-b path) and an external 3 kHz tone that
     * sounds exactly while a verification runs.
     */
    private static void testFeedbackExternalVerdictRetractsAndReleasesDuckSmoothly() {
        FeedbackLoop loop = new FeedbackLoop(GAIN18, 480, 24);
        AudioProcessor p = loop.processor;
        boolean[] masked = {false};
        Source masker = n -> masked[0] ? 0.3 * Math.sin(2 * Math.PI * 3000 * n / RATE) : 0;
        int capBefore = Integer.MIN_VALUE;
        double riseStep = 1 - Math.exp(-1.0 / (AudioProcessor.SMOOTH_RISE_SECONDS * RATE));
        int checked = 0;
        while (loop.n < 30L * RATE && checked == 0) {
            loop.sample(masker);
            boolean verifying = p.feedbackState() == AudioProcessor.FEEDBACK_VERIFY;
            if (verifying && !masked[0]) capBefore = p.feedbackGainCapDb();
            masked[0] = verifying;
            if (p.feedbackVerifyExternalCount() > 0) {
                require(p.feedbackGainCapDb() == capBefore,
                        "RETRACT: cap after the external verdict " + p.feedbackGainCapDb() + " != before " + capBefore);
                float prevDuck = p.duckGain(), prevGain = p.smoothedGain();
                for (int i = 0; i < RATE / 2; i++) {
                    loop.sample(SILENT);
                    if (p.feedbackState() != AudioProcessor.FEEDBACK_IDLE) break; // a new probe may start
                    float duck = p.duckGain(), gain = p.smoothedGain();
                    require(duck >= prevDuck - 1e-7f, "C4-c: duck fell after the external verdict");
                    require(duck - prevDuck <= (1 - prevDuck) * riseStep + 1e-6,
                            "C4-c: duck step " + (duck - prevDuck) + " larger than the tau 50 ms rise");
                    require(gain - prevGain <= Math.max(0, (Math.pow(10, 18 / 20.0) - prevGain)) * riseStep + 1e-5,
                            "C4-c: makeup gain jumped after the retraction");
                    if (i >= Math.round(AudioProcessor.MUTE_RAMP_SECONDS * RATE)) {
                        require(p.muteGain() == 1f, "mute multiplier must be back to 1");
                    }
                    prevDuck = duck;
                    prevGain = gain;
                    checked++;
                }
            }
        }
        require(checked > 100, "an external verdict must have been reached and followed (" + checked + " samples)");
        require(!p.feedbackStopRequested(), "a masked verification must not stop");
        require(loop.maxAbs <= 8192, "hard ceiling exceeded");
    }

    /**
     * Sections 0.5.2 / 0.5.3 frequency memory. The 2-argument constructor keeps it off (the
     * v0.3 tests assert that every alarm beep is probed): every T3 beep is probed (>= 40 of
     * the 45 beeps in 60 s). On (the 3-argument constructor / the same setting through the
     * test hook): only the first beep is probed, the alarm is attenuated by >= 6 dB for at
     * most 10 % of its on-time (advisor target), nothing is counted or stopped; <= 8192.
     */
    private static void testFeedbackFrequencyMemoryOffByDefaultAndCutsAlarmDucking() {
        // The 3-argument constructor enables it: open-loop T3 at +12 dB, 60 s, <= 2 probes.
        AudioProcessor on3 = new AudioProcessor(RATE, true, true);
        short[] mono = new short[BLOCK];
        short[] stereo = new short[2 * BLOCK];
        for (long n = 0; n < 60L * RATE; n += BLOCK) {
            for (int i = 0; i < BLOCK; i++) {
                double c = ((n + i) / (double) RATE) % 4.0;
                mono[i] = (short) Math.round(c < 3.0 && c % 1.0 < 0.5 ? 3277 * Math.sin(2 * Math.PI * 3000 * (n + i) / RATE) : 0);
            }
            on3.processStereo(mono, BLOCK, GAIN12, stereo);
        }
        require(on3.feedbackProbeCount() <= 2, "3-argument constructor: memory on (" + on3.feedbackProbeCount() + " probes)");
        requireNoFeedbackChange(on3, "T3 alarm, 3-argument constructor");
        Source t3 = n -> {
            double c = (n / (double) RATE) % 4.0;
            return c < 3.0 && c % 1.0 < 0.5 ? 0.1 * Math.sin(2 * Math.PI * 3000 * n / RATE) : 0;
        };
        for (int enabled = 0; enabled < 2; enabled++) {
            FeedbackLoop loop = new FeedbackLoop(GAIN12, 480, -100);
            loop.pathOn = false;
            if (enabled == 1) loop.processor.setFrequencyMemorySeconds(AudioProcessor.FREQ_MEMORY_SECONDS);
            long on = 0, attenuated = 0;
            float gain12 = (float) Math.pow(10, 12 / 20.0);
            while (loop.n < 60L * RATE) {
                long start = loop.n;
                loop.block(t3);
                double c = (start / (double) RATE) % 4.0;
                if (c < 3.0 && c % 1.0 < 0.5) {
                    on++;
                    AudioProcessor p = loop.processor;
                    double factor = p.duckGain() * p.muteGain() * (p.smoothedGain() / gain12);
                    if (factor < Math.pow(10, -6 / 20.0)) attenuated++;
                }
            }
            AudioProcessor p = loop.processor;
            requireNoFeedbackChange(p, "T3 alarm, memory " + (enabled == 1 ? "on" : "off"));
            require(loop.maxAbs <= 8192, "hard ceiling exceeded");
            double share = 100.0 * attenuated / on;
            if (enabled == 0) {
                require(p.feedbackProbeCount() >= 40, "memory off: every beep (45 in 60 s) is probed (" + p.feedbackProbeCount() + ")");
            } else {
                require(p.feedbackProbeCount() <= 2, "memory on: only the first beep is probed (" + p.feedbackProbeCount() + ")");
                require(share <= 10.0, "memory on: alarm attenuated >= 6 dB for " + share + " % of its on-time");
            }
            System.out.println("  T3 3 kHz alarm 60 s, frequency memory " + (enabled == 1 ? "on" : "off") + ": probes "
                    + p.feedbackProbeCount() + ", >= 6 dB for " + Math.round(share * 10) / 10.0 + " % of on-time");
        }
    }

    /**
     * Section 0.5.3 (lead's acceptance 3): with frequency memory on, a howl that starts right
     * after a same-frequency alarm was judged external (T3 at 3 kHz for 8 s, then the alarm
     * stops and the acoustic path opens) is let through by the growth escape: confirmed
     * within 10 s, band-passed output above -30 dBFS for at most 5 s within 30 s, every
     * sample <= 8192. Cases: the worst of the harness alarmhowl matrix.
     */
    private static void testFeedbackFrequencyMemoryLetsGrowingHowlThrough() {
        double[][] cases = {{5, 200, 12, 16}, {5, 200, 12, 8}, {5, 100, 18, 16}, {15, 200, 18, 16}, {5, 5, 12, 16}};
        double worst = 0;
        for (double[] c : cases) {
            FeedbackLoop loop = new FeedbackLoop(new AudioProcessor.Controls(0, 0, 0, (float) c[2], false, false, 0),
                    (int) (c[1] * RATE / 1000), c[3], c[0]);
            AudioProcessor p = loop.processor;
            p.setFrequencyMemorySeconds(AudioProcessor.FREQ_MEMORY_SECONDS);
            loop.pathOn = false;
            loop.run(n -> {
                double cy = (n / (double) RATE) % 4.0;
                return cy < 3.0 && cy % 1.0 < 0.5 ? 0.1 * Math.sin(2 * Math.PI * 3000 * n / RATE) : 0;
            }, 8);
            require(p.feedbackExternalCount() >= 1, "the alarm must have been judged external first");
            long switchAt = loop.n, confirmedAt = -1, exposed = 0;
            loop.pathOn = true;
            while (loop.n < switchAt + 30L * RATE && !p.feedbackStopRequested()) {
                loop.block(SILENT);
                int st = p.feedbackState();
                if (confirmedAt < 0 && (st == AudioProcessor.FEEDBACK_CONFIRMED || st == AudioProcessor.FEEDBACK_VERIFY)) {
                    confirmedAt = loop.n;
                }
                if (loop.bandPeak > Math.pow(10, -30 / 20.0)) exposed += BLOCK;
            }
            if (confirmedAt < 0 && p.feedbackStopRequested()) confirmedAt = loop.n;
            String label = "Q" + (int) c[0] + " loop " + (int) c[1] + " ms gain " + (int) c[2] + " X " + (int) c[3];
            require(confirmedAt >= 0 && confirmedAt - switchAt <= 10L * RATE, label + ": not confirmed within 10 s");
            double seconds = exposed / (double) RATE;
            require(seconds <= 5.0, label + ": exposure " + seconds + " s > 5 s after a remembered alarm");
            require(loop.maxAbs <= 8192, label + ": hard ceiling exceeded");
            worst = Math.max(worst, seconds);
        }
        System.out.println("  howl after a remembered same-frequency alarm: worst exposure " + Math.round(worst * 100) / 100.0 + " s");
    }

    /**
     * Section 0.5.3: with frequency memory on, the review round 4 hopping-step seeds that
     * stopped the first memory variant (all through the D^ re-search: 20062, 20135, 20150
     * every 1.5 s; 20060, 20164 every 0.6 s) and the round 4 seed 5240 must not stop; every
     * sample <= 8192. With memory on every verification is strict (no re-search).
     */
    private static void testFeedbackFrequencyMemoryHoppingStepsNeverStop() {
        double[][] seeds = {{20062, 1.5, 115}, {20135, 1.5, 115}, {20150, 1.5, 55}, {20060, 0.6, 75},
            {20164, 0.6, 170}, {5240, 0.6, 90}};
        int verifications = 0;
        for (double[] c : seeds) {
            FeedbackLoop loop = new FeedbackLoop(GAIN18, 480, -100);
            loop.processor.setFrequencyMemorySeconds(AudioProcessor.FREQ_MEMORY_SECONDS);
            loop.pathOn = false;
            loop.run(hoppingSteps((int) c[0], c[1]), c[2]);
            require(!loop.processor.feedbackStopRequested(), "memory on: hopping steps seed " + (int) c[0]
                    + " must not stop (cause " + loop.processor.feedbackStopCause() + ")");
            require(loop.maxAbs <= 8192, "hard ceiling exceeded");
            verifications += loop.processor.feedbackVerifyCount();
        }
        System.out.println("  memory on, hopping-step seeds: 6 runs, stops 0, verifications " + verifications);
    }
}
