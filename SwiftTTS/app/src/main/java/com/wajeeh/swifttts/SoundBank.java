package com.wajeeh.swifttts;

/**
 * The bells of the Sound screen: ten sounds that are clearly different from each other (different pitch, shape and length),
 * made by code. Every bell is mono, 16-bit, OUT_RATE (48000 Hz) PCM, built the first time it is needed and then kept in memory.
 * (Before, there were 120 bells that were only small changes of 10 sounds; many sounded the same.)
 */
final class SoundBank {
    static final int COUNT = 10;

    private static final String[] NAMES = {
            "Soft ding", "Glass bell", "Wood knock", "Tick", "Low thud",
            "Two notes up", "Buzz", "Triple beep", "Chirp up", "Metal ping"
    };

    /** The old 120 bells were 10 sounds in 12 pitches: bell number % 10 tells which sound it was. */
    private static final int[] OLD_TO_NEW = {0, 1, 1, 2, 5, 0, 9, 2, 1, 8};

    private static final byte[][] CACHE = new byte[COUNT][];

    private SoundBank() { }

    static String name(int idx) {
        return NAMES[clampIdx(idx)];
    }

    static String[] names() {
        String[] out = new String[COUNT];
        for (int i = 0; i < COUNT; i++) out[i] = (i + 1) + ". " + NAMES[i];
        return out;
    }

    static int clampIdx(int idx) {
        return Math.max(0, Math.min(COUNT - 1, idx));
    }

    /** A bell number saved by an older version (0..119) becomes the most similar of the ten new bells. */
    static int fromOld(int old) {
        if (old < 0) return 0;
        return OLD_TO_NEW[old % 10];
    }

    static synchronized byte[] pcm(int idx) {
        int i = clampIdx(idx);
        if (CACHE[i] == null) CACHE[i] = build(i);
        return CACHE[i];
    }

    static double seconds(int idx) {
        return pcm(idx).length / 2.0 / Audio.OUT_RATE;
    }

    // ------------------------------------------------------------------ the sounds

    private static final double TWO_PI = Math.PI * 2.0;

    private static byte[] build(int idx) {
        final int rate = Audio.OUT_RATE;
        double[] d;
        switch (idx) {
            case 0: {   // Soft ding: one pure note, gentle decay
                d = new double[ms(90)];
                for (int i = 0; i < d.length; i++) {
                    double t = i / (double) rate;
                    d[i] = (Math.sin(TWO_PI * 880 * t) + 0.15 * Math.sin(TWO_PI * 1760 * t)) * Math.exp(-t / 0.030);
                }
                break;
            }
            case 1: {   // Glass bell: bright, ringing partials
                d = new double[ms(120)];
                for (int i = 0; i < d.length; i++) {
                    double t = i / (double) rate;
                    d[i] = (Math.sin(TWO_PI * 1320 * t) + 0.5 * Math.sin(TWO_PI * 3300 * t) + 0.25 * Math.sin(TWO_PI * 4950 * t))
                            * Math.exp(-t / 0.040);
                }
                break;
            }
            case 2: {   // Wood knock: low, dull, very short
                d = new double[ms(45)];
                java.util.Random r = new java.util.Random(7);
                for (int i = 0; i < d.length; i++) {
                    double t = i / (double) rate;
                    double click = i < ms(3) ? (r.nextDouble() * 2 - 1) * 0.6 : 0;
                    d[i] = (Math.sin(TWO_PI * 330 * t) + click) * Math.exp(-t / 0.010);
                }
                break;
            }
            case 3: {   // Tick: a tiny dry click, higher than the others
                d = new double[ms(14)];
                java.util.Random r = new java.util.Random(11);
                double prev = 0;
                for (int i = 0; i < d.length; i++) {
                    double t = i / (double) rate;
                    double nz = r.nextDouble() * 2 - 1;
                    double hp = nz - prev;      // keeps only the high part of the noise
                    prev = nz;
                    d[i] = (hp * 0.5 + Math.sin(TWO_PI * 3200 * t)) * Math.exp(-t / 0.004);
                }
                break;
            }
            case 4: {   // Low thud: a deep drop in pitch
                d = new double[ms(80)];
                double ph = 0;
                for (int i = 0; i < d.length; i++) {
                    double t = i / (double) rate;
                    double f = 110 + 70 * Math.exp(-t / 0.020);
                    ph += TWO_PI * f / rate;
                    d[i] = Math.sin(ph) * Math.exp(-t / 0.025);
                }
                break;
            }
            case 5:     // Two notes up
                d = twoNotes(600, 900);
                break;
            case 6: {   // Buzz: a low, rough, flat tone (a square wave)
                d = new double[ms(70)];
                for (int i = 0; i < d.length; i++) {
                    double t = i / (double) rate;
                    double sq = Math.sin(TWO_PI * 150 * t) >= 0 ? 1.0 : -1.0;
                    d[i] = (0.7 * sq + 0.3 * Math.sin(TWO_PI * 300 * t)) * Math.exp(-t / 0.09);
                }
                break;
            }
            case 7: {   // Triple beep: three very short, high beeps
                int beep = ms(12), gap = ms(12);
                d = new double[beep * 3 + gap * 2];
                for (int b = 0; b < 3; b++) {
                    int off = b * (beep + gap);
                    for (int i = 0; i < beep; i++) {
                        double t = i / (double) rate;
                        double env = Math.min(1.0, Math.min(i, beep - 1 - i) / (double) ms(2));
                        d[off + i] = Math.sin(TWO_PI * 1800 * t) * env;
                    }
                }
                break;
            }
            case 8: {   // Chirp up: a quick rising sweep
                d = new double[ms(80)];
                double ph = 0;
                for (int i = 0; i < d.length; i++) {
                    double x = i / (double) d.length;
                    double f = 500 * Math.pow(2200.0 / 500.0, x);
                    ph += TWO_PI * f / rate;
                    double env = Math.min(1.0, Math.min(i, d.length - 1 - i) / (double) ms(6));
                    d[i] = Math.sin(ph) * env;
                }
                break;
            }
            default: {  // Metal ping: very high, hard, ringing
                d = new double[ms(100)];
                for (int i = 0; i < d.length; i++) {
                    double t = i / (double) rate;
                    d[i] = (Math.sin(TWO_PI * 2400 * t) + 0.6 * Math.sin(TWO_PI * 3720 * t) + 0.4 * Math.sin(TWO_PI * 5900 * t))
                            * Math.exp(-t / 0.030);
                }
                break;
            }
        }
        return toPcm(d);
    }

    private static double[] twoNotes(double f1, double f2) {
        final int rate = Audio.OUT_RATE;
        int len = ms(50);
        double[] d = new double[len * 2 + ms(5)];
        for (int n = 0; n < 2; n++) {
            double f = n == 0 ? f1 : f2;
            int off = n * (len + ms(5));
            for (int i = 0; i < len; i++) {
                double t = i / (double) rate;
                double env = Math.min(1.0, Math.min(i, len - 1 - i) / (double) ms(4));
                d[off + i] = Math.sin(TWO_PI * f * t) * env;
            }
        }
        return d;
    }

    private static int ms(int millis) {
        return Math.max(1, Audio.OUT_RATE * millis / 1000);
    }

    /** Peak 0.6, a short fade in and out (no click), 16-bit little-endian. */
    private static byte[] toPcm(double[] d) {
        double peak = 1e-9;
        for (double v : d) peak = Math.max(peak, Math.abs(v));
        int fin = Math.max(1, ms(1)), fout = Math.max(1, ms(4));
        byte[] out = new byte[d.length * 2];
        for (int i = 0; i < d.length; i++) {
            double v = d[i] / peak * 0.6;
            if (i < fin) v *= i / (double) fin;
            int left = d.length - 1 - i;
            if (left < fout) v *= left / (double) fout;
            int s = (int) Math.round(v * 32767.0);
            s = Math.max(-32768, Math.min(32767, s));
            out[2 * i] = (byte) (s & 0xFF);
            out[2 * i + 1] = (byte) ((s >> 8) & 0xFF);
        }
        return out;
    }
}
