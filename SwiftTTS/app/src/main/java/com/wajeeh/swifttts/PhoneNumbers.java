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

    // one separator inside a number: spaces and hidden marks, or one dash or dot
    private static final String GAP = "[\\s\\p{Zs}\\p{Cf}]";
    private static final Pattern CANDIDATE = Pattern.compile(
            "(?<![A-Za-z_\\p{Nd}])\\+?\\(?\\p{Nd}+\\)?(?:(?:" + GAP + "*[\\p{Pd}\\u2212.]" + GAP + "*|" + GAP + "*)"
            + "\\(?\\p{Nd}+\\)?)*(?![A-Za-z_\\p{Nd}])");

    // things with digits that are not phone numbers; they are hidden before the search
    private static final Pattern[] NOT_PHONE = {
            // dates and times
            Pattern.compile("(?<![\\p{Nd}./-])(?:\\p{Nd}{4}[-./]\\p{Nd}{1,2}[-./]\\p{Nd}{1,2}"
                    + "|\\p{Nd}{1,2}[-./]\\p{Nd}{1,2}[-./](?:\\p{Nd}{4}|\\p{Nd}{2}))(?![\\p{Nd}/-])"),
            Pattern.compile("\\p{Nd}{1,2}(?::\\p{Nd}{2})+"),
            // money and percent
            Pattern.compile("(?:\\p{Sc}|\\b(?:Rs\\.?|PKR|INR|USD))\\s*\\p{Nd}[\\p{Nd},.]*"),
            Pattern.compile("\\p{Nd}[\\p{Nd},.]*\\s*%"),
            Pattern.compile("(?<![\\p{Nd},])\\p{Nd}{1,3}(?:,\\p{Nd}{2,3})+(?:\\.\\p{Nd}+)?(?![\\p{Nd},])"),
            // IP addresses, decimals, and a small count such as "(2)" after a call
            Pattern.compile("(?<![\\p{Nd}.])(?:\\p{Nd}{1,3}\\.){3}\\p{Nd}{1,3}(?![\\p{Nd}.])"),
            Pattern.compile("(?<![\\p{Nd}.])\\p{Nd}+\\.\\p{Nd}+(?![\\p{Nd}.])"),
            Pattern.compile("\\(\\p{Nd}{1,2}\\)(?!\\s*\\p{Nd})"),
    };

    /** A phone number has at most 15 digits; longer ones are card, account or device numbers. */
    private static final int MAX_DIGITS = 15;

    /** Start and end of every phone number (10 to 15 digits) anywhere in the text. */
    static java.util.List<int[]> soundNumbers(String text) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        if (text == null || text.length() < MIN_DIGITS) return out;
        char[] masked = text.toCharArray();
        for (Pattern p : NOT_PHONE) {
            Matcher m = p.matcher(new String(masked));
            while (m.find()) java.util.Arrays.fill(masked, m.start(), m.end(), 'x');
        }
        // 'x' must not glue to a neighbouring number and hide it
        String clean = new String(masked).replaceAll("x", "|");
        Matcher m = CANDIDATE.matcher(clean);
        while (m.find()) {
            // one group of 10 or more digits is a number by itself; shorter groups together form one number
            java.util.List<int[]> groups = new java.util.ArrayList<>();
            Matcher g = Pattern.compile("[^\\s\\p{Zs}]+").matcher(m.group());
            boolean alone = false;
            while (g.find()) {
                int[] r = {m.start() + g.start(), m.start() + g.end()};
                groups.add(r);
                if (digits(clean, r[0], r[1]) >= MIN_DIGITS) alone = true;
            }
            if (!alone) {
                addIfPhone(out, clean, m.start(), m.end());
                continue;
            }
            for (int i = 0; i < groups.size(); i++) {
                int[] r = groups.get(i);
                if (digits(clean, r[0], r[1]) < MIN_DIGITS) continue;
                int from = r[0];
                if (i > 0 && clean.charAt(groups.get(i - 1)[0]) == '+') from = groups.get(i - 1)[0];
                addIfPhone(out, clean, from, r[1]);
            }
        }
        return out;
    }

    private static void addIfPhone(java.util.List<int[]> out, String s, int from, int to) {
        int n = digits(s, from, to);
        if (n >= MIN_DIGITS && n <= MAX_DIGITS) out.add(new int[]{from, to});
    }

    private static int digits(String s, int from, int to) {
        int n = 0;
        for (int i = from; i < to; ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isDigit(cp)) n++;
        }
        return n;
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
