package com.clearear;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityManager;
import java.util.concurrent.atomic.AtomicReference;

public final class HearingService extends Service {
    static final String ACTION_STATE = "com.clearear.STATE";
    static final String ACTION_STOP = "com.clearear.STOP";
    static final AtomicReference<AudioProcessor.Controls> CONTROLS =
            new AtomicReference<>(new AudioProcessor.Controls(0, 0, 4, 0, false, true, 0));
    static volatile boolean active;
    static volatile boolean starting;
    static volatile boolean stopping;
    static volatile String status = "尚未啟動";
    static volatile String noiseSuppressionStatus = "";

    /**
     * Backlog #22: the only source of the "sustained sound" card. Main thread only. It
     * holds a reference to a running service instance only between onStarted and the
     * beginning of the stop ({@link #clearToneCard}).
     */
    static final SustainedToneCard TONE_CARD = new SustainedToneCard();

    private static final String CHANNEL = "hearing";
    private static final int NOTIFICATION_ID = 1;
    private AudioManager manager;
    private AudioFocusRequest focus;
    private AudioEngine engine;
    private volatile int generation;
    private boolean debugBuild;
    private String stopMessage;
    private boolean destroyed;
    private final Handler toneTimer = new Handler(Looper.getMainLooper());
    private final Runnable toneCheck = this::checkToneCard;
    private final SustainedToneCard.Host toneHost = new SustainedToneCard.Host() {
        @Override public void onCardChanged(boolean notificationChanged) {
            onToneCardChanged(notificationChanged);
        }

        @Override public void restoreGain() {
            if (toneCardAllowed()) engine.restoreGain();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        debugBuild = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        manager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        NotificationManager notifications = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "聲音放大",
                NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (stopping && engine == null) {
            // A previous (destroyed) instance's engine is still finishing. A start
            // request may have come from startForegroundService(); satisfy the
            // startForeground() contract before stopping so the platform does not
            // raise a "did not call startForeground" crash. ACTION_STOP always
            // arrives through plain startService() and needs no foreground.
            if (intent == null || !ACTION_STOP.equals(intent.getAction())) {
                try {
                    startForeground(NOTIFICATION_ID, notification());
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } catch (SecurityException | IllegalStateException ignored) {
                    // Nothing was started; stopping below is still correct.
                }
            }
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            finish("已停止。");
            return START_NOT_STICKY;
        }
        if (engine != null) return START_NOT_STICKY;
        starting = true;
        noiseSuppressionStatus = "";
        publish("正在啟動收音…");
        try {
            startForeground(NOTIFICATION_ID, notification());
        } catch (SecurityException | IllegalStateException e) {
            finish("無法啟動麥克風前景服務，請確認權限。");
            return START_NOT_STICKY;
        }
        int currentGeneration = ++generation;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener(change ->
                        onAudioFocusChange(currentGeneration, change)).build();
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            finish("無法取得音訊焦點。");
            return START_NOT_STICKY;
        }
        if (currentGeneration != generation) return START_NOT_STICKY;
        active = true;
        publish("正在確認耳機及麥克風…");
        // Backlog #16: a service started without the Activity (e.g. recreated by the
        // system) must still apply the user's stored controls. Same reader as
        // MainActivity; it never writes. The Activity always saves before it
        // publishes CONTROLS, so this matches what it last set.
        CONTROLS.set(ControlPreferences.load(ControlPreferences.open(this), debugBuild));
        engine = new AudioEngine(manager, CONTROLS, debugBuild, new AudioEngine.Listener() {
            @Override public void onStarted() {
                if (currentGeneration == generation && engine != null && !stopping) {
                    starting = false;
                    TONE_CARD.start(toneHost);
                    publish("正在收音並播放");
                }
            }

            @Override public void onSustainedTone(boolean sounding, int frequencyHz) {
                if (currentGeneration != generation || !toneCardAllowed()) return;
                TONE_CARD.onTone(SystemClock.elapsedRealtime(), sounding, frequencyHz);
                scheduleToneCheck();
            }

            @Override public void onAutoLowered(boolean alreadyZero, int frequencyHz) {
                if (currentGeneration != generation || !toneCardAllowed()) return;
                TONE_CARD.onAutoLowered(SystemClock.elapsedRealtime(), alreadyZero, gainSetting());
            }

            @Override public void onAutoLowerRestored(boolean canLowerAgain) {
                if (currentGeneration != generation || !toneCardAllowed()) return;
                TONE_CARD.onRestored(SystemClock.elapsedRealtime(), canLowerAgain, gainSetting());
            }

            @Override public void onStopped(String reason,
                    NoiseSuppressorController.Failure nsFailure) {
                if (currentGeneration == generation) completeEngineStop(reason, nsFailure);
            }
        });
        engine.start();
        return START_NOT_STICKY;
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, HearingService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String tone = SustainedToneCard.notificationText(TONE_CARD.current());
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Clear Ear 正在使用麥克風")
                .setContentText(tone != null ? tone : "點擊返回，或停止收音")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build());
        if (tone != null) builder.setStyle(new Notification.BigTextStyle().bigText(tone));
        return builder.build();
    }

    /** False from the moment a stop begins: no card and, above all, no notify(). */
    private boolean toneCardAllowed() {
        return engine != null && active && !starting && !stopping && !destroyed;
    }

    /** "放大" as the audio thread sees it; lowering and restoring never change it. */
    private static int gainSetting() {
        return SustainedToneCard.gainInEffect(ControlLimits.GAIN_MAX, CONTROLS.get().gainDb);
    }

    /** Called by TONE_CARD, also for the user's button presses in MainActivity. */
    private void onToneCardChanged(boolean notificationChanged) {
        if (!toneCardAllowed()) return;
        if (notificationChanged) {
            // Same id and channel as startForeground(): only the text changes.
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE))
                    .notify(NOTIFICATION_ID, notification());
        }
        scheduleToneCheck();
        sendState();
    }

    private void checkToneCard() {
        if (!toneCardAllowed()) return;
        TONE_CARD.poll(SystemClock.elapsedRealtime(), touchExploration());
        scheduleToneCheck();
    }

    private void scheduleToneCheck() {
        toneTimer.removeCallbacks(toneCheck);
        long delay = TONE_CARD.nextCheckMs(SystemClock.elapsedRealtime(), touchExploration());
        if (delay != SustainedToneNotice.NO_CHECK) toneTimer.postDelayed(toneCheck, delay);
    }

    private boolean touchExploration() {
        AccessibilityManager accessibility =
                (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
        return accessibility != null && accessibility.isTouchExplorationEnabled();
    }

    /** First step of every stop. Never calls notify(); stopForeground removes the notification. */
    private void clearToneCard() {
        toneTimer.removeCallbacks(toneCheck);
        TONE_CARD.stop();
    }

    private void publish(String message) {
        status = message;
        sendState();
    }

    private void sendState() {
        sendBroadcast(new Intent(ACTION_STATE).setPackage(getPackageName()));
    }

    private void onAudioFocusChange(int callbackGeneration, int change) {
        if (change == AudioManager.AUDIOFOCUS_GAIN
                || callbackGeneration != generation || !active || stopping) return;
        finish("音訊焦點已中斷，已停止播放。");
    }

    private void finish(String message) {
        if (engine != null) {
            if (stopping) return;
            starting = false;
            stopping = true;
            stopMessage = message;
            clearToneCard();
            publish("正在停止…");
            engine.stop(null);
            return;
        }
        completeFinish(message);
    }

    private void completeEngineStop(String reason, NoiseSuppressorController.Failure nsFailure) {
        // Wording rules (spec §3.3) live in the android-free StopMessages so they can be
        // JVM-tested; noiseSuppressionStatus changes only on a NoiseSuppressor failure.
        StopMessages.Result result = StopMessages.compose(reason, nsFailure, stopping, stopMessage);
        if (result.noiseSuppressionStatus != null) {
            noiseSuppressionStatus = result.noiseSuppressionStatus;
        }
        completeFinish(result.status);
    }

    private void completeFinish(String message) {
        ++generation;
        clearToneCard();
        engine = null;
        if (focus != null) {
            manager.abandonAudioFocusRequest(focus);
            focus = null;
        }
        active = false;
        starting = false;
        stopping = false;
        stopMessage = null;
        publish(message);
        // After onDestroy the platform has already torn down the foreground state;
        // a late engine callback must still release focus and reset the shared
        // flags above, but must not touch this dead instance's service lifecycle.
        if (destroyed) return;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        // finish() always calls engine.stop() synchronously (pause + flush) when an
        // engine exists; focus is abandoned later by completeFinish() once the
        // engine's guaranteed onStopped callback arrives on the main thread.
        if (engine != null || (active && !stopping)) finish("已停止。");
        else if (starting && !stopping) completeFinish("已停止。");
        destroyed = true;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
