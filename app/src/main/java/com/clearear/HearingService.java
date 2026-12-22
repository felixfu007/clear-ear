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
import android.os.IBinder;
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

    private static final String CHANNEL = "hearing";
    private static final int NOTIFICATION_ID = 1;
    private AudioManager manager;
    private AudioFocusRequest focus;
    private AudioEngine engine;
    private volatile int generation;
    private boolean debugBuild;
    private String stopMessage;
    private boolean destroyed;

    @Override public void onCreate() {
        super.onCreate();
        debugBuild = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        manager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        NotificationManager notifications = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "聽力輔助",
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
                    publish("正在收音並播放");
                }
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
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Clear Ear 正在使用麥克風")
                .setContentText("點擊返回，或停止收音")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
                .build();
    }

    private void publish(String message) {
        status = message;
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
            publish("正在停止…");
            engine.stop(null);
            return;
        }
        completeFinish(message);
    }

    private void completeEngineStop(String reason, NoiseSuppressorController.Failure nsFailure) {
        if (nsFailure == null) nsFailure = NoiseSuppressorController.Failure.NONE;
        String message = stopping && stopMessage != null ? stopMessage : reason;
        if (nsFailure != NoiseSuppressorController.Failure.NONE) {
            // Spec #11 R1: the main status says what happened and what to do next;
            // the test field carries the result category. When nsFailure != NONE the
            // engine's reason holds only additional messages (cleanup, stop reason)
            // or null; the NoiseSuppressor failure itself is expressed by the type.
            // Every Failure type has its own explicit case and there is no default
            // branch, so no type can silently inherit another type's wording.
            String cause = null;
            String nextStep = null;
            switch (nsFailure) {
                case UNSUPPORTED:
                    cause = "此裝置不支援 NoiseSuppressor 內部測試，未開始收音。";
                    nextStep = "請先關閉內部測試開關，再開始收音。";
                    noiseSuppressionStatus = "測試結果：平台回報此裝置沒有 NoiseSuppressor，本次未套用。"
                            + "開關仍為開啟；技術細節見 logcat 標籤 ClearEarAudio。";
                    break;
                case SETUP_FAILED:
                    cause = "NoiseSuppressor 內部測試無法啟用，未開始收音。";
                    nextStep = "請先關閉內部測試開關，再開始收音。";
                    noiseSuppressionStatus = "測試結果：NoiseSuppressor 建立、啟用或狀態確認失敗，本次未套用。"
                            + "開關仍為開啟；技術細節見 logcat 標籤 ClearEarAudio。";
                    break;
                case NOT_DEBUG_BUILD:
                    cause = "此版本不提供 NoiseSuppressor 內部測試，未開始收音。";
                    noiseSuppressionStatus = "測試結果：此版本不是 Debug 版本，不提供 NoiseSuppressor 內部測試，本次未套用。";
                    break;
                case NONE:
                    break; // Excluded by the enclosing if; listed for completeness.
            }
            StringBuilder text = new StringBuilder(
                    stopping && stopMessage != null ? stopMessage : "已停止。");
            if (cause != null) text.append(' ').append(cause);
            if (nextStep != null) text.append(' ').append(nextStep);
            if (reason != null) text.append(' ').append("其他訊息：").append(reason);
            message = text.toString();
        } else if (stopping && stopMessage != null && reason != null) {
            message = stopMessage + " " + reason;
        }
        completeFinish(message == null ? "已停止。" : message);
    }

    private void completeFinish(String message) {
        ++generation;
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
