package com.wajeeh.swifttts;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/**
 * Does nothing with the screen. It exists so that Swift TTS can be switched on in the
 * phone's Accessibility settings, which makes the system keep the app running.
 */
public class KeepAccessibilityService extends AccessibilityService {
    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        DebugLog.add("accessibility service connected");
        try {
            CallVolumeWatcher.start(this);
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
