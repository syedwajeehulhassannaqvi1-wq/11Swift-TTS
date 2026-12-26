package com.wajeeh.swifttts;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Phone numbers in groups": a number with 10 digits or more is written with a comma after every 1, 2, 3 or 4
 * digits, so the voice reads it that many digits at a time. The digits themselves are never changed or removed.
 * Dates such as 2026-11-21 are left alone, and so are decimals such as 12345678.5.
 */
final class PhoneNumbers {
    private PhoneNumbers() { }

    // digits (any script), optionally with a leading +, brackets, and single spaces or hyphens between groups of digits
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\p{Nd}.,])\\+?\\(?\\p{Nd}++\\)?(?:[ \\-]\\(?\\p{Nd}++\\)?)*+(?!\\.\\p{Nd})");

    /** Ten digits or more means a phone number. A shorter number is not a phone number: it is left alone and read quickly, without pauses. */
    static final int MIN_DIGITS = 10;

    /** Marks around a grouped phone number, used to hand it to the language chosen for phone numbers. */
    static final char MARK_START = '\uE000';
    static final char MARK_END = '\uE001';

    static String group(String text, int size) {
        return group(text, size, false, false);
    }

    /**
     * @param mark  put MARK_START / MARK_END around every grouped number
     * @param ascii write the digits as plain 0-9
     */
    static String group(String text, int size, boolean mark, boolean ascii) {
        if (text == null || text.isEmpty()) return text;
        if (size < 1) size = 1;
        if (size > 4) size = 4;
        Matcher m = NUMBER.matcher(text);
        StringBuilder out = null;
        int last = 0;
        while (m.find()) {
            String s = m.group();
            int digits = 0;
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (Character.isDigit(cp)) digits++;
            }
            if (digits < MIN_DIGITS || isDate(s)) continue;
            StringBuilder g = new StringBuilder();
            boolean plus = s.startsWith("+");
            if (plus) g.append('+');
            int n = 0;
            boolean inCode = plus;       // "+92 311 ...": the country code is read on its own
            boolean codeStarted = false;
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (!Character.isDigit(cp)) {
                    if (inCode && codeStarted) {
                        inCode = false;
                        n = 0;
                        if (hasDigitAfter(s, i)) g.append(", ");
                    }
                    continue;
                }
                if (inCode) {
                    codeStarted = true;
                    g.appendCodePoint(ascii ? '0' + Math.max(0, Character.digit(cp, 10)) : cp);
                    continue;
                }
                if (n > 0 && n % size == 0) g.append(", ");
                g.appendCodePoint(ascii ? '0' + Math.max(0, Character.digit(cp, 10)) : cp);
                n++;
            }
            if (out == null) out = new StringBuilder(text.length() + 16);
            out.append(text, last, m.start());
            if (mark) out.append(MARK_START);
            out.append(g);
            if (mark) out.append(MARK_END);
            last = m.end();
        }
        if (out == null) return text;
        out.append(text, last, text.length());
        return out.toString();
    }

    /** Start and end of every number with MIN_DIGITS digits or more (dates are not counted). */
    static java.util.List<int[]> longNumbers(String text) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            String s = m.group();
            int digits = 0;
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (Character.isDigit(cp)) digits++;
            }
            if (digits >= MIN_DIGITS && !isDate(s)) out.add(new int[]{m.start(), m.end()});
        }
        return out;
    }

    // Words a screen reader or a contact screen may add to a phone number. Any other word means ordinary text.
    private static final java.util.Set<String> LABELS = new java.util.HashSet<>(java.util.Arrays.asList(
            "phone", "mobile", "cell", "telephone", "tel", "home", "work", "office", "main", "other", "number", "no",
            "contact", "call", "whatsapp", "fax", "button", "link", "selected", "edit", "editing", "box", "field", "text",
            "\u0641\u0648\u0646", "\u0645\u0648\u0628\u0627\u0626\u0644", "\u0646\u0645\u0628\u0631",
            "\u0631\u0627\u0628\u0637\u06c1", "\u0628\u0679\u0646", "\u0644\u0646\u06a9",
            "\u0647\u0627\u062a\u0641", "\u0631\u0642\u0645", "\u062c\u0648\u0627\u0644",
            "\u092b\u093c\u094b\u0928", "\u092b\u094b\u0928", "\u0928\u0902\u092c\u0930", "\u092c\u091f\u0928"));

    /**
     * Start and end of the number if the whole text is ONE complete phone number (MIN_DIGITS digits or more),
     * alone or with only a label such as "Mobile" or "button". An empty list for everything else.
     */
    static java.util.List<int[]> focusedNumber(String text) {
        java.util.List<int[]> none = new java.util.ArrayList<>();
        java.util.List<int[]> found = longNumbers(text);
        if (found.size() != 1) return none;
        String rest = text.substring(0, found.get(0)[0]) + " " + text.substring(found.get(0)[1]);
        for (int i = 0; i < rest.length(); i++) if (Character.isDigit(rest.charAt(i))) return none;
        for (String w : rest.split("[^\\p{L}\\p{M}]+")) {
            if (!w.isEmpty() && !LABELS.contains(w.toLowerCase(java.util.Locale.ROOT))) return none;
        }
        return found;
    }

    private static boolean hasDigitAfter(String s, int from) {
        for (int i = from; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isDigit(cp)) return true;
        }
        return false;
    }

    private static final Pattern DATE1 = Pattern.compile("\\p{Nd}{4}-\\p{Nd}{1,2}-\\p{Nd}{1,2}");
    private static final Pattern DATE2 = Pattern.compile("\\p{Nd}{1,2}-\\p{Nd}{1,2}-\\p{Nd}{4}");

    private static boolean isDate(String s) {
        return DATE1.matcher(s).matches() || DATE2.matcher(s).matches();
    }
}
