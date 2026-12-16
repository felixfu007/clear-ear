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

        /** Legacy callback; only invoked through the default two-argument overload. */
        void onStopped(String reason);

        /**
         * Always posted exactly once per engine run on the main thread, even when the
         * audio thread dies with an {@link Error}. {@code noiseSuppressorFailure} is
         * {@link NoiseSuppressorController.Failure#NONE} unless creating/enabling the
         * NoiseSuppressor itself failed; release failures never set it.
         */
        default void onStopped(String reason, NoiseSuppressorController.Failure noiseSuppressorFailure) {
            onStopped(reason);
        }
    }

    private static final String TAG = "ClearEarAudio";
    private static final AudioCleanup.Logger CLEANUP_LOG =
            (message, error) -> android.util.Log.w(TAG, message, error);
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
        NoiseSuppressorController.Failure noiseSuppressorFailure = NoiseSuppressorController.Failure.NONE;
        try {
            if (!running) return;
            boolean noiseSuppressionRequested = controls.get().noiseSuppressionTestEnabled;
            if (noiseSuppressionRequested && !debugBuild) {
                throw new NoiseSuppressorController.SetupException(
                        NoiseSuppressorController.Failure.NOT_DEBUG_BUILD,
                        "NoiseSuppressor 內部測試只能在 Debug 版本使用。");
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
        } catch (NoiseSuppressorController.SetupException e) {
            // Typed: only creation/enabling failures land here, never release failures.
            noiseSuppressorFailure = e.failure;
            failure = e.getMessage() == null ? "NoiseSuppressor 無法建立或確認；本次測試未啟用。" : e.getMessage();
            CLEANUP_LOG.log("NoiseSuppressor setup failed: " + e.failure, e);
        } catch (SecurityException e) {
            failure = "麥克風權限不足。";
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            failure = e.getMessage() == null ? "音訊裝置初始化或處理失敗。" : e.getMessage();
        } catch (RuntimeException e) {
            failure = e.getMessage() == null ? "音訊處理失敗。" : e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = "音訊處理已中斷。";
        } catch (Error e) {
            // Record a user-facing reason, then let the Error propagate unchanged.
            failure = "音訊處理發生嚴重錯誤。";
            throw e;
        } finally {
            final String runFailure = failure;
            final NoiseSuppressorController.Failure setupFailure = noiseSuppressorFailure;
            final AudioCleanup.Failures cleanup = new AudioCleanup.Failures(CLEANUP_LOG);
            // Nesting guarantees: (1) output pause/flush/release is attempted even if
            // input cleanup throws an Error; (2) onStopped is posted even if any cleanup
            // step throws an Error. The Error itself still propagates afterwards.
            AudioCleanup.thenAlways(
                    () -> AudioCleanup.thenAlways(
                            () -> releaseInputs(cleanup),
                            () -> releaseOutput(cleanup)),
                    () -> postStopped(runFailure, cleanup, setupFailure));
        }
    }

    /** Audio thread only. Stops output first (pause + flush), then releases inputs. */
    private void releaseInputs(AudioCleanup.Failures cleanup) {
        stop(null);
        if (callbackRegistered) {
            callbackRegistered = false;
            cleanup.run("音訊裝置監聽器清理失敗。",
                    () -> manager.unregisterAudioDeviceCallback(deviceCallback));
        }
        NoiseSuppressorController.Effect currentNoiseSuppressor = noiseSuppressor;
        if (currentNoiseSuppressor != null) {
            noiseSuppressor = null;
            cleanup.run("NoiseSuppressor 資源清理失敗。", currentNoiseSuppressor::release);
        }
        AudioRecord currentRecorder = recorder;
        if (currentRecorder != null) {
            cleanup.run("麥克風路由監聽器清理失敗。",
                    () -> currentRecorder.removeOnRoutingChangedListener(micRoutingListener));
            cleanup.run("停止麥克風時發生錯誤。", () -> {
                if (currentRecorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    currentRecorder.stop();
                }
            });
            cleanup.run("麥克風資源清理失敗。", currentRecorder::release);
            recorder = null;
        }
    }

    /** Audio thread only. Pause + flush + release under trackLock. */
    private void releaseOutput(AudioCleanup.Failures cleanup) {
        synchronized (trackLock) {
            running = false;
            AudioTrack currentTrack = track;
            if (currentTrack == null) return;
            track = null;
            cleanup.run("輸出路由監聽器清理失敗。",
                    () -> currentTrack.removeOnRoutingChangedListener(routingListener));
            cleanup.run("暫停音訊輸出時發生錯誤。", () -> {
                if (currentTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) currentTrack.pause();
            });
            cleanup.run("清除音訊緩衝時發生錯誤。", currentTrack::flush);
            cleanup.run("音訊輸出資源清理失敗。", currentTrack::release);
        }
    }

    private void postStopped(String runFailure, AudioCleanup.Failures cleanup,
            NoiseSuppressorController.Failure setupFailure) {
        String message = AudioCleanup.append(runFailure, cleanup.message());
        if (cleanup.fatal()) message = AudioCleanup.append(message, "音訊資源清理發生嚴重錯誤。");
        message = AudioCleanup.append(message, stopReason);
        final String reason = message;
        main.post(() -> listener.onStopped(reason, setupFailure));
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
            AudioCleanup.Failures stopFailures = new AudioCleanup.Failures(CLEANUP_LOG);
            try {
                stopFailures.run("暫停音訊輸出時發生錯誤。", () -> {
                    if (current.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) current.pause();
                });
                stopFailures.run("清除音訊緩衝時發生錯誤。", current::flush);
            } finally {
                stopReason = AudioCleanup.append(stopReason, stopFailures.message());
            }
        }
    }
}
