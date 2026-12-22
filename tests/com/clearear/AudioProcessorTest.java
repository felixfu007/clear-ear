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

    private static short[] processStereo(short[] input, AudioProcessor.Controls controls) {
        short[] mono = input.clone();
        short[] stereo = new short[mono.length * 2];
        new AudioProcessor(RATE).processStereo(mono, mono.length, controls, stereo);
        require(Arrays.equals(mono, input), "processStereo must not modify its mono input");
        return stereo;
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
