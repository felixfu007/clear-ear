package com.clearear;

final class NoiseSuppressorController {
    interface Effect {
        boolean isEnabled();
        int setEnabled(boolean enabled);
        void release();
    }

    interface Factory {
        boolean isAvailable();
        Effect create(int sessionId);
    }

    /**
     * Why the NoiseSuppressor test could not be enabled. This is reported as a typed
     * value so callers never have to parse user-facing messages; in particular, a
     * failure to release an effect that was successfully enabled is {@link #NONE}.
     */
    enum Failure {
        /** No NoiseSuppressor setup failure (not requested, or enabled successfully). */
        NONE,
        /** Requested on a non-debug build; the effect was never touched. */
        NOT_DEBUG_BUILD,
        /** The device reports that NoiseSuppressor is not available. */
        UNSUPPORTED,
        /** Creating, enabling or confirming the effect failed. */
        SETUP_FAILED
    }

    /** Thrown only while creating/enabling the effect; never during release. */
    static final class SetupException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        final Failure failure;

        SetupException(Failure failure, String message) {
            this(failure, message, null);
        }

        SetupException(Failure failure, String message, Throwable cause) {
            super(message, cause);
            if (failure == null || failure == Failure.NONE) {
                throw new IllegalArgumentException("SetupException requires a concrete failure");
            }
            this.failure = failure;
        }
    }

    private NoiseSuppressorController() {}

    static Effect createEnabled(int sessionId, int successCode, Factory factory) {
        if (sessionId <= 0) {
            throw new SetupException(Failure.SETUP_FAILED,
                    "無法確認麥克風音訊工作階段；NoiseSuppressor 本次未啟用。");
        }
        boolean available;
        try {
            available = factory.isAvailable();
        } catch (RuntimeException e) {
            throw new SetupException(Failure.SETUP_FAILED,
                    "NoiseSuppressor 無法確認；本次測試未啟用。", e);
        }
        if (!available) {
            throw new SetupException(Failure.UNSUPPORTED, "此裝置不支援 NoiseSuppressor；本次未啟用。");
        }

        Effect effect = null;
        try {
            effect = factory.create(sessionId);
            if (effect == null) {
                throw new IllegalStateException("NoiseSuppressor 無法建立或確認；本次測試未啟用。");
            }
            if (!effect.isEnabled() && effect.setEnabled(true) != successCode) {
                throw new IllegalStateException("NoiseSuppressor 無法建立或確認；本次測試未啟用。");
            }
            if (!effect.isEnabled()) {
                throw new IllegalStateException("NoiseSuppressor 無法建立或確認；本次測試未啟用。");
            }
            return effect;
        } catch (RuntimeException e) {
            String message = "NoiseSuppressor 無法建立或確認；本次測試未啟用。";
            if (effect != null) {
                // Keep the release failure attached to the setup failure so it is not lost.
                AudioCleanup.Failures cleanup = new AudioCleanup.Failures(
                        (ignored, releaseError) -> e.addSuppressed(releaseError));
                cleanup.run("NoiseSuppressor 資源清理失敗。", effect::release);
                message = AudioCleanup.append(message, cleanup.message());
            }
            throw new SetupException(Failure.SETUP_FAILED, message, e);
        }
    }
}
