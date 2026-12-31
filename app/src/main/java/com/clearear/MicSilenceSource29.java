package com.clearear;

import android.annotation.TargetApi;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import java.util.List;

/**
 * API 29+ side of {@link MicSilenceGuard}. Kept in its own class so that API 26-28
 * devices never load or verify code that references the API 29 methods; instantiate it
 * only behind an SDK_INT check.
 */
@TargetApi(29)
final class MicSilenceSource29 implements MicSilenceGuard.Source {
    private final AudioRecord recorder;
    private AudioManager.AudioRecordingCallback callback;

    MicSilenceSource29(AudioRecord recorder) {
        this.recorder = recorder;
    }

    /**
     * The callback registered on an AudioRecord concerns that AudioRecord only. The direct
     * executor runs it on the platform's own callback thread, so a busy main thread cannot
     * delay the stop.
     */
    @Override public void register(MicSilenceGuard.Observer observer) {
        AudioManager.AudioRecordingCallback created = new AudioManager.AudioRecordingCallback() {
            @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                if (configs == null) return;
                for (AudioRecordingConfiguration config : configs) observer.onState(stateOf(config));
            }
        };
        recorder.registerAudioRecordingCallback(Runnable::run, created);
        callback = created;
    }

    @Override public void unregister() {
        recorder.unregisterAudioRecordingCallback(callback);
    }

    @Override public MicSilenceGuard.State query() {
        return stateOf(recorder.getActiveRecordingConfiguration());
    }

    private static MicSilenceGuard.State stateOf(AudioRecordingConfiguration config) {
        if (config == null) return MicSilenceGuard.State.UNKNOWN;
        return config.isClientSilenced()
                ? MicSilenceGuard.State.SILENCED : MicSilenceGuard.State.ACTIVE;
    }
}
