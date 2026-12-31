package com.clearear;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int MIC_REQUEST = 1;
    // Keys live in ControlPreferences (shared with HearingService, backlog #16); ranges,
    // defaults and clamping live in the android-free ControlLimits (backlog #15).
    // onCreate does not call ControlPreferences.load because the conservative-mode
    // migration must run between reading gain and the flag (decision in
    // ControlLimits.migrateConservative); keep both paths in sync.
    private static final int EQ_MIN = ControlLimits.EQ_MIN, EQ_MAX = ControlLimits.EQ_MAX;
    private static final int GAIN_MIN = ControlLimits.GAIN_MIN, GAIN_MAX = ControlLimits.GAIN_MAX;
    private static final int GAIN_CONSERVATIVE_MAX = ControlLimits.GAIN_CONSERVATIVE_MAX;
    private static final String PREF_CONSERVATIVE = ControlPreferences.KEY_CONSERVATIVE;
    private static final String STATE_MIGRATED_FROM = "conservative_migrated_from";
    private static final int BALANCE_LIMIT = ControlLimits.BALANCE_LIMIT;
    private static final String PREF_BALANCE = ControlPreferences.KEY_BALANCE;
    private TextView status;
    private Button toggle;
    private Switch noiseSuppressionSwitch;
    private TextView noiseSuppressionStatus;
    private SharedPreferences preferences;
    private int low, mid, high, gain;
    private boolean noiseSuppressionTestEnabled;
    private boolean conservative;
    private int balance;
    /** Pre-migration gain shown by C-5; 0 once the first-upgrade note is dismissed. */
    private int migratedFromGain;
    private SeekBar lowSlider, midSlider, highSlider, gainSlider;
    private TextView gainLabel;
    private Switch conservativeSwitch;
    private TextView conservativeNote;
    private LinearLayout conservativeConfirm;
    private TextView conservativeConfirmPrompt;
    private SeekBar balanceSlider;
    private TextView balanceLabel;
    private boolean debugBuild;
    private boolean registered;
    private String localStatusOverride;
    private ScrollView scroll;
    /** First view below the card; its position shows how far the card moved the content. */
    private View belowToneCard;
    private LinearLayout toneCard;
    private TextView toneTitle, toneFirst, toneSecond, toneLast;
    private Button toneLower, toneRestore, toneDismiss;
    /** M2: stays below the card for as long as the gain is held at 0 dB. */
    private LinearLayout loweredStatus;
    private TextView loweredText;
    private Button loweredRestore;
    private boolean loweredShown;
    /** Focus the pressed "恢復" button held; moved to the result once the engine confirms. */
    private boolean restoreSpoken, restoreFocused;
    /** What the card shows now; null while hidden. */
    private SustainedToneCard.View toneShown;
    private long toneChangedAt;
    private boolean touching;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            localStatusOverride = null;
            refresh();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        debugBuild = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        preferences = ControlPreferences.open(this);
        low = ControlLimits.clampEq(readInt(ControlPreferences.KEY_LOW, ControlLimits.DEFAULT_LOW));
        mid = ControlLimits.clampEq(readInt(ControlPreferences.KEY_MID, ControlLimits.DEFAULT_MID));
        high = ControlLimits.clampEq(readInt(ControlPreferences.KEY_HIGH, ControlLimits.DEFAULT_HIGH));
        gain = ControlLimits.clampGain(readInt(ControlPreferences.KEY_GAIN, ControlLimits.DEFAULT_GAIN));
        loadConservativeMode(state);
        balance = ControlLimits.clampBalance(readInt(PREF_BALANCE, ControlLimits.DEFAULT_BALANCE));
        noiseSuppressionTestEnabled = debugBuild && readBoolean(
                ControlPreferences.KEY_NOISE_SUPPRESSION_TEST,
                ControlLimits.DEFAULT_NOISE_SUPPRESSION_TEST);
        updateControls();

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(24);
        content.setPadding(padding, dp(36), padding, padding);
        content.setBackgroundColor(Color.rgb(245, 248, 247));
        scroll.addView(content);
        setContentView(scroll);

        TextView title = text("Clear Ear", 30, Color.rgb(19, 51, 45));
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        content.addView(title);
        TextView subtitle = text("環境聲音放大實驗程式", 16, Color.rgb(70, 99, 91));
        subtitle.setPadding(0, dp(4), 0, dp(24));
        content.addView(subtitle);
        status = text("", 17, Color.rgb(19, 76, 63));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        if (debugBuild) addNoiseSuppressionTestControl(content);
        TextView beforeStart = text(SustainedToneCard.T1, 16, Color.rgb(35, 65, 57));
        content.addView(beforeStart, fullWidth(12));
        toggle = new Button(this);
        toggle.setAllCaps(false);
        toggle.setSingleLine(false);
        toggle.setMinHeight(dp(56));
        toggle.setOnClickListener(v -> {
            if (HearingService.stopping) return;
            if (HearingService.active) {
                startService(new Intent(this, HearingService.class).setAction(HearingService.ACTION_STOP));
            } else if (HearingService.starting) {
                startService(new Intent(this, HearingService.class).setAction(HearingService.ACTION_STOP));
            } else {
                HearingService.starting = true;
                HearingService.noiseSuppressionStatus = "";
                localStatusOverride = null;
                refresh();
                try {
                    requestNeededPermissions();
                } catch (IllegalStateException | SecurityException e) {
                    HearingService.starting = false;
                    localStatusOverride = "無法啟動服務，請確認麥克風權限並重試。";
                    refresh();
                }
            }
        });
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(-1, -2);
        buttonParams.setMargins(0, dp(12), 0, dp(20));
        content.addView(toggle, buttonParams);
        addToneCard(content);
        belowToneCard = text("音訊調整", 20, Color.rgb(19, 51, 45));
        content.addView(belowToneCard);
        addSlider(content, "低音", "low", EQ_MIN, EQ_MAX, low);
        addSlider(content, "中音", "mid", EQ_MIN, EQ_MAX, mid);
        addSlider(content, "高音", "high", EQ_MIN, EQ_MAX, high);
        addSlider(content, "放大", "gain", GAIN_MIN, gainMax(), gain);
        addConservativeModeControl(content);
        addBalanceControl(content);

        TextView warning = text("使用前先將手機媒體音量調低，再慢慢調整。"
                + "數位音量上限無法保證所有耳機的實際音壓安全。"
                + "藍牙可能有延遲；本程式不是醫療器材，也不能取代聽力檢查或助聽器。"
                + "聽到尖銳聲、突然變大聲或耳朵不舒服時，請立即取下耳機並停止收音。"
                + "請勿在駕駛、過馬路、睡眠或需要留意警報時依賴本程式。", 14,
                Color.rgb(83, 91, 87));
        warning.setPadding(0, dp(24), 0, 0);
        content.addView(warning);
        refresh();
    }

    private void addSlider(LinearLayout parent, String label, String key, int min, int max, int value) {
        TextView description = text("", 15, Color.rgb(35, 65, 57));
        description.setPadding(0, dp(14), 0, 0);
        description.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(description);
        SeekBar slider = new SeekBar(this);
        if ("gain".equals(key)) {
            gainSlider = slider;
            gainLabel = description;
        } else if ("low".equals(key)) {
            lowSlider = slider;
        } else if ("mid".equals(key)) {
            midSlider = slider;
        } else if ("high".equals(key)) {
            highSlider = slider;
        }
        slider.setMinimumHeight(dp(48));
        slider.setMax(max - min);
        slider.setProgress(Math.max(0, Math.min(max - min, value - min)));
        updateSliderLabel(description, slider, label, slider.getProgress() + min);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int db = progress + min;
                updateSliderLabel(description, bar, label, db);
                if (!fromUser) return;
                switch (key) {
                    case "low": low = db; break;
                    case "mid": mid = db; break;
                    case "high": high = db; break;
                    case "gain":
                        gain = db;
                        clearMigrationNote();
                        break;
                    default: throw new IllegalArgumentException("Unknown control: " + key);
                }
                preferences.edit().putInt(key, db).apply();
                updateControls();
                if ("gain".equals(key)) onGainChanged();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        parent.addView(slider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)));
    }

    /**
     * Spec §3.5: the first-upgrade note (C-5) stays until the user changes "放大";
     * restore the plain note without announcing it.
     */
    private void clearMigrationNote() {
        if (migratedFromGain > 0) {
            migratedFromGain = 0;
            setConservativeNote(conservativeStateNote(), false);
        }
    }

    /**
     * Shows the stored values again whenever the screen returns, so an old field can never
     * be published over a newer setting. Only reads: every field is set before its widget,
     * and the listeners ignore programmatic changes to the same value.
     */
    private void syncStoredControls() {
        low = ControlLimits.clampEq(readInt(ControlPreferences.KEY_LOW, ControlLimits.DEFAULT_LOW));
        mid = ControlLimits.clampEq(readInt(ControlPreferences.KEY_MID, ControlLimits.DEFAULT_MID));
        high = ControlLimits.clampEq(readInt(ControlPreferences.KEY_HIGH, ControlLimits.DEFAULT_HIGH));
        balance = ControlLimits.clampBalance(readInt(PREF_BALANCE, ControlLimits.DEFAULT_BALANCE));
        boolean storedConservative =
                readBoolean(PREF_CONSERVATIVE, ControlLimits.DEFAULT_CONSERVATIVE);
        int storedGain = ControlLimits.capGain(ControlLimits.clampGain(
                readInt(ControlPreferences.KEY_GAIN, ControlLimits.DEFAULT_GAIN)), storedConservative);
        boolean modeChanged = storedConservative != conservative;
        boolean gainChanged = storedGain != gain;
        conservative = storedConservative;
        gain = storedGain;
        noiseSuppressionTestEnabled = debugBuild && readBoolean(
                ControlPreferences.KEY_NOISE_SUPPRESSION_TEST,
                ControlLimits.DEFAULT_NOISE_SUPPRESSION_TEST);

        lowSlider.setProgress(low - EQ_MIN);
        midSlider.setProgress(mid - EQ_MIN);
        highSlider.setProgress(high - EQ_MIN);
        gainSlider.setMax(gainMax() - GAIN_MIN);
        gainSlider.setProgress(gain - GAIN_MIN);
        updateSliderLabel(gainLabel, gainSlider, "放大", gain); // the cap may differ too
        balanceSlider.setProgress(balance + BALANCE_LIMIT);
        conservativeSwitch.setChecked(conservative);
        if (noiseSuppressionSwitch != null) {
            noiseSuppressionSwitch.setChecked(noiseSuppressionTestEnabled);
        }
        if (gainChanged) clearMigrationNote();
        if (modeChanged) {
            migratedFromGain = 0;
            hideConservativeConfirm();
            setConservativeNote(conservativeStateNote(), false);
        }
    }

    private void updateControls() {
        HearingService.CONTROLS.set(new AudioProcessor.Controls(low, mid, high, gain,
                debugBuild && noiseSuppressionTestEnabled, conservative, balance));
    }

    private int gainMax() {
        return conservative ? GAIN_CONSERVATIVE_MAX : GAIN_MAX;
    }

    /**
     * Reads conservative mode. No stored key means this is the first launch since the
     * feature shipped: default on and lower an existing gain above +12 dB exactly once.
     * Afterwards the stored choice is respected, so a user who turned it off stays off.
     */
    private void loadConservativeMode(Bundle state) {
        // Decision lives in ControlLimits.migrateConservative (JVM-testable, backlog #15);
        // this method only reads and writes. The flag is read only when the key exists,
        // and the C-5 note is restored across configuration changes from the saved state.
        boolean hasKey = preferences.contains(PREF_CONSERVATIVE);
        boolean stored = hasKey
                && readBoolean(PREF_CONSERVATIVE, ControlLimits.DEFAULT_CONSERVATIVE);
        int restored = state != null ? state.getInt(STATE_MIGRATED_FROM, 0) : 0;
        ControlLimits.ConservativeMigration m =
                ControlLimits.migrateConservative(gain, hasKey, stored, restored);
        conservative = m.conservative;
        gain = m.gain;
        migratedFromGain = m.migratedFromGain;
        if (m.writeConservative || m.writeGain) {
            SharedPreferences.Editor editor = preferences.edit();
            if (m.writeConservative) editor.putBoolean(PREF_CONSERVATIVE, true);
            if (m.writeGain) editor.putInt(ControlPreferences.KEY_GAIN, gain);
            editor.apply();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt(STATE_MIGRATED_FROM, migratedFromGain);
    }

    private void addConservativeModeControl(LinearLayout parent) {
        conservativeSwitch = new Switch(this) {
            // Spec §3.4 equivalent: a click while on does not flip the switch; it only
            // opens the inline confirmation, so the cap never changes before confirming
            // and TalkBack never hears "off" followed by "on".
            @Override public void toggle() {
                if (isChecked()) {
                    showConservativeConfirm();
                } else {
                    super.toggle();
                }
            }
        };
        conservativeSwitch.setText("保守模式（放大上限 +12 dB）");
        conservativeSwitch.setMinHeight(dp(48));
        conservativeSwitch.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{Color.rgb(83, 91, 87), Color.rgb(35, 65, 57)}));
        conservativeSwitch.setTextSize(16);
        conservativeSwitch.setChecked(conservative);
        conservativeSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (checked == conservative) return;
            if (checked) {
                enableConservativeMode();
            } else {
                // Thumb drags call setChecked() directly and bypass toggle(); revert and
                // route them to the same inline confirmation.
                button.setChecked(true);
                showConservativeConfirm();
            }
        });
        LinearLayout.LayoutParams switchParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        switchParams.topMargin = dp(12);
        parent.addView(conservativeSwitch, switchParams);

        conservativeNote = text("", 14, Color.rgb(83, 91, 87));
        conservativeNote.setPadding(0, dp(4), 0, 0);
        parent.addView(conservativeNote);
        setConservativeNote(migratedFromGain > 0
                ? "保守模式預設開啟，已將「放大」從 +" + migratedFromGain + " dB 調降為 +12 dB。"
                : conservativeStateNote(), false);

        TextView limitNote = text("數位上限不代表耳機實際發出的音量。", 14, Color.rgb(83, 91, 87));
        limitNote.setPadding(0, dp(4), 0, 0);
        parent.addView(limitNote);

        conservativeConfirm = new LinearLayout(this);
        conservativeConfirm.setOrientation(LinearLayout.VERTICAL);
        conservativeConfirm.setPadding(0, dp(8), 0, 0);
        conservativeConfirm.setVisibility(View.GONE);
        conservativeConfirmPrompt = text("", 15, Color.rgb(35, 65, 57));
        conservativeConfirmPrompt.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        conservativeConfirm.addView(conservativeConfirmPrompt);
        Button keepOn = confirmButton("保持開啟");
        keepOn.setOnClickListener(v -> {
            boolean hadInputFocus = v.isFocused();
            hideConservativeConfirm();
            returnFocusToConservativeSwitch(hadInputFocus);
        });
        conservativeConfirm.addView(keepOn, confirmButtonParams());
        Button turnOff = confirmButton("關閉保守模式");
        turnOff.setOnClickListener(v -> {
            boolean hadInputFocus = v.isFocused();
            disableConservativeMode();
            returnFocusToConservativeSwitch(hadInputFocus);
        });
        conservativeConfirm.addView(turnOff, confirmButtonParams());
        parent.addView(conservativeConfirm);
    }

    /**
     * N4 buttons only: the pressed button is about to become GONE, so hand TalkBack
     * (and input focus, if the button held it before hiding) back to the switch.
     * The focus check is taken before hiding because a GONE view drops its focus.
     */
    // Focus held by a hidden N4 button would be lost; restore it to the switch per UX
    // acceptance deviation 5. Scoped to the N4 button path only.
    @SuppressLint("AccessibilityFocus")
    private void returnFocusToConservativeSwitch(boolean hadInputFocus) {
        conservativeSwitch.post(() -> {
            conservativeSwitch.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
            if (hadInputFocus) conservativeSwitch.requestFocus();
        });
    }

    private Button confirmButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setSingleLine(false);
        button.setMinHeight(dp(48));
        button.setMinWidth(dp(48));
        return button;
    }

    private LinearLayout.LayoutParams confirmButtonParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(8);
        return params;
    }

    /** Off -> on: no confirmation; lower gain first, publish it, then shrink the slider. */
    private void enableConservativeMode() {
        int old = gain;
        conservative = true;
        migratedFromGain = 0;
        gain = ControlLimits.capGain(gain, true);
        preferences.edit().putBoolean(PREF_CONSERVATIVE, true).putInt("gain", gain).apply();
        updateControls();
        // Only now touch the SeekBar: setMax(12) clamps progress through the
        // fromUser == false path, which never writes gain (spec §3.3 trap).
        gainSlider.setMax(GAIN_CONSERVATIVE_MAX - GAIN_MIN);
        gainSlider.setProgress(gain - GAIN_MIN);
        updateSliderLabel(gainLabel, gainSlider, "放大", gain);
        hideConservativeConfirm();
        setConservativeNote(old > GAIN_CONSERVATIVE_MAX
                ? "已將「放大」從 +" + old + " dB 調降為 +12 dB。"
                : conservativeStateNote(), true);
        if (gain != old) onGainChanged();
    }

    /** On -> off, reachable only from the N4 "關閉保守模式" button. Gain is unchanged. */
    private void disableConservativeMode() {
        conservative = false;
        migratedFromGain = 0;
        preferences.edit().putBoolean(PREF_CONSERVATIVE, false).apply();
        updateControls();
        gainSlider.setMax(GAIN_MAX - GAIN_MIN);
        updateSliderLabel(gainLabel, gainSlider, "放大", gain);
        conservativeSwitch.setChecked(false);
        hideConservativeConfirm();
        setConservativeNote(conservativeStateNote(), true);
    }

    private void showConservativeConfirm() {
        if (conservativeConfirm.getVisibility() == View.VISIBLE) return;
        conservativeConfirm.setVisibility(View.VISIBLE);
        // Text is set on every show so the polite live region announces C-7 once.
        conservativeConfirmPrompt.setText(
                "確定要關閉保守模式嗎？關閉後「放大」最多可調到 +18 dB；目前設定不會改變。");
    }

    private void hideConservativeConfirm() {
        if (conservativeConfirm == null) return;
        conservativeConfirm.setVisibility(View.GONE);
        conservativeConfirmPrompt.setText("");
    }

    private String conservativeStateNote() {
        return conservative
                ? "開啟中：「放大」最多 +12 dB。"
                : "已關閉：「放大」最多 +18 dB。請慢慢調整。";
    }

    /** N2 is a polite live region only for changes caused by the user toggling the mode. */
    private void setConservativeNote(String value, boolean announce) {
        conservativeNote.setAccessibilityLiveRegion(announce
                ? View.ACCESSIBILITY_LIVE_REGION_POLITE : View.ACCESSIBILITY_LIVE_REGION_NONE);
        if (!value.contentEquals(conservativeNote.getText())) conservativeNote.setText(value);
    }

    /**
     * Spec balance-and-safety §2: centred balance slider, L/C/R scale, notes (B-8, B-9,
     * referral line) and the "平衡置中" button. Attenuation only; the per-channel gain
     * and limiter live in AudioProcessor (audio-dsp).
     */
    private void addBalanceControl(LinearLayout parent) {
        balanceLabel = text("", 15, Color.rgb(35, 65, 57));
        balanceLabel.setPadding(0, dp(14), 0, 0);
        balanceLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(balanceLabel);

        balanceSlider = new SeekBar(this);
        balanceSlider.setMinimumHeight(dp(48));
        balanceSlider.setMax(2 * BALANCE_LIMIT);
        balanceSlider.setProgress(balance + BALANCE_LIMIT);
        updateBalanceLabel(balance);
        balanceSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int db = progress - BALANCE_LIMIT;
                updateBalanceLabel(db);
                if (fromUser) setBalance(db);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            // Spec §2.4: snap +-1 dB to centre only when a touch drag is released.
            // TalkBack and keyboard adjustments never reach this callback, so they can
            // still set +-1 dB exactly.
            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (Math.abs(balance) == 1) {
                    setBalance(0);
                    bar.setProgress(BALANCE_LIMIT);
                }
            }
        });
        parent.addView(balanceSlider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)));

        LinearLayout scale = new LinearLayout(this);
        scale.setOrientation(LinearLayout.HORIZONTAL);
        scale.addView(balanceScaleText("左", Gravity.START), balanceScaleParams());
        scale.addView(balanceScaleText("中", Gravity.CENTER_HORIZONTAL), balanceScaleParams());
        scale.addView(balanceScaleText("右", Gravity.END), balanceScaleParams());
        parent.addView(scale, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        addBalanceNote(parent, "依個人偏好調整左右兩側的音量。只會降低其中一側，不會額外放大。");
        addBalanceNote(parent, "部分耳機或手機開啟「單聲道音訊」時，左右平衡可能沒有作用。");
        // Referral line proposed by hearing-health-advisor, adopted by the lead
        // 2026-12-17; placed with the balance notes so the safety warning is unchanged.
        addBalanceNote(parent, "若經常覺得兩耳聽到的音量明顯不同，請諮詢耳鼻喉科醫師或聽力師。");

        Button center = confirmButton("平衡置中");
        center.setOnClickListener(v -> {
            if (balance == 0) return;
            setBalance(0);
            balanceSlider.setProgress(BALANCE_LIMIT);
            // Spec §2.6 (B-11): focus stays on the button, so the slider's new name is
            // not read; announce once. Revisit when targetSdk reaches 36.
            v.announceForAccessibility("左右平衡已置中");
        });
        parent.addView(center, confirmButtonParams());
    }

    /** Field, preference and CONTROLS are updated before any programmatic SeekBar change. */
    private void setBalance(int db) {
        balance = ControlLimits.clampBalance(db);
        preferences.edit().putInt(PREF_BALANCE, balance).apply();
        updateControls();
    }

    private void addBalanceNote(LinearLayout parent, String value) {
        TextView note = text(value, 14, Color.rgb(83, 91, 87));
        note.setPadding(0, dp(4), 0, 0);
        parent.addView(note);
    }

    private TextView balanceScaleText(String value, int gravity) {
        TextView view = text(value, 14, Color.rgb(35, 65, 57));
        view.setGravity(gravity);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private LinearLayout.LayoutParams balanceScaleParams() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    /** B-1..B-3 for the visible label, B-4..B-6 for the slider's contentDescription. */
    private void updateBalanceLabel(int db) {
        int n = Math.abs(db);
        String value;
        String accessible;
        if (db > 0) {
            value = "左右平衡  右側較大 " + n + " dB（左側降低 " + n + " dB）";
            accessible = "左右平衡，右側較大 " + n + " dB";
        } else if (db < 0) {
            value = "左右平衡  左側較大 " + n + " dB（右側降低 " + n + " dB）";
            accessible = "左右平衡，左側較大 " + n + " dB";
        } else {
            value = "左右平衡  置中";
            accessible = "左右平衡，置中";
        }
        if (!value.contentEquals(balanceLabel.getText())) balanceLabel.setText(value);
        if (balanceSlider.getContentDescription() == null
                || !accessible.contentEquals(balanceSlider.getContentDescription())) {
            balanceSlider.setContentDescription(accessible);
        }
    }

    private void addNoiseSuppressionTestControl(LinearLayout parent) {
        TextView heading = text("內部測試（僅 Debug）", 18, Color.rgb(19, 51, 45));
        heading.setPadding(0, dp(8), 0, 0);
        parent.addView(heading);

        noiseSuppressionSwitch = new Switch(this);
        noiseSuppressionSwitch.setText("NoiseSuppressor（僅內部測試）");
        noiseSuppressionSwitch.setMinHeight(dp(48));
        // Spec #11 R3: enabled #234139, disabled #535B57 (both readable on #F5F8F7).
        noiseSuppressionSwitch.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{Color.rgb(83, 91, 87), Color.rgb(35, 65, 57)}));
        noiseSuppressionSwitch.setTextSize(16);
        noiseSuppressionSwitch.setChecked(noiseSuppressionTestEnabled);
        noiseSuppressionSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (checked == noiseSuppressionTestEnabled) return;
            if (HearingService.starting || HearingService.active || HearingService.stopping) {
                button.setChecked(noiseSuppressionTestEnabled);
                refreshNoiseSuppressionStatus();
                return;
            }
            noiseSuppressionTestEnabled = checked;
            preferences.edit().putBoolean("noise_suppression_test", checked).apply();
            HearingService.noiseSuppressionStatus = "";
            updateControls();
            refreshNoiseSuppressionStatus();
        });
        parent.addView(noiseSuppressionSwitch, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView explanation = text("手機系統可能已自行處理噪音；關閉此開關不代表完全沒有降噪。",
                14, Color.rgb(83, 91, 87));
        explanation.setPadding(0, dp(4), 0, 0);
        parent.addView(explanation);

        noiseSuppressionStatus = text("", 15, Color.rgb(35, 65, 57));
        // Spec #11 R1-4: the main status is the only live region; this field stays
        // focusable for TalkBack browsing but is not announced on its own.
        noiseSuppressionStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        noiseSuppressionStatus.setPadding(0, dp(4), 0, dp(8));
        parent.addView(noiseSuppressionStatus);
        refreshNoiseSuppressionStatus();
    }

    private void refreshNoiseSuppressionStatus() {
        if (noiseSuppressionStatus == null) return;
        String message = HearingService.noiseSuppressionStatus;
        if (message.isEmpty()) {
            message = HearingService.stopping
                    ? "正在停止；停止完成後才能變更。"
                    : HearingService.starting
                    ? (HearingService.status.equals("正在確認耳機及麥克風…")
                    ? "正在確認耳機及麥克風；停止服務後才能變更。"
                    : "正在啟動收音；停止服務後才能變更。")
                    : HearingService.active
                    ? "收音中；停止服務後才能變更。"
                    : (noiseSuppressionTestEnabled
                    ? "開啟。下次啟動收音時套用。"
                    : "關閉。下次啟動收音時套用。");
        }
        if (!message.contentEquals(noiseSuppressionStatus.getText())) {
            noiseSuppressionStatus.setText(message);
        }
        if (noiseSuppressionSwitch != null) {
            noiseSuppressionSwitch.setEnabled(!HearingService.starting
                    && !HearingService.active && !HearingService.stopping);
        }
    }

    private int readInt(String key, int fallback) {
        return ControlPreferences.readInt(preferences, key, fallback);
    }

    private boolean readBoolean(String key, boolean fallback) {
        return ControlPreferences.readBoolean(preferences, key, fallback);
    }

    /** howl-notice-spec §2, §8: hidden until HearingService.TONE_CARD has something to show. */
    private void addToneCard(LinearLayout parent) {
        toneCard = new LinearLayout(this);
        toneCard.setOrientation(LinearLayout.VERTICAL);
        toneCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(Color.rgb(245, 248, 247));
        frame.setStroke(dp(2), Color.rgb(35, 65, 57));
        frame.setCornerRadius(dp(8));
        toneCard.setBackground(frame);
        toneCard.setVisibility(View.GONE);

        toneTitle = text(SustainedToneCard.T2, 18, Color.rgb(19, 51, 45));
        toneTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        toneCard.addView(toneTitle);
        toneFirst = addToneText();
        toneSecond = addToneText();
        toneLast = addToneText();
        toneLast.setText(SustainedToneCard.T10);

        Button stop = confirmButton(SustainedToneCard.T5);
        stop.setMinHeight(dp(56));
        stop.setOnClickListener(v -> {
            if (!toneTapSettled() || !HearingService.active || HearingService.stopping) return;
            boolean spoken = v.isAccessibilityFocused(), focused = v.isFocused();
            // Only ever stops: unlike the main button it can never start a run.
            startService(new Intent(this, HearingService.class).setAction(HearingService.ACTION_STOP));
            moveFocus(toggle, spoken, focused);
        });
        toneCard.addView(stop, fullWidth(12));

        toneLower = confirmButton("");
        toneLower.setOnClickListener(v -> {
            if (!toneTapAllowed() || toneShown.kind != SustainedToneCard.Kind.TONE) return;
            boolean spoken = v.isAccessibilityFocused(), focused = v.isFocused();
            if (!lowerGain()) return;
            moveFocus(toneFirst, spoken, false);
            if (focused) toneDismiss.requestFocus();
        });
        toneCard.addView(toneLower, fullWidth(8));

        toneRestore = confirmButton("");
        toneRestore.setOnClickListener(v -> {
            if (toneTapAllowed()) restoreGain(v);
        });
        toneCard.addView(toneRestore, fullWidth(8));

        toneDismiss = confirmButton(SustainedToneCard.T7);
        toneDismiss.setContentDescription(SustainedToneCard.T7A);
        toneDismiss.setOnClickListener(v -> {
            if (!toneTapAllowed()) return;
            boolean spoken = v.isAccessibilityFocused(), focused = v.isFocused();
            HearingService.TONE_CARD.dismiss();
            refreshToneCard();
            moveFocus(toggle, spoken, focused);
        });
        toneCard.addView(toneDismiss, fullWidth(8));

        LinearLayout.LayoutParams params = fullWidth(0);
        params.bottomMargin = dp(20);
        parent.addView(toneCard, params);

        loweredStatus = new LinearLayout(this);
        loweredStatus.setOrientation(LinearLayout.VERTICAL);
        loweredStatus.setVisibility(View.GONE);
        loweredText = text("", 16, Color.rgb(35, 65, 57));
        loweredText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        loweredStatus.addView(loweredText);
        loweredRestore = confirmButton("");
        loweredRestore.setOnClickListener(v -> {
            if (toneTapSettled()) restoreGain(v);
        });
        loweredStatus.addView(loweredRestore, fullWidth(8));
        LinearLayout.LayoutParams statusParams = fullWidth(0);
        statusParams.bottomMargin = dp(20);
        parent.addView(loweredStatus, statusParams);
    }

    /**
     * M2 "恢復到 +n dB": makes the sound louder, so only on a press, and only if the button
     * shows the setting that the engine will return to.
     */
    private void restoreGain(View pressed) {
        if (HearingService.CONTROLS.get().gainDb != gain) {
            syncStoredControls();
            refreshToneCard();
            return;
        }
        restoreSpoken = pressed.isAccessibilityFocused();
        restoreFocused = pressed.isFocused();
        HearingService.TONE_CARD.requestRestore(gain);
    }

    /** Texts with the current setting; also while a finger is dragging "放大". */
    private void updateLoweredTexts() {
        setIfChanged(loweredText, SustainedToneCard.loweredStatus(gain));
        String restore = SustainedToneCard.restoreButton(gain);
        if (restore == null) return; // hidden by refreshToneCard
        setIfChanged(toneRestore, restore);
        setIfChanged(loweredRestore, restore);
    }

    /** Never a live region: TalkBack speech would cover the surroundings (spec §8.1). */
    private TextView addToneText() {
        TextView view = text("", 16, Color.rgb(35, 65, 57));
        view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        toneCard.addView(view, fullWidth(8));
        return view;
    }

    private LinearLayout.LayoutParams fullWidth(int topMarginDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(topMarginDp);
        return params;
    }

    /** Not for "停止收音": also ignores taps on a card the service has already replaced. */
    private boolean toneTapAllowed() {
        return toneTapSettled() && toneShown != null
                && toneShown == HearingService.TONE_CARD.current();
    }

    /** Ignores taps right after the card appeared or its buttons moved (spec §8.2). */
    private boolean toneTapSettled() {
        return SystemClock.uptimeMillis() - toneChangedAt >= SustainedToneCard.TAP_GUARD_MS;
    }

    /**
     * "調低放大": same effect as the user dragging "放大" down, so it is stored. Field,
     * preference and CONTROLS change before the SeekBar, whose fromUser == false path
     * never stores anything.
     */
    private boolean lowerGain() {
        if (HearingService.TONE_CARD.isAutoLowered()) return false;
        int old = SustainedToneCard.gainInEffect(gain, HearingService.CONTROLS.get().gainDb);
        int lowered = SustainedToneCard.loweredGain(old);
        if (lowered >= old) {
            syncStoredControls(); // the button was out of date
            refreshToneCard();
            return false;
        }
        gain = lowered;
        clearMigrationNote();
        preferences.edit().putInt(ControlPreferences.KEY_GAIN, gain).apply();
        updateControls();
        gainSlider.setProgress(gain - GAIN_MIN);
        updateSliderLabel(gainLabel, gainSlider, "放大", gain);
        HearingService.TONE_CARD.onLowered(old, gain);
        refreshToneCard();
        return true;
    }

    /** The user changed "放大" with the slider or conservative mode. */
    private void onGainChanged() {
        HearingService.TONE_CARD.onGainChanged();
        if (loweredShown) updateLoweredTexts();
        refreshToneCard();
    }

    /**
     * After a card button was pressed: moves TalkBack and input focus only if the button
     * held them. The caller reads both beforehand, because a hidden view loses its focus.
     */
    @SuppressLint("AccessibilityFocus")
    private void moveFocus(View target, boolean accessibilityFocus, boolean inputFocus) {
        target.post(() -> {
            if (accessibilityFocus) {
                target.performAccessibilityAction(
                        AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
            }
            if (inputFocus) target.requestFocus();
        });
    }

    /** Shows the service's state. Waits while a finger is down so that nothing moves under it. */
    private void refreshToneCard() {
        if (touching) return;
        SustainedToneCard.View next = HearingService.TONE_CARD.current();
        boolean lowered = HearingService.TONE_CARD.isAutoLowered();
        if (next == null && toneShown == null && !lowered && !loweredShown) return;
        keepScrollPosition();
        boolean changed = next != toneShown;
        if (changed || lowered != loweredShown) toneChangedAt = SystemClock.uptimeMillis();
        toneShown = next;
        loweredShown = lowered;
        if (!lowered && (next == null || next.kind != SustainedToneCard.Kind.RESTORED)) {
            restoreSpoken = false; // stopped before the engine confirmed
            restoreFocused = false;
        }
        boolean autoCard = next != null && next.kind == SustainedToneCard.Kind.AUTO_LOWERED;
        boolean canRestore = lowered && SustainedToneCard.restoreButton(gain) != null;
        updateLoweredTexts();
        // One restore button at a time: in the card while it is open, else below it.
        toneRestore.setVisibility(autoCard && canRestore ? View.VISIBLE : View.GONE);
        loweredRestore.setVisibility(!autoCard && canRestore ? View.VISIBLE : View.GONE);
        loweredStatus.setVisibility(lowered ? View.VISIBLE : View.GONE);
        if (next == null) {
            toneCard.setVisibility(View.GONE);
            return;
        }
        int audible = HearingService.TONE_CARD.audibleGain(gain);
        showText(toneTitle, SustainedToneCard.title(next));
        setIfChanged(toneFirst, SustainedToneCard.firstText(next, gain));
        showText(toneSecond, SustainedToneCard.secondText(next, audible));
        toneLast.setVisibility(next.last ? View.VISIBLE : View.GONE);
        String lower = SustainedToneCard.lowerButton(next, audible);
        if (lower != null) setIfChanged(toneLower, lower);
        toneLower.setVisibility(lower != null ? View.VISIBLE : View.GONE);
        toneCard.setVisibility(View.VISIBLE);
        if (changed && next.kind == SustainedToneCard.Kind.RESTORED) {
            // The result of the user's own press, read once like T-8.
            moveFocus(toneFirst, restoreSpoken, false);
            if (restoreFocused) toneDismiss.requestFocus();
            restoreSpoken = false;
            restoreFocused = false;
        }
    }

    private static void showText(TextView view, String value) {
        if (value != null) setIfChanged(view, value);
        view.setVisibility(value != null ? View.VISIBLE : View.GONE);
    }

    private static void setIfChanged(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    /** If the card lies entirely above the visible part, what the user reads must not move. */
    private void keepScrollPosition() {
        int oldTop = belowToneCard.getTop();
        int oldScroll = scroll.getScrollY();
        if (!scroll.isLaidOut() || oldTop > oldScroll) return;
        scroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                int moved = belowToneCard.getTop() - oldTop;
                // Absolute: hiding may already have clamped the scroll position.
                if (moved != 0) scroll.scrollTo(0, oldScroll + moved);
                return true;
            }
        });
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) touching = true;
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false;
            // Posted, so the click of this touch is delivered before anything moves.
            scroll.post(this::refreshToneCard);
        }
        return handled;
    }

    private void startHearing() {
        if (!HearingService.starting) return;
        try {
            startForegroundService(new Intent(this, HearingService.class));
        } catch (IllegalStateException | SecurityException e) {
            HearingService.starting = false;
            localStatusOverride = "無法啟動服務，請確認麥克風權限並重試。";
            refresh();
        }
    }

    private void requestNeededPermissions() {
        boolean micNeeded = checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED;
        boolean notificationsNeeded = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !readBoolean("asked_notifications", false);
        if (notificationsNeeded) {
            preferences.edit().putBoolean("asked_notifications", true).apply();
            if (micNeeded) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.POST_NOTIFICATIONS}, MIC_REQUEST);
            } else {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, MIC_REQUEST);
            }
        } else if (micNeeded) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_REQUEST);
        } else {
            startHearing();
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == MIC_REQUEST) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                if (HearingService.starting) startHearing();
            } else if (HearingService.starting) {
                HearingService.starting = false;
                localStatusOverride = "需要麥克風權限才能收音。";
                refresh();
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(HearingService.ACTION_STATE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        // API 26–32 has no non-exported flag; the receiver only triggers local refresh.
        else registerReceiver(receiver, filter);
        registered = true;
        syncStoredControls();
        refresh();
    }

    @Override protected void onStop() {
        touching = false;
        // Spec §3.4: leaving the screen dismisses N4, equivalent to "保持開啟".
        hideConservativeConfirm();
        if (registered) {
            unregisterReceiver(receiver);
            registered = false;
        }
        super.onStop();
    }

    private void refresh() {
        String currentStatus = HearingService.status;
        if (localStatusOverride != null
                && !HearingService.starting && !HearingService.active && !HearingService.stopping) {
            currentStatus = localStatusOverride;
        } else if (HearingService.starting && !HearingService.active
                && !currentStatus.equals("正在確認耳機及麥克風…")) {
            currentStatus = "正在啟動收音…";
        }
        setStatusText(currentStatus);
        String buttonText = HearingService.stopping
                ? "正在停止…" : HearingService.active || HearingService.starting
                ? "停止收音" : "開始收音";
        if (!buttonText.contentEquals(toggle.getText())) toggle.setText(buttonText);
        toggle.setEnabled(!HearingService.stopping);
        refreshNoiseSuppressionStatus();
        refreshToneCard();
    }

    private void setStatusText(String value) {
        if (!value.contentEquals(status.getText())) status.setText(value);
    }

    private void updateSliderLabel(TextView description, SeekBar slider, String label, int db) {
        String formatted = (db > 0 ? "+" : "") + db + " dB";
        String value = label + "  " + formatted;
        String accessible = value;
        if (slider == gainSlider) {
            // G-1 / G-2: show the current cap next to the value.
            String cap = "+" + gainMax() + " dB";
            value = label + "  " + formatted + "（上限 " + cap + "）";
            accessible = label + " " + formatted + "，上限 " + cap;
        }
        if (!value.contentEquals(description.getText())) description.setText(value);
        if (slider.getContentDescription() == null
                || !accessible.contentEquals(slider.getContentDescription())) {
            slider.setContentDescription(accessible);
        }
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.START);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
