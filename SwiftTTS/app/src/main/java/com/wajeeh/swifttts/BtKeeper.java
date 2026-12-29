package com.wajeeh.swifttts;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;

/**
 * "Keep the headset awake": plays a sound too faint to hear for one minute after speech, only while Bluetooth audio is
 * connected, so the headset does not go to sleep and the next text does not wait for it to wake up.
 */
final class BtKeeper {
    private static final long HOLD_NS = 60000000000L;
    private static final long WARM_NS = 600000000L;
    private static volatile long until;
    private static volatile long writingSince;     // 0 = no sound is being written
    private static Thread thread;

    private BtKeeper() { }

    static boolean connected(Context c) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int type = d.getType();   // 7 SCO, 8 A2DP, 23 hearing aid, 26 BLE headset, 27 BLE speaker
                if (type == 7 || type == 8 || type == 23 || type == 26 || type == 27) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** True if the link has been kept busy long enough to be awake. */
    static boolean warm() {
        long s = writingSince;
        return s != 0 && System.nanoTime() - s > WARM_NS;
    }

    static synchronized void poke(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (!Prefs.btKeepOn(c) || !connected(c) || inCall(c)) return;
        until = System.nanoTime() + HOLD_NS;
        if (thread == null) begin(c);
    }

    private static boolean inCall(Context c) {
        try {
            return ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).getMode() != AudioManager.MODE_NORMAL;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void begin(final Context c) {
        thread = new Thread(new Runnable() {
            @Override public void run() { play(c); }
        }, "sw-bt-keep");
        thread.setDaemon(true);
        thread.start();
    }

    static void stop() {
        until = 0;
    }

    private static void play(Context c) {
        AudioTrack track = null;
        boolean failed = false;
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            byte[] b = new byte[Audio.OUT_RATE / 10 * 2];
            for (int i = 0; i < b.length; i += 4) b[i] = 2;
            int min = AudioTrack.getMinBufferSize(Audio.OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(Build.VERSION.SDK_INT >= 26 ? AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
                                    : AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(Audio.OUT_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(min, b.length))
                    .build();
            track.play();
            writingSince = System.nanoTime();
            long checked = 0;
            // Ends after a minute, when the box is unticked, Bluetooth is gone, or a call starts.
            while (System.nanoTime() < until && am.getMode() == AudioManager.MODE_NORMAL) {
                if (System.nanoTime() - checked > 2000000000L) {
                    if (!Prefs.btKeepOn(c) || !connected(c)) break;
                    checked = System.nanoTime();
                }
                if (track.write(b, 0, b.length) <= 0) { failed = true; break; }
            }
        } catch (Throwable t) {
            failed = true;
            DebugLog.add("bluetooth keep awake: " + t);
        } finally {
            writingSince = 0;
            if (track != null) { try { track.release(); } catch (Throwable ignored) { } }
            synchronized (BtKeeper.class) {
                thread = null;
                // speech may have ended (a new minute asked for) just while this thread was closing
                if (!failed && System.nanoTime() < until && Prefs.btKeepOn(c) && connected(c) && !inCall(c)) begin(c);
            }
        }
    }
}
