package com.wajeeh.swifttts;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;

/** Per-language settings: engine package, voice name, speed %, pitch %. */
final class Prefs {
    private static SharedPreferences sp(Context c) {
        Context a = c.getApplicationContext();
        SharedPreferences s = a.getSharedPreferences("switcher", Context.MODE_PRIVATE);
        if (!shownReady) prepareShown(a, s);
        return s;
    }

    /** The one place where all settings are stored (used by Backup and Restore). */
    static SharedPreferences store(Context c) { return sp(c); }

    private static volatile boolean shownReady;

    /**
     * Runs once, before anything is read. A NEW install shows only English. An install that already existed
     * (an update) keeps exactly the languages it showed before: every language gets its old value written down
     * once, so the new default can never change what an old user already sees.
     */
    private static synchronized void prepareShown(Context a, SharedPreferences s) {
        if (shownReady) return;
        try {
            // Was this app installed (and used) before this version? Decided before anything is written below.
            boolean oldInstall = !s.getAll().isEmpty();
            if (!oldInstall) {
                try {
                    PackageInfo pi0 = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
                    oldInstall = pi0.lastUpdateTime - pi0.firstInstallTime > 60000L;
                } catch (Throwable ignored) { }
            }
            if (!s.getBoolean("defaults36.init", false)) {
                // New defaults (speech rate 30, Urdu/Arabic fix on) are for NEW installs. An install that already existed
                // keeps exactly what it had: the old values are written down once, so nothing changes by itself.
                SharedPreferences.Editor d = s.edit();
                if (oldInstall) {
                    for (Lang l : Lang.EVERY) {
                        if (!s.contains(l.code + ".rate")) d.putInt(l.code + ".rate", OLD_DEFAULT_RATE);
                    }
                    if (!s.contains("urarfix")) d.putBoolean("urarfix", false);
                }
                d.putBoolean("defaults36.init", true);
                d.commit();
            }
            if (!s.getBoolean("sound.v2.init", false)) {
                // The 120 old bells became 10 clearly different ones: a saved choice becomes the most similar new bell.
                SharedPreferences.Editor sd = s.edit();
                for (int k = 0; k < SoundDetector.COUNT; k++) {
                    String key = "snd." + k + ".bell";
                    if (s.contains(key)) sd.putInt(key, SoundBank.fromOld(s.getInt(key, 0)));
                }
                sd.putBoolean("sound.v2.init", true);
                sd.commit();
            }
            if (!s.getBoolean("shown.init", false)) {
                boolean existing = oldInstall;   // decided above, before the new-defaults step wrote anything
                SharedPreferences.Editor e = s.edit();
                if (existing) {
                    for (Lang l : Lang.EVERY) {
                        if (!s.contains(l.code + ".shown")) e.putBoolean(l.code + ".shown", l.core);
                    }
                }
                e.putBoolean("shown.init", true);
                e.commit();
            }
            shownReady = true;
        } catch (Throwable ignored) {
            // tried again on the next read
        }
    }

    static String engine(Context c, Lang l) {
        try { return sp(c).getString(l.code + ".engine", ""); } catch (Throwable t) { return ""; }
    }

    static String voice(Context c, Lang l) {
        try { return sp(c).getString(l.code + ".voice", ""); } catch (Throwable t) { return ""; }
    }

    /** Speech rate slider value of a new install (an existing install keeps its own values). */
    static final int DEFAULT_RATE = 30;
    private static final int OLD_DEFAULT_RATE = 100;

    static int rate(Context c, Lang l) {
        try { return Math.max(0, Math.min(100, sp(c).getInt(l.code + ".rate", DEFAULT_RATE))); } catch (Throwable t) { return DEFAULT_RATE; }
    }

    /**
     * Pitch slider value, 0 to 100. 50 is the normal pitch of every engine (the engine's own 100 percent).
     * A pitch saved by an older version (50 to 100, where 100 was normal) is converted once on reading,
     * so it sounds exactly the same as before.
     */
    static int pitch(Context c, Lang l) {
        try {
            SharedPreferences s = sp(c);
            String k = l.code + ".pitch2";
            if (s.contains(k)) return Math.max(0, Math.min(100, s.getInt(k, 50)));
            if (s.contains(l.code + ".pitch")) {
                int old = Math.min(100, s.getInt(l.code + ".pitch", 100));
                return Math.max(0, Math.min(100, old - 50));
            }
            return 50;
        } catch (Throwable t) { return 50; }
    }

    /** The pitch handed to the engine for a slider value: 0 = 0.5, 50 = 1.0 (normal), 100 = 2.0. */
    static float pitchFactor(int v) {
        int x = Math.max(0, Math.min(100, v));
        return x <= 50 ? 0.5f + x / 100f : x / 50f;
    }

    /** Volume slider value of one language, 0 to 100. 50 = normal volume (100 percent), 100 = double (200 percent). */
    static int volume(Context c, Lang l) {
        try { return Math.max(0, Math.min(100, sp(c).getInt(l.code + ".volume", 50))); } catch (Throwable t) { return 50; }
    }

    static void setVolume(Context c, Lang l, int v) {
        sp(c).edit().putInt(l.code + ".volume", Math.max(0, Math.min(100, v))).apply();
    }

    /** Persistent "keep TTS active" notification / foreground service. On by default. */
    /** Engines are kept awake all the time, also with the screen off. Off by default. */
    static boolean alwaysAwake(Context c) {
        try { return sp(c).getBoolean("alwaysawake", false) && keepAlive(c); } catch (Throwable t) { return false; }
    }

    static void setAlwaysAwake(Context c, boolean v) {
        sp(c).edit().putBoolean("alwaysawake", v).apply();
    }

    /** How often the engines are woken when "awake all the time" is on, in milliseconds (30000 to 60000). */
    static long awakeMs(Context c) {
        try { return Math.max(30000, Math.min(60000, sp(c).getInt("alwaysawake.ms", 30000))); } catch (Throwable t) { return 30000; }
    }

    static void setAwakeMs(Context c, int ms) {
        sp(c).edit().putInt("alwaysawake.ms", ms).apply();
    }

    static boolean keepAlive(Context c) {
        try { return sp(c).getBoolean("keepalive", true); } catch (Throwable t) { return true; }
    }

    static void setKeepAlive(Context c, boolean v) {
        sp(c).edit().putBoolean("keepalive", v).apply();
    }

    /** Raise the accessibility volume to maximum during phone calls. On by default. */
    static boolean callVolume(Context c) {
        try { return sp(c).getBoolean("callvolume", true); } catch (Throwable t) { return true; }
    }

    static void setCallVolume(Context c, boolean v) {
        sp(c).edit().putBoolean("callvolume", v).apply();
    }

    /** Accessibility volume before the call raised it; -1 when nothing is saved. */
    static int savedCallVolume(Context c) {
        try { return sp(c).getInt("callvolume.saved", -1); } catch (Throwable t) { return -1; }
    }

    static void setSavedCallVolume(Context c, int v) {
        sp(c).edit().putInt("callvolume.saved", v).apply();
    }

    /** Whether logs are recorded. On by default. */
    static boolean logsEnabled(Context c) {
        try { return sp(c).getBoolean("logs", true); } catch (Throwable t) { return true; }
    }

    static void setLogsEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("logs", v).apply();
    }

    /** Resume reading: only texts of MORE than this many characters are remembered (800 by default). */
    static int resumeMinChars(Context c) {
        try { return Math.max(1, Math.min(1000000, sp(c).getInt("resume.minchars", ResumeStore.DEFAULT_MIN_CHARS))); }
        catch (Throwable t) { return ResumeStore.DEFAULT_MIN_CHARS; }
    }

    static void setResumeMinChars(Context c, int chars) {
        sp(c).edit().putInt("resume.minchars", Math.max(1, Math.min(1000000, chars))).apply();
    }

    /** How far back a resumed reading starts (ResumeStore.BACK_*): by default the start of the sentence that was being read. */
    static int resumeBackMode(Context c) {
        try { return Math.max(0, Math.min(5, sp(c).getInt("resume.back", ResumeStore.BACK_SENT_START))); }
        catch (Throwable t) { return ResumeStore.BACK_SENT_START; }
    }

    static void setResumeBackMode(Context c, int mode) {
        sp(c).edit().putInt("resume.back", Math.max(0, Math.min(5, mode))).apply();
    }

    /** "Characters back" of the resume offset (5 to 2000, 50 by default). */
    static int resumeBackChars(Context c) {
        try { return Math.max(5, Math.min(2000, sp(c).getInt("resume.backchars", 50))); } catch (Throwable t) { return 50; }
    }

    static void setResumeBackChars(Context c, int v) {
        sp(c).edit().putInt("resume.backchars", Math.max(5, Math.min(2000, v))).apply();
    }

    /** "Words back" of the resume offset (1 to 200, 5 by default). */
    static int resumeBackWords(Context c) {
        try { return Math.max(1, Math.min(200, sp(c).getInt("resume.backwords", 5))); } catch (Throwable t) { return 5; }
    }

    static void setResumeBackWords(Context c, int v) {
        sp(c).edit().putInt("resume.backwords", Math.max(1, Math.min(200, v))).apply();
    }

    /** "Safe Urdu / Arabic switching" for an engine app that is used for both languages. On by default. */
    static boolean safeSwitch(Context c) {
        try { return sp(c).getBoolean("safe.switch", true); } catch (Throwable t) { return true; }
    }

    static void setSafeSwitch(Context c, boolean on) {
        sp(c).edit().putBoolean("safe.switch", on).apply();
    }

    /** "Punctuation and Symbols": 0 engine decides, 1 none, 2 some, 3 most, 4 all (see Symbols). Engine decides by default. */
    static int symbolLevel(Context c) {
        try { return Math.max(0, Math.min(4, sp(c).getInt("symbols.level", 0))); } catch (Throwable t) { return 0; }
    }

    static void setSymbolLevel(Context c, int level) {
        sp(c).edit().putInt("symbols.level", Math.max(0, Math.min(4, level))).apply();
    }

    /** Urdu/Arabic reading fix (checkbox). On for a new install; an install that existed keeps its old choice. */
    static boolean urArFix(Context c) {
        try { return sp(c).getBoolean("urarfix", true); } catch (Throwable t) { return true; }
    }

    static void setUrArFix(Context c, boolean v) {
        sp(c).edit().putBoolean("urarfix", v).apply();
    }

    /** Language for undecided words when the fix is on: "ur" (default) or "ar". */
    static String urArMode(Context c) {
        try {
            String m = sp(c).getString("urarmode", "ur");
            return "ar".equals(m) ? "ar" : "ur";
        } catch (Throwable t) { return "ur"; }
    }

    static void setUrArMode(Context c, String m) {
        sp(c).edit().putString("urarmode", "ar".equals(m) ? "ar" : "ur").apply();
    }

    /** "Read numbers in a language" checkbox. Off by default, so nothing changes until it is ticked. */
    static boolean numbersOn(Context c) {
        try { return sp(c).getBoolean("numbers", false); } catch (Throwable t) { return false; }
    }

    static void setNumbersOn(Context c, boolean v) {
        sp(c).edit().putBoolean("numbers", v).apply();
    }

    /** Language that reads the numbers (short code), English by default. */
    static String numbersLang(Context c) {
        try {
            String code = sp(c).getString("numbers.lang", "en");
            return Lang.byCodeAny(code) != null ? code : "en";
        } catch (Throwable t) { return "en"; }
    }

    static void setNumbersLang(Context c, String code) {
        sp(c).edit().putString("numbers.lang", code).apply();
    }

    /** "Read emoji in a language" checkbox. Off by default, so nothing changes until it is ticked. */
    static boolean emojiOn(Context c) {
        try { return sp(c).getBoolean("emoji", false); } catch (Throwable t) { return false; }
    }

    static void setEmojiOn(Context c, boolean v) {
        sp(c).edit().putBoolean("emoji", v).apply();
    }

    /** Language that reads the emoji (short code), English by default. */
    static String emojiLang(Context c) {
        try {
            String code = sp(c).getString("emoji.lang", "en");
            return Lang.byCodeAny(code) != null ? code : "en";
        } catch (Throwable t) { return "en"; }
    }

    static void setEmojiLang(Context c, String code) {
        sp(c).edit().putString("emoji.lang", code).apply();
    }

    /** "Phone numbers in groups" checkbox. Off by default, so nothing changes until it is ticked. */
    static boolean phoneOn(Context c) {
        try { return sp(c).getBoolean("phone", false); } catch (Throwable t) { return false; }
    }

    static void setPhoneOn(Context c, boolean v) {
        sp(c).edit().putBoolean("phone", v).apply();
    }

    /** Language that reads the phone numbers (short code), English by default. */
    static String phoneLang(Context c) {
        try {
            String code = sp(c).getString("phone.lang", "en");
            return Lang.byCodeAny(code) != null ? code : "en";
        } catch (Throwable t) { return "en"; }
    }

    static void setPhoneLang(Context c, String code) {
        sp(c).edit().putString("phone.lang", code).apply();
    }

    /** How many digits of a phone number are read together: 1, 2, 3 or 4 (default 3). */
    static int phoneGroup(Context c) {
        try { return Math.max(1, Math.min(4, sp(c).getInt("phone.group", 3))); } catch (Throwable t) { return 3; }
    }

    static void setPhoneGroup(Context c, int n) {
        sp(c).edit().putInt("phone.group", Math.max(1, Math.min(4, n))).apply();
    }

    /** "Continue reading" checkbox. Off by default. */
    static boolean resumeOn(Context c) {
        try { return sp(c).getBoolean("resume", false); } catch (Throwable t) { return false; }
    }

    static void setResumeOn(Context c, boolean v) {
        sp(c).edit().putBoolean("resume", v).apply();
    }

    /** "Restart a stuck TTS". Off by default. */
    static boolean forceStuckOn(Context c) {
        try { return sp(c).getBoolean("force.resume", false); } catch (Throwable t) { return false; }
    }

    static void setForceStuckOn(Context c, boolean v) {
        sp(c).edit().putBoolean("force.resume", v).apply();
    }

    /** "Slow TTS: wait longer, then restart". Off by default. */
    static boolean forceSlowOn(Context c) {
        try { return sp(c).getBoolean("force.resume.slow", false); } catch (Throwable t) { return false; }
    }

    static void setForceSlowOn(Context c, boolean v) {
        sp(c).edit().putBoolean("force.resume.slow", v).apply();
    }

    /** "Keep the Bluetooth headset awake". Off by default. */
    static boolean btKeepOn(Context c) {
        try { return sp(c).getBoolean("bt.keep", false); } catch (Throwable t) { return false; }
    }

    static void setBtKeepOn(Context c, boolean v) {
        sp(c).edit().putBoolean("bt.keep", v).apply();
    }

    /** "Separate accessibility and media volume". Off by default. */
    static boolean separateVolume(Context c) {
        try { return sp(c).getBoolean("volume.separate", false); } catch (Throwable t) { return false; }
    }

    static void setSeparateVolume(Context c, boolean v) {
        sp(c).edit().putBoolean("volume.separate", v).apply();
    }

    static boolean btLeadOn(Context c) {
        try { return sp(c).getBoolean("bt.lead", false); } catch (Throwable t) { return false; }
    }

    static void setBtLeadOn(Context c, boolean v) {
        sp(c).edit().putBoolean("bt.lead", v).apply();
    }

    /** "Skip spaces and symbols at the start" checkbox. Off by default. */
    static boolean skipStartOn(Context c) {
        try { return sp(c).getBoolean("skip.start", false); } catch (Throwable t) { return false; }
    }

    static void setSkipStartOn(Context c, boolean v) {
        sp(c).edit().putBoolean("skip.start", v).apply();
    }

    /** How long the place is remembered: 5 (default) or 10 minutes. */
    static int resumeMinutes(Context c) {
        try { return sp(c).getInt("resume.minutes", 5) == 10 ? 10 : 5; } catch (Throwable t) { return 5; }
    }

    static void setResumeMinutes(Context c, int m) {
        sp(c).edit().putInt("resume.minutes", m == 10 ? 10 : 5).apply();
    }

    /** "Auto start" checkbox: after this many touches the text is read from the beginning. Off by default. */
    static boolean autoStartOn(Context c) {
        try { return sp(c).getBoolean("autostart", false); } catch (Throwable t) { return false; }
    }

    static void setAutoStartOn(Context c, boolean v) {
        sp(c).edit().putBoolean("autostart", v).apply();
    }

    /** Number of touches (1 to 100), 3 by default. */
    static int autoStartCount(Context c) {
        try {
            int v = sp(c).getInt("autostart.count", 3);
            return Math.max(1, Math.min(100, v));
        } catch (Throwable t) { return 3; }
    }

    static void setAutoStartCount(Context c, int v) {
        sp(c).edit().putInt("autostart.count", Math.max(1, Math.min(100, v))).apply();
    }

    /**
     * "Smart Urdu handling" (used by the Urdu / Arabic reading fix): Urdu-only letters beat diacritics, the built-in Urdu word library is
     * looked up without the marks, and one isolated mark no longer makes a word Arabic. On by default; off = the old rule (any mark = Arabic).
     */
    static boolean smartUrdu(Context c) {
        try { return sp(c).getBoolean("smart.urdu", true); } catch (Throwable t) { return true; }
    }

    static void setSmartUrdu(Context c, boolean on) {
        sp(c).edit().putBoolean("smart.urdu", on).apply();
    }

    /** A tone before every digit of a number with 10 digits or more. Off by default. */
    static boolean dialPadLongOn(Context c) {
        try { return sp(c).getBoolean("dialpad.long", false); } catch (Throwable t) { return false; }
    }

    static void setDialPadLongOn(Context c, boolean v) {
        sp(c).edit().putBoolean("dialpad.long", v).apply();
    }

    /** A tone when the screen reader focus is on a dial pad key. Off by default. */
    static boolean dialPadOn(Context c) {
        try { return sp(c).getBoolean("dialpad.focus", false); } catch (Throwable t) { return false; }
    }

    static void setDialPadOn(Context c, boolean v) {
        sp(c).edit().putBoolean("dialpad.focus", v).apply();
    }

    /** All speech is 50 percent faster than before (1.5 x the earlier 2.6 boost = 3.9) for every language, on top of the speed set for each language and the request of the screen reader. */
    static final float SPEED_BOOST = 3.9f;

    /** Sound screen: bell switched on for one kind (0 Read more, 1 Link, 2 Phone number, 3 Edit box, 4 Attach, 5 Emoji). Off by default. */
    static boolean soundOn(Context c, int kind) {
        try { return sp(c).getBoolean("snd." + kind + ".on", false); } catch (Throwable t) { return false; }
    }

    static void setSoundOn(Context c, int kind, boolean v) {
        sp(c).edit().putBoolean("snd." + kind + ".on", v).apply();
    }

    /** Bell number (0 to 59) chosen for one kind. */
    static int soundBell(Context c, int kind) {
        try {
            int d = SoundDetector.DEFAULT_BELL[kind];
            return SoundBank.clampIdx(sp(c).getInt("snd." + kind + ".bell", d));
        } catch (Throwable t) { return 0; }
    }

    static void setSoundBell(Context c, int kind, int idx) {
        sp(c).edit().putInt("snd." + kind + ".bell", SoundBank.clampIdx(idx)).apply();
    }

    /** Whether a language is shown in the Voices tab. A new install shows only English; an old install keeps what it had. */
    static boolean langShown(Context c, Lang l) {
        boolean def = "en".equals(l.code);
        try { return sp(c).getBoolean(l.code + ".shown", def); } catch (Throwable t) { return def; }
    }

    static void setLangShown(Context c, Lang l, boolean v) {
        sp(c).edit().putBoolean(l.code + ".shown", v).apply();
    }

    /** True if this language may be used for reading: main languages always; extra ones when ticked and an engine is chosen. */
    static boolean langActive(Context c, Lang l) {
        if (l.core) return true;
        return langShown(c, l) && !engine(c, l).isEmpty();
    }

    /** True if the engine of this language was ever saved (also when the user chose "Not set"). */
    static boolean engineSaved(Context c, Lang l) {
        try { return sp(c).contains(l.code + ".engine"); } catch (Throwable t) { return true; }
    }

    /**
     * A language without an engine gets Google TTS, if it is installed. A chosen engine is never changed.
     * @return false if the language still has no engine
     */
    static boolean useGoogleIfUnset(Context c, Lang l) {
        if (!engine(c, l).isEmpty()) return true;
        try {
            android.content.Intent i = new android.content.Intent("android.intent.action.TTS_SERVICE")
                    .setPackage(EngineProfile.GOOGLE_PKG);
            if (c.getPackageManager().queryIntentServices(i, 0).isEmpty()) return false;
        } catch (Throwable t) {
            return false;
        }
        setEngine(c, l, EngineProfile.GOOGLE_PKG);
        return true;
    }

    static void setEngine(Context c, Lang l, String pkg) {
        sp(c).edit().putString(l.code + ".engine", pkg).putString(l.code + ".voice", "").apply();
    }

    static void setVoice(Context c, Lang l, String v) {
        sp(c).edit().putString(l.code + ".voice", v).apply();
    }

    static void setRate(Context c, Lang l, int v) {
        sp(c).edit().putInt(l.code + ".rate", v).apply();
    }

    static void setPitch(Context c, Lang l, int v) {
        sp(c).edit().putInt(l.code + ".pitch2", Math.max(0, Math.min(100, v))).apply();
    }
}
