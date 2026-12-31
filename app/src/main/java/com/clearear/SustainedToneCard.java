package com.clearear;

/**
 * State and wording of the "sustained sound" card and notification (backlog #22,
 * docs/design/howl-notice-spec.md). HearingService owns the only instance and drives it;
 * MainActivity shows {@link #current} and reports button presses. It only changes the
 * sound through {@link Host#restoreGain}, after the user pressed "恢復". Android-free; times are monotonic ms. Main thread only.
 */
final class SustainedToneCard {
    /** "調低放大" step and the time during which taps on a card that just changed are ignored. */
    static final int LOWER_DB = 6;
    static final long TAP_GUARD_MS = 500;
    /** Delay before looking again while TalkBack keeps an expired card open. */
    static final long KEPT_OPEN_CHECK_MS = 30_000;

    /** What the card says. */
    enum Kind {
        /** S1: a sound keeps sounding. */
        TONE,
        /** S2: the user pressed "調低放大". */
        LOWERED,
        /** M2: the engine lowered the applied gain to 0 dB. Stays until the user acts. */
        AUTO_LOWERED,
        /** M2: the user restored it. Title-less, closes by itself. */
        RESTORED
    }

    /** Immutable; a new object for every published change. */
    static final class View {
        final Kind kind;
        /** Gain before and after; for LOWERED; AUTO_LOWERED uses fromDb only. */
        final int fromDb, toDb;
        /** Last notice of this run: add T-10. */
        final boolean last;
        /** RESTORED only: another automatic reduction is possible in this run. */
        final boolean canLowerAgain;

        private View(Kind kind, int fromDb, int toDb, boolean last, boolean canLowerAgain) {
            this.kind = kind;
            this.fromDb = fromDb;
            this.toDb = toDb;
            this.last = last;
            this.canLowerAgain = canLowerAgain;
        }
    }

    interface Host {
        /** {@code notificationChanged}: {@link #notificationText} is different now. */
        void onCardChanged(boolean notificationChanged);

        /** The user asked to undo the automatic reduction. */
        void restoreGain();
    }

    private final SustainedToneNotice rules = new SustainedToneNotice();
    /** Null unless a run is active: everything that arrives then is dropped. */
    private Host host;
    private View view;
    /** The applied gain is held at 0 dB, whether or not a card is open. */
    private boolean autoLowered;
    private long restoredHideAt;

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
        autoLowered = false;
    }

    /** True from an automatic reduction until it is restored or the run stops. */
    boolean isAutoLowered() {
        return autoLowered;
    }

    /** The "放大" that is audible now for the given setting. */
    int audibleGain(int settingDb) {
        return autoLowered ? ControlLimits.GAIN_MIN : settingDb;
    }

    /** M2 cards replace general notices, are not counted and cover sounds that start meanwhile. */
    private boolean autoCardOpen() {
        return view != null && (view.kind == Kind.AUTO_LOWERED || view.kind == Kind.RESTORED);
    }

    /**
     * {@code alreadyZero}: nothing was changed, so only the general notice applies.
     * {@code settingDb} is the setting that was in effect.
     */
    void onAutoLowered(long now, boolean alreadyZero, int settingDb) {
        if (host == null || alreadyZero) return;
        autoLowered = true;
        if (settingDb <= ControlLimits.GAIN_MIN) {
            // The user reached 0 dB just before the event: only the status line applies.
            host.onCardChanged(false);
            return;
        }
        rules.onToneEnded(now); // this sound is covered; no pending general notice
        rules.onDismissed();
        publish(new View(Kind.AUTO_LOWERED, settingDb, 0, false, false));
    }

    /** "恢復". Ignored unless lowered and the setting is above 0 dB. */
    void requestRestore(int settingDb) {
        if (host != null && autoLowered && settingDb > ControlLimits.GAIN_MIN) host.restoreGain();
    }

    /** The engine reports that the gain is ramping back to the setting. */
    void onRestored(long now, boolean canLowerAgain, int settingDb) {
        if (host == null || !autoLowered) return;
        autoLowered = false;
        rules.onToneEnded(now);
        rules.onDismissed();
        restoredHideAt = now + SustainedToneNotice.HIDE_MS;
        publish(settingDb > ControlLimits.GAIN_MIN
                ? new View(Kind.RESTORED, 0, 0, false, canLowerAgain) : null);
    }

    /** The card to show, or null. */
    View current() {
        return view;
    }

    void onTone(long now, boolean sounding, int hz) {
        if (host == null || (sounding && autoCardOpen())) return;
        apply(sounding ? rules.onToneStarted(now, hz) : rules.onToneEnded(now));
    }

    /** {@code keepOpen}: touch exploration is on, so an expired card stays (spec 8.1). */
    void poll(long now, boolean keepOpen) {
        if (host == null) return;
        if (autoCardOpen()) {
            if (view.kind == Kind.RESTORED && !keepOpen && now >= restoredHideAt) dismiss();
            return;
        }
        if (keepOpen && rules.isVisible()) return;
        apply(rules.poll(now));
    }

    /** Delay until the next {@link #poll}, or {@link SustainedToneNotice#NO_CHECK}. */
    long nextCheckMs(long now, boolean keepOpen) {
        if (host == null) return SustainedToneNotice.NO_CHECK;
        if (autoCardOpen()) {
            if (view.kind == Kind.AUTO_LOWERED) return SustainedToneNotice.NO_CHECK;
            long left = Math.max(0, restoredHideAt - now);
            return left == 0 && keepOpen ? KEPT_OPEN_CHECK_MS : left;
        }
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
        if (view == null || view.kind != Kind.TONE || autoLowered || toDb >= fromDb) return;
        publish(new View(Kind.LOWERED, fromDb, toDb, view.last, false));
    }

    /** The user changed "放大" in another way: the numbers in T-8 / A-6 are out of date. */
    void onGainChanged() {
        if (view != null && (view.kind == Kind.LOWERED || view.kind == Kind.RESTORED)) dismiss();
    }

    private void apply(SustainedToneNotice.Action action) {
        if (action == SustainedToneNotice.Action.SHOW) {
            publish(new View(Kind.TONE, 0, 0, rules.isLastNotice(), false));
        } else if (action == SustainedToneNotice.Action.HIDE) {
            publish(null);
        }
    }

    private void publish(View next) {
        String before = notificationText(view);
        view = next;
        String after = notificationText(next);
        host.onCardChanged(before == null ? after != null : !before.equals(after));
    }

    // ---- Rules and wording (verbatim from spec sections 3 and 12.2; approved by the advisor) ----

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

    private static final String A1 = "已自動調低放大";
    private static final String A3 = T9 + "聲音不一定消失，周遭聲音也會變小。";
    private static final String A4 = "已自動調低放大。可能是嘯叫或警報，App 無法分辨。聲音尖銳或不舒服時，立刻拿下耳機。"
            + "請留意周圍，點一下看選項。";

    /** T-2 or A-1; null when the card has no title. */
    static String title(View v) {
        return v.kind == Kind.RESTORED ? null : v.kind == Kind.AUTO_LOWERED ? A1 : T2;
    }

    /** T-11 or A-4; null for the normal text. */
    static String notificationText(View v) {
        if (v == null || v.kind == Kind.RESTORED) return null;
        return v.kind == Kind.AUTO_LOWERED ? A4 : T11;
    }

    /** A-5; null when there is nothing to restore to. */
    static String restoreButton(int settingDb) {
        return settingDb > ControlLimits.GAIN_MIN ? "恢復到 +" + settingDb + " dB" : null;
    }

    /** A-8, shown for as long as {@link #isAutoLowered}. */
    static String loweredStatus(int settingDb) {
        return "放大暫時為 0 dB（設定值 " + (settingDb > 0 ? "+" : "") + settingDb + " dB），周遭聲音會較小。";
    }

    /** T-3, T-8, A-2, or A-6 / A-7. */
    static String firstText(View v, int gainDb) {
        if (v.kind == Kind.AUTO_LOWERED) {
            return "同一個聲音連續約 5 秒，「放大」已從 +" + v.fromDb + " dB 暫時降到 0 dB。"
                    + "本次收音不會自動恢復。可能是嘯叫，也可能是警報，App 無法分辨。請先留意周圍。";
        }
        if (v.kind == Kind.RESTORED) {
            return "正在慢慢恢復到 +" + gainDb + " dB，聲音會變大。不舒服時立刻拿下耳機。"
                    + (v.canLowerAgain ? "同一個聲音又連續響時，會再自動調低。" : "本次收音不會再自動調低。");
        }
        return v.kind == Kind.LOWERED
                ? "「放大」已從 +" + v.fromDb + " dB 調低為 " + (v.toDb > 0 ? "+" : "") + v.toDb
                + " dB，下次也會沿用。聲音不一定消失，警報也可能變小。"
                : T3;
    }

    /** T-4, T-4z, T-9 or A-3; null when there is none. {@code gainDb} is the audible gain. */
    static String secondText(View v, int gainDb) {
        if (v.kind == Kind.LOWERED) return T9;
        if (v.kind == Kind.AUTO_LOWERED) return A3;
        if (v.kind == Kind.RESTORED) return null;
        return gainDb > ControlLimits.GAIN_MIN ? T4 : T4Z;
    }

    /** T-6 or T-6b; null when there must be no such button. */
    static String lowerButton(View v, int gainDb) {
        if (v.kind != Kind.TONE || gainDb <= ControlLimits.GAIN_MIN) return null;
        return gainDb >= LOWER_DB ? "調低放大 6 dB" : "調低放大到 0 dB";
    }
}
