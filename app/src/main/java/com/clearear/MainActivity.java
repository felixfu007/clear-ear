package com.clearear;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int MIC_REQUEST = 1;
    private TextView status;
    private Button toggle;
    private SharedPreferences preferences;
    private int low, mid, high, gain;
    private boolean registered;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("controls", MODE_PRIVATE);
        low = preferences.getInt("low", 0);
        mid = preferences.getInt("mid", 0);
        high = preferences.getInt("high", 4);
        gain = preferences.getInt("gain", 0);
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
        content.addView(status);
        toggle = new Button(this);
        toggle.setAllCaps(false);
        toggle.setOnClickListener(v -> {
            if (HearingService.active) {
                startService(new Intent(this, HearingService.class).setAction(HearingService.ACTION_STOP));
            } else {
                requestNeededPermissions();
            }
        });
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(-1, dp(56));
        buttonParams.setMargins(0, dp(12), 0, dp(20));
        content.addView(toggle, buttonParams);
        content.addView(text("音訊調整", 20, Color.rgb(19, 51, 45)));
        addSlider(content, "低音", "low", -12, 12, low);
        addSlider(content, "中音", "mid", -12, 12, mid);
        addSlider(content, "高音", "high", -12, 12, high);
        addSlider(content, "放大", "gain", 0, 18, gain);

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
        parent.addView(description);
        SeekBar slider = new SeekBar(this);
        slider.setMax(max - min);
        slider.setProgress(Math.max(0, Math.min(max - min, value - min)));
        description.setText(label + "  " + (slider.getProgress() + min) + " dB");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int db = progress + min;
                description.setText(label + "  " + (db > 0 ? "+" : "") + db + " dB");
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
        parent.addView(slider);
    }

    private void updateControls() {
        HearingService.CONTROLS.set(new AudioProcessor.Controls(low, mid, high, gain));
    }

    private void startHearing() {
        try {
            startForegroundService(new Intent(this, HearingService.class));
        } catch (IllegalStateException | SecurityException e) {
            status.setText("無法啟動服務，請確認麥克風權限並重試。");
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
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startHearing();
            else status.setText("需要麥克風權限才能收音。");
        }
    }

    @Override protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(HearingService.ACTION_STATE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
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
        status.setText(HearingService.status);
        toggle.setText(HearingService.active ? "停止收音" : "開始收音");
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
