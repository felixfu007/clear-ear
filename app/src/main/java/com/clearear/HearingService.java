package com.clearear;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.IBinder;
import java.util.concurrent.atomic.AtomicReference;

public final class HearingService extends Service {
    static final String ACTION_STATE = "com.clearear.STATE";
    static final String ACTION_STOP = "com.clearear.STOP";
    static final AtomicReference<AudioProcessor.Controls> CONTROLS =
            new AtomicReference<>(new AudioProcessor.Controls(0, 0, 4, 0));
    static volatile boolean active;
    static volatile String status = "尚未啟動";

    private static final String CHANNEL = "hearing";
    private static final int NOTIFICATION_ID = 1;
    private AudioManager manager;
    private AudioFocusRequest focus;
    private AudioEngine engine;
    private int generation;

    @Override public void onCreate() {
        super.onCreate();
        manager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        NotificationManager notifications = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "聽力輔助",
                NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            finish("已停止。");
            return START_NOT_STICKY;
        }
        if (engine != null) return START_NOT_STICKY;
        try {
            startForeground(NOTIFICATION_ID, notification());
        } catch (SecurityException | IllegalStateException e) {
            finish("無法啟動麥克風前景服務，請確認權限。");
            return START_NOT_STICKY;
        }
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (change != AudioManager.AUDIOFOCUS_GAIN) finish("音訊焦點已中斷，已停止播放。");
                }).build();
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            finish("無法取得音訊焦點。");
            return START_NOT_STICKY;
        }
        int currentGeneration = ++generation;
        active = true;
        publish("正在確認耳機及麥克風…");
        engine = new AudioEngine(manager, CONTROLS, new AudioEngine.Listener() {
            @Override public void onStarted() {
                if (currentGeneration == generation && engine != null) publish("正在收音並播放");
            }

            @Override public void onStopped(String reason) {
                if (currentGeneration == generation) finish(reason);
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
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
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

    private void finish(String message) {
        ++generation;
        if (engine != null) {
            engine.stop(null);
            engine = null;
        }
        if (focus != null) {
            manager.abandonAudioFocusRequest(focus);
            focus = null;
        }
        active = false;
        publish(message);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        if (engine != null || active) finish("已停止。");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
