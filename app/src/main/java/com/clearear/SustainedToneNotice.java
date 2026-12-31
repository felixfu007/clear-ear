package com.clearear;

import java.util.ArrayList;

/**
 * Decides when a sustained tone may be announced (backlog #22, howl-notice-spec section 4):
 * limits per run, repeats and automatic hiding. Android-free; the caller passes a
 * monotonic time in ms. Not thread-safe: use it on the main thread only.
 *
 * <p>Usage: forward {@link AudioEngine.Listener#onSustainedTone} to {@link #onToneStarted} /
 * {@link #onToneEnded}; after every call schedule {@link #poll} in {@link #nextCheckMs}.
 * Call {@link #reset} at every start and stop.
 */
final class SustainedToneNotice {
    /** A sound has ended once it has been absent this long. */
    static final long ENDED_MS = 10_000;
    /** The notice hides this long after the sound has ended. */
    static final long HIDE_MS = 30_000;
    /** The same sound is announced again only after ending and after this long. */
    static final long SAME_SOUND_MS = 300_000;
    /** Any two notices are at least this far apart. */
    static final long MIN_INTERVAL_MS = 60_000;
    static final int MAX_NOTICES = 5;
    /** Sounds closer than this count as the same sound. */
    static final int SAME_SOUND_HZ = 190;
    /** Nothing to wait for. */
    static final long NO_CHECK = -1;
    private static final long HOLD_MS = Math.round(SustainedToneMonitor.HOLD_SECONDS * 1000.0);

    enum Action { NONE, SHOW, HIDE }

    /** A sound already covered by a notice. */
    private static final class Sound {
        int hz;
        long announcedAt;
        long lastHeard;
        boolean ended;
    }

    /** Bounded: entries lie more than SAME_SOUND_HZ apart (about 50 fit in the band). */
    private final ArrayList<Sound> announced = new ArrayList<>();
    private boolean sounding;
    private int soundingHz;
    private long lastEnd;
    private boolean visible;
    private int count;
    private long lastNotice;

    /** New run: forgets all sounds, the count and any visible notice. */
    void reset() {
        announced.clear();
        sounding = false;
        visible = false;
        count = 0;
    }

    Action onToneStarted(long now, int hz) {
        if (sounding) onToneEnded(now);
        sounding = true;
        soundingHz = hz;
        Sound known = find(hz);
        if (known != null) {
            // The tone was already sounding for HOLD_MS when it was reported.
            if (now - HOLD_MS - known.lastHeard >= ENDED_MS) known.ended = true;
            known.lastHeard = now;
        }
        if (visible) announce(now); // shares the visible notice, not counted
        return poll(now);
    }

    Action onToneEnded(long now) {
        if (sounding) {
            sounding = false;
            lastEnd = now;
            Sound known = find(soundingHz);
            if (known != null) known.lastHeard = now;
        }
        return poll(now);
    }

    /** The user closed the notice. The sound still counts as announced. */
    void onDismissed() {
        visible = false;
    }

    /** SHOW: publish a new notice now (already counted). HIDE: remove the visible one. */
    Action poll(long now) {
        if (visible) {
            if (sounding || now - lastEnd < ENDED_MS + HIDE_MS) return Action.NONE;
            visible = false;
            return Action.HIDE;
        }
        long due = dueAt(now);
        if (due == NO_CHECK || now < due) return Action.NONE;
        visible = true;
        count++;
        lastNotice = now;
        announce(now);
        return Action.SHOW;
    }

    /** Delay until {@link #poll} can next change something, or {@link #NO_CHECK}. */
    long nextCheckMs(long now) {
        long at = visible ? (sounding ? NO_CHECK : lastEnd + ENDED_MS + HIDE_MS) : dueAt(now);
        return at == NO_CHECK ? NO_CHECK : Math.max(0, at - now);
    }

    boolean isVisible() {
        return visible;
    }

    /** True once the last notice of this run was published (text T-10). */
    boolean isLastNotice() {
        return count >= MAX_NOTICES;
    }

    /** Earliest time the current sound may be announced, or NO_CHECK. */
    private long dueAt(long now) {
        if (!sounding || count >= MAX_NOTICES) return NO_CHECK;
        long due = count == 0 ? now : lastNotice + MIN_INTERVAL_MS;
        Sound known = find(soundingHz);
        if (known == null) return due;
        return known.ended ? Math.max(due, known.announcedAt + SAME_SOUND_MS) : NO_CHECK;
    }

    private void announce(long now) {
        Sound sound = find(soundingHz);
        if (sound == null) {
            sound = new Sound();
            sound.hz = soundingHz;
            announced.add(sound);
        }
        sound.announcedAt = now;
        sound.lastHeard = now;
        sound.ended = false;
    }

    /** Closest announced sound within SAME_SOUND_HZ, or null. */
    private Sound find(int hz) {
        Sound best = null;
        for (int i = 0; i < announced.size(); i++) {
            Sound s = announced.get(i);
            int distance = Math.abs(s.hz - hz);
            if (distance <= SAME_SOUND_HZ && (best == null || distance < Math.abs(best.hz - hz))) best = s;
        }
        return best;
    }
}
