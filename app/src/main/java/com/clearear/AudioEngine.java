package com.clearear;

import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRouting;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicReference;

final class AudioEngine {
    interface Listener {
        void onStarted();
        void onStopped(String reason);
    }

    private static final int RATE = 48000;
    private static final int FRAMES = 240;
    private final AudioManager manager;
    private final Listener listener;
    private final boolean debugBuild;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<AudioProcessor.Controls> controls;
    private final Object trackLock = new Object();
    private volatile boolean running = true;
    private volatile String stopReason;
    private volatile boolean routeVerified;
    private volatile AudioRecord recorder;
    private volatile AudioTrack track;
    private NoiseSuppressorController.Effect noiseSuppressor;
    private boolean callbackRegistered;
    private AudioDeviceInfo output;
    private AudioDeviceInfo microphone;

    AudioEngine(AudioManager manager, AtomicReference<AudioProcessor.Controls> controls,
            boolean debugBuild, Listener listener) {
        this.manager = manager;
        this.controls = controls;
        this.debugBuild = debugBuild;
        this.listener = listener;
    }

    static boolean isHeadphone(AudioDeviceInfo device) {
        int type = device.getType();
        return type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                || type == AudioDeviceInfo.TYPE_USB_HEADSET
                || type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET);
    }

    private static AudioDeviceInfo findOutput(AudioManager manager) {
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (isHeadphone(device)) return device;
        }
        return null;
    }

    private static AudioDeviceInfo findMic(AudioManager manager) {
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) return device;
        }
        return null;
    }

    private boolean correctRoute() {
        AudioTrack current = track;
        AudioDeviceInfo routed = current == null ? null : current.getRoutedDevice();
        return routed != null && output != null && routed.getId() == output.getId()
                && isHeadphone(routed);
    }

    private boolean correctMic() {
        AudioRecord current = recorder;
        AudioDeviceInfo routed = current == null ? null : current.getRoutedDevice();
        return routed != null && microphone != null && routed.getId() == microphone.getId();
    }

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            for (AudioDeviceInfo device : removed) {
                if (output != null && device.getId() == output.getId()) {
                    stop("耳機已斷線，已停止播放。");
                    return;
                }
            }
        }
    };

    private final AudioRouting.OnRoutingChangedListener routingListener = router -> {
        if (routeVerified && !correctRoute()) stop("音訊輸出路由已變更，已停止播放。");
    };

    private final AudioRouting.OnRoutingChangedListener micRoutingListener = router -> {
        if (routeVerified && !correctMic()) stop("麥克風路由已變更，已停止收音。");
    };

    void start() {
        new Thread(this::run, "clear-ear-audio").start();
    }

    private void run() {
        String failure = null;
        try {
            if (!running) return;
            boolean noiseSuppressionRequested = controls.get().noiseSuppressionTestEnabled;
            if (noiseSuppressionRequested && !debugBuild) {
                throw new IllegalStateException("NoiseSuppressor 內部測試只能在 Debug 版本使用。");
            }
            output = findOutput(manager);
            microphone = findMic(manager);
            if (output == null) throw new IllegalStateException("請先連接耳機。");
            if (microphone == null) throw new IllegalStateException("找不到手機麥克風。");
            manager.registerAudioDeviceCallback(deviceCallback, main);
            callbackRegistered = true;
            int recordMin = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int trackMin = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (recordMin <= 0 || trackMin <= 0) throw new IllegalStateException("此裝置不支援音訊格式。");
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(recordMin, FRAMES * 4));
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED || !recorder.setPreferredDevice(microphone)) {
                throw new IllegalStateException("無法使用手機麥克風。");
            }
            if (noiseSuppressionRequested) enableNoiseSuppressor(recorder);
            recorder.addOnRoutingChangedListener(micRoutingListener, main);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(trackMin, FRAMES * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED || !track.setPreferredDevice(output)) {
                throw new IllegalStateException("無法將音訊指定到耳機。");
            }
            track.addOnRoutingChangedListener(routingListener, main);
            short[] silence = new short[Math.max(trackMin, FRAMES * 4) / 2];
            synchronized (trackLock) {
                if (!running) return;
                recorder.startRecording();
                if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    throw new IllegalStateException("無法開始收音。");
                }
                if (!running) return;
                if (track.write(silence, 0, silence.length, AudioTrack.WRITE_NON_BLOCKING) <= 0) {
                    throw new IllegalStateException("無法準備音訊播放。");
                }
                if (!running) return;
                track.play();
            }
            // Prime with silence only; microphone audio must wait for confirmed routes.
            long deadline = android.os.SystemClock.elapsedRealtime() + 2000;
            while (running && (!correctRoute() || !correctMic())
                    && android.os.SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(10);
            }
            if (!running) return;
            if (!correctRoute()) throw new IllegalStateException("無法確認耳機音訊路由。");
            if (!correctMic()) {
                throw new IllegalStateException("無法確認手機麥克風路由。");
            }
            routeVerified = true;
            if (!correctRoute() || !correctMic()) throw new IllegalStateException("音訊路由已變更。");
            main.post(listener::onStarted);
            AudioProcessor processor = new AudioProcessor(RATE);
            short[] samples = new short[FRAMES];
            while (running) {
                int count = recorder.read(samples, 0, samples.length, AudioRecord.READ_NON_BLOCKING);
                if (!running) break;
                if (!correctMic()) throw new IllegalStateException("麥克風路由已變更。");
                if (count < 0) throw new IllegalStateException("麥克風讀取失敗：" + count);
                if (count == 0) {
                    Thread.sleep(2);
                    continue;
                }
                processor.process(samples, count, controls.get());
                int offset = 0;
                while (running && offset < count) {
                    int written;
                    synchronized (trackLock) {
                        if (!running) break;
                        if (!correctRoute()) throw new IllegalStateException("耳機音訊路由已變更。");
                        written = track.write(samples, offset, count - offset, AudioTrack.WRITE_NON_BLOCKING);
                    }
                    if (written < 0) throw new IllegalStateException("音訊播放失敗：" + written);
                    offset += written;
                    if (written == 0) Thread.sleep(2);
                }
            }
        } catch (SecurityException e) {
            failure = "麥克風權限不足。";
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            failure = e.getMessage() == null ? "音訊裝置初始化或處理失敗。" : e.getMessage();
        } catch (RuntimeException e) {
            failure = e.getMessage() == null ? "音訊處理失敗。" : e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = "音訊處理已中斷。";
        } finally {
            stop(null);
            String cleanupFailure = null;
            if (callbackRegistered) {
                cleanupFailure = AudioCleanup.run(cleanupFailure,
                        "音訊裝置監聽器清理失敗。",
                        () -> manager.unregisterAudioDeviceCallback(deviceCallback));
                callbackRegistered = false;
            }
            if (noiseSuppressor != null) {
                cleanupFailure = AudioCleanup.run(cleanupFailure,
                        "NoiseSuppressor 資源清理失敗.", noiseSuppressor::release);
                noiseSuppressor = null;
            }
            AudioRecord currentRecorder = recorder;
            if (currentRecorder != null) {
                cleanupFailure = AudioCleanup.run(cleanupFailure,
                        "麥克風路由監聽器清理失敗。",
                        () -> currentRecorder.removeOnRoutingChangedListener(micRoutingListener));
                cleanupFailure = AudioCleanup.run(cleanupFailure,
                        "停止麥克風時發生錯誤。", () -> {
                    if (currentRecorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        currentRecorder.stop();
                    }
                });
                cleanupFailure = AudioCleanup.run(cleanupFailure,
                        "麥克風資源清理失敗。", currentRecorder::release);
                recorder = null;
            }
            synchronized (trackLock) {
                AudioTrack currentTrack = track;
                if (currentTrack != null) {
                    cleanupFailure = AudioCleanup.run(cleanupFailure,
                            "輸出路由監聽器清理失敗。",
                            () -> currentTrack.removeOnRoutingChangedListener(routingListener));
                    cleanupFailure = AudioCleanup.run(cleanupFailure,
                            "暫停音訊輸出時發生錯誤。", () -> {
                        if (currentTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) currentTrack.pause();
                    });
                    cleanupFailure = AudioCleanup.run(cleanupFailure,
                            "清除音訊緩衝時發生錯誤。", currentTrack::flush);
                    cleanupFailure = AudioCleanup.run(cleanupFailure,
                            "音訊輸出資源清理失敗。", currentTrack::release);
                    track = null;
                }
            }
            if (cleanupFailure != null) {
                failure = AudioCleanup.append(failure, cleanupFailure);
            }
            String message = AudioCleanup.append(failure, stopReason);
            main.post(() -> listener.onStopped(message));
        }
    }

    private void enableNoiseSuppressor(AudioRecord source) {
        int sessionId = source.getAudioSessionId();
        noiseSuppressor = NoiseSuppressorController.createEnabled(sessionId, AudioEffect.SUCCESS,
                new NoiseSuppressorController.Factory() {
                    @Override public boolean isAvailable() {
                        return NoiseSuppressor.isAvailable();
                    }

                    @Override public NoiseSuppressorController.Effect create(int id) {
                        NoiseSuppressor effect = NoiseSuppressor.create(id);
                        if (effect == null) return null;
                        return new NoiseSuppressorController.Effect() {
                            @Override public boolean isEnabled() {
                                return effect.getEnabled();
                            }

                            @Override public int setEnabled(boolean enabled) {
                                return effect.setEnabled(enabled);
                            }

                            @Override public void release() {
                                effect.release();
                            }
                        };
                    }
                });
    }

    void stop(String reason) {
        synchronized (trackLock) {
            if (reason != null && stopReason == null) stopReason = reason;
            running = false;
            AudioTrack current = track;
            if (current == null) return;
            String stopFailure = null;
            stopFailure = AudioCleanup.run(stopFailure, "暫停音訊輸出時發生錯誤。", () -> {
                if (current.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) current.pause();
            });
            stopFailure = AudioCleanup.run(stopFailure, "清除音訊緩衝時發生錯誤。", current::flush);
            if (stopFailure != null) {
                stopReason = AudioCleanup.append(stopReason, stopFailure);
            }
        }
    }
}
