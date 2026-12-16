package com.clearear;

final class AudioCleanup {
    private AudioCleanup() {}

    static String run(String failure, String message, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException e) {
            return append(failure, message);
        }
        return failure;
    }

    static String append(String current, String message) {
        return current == null ? message : current + " " + message;
    }
}
