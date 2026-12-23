package com.clearear;

/**
 * Pure-Java composition of the final status text shown when the audio engine stops
 * (backlog #15). Extracted from HearingService.completeEngineStop (known Failure types
 * keep identical wording; only a conservative default for future types was added) so the
 * wording rules of spec §3.3 can be exercised by plain JVM tests. Deliberately free
 * of any android.* import.
 */
final class StopMessages {
    static final String STOPPED = "已停止。";
    static final String OTHER_MESSAGES = "其他訊息：";

    /** Result of {@link #compose}. */
    static final class Result {
        /** Final main status; never null. */
        final String status;
        /**
         * New Debug test-area text, or {@code null} when the caller must leave the
         * current noiseSuppressionStatus unchanged (no NoiseSuppressor failure).
         */
        final String noiseSuppressionStatus;

        Result(String status, String noiseSuppressionStatus) {
            this.status = status;
            this.noiseSuppressionStatus = noiseSuppressionStatus;
        }
    }

    private StopMessages() {}

    /**
     * Builds the final status for an engine stop.
     *
     * @param reason the engine's onStopped reason; may be null. When
     *        {@code nsFailure != NONE} it carries only additional messages.
     * @param nsFailure the typed NoiseSuppressor failure; null is treated as NONE.
     * @param stopping whether the service itself requested the stop.
     * @param stopMessage the service's stop message; used only when {@code stopping}.
     */
    static Result compose(String reason, NoiseSuppressorController.Failure nsFailure,
            boolean stopping, String stopMessage) {
        if (nsFailure == null) nsFailure = NoiseSuppressorController.Failure.NONE;
        boolean serviceStop = stopping && stopMessage != null;
        String message = serviceStop ? stopMessage : reason;
        String nsStatus = null;
        if (nsFailure != NoiseSuppressorController.Failure.NONE) {
            // Spec #11 R1: the main status says what happened and what to do next;
            // the test field carries the result category. When nsFailure != NONE the
            // engine's reason holds only additional messages (cleanup, stop reason)
            // or null; the NoiseSuppressor failure itself is expressed by the type.
            // Every known Failure type has its own explicit case so no type silently
            // inherits another type's wording; an unknown future type falls into the
            // conservative default (still a failed, stopped start; nothing is started).
            String cause;
            String nextStep = null;
            switch (nsFailure) {
                case UNSUPPORTED:
                    cause = "此裝置不支援 NoiseSuppressor 內部測試，未開始收音。";
                    nextStep = "請先關閉內部測試開關，再開始收音。";
                    nsStatus = "測試結果：平台回報此裝置沒有 NoiseSuppressor，本次未套用。"
                            + "開關仍為開啟；技術細節見 logcat 標籤 ClearEarAudio。";
                    break;
                case SETUP_FAILED:
                    cause = "NoiseSuppressor 內部測試無法啟用，未開始收音。";
                    nextStep = "請先關閉內部測試開關，再開始收音。";
                    nsStatus = "測試結果：NoiseSuppressor 建立、啟用或狀態確認失敗，本次未套用。"
                            + "開關仍為開啟；技術細節見 logcat 標籤 ClearEarAudio。";
                    break;
                case NOT_DEBUG_BUILD:
                    cause = "此版本不提供 NoiseSuppressor 內部測試，未開始收音。";
                    nsStatus = "測試結果：此版本不是 Debug 版本，不提供 NoiseSuppressor 內部測試，本次未套用。";
                    break;
                case NONE: // Never reached (the enclosing if excludes NONE); falls through to the safe default.
                default:
                    cause = "NoiseSuppressor 內部測試發生未預期的失敗，未開始收音。";
                    nextStep = "請先關閉內部測試開關，再開始收音。";
                    nsStatus = "測試結果：NoiseSuppressor 回報未預期的失敗類型，本次未套用。"
                            + "開關仍為開啟；技術細節見 logcat 標籤 ClearEarAudio。";
                    break;
            }
            StringBuilder text = new StringBuilder(serviceStop ? stopMessage : STOPPED);
            text.append(' ').append(cause);
            if (nextStep != null) text.append(' ').append(nextStep);
            if (reason != null) text.append(' ').append(OTHER_MESSAGES).append(reason);
            message = text.toString();
        } else if (serviceStop && reason != null) {
            message = stopMessage + " " + reason;
        }
        return new Result(message == null ? STOPPED : message, nsStatus);
    }
}
