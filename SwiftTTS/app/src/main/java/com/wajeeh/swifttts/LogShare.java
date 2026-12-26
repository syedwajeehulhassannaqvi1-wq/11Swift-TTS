package com.wajeeh.swifttts;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

/** Builds and shares the log text (same text as before; moved here so the "More options" window can use it). */
final class LogShare {
    private LogShare() { }

    static void share(Context c) {
        // The header must say the same as the "Save logs" check box: take it from the saved choice and put the
        // recorder in step with it (the header used to read only the recorder, which could be out of step).
        boolean logsOn = Prefs.logsEnabled(c);
        DebugLog.setEnabled(logsOn);
        StringBuilder sb = new StringBuilder();
        sb.append("Swift TTS log, version ").append(versionText(c)).append("\n");
        sb.append("Developer: syed wajeeh ul hassan naqvi, WhatsApp +923116674054\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(", Android ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Notifications: ").append(notifGranted(c) ? "allowed" : "not allowed")
                .append(", battery unrestricted: ").append(batteryOk(c))
                .append(", keep-alive: ").append(Prefs.keepAlive(c))
                .append(", phone state: ").append(CallVolumeWatcher.hasPermission(c))
                .append(", call volume: ").append(Prefs.callVolume(c))
                .append(", accessibility service: ").append(accessibilityOn(c)).append('\n');
        for (Lang l : Lang.EVERY) {
            if (!l.core && !Prefs.langShown(c, l)) continue;
            String eng = Prefs.engine(c, l);
            String vo = Prefs.voice(c, l);
            sb.append(l.name).append(": engine=").append(eng.isEmpty() ? "(not set - disabled)" : eng)
                    .append(" voice=").append(vo.isEmpty() ? (eng.isEmpty() ? "(none)" : "(engine default voice for " + l.name + ")") : vo)
                    .append(" speed=").append(Prefs.rate(c, l))
                    .append(" pitch=").append(Prefs.pitch(c, l))
                    .append(" volume=").append(Prefs.volume(c, l)).append('\n');
        }
        sb.append("Urdu/Arabic reading fix: ").append(Prefs.urArFix(c) ? "on" : "off")
                .append(", undecided words read as ").append(Prefs.urArMode(c)).append("\n");
        sb.append("Continue reading: ").append(Prefs.resumeOn(c) ? "on" : "off")
                .append(", ").append(Prefs.resumeMinutes(c)).append(" minutes\n");
        sb.append("Auto start: ").append(Prefs.autoStartOn(c) ? "on" : "off")
                .append(", after ").append(Prefs.autoStartCount(c)).append(" touches\n");
        sb.append("Speech speed boost: x").append(Prefs.SPEED_BOOST).append("\n");
        sb.append("Sound bells:");
        for (int k = 0; k < SoundDetector.COUNT; k++) {
            sb.append(' ').append(SoundDetector.TITLES[k]).append('=')
                    .append(Prefs.soundOn(c, k) ? "on(bell " + (Prefs.soundBell(c, k) + 1) + ")" : "off");
        }
        sb.append("\n");
        sb.append("Logs: ").append(logsOn ? "on" : "off (recording stopped; the lines below were recorded earlier)").append("\n");
        sb.append("Audio output: ").append(Audio.OUT_RATE).append(" Hz, mono, 16-bit (every engine is converted to this)\n");
        sb.append("--- events ---\n").append(DebugLog.dump());
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, sb.toString());
        c.startActivity(Intent.createChooser(send, "Share log"));
    }

    private static boolean notifGranted(Context c) {
        if (Build.VERSION.SDK_INT < 33) return true;
        try {
            return c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean batteryOk(Context c) {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean accessibilityOn(Context c) {
        try {
            String enabled = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null || enabled.isEmpty()) return false;
            ComponentName me = new ComponentName(c, KeepAccessibilityService.class);
            for (String part : enabled.split(":")) {
                ComponentName cn = ComponentName.unflattenFromString(part);
                if (cn != null && cn.equals(me)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static String versionText(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (build " + code + ")";
        } catch (Throwable t) {
            return "unknown";
        }
    }
}
