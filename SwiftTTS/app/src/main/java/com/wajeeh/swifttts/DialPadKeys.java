package com.wajeeh.swifttts;

import java.util.Locale;

/**
 * The rules of the Dial Pad sounds, in plain Java: is the text that the screen reader sends the name of a dial pad key
 * (the focus moved to it), and which file belongs to that key. Nothing here is stored or logged.
 */
final class DialPadKeys {
    private DialPadKeys() { }

    static final String FOLDER = "Dial Pad Sounds";
    /** The twelve keys; FILES has the file of each one at the same position. */
    static final String KEYS = "1234567890*#";
    static final String[] FILES = {"1.wav", "2.wav", "3.wav", "4.wav", "5.wav", "6.wav", "7.wav", "8.wav", "9.wav",
            "0.wav", "star.wav", "#.wav"};

    // English names only: Urdu or Hindi number words are also everyday words (do = "give") and must not ring.
    private static final String[] WORDS = {"one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "zero",
            "star", "pound"};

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
        if (s.equals("asterisk")) return '*';
        if (s.equals("hash") || s.equals("number sign") || s.equals("pound sign")) return '#';
        for (int i = 0; i < WORDS.length; i++) if (WORDS[i].equals(s)) return KEYS.charAt(i);
        return 0;
    }

    /** What may follow the key's name: its letters, "+", voicemail, or the word "button". */
    private static final String EXTRA = "(?i:[a-z]|abc|def|ghi|jkl|mno|pqrs|tuv|wxyz|plus|voicemail|voice|mail|button|key)"
            + "|\\+|\u0628\u0679\u0646|\u092C\u091F\u0928";

    /** "2", "2, ABC", "0 +, button" or "star". Anything else (a number, a time, a sentence) gives 0. */
    static char keyOfLabel(CharSequence label) {
        if (label == null || label.length() > 40) return 0;
        String[] parts = label.toString().split("[\\s,.]+");
        int first = 0;
        while (first < parts.length && parts[first].length() == 0) first++;
        if (first == parts.length) return 0;
        char key = keyOfWord(parts[first].toLowerCase(Locale.ROOT));
        int next = first + 1;
        if (key == 0 && next < parts.length) {   // "number sign", "pound sign"
            key = keyOfWord((parts[first] + " " + parts[next]).toLowerCase(Locale.ROOT));
            next++;
        }
        if (key == 0) return 0;
        for (int i = next; i < parts.length; i++) if (!parts[i].matches(EXTRA)) return 0;
        return key;
    }
}
