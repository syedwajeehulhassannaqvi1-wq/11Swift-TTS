package com.wajeeh.swifttts;

import java.util.HashMap;

/**
 * "Punctuation and Symbols": how much of the punctuation and the symbols of a text is read aloud, and where the voice pauses.
 *
 *   0 Engine decides  the text is not touched (the voice engine reads or skips symbols and pauses as it likes)
 *   1 None            no symbol is read and the voice makes NO pause for punctuation: every symbol, every . , ; : ! ? and every
 *                     line break becomes a space, so the text runs on without stops (a dot or comma inside a number and the
 *                     colon of a time stay: 3.5  1,000  10:30)
 *   2 Some            the symbols that change the meaning are read by name: @ # $ % & + = < > degree and money signs.
 *                     Sentence punctuation is kept only for the pauses, and never more than ONE mark in a row (!!! ... ?! become one),
 *                     a semicolon, colon or ellipsis becomes a short comma pause, and a space before a mark is removed
 *   3 Most            Some, and also / \ * _ ~ ^ | brackets, quotes, dashes, bullets, arrows, x / signs, copyright signs
 *   4 All             everything above, and also . , ; : ! ? are said by name ("dot", "comma", "question mark"); no pause mark is left
 *
 * The names are in the language of the voice that reads the text (English, Urdu, Arabic, Hindi; every other language
 * gets the English names). A dot or comma between two digits (3.5, 1,000) is never named, so numbers stay numbers.
 * Emoji are not touched here (they have their own setting).
 */
final class Symbols {
    private Symbols() { }

    static final int ENGINE = 0, NONE = 1, SOME = 2, MOST = 3, ALL = 4;

    /** The five choices, in the order of the combo box. */
    static final String[] LEVEL_NAMES = {
            "Engine decides (no processing)",
            "None (no symbol is read)",
            "Some",
            "Most",
            "All"
    };

    private static final class Sym {
        final int level;
        final String[] names;   // en, ur, ar, hi
        Sym(int level, String[] names) { this.level = level; this.names = names; }
    }

    private static final HashMap<Integer, Sym> TABLE = new HashMap<>();

    private static void add(String chars, int level, String en, String ur, String ar, String hi) {
        Sym s = new Sym(level, new String[]{en, ur, ar, hi});
        for (int i = 0; i < chars.length(); i++) TABLE.put((int) chars.charAt(i), s);
    }

    static {
        add("@", 2, "at", "\u0627\u06CC\u0679", "\u0622\u062A", "\u0910\u091F");
        add("#", 2, "hash", "\u06C1\u06CC\u0634", "\u0647\u0627\u0634", "\u0939\u0948\u0936");
        add("$", 2, "dollar", "\u0688\u0627\u0644\u0631", "\u062F\u0648\u0644\u0627\u0631", "\u0921\u0949\u0932\u0930");
        add("\u20AC", 2, "euro", "\u06CC\u0648\u0631\u0648", "\u064A\u0648\u0631\u0648", "\u092F\u0942\u0930\u094B");
        add("\u00A3", 2, "pound", "\u067E\u0627\u0624\u0646\u0688", "\u062C\u0646\u064A\u0647", "\u092A\u093E\u0909\u0902\u0921");
        add("\u00A5", 2, "yen", "\u06CC\u0646", "\u064A\u0646", "\u092F\u0947\u0928");
        add("\u20B9", 2, "rupee", "\u0631\u0648\u067E\u06CC\u06C1", "\u0631\u0648\u0628\u064A\u0629", "\u0930\u0941\u092A\u092F\u093E");
        add("%", 2, "percent", "\u0641\u06CC\u0635\u062F", "\u0628\u0627\u0644\u0645\u0626\u0629", "\u092A\u094D\u0930\u0924\u093F\u0936\u0924");
        add("&", 2, "and", "\u0627\u06CC\u0646\u0688", "\u0622\u0646\u062F", "\u090F\u0902\u0921");
        add("+", 2, "plus", "\u067E\u0644\u0633", "\u0632\u0627\u0626\u062F", "\u092A\u094D\u0932\u0938");
        add("=", 2, "equals", "\u0628\u0631\u0627\u0628\u0631", "\u064A\u0633\u0627\u0648\u064A", "\u092C\u0930\u093E\u092C\u0930");
        add("<", 2, "less than", "\u0633\u06D2 \u0686\u06BE\u0648\u0679\u0627", "\u0623\u0635\u063A\u0631 \u0645\u0646", "\u0938\u0947 \u091B\u094B\u091F\u093E");
        add(">", 2, "greater than", "\u0633\u06D2 \u0628\u0691\u0627", "\u0623\u0643\u0628\u0631 \u0645\u0646", "\u0938\u0947 \u092C\u0921\u093C\u093E");
        add("\u00B0", 2, "degree", "\u0688\u06AF\u0631\u06CC", "\u062F\u0631\u062C\u0629", "\u0921\u093F\u0917\u094D\u0930\u0940");
        add("/", 3, "slash", "\u0633\u0644\u06CC\u0634", "\u0634\u0631\u0637\u0629 \u0645\u0627\u0626\u0644\u0629", "\u0938\u094D\u0932\u0948\u0936");
        add("\\", 3, "backslash", "\u0628\u06CC\u06A9 \u0633\u0644\u06CC\u0634", "\u0634\u0631\u0637\u0629 \u0645\u0627\u0626\u0644\u0629 \u0639\u0643\u0633\u064A\u0629", "\u092C\u0948\u0915\u0938\u094D\u0932\u0948\u0936");
        add("*", 3, "star", "\u0633\u0679\u0627\u0631", "\u0646\u062C\u0645\u0629", "\u0938\u094D\u091F\u093E\u0930");
        add("_", 3, "underscore", "\u0627\u0646\u0688\u0631 \u0633\u06A9\u0648\u0631", "\u0634\u0631\u0637\u0629 \u0633\u0641\u0644\u064A\u0629", "\u0905\u0902\u0921\u0930\u0938\u094D\u0915\u094B\u0930");
        add("~", 3, "tilde", "\u0679\u0644\u0688\u0627", "\u062A\u0644\u062F\u0629", "\u091F\u093F\u0932\u094D\u0921");
        add("^", 3, "caret", "\u06A9\u06CC\u0631\u0679", "\u0639\u0644\u0627\u0645\u0629 \u0627\u0644\u0625\u0642\u062D\u0627\u0645", "\u0915\u0948\u0930\u0947\u091F");
        add("|\u00A6\u2016\u2223\uFF5C\uFE31", 3, "bar", "\u0628\u0627\u0631", "\u0634\u0631\u064A\u0637", "\u092C\u093E\u0930");
        add("([{", 3, "open bracket", "\u0628\u0631\u06CC\u06A9\u0679 \u06A9\u06BE\u0648\u0644\u06CC\u06BA", "\u0641\u062A\u062D \u0642\u0648\u0633", "\u092C\u094D\u0930\u0948\u0915\u0947\u091F \u0916\u094B\u0932\u0947\u0902");
        add(")]}", 3, "close bracket", "\u0628\u0631\u06CC\u06A9\u0679 \u0628\u0646\u062F", "\u0625\u063A\u0644\u0627\u0642 \u0642\u0648\u0633", "\u092C\u094D\u0930\u0948\u0915\u0947\u091F \u092C\u0902\u0926");
        add("\"\u201C\u201D\u201E\u201F\u00AB\u00BB\u2039\u203A\u2018\u2019\u201A'", 3, "quote", "\u06A9\u0648\u0679", "\u0627\u0642\u062A\u0628\u0627\u0633", "\u0915\u094B\u091F");
        add("-\u2010\u2011\u2013\u2014", 3, "dash", "\u0688\u06CC\u0634", "\u0634\u0631\u0637\u0629", "\u0921\u0948\u0936");
        add("\u2605\u2606", 3, "star", "\u0633\u062A\u0627\u0631\u06C1", "\u0646\u062C\u0645\u0629", "\u0938\u093F\u0924\u093E\u0930\u093E");
        add("\u2713\u2714", 3, "check mark", "\u0635\u062D\u06CC\u062D \u06A9\u0627 \u0646\u0634\u0627\u0646", "\u0639\u0644\u0627\u0645\u0629 \u0635\u062D", "\u0938\u0939\u0940 \u0915\u093E \u0928\u093F\u0936\u093E\u0928");
        add("\u2717\u2718", 3, "cross mark", "\u063A\u0644\u0637 \u06A9\u0627 \u0646\u0634\u0627\u0646", "\u0639\u0644\u0627\u0645\u0629 \u062E\u0637\u0623", "\u0917\u0932\u0924 \u0915\u093E \u0928\u093F\u0936\u093E\u0928");
        add("\u2022\u00B7\u2023\u25E6\u25AA", 3, "bullet", "\u0628\u0644\u0679", "\u0646\u0642\u0637\u0629", "\u092C\u0941\u0932\u0947\u091F");
        add("\u00D7", 3, "times", "\u0636\u0631\u0628", "\u0636\u0631\u0628 \u0641\u064A", "\u0917\u0941\u0923\u093E");
        add("\u00F7", 3, "divided by", "\u062A\u0642\u0633\u06CC\u0645", "\u0642\u0633\u0645\u0629", "\u092D\u093E\u0917");
        add("\u00B1", 3, "plus or minus", "\u067E\u0644\u0633 \u0645\u0627\u0626\u0646\u0633", "\u0632\u0627\u0626\u062F \u0623\u0648 \u0646\u0627\u0642\u0635", "\u092A\u094D\u0932\u0938 \u092E\u093E\u0907\u0928\u0938");
        add("\u2260", 3, "not equal", "\u0628\u0631\u0627\u0628\u0631 \u0646\u06C1\u06CC\u06BA", "\u0644\u0627 \u064A\u0633\u0627\u0648\u064A", "\u092C\u0930\u093E\u092C\u0930 \u0928\u0939\u0940\u0902");
        add("\u2264", 3, "less than or equal", "\u0686\u06BE\u0648\u0679\u0627 \u06CC\u0627 \u0628\u0631\u0627\u0628\u0631", "\u0623\u0635\u063A\u0631 \u0645\u0646 \u0623\u0648 \u064A\u0633\u0627\u0648\u064A", "\u091B\u094B\u091F\u093E \u092F\u093E \u092C\u0930\u093E\u092C\u0930");
        add("\u2265", 3, "greater than or equal", "\u0628\u0691\u0627 \u06CC\u0627 \u0628\u0631\u0627\u0628\u0631", "\u0623\u0643\u0628\u0631 \u0645\u0646 \u0623\u0648 \u064A\u0633\u0627\u0648\u064A", "\u092C\u0921\u093C\u093E \u092F\u093E \u092C\u0930\u093E\u092C\u0930");
        add("\u221E", 3, "infinity", "\u0644\u0627\u0645\u062D\u062F\u0648\u062F", "\u0644\u0627\u0646\u0647\u0627\u064A\u0629", "\u0905\u0928\u0902\u0924");
        add("\u2192", 3, "right arrow", "\u062F\u0627\u0626\u06CC\u06BA \u062A\u06CC\u0631", "\u0633\u0647\u0645 \u0644\u0644\u064A\u0645\u064A\u0646", "\u0926\u093E\u092F\u093E\u0902 \u0924\u0940\u0930");
        add("\u2190", 3, "left arrow", "\u0628\u0627\u0626\u06CC\u06BA \u062A\u06CC\u0631", "\u0633\u0647\u0645 \u0644\u0644\u064A\u0633\u0627\u0631", "\u092C\u093E\u092F\u093E\u0902 \u0924\u0940\u0930");
        add("\u2191", 3, "up arrow", "\u0627\u0648\u067E\u0631 \u062A\u06CC\u0631", "\u0633\u0647\u0645 \u0644\u0623\u0639\u0644\u0649", "\u090A\u092A\u0930 \u0924\u0940\u0930");
        add("\u2193", 3, "down arrow", "\u0646\u06CC\u0686\u06D2 \u062A\u06CC\u0631", "\u0633\u0647\u0645 \u0644\u0623\u0633\u0641\u0644", "\u0928\u0940\u091A\u0947 \u0924\u0940\u0930");
        add("\u00A9", 3, "copyright", "\u06A9\u0627\u067E\u06CC \u0631\u0627\u0626\u0679", "\u062D\u0642\u0648\u0642 \u0627\u0644\u0646\u0634\u0631", "\u0915\u0949\u092A\u0940\u0930\u093E\u0907\u091F");
        add("\u00AE", 3, "registered", "\u0631\u062C\u0633\u0679\u0631\u0688", "\u0645\u0633\u062C\u0644\u0629", "\u0930\u091C\u093F\u0938\u094D\u091F\u0930\u094D\u0921");
        add("\u2122", 3, "trademark", "\u0679\u0631\u06CC\u0688 \u0645\u0627\u0631\u06A9", "\u0639\u0644\u0627\u0645\u0629 \u062A\u062C\u0627\u0631\u064A\u0629", "\u091F\u094D\u0930\u0947\u0921\u092E\u093E\u0930\u094D\u0915");
        add("\u00A7", 3, "section", "\u0633\u06CC\u06A9\u0634\u0646", "\u0642\u0633\u0645", "\u0938\u0947\u0915\u094D\u0936\u0928");
        add("\u00B6", 3, "paragraph", "\u067E\u06CC\u0631\u0627\u06AF\u0631\u0627\u0641", "\u0641\u0642\u0631\u0629", "\u092A\u0948\u0930\u093E\u0917\u094D\u0930\u093E\u092B");
        add(".", 4, "dot", "\u0688\u0627\u0679", "\u0646\u0642\u0637\u0629", "\u0921\u0949\u091F");
        add(",\u060C\u3001\uFF0C", 4, "comma", "\u06A9\u0627\u0645\u0627", "\u0641\u0627\u0635\u0644\u0629", "\u0915\u0949\u092E\u093E");
        add(";\u061B\uFF1B", 4, "semicolon", "\u0633\u06CC\u0645\u06CC \u06A9\u0648\u0644\u0646", "\u0641\u0627\u0635\u0644\u0629 \u0645\u0646\u0642\u0648\u0637\u0629", "\u0938\u0947\u092E\u0940\u0915\u094B\u0932\u0928");
        add(":\uFF1A", 4, "colon", "\u06A9\u0648\u0644\u0646", "\u0646\u0642\u0637\u062A\u0627\u0646", "\u0915\u094B\u0932\u0928");
        add("!\uFF01", 4, "exclamation mark", "\u0639\u0644\u0627\u0645\u062A \u062A\u0639\u062C\u0628", "\u0639\u0644\u0627\u0645\u0629 \u062A\u0639\u062C\u0628", "\u0935\u093F\u0938\u094D\u092E\u092F \u091A\u093F\u0939\u094D\u0928");
        add("?\u061F\uFF1F", 4, "question mark", "\u0633\u0648\u0627\u0644\u06CC\u06C1 \u0646\u0634\u0627\u0646", "\u0639\u0644\u0627\u0645\u0629 \u0627\u0633\u062A\u0641\u0647\u0627\u0645", "\u092A\u094D\u0930\u0936\u094D\u0928 \u091A\u093F\u0939\u094D\u0928");
        add("\u06D4\u0964\u0965\u3002", 4, "full stop", "\u0641\u0644 \u0627\u0633\u0679\u0627\u067E", "\u0646\u0642\u0637\u0629", "\u092A\u0942\u0930\u094D\u0923 \u0935\u093F\u0930\u093E\u092E");
        add("\u2026", 4, "ellipsis", "\u062A\u06CC\u0646 \u0646\u0642\u0637\u06D2", "\u0639\u0644\u0627\u0645\u0629 \u062D\u0630\u0641", "\u0924\u0940\u0928 \u092C\u093F\u0902\u0926\u0941");
    }

    private static int nameIndex(Lang lang) {
        if (lang == null) return 0;
        String c = lang.code;
        if ("ur".equals(c)) return 1;
        if ("ar".equals(c)) return 2;
        if ("hi".equals(c)) return 3;
        return 0;
    }

    /** Sentence punctuation: kept for the pauses when it is not read by name. */
    private static boolean isPause(int cp) {
        switch (cp) {
            case '.': case ',': case ';': case ':': case '!': case '?':
            case 0x060C: case 0x061B: case 0x061F: case 0x06D4: case 0x0964: case 0x0965:
            case 0x2026: case 0x3002: case 0xFF0C: case 0x3001: case 0xFF01: case 0xFF1F: case 0xFF1B: case 0xFF1A:
                return true;
            default:
                return false;
        }
    }

    private static boolean isDigit(int cp) {
        return cp >= 0 && Character.isDigit(cp);
    }

    private static boolean isNewline(int cp) {
        return cp == '\n' || cp == '\r' || cp == 0x2028 || cp == 0x2029 || cp == 0x0085;
    }

    /** A closing quote or bracket that may stand between a sentence mark and the space after it. */
    private static boolean isCloser(int cp) {
        return cp == '"' || cp == '\'' || cp == ')' || cp == ']' || cp == '}' || cp == 0xBB || cp == 0x201D
                || cp == 0x2019 || cp == 0x203A;
    }

    /** Is the sentence mark at index i a real clause / sentence end (followed by a space or the end, after other marks)? */
    private static boolean isBoundary(String text, int i) {
        int n = text.length();
        int j = i + Character.charCount(text.codePointAt(i));
        while (j < n) {
            int c = text.codePointAt(j);
            if (isPause(c) || isCloser(c)) { j += Character.charCount(c); continue; }
            return Character.isWhitespace(c);
        }
        return true;
    }

    /** The mark that is kept for a pause: , ; : and the ellipsis give a short comma pause, the others stay as they are. */
    private static int normMark(int cp) {
        switch (cp) {
            case ',': case 0x060C: case 0x3001: case 0xFF0C:
            case ';': case 0x061B: case 0xFF1B:
            case ':': case 0xFF1A:
            case 0x2026:
                return ',';
            default:
                return cp;
        }
    }

    /** Strength of a pause mark: a question or exclamation mark beats a full stop, which beats a comma. */
    private static int rank(int mark) {
        if (mark == '?' || mark == 0x061F || mark == 0xFF1F || mark == '!' || mark == 0xFF01) return 3;
        if (mark == ',') return 1;
        return 2;
    }

    private static void flushPause(StringBuilder out, int mark) {
        int e = out.length();
        while (e > 0 && out.charAt(e - 1) == ' ') e--;     // no space before the mark
        out.setLength(e);
        out.appendCodePoint(mark);
    }

    // ------------------------------------------------------------------ sanitize (before the text is cut into pieces)

    private static boolean isInvisible(int cp) {
        return cp == 0x00AD || cp == 0x200B || cp == 0x200E || cp == 0x200F || (cp >= 0x202A && cp <= 0x202E)
                || (cp >= 0x2060 && cp <= 0x2064) || (cp >= 0x2066 && cp <= 0x2069) || cp == 0xFEFF || cp == 0xFFFC
                || cp == 0xFFFD || (cp >= 0x80 && cp <= 0x9F && cp != 0x85) || (cp < 0x20 && cp != '\n' && cp != '\t' && cp != '\r')
                || cp == 0x7F;
    }

    /** Symbols that are only decoration (frames, shapes, braille, dingbats, most arrows). They are never read at any level. */
    private static boolean isDecorative(int cp, int level) {
        if (ScriptRouter.isRealEmoji(cp)) return false;
        if (cp == 0xA6 || cp == 0x2016 || cp == 0x2223 || cp == 0xFF5C || cp == 0xFE31) return level < MOST;   // vertical bars: named at Most, otherwise removed
        if (cp == 0x2605 || cp == 0x2606 || cp == 0x2713 || cp == 0x2714 || cp == 0x2717 || cp == 0x2718) return level < MOST;
        if (cp == 0x2190 || cp == 0x2191 || cp == 0x2192 || cp == 0x2193) return level < MOST;       // the four arrows are named at Most
        if (cp == 0x2122 || cp == 0xA9 || cp == 0xAE) return false;                                 // trademark, copyright, registered
        if (cp == 0x203B || cp == 0x2042 || cp == 0x3012 || cp == 0x3013 || cp == 0x3020) return true;   // reference mark, asterism, postal / geta marks
        if ((cp >= 0xE000 && cp <= 0xF8FF) || (cp >= 0x1F780 && cp <= 0x1F7FF) || (cp >= 0x1FB00 && cp <= 0x1FBFF)) return true;   // private use, shapes, block graphics
        return (cp >= 0x2190 && cp <= 0x21FF) || (cp >= 0x2300 && cp <= 0x23FF) || (cp >= 0x2500 && cp <= 0x25FF)
                || (cp >= 0x2600 && cp <= 0x27BF) || (cp >= 0x27F0 && cp <= 0x27FF) || (cp >= 0x2800 && cp <= 0x28FF)
                || (cp >= 0x2900 && cp <= 0x297F) || (cp >= 0x2B00 && cp <= 0x2BFF);
    }

    /** Marks that people repeat to draw a line or to stress a word (-----, =====, *****, ....., !!!!!). */
    private static boolean isRepeatable(int cp) {
        switch (cp) {
            case '-': case '=': case '_': case '*': case '~': case '#': case '+': case '|': case '/': case '\\': case '<':
            case '>': case '^': case '.': case 0xA6: case 0x2016: case 0x2223: case 0xFF5C: case 0xFE31: case '!': case '?': case ',': case ';': case ':': case '\'': case '"':
            case 0x060C: case 0x061B: case 0x061F: case 0x06D4: case 0x2026: case 0x2013: case 0x2014: case 0x2022:
            case 0x0964: case 0x0965:
                return true;
            default:
                return false;
        }
    }

    private static boolean isSeparatorChar(int cp) {
        return Character.isWhitespace(cp) || (isRepeatable(cp) && cp != '?' && cp != '!') || cp == '(' || cp == ')'
                || cp == '[' || cp == ']' || cp == '{' || cp == '}' || cp == '&' || cp == '@' || cp == '%' || cp == '$';
    }

    /**
     * Runs FIRST, before the text is cut into pieces and sent to the voices, at EVERY level (also "Engine decides"), so that a text
     * with symbols does not become many tiny pieces and no engine has to stall on them:
     *  - invisible and control characters are removed;
     *  - decoration (frames, shapes, braille, dingbats, most arrows) becomes a space;
     *  - a mark repeated three or more times (-----, =====, !!!!!, ?????) becomes one mark (dots: three at most);
 *  - four or more different marks in a row (?!?!?!, -=-=-=, - - - -) become one mark;
     *  - a line that only has such marks is dropped.
     * A very short text (a single symbol read by word navigation) is left as it is.
     */
    static String sanitize(String text, int level) {
        if (text == null || text.isEmpty()) return text;
        if (text.trim().length() <= 6) return text;
        int n = text.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            int cp = text.codePointAt(i);
            int len = Character.charCount(cp);
            int next = i + len < n ? text.codePointAt(i + len) : -1;
            if (isInvisible(cp)) { i += len; continue; }
            if (isDecorative(cp, level) && !(ScriptRouter.isTextSymbol(cp) && next == 0xFE0F)) {
                out.append(' ');
                i += len;
                continue;
            }
            if (isRepeatable(cp)) {
                int j = i + len, run = 1;
                while (j < n && text.codePointAt(j) == cp) { j += Character.charCount(cp); run++; }
                if (run >= 3) {
                    int keep = (cp == '.' || cp == 0x2026) ? 3 : 1;
                    for (int k = 0; k < keep; k++) out.appendCodePoint(cp == 0x2026 ? '.' : cp);
                    i = j;
                    continue;
                }
            }
            if (isRepeatable(cp)) {
                // a row of DIFFERENT marks (?!?!?!  -=-=-=  . , . ,  - - - -  ): four or more marks in a row, with at most one space
                // between them, become one mark, so no engine has to say or pause for every one of them
                int j = i, marks = 0, firstMark = cp;
                boolean allDots = true;
                while (j < n) {
                    int c = text.codePointAt(j);
                    if (isRepeatable(c)) {
                        marks++;
                        if (c != '.' && c != 0x2026) allDots = false;
                        j += Character.charCount(c);
                    } else if (c == ' ' && j + 1 < n && isRepeatable(text.codePointAt(j + 1))) {
                        j++;
                    } else {
                        break;
                    }
                }
                if (marks >= 4) {
                    int keep = allDots ? 3 : 1;
                    for (int k = 0; k < keep; k++) out.appendCodePoint(allDots ? '.' : firstMark);
                    i = j;
                    continue;
                }
            }
            out.appendCodePoint(cp);
            i += len;
        }
        // lines that only have marks and spaces (separator lines) are dropped
        String s = out.toString();
        if (s.indexOf('\n') < 0) return s;
        StringBuilder res = new StringBuilder(s.length());
        int ls = 0;
        while (ls <= s.length()) {
            int le = s.indexOf('\n', ls);
            if (le < 0) le = s.length();
            boolean drop = le > ls;
            boolean any = false;
            for (int k = ls; k < le && drop; ) {
                int c = s.codePointAt(k);
                if (!Character.isWhitespace(c)) any = true;
                if (!isSeparatorChar(c)) drop = false;
                k += Character.charCount(c);
            }
            if (!any) drop = false;
            if (!drop) res.append(s, ls, le);
            if (le < s.length()) res.append('\n');
            ls = le + 1;
        }
        return res.toString();
    }

    /** Applies the chosen level to a piece of text that is read by `lang`. */
    static String apply(String text, int level, Lang lang) {
        if (text == null || level <= ENGINE || text.isEmpty()) return text;
        final int idx = nameIndex(lang);
        final boolean keepPauses = level == SOME || level == MOST;   // None: no pause at all. All: the marks are said.
        int n = text.length();
        StringBuilder out = new StringBuilder(n + 16);
        int pendMark = 0, pendRank = 0;
        int i = 0;
        while (i < n) {
            int cp = text.codePointAt(i);
            int len = Character.charCount(cp);
            int prev = i > 0 ? text.codePointBefore(i) : -1;
            int next = i + len < n ? text.codePointAt(i + len) : -1;
            boolean newline = isNewline(cp);
            boolean space = !newline && Character.isWhitespace(cp);

            // Some / Most: a sentence mark that ends a clause waits; several marks in a row become one
            if (keepPauses && isPause(cp) && !(isDigit(prev) && isDigit(next)) && isBoundary(text, i)) {
                int m = normMark(cp);
                int r = rank(m);
                if (r > pendRank) { pendMark = m; pendRank = r; }
                i += len;
                continue;
            }
            if (pendMark != 0) {
                if (space) { i += len; continue; }        // the spaces around a pause mark are dropped (one is added after it)
                flushPause(out, pendMark);
                pendMark = 0;
                pendRank = 0;
                if (!newline) out.append(' ');
            }

            int type = Character.getType(cp);
            if (Character.isLetterOrDigit(cp) || type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK
                    || cp == 0x0640 || cp == 0x200C || cp == 0x200D || cp == 0xFE0F || ScriptRouter.isRealEmoji(cp)
                    || (ScriptRouter.isTextSymbol(cp) && next == 0xFE0F)) {
                out.appendCodePoint(cp);
            } else if (newline) {
                if (level == NONE) out.append(' '); else out.appendCodePoint(cp);   // None: a line break is no pause either
            } else if (space) {
                out.appendCodePoint(cp);
            } else if ((cp == '\'' || cp == 0x2019) && prev >= 0 && next >= 0 && Character.isLetter(prev) && Character.isLetter(next)) {
                out.appendCodePoint(cp);                       // don't, it's: part of the word
            } else if ((cp == '.' || cp == ',' || cp == 0x066B || cp == 0x066C) && isDigit(prev) && isDigit(next)) {
                out.appendCodePoint(cp);                       // 3.5  1,000: part of the number
            } else if (cp == ':' && isDigit(prev) && isDigit(next) && level < ALL) {
                out.appendCodePoint(cp);                       // 10:30: the time stays
            } else if (cp == '-' && isDigit(next) && (prev == -1 || Character.isWhitespace(prev) || prev == '(')) {
                out.appendCodePoint(cp);                       // -5: the minus sign stays
            } else {
                Sym sy = TABLE.get(cp);
                if (sy != null && level >= sy.level) {
                    out.append(' ').append(sy.names[idx]).append(' ');
                } else if (keepPauses && (cp == '.' || cp == ',')) {
                    out.appendCodePoint(cp);                   // glued dot or comma (site.com, a,b): no pause is made here
                } else {
                    out.append(' ');                           // a symbol that is not read, and no pause
                }
            }
            i += len;
        }
        if (pendMark != 0) flushPause(out, pendMark);

        // one space between words, no spaces at the ends (line breaks are kept)
        StringBuilder tidy = new StringBuilder(out.length());
        boolean lastSpace = true;
        for (int k = 0; k < out.length(); k++) {
            char c = out.charAt(k);
            if (c == ' ' || c == '\t' || c == '\u00A0') {
                if (!lastSpace) tidy.append(' ');
                lastSpace = true;
            } else {
                tidy.append(c);
                lastSpace = c == '\n' || c == '\r';
            }
        }
        int e = tidy.length();
        while (e > 0 && (tidy.charAt(e - 1) == ' ')) e--;
        tidy.setLength(e);
        return tidy.toString();
    }
}
