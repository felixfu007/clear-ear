package com.clearear;

/**
 * JVM tests for the output buffer decision logic used by AudioEngine's low-latency warm-up.
 * Sizes are output frames at 48 kHz (48 frames = 1 ms). The Android side (whether the system
 * honours setBufferSizeInFrames, real underrun behaviour) needs on-device verification.
 */
public final class OutputBufferTunerTest {
    private static final int BLOCK = 240;
    private static final int NO = OutputBufferTuner.NO_CHANGE;

    public static void main(String[] args) {
        testParseFrames();
        testFloorAndStep();
        testCleanDescentReachesFloorAndStops();
        testUnderrunSettlesOnLastSafePlusOneStep();
        testBaselineUnderrunKeepsInitialSize();
        testLargeInitialHalvesThenSteps();
        testSettleNeverExceedsCeiling();
        testBurstLargerThanInitialMeansNoTrials();
        testInitialSmallerThanBlockIsNeverRaised();
        testSystemRefusingToShrinkEndsSearch();
        testSystemRoundingIsAuthoritative();
        testApplyErrorDuringSearchKeepsValidatedSize();
        testFinishWarmupAbandonsUnvalidatedTrial();
        testFinishWarmupAtBaselineKeepsInitial();
        testMainLoopNeedsConsecutiveUnderrunWindows();
        testMainLoopGrowthCappedAtCeiling();
        testMainLoopNeverShrinks();
        testMainLoopGrowErrorStopsFurtherAttempts();
        testRandomSequencesStayWithinBounds();
        testRejectsNonPositiveSizes();
        System.out.println("OutputBufferTuner tests passed");
    }

    private static void testParseFrames() {
        require(OutputBufferTuner.parseFrames(null) == 0, "null burst must be unknown");
        require(OutputBufferTuner.parseFrames("") == 0, "empty burst must be unknown");
        require(OutputBufferTuner.parseFrames("abc") == 0, "garbage burst must be unknown");
        require(OutputBufferTuner.parseFrames("-96") == 0, "negative burst must be unknown");
        require(OutputBufferTuner.parseFrames("0") == 0, "zero burst must be unknown");
        require(OutputBufferTuner.parseFrames(" 192 ") == 192, "burst must be parsed");
    }

    private static void testFloorAndStep() {
        OutputBufferTuner unknown = new OutputBufferTuner(480, BLOCK, 0);
        require(unknown.floorFrames() == 240, "floor must be one processing block");
        require(unknown.stepFrames() == OutputBufferTuner.DEFAULT_STEP_FRAMES, "default step");
        require(unknown.ceilingFrames() == 480, "ceiling must be the initial size");
        OutputBufferTuner bigBurst = new OutputBufferTuner(960, BLOCK, 384);
        require(bigBurst.floorFrames() == 384, "floor must be the burst when larger than a block");
        require(bigBurst.stepFrames() == 384, "step must be the burst");
        OutputBufferTuner smallBurst = new OutputBufferTuner(480, BLOCK, 96);
        require(smallBurst.floorFrames() == 240, "floor must never go below a block");
    }

    /** 480 -> 384 -> 288 -> 240 with no underruns, then stop at the floor. */
    private static void testCleanDescentReachesFloorAndStops() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 0);
        require(t.onWarmupWindow(0) == 384, "first trial");
        t.onApplied(384);
        require(t.onWarmupWindow(0) == 288, "second trial");
        t.onApplied(288);
        require(t.onWarmupWindow(0) == 240, "third trial clamps to floor");
        t.onApplied(240);
        require(t.onWarmupWindow(0) == NO, "no trial below the floor");
        require(t.isWarmupDone(), "search must end at the floor");
        require(t.currentFrames() == 240, "final size must be the floor");
        require(t.onWarmupWindow(5) == NO, "done search ignores later windows");
    }

    /** Underrun at 288 after 384 was clean: settle on 384 + 96 = 480 (capped). */
    private static void testUnderrunSettlesOnLastSafePlusOneStep() {
        OutputBufferTuner t = new OutputBufferTuner(576, BLOCK, 0);
        require(t.onWarmupWindow(0) == 480, "576 -> 480");
        t.onApplied(480);
        require(t.onWarmupWindow(0) == 384, "480 -> 384");
        t.onApplied(384);
        require(t.onWarmupWindow(0) == 288, "384 -> 288");
        t.onApplied(288);
        require(t.onWarmupWindow(1) == 480, "underrun must settle on lastSafe(384) + step");
        t.onApplied(480);
        require(t.isWarmupDone(), "underrun must end the search");
        require(t.currentFrames() == 480, "settled size");
        require(t.currentFrames() <= t.ceilingFrames(), "settled size within ceiling");
    }

    private static void testBaselineUnderrunKeepsInitialSize() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 0);
        require(t.onWarmupWindow(3) == NO, "underrun at the initial size must change nothing");
        require(t.isWarmupDone(), "and must end the search");
        require(t.currentFrames() == 480, "initial size kept");
    }

    /** A large system minimum (1924) is halved first, then stepped near the floor. */
    private static void testLargeInitialHalvesThenSteps() {
        OutputBufferTuner t = new OutputBufferTuner(1924, BLOCK, 0);
        require(t.onWarmupWindow(0) == 962, "halve 1924");
        t.onApplied(962);
        require(t.onWarmupWindow(0) == 481, "halve 962");
        t.onApplied(481);
        require(t.onWarmupWindow(0) == 385, "step below the linear region");
        t.onApplied(385);
        require(t.onWarmupWindow(2) == 577, "settle on 481 + 96");
        t.onApplied(577);
        require(t.isWarmupDone() && t.currentFrames() == 577, "settled at 577");
    }

    private static void testSettleNeverExceedsCeiling() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 0);
        require(t.onWarmupWindow(0) == 384, "first trial");
        t.onApplied(384);
        require(t.onWarmupWindow(1) == 480, "settle must be min(480 + 96, ceiling 480)");
    }

    private static void testBurstLargerThanInitialMeansNoTrials() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 960);
        require(t.floorFrames() == 480, "floor clamps to the ceiling");
        require(t.onWarmupWindow(0) == NO, "no trial possible");
        require(t.isWarmupDone() && t.currentFrames() == 480, "initial kept");
        require(t.onMainWindow(1) == NO && t.onMainWindow(1) == NO, "nothing to grow");
    }

    private static void testInitialSmallerThanBlockIsNeverRaised() {
        OutputBufferTuner t = new OutputBufferTuner(192, BLOCK, 96);
        require(t.floorFrames() == 192 && t.ceilingFrames() == 192, "bounds clamp to initial");
        require(t.onWarmupWindow(0) == NO, "no trial");
        t.onMainWindow(1);
        require(t.onMainWindow(1) == NO, "never grows beyond the initial size");
    }

    private static void testSystemRefusingToShrinkEndsSearch() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 0);
        require(t.onWarmupWindow(0) == 384, "trial");
        t.onApplied(480);
        require(t.isWarmupDone(), "no progress must end the search");
        require(t.currentFrames() == 480, "system value is authoritative");
        require(t.onWarmupWindow(0) == NO, "no further trials");
    }

    private static void testSystemRoundingIsAuthoritative() {
        OutputBufferTuner t = new OutputBufferTuner(960, BLOCK, 192);
        require(t.onWarmupWindow(0) == 480, "960 halves to 480");
        t.onApplied(480);
        require(t.onWarmupWindow(0) == 288, "480 -> 288 (one burst step)");
        t.onApplied(300);
        require(t.currentFrames() == 300, "rounded value recorded");
        require(t.onWarmupWindow(1) == 672, "settle uses the validated 480 + one burst step");
        t.onApplied(672);
        require(t.currentFrames() == 672 && t.currentFrames() <= t.ceilingFrames(), "settled");
    }

    private static void testApplyErrorDuringSearchKeepsValidatedSize() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 0);
        require(t.onWarmupWindow(0) == 384, "trial");
        t.onApplied(-3);
        require(t.isWarmupDone(), "error must end the search");
        require(t.currentFrames() == 480, "track keeps its old (validated) size");
        require(t.finishWarmup() == NO, "nothing to revert");
    }

    private static void testFinishWarmupAbandonsUnvalidatedTrial() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 0);
        require(t.onWarmupWindow(0) == 384, "trial");
        t.onApplied(384);
        require(t.onWarmupWindow(0) == 288, "second trial");
        t.onApplied(288);
        require(t.finishWarmup() == 384, "budget end must revert to the last validated size");
        t.onApplied(384);
        require(t.isWarmupDone() && t.currentFrames() == 384, "reverted");
        require(t.finishWarmup() == NO, "second finish is a no-op");
    }

    private static void testFinishWarmupAtBaselineKeepsInitial() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 0);
        require(t.finishWarmup() == NO, "no window observed: keep initial");
        require(t.isWarmupDone() && t.currentFrames() == 480, "initial kept");
    }

    private static OutputBufferTuner settledAtFloor() {
        OutputBufferTuner t = new OutputBufferTuner(480, BLOCK, 0);
        for (int target = t.onWarmupWindow(0); target != NO; target = t.onWarmupWindow(0)) {
            t.onApplied(target);
        }
        require(t.currentFrames() == 240, "helper must reach the floor");
        return t;
    }

    private static void testMainLoopNeedsConsecutiveUnderrunWindows() {
        OutputBufferTuner t = settledAtFloor();
        require(t.onMainWindow(1) == NO, "one window is not persistent");
        require(t.onMainWindow(0) == NO, "a clean window resets");
        require(t.onMainWindow(4) == NO, "strike one again");
        require(t.onMainWindow(2) == 336, "two consecutive windows grow one step");
        t.onApplied(336);
        require(t.onMainWindow(1) == NO, "strikes reset after growing");
    }

    private static void testMainLoopGrowthCappedAtCeiling() {
        OutputBufferTuner t = settledAtFloor();
        int grows = 0;
        for (int i = 0; i < 40; i++) {
            int target = t.onMainWindow(1);
            if (target != NO) {
                require(target <= t.ceilingFrames(), "growth must not exceed the ceiling");
                require(target > t.currentFrames(), "main loop only grows");
                t.onApplied(target);
                grows++;
            }
        }
        require(t.currentFrames() == 480, "growth stops at the initial size");
        require(grows == 3, "240 -> 336 -> 432 -> 480: three grows, got " + grows);
    }

    private static void testMainLoopNeverShrinks() {
        OutputBufferTuner t = settledAtFloor();
        for (int i = 0; i < 20; i++) require(t.onMainWindow(0) == NO, "clean windows never change size");
        for (int i = 0; i < 20; i++) require(t.onMainWindow(-1) == NO, "negative delta treated as clean");
        require(t.currentFrames() == 240, "size unchanged");
    }

    private static void testMainLoopGrowErrorStopsFurtherAttempts() {
        OutputBufferTuner t = settledAtFloor();
        t.onMainWindow(1);
        require(t.onMainWindow(1) == 336, "grow request");
        t.onApplied(-1);
        require(t.currentFrames() == 240, "failed grow keeps size");
        for (int i = 0; i < 10; i++) require(t.onMainWindow(1) == NO, "no retries after an error");
    }

    /** Deterministic pseudo-random underrun/rounding sequences never break the bounds. */
    private static void testRandomSequencesStayWithinBounds() {
        long seed = 12345;
        int[] initials = {192, 240, 480, 512, 960, 1924, 3844};
        int[] bursts = {0, 48, 96, 192, 240, 256, 480, 1024};
        for (int initial : initials) {
            for (int burst : bursts) {
                for (int run = 0; run < 50; run++) {
                    OutputBufferTuner t = new OutputBufferTuner(initial, BLOCK, burst);
                    int floor = t.floorFrames();
                    int ceiling = t.ceilingFrames();
                    require(floor <= ceiling && ceiling == initial, "bounds");
                    for (int w = 0; w < 30 && !t.isWarmupDone(); w++) {
                        seed = seed * 6364136223846793005L + 1442695040888963407L;
                        int delta = (int) ((seed >>> 33) % 4) == 0 ? 1 : 0;
                        int before = t.currentFrames();
                        int target = t.onWarmupWindow(delta);
                        if (target != NO) {
                            require(target >= floor && target <= ceiling, "warm-up target out of bounds");
                            if (delta == 0) require(target < before, "clean window may only shrink");
                            t.onApplied(target);
                        }
                    }
                    int target = t.finishWarmup();
                    if (target != NO) {
                        require(target >= floor && target <= ceiling, "finish target out of bounds");
                        t.onApplied(target);
                    }
                    require(t.currentFrames() <= ceiling, "warm-up result above the initial size");
                    for (int w = 0; w < 60; w++) {
                        seed = seed * 6364136223846793005L + 1442695040888963407L;
                        int delta = (int) ((seed >>> 33) % 3) == 0 ? 0 : 1;
                        int before = t.currentFrames();
                        target = t.onMainWindow(delta);
                        if (target != NO) {
                            require(target > before && target <= ceiling, "main target out of bounds");
                            t.onApplied(target);
                        }
                    }
                    require(t.currentFrames() <= ceiling, "main loop exceeded the initial size");
                    require(t.currentFrames() >= floor, "size below the floor");
                }
            }
        }
    }

    private static void testRejectsNonPositiveSizes() {
        boolean threw = false;
        try {
            new OutputBufferTuner(0, BLOCK, 0);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        require(threw, "zero initial size must be rejected");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
