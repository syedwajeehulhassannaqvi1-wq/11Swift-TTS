package com.wajeeh.swifttts;

import java.util.Locale;

/** The five main languages, plus extra languages the user can switch on (checkbox) in the Voices tab. */
final class Lang {
    final String code;
    final String name;
    final Locale locale;
    final String sample;
    final String[] aliases;
    /** true for the five main languages (always usable); false for the extra languages. */
    final boolean core;

    private Lang(String code, String name, Locale locale, String sample, String... aliases) {
        this(true, code, name, locale, sample, aliases);
    }

    private Lang(boolean core, String code, String name, Locale locale, String sample, String... aliases) {
        this.core = core;
        this.code = code;
        this.name = name;
        this.locale = locale;
        this.sample = sample;
        this.aliases = aliases;
    }

    static final Lang EN = new Lang("en", "English", Locale.US,
            "This is a test of the English voice.", "en");
    static final Lang UR = new Lang("ur", "Urdu", new Locale("ur", "PK"),
            "\u06CC\u06C1 \u0627\u0631\u062F\u0648 \u0622\u0648\u0627\u0632 \u06A9\u0627 \u0679\u06CC\u0633\u0679 \u06C1\u06D2\u06D4", "ur");
    static final Lang AR = new Lang("ar", "Arabic", new Locale("ar"),
            "\u0645\u0631\u062D\u0628\u0627\u060C \u0647\u0630\u0627 \u0627\u062E\u062A\u0628\u0627\u0631 \u0644\u0644\u0635\u0648\u062A \u0627\u0644\u0639\u0631\u0628\u064A.", "ar");
    static final Lang HI = new Lang("hi", "Hindi", new Locale("hi", "IN"),
            "\u092F\u0939 \u0939\u093F\u0902\u0926\u0940 \u0906\u0935\u093E\u091C\u093C \u0915\u093E \u092A\u0930\u0940\u0915\u094D\u0937\u0923 \u0939\u0948\u0964", "hi");
    static final Lang ZH = new Lang("zh", "Chinese", Locale.SIMPLIFIED_CHINESE,
            "\u4F60\u597D\uFF0C\u8FD9\u662F\u4E2D\u6587\u8BED\u97F3\u6D4B\u8BD5\u3002", "zh", "cmn", "yue", "zho");

    static final Lang[] ALL = {EN, UR, AR, HI, ZH};

    // Extra languages (off until ticked in the Voices tab)
    static final Lang FAX = new Lang(false, "fa", "Persian", new Locale("fa", "IR"),
            "\u0627\u06CC\u0646 \u06CC\u06A9 \u0622\u0632\u0645\u0627\u06CC\u0634 \u0635\u062F\u0627\u06CC \u0641\u0627\u0631\u0633\u06CC \u0627\u0633\u062A.", "fa", "fas", "per");
    static final Lang BNX = new Lang(false, "bn", "Bengali", new Locale("bn", "BD"),
            "\u098F\u099F\u09BF \u09AC\u09BE\u0982\u09B2\u09BE \u0995\u09A3\u09CD\u09A0\u09C7\u09B0 \u098F\u0995\u099F\u09BF \u09AA\u09B0\u09C0\u0995\u09CD\u09B7\u09BE\u0964", "bn", "ben");
    static final Lang DEX = new Lang(false, "de", "German", new Locale("de", "DE"),
            "Dies ist ein Test der deutschen Stimme.", "de", "deu", "ger");
    static final Lang FRX = new Lang(false, "fr", "French", new Locale("fr", "FR"),
            "Ceci est un test de la voix fran\u00E7aise.", "fr", "fra", "fre");
    static final Lang ESX = new Lang(false, "es", "Spanish", new Locale("es", "ES"),
            "Esta es una prueba de la voz en espa\u00F1ol.", "es", "spa");
    static final Lang PTX = new Lang(false, "pt", "Portuguese", new Locale("pt", "BR"),
            "Este \u00E9 um teste da voz em portugu\u00EAs.", "pt", "por");
    static final Lang ITX = new Lang(false, "it", "Italian", new Locale("it", "IT"),
            "Questo \u00E8 un test della voce italiana.", "it", "ita");
    static final Lang TRX = new Lang(false, "tr", "Turkish", new Locale("tr", "TR"),
            "Bu, T\u00FCrk\u00E7e sesin bir testidir.", "tr", "tur");
    static final Lang RUX = new Lang(false, "ru", "Russian", new Locale("ru", "RU"),
            "\u042D\u0442\u043E \u043F\u0440\u043E\u0432\u0435\u0440\u043A\u0430 \u0440\u0443\u0441\u0441\u043A\u043E\u0433\u043E \u0433\u043E\u043B\u043E\u0441\u0430.", "ru", "rus");
    static final Lang UKX = new Lang(false, "uk", "Ukrainian", new Locale("uk", "UA"),
            "\u0426\u0435 \u043F\u0435\u0440\u0435\u0432\u0456\u0440\u043A\u0430 \u0443\u043A\u0440\u0430\u0457\u043D\u0441\u044C\u043A\u043E\u0433\u043E \u0433\u043E\u043B\u043E\u0441\u0443.", "uk", "ukr");
    static final Lang KOX = new Lang(false, "ko", "Korean", new Locale("ko", "KR"),
            "\uC774\uAC83\uC740 \uD55C\uAD6D\uC5B4 \uC74C\uC131 \uD14C\uC2A4\uD2B8\uC785\uB2C8\uB2E4.", "ko", "kor");
    static final Lang TAX = new Lang(false, "ta", "Tamil", new Locale("ta", "IN"),
            "\u0B87\u0BA4\u0BC1 \u0BA4\u0BAE\u0BBF\u0BB4\u0BCD \u0B95\u0BC1\u0BB0\u0BB2\u0BBF\u0BA9\u0BCD \u0B9A\u0BCB\u0BA4\u0BA9\u0BC8.", "ta", "tam");
    static final Lang TEX = new Lang(false, "te", "Telugu", new Locale("te", "IN"),
            "\u0C07\u0C26\u0C3F \u0C24\u0C46\u0C32\u0C41\u0C17\u0C41 \u0C38\u0C4D\u0C35\u0C30\u0C02 \u0C2F\u0C4A\u0C15\u0C4D\u0C15 \u0C2A\u0C30\u0C40\u0C15\u0C4D\u0C37.", "te", "tel");
    static final Lang GUX = new Lang(false, "gu", "Gujarati", new Locale("gu", "IN"),
            "\u0A86 \u0A97\u0AC1\u0A9C\u0AB0\u0ABE\u0AA4\u0AC0 \u0A85\u0AB5\u0ABE\u0A9C\u0AA8\u0AC1\u0A82 \u0AAA\u0AB0\u0AC0\u0A95\u0ACD\u0AB7\u0AA3 \u0A9B\u0AC7.", "gu", "guj");
    static final Lang PAX = new Lang(false, "pa", "Punjabi", new Locale("pa", "IN"),
            "\u0A07\u0A39 \u0A2A\u0A70\u0A1C\u0A3E\u0A2C\u0A40 \u0A06\u0A35\u0A3E\u0A1C\u0A3C \u0A26\u0A40 \u0A1C\u0A3E\u0A02\u0A1A \u0A39\u0A48\u0964", "pa", "pan");
    static final Lang KNX = new Lang(false, "kn", "Kannada", new Locale("kn", "IN"),
            "\u0C87\u0CA6\u0CC1 \u0C95\u0CA8\u0CCD\u0CA8\u0CA1 \u0CA7\u0CCD\u0CB5\u0CA8\u0CBF\u0CAF \u0CAA\u0CB0\u0CC0\u0C95\u0CCD\u0CB7\u0CC6.", "kn", "kan");
    static final Lang MLX = new Lang(false, "ml", "Malayalam", new Locale("ml", "IN"),
            "\u0D07\u0D24\u0D4D \u0D2E\u0D32\u0D2F\u0D3E\u0D33\u0D02 \u0D36\u0D2C\u0D4D\u0D26\u0D24\u0D4D\u0D24\u0D3F\u0D28\u0D4D\u0D31\u0D46 \u0D2A\u0D30\u0D40\u0D15\u0D4D\u0D37\u0D23\u0D2E\u0D3E\u0D23\u0D4D.", "ml", "mal");

    /** An extra language (German, French, Persian ...): it has no letters of its own, so it must be asked for by its language. */
    boolean isExtra() {
        for (Lang x : EXTRA) if (x == this) return true;
        return false;
    }

    static final Lang[] EXTRA = {FAX, BNX, DEX, FRX, ESX, PTX, ITX, TRX, RUX, UKX, KOX, TAX, TEX, GUX, PAX, KNX, MLX};

    /** The five main languages followed by the extra ones, in the order shown in the Voices tab. */
    static final Lang[] EVERY = new Lang[ALL.length + EXTRA.length];
    static {
        System.arraycopy(ALL, 0, EVERY, 0, ALL.length);
        System.arraycopy(EXTRA, 0, EVERY, ALL.length, EXTRA.length);
    }

    static Lang byCode(String code) {
        for (Lang l : ALL) if (l.code.equals(code)) return l;
        return null;
    }

    /** Finds any language (main or extra) by its short code, e.g. "de". */
    static Lang byCodeAny(String code) {
        for (Lang l : EVERY) if (l.code.equals(code)) return l;
        return null;
    }

    /** Finds an extra language from a 2-letter or 3-letter code as sent by Android; null if it is not one. */
    static Lang extraFromAndroid(String lang) {
        if (lang == null) return null;
        String s = lang.replace('_', '-').split("-")[0].toLowerCase(Locale.ROOT);
        for (Lang l : EXTRA) for (String a : l.aliases) if (a.equals(s)) return l;
        return null;
    }

    /** Accepts 2-letter or 3-letter language codes as sent by Android. */
    static Lang fromAndroid(String lang) {
        if (lang == null) return null;
        String s = lang.toLowerCase(Locale.ROOT);
        switch (s) {
            case "en": case "eng": return EN;
            case "ur": case "urd": return UR;
            case "ar": case "ara": return AR;
            case "hi": case "hin": return HI;
            case "zh": case "zho": case "chi": case "cmn": return ZH;
            default: return null;
        }
    }

    /** True if a voice/locale language tag belongs to this language. */
    boolean matches(String voiceLang) {
        if (voiceLang == null) return false;
        String p = voiceLang.replace('_', '-').split("-")[0].toLowerCase(Locale.ROOT);
        if (p.isEmpty()) return false;
        for (String a : aliases) if (a.equals(p)) return true;
        return fromAndroid(p) == this;
    }
}
