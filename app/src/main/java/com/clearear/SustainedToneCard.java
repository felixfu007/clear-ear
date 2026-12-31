package com.clearear;

/**
 * State and wording of the "sustained sound" card and notification (backlog #22,
 * docs/design/howl-notice-spec.md). HearingService owns the only instance and drives it;
 * MainActivity shows {@link #current} and reports button presses. Never changes the
 * sound. Android-free; times are monotonic ms. Main thread only.
 */
final class SustainedToneCard {
    /** "調低放大" step and the time during which taps on a card that just changed are ignored. */
    static final int LOWER_DB = 6;
    static final long TAP_GUARD_MS = 500;
    /** Delay before looking again while TalkBack keeps an expired card open. */
    static final long KEPT_OPEN_CHECK_MS = 30_000;

    /** What the card says. A later step (M2, automatic reduction) adds its own kinds here. */
    enum Kind {
        /** S1: a sound keeps sounding. */
        TONE,
        /** S2: the user pressed "調低放大". */
        LOWERED
    }

    /** Immutable; a new object for every published change. */
    static final class View {
        final Kind kind;
        /** Gain before and after; only meaningful for LOWERED. */
        final int fromDb, toDb;
        /** Last notice of this run: add T-10. */
        final boolean last;

        private View(Kind kind, int fromDb, int toDb, boolean last) {
            this.kind = kind;
            this.fromDb = fromDb;
            this.toDb = toDb;
            this.last = last;
        }
    }

    interface Host {
        /** {@code visibilityChanged} is false when only the content of the card changed. */
        void onCardChanged(boolean visibilityChanged);
    }

    private final SustainedToneNotice rules = new SustainedToneNotice();
    /** Null unless a run is active: everything that arrives then is dropped. */
    private Host host;
    private View view;

    /** The run is now "正在收音並播放". Forgets counts and sounds of the previous run. */
    void start(Host newHost) {
        stop();
        host = newHost;
    }

    /** Any stop, as soon as it begins. Does not call the host, so nothing can notify(). */
    void stop() {
        rules.reset();
        host = null;
        view = null;
    }

    /** The card to show, or null. */
    View current() {
        return view;
    }

    void onTone(long now, boolean sounding, int hz) {
        if (host == null) return;
        apply(sounding ? rules.onToneStarted(now, hz) : rules.onToneEnded(now));
    }

    /** {@code keepOpen}: touch exploration is on, so an expired card stays (spec 8.1). */
    void poll(long now, boolean keepOpen) {
        if (host == null || (keepOpen && rules.isVisible())) return;
        apply(rules.poll(now));
    }

    /** Delay until the next {@link #poll}, or {@link SustainedToneNotice#NO_CHECK}. */
    long nextCheckMs(long now, boolean keepOpen) {
        if (host == null) return SustainedToneNotice.NO_CHECK;
        long delay = rules.nextCheckMs(now);
        return delay == 0 && keepOpen && rules.isVisible() ? KEPT_OPEN_CHECK_MS : delay;
    }

    /** "知道了". */
    void dismiss() {
        if (view == null) return;
        rules.onDismissed();
        publish(null);
    }

    /** The user pressed "調低放大" and the lower gain is already in effect. Once per card. */
    void onLowered(int fromDb, int toDb) {
        if (view == null || view.kind != Kind.TONE || toDb >= fromDb) return;
        publish(new View(Kind.LOWERED, fromDb, toDb, view.last));
    }

    /** The user changed "放大" in another way: the numbers in T-8 are out of date. */
    void onGainChanged() {
        if (view != null && view.kind == Kind.LOWERED) dismiss();
    }

    private void apply(SustainedToneNotice.Action action) {
        if (action == SustainedToneNotice.Action.SHOW) {
            publish(new View(Kind.TONE, 0, 0, rules.isLastNotice()));
        } else if (action == SustainedToneNotice.Action.HIDE) {
            publish(null);
        }
    }

    private void publish(View next) {
        boolean visibilityChanged = (view == null) != (next == null);
        view = next;
        host.onCardChanged(visibilityChanged);
    }

    // ---- Rules and wording (verbatim from spec section 3; approved by the advisor) ----

    /**
     * Gain to lower from: the smaller of the screen's value and the one in effect, so a
     * stale screen can never raise the sound. A non-finite live value counts as 0 dB.
     */
    static int gainInEffect(int screenDb, float liveDb) {
        int live = Float.isInfinite(liveDb) ? 0 : (int) Math.floor(liveDb); // NaN -> 0
        return Math.min(screenDb, live);
    }

    /** Only ever lowers. */
    static int loweredGain(int gainDb) {
        return Math.min(gainDb, Math.max(ControlLimits.GAIN_MIN, gainDb - LOWER_DB));
    }

    static final String T1 = "先戴好耳機再開始。平常先停止再拿下；聲音尖銳、突然變大或不舒服時，立刻拿下耳機。";
    static final String T2 = "出現持續的聲音";
    static final String T5 = "停止收音";
    static final String T7 = "知道了";
    static final String T7A = "知道了，關閉這則提示";
    static final String T10 = "本次收音不再提示。沒有提示，不代表沒有嘯叫或警報。";
    static final String T11 = "出現持續的聲音，可能是嘯叫或警報，App 無法分辨。聲音尖銳或不舒服時，立刻拿下耳機。"
            + "請留意周圍，點一下看選項。";
    private static final String T3 = "可能是嘯叫（尖銳聲），也可能是警報等外界聲音，App 無法分辨。請先留意周圍。";
    private static final String T9 = "聲音尖銳、突然變大或不舒服時，立刻拿下耳機，再停止收音。"
            + "不確定時也請拿下，直接聽周圍。";
    private static final String T4 = T9 + "調低放大後，警報也可能變小。";
    private static final String T4Z = T9 + "「放大」已是 0 dB，不能再調低。";

    /** T-3 or T-8. */
    static String firstText(View v) {
        return v.kind == Kind.LOWERED
                ? "「放大」已從 +" + v.fromDb + " dB 調低為 " + (v.toDb > 0 ? "+" : "") + v.toDb
                + " dB，下次也會沿用。聲音不一定消失，警報也可能變小。"
                : T3;
    }

    /** T-4, T-4z or T-9. */
    static String secondText(View v, int gainDb) {
        if (v.kind == Kind.LOWERED) return T9;
        return gainDb > ControlLimits.GAIN_MIN ? T4 : T4Z;
    }

    /** T-6 or T-6b; null when there must be no such button. */
    static String lowerButton(View v, int gainDb) {
        if (v.kind != Kind.TONE || gainDb <= ControlLimits.GAIN_MIN) return null;
        return gainDb >= LOWER_DB ? "調低放大 6 dB" : "調低放大到 0 dB";
    }
}
