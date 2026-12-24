package com.wajeeh.swifttts;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits text into per-language runs. Port of the NVDA All In One add-on logic
 * (scriptDetection.py + persoArabicLid.py), reduced to five languages:
 * Latin -> English, Devanagari -> Hindi, Han -> Chinese,
 * Perso-Arabic -> Urdu or Arabic by letter forms. Digits/emoji follow the run before them.
 */
final class ScriptRouter {

    static final class Run {
        final String text;
        final Lang lang;
        Run(String text, Lang lang) { this.text = text; this.lang = lang; }
    }

    /**
     * Extra languages that are switched on (ticked and with an engine chosen). Scripts and languages that are not
     * listed here are handled exactly as before.
     */
    static final class Extra {
        Lang latin;      // Latin-script text goes to this language (set only when the screen reader asked for it)
        Lang persian;    // Arabic-script text goes to Persian (set only when the screen reader asked for Persian)
        Lang ru, uk, ko, bn, pa, gu, ta, te, kn, ml;
        boolean uaRequested;

        boolean any() {
            return latin != null || persian != null || ru != null || uk != null || ko != null || bn != null
                    || pa != null || gu != null || ta != null || te != null || kn != null || ml != null;
        }

        /** Script id (100 and up) for a letter of a script that has an active extra language, else 0. */
        int scriptFor(int cp) {
            if (cp >= 0x0400 && cp <= 0x052F) return (ru != null || uk != null) ? X_CYR : 0;
            if ((cp >= 0xAC00 && cp <= 0xD7AF) || (cp >= 0x1100 && cp <= 0x11FF) || (cp >= 0x3130 && cp <= 0x318F))
                return ko != null ? X_KO : 0;
            if (cp >= 0x0980 && cp <= 0x09FF) return bn != null ? X_BN : 0;
            if (cp >= 0x0A00 && cp <= 0x0A7F) return pa != null ? X_PA : 0;
            if (cp >= 0x0A80 && cp <= 0x0AFF) return gu != null ? X_GU : 0;
            if (cp >= 0x0B80 && cp <= 0x0BFF) return ta != null ? X_TA : 0;
            if (cp >= 0x0C00 && cp <= 0x0C7F) return te != null ? X_TE : 0;
            if (cp >= 0x0C80 && cp <= 0x0CFF) return kn != null ? X_KN : 0;
            if (cp >= 0x0D00 && cp <= 0x0D7F) return ml != null ? X_ML : 0;
            return 0;
        }

        Lang langFor(int script, String text) {
            switch (script) {
                case X_CYR:
                    if (ru != null && uk != null) {
                        for (int i = 0; i < text.length(); i++) {
                            char ch = text.charAt(i);
                            if (ch == '\u0404' || ch == '\u0454' || ch == '\u0406' || ch == '\u0456'
                                    || ch == '\u0407' || ch == '\u0457' || ch == '\u0490' || ch == '\u0491') return uk;
                        }
                        return uaRequested ? uk : ru;
                    }
                    return ru != null ? ru : uk;
                case X_KO: return ko;
                case X_BN: return bn;
                case X_PA: return pa;
                case X_GU: return gu;
                case X_TA: return ta;
                case X_TE: return te;
                case X_KN: return kn;
                case X_ML: return ml;
                default: return null;
            }
        }
    }

    private static final int X_CYR = 100, X_KO = 101, X_BN = 102, X_PA = 103, X_GU = 104, X_TA = 105,
            X_TE = 106, X_KN = 107, X_ML = 108;

    // The ligature for "sallallahu alayhi wasallam" (U+FDFA). NFKC opens it into four Arabic words, which cut an Urdu sentence in three and
    // sent the middle to the Arabic voice (a change of voice and a wait every time). It is kept as ONE sign, takes the language of the words
    // around it, and is spelled for that voice at the end (Urdu spelling for the Urdu voice, Arabic spelling for the Arabic voice).
    private static final char SALAWAT = '\uFDFA';
    private static final String SALAWAT_AR = "\u0635\u0644\u0649 \u0627\u0644\u0644\u0647 \u0639\u0644\u064A\u0647 \u0648\u0633\u0644\u0645";
    private static final String SALAWAT_UR = "\u0635\u0644\u06CC \u0627\u0644\u0644\u06C1 \u0639\u0644\u06CC\u06C1 \u0648\u0633\u0644\u0645";

    /** The symbol fix (check box in Settings, off by default). Off = symbols are handled as in version 3.22. */
    private static volatile boolean symbolFix = false;

    static void setSymbolFix(boolean on) { symbolFix = on; }

    /** NFKC like Normalizer, but the salawat ligature stays one character. */
    static String nfkcKeepSalawat(String t) {
        if (!symbolFix || t.indexOf(SALAWAT) < 0) return Normalizer.normalize(t, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(t.length() + 8);
        int s = 0;
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) == SALAWAT) {
                sb.append(Normalizer.normalize(t.substring(s, i), Normalizer.Form.NFKC)).append(SALAWAT);
                s = i + 1;
            }
        }
        sb.append(Normalizer.normalize(t.substring(s), Normalizer.Form.NFKC));
        return sb.toString();
    }

    private static final int LATIN = 0, DEVA = 1, ARAB = 2, NUM = 3, EMOJI = 4, CJK = 5, OTHER = 6, FOREIGN = 7;

    // Urdu/Persian-style letters: ک ی ہ ے ھ ٹ ڈ ڑ ں ۔
    private static final String URDU_CHARS = "\u06A9\u06CC\u06C1\u06D2\u06BE\u0679\u0688\u0691\u06BA\u06D4";
    // Arabic-style letters: ك ي ة ى ه أ إ ؤ and tanween marks
    private static final String ARABIC_CHARS = "\u0643\u064A\u0629\u0649\u0647\u0623\u0625\u0624\u064B\u064C\u064D";
    private static final String[] ARTICLE_PREFIXES = {
            "\u0627\u0644", "\u0644\u0644", "\u0628\u0627\u0644", "\u0648\u0627\u0644",
            "\u0641\u0627\u0644", "\u0643\u0627\u0644", "\u0648\u0644\u0644", "\u0641\u0644\u0644"};
    private static final Pattern NON_LETTERS = Pattern.compile("[^\\p{L}\\p{N}_]+");
    private static final Pattern TOKEN = Pattern.compile("\\S+\\s*");

    /** True for a real emoji symbol (not the invisible joiner / variation selector that belong to it). */
    static boolean isRealEmoji(int cp) {
        return isEmoji(cp) && cp != 0xFE0F && cp != 0x200D;
    }

    /**
     * Real emoji only (pictures that are drawn as emoji by default). Plain symbols such as the star, the check mark,
     * the bullet, arrows and dingbats are NOT emoji: before, the whole range U+2600-U+27BF counted as emoji, so with the
     * emoji language switched on every such symbol cut the sentence into a separate piece with another voice, and a text with
     * symbols became many tiny pieces (seconds of waiting). A symbol followed by U+FE0F is an emoji (see segment()).
     */
    private static boolean isEmoji(int cp) {
        if ((cp >= 0x1F300 && cp <= 0x1F64F) || (cp >= 0x1F680 && cp <= 0x1F6FF) || (cp >= 0x1F900 && cp <= 0x1FAFF)
                || (cp >= 0x1F1E6 && cp <= 0x1F1FF) || cp == 0xFE0F || cp == 0x200D) return true;
        if (cp == 0x1F004 || cp == 0x1F0CF || cp == 0x1F18E || (cp >= 0x1F191 && cp <= 0x1F19A)
                || (cp >= 0x1F201 && cp <= 0x1F251)) return true;
        if (cp < 0x231A || cp > 0x2B55) return false;
        switch (cp) {
            case 0x231A: case 0x231B: case 0x23E9: case 0x23EA: case 0x23EB: case 0x23EC: case 0x23F0: case 0x23F3:
            case 0x25FD: case 0x25FE: case 0x2614: case 0x2615: case 0x267F: case 0x2693: case 0x26A1: case 0x26AA:
            case 0x26AB: case 0x26BD: case 0x26BE: case 0x26C4: case 0x26C5: case 0x26CE: case 0x26D4: case 0x26EA:
            case 0x26F2: case 0x26F3: case 0x26F5: case 0x26FA: case 0x26FD: case 0x2705: case 0x270A: case 0x270B:
            case 0x2728: case 0x274C: case 0x274E: case 0x2753: case 0x2754: case 0x2755: case 0x2757: case 0x2795:
            case 0x2796: case 0x2797: case 0x27B0: case 0x27BF: case 0x2B1B: case 0x2B1C: case 0x2B50: case 0x2B55:
                return true;
            default:
                return cp >= 0x2648 && cp <= 0x2653;     // the zodiac signs
        }
    }

    /** A symbol that is an emoji only when U+FE0F follows it (heart, check mark, sun ...). */
    static boolean isTextSymbol(int cp) {
        return (cp >= 0x2190 && cp <= 0x21FF) || (cp >= 0x2300 && cp <= 0x23FF) || (cp >= 0x25A0 && cp <= 0x25FF)
                || (cp >= 0x2600 && cp <= 0x27BF) || (cp >= 0x2B00 && cp <= 0x2BFF) || cp == 0x2122 || cp == 0x2139
                || cp == 0x203C || cp == 0x2049 || cp == 0xA9 || cp == 0xAE || cp == 0x24C2 || cp == 0x2934 || cp == 0x2935;
    }

    /** Punctuation, symbols, format characters and spaces: they never belong to a language of their own. */
    private static boolean isSymbolOrPunct(int cp) {
        if (!symbolFix) return false;
        switch (Character.getType(cp)) {
            case Character.MATH_SYMBOL: case Character.CURRENCY_SYMBOL: case Character.MODIFIER_SYMBOL: case Character.OTHER_SYMBOL:
            case Character.CONNECTOR_PUNCTUATION: case Character.DASH_PUNCTUATION: case Character.START_PUNCTUATION:
            case Character.END_PUNCTUATION: case Character.INITIAL_QUOTE_PUNCTUATION: case Character.FINAL_QUOTE_PUNCTUATION:
            case Character.OTHER_PUNCTUATION: case Character.SPACE_SEPARATOR: case Character.FORMAT:
                return true;
            default:
                return false;
        }
    }

    private static int scriptOf(int cp) {
        if (cp == 0x0964 || cp == 0x0965) return OTHER;          // danda: shared punctuation
        if (isEmoji(cp)) return EMOJI;
        if (cp >= 0x30 && cp <= 0x39) return NUM;
        // A punctuation mark or symbol of another script (the Devanagari abbreviation sign, a full-width "!" or "," ,
        // the ideographic space U+3000, Chinese brackets, the ordinal signs) is NOT a piece of that language: it follows the
        // words around it. Before, each of them cut the text and was sent to ANOTHER voice (a Chinese piece for one "!"),
        // which cost a call to an engine and a change of voice every time.
        if (symbolFix && cp >= 0x80 && cp < 0xC0) return OTHER;               // Latin-1 signs and the letters a, o, mu used as signs
        if (cp >= 0x0900 && cp <= 0x097F) return isSymbolOrPunct(cp) ? OTHER : DEVA;
        if ((cp >= 0x0600 && cp <= 0x06FF) || (cp >= 0x0750 && cp <= 0x077F)
                || (cp >= 0xFB50 && cp <= 0xFDFF) || (cp >= 0xFE70 && cp <= 0xFEFF)) return ARAB;
        if ((cp >= 0x41 && cp <= 0x5A) || (cp >= 0x61 && cp <= 0x7A)) return LATIN;
        if (cp >= 0xC0 && cp <= 0x24F && Character.isLetter(cp)) return LATIN; // accented Latin
        if ((cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0x20000 && cp <= 0x2A6DF) || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0x3000 && cp <= 0x303F) || (cp >= 0x3040 && cp <= 0x30FF)
                || (cp >= 0x31F0 && cp <= 0x31FF) || (cp >= 0xFF00 && cp <= 0xFFEF)) return isSymbolOrPunct(cp) ? OTHER : CJK;
        if (Character.isLetter(cp)) return FOREIGN;               // any other script: read as English
        return OTHER;
    }

    private static final class Group {
        final StringBuilder sb = new StringBuilder();
        int script;
        Group(int script) { this.script = script; }
    }

    /**
     * @param urOn true if an Urdu engine is configured
     * @param arOn true if an Arabic engine is configured
     */
    static List<Run> segment(String text, boolean urOn, boolean arOn) {
        return segment(text, urOn, arOn, null);
    }

    /**
     * @param force null for automatic Urdu/Arabic detection (the normal behaviour); "ur" or "ar" when the
     *              "Urdu and Arabic reading" checkbox is on: word-by-word detection with Urdu-only and
     *              Arabic-only letters, and this language for words that cannot be told apart
     */
    static List<Run> segment(String text, boolean urOn, boolean arOn, String force) {
        return segment(text, urOn, arOn, force, null);
    }

    /** Same, with the extra languages that are switched on (null or empty: nothing changes). */
    static List<Run> segment(String text, boolean urOn, boolean arOn, String force, Extra extra) {
        return segment(text, urOn, arOn, force, extra, null);
    }

    /**
     * Same, and when numLang is not null (the "Read numbers" check box is on) every number, in any digit form
     * (0-9, Arabic-Indic, Devanagari, Bengali, full-width ...), is written as plain 0-9 and read by that language.
     * With null nothing changes.
     */
    static List<Run> segment(String text, boolean urOn, boolean arOn, String force, Extra extra, Lang numLang) {
        return segment(text, urOn, arOn, force, extra, numLang, null);
    }

    /**
     * Same, and when emojiLang is not null (the "Read emoji" check box is on) every emoji is read by that language
     * instead of following the language of the text before it. With null nothing changes.
     */
    static List<Run> segment(String text, boolean urOn, boolean arOn, String force, Extra extra, Lang numLang, Lang emojiLang) {
        if (extra != null && !extra.any()) extra = null;
        List<Run> runs = new ArrayList<>();
        if (text == null || text.isEmpty()) return runs;

        List<Group> groups = new ArrayList<>();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            int sc;
            if (numLang != null && Character.isDigit(cp)) {
                int dv = Character.digit(cp, 10);
                if (dv >= 0) cp = '0' + dv;
                sc = NUM;
            } else {
                sc = scriptOf(cp);
                // a symbol with U+FE0F after it (a heart, a check mark) is drawn as an emoji
                if (sc != EMOJI && isTextSymbol(cp) && i < text.length() && text.codePointAt(i) == 0xFE0F) sc = EMOJI;
            }
            if (extra != null && sc == FOREIGN) {
                int xs = extra.scriptFor(cp);
                if (xs != 0) sc = xs;
            }
            Group last = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            if (last != null && (sc == OTHER || sc == last.script)) {
                last.sb.appendCodePoint(cp);
            } else if (force != null && last != null && last.script == ARAB && (sc == NUM || sc == EMOJI)
                    && !(numLang != null && sc == NUM) && !(emojiLang != null && sc == EMOJI)) {
                // Urdu/Arabic fix: a number or emoji in the middle of Arabic-script text must not cut the
                // sentence in two (the words after it would lose their context and fall back to the combo box).
                last.sb.appendCodePoint(cp);
            } else if (last != null && last.script == OTHER) {
                last.script = sc;
                last.sb.appendCodePoint(cp);
            } else {
                Group g = new Group(sc);
                g.sb.appendCodePoint(cp);
                groups.add(g);
            }
        }

        for (Group g : groups) {
            String t = g.sb.toString();
            if (t.isEmpty()) continue;
            switch (g.script) {
                case DEVA:
                    runs.add(new Run(t, Lang.HI));
                    break;
                case CJK:
                    runs.add(new Run(t, Lang.ZH));
                    break;
                case ARAB:
                    if (extra != null && extra.persian != null) runs.add(new Run(t, extra.persian));
                    else addArabicScript(runs, t, urOn, arOn, force);
                    break;
                case NUM:
                case EMOJI:
                    if (g.script == NUM && numLang != null) {
                        runs.add(new Run(t, numLang));
                    } else if (g.script == EMOJI && emojiLang != null) {
                        runs.add(new Run(t, emojiLang));
                    } else {
                        runs.add(new Run(t, runs.isEmpty() ? Lang.EN : runs.get(runs.size() - 1).lang));
                    }
                    break;
                case LATIN:
                    runs.add(new Run(t, extra != null && extra.latin != null ? extra.latin : Lang.EN));
                    break;
                default: // FOREIGN, OTHER, and scripts of extra languages
                    if (g.script >= 100 && extra != null) {
                        Lang xl = extra.langFor(g.script, t);
                        runs.add(new Run(t, xl != null ? xl : Lang.EN));
                    } else {
                        runs.add(new Run(t, Lang.EN));
                    }
            }
        }
        return mergeAdjacent(runs);
    }

    private static List<Run> mergeAdjacent(List<Run> runs) {
        List<Run> out = new ArrayList<>();
        for (Run r : runs) {
            if (!out.isEmpty() && out.get(out.size() - 1).lang == r.lang) {
                Run p = out.remove(out.size() - 1);
                out.add(new Run(p.text + r.text, r.lang));
            } else {
                out.add(r);
            }
        }
        return out;
    }

    private static void addArabicScript(List<Run> runs, String t, boolean urOn, boolean arOn, String force) {
        if (force != null) {
            // "Urdu and Arabic reading" checkbox is on.
            if (urOn && arOn) {
                // Word by word: words with Urdu-only letters -> Urdu engine, words with Arabic-only
                // letters -> Arabic engine, undecided words -> the language chosen in the combo box.
                String clean = nfkcKeepSalawat(t);
                for (Piece p : splitWords(clean, "ar".equals(force))) {
                    Lang pl = p.lang != null ? p.lang : (p.arabic ? Lang.AR : Lang.UR);
                    if (pl == Lang.AR || pl == Lang.UR) {
                        runs.add(new Run(UrduArabic.normalizeForTts(p.text, pl == Lang.AR ? "ar" : "ur"), pl));
                    } else {
                        runs.add(new Run(p.text, pl));   // a Word Voice Rule sent this word to another language
                    }
                }
            } else {
                // only one of the two engines is set: it reads everything, with letters cleaned for it
                boolean ar = arOn && !urOn;
                runs.add(new Run(UrduArabic.normalizeForTts(t, ar ? "ar" : "ur"), ar ? Lang.AR : Lang.UR));
            }
            return;
        }
        if (urOn && arOn) {
            int[] ev = evidence(t);
            if (ev[0] == 0 || ev[1] == 0) {
                boolean arabic = ev[0] == 0 && (ev[1] > 0 || softArabicWords(t) > 0);
                runs.add(new Run(t, arabic ? Lang.AR : Lang.UR));
            } else {
                for (Piece p : split(t)) runs.add(new Run(p.text, p.arabic ? Lang.AR : Lang.UR));
            }
        } else if (arOn) {
            runs.add(new Run(t, Lang.AR));
        } else {
            runs.add(new Run(t, Lang.UR));
        }
    }

    // ---------------- Urdu / Arabic letter-form evidence ----------------

    /** {urdu letter count, arabic letter count} */
    static int[] evidence(String text) {
        int ur = 0, ar = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (URDU_CHARS.indexOf(ch) >= 0) ur++;
            else if (ARABIC_CHARS.indexOf(ch) >= 0) ar++;
        }
        return new int[]{ur, ar};
    }

    /** Words of 4+ letters starting with an Arabic joined article. */
    static int softArabicWords(String text) {
        int n = 0;
        for (String w : NON_LETTERS.split(text)) {
            if (w.length() >= 4) {
                for (String p : ARTICLE_PREFIXES) {
                    if (w.startsWith(p)) { n++; break; }
                }
            }
        }
        return n;
    }

    // Letters that only Urdu uses (taken from the UrduArabic code, plus pe)
    private static final String URDU_ONLY_LETTERS =
            "\u0679\u0688\u0691\u06BA\u06D2\u06BE\u0686\u0698\u06AF"
                    + "\u06A9\u06C1\u06CC\u06D3\u06C3\u06C2\u06D0\u06C0\u067E";
    // Letters that only Arabic uses (alef-madda and waw-hamza are also common in Urdu, so they are not here)
    private static final String ARABIC_ONLY_LETTERS =
            "\u0643\u064A\u0629\u0649\u0625\u0623\u064B\u064C\u064D";

    // Urdu letters that Arabic never uses: a word with one of these is surely Urdu
    private static final String URDU_STRONG =
            "\u0679\u0688\u0691\u06BA\u06D2\u0686\u0698\u06AF\u06D3\u06C3\u06C2\u06D0\u06C0\u067E";
    // Letters Urdu, Persian and Indo-Pak written Arabic all use (kaf, yeh, heh, do-chashmi heh): weak Urdu evidence only
    private static final String URDU_WEAK = "\u06A9\u06CC\u06C1\u06BE";

    // Letters that ONLY Urdu has (pe, tte, che, ddal, rre, zhe, gaf, noon ghunna, bari ye, bari ye with hamza). Not even Arabic written the
    // Indo-Pak way (the Quran) uses them, so a word with one of them is Urdu whatever marks it carries. Heh and do-chashmi heh are NOT here:
    // Indo-Pak Arabic writes every heh that way (\u0644\u0644\u0651\u0670\u06C1\u0650), so they only count as weak evidence (see the marks rule).
    private static final String URDU_SURE = "\u067E\u0679\u0686\u0688\u0691\u0698\u06AF\u06BA\u06D2\u06D3";
    // Letter forms that only Arabic-keyboard text has (besides the ones in ARABIC_ONLY_LETTERS): Arabic heh and alef wasla (waw-hamza is common in Urdu: \u0622\u0624, \u06AF\u0627\u0624\u06BA).
    private static final String ARABIC_FORM_EXTRA = "\u0647\u0671";

    /**
     * Smart Urdu handling (check box in Settings, on by default): Urdu-only letters beat diacritics, the built-in Urdu word library
     * is looked up without the marks, and a single isolated mark no longer makes a word Arabic. Off = the old rule (any mark = Arabic).
     */
    private static volatile boolean smartUrdu = true;

    static void setSmartUrdu(boolean on) { smartUrdu = on; }

    static boolean isSmartUrdu() { return smartUrdu; }

    // Tier 4: undiacritized words that belong to Arabic only (checked after removing marks). Built once.
    private static final java.util.HashSet<String> ARABIC_WORDS = new java.util.HashSet<>();
    static {
        String[] w = {
                "\u062E\u0628\u0632", "\u0647\u0630\u0627", "\u0647\u0630\u0647", "\u0647\u0624\u0644\u0627\u0621",
                "\u0627\u0644\u0630\u064A", "\u0627\u0644\u062A\u064A", "\u0627\u0644\u0630\u064A\u0646",
                "\u0627\u0644\u0644\u0630\u064A\u0646", "\u0639\u0644\u0649", "\u0625\u0644\u0649", "\u0627\u0644\u0649",
                "\u0641\u064A", "\u0643\u064A\u0641", "\u0645\u0627\u0630\u0627", "\u0644\u0645\u0627\u0630\u0627",
                "\u0623\u064A\u0646", "\u0627\u064A\u0646", "\u0646\u0639\u0645", "\u0645\u0631\u062D\u0628\u0627",
                "\u0634\u0643\u0631\u0627", "\u0639\u0641\u0648\u0627", "\u062C\u062F\u0627", "\u0647\u0646\u0627",
                "\u0647\u0646\u0627\u0643", "\u0627\u0644\u0622\u0646", "\u0627\u0644\u0627\u0646",
                "\u0627\u0644\u064A\u0648\u0645", "\u063A\u062F\u0627", "\u0623\u0645\u0633", "\u0627\u0645\u0633",
                "\u0623\u0646", "\u0625\u0646", "\u0644\u0646", "\u0644\u0645", "\u062B\u0645", "\u0639\u0646",
                "\u0630\u0644\u0643", "\u0642\u0627\u0644", "\u0642\u0627\u0644\u0648\u0627", "\u0642\u0627\u0644\u062A",
                "\u0627\u0644\u0644\u0647\u0645", "\u0628\u0633\u0645", "\u0631\u0628\u0646\u0627",
                "\u0623\u0648\u0644\u0626\u0643", "\u062D\u064A\u062B", "\u0643\u0627\u0646", "\u0643\u0627\u0646\u0648\u0627",
                "\u0644\u064A\u0633", "\u0645\u0639", "\u062D\u062A\u0649", "\u0628\u064A\u0646", "\u0639\u0646\u062F",
                "\u0648\u0633\u0644\u0645", "\u0648\u0635\u062D\u0628\u0647", "\u0648\u0622\u0644\u0647",
                "\u0645\u0627\u0630\u0627", "\u0623\u0646\u0627", "\u0646\u062D\u0646", "\u0623\u0646\u062A", "\u0647\u0648\u0644\u0627\u0621"
        };
        for (String x : w) ARABIC_WORDS.add(x);
    }

    /** Harakat / Tashkeel, dagger alef and Quranic signs (Indo-Pak and Arabic mushaf). They never carry a letter. */
    static boolean isMark(char ch) {
        return (ch >= 0x064B && ch <= 0x065F) || ch == 0x0670
                || (ch >= 0x06D6 && ch <= 0x06DC) || (ch >= 0x06DF && ch <= 0x06E4)
                || ch == 0x06E7 || ch == 0x06E8 || (ch >= 0x06EA && ch <= 0x06ED);
    }

    // Particles that Urdu writes without the dagger alef; with it (U+0670) they are the Arabic words: علىٰ، إلىٰ، حتىٰ، متىٰ
    private static final java.util.HashSet<String> DAGGER_ARABIC = new java.util.HashSet<>(java.util.Arrays.asList(
            "\u0639\u0644\u06CC", "\u0639\u0644\u0649", "\u0627\u0644\u06CC", "\u0627\u0644\u0649",
            "\u062D\u062A\u06CC", "\u062D\u062A\u0649", "\u0645\u062A\u06CC", "\u0645\u062A\u0649"));

    /** The real vowel signs and shadda / sukun / tanween (U+064B..U+065F): the "diacritics" of Tier 2. */
    static boolean isHarakat(char ch) {
        return ch >= 0x064B && ch <= 0x065F;
    }

    /** Letters only of one token: marks, tatweel, punctuation, digits removed; alef wasla becomes alef. */
    private static String lettersOnly(String tok) {
        StringBuilder b = new StringBuilder(tok.length());
        for (int i = 0; i < tok.length(); i++) {
            char c = tok.charAt(i);
            if (c == '\u0671') c = '\u0627';
            if (c != '\u0640' && Character.isLetter(c)) b.append(c);
        }
        return b.toString();
    }

    /** A word of 4+ letters that starts with a joined Arabic article (al-, lil-, bil- ...). */
    private static boolean startsWithArticle(String tok) {
        String w = lettersOnly(tok);
        if (w.length() < 4) return false;
        for (String p : ARTICLE_PREFIXES) if (w.startsWith(p)) return true;
        return false;
    }

    /** The word "Allah" in any spelling (Arabic heh or Urdu heh, with or without marks). */
    private static boolean isAllahWord(String tok) {
        String w = lettersOnly(tok).replace('\u06C1', '\u0647');
        return "\u0627\u0644\u0644\u0647".equals(w);
    }

    private static boolean isWordChar(char c) {
        if (Character.isLetterOrDigit(c) || c == '\u0640') return true;
        int t = Character.getType(c);
        return t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK || t == Character.COMBINING_SPACING_MARK;
    }

    /**
     * Words of Perso-Arabic text. Every token keeps the punctuation and spaces after it, and the tokens together are
     * exactly the whole text. A word that is glued to the next one only by punctuation ("\u0627\u0644\u0633\u0651\u0644\u0627\u0645)\u06C1\u06CC\u06BA",
     * "\u06C1\u06D2\u06D4\u0622\u0633\u0645\u0627\u0646") is cut there too, so two words never share one decision.
     */
    static List<String> tokenize(String text) {
        List<String> out = new ArrayList<>();
        int n = text.length(), start = 0;
        boolean hasWord = false;
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            boolean ws = Character.isWhitespace(c);
            boolean wc = !ws && isWordChar(c);
            if (i > start) {
                char pv = text.charAt(i - 1);
                boolean pws = Character.isWhitespace(pv);
                boolean cut = (pws && !ws) || (hasWord && wc && !pws && !isWordChar(pv))
                        || (symbolFix && ((c == SALAWAT && isWordChar(pv)) || (pv == SALAWAT && wc)));   // the salawat sign never shares a token with a word
                if (cut) { out.add(text.substring(start, i)); start = i; hasWord = false; }
            }
            if (wc) hasWord = true;
        }
        if (start < n) out.add(text.substring(start));
        return out;
    }

    /** Soft Arabic: a joined article (al-, lil-, bil- ... on a word of 4+ letters) or a common Arabic-only word.
     *  Unlike softArabicWords(), marks inside the word (tashkeel) do not break the check. */
    private static boolean isSoftArabic(String tok) {
        String w = lettersOnly(tok);
        if (w.length() >= 4) {
            for (String p : ARTICLE_PREFIXES) if (w.startsWith(p)) return true;
        }
        return ARABIC_WORDS.contains(w);
    }

    /**
     * Splits Perso-Arabic text into Urdu and Arabic pieces (used by the "Urdu and Arabic reading" checkbox).
     * Every word gets a label from its letters: Urdu-only letters = Urdu, Arabic-only letters = Arabic,
     * Arabic joined article only = soft Arabic, nothing special = undecided.
     * defaultArabic = false (combo box on Urdu): the decision is made sentence by sentence, so Urdu text is
     * not read by the Arabic voice just because of an Arabic-style yeh/kaf or a word like "alfaaz".
     * A sentence without any Urdu word that has Arabic words is Arabic. In a sentence with Urdu words, only a
     * run of 3 or more Arabic words stays Arabic (a quoted Arabic phrase); shorter ones are read as Urdu.
     * defaultArabic = true (combo box on Arabic): words with Urdu-only letters are Urdu, the rest is Arabic.
     */
    static List<Piece> splitWords(String text, boolean defaultArabic) {
        List<String> tokens = tokenize(text);
        List<Piece> out = new ArrayList<>();
        if (tokens.isEmpty()) { out.add(new Piece(text, defaultArabic)); return out; }

        int n = tokens.size();
        // U = Urdu, A = Arabic, S = soft Arabic (article only), N = undecided
        char[] lab = new char[n];
        boolean[] strong = new boolean[n];   // diacritics, a rule or an Arabic-only word: surely Arabic
        boolean[] weakU = new boolean[n];    // Urdu only because of the shared letters kaf / yeh / heh
        boolean[] ends = new boolean[n];     // the token ends a sentence
        Lang[] fixed = null;                 // Tier 1: the language a Word Voice Rule gave to this word
        boolean[] sal = null;                // the token is the salawat sign
        for (int i = 0; i < n; i++) {
            String tok = tokens.get(i);
            ends[i] = endsSentence(tok);

            // Tier 1: Word Voice Rules (exact word first, then the word without diacritics)
            String rc = WordRules.lookup(tok);
            if (rc != null) {
                Lang rl = Lang.byCodeAny(rc);
                if (rl != null) {
                    if (fixed == null) fixed = new Lang[n];
                    fixed[i] = rl;
                    if (rl == Lang.AR) { lab[i] = 'A'; strong[i] = true; }
                    else if (rl == Lang.UR) lab[i] = 'U';
                    else lab[i] = 'N';
                    continue;
                }
            }

            if (symbolFix && tok.indexOf(SALAWAT) >= 0) {
                if (sal == null) sal = new boolean[n];
                sal[i] = true;
                lab[i] = 'N';
                continue;
            }

            int urS = 0, urW = 0, ar = 0, hk = 0, qk = 0, urX = 0, sh = 0;
            boolean arForm = false;      // the token has a letter form that only Arabic-keyboard text uses
            for (int k = 0; k < tok.length(); k++) {
                char ch = tok.charAt(k);
                if (URDU_STRONG.indexOf(ch) >= 0) { urS++; if (URDU_SURE.indexOf(ch) >= 0) urX++; }
                else if (URDU_WEAK.indexOf(ch) >= 0) urW++;
                else if (ARABIC_ONLY_LETTERS.indexOf(ch) >= 0) { ar++; arForm = true; }
                else if (isHarakat(ch)) { hk++; if (ch == '\u0651') sh++; }
                else if (isMark(ch)) qk++;
                else if (ARABIC_FORM_EXTRA.indexOf(ch) >= 0) arForm = true;
            }
            int ur = urS + urW;
            if (isAllahWord(tok)) {
                // The name of Allah is read well by both voices: it follows the words around it (it never counts as a diacritized word).
                if (tok.indexOf('\u0647') >= 0) lab[i] = 'S';
                else { lab[i] = 'U'; weakU[i] = true; }
                continue;
            }
            if (smartUrdu) {
                // Tier 1b: a letter that only Urdu has (\u067E \u0679 \u0686 \u0688 \u0691 \u0698 \u06AF \u06BA \u06D2 \u06D3) makes the word surely Urdu,
                // whatever zabar, zer, pesh or shadda it carries.
                if (urX > 0) { lab[i] = 'U'; continue; }
                // Tier 1c: the built-in Urdu word library, looked up WITHOUT the marks (dil, dukhi, tum, farman-e ...). A word with up to
                // two marks (a shadda counts as a part of the word, not as a mark) written with Urdu letter forms. Words that Indo-Pak Arabic also
                // writes this way (huwa, hum, hiya, kam, lahu ...) win only with one mark; a word with three marks, or with Arabic-keyboard
                // letters, is Arabic text. The word is "weak" Urdu, so inside an Arabic verse it still follows the Arabic words around it.
                if (!arForm && sh <= 1) {
                    int marks = (hk - sh) + qk;
                    if (marks <= 2) {
                        int lib = UrduWords.lookup(tok);
                        if (lib == 1 || (lib == 2 && marks <= 1)) { lab[i] = 'U'; weakU[i] = true; continue; }
                    }
                }
            }
            // Tier 2: diacritics. Two or more marks (zabar + sukun ...) or a joined article with a mark is Arabic. A SINGLE mark on a word
            // without any other Arabic sign (a zer for the izafat, one pesh for the pronunciation) is no longer enough: the word goes on
            // to the letter tiers and, if nothing else is known, takes the language of the words around it.
            // A lone dagger alef or Quranic sign (Urdu "taala", "rahman") is not enough either.
            if (smartUrdu ? (hk + qk >= 2 || (hk >= 1 && startsWithArticle(tok)))
                    : (hk >= 1 || hk + qk >= 2)) { lab[i] = 'A'; strong[i] = true; continue; }
            // Tier 3: letters that belong to only one of the two scripts
            if (qk >= 1 && tok.indexOf('\u0670') >= 0 && DAGGER_ARABIC.contains(lettersOnly(tok))) { lab[i] = 'A'; strong[i] = true; }
            else if (ur > ar) { lab[i] = 'U'; weakU[i] = urS == 0; }
            else if (ar > ur) lab[i] = 'A';
            // Tier 4: words of Arabic vocabulary written without diacritics, then the joined article al-
            // "wa-sallam" after "alayhi" typed with Urdu letters is the Urdu salawat, not an Arabic word of its own
            else if (symbolFix && ur == 0 && i > 0 && lettersOnly(tok).equals("\u0648\u0633\u0644\u0645")
                    && lettersOnly(tokens.get(i - 1)).equals("\u0639\u0644\u06CC\u06C1")) lab[i] = 'N';
            else if (ur == 0 && ARABIC_WORDS.contains(lettersOnly(tok))) { lab[i] = 'A'; strong[i] = true; }
            else if (ur == 0 && isSoftArabic(tok)) lab[i] = 'S';
            else lab[i] = 'N';
        }

        // A word with only the shared letters (for example the Urdu-form heh in an Indo-Pak "Allah" or a yeh in an unmarked
        // Arabic word) that stands between two heavily vowelled Arabic words belongs to the Arabic phrase.
        // The word "Allah" needs only one heavily vowelled Arabic neighbour, if the other side has no sure Urdu word.
        char[] lab0 = lab.clone();
        for (int i = 0; i < n; i++) {
            if (!weakU[i] || lab0[i] != 'U') continue;
            int lj = -1, rj = -1;
            for (int j = i - 1; j >= 0; j--) {
                if (ends[j]) break;
                if (lab[j] == 'N') continue;
                lj = j;
                break;
            }
            for (int j = i + 1; j < n; j++) {
                if (ends[j - 1]) break;
                if (lab0[j] == 'N') continue;
                rj = j;
                break;
            }
            boolean l = lj >= 0 && strong[lj], r = rj >= 0 && strong[rj];
            boolean sureUrduL = lj >= 0 && lab[lj] == 'U' && !weakU[lj];
            boolean sureUrduR = rj >= 0 && lab0[rj] == 'U' && !weakU[rj];
            boolean allah = isAllahWord(tokens.get(i));
            // "bismillah": the word right next to a heavily vowelled Arabic word is part of that phrase
            boolean nextToArabic = allah && ((i > 0 && !ends[i - 1] && strong[i - 1]) || (i + 1 < n && !ends[i] && strong[i + 1]));
            // a shared-letter word at the edge of a sentence, directly next to a surely Arabic word, goes with it (for example "علی إلى")
            boolean edgeL = lj < 0, edgeR = rj < 0;
            boolean adjL = i > 0 && !ends[i - 1] && strong[i - 1];
            boolean adjR = i + 1 < n && !ends[i] && strong[i + 1];
            boolean take = (l && r) || (adjL && edgeR) || (adjR && edgeL) || nextToArabic
                    || (allah && ((l && !sureUrduR) || (r && !sureUrduL)));
            if (take) { lab[i] = 'A'; strong[i] = true; }
        }

        // 1. The whole text. If it has at least two surely Arabic words (diacritics, Arabic-only letters or Arabic vocabulary)
        //    and not one surely Urdu word (a letter that only Urdu has), it is an Arabic text (a verse, a hadith, a line of a
        //    book): the words that both languages use, and the Urdu-form letters of Indo-Pak Arabic, belong to it. A word
        //    between Arabic words is never given to the Urdu voice. (Word Voice Rules still win.)
        int sureUrdu = 0, strongAr = 0;
        for (int i = 0; i < n; i++) {
            if (fixed != null && fixed[i] != null) continue;
            if (lab[i] == 'U' && !weakU[i]) sureUrdu++;
            else if (lab[i] == 'A' && strong[i]) strongAr++;
        }
        if (sureUrdu == 0 && strongAr >= 2) {
            for (int i = 0; i < n; i++) {
                if (fixed != null && fixed[i] != null) continue;
                if (lab[i] == 'U' || lab[i] == 'N' || lab[i] == 'S') lab[i] = 'A';
            }
        }

        // 2. Sentence by sentence. A sentence with a sign of its language is decided by its own words. A sentence without
        //    any sign (only words that both languages use, a number, a verse mark) takes the language of the sentence
        //    next to it; the combo box (defaultArabic) decides only when there is no sentence with a sign at all.
        java.util.ArrayList<int[]> sents = new java.util.ArrayList<>();
        int sStart = 0;
        while (sStart < n) {
            int e = sStart;
            while (e < n) {
                boolean endHere = ends[e];
                e++;
                if (endHere) break;
            }
            sents.add(new int[]{sStart, e});
            sStart = e;
        }
        boolean[] undecided = new boolean[sents.size()];
        for (int k = 0; k < sents.size(); k++) {
            int[] r = sents.get(k);
            boolean sign = false;
            for (int i = r[0]; i < r[1]; i++) if (lab[i] == 'U' || lab[i] == 'A' || lab[i] == 'S') { sign = true; break; }
            if (!sign) { undecided[k] = true; continue; }
            if (defaultArabic) resolveArabicSentence(lab, r[0], r[1]);
            else resolveUrduSentence(lab, strong, r[0], r[1]);
        }
        for (int k = 0; k < sents.size(); k++) {
            if (!undecided[k]) continue;
            char pick = 0;
            for (int q = k - 1; q >= 0 && pick == 0; q--) if (!undecided[q]) pick = majority(lab, sents.get(q));
            for (int q = k + 1; q < sents.size() && pick == 0; q++) if (!undecided[q]) pick = majority(lab, sents.get(q));
            if (pick == 0) pick = defaultArabic ? 'A' : 'U';
            int[] r = sents.get(k);
            for (int i = r[0]; i < r[1]; i++) lab[i] = pick;
        }
        Lang[] fl = new Lang[n];
        for (int i = 0; i < n; i++) {
            if (fixed != null && fixed[i] != null) fl[i] = fixed[i];   // a Word Voice Rule always wins
            else fl[i] = lab[i] == 'A' ? Lang.AR : Lang.UR;
        }

        // Neighbouring words of the same language are joined into one piece (no word-by-word speaking)
        StringBuilder sb = new StringBuilder();
        Lang cur = fl[0];
        for (int i = 0; i < n; i++) {
            if (fl[i] != cur) {
                out.add(new Piece(sb.toString(), cur));
                sb.setLength(0);
                cur = fl[i];
            }
            String tk = tokens.get(i);
            if (sal != null && sal[i]) {
                tk = tk.replace(String.valueOf(SALAWAT), fl[i] == Lang.UR ? SALAWAT_UR : SALAWAT_AR);
                // a sign that was glued to a word ("huzoor" + sign) gets a space on that side, so two words never run together
                if (i > 0) { String pt = tokens.get(i - 1); if (!pt.isEmpty() && !Character.isWhitespace(pt.charAt(pt.length() - 1))) tk = " " + tk; }
                if (i + 1 < n && !Character.isWhitespace(tk.charAt(tk.length() - 1)) && isWordChar(tk.charAt(tk.length() - 1))) tk = tk + " ";
            }
            sb.append(tk);
        }
        if (sb.length() > 0) out.add(new Piece(sb.toString(), cur));
        return out;
    }

    private static boolean endsSentence(String tok) {
        int end = tok.length();
        while (end > 0 && Character.isWhitespace(tok.charAt(end - 1))) {
            if (tok.charAt(end - 1) == '\n') return true;
            end--;
        }
        if (end == 0) return false;
        char c = tok.charAt(end - 1);
        return c == '.' || c == '!' || c == '?' || c == '\u06D4' || c == '\u061F';
    }

    /** The language of an already decided sentence: 'A' or 'U' by its words, 0 if it is a tie. */
    private static char majority(char[] lab, int[] r) {
        int a = 0, u = 0;
        for (int i = r[0]; i < r[1]; i++) {
            if (lab[i] == 'A') a++;
            else if (lab[i] == 'U') u++;
        }
        return a > u ? 'A' : (u > a ? 'U' : (char) 0);
    }

    /**
     * Final labels for one sentence when the combo box is on Arabic: every token becomes 'U' or 'A'.
     * Urdu words stay Urdu, Arabic words stay Arabic, and a word that cannot be told apart follows the nearest word that can.
     * A sentence without any Urdu word is Arabic (the combo box choice also decides a sentence with no evidence at all).
     */
    private static void resolveArabicSentence(char[] lab, int s, int e) {
        int u = 0, a = 0;
        for (int i = s; i < e; i++) {
            if (lab[i] == 'U') u++;
            else if (lab[i] == 'A') a++;
        }
        if (u == 0) {
            for (int i = s; i < e; i++) lab[i] = 'A';
            return;
        }
        if (a == 0) {
            for (int i = s; i < e; i++) lab[i] = 'U';
            return;
        }
        int i = s;
        while (i < e) {
            if (lab[i] == 'U' || lab[i] == 'A') { i++; continue; }
            int j = i;
            while (j < e && lab[j] != 'U' && lab[j] != 'A') j++;
            char left = i > s ? lab[i - 1] : lab[j];
            char right = j < e ? lab[j] : left;
            int cnt = j - i;
            int leftCount = left == right ? cnt : (cnt + 1) / 2;
            for (int k = i; k < j; k++) lab[k] = (k - i < leftCount) ? left : right;
            i = j;
        }
    }

    /** Final labels for one sentence in Urdu mode: every token becomes 'U' or 'A'. */
    private static void resolveUrduSentence(char[] lab, boolean[] strong, int s, int e) {
        int urCount = 0, arCount = 0;
        for (int i = s; i < e; i++) {
            if (lab[i] == 'U') urCount++;
            else if (lab[i] == 'A' || lab[i] == 'S') arCount++;
        }
        if (arCount == 0) {
            for (int i = s; i < e; i++) lab[i] = 'U';
            return;
        }
        if (urCount == 0) {
            // no Urdu word at all: the sentence is Arabic
            for (int i = s; i < e; i++) lab[i] = 'A';
            return;
        }
        int i = s;
        while (i < e) {
            if (lab[i] == 'U' || lab[i] == 'N') { i++; continue; }
            int start = i, count = 0, heavy = 0, lastAr = i, j = i;
            while (j < e && lab[j] != 'U') {
                if (lab[j] == 'A' || lab[j] == 'S') { count++; lastAr = j; if (strong[j]) heavy++; }
                j++;
            }
            // 3+ Arabic words, or any word with heavy tashkeel (a vowelled Arabic word is Arabic), stay Arabic
            boolean keep = count >= 3 || heavy >= 1;
            for (int k = start; k <= lastAr; k++) lab[k] = keep ? 'A' : 'U';
            i = j;
        }
        for (int k = s; k < e; k++) if (lab[k] != 'A') lab[k] = 'U';
    }

    static final class Piece {
        final String text;
        final boolean arabic;
        /** The exact language (Word Voice Rules can name any language); null = Urdu or Arabic by the flag. */
        final Lang lang;
        Piece(String text, boolean arabic) { this.text = text; this.arabic = arabic; this.lang = null; }
        Piece(String text, Lang lang) { this.text = text; this.arabic = lang == Lang.AR; this.lang = lang; }
    }

    /** Cuts text where the letter evidence flips between Urdu and Arabic, word by word. */
    static List<Piece> split(String text) {
        List<String> tokens = new ArrayList<>();
        Matcher m = TOKEN.matcher(text);
        while (m.find()) tokens.add(m.group());
        int n = tokens.size();
        List<Piece> result = new ArrayList<>();
        if (n == 0) { result.add(new Piece(text, false)); return result; }

        char[] raw = new char[n];
        boolean allN = true;
        for (int i = 0; i < n; i++) {
            String tok = tokens.get(i);
            int[] e = evidence(tok);
            if (e[0] > e[1]) raw[i] = 'U';
            else if (e[1] > e[0]) raw[i] = 'A';
            else if (e[0] == 0 && softArabicWords(tok) > 0) raw[i] = 'A';
            else raw[i] = 'N';
            if (raw[i] != 'N') allN = false;
        }
        if (allN) { result.add(new Piece(text, false)); return result; }

        char[] lab = new char[n];
        int w = 0;
        while (w < n) {
            if (raw[w] != 'N') { lab[w] = raw[w]; w++; continue; }
            int e = w;
            while (e < n && raw[e] == 'N') e++;
            char left = w > 0 ? raw[w - 1] : raw[e];
            char right = e < n ? raw[e] : left;
            int leftCount = left == right ? (e - w) : (e - w + 1) / 2;
            for (int q = w; q < e; q++) lab[q] = (q - w < leftCount) ? left : right;
            w = e;
        }

        // groups: {label, start, end, evidenceWords}
        List<int[]> groups = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int[] last = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            if (last != null && last[0] == lab[i]) {
                last[2] = i + 1;
                if (raw[i] != 'N') last[3]++;
            } else {
                groups.add(new int[]{lab[i], i, i + 1, raw[i] != 'N' ? 1 : 0});
            }
        }
        while (groups.size() > 1) {
            int idx = -1;
            for (int k = 0; k < groups.size(); k++) {
                if (groups.get(k)[3] < 2) { idx = k; break; }
            }
            if (idx < 0) break;
            int[] g = groups.get(idx);
            int[] prev = idx > 0 ? groups.get(idx - 1) : null;
            int[] next = idx + 1 < groups.size() ? groups.get(idx + 1) : null;
            boolean toPrev;
            if (prev == null) toPrev = false;
            else if (next == null) toPrev = true;
            else toPrev = (prev[2] - prev[1]) >= (next[2] - next[1]);
            if (toPrev) { prev[2] = g[2]; prev[3] += g[3]; }
            else { next[1] = g[1]; next[3] += g[3]; }
            groups.remove(idx);
            mergeSameLabel(groups);
        }
        mergeSameLabel(groups);

        for (int[] g : groups) {
            StringBuilder sb = new StringBuilder();
            for (int i = g[1]; i < g[2]; i++) sb.append(tokens.get(i));
            result.add(new Piece(sb.toString(), g[0] == 'A'));
        }
        return result;
    }

    private static void mergeSameLabel(List<int[]> groups) {
        int j = 0;
        while (j < groups.size() - 1) {
            int[] a = groups.get(j), b = groups.get(j + 1);
            if (a[0] == b[0]) {
                a[2] = b[2];
                a[3] += b[3];
                groups.remove(j + 1);
            } else {
                j++;
            }
        }
    }
}
