package com.wajeeh.swifttts;

/**
 * "Skip spaces and symbols at the start": removes spaces, tabs, line breaks, invisible characters and pause marks that
 * stand BEFORE the first real content of a text. Nothing after the first real content is ever changed.
 */
final class LeadingSkip {
    private LeadingSkip() { }

    /** Marks that only make a pause or are decoration. Symbols with a meaning (@ # $ % & + = / ...) are not listed. */
    private static final String MARKS =
            ".,;:!?-_*~^|\\\"'`()[]{}<>"
            + "\u00A1\u00AB\u00BB\u00B7\u00BF"                         // inverted marks, angle quotes, middle dot
            + "\u060C\u060D\u061B\u061F\u06D4\u066D\u0640"             // Urdu / Arabic marks and tatweel
            + "\u0964\u0965"                                           // Hindi danda
            + "\u2010\u2011\u2012\u2013\u2014\u2015\u2018\u2019\u201A\u201B\u201C\u201D\u201E\u201F"
            + "\u2022\u2023\u2024\u2025\u2026\u2027\u2039\u203A\u2043\u2212"
            + "\u2190\u2192\u21D2\u2500\u2501\u2502\u2550"             // arrows and lines
            + "\u25A0\u25A1\u25AA\u25AB\u25B6\u25BA\u25C6\u25C7\u25CB\u25CF\u25E6"
            + "\u2605\u2606\u2713\u2714\u279C\u27A4"
            + "\u3001\u3002\u3008\u3009\u300A\u300B\u300C\u300D\u300E\u300F\u3010\u3011"
            + "\uFD3E\uFD3F\uFF01\uFF08\uFF09\uFF0C\uFF0E\uFF1A\uFF1B\uFF1F";

    /** The text from its first real content. If there is no real content at all, the text is returned unchanged. */
    static String strip(String text) {
        if (text == null) return null;
        int n = text.length();
        int i = 0;
        while (i < n) {
            int cp = text.codePointAt(i);
            int next = i + Character.charCount(cp) < n ? text.codePointAt(i + Character.charCount(cp)) : -1;
            if (!skippable(cp, next)) break;
            i += Character.charCount(cp);
        }
        // nothing left (for example the screen reader is on a single "." or "("): it must still be spoken
        return i == 0 || i >= n ? text : text.substring(i);
    }

    private static boolean skippable(int cp, int next) {
        if (Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x0085) return true;
        if (isInvisible(cp)) return true;
        if (next == 0xFE0F || next == 0x20E3) return false;          // part of an emoji, such as a keycap
        if (ScriptRouter.isRealEmoji(cp)) return false;
        if (MARKS.indexOf(cp) < 0) return false;
        // "-5", ".5", "-$5": the sign belongs to the number
        if ((cp == '-' || cp == 0x2212 || cp == '.') && next >= 0
                && (Character.isDigit(next) || Character.getType(next) == Character.CURRENCY_SYMBOL)) return false;
        return true;
    }

    private static boolean isInvisible(int cp) {
        if (cp >= 0x0600 && cp <= 0x0605 || cp == 0x06DD) return false;   // Arabic signs that can be seen
        return Character.getType(cp) == Character.FORMAT || cp == 0x2800 || cp == 0x3164 || cp == 0xFFFC
                || cp == 0xFE0F || cp == 0xFE0E;
    }
}
