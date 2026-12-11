package com.clearear;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRouting;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import java.util.concurrent.atomic.AtomicBoolean;

public final class HearingService extends Service {
    static final String STATE = "com.clearear.STATE";
    static final String STOP = "com.clearear.STOP";
    static final String CONFIGURE = "com.clearear.CONFIGURE";
    static volatile boolean running;
    private final AtomicBoolean active = new AtomicBoolean();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile AudioRecord recorder;
    private volatile AudioTrack track;
    private volatile float low, mid, high = 6, gain;
    private AudioManager audioManager;
    private AudioFocusRequest focus;
    private AudioDeviceCallback devices;
    private int deviceId;
    private volatile boolean routeEstablished;
    private volatile Thread worker;
    private PowerManager.WakeLock wakeLock;

    static AudioDeviceInfo findHeadphones(AudioManager manager) {
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (device.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_HEARING_AID:
                case AudioDeviceInfo.TYPE_BLE_HEADSET:
                    return device;
                default:
                    break;
            }
        }
        return null;
    }

    @Override public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                "hearing", "聽力輔助", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopHearing("已停止");
            return START_NOT_STICKY;
        }
        low = intent.getFloatExtra("low", low);
        mid = intent.getFloatExtra("mid", mid);
        high = intent.getFloatExtra("high", high);
        gain = intent.getFloatExtra("gain", gain);
        if (CONFIGURE.equals(intent.getAction()) || active.get()) return START_NOT_STICKY;
        if (worker != null) {
            stopHearing("正在停止，請稍後再試");
            return START_NOT_STICKY;
        }

        AudioDeviceInfo output = findHeadphones(audioManager);
        if (output == null) {
            stopHearing("請先連接耳機");
            return START_NOT_STICKY;
        }
        deviceId = output.getId();
        Intent stopIntent = new Intent(this, HearingService.class).setAction(STOP);
        PendingIntent stop = PendingIntent.getService(this, 0, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, "hearing")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Clear Ear 正在運作")
                .setContentText("點選停止以關閉麥克風")
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
                .setOngoing(true).build();
        try {
            startForeground(1, notification);
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setOnAudioFocusChangeListener(change -> {
                        if (change != AudioManager.AUDIOFOCUS_GAIN) stopHearing("音訊焦點已中斷");
                    }).build();
            if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                stopHearing("無法取得音訊焦點");
                return START_NOT_STICKY;
            }
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clear-ear:audio");
            wakeLock.acquire();
            active.set(true);
            running = true;
            devices = new AudioDeviceCallback() {
                @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
                    for (AudioDeviceInfo device : removed) {
                        if (device.getId() == deviceId) {
                            stopHearing("耳機已斷線");
                            break;
                        }
                    }
                }
            };
            audioManager.registerAudioDeviceCallback(devices, main);
            publish("正在連接耳機…");
            worker = new Thread(() -> runAudio(output), "hearing-audio");
            worker.start();
        } catch (RuntimeException e) {
            stopHearing("無法啟動音訊服務");
        }
        return START_NOT_STICKY;
    }

    private boolean routedToHeadphones(AudioTrack current) {
        AudioDeviceInfo routed = current.getRoutedDevice();
        return routed != null && routed.getId() == deviceId;
    }

    private void runAudio(AudioDeviceInfo output) {
        AudioRecord input = null;
        AudioTrack playback = null;
        try {
            int rate = 48000;
            int inputMin = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int outputMin = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (inputMin <= 0 || outputMin <= 0) throw new IllegalStateException();
            int bufferBytes = Math.max(Math.max(inputMin, outputMin), 1920);
            input = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes);
            playback = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(bufferBytes).setTransferMode(AudioTrack.MODE_STREAM).build();
            if (input.getState() != AudioRecord.STATE_INITIALIZED
                    || playback.getState() != AudioTrack.STATE_INITIALIZED
                    || !playback.setPreferredDevice(output)) throw new IllegalStateException();
            recorder = input;
            track = playback;
            AudioTrack current = playback;
            playback.addOnRoutingChangedListener((AudioRouting.OnRoutingChangedListener) router -> {
                if (active.get() && routeEstablished && !routedToHeadphones(current)) {
                    stopHearing("耳機音訊路由已中斷");
                }
            }, main);
            playback.play();
            long deadline = android.os.SystemClock.elapsedRealtime() + 1000;
            while (active.get() && !routedToHeadphones(playback)
                    && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(20);
            if (!active.get() || !routedToHeadphones(playback)) throw new IllegalStateException();
            routeEstablished = true;
            input.startRecording();
            publish("聽力輔助運作中");
            AudioProcessor processor = new AudioProcessor(rate);
            short[] samples = new short[480];
            float previousLow = Float.NaN, previousMid = Float.NaN;
            float previousHigh = Float.NaN, previousGain = Float.NaN;
            while (active.get()) {
                int count = input.read(samples, 0, samples.length);
                if (count <= 0) throw new IllegalStateException();
                float l = low, m = mid, h = high, g = gain;
                if (l != previousLow || m != previousMid || h != previousHigh || g != previousGain) {
                    processor.configure(l, m, h, g);
                    previousLow = l; previousMid = m; previousHigh = h; previousGain = g;
                }
                processor.process(samples, count);
                int offset = 0;
                while (active.get() && offset < count) {
                    if (!routedToHeadphones(playback)) throw new IllegalStateException();
                    int written = playback.write(samples, offset, count - offset);
                    if (written <= 0) throw new IllegalStateException();
                    offset += written;
                }
            }
        } catch (Exception e) {
            if (active.get()) main.post(() -> stopHearing("音訊或耳機路由異常，已停止"));
        } finally {
            recorder = null;
            track = null;
            if (input != null) {
                try { input.stop(); } catch (IllegalStateException ignored) { }
                input.release();
            }
            if (playback != null) {
                try { playback.pause(); playback.flush(); } catch (IllegalStateException ignored) { }
                playback.release();
            }
            routeEstablished = false;
            worker = null;
        }
    }

    private void publish(String message) {
        sendBroadcast(new Intent(STATE).setPackage(getPackageName()).putExtra("message", message));
    }

    private void stopHearing(String message) {
        active.set(false);
        running = false;
        AudioTrack current = track;
        if (current != null) {
            try { current.pause(); current.flush(); } catch (IllegalStateException ignored) { }
        }
        AudioRecord input = recorder;
        if (input != null) {
            try { input.stop(); } catch (IllegalStateException ignored) { }
        }
        if (devices != null) {
            audioManager.unregisterAudioDeviceCallback(devices);
            devices = null;
        }
        if (focus != null) {
            audioManager.abandonAudioFocusRequest(focus);
            focus = null;
        }
        if (wakeLock != null) {
            if (wakeLock.isHeld()) wakeLock.release();
            wakeLock = null;
        }
        publish(message);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        if (active.get()) stopHearing("已停止");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
