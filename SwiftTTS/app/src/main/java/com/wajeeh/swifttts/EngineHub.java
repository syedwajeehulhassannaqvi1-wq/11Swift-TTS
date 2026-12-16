package com.wajeeh.swifttts;

import android.content.Context;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owns one TextToSpeech instance per language (engine + language) and renders text to WAV files with it.
 * A separate instance per language means that switching between two voices of the same engine (for example
 * Google Urdu and Google Hindi) never has to reload a voice inside one shared instance.
 */
final class EngineHub {

    /** Raised by the Refresh button: every engine instance made before is thrown away and made again when it is needed. */
    private static volatile int refreshGen = 0;

    static void refreshEngines() { refreshGen++; }

    static final class Slot {
        final String pkg;
        final String key;                              // engine + language: every language has its own engine instance
        volatile TextToSpeech tts;
        volatile int status = -99;
        final CountDownLatch initLatch = new CountDownLatch(1);
        final ConcurrentHashMap<String, Job> jobs = new ConcurrentHashMap<>();
        boolean listenerSet;
        String lastKey = "";
        volatile boolean dead;                         // the engine process died or disconnected: make a fresh instance
        int gen = refreshGen;                          // the "Refresh" counter when this instance was made
        volatile Voice voice;                          // the voice that is sent with every piece (null = the language is used)
        final Map<String, Long> voiceMiss = new ConcurrentHashMap<>();   // read by the warm-up thread and the service thread
        volatile long lastEventNs = System.nanoTime();  // the last time this engine called back (onStart / onDone / onError)
        Slot(String pkg, String key) { this.pkg = pkg; this.key = key; }
    }

    // A piece is declared "stalled" (the engine hangs and will never call back) after this much silence from the engine.
    // Before, a hung engine kept the whole reading silent for 20 s + 60 ms per character before anything was done about it.
    private static final long STALL_IDLE_MS = 8000L, STALL_IDLE_PER_CHAR_MS = 40L;   // engine gave no sign of life at all
    private static final long STALL_RUN_MS = 6000L, STALL_RUN_PER_CHAR_MS = 30L;     // engine started the piece but never finished it

    /** One piece of text being rendered by an engine. */
    final class Job {
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean ok;
        volatile boolean cancelled;
        volatile File file;
        final long timeoutMs;
        final int chars;
        volatile String label;
        // Timing of the piece (for the log and for the stall watchdog), all System.nanoTime().
        final long submitNs = System.nanoTime();   // given to the engine
        volatile long startNs;                     // the engine called onStart (0 = it never did)
        volatile long doneNs;                      // the engine called onDone
        volatile long readyNs;                     // the sound was converted and is ready
        volatile Slot slot;                        // the engine instance that renders this piece
        volatile boolean retryable = true;         // false: trying again cannot help (no engine chosen, language missing ...)
        // What was used and what came back (for the log): engine, voice, the sample rate the engine wrote, sound length.
        volatile String engine = "";
        volatile String voice = "";
        volatile int srcRate;
        volatile int srcBits;
        volatile int srcMs;
        volatile String problem = "";

        Job(int chars, String label) {
            this.timeoutMs = 20000 + 60L * chars;
            this.chars = chars;
            this.label = label;
        }

        boolean isDone() { return done.getCount() == 0; }

        void fail(String why) {
            problem = why;
            DebugLog.add("FAIL " + label + ": " + why);
            ok = false;
            readyNs = System.nanoTime();
            done.countDown();
        }

        /** A failure that a second try cannot fix. */
        void failFinal(String why) {
            retryable = false;
            fail(why);
        }

        /** Why this piece must be given up as hung, or null while the engine is still allowed to work. */
        private String stallReason() {
            long now = System.nanoTime();
            if (startNs != 0) {
                long limit = STALL_RUN_MS + STALL_RUN_PER_CHAR_MS * chars;
                long ran = (now - startNs) / 1000000L;
                if (ran > limit) return "the engine started this piece " + ran + " ms ago and never finished it";
            } else {
                Slot sl = slot;
                long ref = Math.max(submitNs, sl != null ? sl.lastEventNs : 0L);
                long limit = STALL_IDLE_MS + STALL_IDLE_PER_CHAR_MS * chars;
                long idle = (now - ref) / 1000000L;
                if (idle > limit) return "the engine gave no sign of life for " + idle + " ms (onStart never came)";
            }
            return null;
        }

        /** The sound at OUT_RATE, made by a worker thread as soon as the engine is done (so the next piece is ready early). */
        volatile byte[] result;
        volatile int maxPauseMs;

        /** Runs on a worker thread: reads the engine's file, trims and shortens silences, converts to OUT_RATE. */
        void convert() {
            try {
                File f = file;
                if (cancelled || f == null) { ok = false; return; }
                waitUntilWritten(f);
                int[] info = new int[4];
                byte[] pcm = Audio.wavToPcm(f, true, info, maxPauseMs);
                if (pcm == null) {
                    problem = "bad or empty WAV file";
                    DebugLog.add("BAD WAV " + label + " engine=" + engine);
                    ok = false;
                } else {
                    srcRate = info[0];
                    srcBits = info[2];
                    srcMs = info[3];
                    result = pcm;
                }
            } catch (Throwable t) {
                problem = "convert error " + t;
                ok = false;
            } finally {
                cleanup();
                readyNs = System.nanoTime();
                done.countDown();
            }
        }

        /** Waits for the engine; returns PCM at OUT_RATE, or null if the piece failed. */
        byte[] await(SwitcherService owner) {
            long end = System.currentTimeMillis() + timeoutMs;
            try {
                while (!done.await(20, TimeUnit.MILLISECONDS)) {
                    if (owner != null && owner.isStopRequested()) { cancel(); return null; }
                    String why = System.currentTimeMillis() > end ? "no answer within " + timeoutMs + " ms" : stallReason();
                    if (why != null) {
                        // The engine hangs (it will never call onDone). Give up on it NOW: the engine instance is replaced in the
                        // background and the piece is tried again by the caller, instead of waiting in silence.
                        DebugLog.add("STALL " + label + " engine=" + engine + ": " + why);
                        Slot sl = slot;
                        if (sl != null) killSlot(sl, "hung");
                        if (!isDone()) fail("stalled: " + why);
                        cancel();
                        return null;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                cancel();
                return null;
            }
            byte[] pcm = result;
            if (!ok || pcm == null) {
                if (problem.isEmpty()) problem = "engine reported an error";
                DebugLog.add("piece failed: " + label + " engine=" + engine + " (" + problem + ")");
                cleanup();
                return null;
            }
            return pcm;
        }

        /**
         * Some engines close the file a moment after they say "done". If the WAV header is already final (the data size in
         * it matches the file size) there is nothing to wait for; otherwise wait (at most 150 ms) until the size stops growing.
         */
        private void waitUntilWritten(File f) {
            try {
                if (headerIsFinal(f)) return;
                long last = -1;
                for (int i = 0; i < 30; i++) {
                    long len = f.length();
                    if (len > 44 && len == last) return;
                    last = len;
                    Thread.sleep(5);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignored) { }
        }

        /** True if the file is a canonical WAV whose data chunk size says exactly how long the file is. */
        private boolean headerIsFinal(File f) {
            try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "r")) {
                long len = r.length();
                if (len <= 44) return false;
                byte[] h = new byte[44];
                r.readFully(h);
                if (h[0] != 'R' || h[1] != 'I' || h[2] != 'F' || h[3] != 'F') return false;
                if (h[36] != 'd' || h[37] != 'a' || h[38] != 't' || h[39] != 'a') return false;
                long dataLen = (h[40] & 0xFFL) | ((h[41] & 0xFFL) << 8) | ((h[42] & 0xFFL) << 16) | ((h[43] & 0xFFL) << 24);
                return dataLen > 0 && 44 + dataLen == len;
            } catch (Throwable t) {
                return false;
            }
        }

        void cancel() {
            cancelled = true;
            cleanup();
        }

        void cleanup() {
            File f = file;
            if (f != null) { try { f.delete(); } catch (Throwable ignored) { } }
        }
    }

    private final Context ctx;
    private final File dir;
    private final Map<String, Slot> slots = new HashMap<>();
    private final Map<String, Voice> voiceCache = new HashMap<>();
    private final AtomicInteger counter = new AtomicInteger();

    EngineHub(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        File d = new File(this.ctx.getCacheDir(), "sw");
        d.mkdirs();
        this.dir = d;
        File[] old = d.listFiles();
        if (old != null) for (File f : old) { try { f.delete(); } catch (Throwable ignored) { } }
    }

    /** Starts initialising every configured engine so the first sentence is not delayed. */
    void prewarm() {
        new Thread(this::warmAll, "sw-prewarm").start();
    }

    /** Per engine app: the voice that was loaded last, by any language. */
    private final java.util.concurrent.ConcurrentHashMap<String, String> pkgLoaded = new java.util.concurrent.ConcurrentHashMap<>();

    private final java.util.concurrent.atomic.AtomicBoolean warming = new java.util.concurrent.atomic.AtomicBoolean(false);

    /** All engines are started at the same time (not one after the other), then each saved voice is looked up. */
    private void warmAll() {
        if (!warming.compareAndSet(false, true)) return;
        try {
            java.util.List<Slot> started = new java.util.ArrayList<>();
            java.util.List<Lang> langs = new java.util.ArrayList<>();
            for (Lang l : Lang.EVERY) {
                if (!Prefs.langActive(ctx, l)) continue;
                String pkg = Prefs.engine(ctx, l);
                if (pkg.isEmpty()) continue;
                try {
                    started.add(getOrCreate(pkg, l));
                    langs.add(l);
                } catch (Throwable t) { DebugLog.add("prewarm " + pkg + ": " + t); }
            }
            for (int i = 0; i < started.size(); i++) {
                Slot s = started.get(i);
                Lang l = langs.get(i);
                try {
                    String vn = Prefs.voice(ctx, l);
                    if (!vn.isEmpty() && awaitReady(s)) {
                        // NOT under the slot lock: this can wait up to 5 s for an online engine's voice list, and the reading
                        // thread needs that same lock to give the next piece to the engine (it was frozen for those seconds).
                        findVoiceWaiting(s, vn);
                    }
                } catch (Throwable t) { DebugLog.add("prewarm " + s.pkg + ": " + t); }
            }
        } finally {
            warming.set(false);
        }
    }

    /**
     * Called with every text: if a language has an engine chosen but no running engine yet (the engine was chosen after the
     * service started, or it died), it is started now in the background, so the next text does not wait for it.
     */
    void warmMissing() {
        try {
            boolean missing = false;
            for (Lang l : Lang.EVERY) {
                if (!Prefs.langActive(ctx, l)) continue;
                String pkg = Prefs.engine(ctx, l);
                if (pkg.isEmpty()) continue;
                Slot s;
                synchronized (this) { s = slots.get(pkg + "|" + l.code); }
                if (s == null || s.dead) { missing = true; break; }
            }
            if (missing && !warming.get()) new Thread(this::warmAll, "sw-warm").start();
        } catch (Throwable ignored) { }
    }

    private synchronized Slot getOrCreate(String pkg, Lang lang) {
        final String key = pkg + "|" + lang.code;
        Slot s = slots.get(key);
        if (s != null && !s.dead && s.gen == refreshGen) return s;
        if (s != null) {
            DebugLog.add((s.gen != refreshGen ? "refresh: " : "") + "restarting engine " + pkg + " for " + lang.name);
            slots.remove(key);
            for (Job j : s.jobs.values()) j.fail("engine restarted");
            s.jobs.clear();
            try { if (s.tts != null) s.tts.shutdown(); } catch (Throwable ignored) { }
        }
        final Slot ns = new Slot(pkg, key);
        slots.put(key, ns);
        DebugLog.add("starting engine " + pkg + " for " + lang.name);
        ns.tts = new TextToSpeech(ctx, status -> {
            ns.status = status;
            ns.initLatch.countDown();
        }, pkg);
        return ns;
    }

    private boolean awaitReady(Slot s) {
        try {
            if (!s.initLatch.await(12, TimeUnit.SECONDS)) {
                DebugLog.add("engine " + s.pkg + " did not start in 12 s");
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (s.status != TextToSpeech.SUCCESS) {
            DebugLog.add("engine " + s.pkg + " failed to start (status " + s.status + ")");
            synchronized (this) { if (slots.get(s.key) == s) slots.remove(s.key); }
            try { s.tts.shutdown(); } catch (Throwable ignored) { }
            return false;
        }
        synchronized (s) {
            if (!s.listenerSet) {
                s.tts.setOnUtteranceProgressListener(listenerFor(s));
                s.listenerSet = true;
            }
        }
        return true;
    }

    private UtteranceProgressListener listenerFor(final Slot s) {
        return new UtteranceProgressListener() {
            @Override public void onStart(String id) {
                long now = System.nanoTime();
                s.lastEventNs = now;
                Job j = s.jobs.get(id);
                if (j != null) j.startNs = now;
            }
            @Override public void onDone(String id) { finish(s, id, true); }
            @Override @SuppressWarnings("deprecation") public void onError(String id) { finish(s, id, false); }
            @Override public void onError(String id, int code) {
                DebugLog.add("engine " + s.pkg + " synthesis error " + errorName(code) + " (code " + code + ")");
                if (code == TextToSpeech.ERROR_SERVICE) killSlot(s, errorName(code));
                finish(s, id, false);
            }
            @Override public void onStop(String id, boolean interrupted) { finish(s, id, false); }
        };
    }

    static String errorName(int code) {
        switch (code) {
            case TextToSpeech.ERROR_SYNTHESIS: return "ERROR_SYNTHESIS";
            case TextToSpeech.ERROR_SERVICE: return "ERROR_SERVICE";
            case TextToSpeech.ERROR_OUTPUT: return "ERROR_OUTPUT";
            case TextToSpeech.ERROR_NETWORK: return "ERROR_NETWORK";
            case TextToSpeech.ERROR_NETWORK_TIMEOUT: return "ERROR_NETWORK_TIMEOUT";
            case TextToSpeech.ERROR_INVALID_REQUEST: return "ERROR_INVALID_REQUEST";
            case TextToSpeech.ERROR_NOT_INSTALLED_YET: return "ERROR_NOT_INSTALLED_YET";
            default: return "ERROR";
        }
    }

    /** One worker thread turns the engines' WAV files into PCM as soon as an engine is done with a piece. */
    private static final ExecutorService CONVERT = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "sw-convert");
            t.setDaemon(true);
            return t;
        }
    });

    /**
     * The engine instance is broken (its process died, it hangs, it refused a piece). Every piece still waiting on it fails AT ONCE
     * (they would never get an answer, and each would otherwise wait out its timeout in silence), and a new instance is started in
     * the background so it is already running when the next piece is given.
     */
    void killSlot(Slot s, String why) {
        s.dead = true;
        DebugLog.add("engine " + s.pkg + " marked dead: " + why);
        for (Job j : s.jobs.values()) j.fail("engine " + why);
        s.jobs.clear();
        try {
            if (!warming.get()) new Thread(this::warmAll, "sw-rewarm").start();
        } catch (Throwable ignored) { }
    }

    private void finish(Slot s, String id, boolean ok) {
        s.lastEventNs = System.nanoTime();
        final Job j = s.jobs.remove(id);
        if (j == null) return;
        j.doneNs = s.lastEventNs;
        j.ok = ok && !j.cancelled;
        if (!j.ok) { j.readyNs = System.nanoTime(); j.done.countDown(); return; }
        try {
            CONVERT.execute(new Runnable() { @Override public void run() { j.convert(); } });
        } catch (Throwable t) {
            j.convert();     // the worker is not available: do it here
        }
    }

    /** Selects the saved voice (or the language) on the engine. Call while holding the slot lock. */
    /** True if Urdu and Arabic use the same engine app and "Safe Urdu / Arabic switching" is on (the default). */
    boolean sharedUrAr(Lang lang) {
        try {
            if (lang != Lang.UR && lang != Lang.AR) return false;
            if (!Prefs.safeSwitch(ctx)) return false;
            String u = Prefs.engine(ctx, Lang.UR), a = Prefs.engine(ctx, Lang.AR);
            return !u.isEmpty() && u.equals(a);
        } catch (Throwable t) {
            return false;
        }
    }

    /** The voice (and its language) that is sent with EVERY piece, so a piece never depends on what another language loaded last. */
    private Bundle voiceParams(Slot s) {
        Voice v = s.voice;
        if (v == null) return null;
        try {
            Bundle b = new Bundle();
            b.putString("voiceName", v.getName());
            Locale l = v.getLocale();
            if (l != null) {
                try {
                    b.putString("language", l.getISO3Language());
                    String c = l.getISO3Country();
                    if (c != null && !c.isEmpty()) b.putString("country", c);
                    String vr = l.getVariant();
                    if (vr != null && !vr.isEmpty()) b.putString("variant", vr);
                } catch (Throwable ignored) { }
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final java.util.regex.Pattern VOICE_LOCALE_PAREN = java.util.regex.Pattern.compile("\\(([a-zA-Z]{2,3})-([a-zA-Z]{2})\\b");
    private static final java.util.regex.Pattern VOICE_LOCALE_LEAD = java.util.regex.Pattern.compile("^([a-zA-Z]{2,3})[-_]([a-zA-Z]{2})\\b");

    /** The locale that a voice name tells ("... (ur-PK, AsadNeural)" or "en-us-x-tpd-network"), or null. */
    static Locale localeOfVoiceName(String name) {
        if (name == null) return null;
        java.util.regex.Matcher m = VOICE_LOCALE_PAREN.matcher(name);
        if (!m.find()) {
            m = VOICE_LOCALE_LEAD.matcher(name);
            if (!m.find()) return null;
        }
        return new Locale(m.group(1).toLowerCase(Locale.ROOT), m.group(2).toUpperCase(Locale.ROOT));
    }

    private boolean apply(Slot s, Lang lang) {
        TextToSpeech t = s.tts;
        String voiceName = Prefs.voice(ctx, lang);
        String key = lang.code + "|" + voiceName;
        // Urdu and Arabic voices of the SAME engine app (for example Microsoft TTS) can be mixed up by the engine: when the other
        // one of the two used the engine since, this voice is loaded again. Every other language is never reloaded (fast).
        boolean pair = sharedUrAr(lang);
        if (key.equals(s.lastKey) && (!pair || key.equals(pkgLoaded.get(s.pkg)))) return true;
        try {
            if (!voiceName.isEmpty()) {
                // The saved voice. If the engine does not list it yet (an online engine just started), the voice is built from its
                // name (the language is in the name): the engine itself decides if it can speak with it. No long waiting.
                Voice v = findVoiceQuick(s, voiceName);
                if (v == null) {
                    Locale vl = localeOfVoiceName(voiceName);
                    if (vl != null) v = new Voice(voiceName, vl, Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, true, null);
                }
                if (v != null) {
                    s.voice = v;
                    for (int i = 0; i < 2; i++) {
                        if (t.setVoice(v) == TextToSpeech.SUCCESS) {
                            s.lastKey = key;
                            pkgLoaded.put(s.pkg, key);
                            return true;
                        }
                        try { Thread.sleep(120L * (i + 1)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                    }
                    // The engine does not take the voice now (busy, or just stopped). The piece is NOT skipped and the language is
                    // NOT guessed (that loaded the wrong voice): the voice is sent with the piece, and the next piece tries again.
                    DebugLog.add("voice " + voiceName + " was not accepted by " + s.pkg + " now, it is sent with the piece");
                    s.lastKey = "";
                    return true;
                }
                DebugLog.add("saved voice " + voiceName + " is not known to " + s.pkg + ", using the language");
            }
            // No voice chosen for this language (or the voice is unknown): the engine's own voice for the language is used.
            s.voice = null;
            int r = t.setLanguage(lang.locale);
            if (r < TextToSpeech.LANG_AVAILABLE && lang.locale.getCountry() != null && !lang.locale.getCountry().isEmpty()) {
                // The engine does not know the country variant (for example zh-CN): try the bare language (zh).
                int r2 = t.setLanguage(new Locale(lang.locale.getLanguage()));
                if (r2 >= TextToSpeech.LANG_AVAILABLE) r = r2;
            }
            if (r < TextToSpeech.LANG_AVAILABLE) {
                DebugLog.add(lang.name + " is not available on engine " + s.pkg + " (code " + r + ")");
                s.lastKey = "";
                return false;
            }
            s.lastKey = voiceName.isEmpty() ? key : "";
            pkgLoaded.put(s.pkg, key);
            return true;
        } catch (Throwable e) {
            DebugLog.add("apply voice failed: " + e);
            s.lastKey = "";
            return false;
        }
    }

    /** The saved voice from the cache or the engine's list; if it is not there, waits at most 0.6 s (and not again for 20 s). */
    private Voice findVoiceQuick(Slot s, String name) {
        Voice v = null;
        try { v = findVoice(s, name); } catch (Throwable ignored) { }
        if (v != null) { s.voiceMiss.remove(name); return v; }
        long now = System.currentTimeMillis();
        Long last = s.voiceMiss.get(name);
        if (last != null && now - last < 20000L) return null;
        long end = now + 600L;
        while (v == null && System.currentTimeMillis() < end) {
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            try { v = findVoice(s, name); } catch (Throwable ignored) { }
        }
        if (v != null) s.voiceMiss.remove(name); else s.voiceMiss.put(name, System.currentTimeMillis());
        return v;
    }

    /** Looks for the saved voice; if the engine does not list it yet, waits up to 5 seconds (not again for a minute after a miss). */
    private Voice findVoiceWaiting(Slot s, String name) {
        Voice v = null;
        try { v = findVoice(s, name); } catch (Throwable ignored) { }
        if (v != null) { s.voiceMiss.remove(name); return v; }
        long now = System.currentTimeMillis();
        Long last = s.voiceMiss.get(name);
        if (last != null && now - last < 60000L) return null;
        long end = now + 5000L;
        while (v == null && System.currentTimeMillis() < end) {
            try { Thread.sleep(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            try { v = findVoice(s, name); } catch (Throwable ignored) { }
        }
        if (v != null) s.voiceMiss.remove(name); else s.voiceMiss.put(name, System.currentTimeMillis());
        return v;
    }

    private Voice findVoice(Slot s, String name) {
        String ck = s.pkg + "|" + name;
        synchronized (voiceCache) {
            Voice c = voiceCache.get(ck);
            if (c != null) return c;
        }
        Set<Voice> all = s.tts.getVoices();
        if (all == null) return null;
        Voice found = null;
        for (Voice v : all) {
            if (name.equals(v.getName())) { found = v; break; }
        }
        if (found != null) synchronized (voiceCache) { voiceCache.put(ck, found); }
        return found;
    }

    /** Starts rendering `text` in the engine chosen for `lang`. Never throws. */
    Job submit(Lang lang, String text, float rate, float pitch) {
        Job job = new Job(text.length(), lang.name + " (" + text.length() + " chars)");
        String pkg;
        try {
            pkg = Prefs.engine(ctx, lang);
            job.engine = pkg;
            job.voice = Prefs.voice(ctx, lang);
            job.maxPauseMs = Audio.maxPauseMsFor(rate);
        } catch (Throwable e) {
            job.fail("exception " + e);
            return job;
        }
        if (pkg.isEmpty()) { job.failFinal("no engine chosen for " + lang.name); return job; }
        // Two tries: if the engine had died (for example after the cache was cleared) it is started again and the piece is retried.
        for (int attempt = 0; attempt < 2; attempt++) {
            Slot s = null;
            boolean retry = false;
            try {
                s = getOrCreate(pkg, lang);
                job.slot = s;
                if (!awaitReady(s)) { job.failFinal("engine " + pkg + " not ready"); return job; }
                // Clearing the app cache deletes this folder while the service keeps running: make it again every time.
                try { dir.mkdirs(); } catch (Throwable ignored) { }
                File out = new File(dir, UUID.randomUUID().toString() + ".wav");
                job.file = out;
                String id = "sw" + counter.incrementAndGet();
                synchronized (s) {
                    if (!apply(s, lang)) { job.failFinal("language not available"); return job; }
                    s.tts.setSpeechRate(rate);
                    s.tts.setPitch(pitch);
                    s.jobs.put(id, job);
                    int r = s.tts.synthesizeToFile(text, voiceParams(s), out, id);
                    if (r != TextToSpeech.SUCCESS) {
                        s.jobs.remove(id);
                        killSlot(s, "refused the text (code " + r + ")");
                        if (attempt == 0) retry = true;
                        else job.fail("synthesizeToFile returned " + r);
                    }
                }
                if (!retry) return job;
                DebugLog.add("engine " + pkg + " did not accept the text, starting it again");
            } catch (Throwable e) {
                if (s != null) killSlot(s, "exception " + e);
                if (attempt == 1) { job.fail("exception " + e); return job; }
                DebugLog.add("engine " + pkg + " problem (" + e + "), starting it again");
            }
        }
        return job;
    }

    /** Cancels whatever the engines are still rendering. Engines with nothing in progress are not disturbed (no wasted calls). */
    void stopAll() {
        Slot[] copy;
        synchronized (this) { copy = slots.values().toArray(new Slot[0]); }
        for (Slot s : copy) {
            try {
                if (s.status == TextToSpeech.SUCCESS && s.tts != null && !s.jobs.isEmpty()) s.tts.stop();
            } catch (Throwable ignored) { }
        }
    }

    synchronized void shutdown() {
        for (Slot s : slots.values()) {
            try { if (s.tts != null) s.tts.shutdown(); } catch (Throwable ignored) { }
        }
        slots.clear();
    }
}
