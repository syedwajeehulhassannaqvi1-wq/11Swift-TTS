package com.wajeeh.swifttts;

import java.text.Normalizer;

/**
 * Urdu / Arabic helper: detects which of the two a text is, and cleans the text so that
 * the chosen TTS engine reads it correctly (Arabic letter forms become Urdu letter forms
 * for the Urdu engine, digits become plain 0-9, invisible marks are removed).
 */
final class UrduArabic {

    // Letters used only in Urdu
    private static final String URDU_ONLY =
            "\u0679\u0688\u0691\u06BA\u06D2\u06BE\u0686\u0698\u06AF"
                    + "\u06A9\u06C1\u06CC\u06D3\u06C3\u06C2\u06D0\u06C0\u06C3";

    // Letters used only in Arabic
    private static final String ARABIC_ONLY =
            "\u0643\u064A\u0629\u0649\u0624\u0625\u0623\u0622\u0640";

    // Quranic annotation signs (pause marks, small letters, end-of-ayah sign) that an Arabic voice cannot read
    private static final java.util.regex.Pattern QURAN_SIGNS = java.util.regex.Pattern.compile(
            "[\\u06D6-\\u06E0\\u06E2-\\u06E4\\u06E7\\u06E8\\u06EA-\\u06ED]");

    // Common Arabic words written without marks and the same words with their usual marks. An Arabic voice often reads the
    // bare form wrongly (for example "على" and "إلى"); with the marks it says them correctly. Only whole words are changed,
    // and only text that is already going to the Arabic voice. Ambiguous words (من، ما، لا) are left as they are.
    private static final java.util.HashMap<String, String> VOWELS = new java.util.HashMap<>();
    static {
        String[][] w = {
                {"\u0639\u0644\u0649", "\u0639\u064E\u0644\u064E\u0649"},                                   // على
                {"\u0625\u0644\u0649", "\u0625\u0650\u0644\u064E\u0649"},                                   // إلى
                {"\u0627\u0644\u0649", "\u0625\u0650\u0644\u064E\u0649"},                                   // الى
                {"\u0641\u064A", "\u0641\u0650\u064A"},                                                        // في
                {"\u0639\u0646", "\u0639\u064E\u0646\u0652"},                                                 // عن
                {"\u0647\u0630\u0627", "\u0647\u064E\u0630\u064E\u0627"},                                   // هذا
                {"\u0647\u0630\u0647", "\u0647\u064E\u0630\u0650\u0647\u0650"},                            // هذه
                {"\u0630\u0644\u0643", "\u0630\u064E\u0644\u0650\u0643\u064E"},                            // ذلك
                {"\u062B\u0645", "\u062B\u064F\u0645\u0651\u064E"},                                          // ثم
                {"\u062D\u062A\u0649", "\u062D\u064E\u062A\u0651\u064E\u0649"},                            // حتى
                {"\u0643\u064A\u0641", "\u0643\u064E\u064A\u0652\u0641\u064E"},                            // كيف
                {"\u0645\u0627\u0630\u0627", "\u0645\u064E\u0627\u0630\u064E\u0627"},                     // ماذا
                {"\u0623\u064A\u0646", "\u0623\u064E\u064A\u0652\u0646\u064E"},                            // أين
                {"\u0646\u0639\u0645", "\u0646\u064E\u0639\u064E\u0645\u0652"},                            // نعم
                {"\u0647\u0646\u0627", "\u0647\u064F\u0646\u064E\u0627"},                                   // هنا
                {"\u0647\u0646\u0627\u0643", "\u0647\u064F\u0646\u064E\u0627\u0643\u064E"},              // هناك
                {"\u0627\u0644\u064A\u0648\u0645", "\u0627\u0644\u0652\u064A\u064E\u0648\u0652\u0645\u064E"}, // اليوم
                {"\u063A\u062F\u0627", "\u063A\u064E\u062F\u064B\u0627"},                                   // غدا
                {"\u0645\u0639", "\u0645\u064E\u0639\u064E"},                                                 // مع
                {"\u0628\u064A\u0646", "\u0628\u064E\u064A\u0652\u0646\u064E"},                            // بين
                {"\u0639\u0646\u062F", "\u0639\u0650\u0646\u0652\u062F\u064E"},                            // عند
                {"\u0643\u0627\u0646", "\u0643\u064E\u0627\u0646\u064E"},                                   // كان
                {"\u0644\u064A\u0633", "\u0644\u064E\u064A\u0652\u0633\u064E"}                             // ليس
        };
        for (String[] p : w) VOWELS.put(p[0], p[1]);
    }

    /** Adds the usual marks to the common Arabic words above (whole words without any mark only). */
    static String vowelize(String s) {
        if (s == null || s.length() < 2) return s;
        StringBuilder out = null;
        int n = s.length(), i = 0, copied = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c >= 0x0621 && c <= 0x064A) {
                int j = i;
                while (j < n && s.charAt(j) >= 0x0621 && s.charAt(j) <= 0x064A) j++;
                boolean marksAfter = j < n && ((s.charAt(j) >= 0x064B && s.charAt(j) <= 0x065F) || s.charAt(j) == 0x0670);
                boolean marksBefore = i > 0 && ((s.charAt(i - 1) >= 0x064B && s.charAt(i - 1) <= 0x065F) || s.charAt(i - 1) == 0x0670);
                if (!marksAfter && !marksBefore && j - i <= 6) {
                    String v = VOWELS.get(s.substring(i, j));
                    if (v != null) {
                        if (out == null) out = new StringBuilder(n + 16);
                        out.append(s, copied, i).append(v);
                        copied = j;
                    }
                }
                i = j;
            } else {
                i++;
            }
        }
        if (out == null) return s;
        out.append(s, copied, n);
        return out.toString();
    }

    private UrduArabic() { }

    static boolean isArabicScript(int cp) {
        return (cp >= 0x0600 && cp <= 0x06FF)
                || (cp >= 0x0750 && cp <= 0x077F)
                || (cp >= 0x08A0 && cp <= 0x08FF)
                || (cp >= 0xFB50 && cp <= 0xFDFF)
                || (cp >= 0xFE70 && cp <= 0xFEFF);
    }

    static boolean isLatinVis(int cp) {
        return (cp >= 0x0041 && cp <= 0x005A)
                || (cp >= 0x0061 && cp <= 0x007A)
                || (cp >= 0x00C0 && cp <= 0x024F);
    }

    /** Returns "ur", "ar" or "en". */
    static String detectLanguage(String text) {
        if (text == null) return "en";
        int arabic = 0, urduHits = 0, arabicHits = 0, digits = 0;
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isArabicScript(cp)) {
                arabic++;
                if (URDU_ONLY.indexOf(cp) >= 0) urduHits++;
                else if (ARABIC_ONLY.indexOf(cp) >= 0) arabicHits++;
            } else if (cp >= 0x06F0 && cp <= 0x06F9) {
                digits++;
            }
        }
        if (arabic == 0) return "en";

        int arabicDigits = 0;
        for (int k = 0; k < text.length(); k++) {
            char c = text.charAt(k);
            if (c >= 0x0660 && c <= 0x0669) arabicDigits++;
        }

        double urduScore = urduHits * 2.0 + digits;
        double arabicScore = arabicHits * 2.0 + arabicDigits;
        if (urduScore > arabicScore) return "ur";
        if (arabicScore > urduScore) return "ar";
        return "ur";
    }

    /** Cleans text for the TTS engine of the given language ("ur" or "ar"). */
    static String normalizeForTts(String src, String lang) {
        if (src == null) return "";
        String s = Normalizer.normalize(src, Normalizer.Form.NFC);

        s = s.replace("\u0640", "");
        s = s.replace("\u200C", "");
        s = s.replace("\u200F", "");
        s = s.replace("\u200E", "");
        s = s.replace("\uFEFF", "");
        s = s.replace('\u0671', '\u0627');   // alef wasla -> alef

        if ("ur".equals(lang)) {
            // Arabic-keyboard letters -> Urdu letters. Alef maksura (U+0649) has no dots, exactly like a final
            // Urdu choti-yeh, so it becomes choti-yeh and not bari-yeh (which would change "ki" into "ke").
            s = s.replace('\u0643', '\u06A9')
                    .replace('\u064A', '\u06CC')
                    .replace('\u0649', '\u06CC')
                    .replace('\u0629', '\u06C1')
                    .replace('\u0647', '\u06C1');
            s = s.replace("\u06F0", "0").replace("\u06F1", "1")
                    .replace("\u06F2", "2").replace("\u06F3", "3")
                    .replace("\u06F4", "4").replace("\u06F5", "5")
                    .replace("\u06F6", "6").replace("\u06F7", "7")
                    .replace("\u06F8", "8").replace("\u06F9", "9");
        } else if ("ar".equals(lang)) {
            // Urdu/Indo-Pak letter forms -> Arabic letters, so the Arabic voice can read Arabic written the
            // Indo-Pak way (Quran text uses ہ ی ک ے) and the Quranic annotation signs it cannot pronounce go.
            s = s.replace('\u06A9', '\u0643')
                    .replace('\u06CC', '\u064A')
                    .replace('\u06D2', '\u064A')
                    .replace('\u06C1', '\u0647')
                    .replace('\u06C2', '\u0647')
                    .replace('\u06BE', '\u0647')
                    .replace('\u06C3', '\u0629')
                    .replace('\u06D3', '\u0626')
                    .replace('\u06E1', '\u0652');   // Quranic small sukun -> sukun
            s = QURAN_SIGNS.matcher(s).replaceAll("");
            // A yeh with a dagger alef is the alef maksura (Urdu "\u0639\u0644\u06CC\u0670" is the Arabic "\u0639\u0644\u0649")
            s = s.replace("\u064A\u0670", "\u0649");
            s = vowelize(s);
            s = s.replace("\u06F0", "0").replace("\u06F1", "1")
                    .replace("\u06F2", "2").replace("\u06F3", "3")
                    .replace("\u06F4", "4").replace("\u06F5", "5")
                    .replace("\u06F6", "6").replace("\u06F7", "7")
                    .replace("\u06F8", "8").replace("\u06F9", "9");
            s = s.replace("\u0660", "0").replace("\u0661", "1")
                    .replace("\u0662", "2").replace("\u0663", "3")
                    .replace("\u0664", "4").replace("\u0665", "5")
                    .replace("\u0666", "6").replace("\u0667", "7")
                    .replace("\u0668", "8").replace("\u0669", "9");
        }
        return s;
    }

    static boolean isRtl(String lang) {
        return "ur".equals(lang) || "ar".equals(lang) || "fa".equals(lang)
                || "ps".equals(lang) || "sd".equals(lang) || "he".equals(lang)
                || "ckb".equals(lang) || "ug".equals(lang) || "yi".equals(lang);
    }
}
