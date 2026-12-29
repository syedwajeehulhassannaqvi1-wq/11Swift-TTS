package com.wajeeh.swifttts;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Does nothing with the screen. It exists so that Swift TTS can be switched on in the
 * phone's Accessibility settings, which makes the system keep the app running.
 */
public class KeepAccessibilityService extends AccessibilityService {
    private static volatile KeepAccessibilityService running;

    static boolean isRunning() { return running != null; }

    /** When a headset is connected, the request for a separate volume is sent to Android again. */
    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            applyVolumeFlag();
        }

        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            deviceAddedAt = SystemClock.elapsedRealtime();
            try {
                Context c = KeepAccessibilityService.this;
                if (!Prefs.separateVolume(c) || !BtKeeper.connected(c)) return;
                AccessibilityServiceInfo info = getServiceInfo();
                if (info != null) setServiceInfo(info);
                applyVolumeFlag();
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                // 10 = the accessibility volume
                DebugLog.add("bluetooth: separate volume asked, accessibility " + am.getStreamVolume(10)
                        + ", media " + am.getStreamVolume(AudioManager.STREAM_MUSIC));
            } catch (Throwable t) {
                DebugLog.add("separate volume on bluetooth: " + t);
            }
        }
    };

    private boolean watching;       // true while headsets and the media volume are being watched
    private long deviceAddedAt, keyAt;
    private int ownFrom = -1, ownTo = -1;     // the media change made by this service, so it is not answered
    private long ownAt;

    /**
     * One volume at a time. On Bluetooth the screen reader's "accessibility volume" command can move the media volume
     * instead. When nothing is playing, such a step is undone and given to the accessibility volume. While something
     * plays, the media volume is left as the user set it.
     */
    private final BroadcastReceiver mediaVolume = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            try {
                if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return;
                int value = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                int before = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
                long now = SystemClock.elapsedRealtime();
                if (before == ownFrom && value == ownTo && now - ownAt < 2000) {
                    ownFrom = ownTo = -1;
                    return;
                }
                // single steps only: bigger jumps are Android or an app restoring a saved level
                if (value < 0 || before < 0 || Math.abs(value - before) != 1) return;
                if (now - deviceAddedAt < 3000 || CallVolumeWatcher.needsVolume()) return;
                Context c = KeepAccessibilityService.this;
                if (Build.VERSION.SDK_INT < 26 || !Prefs.separateVolume(c) || !BtKeeper.connected(c)) return;
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am.isMusicActive() || am.getMode() != AudioManager.MODE_NORMAL) return;
                if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != value) return;     // already changed again
                // after a volume button the accessibility volume has had its step already
                if (now - keyAt > 700) {
                    int want = Math.max(1, Math.min(am.getStreamMaxVolume(10), am.getStreamVolume(10) + value - before));
                    am.setStreamVolume(10, want, AudioManager.FLAG_SHOW_UI);
                    if (am.getStreamVolume(10) != want) return;     // not allowed: leave the media step alone
                }
                ownFrom = value;
                ownTo = before;
                ownAt = now;
                am.setStreamVolume(AudioManager.STREAM_MUSIC, before, 0);
            } catch (Throwable t) {
                DebugLog.add("one volume at a time: " + t);
            }
        }
    };

    /** Headsets and the media volume are watched only while the separate volume box is ticked. */
    private synchronized void watchDevices(boolean on) {
        if (on == watching) return;
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            watching = on;      // set first: registering reports the connected devices at once
            if (on) am.registerAudioDeviceCallback(devices, new Handler(Looper.getMainLooper()));
            else am.unregisterAudioDeviceCallback(devices);
            if (on) {
                IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(mediaVolume, filter, Context.RECEIVER_EXPORTED);
                else registerReceiver(mediaVolume, filter);
            } else {
                unregisterReceiver(mediaVolume);
            }
        } catch (Throwable t) {
            DebugLog.add("audio devices: " + t);
        }
    }

    /**
     * Asks Android for a separate accessibility volume only while it is wanted: the check box is ticked, or the call
     * volume is being raised or put back. True if the request was changed just now (Android needs a moment for it).
     */
    static boolean applyVolumeFlag() {
        KeepAccessibilityService s = running;
        if (s == null) return false;
        s.watchDevices(Prefs.separateVolume(s));
        try {
            AccessibilityServiceInfo info = s.getServiceInfo();
            if (info == null) return false;
            int flag = AccessibilityServiceInfo.FLAG_ENABLE_ACCESSIBILITY_VOLUME;
            boolean want = Prefs.separateVolume(s) || CallVolumeWatcher.needsVolume();
            int flags = want ? info.flags | flag : info.flags & ~flag;
            // the volume buttons are looked at only while the box is ticked and Bluetooth audio is connected
            int keys = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            flags = Prefs.separateVolume(s) && BtKeeper.connected(s) ? flags | keys : flags & ~keys;
            if (flags == info.flags) return false;
            info.flags = flags;
            s.setServiceInfo(info);
            return true;
        } catch (Throwable t) {
            DebugLog.add("separate volume: " + t);
            return false;
        }
    }

    private final boolean[] taken = new boolean[2];      // volume down / up: this press is ours

    /**
     * With Bluetooth, Android's "one step up / down" for the accessibility volume can move the media volume instead.
     * So the buttons set the accessibility volume to an exact level. While music plays, or in a call, they are left alone.
     */
    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        int i = code == KeyEvent.KEYCODE_VOLUME_UP ? 1 : 0;
        try {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                boolean ours = taken[i];
                taken[i] = false;
                return ours;
            }
            // a held button stays with whoever got the first press, so no press is left half finished
            if (event.getRepeatCount() == 0) taken[i] = false;
            else if (!taken[i]) return false;
            if (!Prefs.separateVolume(this) || !BtKeeper.connected(this)) return taken[i];
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am.isMusicActive() || am.getMode() != AudioManager.MODE_NORMAL) return taken[i];
            // 10 = the accessibility volume; never down to silence
            int now = am.getStreamVolume(10);
            int next = i == 1 ? Math.min(am.getStreamMaxVolume(10), now + 1) : Math.max(1, now - 1);
            keyAt = SystemClock.elapsedRealtime();
            am.setStreamVolume(10, next, AudioManager.FLAG_SHOW_UI);
            // if Android did not allow it, the button keeps its normal job
            if (event.getRepeatCount() == 0) taken[i] = am.getStreamVolume(10) == next;
            return taken[i];
        } catch (Throwable t) {
            DebugLog.add("volume button: " + t);
            return false;
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        watchDevices(false);
        running = null;
        return super.onUnbind(intent);
    }
    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        DebugLog.add("accessibility service connected");
        running = this;
        try {
            applyVolumeFlag();
            CallVolumeWatcher.start(this);
            CallVolumeWatcher.restoreIfIdle(this);
            if (Prefs.keepAlive(this)) KeepAliveService.start(this);
        } catch (Throwable t) {
            DebugLog.add("accessibility start: " + t);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }
}
