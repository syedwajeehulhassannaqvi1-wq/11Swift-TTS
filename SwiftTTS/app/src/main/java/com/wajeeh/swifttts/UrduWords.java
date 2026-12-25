package com.wajeeh.swifttts;

import java.util.HashSet;

/**
 * Built-in Urdu word library (Tier 1b of the Urdu / Arabic routing).
 *
 * Urdu writers often put ONE mark on a plain Urdu word, either so that it is said correctly (dil, dukhi, tum) or for the
 * izafat (farman-e-Mustafa: a zer under the last letter). Such a word is Urdu, however many marks it has. The word is
 * therefore looked up WITHOUT its marks: zabar, zer, pesh, shadda, sukun, dagger alef and the Quranic signs are removed first.
 *
 * Words are kept in one HashSet (about 6500 entries, 400 KB). It is built once, lazily and thread-safely (App starts it
 * on a background thread, so the first reading never waits for it). A lookup is O(length of the word).
 *
 * The word data is in UrduWordData (generated from tools/urdu_words.txt).
 */
final class UrduWords {
    private UrduWords() { }

    private static final class Holder {
        static final HashSet<String> SET = build();
    }

    private static HashSet<String> build() {
        HashSet<String> s = new HashSet<>(16384);
        for (String block : UrduWordData.BLOCKS) {
            int n = block.length(), i = 0;
            while (i < n) {
                int j = block.indexOf(' ', i);
                if (j < 0) j = n;
                if (j > i) s.add(block.substring(i, j));
                i = j + 1;
            }
        }
        return s;
    }

    /** Builds the library now (call from a background thread). Returns the number of words. */
    static int warmUp() {
        return Holder.SET.size();
    }

    static int size() {
        return Holder.SET.size();
    }

    /**
     * The word as the library stores it: marks, tatweel and invisible characters removed, and the Arabic-keyboard letter
     * forms made Urdu (kaf, yeh, alef maksura, heh, teh marbuta, hamza-alef). MUST stay identical to key() in
     * tools/gen_urdu_words.py. Returns "" when the token has no letter.
     */
    static String key(String tok) {
        int n = tok.length();
        StringBuilder b = null;
        for (int i = 0; i < n; i++) {
            char c = tok.charAt(i);
            char m = c;
            if (ScriptRouter.isMark(c) || c == '\u0640' || c == '\u200C' || c == '\u200D' || c == '\u200E'
                    || c == '\u200F' || c == '\uFEFF' || !Character.isLetter(c)) {
                if (b == null) { b = new StringBuilder(n); b.append(tok, 0, i); }
                continue;
            }
            switch (c) {
                case '\u0671': case '\u0623': case '\u0625': m = '\u0627'; break;
                case '\u0643': m = '\u06A9'; break;
                case '\u064A': case '\u0649': m = '\u06CC'; break;
                case '\u0647': case '\u0629': case '\u06C2': case '\u06C0': case '\u06C3': m = '\u06C1'; break;
                case '\u06D3': m = '\u06D2'; break;
                default: break;
            }
            if (b != null) b.append(m);
            else if (m != c) { b = new StringBuilder(n); b.append(tok, 0, i).append(m); }
        }
        return b == null ? tok : b.toString();
    }

    /**
     * Words that Urdu uses but that Indo-Pak Arabic (the Quran printed in Pakistan and India) writes with the very same letters:
     * huwa / hum / hiya (hu, hum, hi), kam, lahu, bihi, minhu, fihi, anhu, alayhi, and ab. A word like these with TWO marks is Arabic text
     * (the Urdu heh, kaf and yeh are used there), so for them the library only wins when the word has one mark at most.
     */
    private static final HashSet<String> SHARED = new HashSet<>(java.util.Arrays.asList(
            "\u06C1\u0648", "\u06C1\u0645", "\u06C1\u06CC", "\u06A9\u0645", "\u0644\u06C1", "\u0644\u06C1\u0645",
            "\u0628\u06C1", "\u0645\u0646\u06C1", "\u0641\u06CC\u06C1", "\u0639\u0646\u06C1", "\u0639\u0644\u06CC\u06C1",
            "\u0627\u0628"));

    /** 0 = not a library word, 1 = a library word, 2 = a library word that Indo-Pak Arabic also uses (see SHARED). */
    static int lookup(String tok) {
        String k = key(tok);
        int len = k.length();
        if (len == 0 || len > 24) return 0;
        HashSet<String> set = Holder.SET;
        if (!set.contains(k)) {
            // the izafat after a word that ends in a vowel letter is written with a hamza (dua-e, zindagi-e)
            char last = k.charAt(len - 1);
            if ((last == '\u0621' || last == '\u0626') && len > 2) {
                k = k.substring(0, len - 1);
                if (!set.contains(k)) return 0;
            } else {
                return 0;
            }
        }
        return SHARED.contains(k) ? 2 : 1;
    }

    /** True if the token (with or without marks) is a word of the library. */
    static boolean isUrdu(String tok) {
        return lookup(tok) != 0;
    }
}
