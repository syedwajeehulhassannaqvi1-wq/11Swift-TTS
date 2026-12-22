package com.wajeeh.swifttts;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;

/**
 * Raises the accessibility volume to maximum while a phone call rings or is active,
 * and puts it back to the earlier level when the call ends.
 */
final class CallVolumeWatcher {
    private static final int STREAM_ACCESSIBILITY = 10;
    private static boolean registered;
    private static Object listener;

    private CallVolumeWatcher() { }

    static boolean hasPermission(Context c) {
        try {
            return c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Safe to call many times, from any thread. */
    static void start(Context ctx) {
        final Context c = ctx.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() { startNow(c); }
        });
    }

    private static synchronized void startNow(Context c) {
        if (registered || !Prefs.callVolume(c) || !hasPermission(c)) return;
        try {
            TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return;
            if (Build.VERSION.SDK_INT >= 31) {
                CallCb31 cb = new CallCb31(c);
                tm.registerTelephonyCallback(c.getMainExecutor(), cb);
                listener = cb;
            } else {
                final Context app = c;
                PhoneStateListener l = new PhoneStateListener() {
                    @Override public void onCallStateChanged(int state, String number) {
                        onState(app, state);
                    }
                };
                tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE);
                listener = l;
            }
            registered = true;
            DebugLog.add("call volume watcher started");
            // If the app was killed during a call, put the volume back now.
            try {
                if (tm.getCallState() == TelephonyManager.CALL_STATE_IDLE) restore(c);
            } catch (Throwable ignored) { }
        } catch (Throwable t) {
            DebugLog.add("call volume watcher failed: " + t);
        }
    }

    static synchronized void stop(Context ctx) {
        Context c = ctx.getApplicationContext();
        try {
            if (registered && listener != null) {
                TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null) {
                    if (Build.VERSION.SDK_INT >= 31) {
                        tm.unregisterTelephonyCallback((TelephonyCallback) listener);
                    } else {
                        tm.listen((PhoneStateListener) listener, PhoneStateListener.LISTEN_NONE);
                    }
                }
            }
        } catch (Throwable t) {
            DebugLog.add("call volume watcher stop: " + t);
        }
        registered = false;
        listener = null;
        restore(c);
    }

    static synchronized void onState(Context ctx, int state) {
        Context c = ctx.getApplicationContext();
        if (!Prefs.callVolume(c)) return;
        if (state == TelephonyManager.CALL_STATE_RINGING || state == TelephonyManager.CALL_STATE_OFFHOOK) {
            raise(c);
        } else if (state == TelephonyManager.CALL_STATE_IDLE) {
            restore(c);
        }
    }

    private static int stream() {
        return Build.VERSION.SDK_INT >= 26 ? STREAM_ACCESSIBILITY : AudioManager.STREAM_MUSIC;
    }

    private static void raise(Context c) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int s = stream();
            int cur = am.getStreamVolume(s);
            if (Prefs.savedCallVolume(c) < 0) Prefs.setSavedCallVolume(c, cur);
            am.setStreamVolume(s, am.getStreamMaxVolume(s), 0);
            DebugLog.add("call: accessibility volume " + cur + " -> max");
        } catch (Throwable t) {
            DebugLog.add("raise volume failed: " + t);
        }
    }

    private static void restore(Context c) {
        try {
            int saved = Prefs.savedCallVolume(c);
            if (saved < 0) return;
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int s = stream();
                am.setStreamVolume(s, Math.min(saved, am.getStreamMaxVolume(s)), 0);
                DebugLog.add("call ended: accessibility volume back to " + saved);
            }
            Prefs.setSavedCallVolume(c, -1);
        } catch (Throwable t) {
            DebugLog.add("restore volume failed: " + t);
        }
    }
}
