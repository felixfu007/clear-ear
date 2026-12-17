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
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int MIC_REQUEST = 1;
    private static final int EQ_MIN = -12, EQ_MAX = 12;
    private static final int GAIN_MIN = 0, GAIN_MAX = 18;
    private TextView status;
    private Button toggle;
    private Switch noiseSuppressionSwitch;
    private TextView noiseSuppressionStatus;
    private SharedPreferences preferences;
    private int low, mid, high, gain;
    private boolean noiseSuppressionTestEnabled;
    private boolean debugBuild;
    private boolean registered;
    private String localStatusOverride;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            localStatusOverride = null;
            refresh();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        debugBuild = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        preferences = getSharedPreferences("controls", MODE_PRIVATE);
        low = clamp(preferences.getInt("low", 0), EQ_MIN, EQ_MAX);
        mid = clamp(preferences.getInt("mid", 0), EQ_MIN, EQ_MAX);
        high = clamp(preferences.getInt("high", 4), EQ_MIN, EQ_MAX);
        gain = clamp(preferences.getInt("gain", 0), GAIN_MIN, GAIN_MAX);
        noiseSuppressionTestEnabled = debugBuild
                && preferences.getBoolean("noise_suppression_test", false);
        updateControls();

        ScrollView scroll = new ScrollView(this);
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
        TextView subtitle = text("讓身邊的聲音更清晰", 16, Color.rgb(70, 99, 91));
        subtitle.setPadding(0, dp(4), 0, dp(24));
        content.addView(subtitle);
        status = text("", 17, Color.rgb(19, 76, 63));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        if (debugBuild) addNoiseSuppressionTestControl(content);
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
        content.addView(text("音訊調整", 20, Color.rgb(19, 51, 45)));
        addSlider(content, "低音", "low", EQ_MIN, EQ_MAX, low);
        addSlider(content, "中音", "mid", EQ_MIN, EQ_MAX, mid);
        addSlider(content, "高音", "high", EQ_MIN, EQ_MAX, high);
        addSlider(content, "放大", "gain", GAIN_MIN, GAIN_MAX, gain);

        TextView warning = text("使用前先將手機媒體音量調低，再慢慢調整。"
                + "數位音量上限無法保證所有耳機的實際音壓安全。"
                + "藍牙可能有延遲；本程式不是醫療器材，也不能取代聽力檢查或助聽器。", 14,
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
                    case "gain": gain = db; break;
                    default: throw new IllegalArgumentException("Unknown control: " + key);
                }
                preferences.edit().putInt(key, db).apply();
                updateControls();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        parent.addView(slider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)));
    }

    private void updateControls() {
        HearingService.CONTROLS.set(new AudioProcessor.Controls(low, mid, high, gain,
                debugBuild && noiseSuppressionTestEnabled));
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

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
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
                && !preferences.getBoolean("asked_notifications", false);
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
        refresh();
    }

    @Override protected void onStop() {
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
    }

    private void setStatusText(String value) {
        if (!value.contentEquals(status.getText())) status.setText(value);
    }

    private void updateSliderLabel(TextView description, SeekBar slider, String label, int db) {
        String value = label + "  " + (db > 0 ? "+" : "") + db + " dB";
        if (!value.contentEquals(description.getText())) description.setText(value);
        if (slider.getContentDescription() == null
                || !value.contentEquals(slider.getContentDescription())) {
            slider.setContentDescription(value);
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
