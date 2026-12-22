package com.wajeeh.swifttts;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * WAV reading + conversion to one fixed output format (mono, 16-bit, 48000 Hz).
 * Every piece is read with the exact sample rate written in its own WAV header (11025 / 22050 / 24000 / 48000 Hz ...),
 * so engines with different rates can be mixed. Sample rate conversion uses a windowed-sinc filter (no linear
 * interpolation), so the sharp sounds (s, sh, f, ث س ش ص) are not distorted when a low-rate engine is raised to 48000 Hz.
 */
final class Audio {
    static final int OUT_RATE = 48000;

    private static byte[] readAll(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(1024, f.length()));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean tag(byte[] b, int pos, String t) {
        if (pos + 4 > b.length) return false;
        for (int i = 0; i < 4; i++) if (b[pos + i] != (byte) t.charAt(i)) return false;
        return true;
    }

    private static int le16(byte[] b, int p) {
        return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 24);
    }

    private static int sample(byte[] b, int o, int fmt, int bits) {
        switch (bits) {
            case 16: return (short) le16(b, o);
            case 8: return ((b[o] & 0xFF) - 128) << 8;
            case 24: return (short) (((b[o + 2]) << 8) | (b[o + 1] & 0xFF));
            case 32:
                if (fmt == 3) {
                    float f = Float.intBitsToFloat(le32(b, o));
                    int v = Math.round(f * 32767f);
                    return Math.max(-32768, Math.min(32767, v));
                }
                return le32(b, o) >> 16;
            default: return 0;
        }
    }

    /**
     * Reads a WAV written by an engine and returns mono 16-bit little-endian PCM at OUT_RATE.
     * Returns null if the file is unusable, an empty array if it holds only silence.
     */
    static byte[] wavToPcm(File f, boolean trimSilence) {
        return wavToPcm(f, trimSilence, null, 0);
    }

    /**
     * Same, and fills info (if not null) with what the engine wrote:
     * info[0] = sample rate in Hz, info[1] = channels, info[2] = bits per sample, info[3] = length of the sound in ms.
     */
    static byte[] wavToPcm(File f, boolean trimSilence, int[] info) {
        return wavToPcm(f, trimSilence, info, 0);
    }

    /**
     * The longest pause (in ms) that may stay INSIDE a piece for the speech rate `rate` (1.0 = normal; the speed boost is
     * already in it). The faster the speech, the shorter the pauses: about 60 ms at normal speed and 40 ms at fast speed.
     */
    static int maxPauseMsFor(float rate) {
        float r = Math.max(1f, rate);
        return Math.max(40, Math.min(60, Math.round(110f / r)));
    }

    /**
     * Same, with a limit for pauses inside the piece: a silence longer than maxPauseMs (an engine's long pause at a comma,
     * a full stop or a line break) is cut down to maxPauseMs. 0 = do not touch the pauses.
     */
    static byte[] wavToPcm(File f, boolean trimSilence, int[] info, int maxPauseMs) {
        return wavToPcm(readAll(f), trimSilence, info, maxPauseMs);
    }

    /** The same for a WAV that is already in memory. */
    static byte[] wavToPcm(byte[] b, boolean trimSilence, int[] info, int maxPauseMs) {
        if (b == null || b.length < 44 || !tag(b, 0, "RIFF") || !tag(b, 8, "WAVE")) return null;

        int pos = 12, fmt = 1, ch = 1, rate = 22050, bits = 16, dataOff = -1, dataLen = 0;
        while (pos + 8 <= b.length) {
            int len = le32(b, pos + 4);
            if (tag(b, pos, "fmt ") && pos + 24 <= b.length) {
                fmt = le16(b, pos + 8);
                ch = le16(b, pos + 10);
                rate = le32(b, pos + 12);
                bits = le16(b, pos + 22);
                if (fmt == 0xFFFE && len >= 26 && pos + 34 <= b.length) fmt = le16(b, pos + 32);
            } else if (tag(b, pos, "data")) {
                dataOff = pos + 8;
                dataLen = len;
                if (dataLen <= 0 || dataOff + dataLen > b.length) dataLen = b.length - dataOff;
                break;
            }
            if (len < 0) break;
            pos += 8 + len + (len & 1);
        }
        if (dataOff < 0 || rate <= 0) return null;
        if (ch < 1) ch = 1;
        int bytesPer = bits / 8;
        if (bytesPer < 1) return null;
        int frames = dataLen / (bytesPer * ch);
        if (frames <= 0) return null;
        if (info != null && info.length >= 4) {
            info[0] = rate;
            info[1] = ch;
            info[2] = bits;
            info[3] = (int) ((long) frames * 1000L / rate);
        }

        short[] mono = new short[frames];
        for (int i = 0; i < frames; i++) {
            int acc = 0;
            for (int c = 0; c < ch; c++) acc += sample(b, dataOff + (i * ch + c) * bytesPer, fmt, bits);
            mono[i] = (short) (acc / ch);
        }

        int start = 0, end = frames;
        if (trimSilence) {
            // Silence at the start and the end of a piece is cut hard, because it adds up to a long gap every time the voice
            // or the engine changes. The threshold follows the loudness of the piece (about 1.2 % of its peak), so a quiet
            // engine and a loud one are cut alike; a short margin and a short fade keep the soft start of sounds like s, sh
            // and f and the boundary falls on a zero crossing, so there is no click.
            int peak = 1;
            for (int i = 0; i < frames; i++) { int a = Math.abs(mono[i]); if (a > peak) peak = a; }
            int thr = Math.max(32, peak * 12 / 1000);
            while (start < frames && Math.abs(mono[start]) <= thr) start++;
            if (start >= frames) return new byte[0];
            while (end > start && Math.abs(mono[end - 1]) <= thr) end--;
            int marginLead = Math.max(1, rate * 8 / 1000);    // keep 8 ms before the sound
            int marginTail = Math.max(1, rate * 12 / 1000);   // keep 12 ms after the sound
            start = zeroCrossingNear(mono, Math.max(0, start - marginLead), rate / 500, true);
            end = zeroCrossingNear(mono, Math.min(frames, end + marginTail), rate / 500, false);
            if (maxPauseMs > 0 && end - start > rate / 5) {
                // long pauses INSIDE the piece (comma, full stop, line break) are cut down to maxPauseMs
                short[] cut = shortenPauses(mono, start, end, rate, maxPauseMs, thr);
                if (cut != null) { mono = cut; start = 0; end = cut.length; frames = cut.length; }
            }
        }
        int n = end - start;
        if (n <= 0) return new byte[0];

        short[] out;
        if (rate == OUT_RATE) {
            out = new short[n];
            System.arraycopy(mono, start, out, 0, n);
        } else {
            out = resample(mono, start, n, rate, OUT_RATE);
        }
        fadeEdges(out);
        byte[] bytes = new byte[out.length * 2];
        for (int i = 0; i < out.length; i++) {
            bytes[2 * i] = (byte) (out[i] & 0xFF);
            bytes[2 * i + 1] = (byte) ((out[i] >> 8) & 0xFF);
        }
        return bytes;
    }

    /**
     * Runs the whole conversion (read the header, trim, shorten pauses, up-convert, fade) on a made-up sound for each of the given engine rates,
     * so that the filter tables exist and the code is warm before the first real piece. The result is thrown away. Safe to call at any time.
     */
    static void warmUp(int... rates) {
        for (int rate : rates) {
            if (rate <= 0 || rate == OUT_RATE) continue;
            byte[] wav = syntheticWav(rate, 0.9);
            for (int i = 0; i < 3; i++) wavToPcm(wav, true, new int[4], 60);
        }
    }

    /** A mono 16-bit WAV of `sec` seconds: a tone with a pause in the middle and silence at both ends (so every step of the conversion runs). */
    static byte[] syntheticWav(int rate, double sec) {
        int n = Math.max(rate / 4, (int) (rate * sec));
        byte[] w = new byte[44 + n * 2];
        int dl = n * 2;
        put(w, 0, "RIFF"); put32(w, 4, 36 + dl); put(w, 8, "WAVE"); put(w, 12, "fmt ");
        put32(w, 16, 16); put16(w, 20, 1); put16(w, 22, 1); put32(w, 24, rate); put32(w, 28, rate * 2); put16(w, 32, 2); put16(w, 34, 16);
        put(w, 36, "data"); put32(w, 40, dl);
        int lead = rate / 20, tail = n - rate / 20, gapA = n / 2, gapB = n / 2 + rate / 4;
        for (int i = lead; i < tail; i++) {
            if (i >= gapA && i < gapB) continue;
            int v = (int) (6000 * Math.sin(i * 0.11) + 2500 * Math.sin(i * 0.53));
            put16(w, 44 + i * 2, v);
        }
        return w;
    }

    private static void put(byte[] b, int p, String t) { for (int i = 0; i < 4; i++) b[p + i] = (byte) t.charAt(i); }
    private static void put16(byte[] b, int p, int v) { b[p] = (byte) v; b[p + 1] = (byte) (v >> 8); }
    private static void put32(byte[] b, int p, int v) { put16(b, p, v); put16(b, p + 2, v >> 16); }

    /** The sample nearest to `pos` (within +-range samples) where the signal crosses zero; `pos` itself if there is none. */
    private static int zeroCrossingNear(short[] x, int pos, int range, boolean forward) {
        int n = x.length;
        pos = Math.max(0, Math.min(n - 1, pos));
        for (int d = 0; d <= range; d++) {
            int a = forward ? pos + d : pos - d;       // look into the sound first, then outwards
            if (a > 0 && a < n && ((x[a - 1] < 0) != (x[a] < 0))) return a;
        }
        for (int d = 1; d <= range; d++) {
            int a = forward ? pos - d : pos + d;
            if (a > 0 && a < n && ((x[a - 1] < 0) != (x[a] < 0))) return a;
        }
        return pos;
    }

    /**
     * Cuts every silence inside x[start..end) that is longer than maxPauseMs down to maxPauseMs. A silence is a run of 4 ms
     * blocks whose loudest sample is not above thr. Half of the allowed pause is kept on each side of the cut; both halves are
     * silence, so the joint cannot click. Returns null if nothing was cut.
     */
    static short[] shortenPauses(short[] x, int start, int end, int rate, int maxPauseMs, int thr) {
        final int block = Math.max(8, rate * 4 / 1000);
        final int maxPause = rate * maxPauseMs / 1000;
        final int minRun = maxPause + rate * 10 / 1000;     // a pause only a little longer than allowed is left alone
        short[] out = new short[end - start];
        int o = 0, i = start;
        boolean cutAny = false;
        while (i < end) {
            int j = i;
            // find the next silent run
            while (j < end) {
                int e = Math.min(end, j + block);
                int m = 0;
                for (int k = j; k < e; k++) { int a = Math.abs(x[k]); if (a > m) m = a; }
                if (m <= thr) break;
                j = e;
            }
            // copy the sound before the silence
            System.arraycopy(x, i, out, o, j - i);
            o += j - i;
            if (j >= end) break;
            int r = j;
            while (r < end) {
                int e = Math.min(end, r + block);
                int m = 0;
                for (int k = r; k < e; k++) { int a = Math.abs(x[k]); if (a > m) m = a; }
                if (m > thr) break;
                r = e;
            }
            int len = r - j;
            if (len > minRun && r < end) {
                int keep = maxPause / 2;
                System.arraycopy(x, j, out, o, keep);                 // first half of the allowed pause
                o += keep;
                System.arraycopy(x, r - keep, out, o, keep);          // last half
                // both halves are silence (not above thr), so the joint cannot click
                o += keep;
                cutAny = true;
            } else {
                System.arraycopy(x, j, out, o, len);
                o += len;
            }
            i = r;
        }
        if (!cutAny) return null;
        return java.util.Arrays.copyOf(out, o);
    }

    // ---------------- sample rate conversion (windowed sinc) ----------------

    private static final int SINC_L = 12;          // zero crossings kept on each side of the filter
    private static final int SINC_RES = 512;       // table steps per zero crossing
    private static float[] sincTable;

    private static synchronized float[] table() {
        if (sincTable == null) {
            int size = 2 * SINC_L * SINC_RES + 2;
            float[] t = new float[size];
            for (int i = 0; i < size; i++) {
                double u = (double) i / SINC_RES - SINC_L;               // -L .. +L
                double sinc = Math.abs(u) < 1e-9 ? 1.0 : Math.sin(Math.PI * u) / (Math.PI * u);
                double x = (u + SINC_L) / (2.0 * SINC_L);                // 0 .. 1 across the window
                double w = 0.35875 - 0.48829 * Math.cos(2 * Math.PI * x)
                        + 0.14128 * Math.cos(4 * Math.PI * x) - 0.01168 * Math.cos(6 * Math.PI * x); // Blackman-Harris
                if (x < 0 || x > 1) w = 0;
                t[i] = (float) (sinc * w);
            }
            sincTable = t;
        }
        return sincTable;
    }

    /**
     * Converts n samples of `in` (from index `start`) from inRate to outRate with a low-pass windowed-sinc filter.
     * Going up (every engine rate below 48000 Hz) uses a table of filter weights made once per input rate, so each output
     * sample is just a short multiply-add loop. The weights are exactly those of resampleSlow(), so the sound is the same,
     * only much faster (this work is done before the first word is heard).
     */
    static short[] resample(short[] in, int start, int n, int inRate, int outRate) {
        if (inRate < outRate && n > 0) {
            Poly poly = polyFor(inRate, outRate);
            if (poly != null) return resamplePoly(in, start, n, poly);
        }
        return resampleSlow(in, start, n, inRate, outRate);
    }

    /** Filter weights of every phase for one input rate (upsampling only). */
    private static final class Poly {
        int inStep;          // input rate / gcd
        int phases;          // output rate / gcd
        int inRate, outRate;
        int[] offset;        // first tap position relative to the base input sample, per phase
        float[][] w;         // normalised weights, per phase
    }

    private static final java.util.concurrent.ConcurrentHashMap<Long, Poly> POLY =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static int gcd(int a, int b) {
        while (b != 0) { int t = a % b; a = b; b = t; }
        return a;
    }

    private static Poly polyFor(int inRate, int outRate) {
        long key = ((long) inRate << 32) | (outRate & 0xFFFFFFFFL);
        Poly p = POLY.get(key);
        if (p != null) return p;
        int g = gcd(inRate, outRate);
        int phases = outRate / g;
        if (phases > 4096) return null;                 // unusual rate: use the slow exact path
        final float[] tab = table();
        Poly np = new Poly();
        np.inStep = inRate / g;
        np.phases = phases;
        np.inRate = inRate;
        np.outRate = outRate;
        np.offset = new int[phases];
        np.w = new float[phases][];
        // Upsampling: fc = 1, the filter half width is SINC_L input samples (same as resampleSlow with fc = 1).
        for (int ph = 0; ph < phases; ph++) {
            double f = (double) ph / phases;             // fractional part of the input position
            int j0 = (int) Math.ceil(f - SINC_L);        // relative to the base sample
            int j1 = (int) Math.floor(f + SINC_L);
            int cnt = j1 - j0 + 1;
            double[] wt = new double[cnt];
            double wsum = 0;
            for (int t = 0; t < cnt; t++) {
                double u = (j0 + t) - f;                 // -L .. +L
                double pos = (u + SINC_L) * SINC_RES;
                int k = (int) pos;
                if (k < 0 || k >= tab.length - 1) { wt[t] = 0; continue; }
                double fr = pos - k;
                wt[t] = tab[k] + (tab[k + 1] - tab[k]) * fr;
                wsum += wt[t];
            }
            float[] nw = new float[cnt];
            for (int t = 0; t < cnt; t++) nw[t] = wsum != 0 ? (float) (wt[t] / wsum) : 0f;
            np.offset[ph] = j0;
            np.w[ph] = nw;
        }
        POLY.put(key, np);
        return np;
    }

    private static short[] resamplePoly(short[] in, int start, int n, Poly p) {
        int outN = (int) ((long) n * p.outRate / p.inRate);
        short[] out = new short[Math.max(0, outN)];
        int base = 0, ph = 0;
        final int inStep = p.inStep, phases = p.phases;
        for (int i = 0; i < outN; i++) {
            final float[] w = p.w[ph];
            final int first = base + p.offset[ph];
            float acc = 0f;
            if (first >= 0 && first + w.length <= n) {
                int idx = start + first;
                for (int t = 0; t < w.length; t++) acc += w[t] * in[idx + t];
            } else {
                for (int t = 0; t < w.length; t++) {
                    int j = first + t;
                    if (j >= 0 && j < n) acc += w[t] * in[start + j];
                }
            }
            int r = Math.round(acc);
            out[i] = (short) (r > 32767 ? 32767 : (r < -32768 ? -32768 : r));
            ph += inStep;
            if (ph >= phases) { ph -= phases; base++; }
        }
        return out;
    }

    /** The exact (slower) filter. Used for rates above the output rate and for unusual rates. */
    static short[] resampleSlow(short[] in, int start, int n, int inRate, int outRate) {
        int outN = (int) ((long) n * outRate / inRate);
        short[] out = new short[Math.max(0, outN)];
        if (outN <= 0) return out;
        final float[] tab = table();
        final double step = (double) inRate / outRate;          // input samples per output sample
        // Going up: keep everything below the input's own Nyquist (removes the mirror images that make s / sh harsh).
        // Going down: cut at the new Nyquist first (no aliasing).
        final double fc = Math.min(1.0, (double) outRate / inRate);
        final double halfW = SINC_L / fc;                        // filter half width in input samples
        for (int i = 0; i < outN; i++) {
            double p = i * step;
            int j0 = (int) Math.ceil(p - halfW);
            int j1 = (int) Math.floor(p + halfW);
            double acc = 0, wsum = 0;
            for (int j = j0; j <= j1; j++) {
                double u = (j - p) * fc;                         // -L .. +L
                double pos = (u + SINC_L) * SINC_RES;
                int k = (int) pos;
                if (k < 0 || k >= tab.length - 1) continue;
                double fr = pos - k;
                double w = tab[k] + (tab[k + 1] - tab[k]) * fr;
                wsum += w;
                if (j >= 0 && j < n) acc += w * in[start + j];
            }
            double v = wsum != 0 ? acc / wsum : 0;              // keeps the level exactly the same
            long r = Math.round(v);
            out[i] = (short) Math.max(-32768, Math.min(32767, r));
        }
        return out;
    }

    /** A 1 ms fade at both ends of a piece, so a switch between engines never makes a click. */
    private static void fadeEdges(short[] s) {
        int f = Math.min(OUT_RATE / 1000, s.length / 2);
        for (int i = 0; i < f; i++) {
            float g = (float) i / f;
            s[i] = (short) Math.round(s[i] * g);
            int k = s.length - 1 - i;
            s[k] = (short) Math.round(s[k] * g);
        }
    }

    /**
     * Volume of one language. gain 1.0 = normal (nothing is changed), 2.0 = double (200 percent), 0 = silent.
     * Works in place on mono 16-bit little-endian PCM. Above normal, only the peaks that would pass the digital
     * maximum are rounded off softly (no harsh clipping); everything below 80 percent of the maximum is just multiplied.
     */
    static void applyGain(byte[] pcm, float gain) {
        if (pcm == null || pcm.length < 2 || Math.abs(gain - 1f) < 0.001f) return;
        final float knee = 0.8f;
        final float room = 1f - knee;
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            short sv = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            float x = sv / 32768f * gain;
            float ax = Math.abs(x);
            if (ax > knee) {
                float y = knee + room * (float) Math.tanh((ax - knee) / room);
                x = x < 0 ? -y : y;
            }
            int v = Math.round(x * 32768f);
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            pcm[i] = (byte) (v & 0xFF);
            pcm[i + 1] = (byte) ((v >> 8) & 0xFF);
        }
    }
}
