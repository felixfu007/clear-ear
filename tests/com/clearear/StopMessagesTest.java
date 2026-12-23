package com.clearear;

import java.util.HashSet;
import java.util.Set;

/**
 * JVM tests for StopMessages.compose (backlog #15). Expected strings are copied
 * verbatim from docs/系統規格書.md §3.3 (停止條件一覽 + 最終訊息組成), not from the
 * implementation's constants, so a wording drift in either place fails here.
 */
public final class StopMessagesTest {
    private static final NoiseSuppressorController.Failure NONE = NoiseSuppressorController.Failure.NONE;
    private static final NoiseSuppressorController.Failure UNSUPPORTED =
            NoiseSuppressorController.Failure.UNSUPPORTED;
    private static final NoiseSuppressorController.Failure SETUP_FAILED =
            NoiseSuppressorController.Failure.SETUP_FAILED;
    private static final NoiseSuppressorController.Failure NOT_DEBUG_BUILD =
            NoiseSuppressorController.Failure.NOT_DEBUG_BUILD;

    // Spec §3.3 verbatim wording.
    private static final String STOPPED = "已停止。";
    private static final String NEXT_STEP = "請先關閉內部測試開關，再開始收音。";
    private static final String UNSUPPORTED_CAUSE = "此裝置不支援 NoiseSuppressor 內部測試，未開始收音。";
    private static final String UNSUPPORTED_TEST = "測試結果：平台回報此裝置沒有 NoiseSuppressor，本次未套用。"
            + "開關仍為開啟；技術細節見 logcat 標籤 ClearEarAudio。";
    private static final String SETUP_FAILED_CAUSE = "NoiseSuppressor 內部測試無法啟用，未開始收音。";
    private static final String SETUP_FAILED_TEST = "測試結果：NoiseSuppressor 建立、啟用或狀態確認失敗，本次未套用。"
            + "開關仍為開啟；技術細節見 logcat 標籤 ClearEarAudio。";
    private static final String NOT_DEBUG_CAUSE = "此版本不提供 NoiseSuppressor 內部測試，未開始收音。";
    private static final String NOT_DEBUG_TEST =
            "測試結果：此版本不是 Debug 版本，不提供 NoiseSuppressor 內部測試，本次未套用。";

    private static final String USER_STOP = "已停止。";
    private static final String FOCUS_STOP = "音訊焦點已中斷，已停止播放。";
    private static final String HEADSET_GONE = "耳機已斷線，已停止播放。";
    private static final String CLEANUP = "麥克風資源清理失敗。";

    private static int count;

    public static void main(String[] args) {
        testNullFailureEqualsNone();
        testNoneEngineStopNullReason();
        testNoneEngineStopWithReason();
        testNoneServiceStopWithReason();
        testNoneServiceStopWithoutReason();
        testNoneStoppingWithoutStopMessage();
        testNoneNotStoppingIgnoresStopMessage();
        testNoneNeverSetsTestArea();
        testUnsupported();
        testSetupFailed();
        testNotDebugBuildHasNoNextStep();
        testNsFailureAppendsOtherMessages();
        testNsFailureServiceStopPrefix();
        testNsFailurePrefixFallsBackToStopped();
        testKnownFailuresHaveDistinctWording();
        testEveryNonNoneFailureIsCovered();
        testSpecExamples();
        if (count != 17) throw new AssertionError("expected 17 test methods to run, ran " + count);
        System.out.println("StopMessages tests passed");
    }

    // --- Failure NONE / null ---------------------------------------------------

    private static void testNullFailureEqualsNone() {
        String[] reasons = {null, HEADSET_GONE};
        boolean[] stoppings = {false, true};
        String[] stopMessages = {null, FOCUS_STOP};
        for (String reason : reasons) {
            for (boolean stopping : stoppings) {
                for (String stopMessage : stopMessages) {
                    StopMessages.Result a = StopMessages.compose(reason, null, stopping, stopMessage);
                    StopMessages.Result b = StopMessages.compose(reason, NONE, stopping, stopMessage);
                    String ctx = "reason=" + reason + " stopping=" + stopping + " stopMessage=" + stopMessage;
                    equal(b.status, a.status, "null nsFailure must equal NONE (status) " + ctx);
                    equal(b.noiseSuppressionStatus, a.noiseSuppressionStatus,
                            "null nsFailure must equal NONE (test area) " + ctx);
                }
            }
        }
        count++;
    }

    private static void testNoneEngineStopNullReason() {
        equal(STOPPED, StopMessages.compose(null, NONE, false, null).status,
                "engine stop with null reason must read 已停止。");
        equal(STOPPED, StopMessages.compose(null, null, false, null).status,
                "engine stop with null reason and null failure must read 已停止。");
        count++;
    }

    private static void testNoneEngineStopWithReason() {
        equal(HEADSET_GONE, StopMessages.compose(HEADSET_GONE, NONE, false, null).status,
                "engine stop must show reason verbatim");
        count++;
    }

    private static void testNoneServiceStopWithReason() {
        equal(FOCUS_STOP + " " + CLEANUP, StopMessages.compose(CLEANUP, NONE, true, FOCUS_STOP).status,
                "service stop + reason must be 'stopMessage reason'");
        count++;
    }

    private static void testNoneServiceStopWithoutReason() {
        equal(FOCUS_STOP, StopMessages.compose(null, NONE, true, FOCUS_STOP).status,
                "service stop without reason must be stopMessage only");
        count++;
    }

    private static void testNoneStoppingWithoutStopMessage() {
        equal(HEADSET_GONE, StopMessages.compose(HEADSET_GONE, NONE, true, null).status,
                "stopping with null stopMessage must fall back to reason");
        equal(STOPPED, StopMessages.compose(null, NONE, true, null).status,
                "stopping with null stopMessage and null reason must read 已停止。");
        count++;
    }

    private static void testNoneNotStoppingIgnoresStopMessage() {
        equal(HEADSET_GONE, StopMessages.compose(HEADSET_GONE, NONE, false, FOCUS_STOP).status,
                "non-stopping must ignore stale stopMessage");
        equal(STOPPED, StopMessages.compose(null, NONE, false, FOCUS_STOP).status,
                "non-stopping with null reason must ignore stopMessage and read 已停止。");
        count++;
    }

    private static void testNoneNeverSetsTestArea() {
        String[] reasons = {null, HEADSET_GONE};
        boolean[] stoppings = {false, true};
        String[] stopMessages = {null, FOCUS_STOP};
        for (String reason : reasons) {
            for (boolean stopping : stoppings) {
                for (String stopMessage : stopMessages) {
                    StopMessages.Result r = StopMessages.compose(reason, NONE, stopping, stopMessage);
                    require(r.noiseSuppressionStatus == null,
                            "NONE must leave test area unchanged (null), reason=" + reason
                                    + " stopping=" + stopping + " stopMessage=" + stopMessage);
                    require(r.status != null, "status must never be null");
                }
            }
        }
        count++;
    }

    // --- Known NoiseSuppressor failures ----------------------------------------

    private static void testUnsupported() {
        StopMessages.Result r = StopMessages.compose(null, UNSUPPORTED, false, null);
        equal(STOPPED + " " + UNSUPPORTED_CAUSE + " " + NEXT_STEP, r.status, "UNSUPPORTED main status");
        equal(UNSUPPORTED_TEST, r.noiseSuppressionStatus, "UNSUPPORTED test area");
        count++;
    }

    private static void testSetupFailed() {
        StopMessages.Result r = StopMessages.compose(null, SETUP_FAILED, false, null);
        equal(STOPPED + " " + SETUP_FAILED_CAUSE + " " + NEXT_STEP, r.status, "SETUP_FAILED main status");
        equal(SETUP_FAILED_TEST, r.noiseSuppressionStatus, "SETUP_FAILED test area");
        count++;
    }

    private static void testNotDebugBuildHasNoNextStep() {
        StopMessages.Result r = StopMessages.compose(null, NOT_DEBUG_BUILD, false, null);
        equal(STOPPED + " " + NOT_DEBUG_CAUSE, r.status, "NOT_DEBUG_BUILD main status (no next step)");
        require(!r.status.contains(NEXT_STEP), "NOT_DEBUG_BUILD must not contain the next-step sentence");
        equal(NOT_DEBUG_TEST, r.noiseSuppressionStatus, "NOT_DEBUG_BUILD test area");
        count++;
    }

    private static void testNsFailureAppendsOtherMessages() {
        equal(STOPPED + " " + UNSUPPORTED_CAUSE + " " + NEXT_STEP + " 其他訊息：" + CLEANUP,
                StopMessages.compose(CLEANUP, UNSUPPORTED, false, null).status,
                "UNSUPPORTED + reason must append 其他訊息：");
        equal(STOPPED + " " + SETUP_FAILED_CAUSE + " " + NEXT_STEP + " 其他訊息：" + CLEANUP,
                StopMessages.compose(CLEANUP, SETUP_FAILED, false, null).status,
                "SETUP_FAILED + reason must append 其他訊息：");
        equal(STOPPED + " " + NOT_DEBUG_CAUSE + " 其他訊息：" + CLEANUP,
                StopMessages.compose(CLEANUP, NOT_DEBUG_BUILD, false, null).status,
                "NOT_DEBUG_BUILD + reason must append 其他訊息： directly after cause");
        // Test area text is independent of reason.
        equal(UNSUPPORTED_TEST, StopMessages.compose(CLEANUP, UNSUPPORTED, false, null).noiseSuppressionStatus,
                "test area must not include reason");
        count++;
    }

    private static void testNsFailureServiceStopPrefix() {
        StopMessages.Result r = StopMessages.compose(null, SETUP_FAILED, true, FOCUS_STOP);
        equal(FOCUS_STOP + " " + SETUP_FAILED_CAUSE + " " + NEXT_STEP, r.status,
                "service stop + NS failure must start with stopMessage");
        require(r.status.startsWith(FOCUS_STOP + " "), "prefix must be stopMessage");
        require(!r.status.startsWith(STOPPED), "prefix must not be 已停止。 when stopMessage differs");
        equal(FOCUS_STOP + " " + NOT_DEBUG_CAUSE + " 其他訊息：" + CLEANUP,
                StopMessages.compose(CLEANUP, NOT_DEBUG_BUILD, true, FOCUS_STOP).status,
                "service stop + NOT_DEBUG_BUILD + reason");
        equal(FOCUS_STOP + " " + UNSUPPORTED_CAUSE + " " + NEXT_STEP + " 其他訊息：" + CLEANUP,
                StopMessages.compose(CLEANUP, UNSUPPORTED, true, FOCUS_STOP).status,
                "service stop + UNSUPPORTED + reason (reason must not be dropped)");
        count++;
    }

    private static void testNsFailurePrefixFallsBackToStopped() {
        // stopping but no stopMessage, or stale stopMessage while not stopping -> 已停止。
        equal(STOPPED + " " + UNSUPPORTED_CAUSE + " " + NEXT_STEP,
                StopMessages.compose(null, UNSUPPORTED, true, null).status,
                "stopping without stopMessage must use 已停止。 prefix");
        equal(STOPPED + " " + UNSUPPORTED_CAUSE + " " + NEXT_STEP,
                StopMessages.compose(null, UNSUPPORTED, false, FOCUS_STOP).status,
                "non-stopping must ignore stopMessage for NS prefix");
        count++;
    }

    private static void testKnownFailuresHaveDistinctWording() {
        NoiseSuppressorController.Failure[] known = {UNSUPPORTED, SETUP_FAILED, NOT_DEBUG_BUILD};
        Set<String> statuses = new HashSet<>();
        Set<String> testAreas = new HashSet<>();
        for (NoiseSuppressorController.Failure f : known) {
            StopMessages.Result r = StopMessages.compose(null, f, false, null);
            require(statuses.add(r.status), "duplicate main status for " + f + ": " + r.status);
            require(testAreas.add(r.noiseSuppressionStatus),
                    "duplicate test area for " + f + ": " + r.noiseSuppressionStatus);
        }
        count++;
    }

    private static void testEveryNonNoneFailureIsCovered() {
        for (NoiseSuppressorController.Failure f : NoiseSuppressorController.Failure.values()) {
            if (f == NONE) continue;
            String[] reasons = {null, CLEANUP};
            boolean[] stoppings = {false, true};
            for (String reason : reasons) {
                for (boolean stopping : stoppings) {
                    StopMessages.Result r = StopMessages.compose(reason, f, stopping, stopping ? USER_STOP : null);
                    String ctx = f + " reason=" + reason + " stopping=" + stopping;
                    require(r.status != null, "status null for " + ctx);
                    require(r.noiseSuppressionStatus != null, "test area null for " + ctx);
                    require(r.status.contains("未開始收音"), "status must say 未開始收音 for " + ctx);
                    require(!r.noiseSuppressionStatus.isEmpty(), "test area empty for " + ctx);
                }
            }
        }
        count++;
    }

    private static void testSpecExamples() {
        // §3.3 範例 verbatim.
        equal("已停止。", StopMessages.compose(null, NONE, true, USER_STOP).status, "example: user stop");
        equal("耳機已斷線，已停止播放。", StopMessages.compose(HEADSET_GONE, NONE, false, null).status,
                "example: headset removed");
        equal("已停止。 此裝置不支援 NoiseSuppressor 內部測試，未開始收音。 請先關閉內部測試開關，再開始收音。",
                StopMessages.compose(null, UNSUPPORTED, false, null).status, "example: UNSUPPORTED");
        equal("已停止。 此裝置不支援 NoiseSuppressor 內部測試，未開始收音。 請先關閉內部測試開關，再開始收音。"
                        + " 其他訊息：麥克風資源清理失敗。",
                StopMessages.compose("麥克風資源清理失敗。", UNSUPPORTED, false, null).status,
                "example: UNSUPPORTED + cleanup failure");
        count++;
    }

    // --- helpers -----------------------------------------------------------------

    private static void equal(String expected, String actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + "\n  expected: " + expected + "\n  actual:   " + actual);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
