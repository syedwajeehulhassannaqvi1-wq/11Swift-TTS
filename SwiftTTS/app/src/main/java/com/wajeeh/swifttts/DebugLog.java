package com.wajeeh.swifttts;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Small in-memory log (last 1500 lines only, nothing is written to disk). Can be switched off and cleared. */
final class DebugLog {
    // A long article writes one line per piece; 400 lines were overwritten before the log could be shared.
    private static final int MAX = 1500;
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static volatile boolean enabled = true;

    static void setEnabled(boolean on) { enabled = on; }

    static boolean isEnabled() { return enabled; }

    static synchronized void add(String s) {
        if (!enabled) return;
        if (LINES.size() >= MAX) LINES.removeFirst();
        LINES.addLast(FMT.format(new Date()) + "  " + s);
    }

    /** Deletes every log line and returns how many were deleted. */
    static synchronized int clear() {
        int n = LINES.size();
        LINES.clear();
        return n;
    }

    static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        for (String l : LINES) sb.append(l).append('\n');
        return sb.toString();
    }
}
