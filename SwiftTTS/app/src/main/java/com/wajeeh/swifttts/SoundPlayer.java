package com.wajeeh.swifttts;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

/** Plays one bell (made by code) so the person can hear it while choosing. Used only in the Sound screen. */
final class SoundPlayer {
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private SoundPlayer() { }

    static void play(int idx) {
        try {
            byte[] pcm = SoundBank.pcm(idx);
            AudioAttributes aa = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            AudioFormat af = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(Audio.OUT_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            int min = AudioTrack.getMinBufferSize(Audio.OUT_RATE, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int size = Math.max(pcm.length, Math.max(min, 4096));
            final AudioTrack tr = new AudioTrack(aa, af, size, AudioTrack.MODE_STATIC,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
            tr.write(pcm, 0, pcm.length);
            tr.play();
            HANDLER.postDelayed(new Runnable() {
                @Override public void run() {
                    try { tr.release(); } catch (Throwable ignored) { }
                }
            }, 400);
        } catch (Throwable ignored) { }
    }
}
