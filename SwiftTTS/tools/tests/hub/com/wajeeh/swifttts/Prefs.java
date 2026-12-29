package com.wajeeh.swifttts;
final class Prefs {
    static boolean langActive(Object c, Lang l) { return l == Lang.EN || l == Lang.UR || l == Lang.AR; }
    static String engine(Object c, Lang l) { return l == Lang.UR ? "com.google.android.tts" : "es.codefactory.eloquencetts"; }
    static String voice(Object c, Lang l) { return ""; }
    static boolean safeSwitch(Object c) { return true; }
}
