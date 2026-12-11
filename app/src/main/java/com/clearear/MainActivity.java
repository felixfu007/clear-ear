package com.clearear;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private TextView status;
    private Button toggle;
    private final float[] values = {0, 0, 6, 0};
    private final String[] keys = {"low", "mid", "high", "gain"};
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateStatus(intent.getStringExtra("message"));
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(32, 32, 32, 32);
        TextView title = new TextView(this);
        title.setText("Clear Ear");
        title.setTextSize(26);
        layout.addView(title);
        TextView warning = new TextView(this);
        warning.setText("請先戴好耳機，從最低音量開始。此應用程式不是醫療器材。");
        layout.addView(warning);
        status = new TextView(this);
        status.setPadding(0, 24, 0, 24);
        layout.addView(status);
        toggle = new Button(this);
        toggle.setOnClickListener(v -> {
            if (HearingService.running) {
                startService(new Intent(this, HearingService.class).setAction(HearingService.STOP));
            } else {
                startHearing();
            }
        });
        layout.addView(toggle);
        String[] labels = {"低音", "中音", "高音", "放大"};
        for (int i = 0; i < keys.length; i++) {
            final int index = i;
            values[i] = getPreferences(MODE_PRIVATE).getFloat(keys[i], values[i]);
            TextView label = new TextView(this);
            label.setPadding(0, 24, 0, 0);
            layout.addView(label);
            SeekBar slider = new SeekBar(this);
            int minimum = i == 3 ? 0 : -12;
            slider.setMax(i == 3 ? 18 : 24);
            slider.setProgress(Math.round(values[i]) - minimum);
            label.setText(labels[i] + "：" + Math.round(values[i]) + " dB");
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    values[index] = progress + minimum;
                    label.setText(labels[index] + "：" + Math.round(values[index]) + " dB");
                    if (fromUser) {
                        getPreferences(MODE_PRIVATE).edit().putFloat(keys[index], values[index]).apply();
                        if (HearingService.running) {
                            startService(settingsIntent().setAction(HearingService.CONFIGURE));
                        }
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
            });
            layout.addView(slider);
        }
        layout.setGravity(Gravity.TOP);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(HearingService.STATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
        updateStatus(HearingService.running ? "聽力輔助運作中" : "已停止");
    }

    @Override protected void onPause() {
        unregisterReceiver(receiver);
        super.onPause();
    }

    private Intent settingsIntent() {
        Intent intent = new Intent(this, HearingService.class);
        for (int i = 0; i < keys.length; i++) intent.putExtra(keys[i], values[i]);
        return intent;
    }

    private void startHearing() {
        AudioManager manager = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (HearingService.findHeadphones(manager) == null) {
            updateStatus("請先連接耳機");
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.POST_NOTIFICATIONS}, 1);
            } else {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            }
        } else {
            try {
                startForegroundService(settingsIntent());
                updateStatus("正在啟動…");
            } catch (RuntimeException e) {
                updateStatus("無法啟動音訊服務");
            }
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                                      int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED
                    && hasWindowFocus()) startHearing();
            else updateStatus("請授予麥克風權限，然後重新啟動");
        }
    }

    private void updateStatus(String message) {
        status.setText(message);
        toggle.setText(HearingService.running ? "停止" : "開始");
    }
}
