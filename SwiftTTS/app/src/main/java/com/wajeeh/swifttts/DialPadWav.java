package com.wajeeh.swifttts;

/** Reads an 8 or 16 bit mono WAV file and makes it 16 bit at the wanted sample rate. Plain Java. */
final class DialPadWav {
    private DialPadWav() { }

    static byte[] decode(byte[] f, int outRate) {
        int rate = 0, bytes = 0, at = 12;
        while (at + 8 <= f.length) {
            String id = new String(f, at, 4);
            int size = le16(f, at + 4) | (le16(f, at + 6) << 16);
            at += 8;
            if (id.equals("fmt ")) {
                int bits = le16(f, at + 14);
                if (le16(f, at) != 1 || le16(f, at + 2) != 1 || (bits != 8 && bits != 16)) return null;
                bytes = bits / 8;
                rate = le16(f, at + 4) | (le16(f, at + 6) << 16);
            } else if (id.equals("data") && rate > 0) {
                int in = Math.min(size, f.length - at) / bytes;
                int out = (int) ((long) in * outRate / rate);
                byte[] pcm = new byte[out * 2];
                for (int i = 0; i < out; i++) {
                    double p = (double) i * rate / outRate;
                    int a = (int) p;
                    int s0 = sample(f, at, a, bytes);
                    int s1 = a + 1 < in ? sample(f, at, a + 1, bytes) : s0;
                    int v = (int) Math.round(s0 + (s1 - s0) * (p - a));
                    pcm[i * 2] = (byte) v;
                    pcm[i * 2 + 1] = (byte) (v >> 8);
                }
                return pcm;
            }
            at += size + (size & 1);
        }
        return null;
    }

    /** One sample as a 16 bit value (8 bit WAV sound is unsigned, around 128). */
    private static int sample(byte[] f, int at, int n, int bytes) {
        return bytes == 1 ? ((f[at + n] & 0xFF) - 128) << 8 : (short) le16(f, at + n * 2);
    }

    private static int le16(byte[] b, int i) {
        return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8);
    }
}
