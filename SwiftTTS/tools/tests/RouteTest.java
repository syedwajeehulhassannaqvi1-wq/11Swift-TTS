package com.wajeeh.swifttts;
import java.util.*;
import java.lang.reflect.*;

public class RouteTest {
    static int pass = 0, fail = 0;
    static String show(String s, boolean defAr) {
        StringBuilder sb = new StringBuilder();
        for (ScriptRouter.Piece p : ScriptRouter.splitWords(s, defAr)) sb.append(p.arabic ? "[AR:" : "[UR:").append(p.text).append("]");
        return sb.toString();
    }
    /** expect = "U" all Urdu, "A" all Arabic, else exact show() string */
    static void t(String name, String s, String expect) { t(name, s, expect, false); }
    static void t(String name, String s, String expect, boolean defAr) {
        List<ScriptRouter.Piece> ps = ScriptRouter.splitWords(s, defAr);
        boolean ok;
        String got = show(s, defAr);
        if (expect.equals("U")) ok = ps.size() == 1 && !ps.get(0).arabic;
        else if (expect.equals("A")) ok = ps.size() == 1 && ps.get(0).arabic;
        else ok = got.equals(expect);
        if (ok) pass++; else { fail++; System.out.println("FAIL " + name + (defAr ? " (combo=Arabic)" : "") + "  expect=" + expect + "  got=" + got); }
    }
    public static void main(String[] a) throws Exception {
        ScriptRouter.setSymbolFix(true);
        // ---------- 1. the user's own examples ----------
        for (boolean d : new boolean[]{false, true}) {
            t("dil", "دِل", "U", d);
            t("dukhi", "دُکھی", "U", d);
            t("tum", "تُم", "U", d);
            t("dhoka", "دھوکا", "U", d);
            t("farman-e-mustafa", "فرمانِ مصطفیٰ", "U", d);
            t("sentence1", "میرا دِل بہت دُکھی ہے", "U", d);
            t("sentence2", "تُم کہاں ہو", "U", d);
            t("sentence3", "یہ فرمانِ مصطفیٰ ﷺ ہے", "U", d);
            t("izafat jaan", "جانِ جاناں", "U", d);
            t("izafat maah", "ماہِ رمضان کی آمد ہے", "U", d);
            t("izafat shah", "شاہِ مدینہ", "U", d);
            t("pehle", "پُرانی یادیں", "U", d);          // pe = Urdu-only letter
            t("gaf+zabar", "گَھر کی بات", "U", d);
            t("che+pesh", "کُچھ بھی نہیں", "U", d);
            t("ttay+zer", "ٹِکٹ لے لو", "U", d);
            t("nun ghunna", "ہَوں", "U", d);
            t("bari ye + zer", "کِسے معلوم", "U", d);
            t("shadda only", "سچّا پیار", "U", d);
            t("ik izafat word list", "دلِ ناداں", "U", d);
            t("urdu with arabic keyboard yeh/kaf", "کیا حال ہے", "U", d);
        }
        t("fully vowelled urdu word", "وہ بَہُت اچھا ہے", "U");
        t("fully vowelled urdu word 2", "یہ مُجھے نہیں دِکھتا", "U");
        t("huwa (shared with Indo-Pak Arabic)", "ہُوَ اللّٰہُ", "A");
        t("kam (shared)", "کَمْ لَبِثْتُمْ", "A");
        // ---------- 2. Urdu-only letters beat marks, even next to Arabic ----------
        t("urdu-only letter inside diacritized", "اُس نے پُوچھا", "U");
        t("pe + many marks", "پَرْنَدَہ", "U");
        // ---------- 3. Arabic must stay Arabic ----------
        t("bismillah", "بِسْمِ اللَّهِ الرَّحْمَنِ الرَّحِيمِ", "A");
        t("bismillah indopak", "بِسْمِ اللّٰہِ الرَّحْمٰنِ الرَّحِیْمِ", "A");
        t("ikhlas indopak", "قُلْ ہُوَ اللّٰہُ اَحَدٌ", "A");
        t("fatiha indopak", "اَلْحَمْدُ لِلّٰہِ رَبِّ الْعٰلَمِیْنَ", "A");
        t("fatiha 2 indopak", "الرَّحْمٰنِ الرَّحِیْمِ ۙ مٰلِکِ یَوْمِ الدِّیْنِ", "A");
        t("ayat", "إِنَّ اللَّهَ عَلَىٰ كُلِّ شَيْءٍ قَدِيرٌ", "A");
        t("ya ayyuha", "يَا أَيُّهَا الَّذِينَ آمَنُوا", "A");
        t("ya ayyuha indopak", "یٰۤاَیُّہَا الَّذِیْنَ اٰمَنُوْا", "A");
        t("an", "عَن", "A");
        t("fi", "فِي", "A");
        t("min+sukun", "مِنْ", "A");
        t("unmarked arabic", "هي في البيت", "A");
        t("unmarked arabic 2", "ذلك الكتاب لا ريب فيه", "A");
        t("hadith", "إِنَّمَا الْأَعْمَالُ بِالنِّيَّاتِ", "A");
        t("huwa", "هُوَ الَّذِي", "A");
        t("indopak hum", "ہُمْ فِیْہَا خٰلِدُوْنَ", "A");
        t("tanween", "رَحْمَةً وَشِفَاءً", "A");
        t("arabic sentence short", "كَيْفَ حَالُكَ", "A");
        // ---------- 4. mixed text ----------
        t("urdu + arabic quote", "اللہ تعالیٰ نے فرمایا: اِنَّ اللّٰہَ مَعَ الصّٰبِرِیْنَ، یہ بہت اچھی بات ہے",
          "[UR:اللہ تعالیٰ نے فرمایا: ][AR:اِنَّ اللّٰہَ مَعَ الصّٰبِرِیْنَ، ][UR:یہ بہت اچھی بات ہے]");
        t("urdu + izafat + arabic", "حضورﷺ کا فرمانِ مبارک ہے: إِنَّمَا الْأَعْمَالُ بِالنِّيَّاتِ",
          "[UR:حضور صلی اللہ علیہ وسلم کا فرمانِ مبارک ہے: ][AR:إِنَّمَا الْأَعْمَالُ بِالنِّيَّاتِ]");
        t("arabic then urdu translation", "الْحَمْدُ لِلَّهِ رَبِّ الْعَالَمِينَ۔ تمام تعریفیں اللہ کے لیے ہیں",
          "[AR:الْحَمْدُ لِلَّهِ رَبِّ الْعَالَمِينَ۔ ][UR:تمام تعریفیں اللہ کے لیے ہیں]");
        // ---------- 4b. the salawat sign and one-word Arabic islands ----------
        t("salawat sign in urdu", "فرمانِ مصطفیٰ \uFDFA ہے", "U");
        t("salawat sign in urdu glued", "حضور\uFDFAکا فرمان", "[UR:حضور صلی اللہ علیہ وسلم کا فرمان]");
        t("salawat sign after arabic", "قَالَ رَسُولُ اللَّهِ \uFDFA", "A");
        t("urdu spelled salawat", "حضور صلی اللہ علیہ وسلم نے فرمایا", "U");
        t("urdu spelled salawat 2", "نبی کریم صلی اللہ علیہ وسلم کی سیرت", "U");
        t("arabic spelled salawat in urdu", "نبی کریم صلى الله عليه وسلم کی سیرت", "[UR:نبی کریم ][AR:صلى الله عليه وسلم ][UR:کی سیرت]");
        // ---------- 5. legacy switch ----------
        ScriptRouter.setSmartUrdu(false);
        t("legacy dil", "دِل", "A");
        t("legacy dukhi", "دُکھی", "A");
        ScriptRouter.setSmartUrdu(true);
        t("smart again dil", "دِل", "U");
        // ---------- 6. user rules (Tier 1) still win ----------
        WordRules.setUsable(new HashSet<>(Arrays.asList("ur", "ar", "en")));
        WordRules.put("دِل", "ar");
        t("user rule beats library", "دِل", "A");
        t("user rule normalized", "دل", "A");
        WordRules.remove("دِل");
        t("rule removed", "دِل", "U");
        WordRules.put("مہمان", "ur");
        t("user urdu rule catches vowelled form", "مِہمان آئے", "U");
        WordRules.remove("مہمان");

        // ---------- 7. dictionary invariants ----------
        int n = UrduWords.size();
        if (n >= 5000) pass++; else { fail++; System.out.println("FAIL library too small: " + n); }
        // key() must be idempotent and every stored word must be its own key
        Field f = Class.forName("com.wajeeh.swifttts.UrduWords$Holder").getDeclaredField("SET");
        f.setAccessible(true);
        @SuppressWarnings("unchecked") Set<String> set = (Set<String>) f.get(null);
        int bad = 0;
        for (String w : set) if (!UrduWords.key(w).equals(w)) { bad++; if (bad < 5) System.out.println("key mismatch: " + w); }
        if (bad == 0) pass++; else { fail++; System.out.println("FAIL words that are not their own key: " + bad); }
        // no word of the library may be an Arabic word of the router
        Field af = ScriptRouter.class.getDeclaredField("ARABIC_WORDS"); af.setAccessible(true);
        @SuppressWarnings("unchecked") Set<String> arw = (Set<String>) af.get(null);
        int clash = 0;
        for (String w : arw) { String k = UrduWords.key(w); if (set.contains(k)) { clash++; System.out.println("clash with Arabic word: " + k); } }
        if (clash == 0) pass++; else fail++;
        // the library must not contain a word with an Arabic-only letter form or a tanween
        int arf = 0;
        for (String w : set) for (char c : w.toCharArray()) if ("\u0643\u064A\u0649\u0629\u0647\u0623\u0625".indexOf(c) >= 0) { arf++; break; }
        if (arf == 0) pass++; else { fail++; System.out.println("FAIL words with Arabic letter forms: " + arf); }
        for (String w : new String[]{"دل","دکھی","تم","فرمان","دھوکا","اردو","دنیا","زندگی","ماہ","جان","نام","کہا","کیا","ہے","نے","کو","میں"}) {
            if (!UrduWords.isUrdu(w)) { fail++; System.out.println("FAIL not in library: " + w); }
        }
        // marks removed on lookup
        if (UrduWords.isUrdu("دِلْ") && UrduWords.isUrdu("دُکھّی") && UrduWords.isUrdu("نانِ") && UrduWords.isUrdu("فرمانِ") && UrduWords.isUrdu("دکھّی") ) pass++; else { fail++; System.out.println("FAIL isUrdu with marks"); }
        if (!UrduWords.isUrdu("الرَّحْمٰنِ") && !UrduWords.isUrdu("") && !UrduWords.isUrdu("abc")) pass++; else { fail++; System.out.println("FAIL isUrdu negatives"); }

        // ---------- 8. performance ----------
        String para = "میرا دِل بہت دُکھی ہے اور تُم کہاں ہو؟ یہ فرمانِ مصطفیٰ ﷺ ہے۔ بِسْمِ اللَّهِ الرَّحْمَنِ الرَّحِيمِ۔ ماہِ رمضان کی آمد ہے۔ ";
        StringBuilder big = new StringBuilder();
        while (big.length() < 13600) big.append(para);
        String text = big.toString();
        for (int i = 0; i < 30; i++) ScriptRouter.splitWords(text, false);   // warm up
        long t0 = System.nanoTime();
        int runs = 200;
        for (int i = 0; i < runs; i++) ScriptRouter.splitWords(text, false);
        double ms = (System.nanoTime() - t0) / 1e6 / runs;
        System.out.printf("splitWords on %d chars: %.2f ms per call%n", text.length(), ms);
        long b0 = System.nanoTime(); UrduWords.warmUp(); System.out.printf("library build/lookup ready (already built): %.2f ms%n", (System.nanoTime()-b0)/1e6);

        System.out.println("PASS " + pass + "  FAIL " + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}
