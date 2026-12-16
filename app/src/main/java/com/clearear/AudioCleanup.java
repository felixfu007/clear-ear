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

    static String append(String current, String message) {
        if (message == null) return current;
        return current == null ? message : current + " " + message;
    }
}
