package com.wajeeh.swifttts;

import java.util.HashMap;
import java.util.Map;

/** The rules for keeping engines awake and recovering them. Plain Java, so they are tested on a normal JDK. */
final class KeepPolicy {

    /** One engine instance gets at most one silent wake-up render in this time (real speech counts as one). */
    static final long PING_GAP_MS = 30000L;
    /** The keep-awake timer never runs faster than this. */
    static final long MIN_TICK_MS = 30000L;
    /** Background recoveries of one engine instance allowed within RECOVER_WINDOW_MS (no endless crash / start loop). */
    static final int MAX_RECOVERIES = 3;
    static final long RECOVER_WINDOW_MS = 60000L;

    /** The engine whose turn it is to read, silent for this long, is started again. */
    static final long NOT_WORKING_MS = 1000L;
    /** "Slow TTS" box: the engine took the text but has made no sound yet; it gets this long. */
    static final long SLOW_MS = 2500L;
    /** The limit of a box that is not ticked. */
    static final long NEVER_MS = Long.MAX_VALUE;

    /** The silence watch works only on a big article (longer than this) with a Force TTS Auto Resume box ticked. */
    static final int ARTICLE_MIN_CHARS = 800;

    /** The same for every language: only the box and the length of the whole text decide. */
    static boolean watchArticle(boolean boxOn, int chars) {
        return boxOn && chars > ARTICLE_MIN_CHARS;
    }

    static final String NO_LANGUAGE = "language not available";

    /** last = time of the last successful render or wake-up of this instance (0 = never). */
    static boolean pingDue(long now, long last) {
        return last == 0 || now - last >= PING_GAP_MS;
    }

    /**
     * A failed piece is asked for again. Its engine is started fresh only if it gave no answer at all. A closed or
     * disconnected engine is found and started again by EngineHub itself; a running engine that reports an error stays.
     */
    static boolean restartOnRetry(boolean timedOut) {
        return timedOut;
    }

    private final Map<String, long[]> recent = new HashMap<>();

    /** True (and counted) if this instance may be started again in the background now. */
    synchronized boolean mayRecover(String key, long now) {
        long[] t = recent.get(key);
        if (t == null) { t = new long[MAX_RECOVERIES]; recent.put(key, t); }
        for (int i = 0; i < t.length; i++) {
            if (t[i] == 0 || now - t[i] >= RECOVER_WINDOW_MS) { t[i] = now; return true; }
        }
        return false;
    }
}
