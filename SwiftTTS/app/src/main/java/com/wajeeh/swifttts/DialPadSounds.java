package com.wajeeh.swifttts;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** The tones of the dial pad keys, as sound that goes into the speech (like the bells of the Sound screen). */
final class DialPadSounds {
    private DialPadSounds() { }

    private static final byte[][] CACHE = new byte[DialPadKeys.KEYS.length()][];

    /** The tone of the key as 16 bit mono sound at Audio.OUT_RATE, or null if it cannot be read. */
    static synchronized byte[] pcm(Context c, char key) {
        int i = DialPadKeys.KEYS.indexOf(key);
        if (i < 0) return null;
        if (CACHE[i] == null) {
            try (InputStream in = c.getAssets().open(DialPadKeys.FOLDER + "/" + DialPadKeys.FILES[i])) {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) all.write(buf, 0, n);
                CACHE[i] = DialPadWav.decode(all.toByteArray(), Audio.OUT_RATE);
            } catch (Throwable t) {
                DebugLog.add("dial pad sound could not be loaded: " + t);
            }
        }
        return CACHE[i];
    }
}
