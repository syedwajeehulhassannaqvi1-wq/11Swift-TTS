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
    private static boolean raising, restoring;
    private static boolean phoneBusy, audioBusy;     // a phone call / the audio is in call mode
    private static Object modeListener;
    private static int turn;       // a newer call state cancels the retries of an older one

    static synchronized boolean needsVolume() { return raising || restoring; }

    /** Puts an earlier volume back if the app was closed during a call. */
    static synchronized void restoreIfIdle(Context ctx) {
        Context c = ctx.getApplicationContext();
        try {
            if (Prefs.savedCallVolume(c) < 0 || raising) return;
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getMode() == AudioManager.MODE_NORMAL) restore(c);
        } catch (Throwable ignored) { }
    }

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
        watchMode(c);       // needs no permission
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
                if (tm.getCallState() == TelephonyManager.CALL_STATE_IDLE && !audioBusy) restore(c);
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
        try {
            if (modeListener != null) {
                ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE))
                        .removeOnModeChangedListener((CallMode31) modeListener);
            }
        } catch (Throwable t) {
            DebugLog.add("call mode watcher stop: " + t);
        }
        modeListener = null;
        phoneBusy = false;
        audioBusy = false;
        restore(c);
    }

    private static void watchMode(Context c) {
        if (Build.VERSION.SDK_INT < 31 || modeListener != null || !Prefs.callVolume(c)) return;
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            CallMode31 m = new CallMode31(c);
            am.addOnModeChangedListener(c.getMainExecutor(), m);
            modeListener = m;
            onMode(c, am.getMode());
        } catch (Throwable t) {
            DebugLog.add("call mode watcher failed: " + t);
        }
    }

    static synchronized void onState(Context ctx, int state) {
        Context c = ctx.getApplicationContext();
        if (!Prefs.callVolume(c)) return;
        phoneBusy = state == TelephonyManager.CALL_STATE_RINGING || state == TelephonyManager.CALL_STATE_OFFHOOK;
        update(c);
    }

    static synchronized void onMode(Context ctx, int mode) {
        Context c = ctx.getApplicationContext();
        if (!Prefs.callVolume(c)) return;
        audioBusy = mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL
                || mode == AudioManager.MODE_IN_COMMUNICATION;
        update(c);
    }

    /** Raised while either sign says there is a call; put back only when both say it is over. */
    private static void update(Context c) {
        if (phoneBusy || audioBusy) raise(c);
        else if (!restoring) restore(c);
    }

    private static int stream() {
        return Build.VERSION.SDK_INT >= 26 ? STREAM_ACCESSIBILITY : AudioManager.STREAM_MUSIC;
    }

    private static void raise(Context c) {
        raising = true;
        restoring = false;
        final int mine = ++turn;
        // a request made just now takes a moment to be granted
        if (KeepAccessibilityService.applyVolumeFlag()) later(c, mine, true, 1, 600);
        else set(c, mine, true, 0);
    }

    private static void restore(Context c) {
        raising = false;
        if (Prefs.savedCallVolume(c) < 0) {
            restoring = false;
            KeepAccessibilityService.applyVolumeFlag();
            return;
        }
        restoring = true;
        final int mine = ++turn;
        if (KeepAccessibilityService.applyVolumeFlag()) later(c, mine, false, 1, 600);
        else set(c, mine, false, 0);
    }

    private static void later(final Context c, final int mine, final boolean up, final int attempt, long ms) {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                synchronized (CallVolumeWatcher.class) { set(c, mine, up, attempt); }
            }
        }, ms);
    }

    /** Sets the volume and checks it: Android ignores the change silently when it is not allowed. */
    private static void set(Context c, int mine, boolean up, int attempt) {
        if (mine != turn) return;
        boolean done = false;
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            int s = stream();
            int cur = am.getStreamVolume(s);
            int saved = Prefs.savedCallVolume(c);
            if (up && saved < 0) Prefs.setSavedCallVolume(c, cur);
            int want = up ? am.getStreamMaxVolume(s) : Math.min(saved, am.getStreamMaxVolume(s));
            am.setStreamVolume(s, want, 0);
            done = am.getStreamVolume(s) == want;
            if (done) {
                DebugLog.add("call volume: " + cur + " -> " + want);
                // answering or ending a call moves the sound to another device a moment later: looked at again
                again(c, mine, up, want, 1500);
                if (up) again(c, mine, up, want, 4000);
            }
        } catch (Throwable t) {
            DebugLog.add("call volume failed: " + t);
        }
        if (!done && attempt < 3) {
            later(c, mine, up, attempt + 1, 700);
            return;
        }
        if (!done) DebugLog.add("call volume NOT changed, turn on Swift TTS in Accessibility settings");
        // after a successful restore this is finished by again(), while Android still allows the change
        if (!up && !done) finishRestore(c, false);
    }

    private static void again(final Context c, final int mine, final boolean up, final int want, long ms) {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                synchronized (CallVolumeWatcher.class) {
                    if (mine != turn) return;
                    try {
                        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                        if (am.getStreamVolume(stream()) != want) am.setStreamVolume(stream(), want, 0);
                    } catch (Throwable t) {
                        DebugLog.add("call volume failed: " + t);
                    }
                    if (!up) finishRestore(c, true);
                }
            }
        }, ms);
    }

    private static void finishRestore(Context c, boolean done) {
        // kept for later if the accessibility service is not running yet
        if (done || KeepAccessibilityService.isRunning()) Prefs.setSavedCallVolume(c, -1);
        restoring = false;
        KeepAccessibilityService.applyVolumeFlag();
    }
}
