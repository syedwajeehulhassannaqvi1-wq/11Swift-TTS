package com.wajeeh.swifttts;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "Resume reading from where I stopped": remembers, in memory only (RAM, never on disk), how far a long text was read
 * when the speech was cut off, so that the same text can go on from there. An entry is thrown away
 * from RAM when its time (5 or 10 minutes) is over, or when the feature is switched off.
 * Only a fingerprint of the text is kept, not the text itself.
 *
 * Two things are kept apart:
 *  - the PLACE (where the reading went on from), and
 *  - the TOUCH COUNT (how many times the text was touched in this round, for "Auto start").
 * The touch count is counted for every touch, also when the text was cut off before anything was heard,
 * so Auto start works with quick swipes and with explore by touch.
 */
final class ResumeStore {

    /** How far back the reading goes when it is resumed. */
    static final int BACK_WORD1 = 0;        // one word back
    static final int BACK_WORDS3 = 1;       // three words back
    static final int BACK_SENT_START = 2;   // the start of the sentence that was being read
    static final int BACK_SENT_PREV = 3;    // one whole sentence before that sentence
    static final int BACK_CHARS = 4;        // a number of characters back that you choose (then the start of that word)
    static final int BACK_WORDS_N = 5;      // a number of words back that you choose
    static final String[] BACK_NAMES = {
            "1 word back",
            "3 words back",
            "Start of the current sentence",
            "One sentence before the current sentence",
            "Characters back (you choose how many)",
            "Words back (you choose how many)"
    };

    /** Only texts of MORE than this many characters are remembered (a shorter text is always read again from its start). */
    static final int DEFAULT_MIN_CHARS = 800;
    /** If less than this part of the very first piece was heard, the place is the start. */
    private static final float MIN_HEARD_FRAC = 0.08f;
    private static final int MAX_ENTRIES = 5;

    private static final class Entry {
        int count;          // number of pieces of the text
        long[] end;         // when each piece finishes playing (-1 = never given to the player)
        long[] start;       // when each piece began playing (-1 = never given to the player)
        int startIdx;       // the piece this reading began with
        float baseFrac;     // how far into that piece this reading began (0 = at its start)
        long stopN;         // when the speech was cut off (0 = not known yet, the next request tells)
        long expireN;       // forget at this time
        int touches;        // which touch of the text the last reading was (the first reading is touch 1)
        boolean completed;  // the text was played to the end
    }

    /** Where to start reading. */
    static final class Place {
        final int idx;
        final int touches;     // the touch number of the reading that starts now (1 = from the beginning, a new round)
        /** How far into piece idx to go on from (0 to 0.98 of its length). */
        final float frac;
        /** Where the reading that was cut off had BEGUN (piece and how far into it): a resumed reading never starts before this. */
        final int floorPiece;
        final float floorFrac;
        Place(int idx, int touches, float frac) { this(idx, touches, frac, 0, 0f); }
        Place(int idx, int touches, float frac, int floorPiece, float floorFrac) {
            this.idx = idx; this.touches = touches; this.frac = frac; this.floorPiece = floorPiece; this.floorFrac = floorFrac;
        }
    }

    /** The exact start of the resumed reading: a piece and a character inside it. */
    static final class Cut {
        final int piece;
        final int ch;
        Cut(int piece, int ch) { this.piece = piece; this.ch = ch; }
    }

    private static final LinkedHashMap<String, Entry> MAP = new LinkedHashMap<>();
    private static Handler handler;
    private static final Runnable PURGE = new Runnable() {
        @Override public void run() { purgeNow(); }
    };

    private ResumeStore() { }

    static long now() {
        return SystemClock.elapsedRealtimeNanos();
    }

    /** Fingerprint of the text. Spaces and line breaks are made equal first, so the same text always has the same fingerprint. */
    static String key(String text) {
        StringBuilder norm = new StringBuilder(text.length());
        boolean sp = true;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '\u200B' || c == '\u200E' || c == '\u200F') {
                if (!sp) norm.append(' ');
                sp = true;
            } else {
                norm.append(c);
                sp = false;
            }
        }
        String t = norm.toString().trim();
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(t.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(d.length * 2 + 12);
            for (byte b : d) sb.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return sb.append(':').append(t.length()).toString();
        } catch (Throwable e) {
            return t.hashCode() + ":" + t.length();
        }
    }

    /** True if 95 % or more of the whole sound had been played at time t (only known when every piece was given to the player). */
    private static boolean nearlyFinished(long[] start, long[] end, int idx, long t) {
        if (start == null || idx < 0) return false;
        long total = 0, played = 0;
        for (int i = 0; i < end.length; i++) {
            if (end[i] < 0 || start[i] < 0) return false;
            long d = end[i] - start[i];
            if (d <= 0) continue;
            total += d;
            if (i < idx) played += d;
            else if (i == idx && t > start[i]) played += Math.min(d, t - start[i]);
        }
        return total > 0 && played * 100L >= total * 95L;
    }

    /** First piece that was not completely played at time t, or -1 if all were played. */
    private static int firstUnplayed(long[] end, long t) {
        for (int i = 0; i < end.length; i++) {
            if (end[i] < 0 || end[i] > t) return i;
        }
        return -1;
    }

    /** How far (0..0.98) piece idx had been played at time t, counted from where this reading began inside it. */
    private static float localFrac(long[] start, long[] end, int idx, long t) {
        if (start == null || idx < 0 || idx >= start.length || idx >= end.length) return 0f;
        long s = start[idx], e = end[idx];
        if (s < 0 || e <= s || t <= s) return 0f;
        double f = (double) (t - s) / (double) (e - s);
        return (float) Math.max(0.0, Math.min(0.98, f));
    }

    /** The same, but counted from the beginning of the whole piece (a reading may have begun in the middle of it). */
    private static float absFrac(float local, int idx, int startIdx, float base) {
        if (idx == startIdx && base > 0f) return Math.min(0.98f, base + local * (1f - base));
        return local;
    }

    // ------------------------------------------------------------------ where inside a piece

    /** How long a character takes to say, compared with a letter (1.0): pauses at punctuation and line breaks are longer. */
    private static float weight(char c) {
        if (Character.isLetterOrDigit(c)) return 1f;
        int t = Character.getType(c);
        if (t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK || t == Character.COMBINING_SPACING_MARK) return 0f;
        if (c == '\n' || c == '\r') return 4f;
        if (Character.isWhitespace(c)) return 0.4f;
        if (isTerminator(c)) return 4f;
        if (c == ',' || c == ';' || c == ':' || c == '\u060C' || c == '\u061B' || c == '\u2026') return 2f;
        return 0.3f;
    }

    private static boolean isTerminator(char c) {
        return c == '.' || c == '!' || c == '?' || c == '\u06D4' || c == '\u061F' || c == '\u0964' || c == '\u0965'
                || c == '\u3002' || c == '\uFF01' || c == '\uFF1F';
    }

    private static boolean isCloser(char c) {
        return c == '"' || c == '\'' || c == ')' || c == ']' || c == '}' || c == '\u00BB' || c == '\u201D' || c == '\u2019';
    }

    /** The index where each sentence of the text starts (the first is 0). */
    static int[] sentenceStarts(String text) {
        int n = text.length();
        int[] tmp = new int[n / 2 + 2];
        int cnt = 0;
        tmp[cnt++] = 0;
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            boolean brk = false;
            int j = i + 1;
            if (c == '\n') {
                brk = true;
            } else if (isTerminator(c)) {
                while (j < n && (isTerminator(text.charAt(j)) || isCloser(text.charAt(j)))) j++;
                brk = j >= n || Character.isWhitespace(text.charAt(j));   // 3.5 and site.com are not sentence ends
            }
            if (!brk) continue;
            while (j < n && Character.isWhitespace(text.charAt(j))) j++;
            if (j < n && j > tmp[cnt - 1]) {
                if (cnt == tmp.length) tmp = java.util.Arrays.copyOf(tmp, cnt * 2);
                tmp[cnt++] = j;
            }
            i = Math.max(i, j - 1);
        }
        return java.util.Arrays.copyOf(tmp, cnt);
    }

    /** The character index that is `frac` of the way through the text, counting the time each character takes. */
    static int positionAt(String text, float frac) {
        float total = 0f;
        for (int i = 0; i < text.length(); i++) total += weight(text.charAt(i));
        if (total <= 0f) return 0;
        float target = frac * total, acc = 0f;
        for (int i = 0; i < text.length(); i++) {
            acc += weight(text.charAt(i));
            if (acc >= target) return i;
        }
        return text.length() - 1;
    }

    private static int wordStart(String text, int p) {
        while (p > 0 && !Character.isWhitespace(text.charAt(p - 1))) p--;
        return p;
    }

    private static int wordsBack(String text, int p, int words) {
        p = wordStart(text, p);
        for (int k = 0; k < words; k++) {
            int q = p;
            while (q > 0 && Character.isWhitespace(text.charAt(q - 1))) q--;
            q = wordStart(text, q);
            p = q;
        }
        return p;
    }

    private static int lettersFrom(String text, int p) {
        int left = 0;
        for (int i = p; i < text.length(); i++) if (Character.isLetterOrDigit(text.charAt(i))) left++;
        return left;
    }

    /**
     * Where the resumed reading starts: inside piece idx (frac = how far it had been read) and counting `mode` back:
     * 1 word, 3 words, the start of the sentence that was being read, or one sentence before that.
     * A mode that goes back before the start of the piece goes to the end part of the piece before it (sentence modes) or
     * stops at the start of the piece (word modes). Returns piece idx, character 0 if nothing is cut.
     */
    static Cut cut(List<String> texts, int idx, float frac, int mode) {
        return cut(texts, idx, frac, mode, 50, 5);
    }

    /** The same; `chars` is used by BACK_CHARS and `words` by BACK_WORDS_N. */
    static Cut cut(List<String> texts, int idx, float frac, int mode, int chars, int words) {
        return cut(texts, idx, frac, mode, chars, words, 0, 0f);
    }

    /**
     * The same, with a floor: the reading that was cut off had begun at floorPiece / floorFrac. The new start is never EARLIER than
     * that. Without it, every quick touch went one more word (or sentence) back and the reading slid backwards instead of going on.
     */
    static Cut cut(List<String> texts, int idx, float frac, int mode, int chars, int words, int floorPiece, float floorFrac) {
        Cut c = cutRaw(texts, idx, frac, mode, chars, words);
        if (texts.isEmpty()) return c;
        int fp = Math.max(0, Math.min(floorPiece, texts.size() - 1));
        if (c.piece < fp) return atFraction(texts, fp, floorFrac);
        if (c.piece == fp && floorFrac > 0f) {
            String t = texts.get(fp);
            if (letterRatio(t, c.ch) < floorFrac - 0.002f) return atFraction(texts, fp, floorFrac);
        }
        return c;
    }

    /** The first word start whose position is at `frac` of the time of the piece p or later (the place where an earlier reading began). */
    private static Cut atFraction(List<String> texts, int p, float frac) {
        String t = texts.get(p);
        if (frac <= 0f) return new Cut(p, 0);
        float total = 0f;
        for (int i = 0; i < t.length(); i++) total += weight(t.charAt(i));
        if (total <= 0f) return new Cut(p, 0);
        float cum = 0f;
        for (int i = 0; i < t.length(); i++) {
            boolean wordStartHere = i > 0 && Character.isWhitespace(t.charAt(i - 1)) && !Character.isWhitespace(t.charAt(i));
            if (wordStartHere && cum / total >= frac - 0.0005f) return lettersFrom(t, i) >= 2 ? new Cut(p, i) : new Cut(p, 0);
            cum += weight(t.charAt(i));
        }
        return new Cut(p, 0);
    }

    private static Cut cutRaw(List<String> texts, int idx, float frac, int mode, int chars, int words) {
        if (idx < 0 || idx >= texts.size()) return new Cut(Math.max(0, Math.min(idx, texts.size() - 1)), 0);
        String text = texts.get(idx);
        if (frac <= 0.03f || lettersFrom(text, 0) < 4) return new Cut(idx, 0);
        int p = positionAt(text, frac);
        boolean hasSpaces = text.indexOf(' ') >= 0;
        int c;
        switch (mode) {
            case BACK_WORDS3:
                c = hasSpaces ? wordsBack(text, p, 3) : Math.max(0, p - 6);
                break;
            case BACK_CHARS: {
                // exactly that many characters back, then to the start of the word (a reading never starts inside a word)
                int q = Math.max(0, p - Math.max(1, chars));
                c = hasSpaces ? wordStart(text, q) : q;
                break;
            }
            case BACK_WORDS_N:
                c = hasSpaces ? wordsBack(text, p, Math.max(1, words)) : Math.max(0, p - 2 * Math.max(1, words));
                break;
            case BACK_SENT_START:
            case BACK_SENT_PREV: {
                int[] st = sentenceStarts(text);
                int s = 0, si = 0;
                for (int i = 0; i < st.length; i++) if (st[i] <= p) { s = st[i]; si = i; }
                if (mode == BACK_SENT_START) {
                    c = s;
                } else if (si > 0) {
                    c = st[si - 1];
                } else if (idx > 0) {
                    // the sentence before is in the piece before: its last sentence
                    String prev = texts.get(idx - 1);
                    int[] ps = sentenceStarts(prev);
                    return new Cut(idx - 1, ps.length > 0 ? ps[ps.length - 1] : 0);
                } else {
                    c = 0;
                }
                break;
            }
            case BACK_WORD1:
            default:
                c = hasSpaces ? wordsBack(text, p, 1) : Math.max(0, p - 2);
                break;
        }
        if (c <= 0 || c >= text.length() || lettersFrom(text, c) < 2) return new Cut(idx, 0);
        return new Cut(idx, c);
    }

    /** The part of the whole time of the text that comes before character index cut (0..1). */
    static float letterRatio(String text, int cut) {
        float total = 0f, before = 0f;
        for (int i = 0; i < text.length(); i++) {
            float w = weight(text.charAt(i));
            total += w;
            if (i < cut) before += w;
        }
        return total <= 0f ? 0f : before / total;
    }

    // ------------------------------------------------------------------ remembering

    /**
     * Returns where to start reading this text. If autoStartAfter is more than 0, the touch that reaches that number
     * starts from the beginning (the first reading is touch 1). The entry is used up: it is saved again after the reading.
     */
    static synchronized Place take(String key, int count, int autoStartAfter) {
        long n = now();
        purgeExpired(n);
        Entry e = MAP.remove(key);
        if (e == null || e.count != count || e.completed) return new Place(0, 1, 0f);   // new round: touch 1
        int touchNumber = e.touches + 1;
        if (autoStartAfter > 0 && touchNumber >= autoStartAfter) {
            DebugLog.add("auto start: touch " + touchNumber + " reached, reading from the beginning");
            return new Place(0, 1, 0f);
        }
        long t = e.stopN != 0 ? e.stopN : n;
        int idx = firstUnplayed(e.end, t);
        if (idx < 0) return new Place(0, 1, 0f);
        float frac = absFrac(localFrac(e.start, e.end, idx, t), idx, e.startIdx, e.baseFrac);
        return new Place(idx, touchNumber, frac, e.startIdx, e.baseFrac);
    }

    /**
     * Remembers the place and the touch count of a text.
     * @param end   per piece, the time it finishes playing (-1 if it was never given to the player)
     * @param start per piece, the time it began playing (-1 if it was never given to the player)
     * @param startIdx the piece this reading began with, baseFrac how far into it (0 = at its start)
     * @param stopN when the speech was cut off, or 0 if it was not cut off while the service was working
     * @param touches the touch number of this reading (the first reading is touch 1)
     */
    static synchronized void save(String key, int count, long[] end, long[] start, long stopN, long windowMs, int touches,
                                  int startIdx, float baseFrac) {
        long n = now();
        purgeExpired(n);
        MAP.remove(key);
        long t = stopN != 0 ? stopN : n;
        int idx = firstUnplayed(end, t);
        Entry e = new Entry();
        e.count = count;
        e.touches = Math.max(1, touches);
        e.startIdx = startIdx;
        e.baseFrac = baseFrac;
        e.stopN = stopN;
        e.completed = idx < 0;
        e.end = end;
        e.start = start;
        if (!e.completed && startIdx == 0 && baseFrac == 0f && nearlyFinished(start, end, idx, t)) {
            e.completed = true;      // 95 % or more was heard: the text counts as read to the end (the next touch starts again)
        }
        if (!e.completed && stopN != 0 && idx == 0) {
            float frac = absFrac(localFrac(start, end, 0, t), 0, startIdx, baseFrac);
            if (frac < MIN_HEARD_FRAC) {
                // hardly anything was heard: the place is the start, but the touch is still counted
                e.end = new long[count];
                e.start = new long[count];
                java.util.Arrays.fill(e.end, -1L);
                java.util.Arrays.fill(e.start, -1L);
                e.startIdx = 0;
                e.baseFrac = 0f;
            }
        }
        long maxEnd = 0;
        for (long v : end) if (v > maxEnd) maxEnd = v;
        e.expireN = (stopN != 0 ? stopN : Math.max(maxEnd, n)) + windowMs * 1000000L;
        while (MAP.size() >= MAX_ENTRIES) {
            Iterator<Map.Entry<String, Entry>> it = MAP.entrySet().iterator();
            it.next();
            it.remove();
        }
        MAP.put(key, e);
        DebugLog.add(String.format(java.util.Locale.US, "resume: touch %d remembered%s", e.touches,
                e.completed ? " (the text was played to the end)" : ""));
        schedulePurge();
    }

    /** Forgets everything. */
    static synchronized void clearAll() {
        MAP.clear();
    }

    private static void purgeExpired(long n) {
        Iterator<Map.Entry<String, Entry>> it = MAP.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().expireN <= n) it.remove();
        }
    }

    private static synchronized void purgeNow() {
        purgeExpired(now());
        schedulePurge();
    }

    /** Makes sure the memory is really emptied when the time is over, even if nothing else happens. */
    private static void schedulePurge() {
        try {
            if (handler == null) handler = new Handler(Looper.getMainLooper());
            handler.removeCallbacks(PURGE);
            if (MAP.isEmpty()) return;
            long first = Long.MAX_VALUE;
            for (Entry e : MAP.values()) if (e.expireN < first) first = e.expireN;
            long delayMs = Math.max(500L, (first - now()) / 1000000L + 500L);
            handler.postDelayed(PURGE, delayMs);
        } catch (Throwable ignored) { }
    }
}
