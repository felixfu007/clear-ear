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

    private NoiseSuppressorController() {}

    static Effect createEnabled(int sessionId, int successCode, Factory factory) {
        if (sessionId <= 0) {
            throw new IllegalStateException("無法確認麥克風音訊工作階段；NoiseSuppressor 本次未啟用。");
        }
        boolean available;
        try {
            available = factory.isAvailable();
        } catch (RuntimeException e) {
            throw new IllegalStateException("NoiseSuppressor 無法確認；本次測試未啟用。", e);
        }
        if (!available) {
            throw new IllegalStateException("此裝置不支援 NoiseSuppressor；本次未啟用。");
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
            String cleanupFailure = effect == null ? null
                    : AudioCleanup.run(null, "NoiseSuppressor 資源清理失敗。", effect::release);
            String message = "NoiseSuppressor 無法建立或確認；本次測試未啟用。";
            if (cleanupFailure != null) message = AudioCleanup.append(message, cleanupFailure);
            throw new IllegalStateException(message, e);
        }
    }
}
