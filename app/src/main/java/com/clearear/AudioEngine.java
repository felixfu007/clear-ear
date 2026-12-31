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

        /**
         * Always posted exactly once per engine run on the main thread, even when the
         * audio thread dies with an {@link Error}. {@code noiseSuppressorFailure} is
         * {@link NoiseSuppressorController.Failure#NONE} unless creating/enabling the
         * NoiseSuppressor itself failed; release failures never set it.
         */
        void onStopped(String reason, NoiseSuppressorController.Failure noiseSuppressorFailure);

        /**
         * Main thread, backlog #22 notice (this event itself changes no sound): one
         * narrow-band tone has been sounding in the output for
         * {@link SustainedToneMonitor#HOLD_SECONDS} ({@code sounding} true), or that tone
         * has ended (false). It may be feedback or an external sound such as an alarm.
         * Raw events: apply {@link SustainedToneNotice} before showing anything. Never
         * called once a stop is under way, so onStopped must clear any notice itself.
         */
        default void onSustainedTone(boolean sounding, int frequencyHz) {
        }

        /**
         * Main thread, backlog #22 M2: one tone has lasted about 5 s (feedback or an outside
         * sound such as a continuous alarm). {@code alreadyZero} false: the applied gain is
         * ramping to 0 dB and stays there for this run until {@link AudioEngine#restoreGain};
         * the user's setting is unchanged, and moving it is not heard before a restore.
         * True: the setting is 0 dB, so nothing was changed. Never called once a stop is
         * under way; a new start begins without lowering.
         */
        default void onAutoLowered(boolean alreadyZero, int frequencyHz) {
        }

        /**
         * Main thread: the gain is ramping back to the current setting after
         * {@link AudioEngine#restoreGain}. {@code canLowerAgain} false: it will not be
         * lowered automatically again in this run.
         */
        default void onAutoLowerRestored(boolean canLowerAgain) {
        }
    }

    private static final String TAG = "ClearEarAudio";
    private static final AudioCleanup.Logger CLEANUP_LOG =
            (message, error) -> android.util.Log.w(TAG, message, error);
    private static final int RATE = 48000;
    private static final int FRAMES = 240;
    /** Output is interleaved stereo (L,R); one frame = 2 shorts = 4 bytes. */
    private static final int OUT_CHANNELS = 2;
    private static final int OUT_FRAME_BYTES = 2 * OUT_CHANNELS;
    /** Output buffer floor in frames: 480 frames = 10 ms at 48 kHz (same as the former mono floor). */
    private static final int OUT_BUFFER_FRAMES = FRAMES * 2;
    /**
     * Output buffer tuning (low-latency plan A). Runs only in the silence-only warm-up after
     * both routes are confirmed and before routeVerified / the processor exist: ignore the
     * first settle period, then observe underruns per window, bounded by a total budget.
     */
    private static final long TUNE_SETTLE_MS = 100;
    private static final long TUNE_WINDOW_MS = 100;
    private static final long TUNE_BUDGET_MS = 1000;
    /** Main-loop underrun window, counted in input frames: 24000 frames = 0.5 s. */
    private static final int MAIN_WINDOW_FRAMES = RATE / 2;
    private final AudioManager manager;
    private final Listener listener;
    private final boolean debugBuild;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<AudioProcessor.Controls> controls;
    private final Object trackLock = new Object();
    /** One per engine, i.e. per run: a new start is never lowered. */
    private final AutoLower autoLower = new AutoLower();
    private volatile boolean running = true;
    private volatile String stopReason;
    /** Set under trackLock when an Error escapes pause/flush in {@link #stop}. */
    private volatile boolean stopFatal;
    private volatile boolean routeVerified;
    private volatile AudioRecord recorder;
    private volatile AudioTrack track;
    private NoiseSuppressorController.Effect noiseSuppressor;
    private boolean callbackRegistered;
    /** Audio thread only (the guard itself accepts reports from the platform's thread). */
    private MicSilenceGuard micSilenceGuard;
    // Written once on the audio thread in run(); read there and by the device/routing
    // callbacks on the main thread, so they must be volatile for visibility.
    private volatile AudioDeviceInfo output;
    private volatile AudioDeviceInfo microphone;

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
            int trackMin = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (recordMin <= 0 || trackMin <= 0) throw new IllegalStateException("此裝置不支援音訊格式。");
            // Sized in frames so latency is unchanged versus mono; rounded up to whole frames.
            int trackFrames = Math.max((trackMin + OUT_FRAME_BYTES - 1) / OUT_FRAME_BYTES,
                    OUT_BUFFER_FRAMES);
            int trackBytes = trackFrames * OUT_FRAME_BYTES;
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(recordMin, FRAMES * 4));
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED || !recorder.setPreferredDevice(microphone)) {
                throw new IllegalStateException("無法使用手機麥克風。");
            }
            if (noiseSuppressionRequested) enableNoiseSuppressor(recorder);
            recorder.addOnRoutingChangedListener(micRoutingListener, main);
            // Backlog #20: registered before startRecording() so no change is missed.
            // Below API 29 the platform cannot report silencing (null source: no detection).
            micSilenceGuard = new MicSilenceGuard(
                    Build.VERSION.SDK_INT >= 29 ? new MicSilenceSource29(recorder) : null,
                    this::stopForSilencedMic);
            micSilenceGuard.start();
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(trackBytes)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED || !track.setPreferredDevice(output)) {
                throw new IllegalStateException("無法將音訊指定到耳機。");
            }
            track.addOnRoutingChangedListener(routingListener, main);
            // Low latency is a request, not a guarantee: carry on normally if refused.
            int performanceMode = track.getPerformanceMode();
            int capacityFrames = track.getBufferCapacityInFrames();
            int initialFrames = Math.min(track.getBufferSizeInFrames(), capacityFrames);
            if (initialFrames <= 0) initialFrames = trackFrames;
            OutputBufferTuner tuner = new OutputBufferTuner(initialFrames, FRAMES,
                    OutputBufferTuner.parseFrames(
                            manager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)));
            android.util.Log.i(TAG, "AudioTrack performanceMode requested=LOW_LATENCY granted="
                    + performanceModeName(performanceMode)
                    + (performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
                            ? "" : " (not granted; continuing on the normal path)")
                    + " bufferFrames=" + initialFrames
                    + " capacityFrames=" + capacityFrames
                    + " requestedFrames=" + trackFrames
                    + " floorFrames=" + tuner.floorFrames()
                    + " stepFrames=" + tuner.stepFrames());
            // Backlog #22: built before recording starts, so its tables cost no input backlog.
            SustainedToneMonitor toneMonitor = new SustainedToneMonitor(RATE);
            // Stereo silence: whole frames only (even length), never microphone audio.
            short[] silence = new short[trackFrames * OUT_CHANNELS];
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
            short[] samples = new short[FRAMES];
            // Prime with silence only; microphone audio must wait for confirmed routes.
            // While waiting, microphone input is read and discarded (never written) and the
            // same number of frames of the all-zero buffer keeps the output fed.
            long deadline = android.os.SystemClock.elapsedRealtime() + 2000;
            while (running && (!correctRoute() || !correctMic())
                    && android.os.SystemClock.elapsedRealtime() < deadline) {
                if (!pumpSilence(samples, silence)) Thread.sleep(2);
            }
            if (!running) return;
            if (!correctRoute()) throw new IllegalStateException("無法確認耳機音訊路由。");
            if (!correctMic()) {
                throw new IllegalStateException("無法確認手機麥克風路由。");
            }
            // Still silence only (routeVerified unset, no processor yet): shrink the output
            // buffer while watching underruns. Every size change happens under trackLock on
            // this thread, i.e. never concurrently with a write, stop() or release.
            if (!tuneOutputBuffer(tuner, samples, silence)) return;
            android.util.Log.i(TAG, "Output buffer after warm-up: bufferFrames="
                    + tuner.currentFrames() + " (initial " + initialFrames + ")"
                    + " underruns=" + track.getUnderrunCount()
                    + " performanceMode=" + performanceModeName(track.getPerformanceMode()));
            // Still silence only: catch a microphone that was already silenced at start. This
            // is the only synchronous query; from here on the callback clears running, which
            // the loop below checks after each read and, under trackLock, before each write.
            MicSilenceGuard.State micState = micSilenceGuard.checkNow();
            if (micState == MicSilenceGuard.State.SILENCED) {
                // The callback thread may have claimed the report but not yet taken
                // trackLock, leaving running true. Stop here too (idempotent: the first
                // stop reason wins) so the run never continues and the reason is kept.
                stopForSilencedMic();
                return;
            }
            if (!running) return;
            if (micState == MicSilenceGuard.State.UNKNOWN) {
                android.util.Log.i(TAG, "Microphone silencing state unknown at start; continuing");
            }
            routeVerified = true;
            if (!correctRoute() || !correctMic()) throw new IllegalStateException("音訊路由已變更。");
            main.post(listener::onStarted);
            AudioProcessor processor = new AudioProcessor(RATE);
            // Backlog #13: processed audio starts here, only after both routes were
            // confirmed, so the 0.75 s fade-in starts from 0 here. A route loss in the
            // loop below throws and ends this run (a new start builds a new engine and
            // processor). Any future path that re-confirms routes within the same run
            // must call startFadeIn() again before writing processed audio.
            processor.startFadeIn();
            short[] stereo = new short[FRAMES * OUT_CHANNELS];
            int lastUnderruns;
            synchronized (trackLock) {
                if (!running) return;
                lastUnderruns = track.getUnderrunCount();
            }
            int framesSinceCheck = 0;
            while (running) {
                int count = recorder.read(samples, 0, samples.length, AudioRecord.READ_NON_BLOCKING);
                if (!running) break;
                if (!correctMic()) throw new IllegalStateException("麥克風路由已變更。");
                if (count < 0) throw new IllegalStateException("麥克風讀取失敗：" + count);
                if (count == 0) {
                    Thread.sleep(2);
                    continue;
                }
                AudioProcessor.Controls snapshot = controls.get();
                processor.processStereo(samples, count, snapshot, stereo);
                int total = count * OUT_CHANNELS;
                int offset = 0;
                while (running && offset < total) {
                    int written;
                    synchronized (trackLock) {
                        if (!running) break;
                        if (!correctRoute()) throw new IllegalStateException("耳機音訊路由已變更。");
                        written = track.write(stereo, offset, total - offset, AudioTrack.WRITE_NON_BLOCKING);
                    }
                    if (written < 0) throw new IllegalStateException("音訊播放失敗：" + written);
                    // A partial frame would swap L/R for the rest of the stream.
                    if (written % OUT_CHANNELS != 0) {
                        throw new IllegalStateException("音訊播放失敗：聲道未對齊。");
                    }
                    offset += written;
                    if (written == 0) Thread.sleep(2);
                }
                // Backlog #22: read-only look at what was just written, outside trackLock.
                // The 5 s point may lower the gain from the next block on (never louder).
                if (running) {
                    int changed = toneMonitor.process(samples, stereo, count, snapshot.gainDb,
                            processor.autoLoweredDb());
                    if ((changed & SustainedToneMonitor.NOTICE_CHANGED) != 0) {
                        postSustainedTone(toneMonitor.state() == SustainedToneMonitor.State.SUSTAINED,
                                toneMonitor.frequencyHz());
                    }
                    AutoLower.Event event = autoLower.step(processor, toneMonitor, changed);
                    if (event != AutoLower.Event.NONE) {
                        postAutoLower(event, toneMonitor.longFrequencyHz(), autoLower.canLowerAgain());
                    }
                }
                RuntimeException monitorFailure = toneMonitor.takeFailure();
                if (monitorFailure != null) { // at most once per run
                    android.util.Log.w(TAG, "Sustained tone monitor switched off", monitorFailure);
                }
                // Safety net for a too-aggressive warm-up result: grow (never shrink) the
                // buffer one step after persistent underruns, capped at the initial size.
                // A size change only adds latency; it never changes sample values.
                framesSinceCheck += count;
                if (framesSinceCheck >= MAIN_WINDOW_FRAMES) {
                    framesSinceCheck = 0;
                    int grownTo = OutputBufferTuner.NO_CHANGE;
                    synchronized (trackLock) {
                        if (!running) break;
                        int underruns = track.getUnderrunCount();
                        int target = tuner.onMainWindow(underruns - lastUnderruns);
                        lastUnderruns = underruns;
                        if (target != OutputBufferTuner.NO_CHANGE) {
                            tuner.onApplied(track.setBufferSizeInFrames(target));
                            grownTo = tuner.currentFrames();
                        }
                    }
                    // Bounded: only on a successful grow, i.e. a few times per run at most.
                    if (grownTo != OutputBufferTuner.NO_CHANGE) {
                        android.util.Log.i(TAG, "Persistent underruns; output bufferFrames now "
                                + grownTo + " (underruns=" + lastUnderruns + ")");
                    }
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

    /**
     * Audio thread only, warm-up only (before routeVerified). Reads and discards available
     * microphone input, then writes the same number of frames from the all-zero
     * {@code silence} buffer, dropping whatever does not fit. Microphone samples are never
     * written. Dropping keeps both the input backlog and the output fill bounded, so the
     * warm-up leaves no stale latency behind. Returns whether input was available.
     */
    private boolean pumpSilence(short[] discard, short[] silence) {
        int count = recorder.read(discard, 0, discard.length, AudioRecord.READ_NON_BLOCKING);
        if (count < 0) throw new IllegalStateException("麥克風讀取失敗：" + count);
        if (count == 0) return false;
        int written;
        synchronized (trackLock) {
            if (!running) return true;
            written = track.write(silence, 0, count * OUT_CHANNELS, AudioTrack.WRITE_NON_BLOCKING);
        }
        if (written < 0) throw new IllegalStateException("無法準備音訊播放。");
        // A partial frame would swap L/R for everything written afterwards.
        if (written % OUT_CHANNELS != 0) throw new IllegalStateException("音訊播放失敗：聲道未對齊。");
        return true;
    }

    /**
     * Audio thread only, after both routes were confirmed and before routeVerified: the
     * output still carries silence only. Runs the warm-up buffer search for at most
     * {@link #TUNE_BUDGET_MS}; a route loss aborts startup exactly like the re-check that
     * follows. Returns false if the engine was stopped meanwhile.
     */
    private boolean tuneOutputBuffer(OutputBufferTuner tuner, short[] discard, short[] silence)
            throws InterruptedException {
        long start = android.os.SystemClock.elapsedRealtime();
        long budgetEnd = start + TUNE_BUDGET_MS;
        long windowEnd = start + TUNE_SETTLE_MS;
        boolean settled = false;
        int windowStartUnderruns = 0;
        while (running && !tuner.isWarmupDone()) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (now >= budgetEnd) break;
            if (!correctRoute() || !correctMic()) throw new IllegalStateException("音訊路由已變更。");
            if (now >= windowEnd) {
                synchronized (trackLock) {
                    if (!running) return false;
                    if (settled) {
                        int target = tuner.onWarmupWindow(
                                track.getUnderrunCount() - windowStartUnderruns);
                        if (target != OutputBufferTuner.NO_CHANGE) {
                            tuner.onApplied(track.setBufferSizeInFrames(target));
                        }
                    }
                    settled = true;
                    windowStartUnderruns = track.getUnderrunCount();
                }
                windowEnd = now + TUNE_WINDOW_MS;
            }
            if (!pumpSilence(discard, silence)) Thread.sleep(2);
        }
        synchronized (trackLock) {
            if (!running) return false;
            int target = tuner.finishWarmup();
            if (target != OutputBufferTuner.NO_CHANGE) {
                tuner.onApplied(track.setBufferSizeInFrames(target));
            }
        }
        return running;
    }

    private static String performanceModeName(int mode) {
        switch (mode) {
            case AudioTrack.PERFORMANCE_MODE_LOW_LATENCY: return "LOW_LATENCY";
            case AudioTrack.PERFORMANCE_MODE_POWER_SAVING: return "POWER_SAVING";
            case AudioTrack.PERFORMANCE_MODE_NONE: return "NONE";
            default: return "UNKNOWN(" + mode + ")";
        }
    }

    /**
     * Audio thread only. Stops output first (pause + flush), then releases inputs.
     * Input release still runs if that stop throws an Error (the Error then propagates
     * and is reported as fatal through {@link #stopFatal}).
     */
    private void releaseInputs(AudioCleanup.Failures cleanup) {
        AudioCleanup.thenAlways(() -> stop(null), () -> releaseInputResources(cleanup));
    }

    private void releaseInputResources(AudioCleanup.Failures cleanup) {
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
        MicSilenceGuard currentGuard = micSilenceGuard;
        if (currentGuard != null) {
            micSilenceGuard = null;
            cleanup.run("麥克風使用狀態監聽器清理失敗。", currentGuard::close);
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

    /**
     * Audio thread only. Under trackLock: pause -> flush -> remove routing listener ->
     * release, so a failing listener removal can never skip the flush (red line 3).
     */
    private void releaseOutput(AudioCleanup.Failures cleanup) {
        synchronized (trackLock) {
            running = false;
            AudioTrack currentTrack = track;
            if (currentTrack == null) return;
            track = null;
            AudioCleanup.releaseOutput(cleanup, outputSteps(currentTrack));
        }
    }

    private AudioCleanup.Output outputSteps(AudioTrack target) {
        return new AudioCleanup.Output() {
            @Override public void pause() {
                if (target.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) target.pause();
            }

            @Override public void flush() {
                target.flush();
            }

            @Override public void removeRoutingListener() {
                target.removeOnRoutingChangedListener(routingListener);
            }

            @Override public void release() {
                target.release();
            }
        };
    }

    /** Audio thread; only on a state change (at most one start per 2.5 s). Drops late events. */
    private void postSustainedTone(boolean sounding, int frequencyHz) {
        main.post(() -> {
            if (running) listener.onSustainedTone(sounding, frequencyHz);
        });
    }

    /** Audio thread; only on an actual event. Drops late events. */
    private void postAutoLower(AutoLower.Event event, int frequencyHz, boolean canLowerAgain) {
        main.post(() -> {
            if (!running) return;
            if (event == AutoLower.Event.RESTORED) listener.onAutoLowerRestored(canLowerAgain);
            else listener.onAutoLowered(event == AutoLower.Event.ALREADY_ZERO, frequencyHz);
        });
    }

    /**
     * Any thread, never blocks: undoes an automatic lowering. The audio thread ramps the gain
     * back to the current setting (clamped as always) in about 1 s and then reports
     * {@link Listener#onAutoLowerRestored}. Ignored while the gain is not lowered.
     */
    void restoreGain() {
        autoLower.requestRestore();
    }

    private void postStopped(String runFailure, AudioCleanup.Failures cleanup,
            NoiseSuppressorController.Failure setupFailure) {
        // stopFatal is written under trackLock before releaseOutput() takes that lock,
        // so it is visible here for every stop() that actually paused/flushed a track.
        // On a NoiseSuppressor setup failure the reason carries only the additional
        // messages (or null); the setup sentence is conveyed by setupFailure and was
        // already logged through CLEANUP_LOG in run()'s catch.
        final String reason = AudioCleanup.stopMessage(runFailure,
                setupFailure != NoiseSuppressorController.Failure.NONE,
                cleanup.message(), cleanup.fatal() || stopFatal, stopReason);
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

    /**
     * Any thread (normally the platform's recording-callback thread). Does nothing once a
     * stop is under way, so our own stop is never reported as a silenced microphone.
     */
    private void stopForSilencedMic() {
        synchronized (trackLock) {
            if (running) stop(MicSilenceGuard.STOPPED);
        }
    }

    /**
     * Any thread. Stops the loop and pauses + flushes the output under trackLock.
     * An Error from pause/flush is recorded (message + {@link #stopFatal}) and then
     * rethrown to the caller unchanged; the audio thread's finally still releases
     * everything and posts onStopped, which reports the fatal cleanup. The final
     * releaseOutput() pauses/flushes the same track again and may record the same
     * sentence; AudioCleanup.stopMessage() reports each sentence only once.
     */
    void stop(String reason) {
        synchronized (trackLock) {
            if (reason != null && stopReason == null) stopReason = reason;
            running = false;
            AudioTrack current = track;
            if (current == null) return;
            AudioCleanup.Failures stopFailures = new AudioCleanup.Failures(CLEANUP_LOG);
            try {
                AudioCleanup.pauseAndFlush(stopFailures, outputSteps(current));
            } finally {
                stopReason = AudioCleanup.append(stopReason, stopFailures.message());
                if (stopFailures.fatal()) stopFatal = true;
            }
        }
    }
}
