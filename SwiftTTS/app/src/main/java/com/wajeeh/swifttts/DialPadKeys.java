package com.wajeeh.swifttts;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * The rules of the Dial Pad sounds, in plain Java: which key was pressed, which file belongs to it, and which speech
 * right after a press is only the name of that key (and so is not read). Nothing here is stored or logged.
 */
final class DialPadKeys {
    private DialPadKeys() { }

    static final String FOLDER = "Dial Pad Sounds";
    /** The twelve keys; FILES has the file of each one at the same position. */
    static final String KEYS = "1234567890*#";
    static final String[] FILES = {"1.wav", "2.wav", "3.wav", "4.wav", "5.wav", "6.wav", "7.wav", "8.wav", "9.wav",
            "0.wav", "star.wav", "#.wav"};

    static final int FROM_CLICK = 0, FROM_TEXT = 1;
    private static final long PAIR_MS = 500;
    private static final long MUTE_MS = 1200;

    private static final String[][] WORDS = {
            {"one", "\u0627\u06CC\u06A9", "\u090F\u0915", "\u0648\u0627\u062D\u062F"},
            {"two", "\u062F\u0648", "\u0926\u094B", "\u0627\u062B\u0646\u0627\u0646"},
            {"three", "\u062A\u06CC\u0646", "\u0924\u0940\u0928", "\u062B\u0644\u0627\u062B\u0629"},
            {"four", "\u0686\u0627\u0631", "\u091A\u093E\u0930", "\u0623\u0631\u0628\u0639\u0629"},
            {"five", "\u067E\u0627\u0646\u0686", "\u092A\u093E\u0902\u091A", "\u062E\u0645\u0633\u0629"},
            {"six", "\u0686\u06BE", "\u091B\u0939", "\u0633\u062A\u0629"},
            {"seven", "\u0633\u0627\u062A", "\u0938\u093E\u0924", "\u0633\u0628\u0639\u0629"},
            {"eight", "\u0622\u0679\u06BE", "\u0906\u0920", "\u062B\u0645\u0627\u0646\u064A\u0629"},
            {"nine", "\u0646\u0648", "\u0928\u094C", "\u062A\u0633\u0639\u0629"},
            {"zero", "\u0635\u0641\u0631", "\u0936\u0942\u0928\u094D\u092F"},
            {"star", "asterisk", "\u0627\u0633\u0679\u0627\u0631"},
            {"pound", "hash", "number sign", "pound sign", "\u06C1\u06CC\u0634"}};

    /** The key of one character (also Urdu, Arabic and Hindi digits), or 0. */
    static char keyOfChar(char c) {
        if (c == '*' || c == '#') return c;
        if (c == '\uFF0A') return '*';
        if (c == '\uFF03') return '#';
        int d = Character.digit(c, 10);
        return d < 0 ? 0 : (char) ('0' + d);
    }

    private static char keyOfWord(String s) {
        if (s.length() == 1) return keyOfChar(s.charAt(0));
        for (int i = 0; i < WORDS.length; i++) {
            for (String w : WORDS[i]) if (w.equals(s)) return KEYS.charAt(i);
        }
        return 0;
    }

    /** The view names used by the Android dialer and dialers built on it: "package:id/seven". */
    static char keyOfViewId(String id) {
        if (id == null) return 0;
        String n = id.substring(id.lastIndexOf('/') + 1);
        String[] names = {"one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "zero", "star", "pound"};
        for (int i = 0; i < names.length; i++) if (names[i].equals(n)) return KEYS.charAt(i);
        return 0;
    }

    /** A key label such as "2", "2, ABC", "0 +", "1, voicemail" or "star". Anything else (a contact, a time) gives 0. */
    static char keyOfLabel(CharSequence label) {
        if (label == null) return 0;
        String s = label.toString().trim();
        if (s.length() == 0 || s.length() > 30) return 0;
        char whole = keyOfWord(trimMarks(s).toLowerCase(Locale.ROOT));
        if (whole != 0) return whole;
        String[] parts = s.split("[\\s,]+");
        if (parts.length == 0) return 0;
        char key = keyOfWord(parts[0].toLowerCase(Locale.ROOT));
        if (key == 0) return 0;
        for (int i = 1; i < parts.length; i++) {
            if (!parts[i].matches("[A-Z]{1,4}|\\+|(?i:plus|voicemail|voice|mail)")) return 0;
        }
        return key;
    }

    private static String trimMarks(String s) {
        int b = s.length();
        while (b > 0 && (s.charAt(b - 1) == '.' || s.charAt(b - 1) == ',')) b--;
        return s.substring(0, b).trim();
    }

    /** Phone and dialer apps only. The lock screen (com.android.systemui) is never one: a PIN must not make tones. */
    static boolean isDialerPackage(String pkg, String defaultDialer) {
        if (pkg == null || pkg.equals("com.android.systemui")) return false;
        if (pkg.equals(defaultDialer)) return true;
        if (pkg.contains("dialer") || pkg.contains("incallui")) return true;
        return pkg.equals("com.android.contacts") || pkg.equals("com.samsung.android.app.contacts")
                || pkg.equals("com.samsung.android.contacts") || pkg.equals("com.huawei.contacts")
                || pkg.equals("com.hihonor.contacts");
    }

    // ---------------- state shared by the accessibility service and the speech service ----------------

    private static final ArrayDeque<long[]>[] WAITING = newQueues();
    private static char mutedKey;
    private static long mutedUntil;

    @SuppressWarnings("unchecked")
    private static ArrayDeque<long[]>[] newQueues() {
        return new ArrayDeque[]{new ArrayDeque<long[]>(), new ArrayDeque<long[]>()};
    }

    /**
     * One press can be reported twice (the button click and the digit appearing in the number box). True for the first
     * report only, so one press plays one tone.
     */
    static synchronized boolean accept(char key, int from, long now) {
        for (ArrayDeque<long[]> q : WAITING) {
            while (!q.isEmpty() && now - q.peekFirst()[1] > PAIR_MS) q.removeFirst();
        }
        for (java.util.Iterator<long[]> it = WAITING[1 - from].iterator(); it.hasNext(); ) {
            if (it.next()[0] == key) {
                it.remove();
                return false;
            }
        }
        WAITING[from].addLast(new long[]{key, now});
        mutedKey = key;
        mutedUntil = now + MUTE_MS;
        return true;
    }

    /** The user moved to something else: everything is spoken again. */
    static synchronized void unmute() {
        mutedUntil = 0;
    }

    /** True only just after a press, and only for text that is nothing but the name of the pressed key. */
    static synchronized boolean shouldMute(CharSequence text, long now) {
        if (now >= mutedUntil || text == null) return false;
        return keyOfLabel(text) == mutedKey;
    }
}
