package com.wajeeh.swifttts;

import android.content.Context;
import android.media.AudioManager;

/**
 * Android 12 and newer: tells when the phone's audio goes into or out of a call. This also covers internet calls
 * (WhatsApp and others), which the phone-call state does not report.
 */
@android.annotation.TargetApi(31)
final class CallMode31 implements AudioManager.OnModeChangedListener {
    private final Context ctx;

    CallMode31(Context c) {
        this.ctx = c.getApplicationContext();
    }

    @Override
    public void onModeChanged(int mode) {
        CallVolumeWatcher.onMode(ctx, mode);
    }
}
