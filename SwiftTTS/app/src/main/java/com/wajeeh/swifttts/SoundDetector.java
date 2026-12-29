package com.wajeeh.swifttts;

import android.content.Context;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks at the text that the screen reader is about to speak and decides which kind of item it is
 * (Read more, link, phone number, edit box, attach, emoji). Only the kinds that are switched on in the
 * Sound screen are checked. Nothing is stored; the text is only looked at in memory.
 */
final class SoundDetector {
    static final int READ_MORE = 0;
    static final int LINK = 1;
    static final int PHONE = 2;
    static final int EDIT = 3;
    static final int ATTACH = 4;
    static final int EMOJI = 5;
    static final int CHECK = 6;
    static final int COMBO = 7;
    static final int COUNT = 8;

    static final String[] TITLES = {"Read more", "Link", "Phone number", "Edit box", "Attach", "Emoji",
            "Check box", "Combo box"};

    /** Each kind starts with a different bell (the numbers are the bells of SoundBank): two notes up, soft ding, triple beep,
     *  glass bell, wood knock, chirp up, tick, low thud. */
    static final int[] DEFAULT_BELL = {5, 0, 7, 1, 2, 8, 3, 4};

    /** If one text fits several kinds, the first one in this list wins. */
    private static final int[] PRIORITY = {READ_MORE, PHONE, ATTACH, EMOJI, EDIT, CHECK, COMBO, LINK};

    private static final String[] READ_MORE_WORDS = {
            "read more", "readmore", "see more", "show more", "view more",
            "\u0645\u0632\u06CC\u062F \u067E\u0691\u06BE\u06CC\u06BA",          // مزید پڑھیں
            "\u0645\u0632\u06CC\u062F \u067E\u0691\u06BE\u06CC\u06D2",          // مزید پڑھیے
            "\u0645\u0632\u06CC\u062F \u067E\u0691\u06BE\u06D2",                // مزید پڑھے
            "\u0914\u0930 \u092A\u0922\u093C\u0947\u0902",                       // और पढ़ें
            "\u0914\u0930 \u092A\u0922\u0947\u0902",                             // और पढें
            "\u0905\u0927\u093F\u0915 \u092A\u0922\u093C\u0947\u0902",           // अधिक पढ़ें
            "\u0627\u0642\u0631\u0623 \u0627\u0644\u0645\u0632\u064A\u062F",     // اقرأ المزيد
            "\u0642\u0631\u0627\u0621\u0629 \u0627\u0644\u0645\u0632\u064A\u062F", // قراءة المزيد
            "\u9605\u8BFB\u66F4\u591A",                                           // 阅读更多
            "\u67E5\u770B\u66F4\u591A",                                           // 查看更多
            "\u9605\u8BFB\u5168\u6587"                                            // 阅读全文
    };

    private static final String[] LINK_WORDS = {
            "visited link", "link", "links",
            "\u0644\u0646\u06A9",                         // لنک
            "\u0932\u093F\u0902\u0915",                   // लिंक
            "\u0631\u0627\u0628\u0637",                   // رابط
            "\u94FE\u63A5", "\u8D85\u94FE\u63A5"           // 链接 超链接
    };

    private static final String[] EDIT_WORDS = {
            "edit box", "editbox", "edit text", "text field", "textfield", "text box", "textbox", "edit field",
            "input box", "input field", "search box", "password field",
            "\u0679\u06CC\u06A9\u0633\u0679 \u0628\u0627\u06A9\u0633",                 // ٹیکسٹ باکس
            "\u0679\u06CC\u06A9\u0633\u0679 \u0641\u06CC\u0644\u0688",                 // ٹیکسٹ فیلڈ
            "\u0627\u06CC\u0688\u0679 \u0641\u06CC\u0644\u0688",                       // ایڈٹ فیلڈ
            "\u0627\u06CC\u0688\u06CC\u0679 \u0641\u06CC\u0644\u0688",                 // ایڈیٹ فیلڈ
            "\u091F\u0947\u0915\u094D\u0938\u094D\u091F \u092C\u0949\u0915\u094D\u0938", // टेक्स्ट बॉक्स
            "\u0627\u06CC\u0688\u0679 \u0628\u0627\u06A9\u0633",   // ایڈٹ باکس
            "\u0627\u06CC\u0688\u06CC\u0679 \u0628\u0627\u06A9\u0633", // ایڈیٹ باکس
            "\u090F\u0921\u093F\u091F \u092C\u0949\u0915\u094D\u0938", // एडिट बॉक्स
            "\u0645\u0631\u0628\u0639 \u062A\u062D\u0631\u064A\u0631", // مربع تحرير
            "\u0645\u0631\u0628\u0639 \u0646\u0635",                   // مربع نص
            "\u7F16\u8F91\u6846", "\u8F93\u5165\u6846", "\u6587\u672C\u6846" // 编辑框 输入框 文本框
    };

    private static final String[] CHECK_WORDS = {
            "check box", "checkbox", "tick box", "tickbox",
            "\u0686\u06CC\u06A9 \u0628\u0627\u06A9\u0633",           // چیک باکس
            "\u091A\u0947\u0915 \u092C\u0949\u0915\u094D\u0938",     // चेक बॉक्स
            "\u0645\u0631\u0628\u0639 \u0627\u062E\u062A\u064A\u0627\u0631", // مربع اختيار
            "\u590D\u9009\u6846", "\u591A\u9009\u6846"                 // 复选框 多选框
    };

    private static final String[] COMBO_WORDS = {
            "combo box", "combobox", "drop-down list", "dropdown list", "drop down list", "spinner",
            "\u06A9\u0648\u0645\u0628\u0648 \u0628\u0627\u06A9\u0633",           // کومبو باکس
            "\u0915\u0949\u092E\u094D\u092C\u094B \u092C\u0949\u0915\u094D\u0938", // कॉम्बो बॉक्स
            "\u0642\u0627\u0626\u0645\u0629 \u0645\u0646\u0633\u062F\u0644\u0629", // قائمة منسدلة
            "\u7EC4\u5408\u6846", "\u4E0B\u62C9\u5217\u8868", "\u4E0B\u62C9\u6846" // 组合框 下拉列表 下拉框
    };

    private static final String[] ATTACH_WORDS = {
            "\u0627\u0679\u06CC\u0686",                                 // اٹیچ
            "\u0645\u0646\u0633\u0644\u06A9",                           // منسلک
            "\u0905\u091F\u0948\u091A",                                 // अटैच
            "\u0938\u0902\u0932\u0917\u094D\u0928",                     // संलग्न
            "\u0625\u0631\u0641\u0627\u0642", "\u0627\u0631\u0641\u0627\u0642", // إرفاق ارفاق
            "\u0645\u0631\u0641\u0642",                                 // مرفق
            "\u9644\u4EF6"                                              // 附件
    };

    private static final Pattern ATTACH_EN = Pattern.compile("\\battach(ment|ments)?\\b");
    private static final Pattern URL = Pattern.compile("(https?://|www\\.)\\S+");
    private static final Pattern PHONE_RUN = Pattern.compile("\\+?\\(?\\d[\\d\\s\\-()]{5,}\\d");
    private static final Pattern DATE_A = Pattern.compile("\\d{4}-\\d{1,2}-\\d{1,2}");
    private static final Pattern DATE_B = Pattern.compile("\\d{1,2}-\\d{1,2}-\\d{2,4}");

    private SoundDetector() { }

    /** Bell number to play before this text, or -1 for none. Never throws. */
    static int bellFor(Context c, String text) {
        try {
            if (text == null || text.isEmpty()) return -1;
            boolean any = false;
            boolean[] on = new boolean[COUNT];
            for (int k = 0; k < COUNT; k++) {
                on[k] = Prefs.soundOn(c, k);
                if (on[k]) any = true;
            }
            if (!any) return -1;
            int kind = detect(text, on);
            return kind < 0 ? -1 : Prefs.soundBell(c, kind);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** The kind of item this text is (only among the switched-on kinds), or -1. */
    static int detect(String text, boolean[] on) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (int kind : PRIORITY) {
            if (!on[kind]) continue;
            boolean hit;
            switch (kind) {
                case READ_MORE: hit = isReadMore(lower); break;
                case LINK: hit = isLink(lower); break;
                case PHONE: hit = isPhone(text); break;
                case EDIT: hit = isEdit(lower); break;
                case ATTACH: hit = isAttach(lower); break;
                case CHECK: hit = containsAny(lower, CHECK_WORDS, 300); break;
                case COMBO: hit = containsAny(lower, COMBO_WORDS, 300); break;
                default: hit = isEmoji(text); break;
            }
            if (hit) return kind;
        }
        return -1;
    }

    // ---------------- the kinds ----------------

    private static boolean isReadMore(String t) {
        // A short text can have the words anywhere. A long text (a group description, a post) ends with "... Read more"
        // (or starts with it), so only its two ends are looked at.
        return containsNearEdges(t, READ_MORE_WORDS, 60, 60);
    }

    /**
     * True if one of the words is in the text. A text up to maxLen is searched completely; a longer one only in its
     * first and last `edge` characters (where the screen reader puts words like "Read more" or "Edit box").
     */
    private static boolean containsNearEdges(String t, String[] words, int maxLen, int edge) {
        int n = t.length();
        if (n <= maxLen) {
            for (String w : words) if (t.contains(w)) return true;
            return false;
        }
        String head = t.substring(0, Math.min(n, edge));
        String tail = t.substring(Math.max(0, n - edge));
        for (String w : words) if (head.contains(w) || tail.contains(w)) return true;
        return false;
    }

    private static boolean isLink(String t) {
        if (t.length() > 160) return false;
        if (URL.matcher(t).find()) return true;
        for (String w : LINK_WORDS) if (atEdge(t, w)) return true;
        return false;
    }

    private static boolean containsAny(String t, String[] words, int maxLen) {
        return containsNearEdges(t, words, maxLen, 80);
    }

    private static boolean isEdit(String t) {
        return containsNearEdges(t, EDIT_WORDS, 300, 80);
    }

    private static boolean isAttach(String t) {
        if (t.length() > 60) return false;
        if (ATTACH_EN.matcher(t).find()) return true;
        for (String w : ATTACH_WORDS) if (t.contains(w)) return true;
        return false;
    }

    private static boolean isPhone(String text) {
        if (text.length() > 80) return false;
        String n = asciiDigits(text);
        Matcher m = PHONE_RUN.matcher(n);
        while (m.find()) {
            String run = m.group();
            int digits = 0;
            boolean space = false;
            for (int i = 0; i < run.length(); i++) {
                char ch = run.charAt(i);
                if (ch >= '0' && ch <= '9') digits++;
                else if (Character.isWhitespace(ch)) space = true;
            }
            if (digits < 7 || digits > 15) continue;
            String trimmed = run.trim();
            if (DATE_A.matcher(trimmed).matches() || DATE_B.matcher(trimmed).matches()) continue;
            boolean plus = trimmed.startsWith("+");
            if (!(plus || digits >= 10 || !space)) continue;
            int rest = n.length() - run.length();
            if (rest <= 40) return true;
        }
        return false;
    }

    private static boolean isEmoji(String text) {
        if (text.length() > 80) return false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isEmojiCp(cp)) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    // ---------------- helpers ----------------

    /** True if the word is the first or the last word of the text (ignoring punctuation around the text). */
    private static boolean atEdge(String text, String w) {
        int a = 0, b = text.length();
        while (a < b && !Character.isLetterOrDigit(text.charAt(a))) a++;
        while (b > a && !Character.isLetterOrDigit(text.charAt(b - 1))) b--;
        if (b - a < w.length()) return false;
        String t = text.substring(a, b);
        boolean cjk = w.charAt(0) >= 0x2E80;
        if (cjk) return t.startsWith(w) || t.endsWith(w);
        if (t.endsWith(w)) {
            int before = t.length() - w.length() - 1;
            if (before < 0 || !Character.isLetter(t.charAt(before))) return true;
        }
        if (t.startsWith(w)) {
            int after = w.length();
            if (after >= t.length() || !Character.isLetter(t.charAt(after))) return true;
        }
        return false;
    }

    /** Copy of the text where digits of every script (Urdu, Arabic, Hindi) are plain 0-9. */
    private static String asciiDigits(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp > 127 && Character.isDigit(cp)) {
                int d = Character.digit(cp, 10);
                sb.append(d >= 0 ? (char) ('0' + d) : ' ');
            } else {
                sb.appendCodePoint(cp);
            }
        }
        return sb.toString();
    }

    private static boolean isEmojiCp(int cp) {
        if (cp >= 0x1F300 && cp <= 0x1FAFF) return true;
        if (cp >= 0x1F000 && cp <= 0x1F2FF) return true;
        if (cp >= 0x2600 && cp <= 0x27BF) return true;
        if (cp >= 0x23E9 && cp <= 0x23F3) return true;
        if (cp >= 0x23F8 && cp <= 0x23FA) return true;
        if (cp >= 0x25FB && cp <= 0x25FE) return true;
        if (cp >= 0x2B05 && cp <= 0x2B07) return true;
        switch (cp) {
            case 0x231A: case 0x231B: case 0x2B50: case 0x2B55: case 0x2B1B: case 0x2B1C:
            case 0x25AA: case 0x25AB: case 0x25B6: case 0x25C0: case 0x2934: case 0x2935:
            case 0x3030: case 0x303D: case 0x3297: case 0x3299: case 0x20E3:
                return true;
            default:
                return false;
        }
    }
}
