package com.wajeeh.swifttts;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/**
 * Being switched on in the phone's Accessibility settings makes the system keep the app running. When "Dial Pad sounds"
 * is on, it also plays the tone of a key pressed in the phone's dialer (see DialPadSounds).
 */
public class KeepAccessibilityService extends AccessibilityService {
    private DialPadSounds dialPad;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        DebugLog.add("accessibility service connected");
        try {
            CallVolumeWatcher.start(this);
            if (Prefs.keepAlive(this)) KeepAliveService.start(this);
            if (dialPad == null) dialPad = new DialPadSounds(this);
        } catch (Throwable t) {
            DebugLog.add("accessibility start: " + t);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            if (dialPad != null) dialPad.onEvent(event);
        } catch (Throwable t) {
            DebugLog.add("dial pad: " + t);
        }
    }

    @Override
    public void onInterrupt() { }

    @Override
    public void onDestroy() {
        if (dialPad != null) dialPad.release();
        dialPad = null;
        super.onDestroy();
    }
}
