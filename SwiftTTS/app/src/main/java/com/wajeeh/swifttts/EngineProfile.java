package com.wajeeh.swifttts;

import java.util.ArrayList;
import java.util.List;

/**
 * How one engine app is fed. Every engine uses DEFAULT (exactly the numbers that were hard-coded in SwitcherService before), except the
 * engines that have their own profile below. Today only Eloquence (es.codefactory.eloquencetts) has one.
 *
 * Why Eloquence needs its own profile (see CHANGELOG 3.14): it renders far faster than real time and a piece can only be
 * played after the WHOLE piece is rendered to a file. So its waiting time is made of (a) the length of the first piece, (b) the work that
 * is already queued in the engine in front of it (stale pieces of the text before, after a quick swipe the engine cannot drop a piece that
 * it is already rendering) and (c) the first call after the engine was started, which is slower than every later call.
 */
final class EngineProfile {

    static final String ELOQUENCE_PKG = "es.codefactory.eloquencetts";

    final String name;
    /** Pieces handed to the engine and not finished yet (more pieces than this wait their turn in the service, not in the engine). */
    final int lookahead;
    final int firstChunk;
    final int secondChunk;
    final int maxChunk;
    final int tinyTail;
    /** Cut the first piece at a sentence or clause end even if the whole text would fit in one piece. */
    final boolean eagerFirstCut;
    /** Shortest text for which that early cut is made. */
    final int eagerFirstMin;
    /** Later pieces are given to the engine from a worker thread, so the piece that is ready is never held up by them. */
    final boolean asyncSubmit;
    /** One tiny silent render (and the audio conversion) right after the engine started, so the first real text is not the one that pays for it. */
    final boolean warmUp;

    private EngineProfile(String name, int lookahead, int firstChunk, int secondChunk, int maxChunk, int tinyTail,
                          boolean eagerFirstCut, int eagerFirstMin, boolean asyncSubmit, boolean warmUp) {
        this.name = name;
        this.lookahead = lookahead;
        this.firstChunk = firstChunk;
        this.secondChunk = secondChunk;
        this.maxChunk = maxChunk;
        this.tinyTail = tinyTail;
        this.eagerFirstCut = eagerFirstCut;
        this.eagerFirstMin = eagerFirstMin;
        this.asyncSubmit = asyncSubmit;
        this.warmUp = warmUp;
    }

    /** What every engine got before version 3.14. Not to be changed: other engines must behave exactly as before. */
    static final EngineProfile DEFAULT = new EngineProfile("default", 5, 100, 200, 320, 60, false, 0, false, false);

    static final EngineProfile ELOQUENCE = new EngineProfile("eloquence", 2, 80, 140, 200, 40, true, 70, true, true);

    static final String GOOGLE_PKG = "com.google.android.tts";

    /**
     * Google TTS renders Urdu (and other online voices) over the network, and a call can fail for a moment (network error, time-out,
     * synthesis error). Before 3.15 such a piece was skipped (a hole in the speech). For this engine the piece is asked for once more.
     */
    static boolean retriesTransientErrors(String pkg) {
        return GOOGLE_PKG.equals(pkg);
    }

    static boolean isTransientError(int code) {
        return code == android.speech.tts.TextToSpeech.ERROR_NETWORK
                || code == android.speech.tts.TextToSpeech.ERROR_NETWORK_TIMEOUT
                || code == android.speech.tts.TextToSpeech.ERROR_SYNTHESIS
                || code == 0;      // 0 = the engine reported a failure without a code
    }

    static EngineProfile forPackage(String pkg) {
        return ELOQUENCE_PKG.equals(pkg) ? ELOQUENCE : DEFAULT;
    }

    // ---------------- cutting a text into pieces ----------------

    private static boolean sentenceEnd(char c) {
        return c == '.' || c == '!' || c == '?' || c == '\n' || c == '\u06D4' || c == '\u061F'
                || c == '\u0964' || c == '\u0965' || c == '\u3002' || c == '\uFF01' || c == '\uFF1F';
    }

    private static boolean clauseEnd(char c) {
        return c == ',' || c == ';' || c == ':' || c == '\u060C' || c == '\u061B'
                || c == '\uFF0C' || c == '\u3001' || c == '\uFF1B';
    }

    private static boolean closer(char d) {
        return d == '"' || d == '\'' || d == ')' || d == ']' || d == '\u201D' || d == '\u2019';
    }

    /**
     * True if the mark at rest[i] really ends a sentence / clause. The marks of languages that are written without a space after them
     * (Chinese, Arabic, Hindi marks, a line break) always do. A plain mark ( . , ; : ! ? ) does only if a space or the end of the text
     * follows it (closing quotes and brackets may come in between), so "3.5", "1,000", "12:30" and "e.g.x" are never cut.
     */
    private static boolean realEnd(String rest, int i) {
        char c = rest.charAt(i);
        boolean plain = c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?';
        if (!plain) return true;
        int n = rest.length(), j = i + 1;
        while (j < n && closer(rest.charAt(j))) j++;
        return j >= n || Character.isWhitespace(rest.charAt(j));
    }

    /** The end (exclusive) of the real mark at rest[i], with the closing quotes / brackets that belong to it. */
    private static int endOf(String rest, int i) {
        int n = rest.length(), j = i + 1;
        while (j < n && closer(rest.charAt(j))) j++;
        return j;
    }

    /**
     * A cut at a real sentence end (else a real clause end) within [max/3, max), or -1. The cut is never at a space in the middle of a
     * sentence (that would give the voice a falling, "finished" tone in the middle of it).
     */
    static int punctuationCut(String rest, int max) {
        int lim = Math.min(max, rest.length());
        int clause = -1;
        for (int i = lim - 1; i >= max / 3; i--) {
            char c = rest.charAt(i);
            if (sentenceEnd(c)) { if (realEnd(rest, i)) return endOf(rest, i); }
            else if (clause < 0 && clauseEnd(c) && realEnd(rest, i)) clause = endOf(rest, i);
        }
        return clause;
    }

    /** Where to cut `rest` so that the first part is at most about `max` characters: sentence end, else clause end, else a space, else `max`. */
    static int cutPoint(String rest, int max) {
        int cut = punctuationCut(rest, max);
        if (cut < 0) {
            int lim = Math.min(max, rest.length());
            for (int i = lim - 1; i >= max / 3; i--) {
                if (Character.isWhitespace(rest.charAt(i))) { cut = i + 1; break; }
            }
        }
        if (cut < 0) cut = Math.min(max, rest.length());
        // never split a surrogate pair
        if (cut < rest.length() && Character.isLowSurrogate(rest.charAt(cut))) cut++;
        return cut;
    }

    /** Like chunk(), but the first piece is at most firstChunk and the second at most secondChunk characters (and, with eagerFirstCut, the first piece is cut early). */
    List<String> chunkFirst(String s) {
        List<String> out = new ArrayList<>();
        String rest = s;
        int k0 = 0;
        if (eagerFirstCut && rest.length() >= eagerFirstMin) {
            int cut = punctuationCut(rest, firstChunk);
            // a leftover that is tiny would be a piece of its own, so no early cut then
            if (cut > 0 && rest.length() - cut >= tinyTail) {
                out.add(rest.substring(0, cut));
                rest = rest.substring(cut);
                k0 = 1;
            }
        }
        int[] limits = {firstChunk, secondChunk};
        for (int k = k0; k < limits.length && rest.length() > limits[k] + tinyTail; k++) {
            int cut = cutPoint(rest, limits[k]);
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut);
        }
        out.addAll(chunk(rest));
        return out;
    }

    /** Splits long text at sentence/clause ends so the first words are spoken sooner. */
    List<String> chunk(String s) {
        List<String> out = new ArrayList<>();
        String rest = s;
        while (rest.length() > maxChunk) {
            int cut = cutPoint(rest, maxChunk);
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut);
        }
        if (!rest.isEmpty()) {
            // A very short leftover is joined to the piece before it (same language), so no tiny piece is sent to an
            // engine on its own: tiny pieces are the ones whose first and last letters get clipped.
            int n = out.size();
            if (n > 0 && rest.length() < tinyTail && out.get(n - 1).length() + rest.length() <= maxChunk + tinyTail) {
                out.set(n - 1, out.get(n - 1) + rest);
            } else {
                out.add(rest);
            }
        }
        return out;
    }
}
