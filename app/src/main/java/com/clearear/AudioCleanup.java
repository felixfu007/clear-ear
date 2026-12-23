package com.clearear;

/**
 * Cleanup helpers shared by the audio thread and NoiseSuppressor setup.
 *
 * <p>This class must stay free of Android dependencies so it can be compiled and
 * exercised by the JVM tests. Logging is therefore injected through {@link Logger}.
 * None of these helpers may be used inside the per-buffer audio loop: they allocate
 * and may log.
 */
final class AudioCleanup {
    /** Receives every throwable raised by a cleanup action. Must not block. */
    interface Logger {
        void log(String message, Throwable error);
    }

    static final Logger SILENT = (message, error) -> { };

    private AudioCleanup() {}

    /**
     * Runs cleanup actions in order, collecting user-facing failure messages.
     *
     * <p>{@link RuntimeException}s are logged, recorded and swallowed so that the
     * following actions still run. {@link Error}s are logged and recorded, then
     * rethrown unchanged: the caller must use {@link #thenAlways} for anything that
     * has to happen even when an Error escapes (for example, stopping the output or
     * posting the stop callback).
     */
    static final class Failures {
        private final Logger logger;
        private String message;
        private boolean fatal;

        Failures(Logger logger) {
            this.logger = logger == null ? SILENT : logger;
        }

        void run(String failureMessage, Runnable action) {
            try {
                action.run();
            } catch (RuntimeException e) {
                message = append(message, failureMessage);
                log(failureMessage, e);
            } catch (Error e) {
                fatal = true;
                message = append(message, failureMessage);
                log(failureMessage, e);
                throw e;
            }
        }

        /** Collected failure messages, or {@code null} when every action succeeded. */
        String message() {
            return message;
        }

        /** True once an {@link Error} has escaped one of the actions. */
        boolean fatal() {
            return fatal;
        }

        private void log(String failureMessage, Throwable error) {
            try {
                logger.log(failureMessage, error);
            } catch (RuntimeException ignored) {
                // A broken logger must never abort the remaining cleanup actions.
            }
        }
    }

    /**
     * Runs {@code first}, then always runs {@code always}, even if {@code first}
     * throws an {@link Error}. The throwable from {@code first} is propagated
     * unchanged; if {@code always} also throws, that throwable is attached as a
     * suppressed exception instead of replacing the original.
     */
    static void thenAlways(Runnable first, Runnable always) {
        Throwable primary = null;
        try {
            first.run();
        } catch (Throwable t) {
            primary = t;
            throw t;
        } finally {
            if (primary == null) {
                always.run();
            } else {
                try {
                    always.run();
                } catch (Throwable secondary) {
                    primary.addSuppressed(secondary);
                }
            }
        }
    }

    static final String PAUSE_FAILED = "暫停音訊輸出時發生錯誤。";
    static final String FLUSH_FAILED = "清除音訊緩衝時發生錯誤。";
    static final String DETACH_FAILED = "輸出路由監聽器清理失敗。";
    static final String RELEASE_FAILED = "音訊輸出資源清理失敗。";

    /** Android-free view of the output steps so their order can be tested on the JVM. */
    interface Output {
        void pause();

        void flush();

        void removeRoutingListener();

        void release();
    }

    /**
     * Pause then flush (red line 3: no residual buffered audio). Each step is isolated
     * by {@code cleanup}; an Error is recorded as fatal and rethrown. Flush is attempted
     * even when pause throws an Error; that pause Error is rethrown afterwards, and a
     * throwable escaping flush is attached to it as suppressed instead of replacing it.
     */
    static void pauseAndFlush(Failures cleanup, Output output) {
        thenAlways(() -> cleanup.run(PAUSE_FAILED, output::pause),
                () -> cleanup.run(FLUSH_FAILED, output::flush));
    }

    /**
     * Final output release: pause -> flush -> remove routing listener -> release.
     * Flushing comes first so a failing listener removal can never skip it.
     * A RuntimeException never skips a later step. An Error from pause or flush is
     * rethrown once the flush attempt is done, so listener removal and release are
     * not attempted (the same policy as an Error from listener removal skipping
     * release).
     */
    static void releaseOutput(Failures cleanup, Output output) {
        pauseAndFlush(cleanup, output);
        cleanup.run(DETACH_FAILED, output::removeRoutingListener);
        cleanup.run(RELEASE_FAILED, output::release);
    }

    static final String FATAL_CLEANUP = "音訊資源清理發生嚴重錯誤。";

    /**
     * Builds the {@code reason} handed to {@code onStopped}. Order: run failure, cleanup
     * failures, fatal-cleanup notice, stop reason.
     *
     * <p>When the NoiseSuppressor setup itself failed, {@code runFailure} is that setup
     * failure sentence; it is dropped here because the typed failure already carries it
     * (and the original text is logged where the failure is caught). Only the additional
     * messages remain, or {@code null} if there are none. Otherwise the result is
     * unchanged from the historical concatenation.
     *
     * <p>Each sentence (text ending in "。", joined by a single space) appears at most
     * once, keeping its first position. The same failure can legitimately be recorded
     * twice: stop() folds a pause/flush failure into the stop reason, and the final
     * releaseOutput() pauses/flushes the same track again and records it into the
     * cleanup message. Only the text is de-duplicated; no cleanup step is skipped and
     * the fatal flag is unaffected.
     */
    static String stopMessage(String runFailure, boolean noiseSuppressorSetupFailed,
            String cleanupMessage, boolean fatal, String stopReason) {
        String message = appendDistinct(null, noiseSuppressorSetupFailed ? null : runFailure);
        message = appendDistinct(message, cleanupMessage);
        if (fatal) message = appendDistinct(message, FATAL_CLEANUP);
        return appendDistinct(message, stopReason);
    }

    /** Sentence boundary used by {@link #append}-joined messages: a space after "。". */
    private static final String SENTENCE_BREAK = "(?<=。) ";

    /** Appends each sentence of {@code addition} that {@code current} does not contain yet. */
    private static String appendDistinct(String current, String addition) {
        if (addition == null) return current;
        for (String sentence : addition.split(SENTENCE_BREAK)) {
            if (!containsSentence(current, sentence)) current = append(current, sentence);
        }
        return current;
    }

    private static boolean containsSentence(String text, String sentence) {
        if (text == null) return false;
        for (String existing : text.split(SENTENCE_BREAK)) {
            if (existing.equals(sentence)) return true;
        }
        return false;
    }

    static String append(String current, String message) {
        if (message == null) return current;
        return current == null ? message : current + " " + message;
    }
}
