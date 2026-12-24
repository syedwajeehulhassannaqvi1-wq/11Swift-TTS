package com.wajeeh.swifttts;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

/** "More options" window: Save logs checkbox, Share log, Delete all logs, phone TTS settings, Accessibility settings, app settings. Back closes it. */
public class MoreOptionsActivity extends Activity {

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void openSystemTtsSettings() {
        try {
            startActivity(new Intent("com.android.settings.TTS_SETTINGS"));
        } catch (Throwable e1) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Throwable e2) {
                toast("Open Settings and search for text-to-speech.");
            }
        }
    }

    private void openAccessibilitySettings() {
        toast("Find Swift TTS in the list and turn it on. If the phone says the setting is restricted, "
                + "open app settings, tap the three dots and choose Allow restricted settings.");
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable e) {
            toast("Open Settings, Accessibility, and turn on Swift TTS.");
        }
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable e) {
            toast("Open Settings, Apps, Swift TTS.");
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("More options");
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);

        CheckBox logBox = new CheckBox(this);
        logBox.setText("Save logs (turn off to stop recording logs)");
        logBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        logBox.setChecked(Prefs.logsEnabled(this));
        logBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setLogsEnabled(MoreOptionsActivity.this, on);
                if (!on) DebugLog.add("logs switched off");
                DebugLog.setEnabled(on);
                if (on) DebugLog.add("logs switched on");
                toast(on ? "Logs are on." : "Logs are off. Nothing new will be recorded.");
            }
        });
        root.addView(logBox);

        Button share = new Button(this);
        share.setAllCaps(false);
        share.setText("Share log");
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { LogShare.share(MoreOptionsActivity.this); }
        });
        root.addView(share);

        Button del = new Button(this);
        del.setAllCaps(false);
        del.setText("Delete all logs");
        del.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int n = DebugLog.clear();
                toast(n == 0 ? "There were no logs to delete." : "All logs deleted (" + n + " lines).");
            }
        });
        root.addView(del);

        Button tts = new Button(this);
        tts.setAllCaps(false);
        tts.setText("Open phone text-to-speech settings");
        tts.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSystemTtsSettings(); }
        });
        root.addView(tts);

        Button acc = new Button(this);
        acc.setAllCaps(false);
        acc.setText("Turn on Swift TTS in Accessibility settings");
        acc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openAccessibilitySettings(); }
        });
        root.addView(acc);

        Button app = new Button(this);
        app.setAllCaps(false);
        app.setText("Open app settings (autostart and background)");
        app.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openAppSettings(); }
        });
        root.addView(app);
        setContentView(sv);
    }
}
