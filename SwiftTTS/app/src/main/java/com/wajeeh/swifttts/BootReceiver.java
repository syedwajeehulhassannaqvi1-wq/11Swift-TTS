package com.wajeeh.swifttts;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts Swift TTS's keep-alive service after the phone starts, after a quick-boot, and after the app is updated.
 * (LOCKED_BOOT_COMPLETED is not used: before the first unlock the phone does not allow the app to read its own settings.)
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) return;
        boolean ours = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action);
        if (!ours) return;
        try {
            DebugLog.add("boot receiver: " + action);
            CallVolumeWatcher.start(context);
            if (Prefs.keepAlive(context)) KeepAliveService.start(context);
        } catch (Throwable t) {
            DebugLog.add("boot receiver: " + t);
        }
    }
}
