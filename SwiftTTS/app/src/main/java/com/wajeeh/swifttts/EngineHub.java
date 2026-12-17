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
        final Map<String, Long> voiceMiss = new HashMap<>();
        Slot(String pkg, String key) { this.pkg = pkg; this.key = key; }
    }

    /** One piece of text being rendered by an engine. */
    final class Job {
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean ok;
        volatile boolean cancelled;
        volatile File file;
        final long timeoutMs;
        volatile String label;
        // What was used and what came back (for the log): engine, voice, the sample rate the engine wrote, sound length.
        volatile String engine = "";
        volatile String voice = "";
        volatile int srcRate;
        volatile int srcBits;
        volatile int srcMs;
        volatile String problem = "";
        // What this piece is, so the reading service can send it again if the engine failed or was too slow (no text is lost).
        volatile Lang lang;
        volatile String text = "";
        volatile float rate = 1f;
        volatile float pitch = 1f;
        volatile boolean retryable = true;     // false when sending it again cannot help (no engine chosen)
        volatile boolean started;              // the engine has begun to make this piece
        volatile boolean timedOut;             // the engine did not finish in time (it may be hung)

        Job(int chars, String label) {
            this.timeoutMs = 20000 + 60L * chars;
            this.label = label;
        }

        boolean isDone() { return done.getCount() == 0; }

        void fail(String why) {
            problem = why;
            DebugLog.add("FAIL " + label + ": " + why);
            ok = false;
            done.countDown();
        }

        /** A failure that sending the piece again cannot cure. */
        void failFinal(String why) {
            retryable = false;
            fail(why);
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
                done.countDown();
            }
        }

        /** Waits for the engine (the normal waiting time, not longer); returns PCM at OUT_RATE, or null if the piece failed. */
        byte[] await(SwitcherService owner) {
            long end = System.currentTimeMillis() + timeoutMs;
            try {
                while (!done.await(20, TimeUnit.MILLISECONDS)) {
                    if (owner != null && owner.isStopRequested()) { cancel(); return null; }
                    if (System.currentTimeMillis() > end) {
                        DebugLog.add("TIMEOUT " + label);
                        timedOut = true;
                        problem = "timeout";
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
                        synchronized (s) { findVoiceWaiting(s, vn); }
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
                Job j = s.jobs.get(id);
                if (j != null) j.started = true;
            }
            @Override public void onDone(String id) { finish(s, id, true); }
            @Override @SuppressWarnings("deprecation") public void onError(String id) { finish(s, id, false); }
            @Override public void onError(String id, int code) {
                DebugLog.add("engine " + s.pkg + " synthesis error " + errorName(code) + " (code " + code + ")");
                if (code == TextToSpeech.ERROR_SERVICE) s.dead = true;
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

    private void finish(Slot s, String id, boolean ok) {
        final Job j = s.jobs.remove(id);
        if (j == null) return;
        j.ok = ok && !j.cancelled;
        if (!j.ok) { j.cleanup(); j.done.countDown(); return; }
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

    /**
     * One background worker per language/engine. A piece is handed to its worker and submit() returns at once: an engine that is
     * slow to start, to load its voice or to accept text can never hold up the engine that is speaking now, and the engines of
     * the other languages stay busy and ready while it works. The pieces of ONE engine keep their order (one worker each).
     */
    private final Map<String, ExecutorService> dispatchers = new HashMap<>();

    private synchronized ExecutorService dispatcherFor(String pkg, Lang lang) {
        final String key = pkg + "|" + lang.code;
        ExecutorService ex = dispatchers.get(key);
        if (ex == null) {
            java.util.concurrent.ThreadPoolExecutor tp = new java.util.concurrent.ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<Runnable>(), new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "sw-engine-" + key);
                    t.setDaemon(true);
                    return t;
                }
            });
            tp.allowCoreThreadTimeOut(true);      // an idle worker goes away by itself and is made again when needed
            dispatchers.put(key, tp);
            ex = tp;
        }
        return ex;
    }

    /** Starts rendering `text` in the engine chosen for `lang`. Returns at once; never throws. */
    Job submit(final Lang lang, final String text, final float rate, final float pitch) {
        final Job job = new Job(text.length(), lang.name + " (" + text.length() + " chars)");
        job.lang = lang;
        job.text = text;
        job.rate = rate;
        job.pitch = pitch;
        final String pkg;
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
        try {
            dispatcherFor(pkg, lang).execute(new Runnable() {
                @Override public void run() { dispatch(job, pkg, lang, text, rate, pitch); }
            });
        } catch (Throwable t) {
            dispatch(job, pkg, lang, text, rate, pitch);     // no worker could be made: do it here
        }
        return job;
    }

    /** Runs on the worker of the engine: makes the engine ready, selects the voice and gives it the text. */
    private void dispatch(Job job, String pkg, Lang lang, String text, float rate, float pitch) {
        // Two tries: if the engine had died (for example after the cache was cleared) it is started again and the piece is retried.
        for (int attempt = 0; attempt < 2; attempt++) {
            if (job.cancelled || job.isDone()) return;
            Slot s = null;
            boolean retry = false;
            try {
                s = getOrCreate(pkg, lang);
                if (!awaitReady(s)) { job.fail("engine " + pkg + " not ready"); return; }
                if (job.cancelled) return;
                // Clearing the app cache deletes this folder while the service keeps running: make it again every time.
                try { dir.mkdirs(); } catch (Throwable ignored) { }
                File out = new File(dir, UUID.randomUUID().toString() + ".wav");
                job.file = out;
                String id = "sw" + counter.incrementAndGet();
                synchronized (s) {
                    if (job.cancelled) { job.cleanup(); return; }
                    if (!apply(s, lang)) { job.failFinal("language not available"); return; }
                    s.tts.setSpeechRate(rate);
                    s.tts.setPitch(pitch);
                    s.jobs.put(id, job);
                    int r = s.tts.synthesizeToFile(text, voiceParams(s), out, id);
                    if (r != TextToSpeech.SUCCESS) {
                        s.jobs.remove(id);
                        s.dead = true;
                        if (attempt == 0) retry = true;
                        else job.fail("synthesizeToFile returned " + r);
                    }
                }
                if (!retry) return;
                DebugLog.add("engine " + pkg + " did not accept the text, starting it again");
            } catch (Throwable e) {
                if (s != null) s.dead = true;
                if (attempt == 1) { job.fail("exception " + e); return; }
                DebugLog.add("engine " + pkg + " problem (" + e + "), starting it again");
            }
        }
    }

    /**
     * Called by the reading service before a piece is sent again: an engine that did not finish in time is thrown away, so the
     * piece goes to a fresh instance (and the engine app is started again if it had died).
     */
    void recover(Job j) {
        try {
            if (j == null || j.lang == null || j.engine.isEmpty()) return;
            Slot s;
            synchronized (this) { s = slots.get(j.engine + "|" + j.lang.code); }
            if (s != null && (j.timedOut || s.dead)) s.dead = true;
        } catch (Throwable ignored) { }
    }

    /** True if the engine of this language is running and ready now (it is not started by this call). */
    boolean isReady(Lang lang) {
        try {
            String pkg = Prefs.engine(ctx, lang);
            if (pkg.isEmpty()) return false;
            Slot s;
            synchronized (this) { s = slots.get(pkg + "|" + lang.code); }
            return s != null && !s.dead && s.status == TextToSpeech.SUCCESS;
        } catch (Throwable t) {
            return false;
        }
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
        for (ExecutorService ex : dispatchers.values()) { try { ex.shutdownNow(); } catch (Throwable ignored) { } }
        dispatchers.clear();
        for (Slot s : slots.values()) {
            try { if (s.tts != null) s.tts.shutdown(); } catch (Throwable ignored) { }
        }
        slots.clear();
    }
}
