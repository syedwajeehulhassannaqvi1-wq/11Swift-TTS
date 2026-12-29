package com.wajeeh.swifttts;

import android.content.Context;
import android.telephony.TelephonyCallback;

/** Call state callback for Android 12 and newer. */
@android.annotation.TargetApi(31)
final class CallCb31 extends TelephonyCallback implements TelephonyCallback.CallStateListener {
    private final Context ctx;

    CallCb31(Context c) {
        this.ctx = c.getApplicationContext();
    }

    @Override
    public void onCallStateChanged(int state) {
        CallVolumeWatcher.onState(ctx, state);
    }
}
