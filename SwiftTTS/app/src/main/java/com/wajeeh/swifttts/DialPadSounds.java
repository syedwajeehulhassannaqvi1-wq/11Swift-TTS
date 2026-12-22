package com.wajeeh.swifttts;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;
import android.telecom.TelecomManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/** Plays the tone of a dial pad key. Fed by the accessibility service; the tones are loaded once so they start at once. */
final class DialPadSounds {
    private final Context context;
    private final int[] ids = new int[DialPadKeys.KEYS.length()];
    private SoundPool pool;

    DialPadSounds(Context c) {
        context = c.getApplicationContext();
        try {
            pool = new SoundPool.Builder()
                    .setMaxStreams(4)   // fast typing: a new tone never waits for the one before
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build())
                    .build();
            for (int i = 0; i < ids.length; i++) {
                try (AssetFileDescriptor fd = context.getAssets().openFd(
                        DialPadKeys.FOLDER + "/" + DialPadKeys.FILES[i])) {
                    ids[i] = pool.load(fd, 1);
                }
            }
        } catch (Throwable t) {
            DebugLog.add("dial pad sounds could not be loaded: " + t);
        }
    }

    void release() {
        if (pool != null) pool.release();
        pool = null;
    }

    void onEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        // a new touch (also on the same key again) is always spoken
        if (type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
                || type == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
                || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            DialPadKeys.unmute();
            return;
        }
        boolean click = type == AccessibilityEvent.TYPE_VIEW_CLICKED;
        if (!click && type != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return;
        if (!Prefs.dialPadOn(context) || event.isPassword()) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !DialPadKeys.isDialerPackage(pkg.toString(), defaultDialer())) return;

        char key = click ? clickedKey(event) : typedKey(event);
        if (key == 0) return;
        if (DialPadKeys.accept(key, click ? DialPadKeys.FROM_CLICK : DialPadKeys.FROM_TEXT, SystemClock.uptimeMillis())) {
            play(key);
        }
    }

    private void play(char key) {
        int i = DialPadKeys.KEYS.indexOf(key);
        if (pool != null && i >= 0 && ids[i] != 0) pool.play(ids[i], 1f, 1f, 1, 0, 1f);
    }

    private String defaultDialer() {
        try {
            TelecomManager tm = (TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
            return tm == null ? null : tm.getDefaultDialerPackage();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String viewId(AccessibilityEvent event) {
        try {
            AccessibilityNodeInfo node = event.getSource();
            return node == null ? null : node.getViewIdResourceName();
        } catch (Throwable t) {
            return null;
        }
    }

    private static char clickedKey(AccessibilityEvent event) {
        char key = DialPadKeys.keyOfViewId(viewId(event));
        if (key != 0) return key;
        if (event.getContentDescription() != null) return DialPadKeys.keyOfLabel(event.getContentDescription());
        StringBuilder sb = new StringBuilder();
        List<CharSequence> parts = event.getText();
        for (CharSequence p : parts) if (p != null) sb.append(p).append(' ');
        return DialPadKeys.keyOfLabel(sb.toString());
    }

    /** One character added to the number box of the dialer (its view name contains "digits"). */
    private static char typedKey(AccessibilityEvent event) {
        if (event.getAddedCount() != 1 || event.getRemovedCount() != 0) return 0;
        String id = viewId(event);
        if (id == null || !id.substring(id.lastIndexOf('/') + 1).contains("digits")) return 0;
        List<CharSequence> parts = event.getText();
        int at = event.getFromIndex();
        if (parts.isEmpty() || parts.get(0) == null || at < 0 || at >= parts.get(0).length()) return 0;
        return DialPadKeys.keyOfChar(parts.get(0).charAt(at));
    }
}
