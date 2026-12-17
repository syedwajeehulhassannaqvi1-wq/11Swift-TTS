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
 * Raises the accessibility volume and all other sound volumes (call, ring, media, notification, system, alarm) to 100 percent while a phone call rings or is active,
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

    /** Every sound stream that gets raised to 100 percent during a call. */
    private static int[] streams() {
        if (Build.VERSION.SDK_INT >= 26) {
            return new int[] {
                STREAM_ACCESSIBILITY,
                AudioManager.STREAM_VOICE_CALL,
                AudioManager.STREAM_RING,
                AudioManager.STREAM_MUSIC,
                AudioManager.STREAM_NOTIFICATION,
                AudioManager.STREAM_SYSTEM,
                AudioManager.STREAM_ALARM
            };
        }
        return new int[] {
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_VOICE_CALL,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_SYSTEM,
            AudioManager.STREAM_ALARM
        };
    }

    private static void raise(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        // Only remember the levels once, so a ringing call followed by an answered call does not overwrite them.
        boolean firstTime = Prefs.savedCallVolumes(c).length() == 0;
        StringBuilder saved = new StringBuilder();
        for (int s : streams()) {
            try {
                int cur = am.getStreamVolume(s);
                int max = am.getStreamMaxVolume(s);
                if (saved.length() > 0) saved.append(',');
                saved.append(s).append(':').append(cur);
                am.setStreamVolume(s, max, 0);
                DebugLog.add("call: stream " + s + " volume " + cur + " -> max " + max);
            } catch (Throwable t) {
                DebugLog.add("raise stream " + s + " failed: " + t);
            }
        }
        if (firstTime) Prefs.setSavedCallVolumes(c, saved.toString());
    }

    private static void restore(Context c) {
        try {
            String saved = Prefs.savedCallVolumes(c);
            if (saved.length() == 0) return;
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                for (String part : saved.split(",")) {
                    try {
                        String[] kv = part.split(":");
                        int s = Integer.parseInt(kv[0]);
                        int v = Integer.parseInt(kv[1]);
                        am.setStreamVolume(s, Math.min(v, am.getStreamMaxVolume(s)), 0);
                        DebugLog.add("call ended: stream " + s + " back to " + v);
                    } catch (Throwable t) {
                        DebugLog.add("restore stream failed: " + t);
                    }
                }
            }
            Prefs.setSavedCallVolumes(c, "");
        } catch (Throwable t) {
            DebugLog.add("restore volume failed: " + t);
        }
    }
}
