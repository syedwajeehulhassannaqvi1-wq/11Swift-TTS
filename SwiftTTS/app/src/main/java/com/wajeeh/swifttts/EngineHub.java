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
import java.util.concurrent.ThreadPoolExecutor;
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

    /** Refresh of ONE engine app: the instances of all other engines are left as they are. */
    private static final ConcurrentHashMap<String, Integer> PKG_GEN = new ConcurrentHashMap<>();

    static void refreshEngine(String pkg) { PKG_GEN.merge(pkg, 1, Integer::sum); }

    private static int genOf(String pkg) {
        Integer g = PKG_GEN.get(pkg);
        return refreshGen + (g == null ? 0 : g);
    }

    static final class Slot {
        final String pkg;
        final String key;                              // engine + language: every language has its own engine instance
        volatile TextToSpeech tts;
        volatile int status = -99;
        final CountDownLatch initLatch = new CountDownLatch(1);
        final ConcurrentHashMap<String, Job> jobs = new ConcurrentHashMap<>();
        boolean listenerSet;
        final java.util.concurrent.atomic.AtomicBoolean pinging = new java.util.concurrent.atomic.AtomicBoolean();
        String lastKey = "";
        volatile boolean dead;                         // the engine process died or disconnected: make a fresh instance
        int gen;                                       // the "Refresh" counter when this instance was made
        volatile Voice voice;                          // the voice that is sent with every piece (null = the language is used)
        final Map<String, Long> voiceMiss = new HashMap<>();
        volatile long createdNs;                       // when the engine was asked to start (for the log: how long the start took)
        volatile boolean warmed;                       // the first-call warm-up (EngineProfile.warmUp) was made on this instance
        volatile long lastAliveMs;                     // last successful render or wake-up of this instance
        volatile long lastSignalMs;                    // last time the engine reported anything at all
        Slot(String pkg, String key) { this.pkg = pkg; this.key = key; this.gen = genOf(pkg); }
    }

    /** One piece of text being rendered by an engine. */
    final class Job {
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean ok;
        volatile boolean cancelled;
        volatile File file;
        final long timeoutMs;
        volatile String label;
        volatile Lang lang;
        // What was used and what came back (for the log): engine, voice, the sample rate the engine wrote, sound length.
        volatile String engine = "";
        volatile String voice = "";
        volatile int srcRate;
        volatile int srcBits;
        volatile int srcMs;
        volatile String problem = "";
        // Where the time of this piece went (System.nanoTime(); 0 = not reached / not reported). See timing().
        volatile long tSubmit;      // the piece was made (service thread)
        volatile long tCall;        // just before synthesizeToFile (after the engine was ready, the voice was set and the slot lock was ours)
        volatile long tAccepted;    // synthesizeToFile returned: the engine has the text
        volatile long tEngStart;    // the engine began the piece (its first callback.start)
        volatile long tEngDone;     // the engine said "done" (the WAV file is complete)
        volatile long tConvStart;   // the worker thread began to read / trim / convert the file
        volatile long tConvEnd;     // the sound at OUT_RATE is ready
        volatile int ahead;         // pieces the engine still had in hand when this one was given to it
        volatile boolean warm;      // a silent warm-up render (not a piece of speech)
        volatile boolean timedOut;  // the engine did not answer in time
        volatile int errCode;       // the error code the engine reported for this piece (0 = none / not given)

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

        /** The sound at OUT_RATE, made by a worker thread as soon as the engine is done (so the next piece is ready early). */
        volatile byte[] result;
        volatile int maxPauseMs;

        /** Runs on a worker thread: reads the engine's file, trims and shortens silences, converts to OUT_RATE. */
        void convert() {
            tConvStart = System.nanoTime();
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
                tConvEnd = System.nanoTime();
                cleanup();
                done.countDown();
            }
        }

        private static final String NA = "n/a";

        private long ms(long from, long to) { return (from == 0 || to == 0) ? -1 : Math.max(0L, (to - from) / 1000000L); }

        private String f(long v) { return v < 0 ? NA : v + " ms"; }

        /**
         * The time line of this piece for the log, e.g.
         * "give 3 ms, call 1 ms, engine wait 12 ms (ahead 0), engine render 140 ms, convert wait 1 ms, convert 9 ms".
         * give = from the piece was made until just before the call (engine ready, voice set, slot lock; service side);
         * call = the call that hands the text to the engine (binder round trip);
         * engine wait = from that call until the engine began the piece (other work in front of it, the engine's own start-up);
         * engine render = from the engine began until it said "done" (the whole piece is rendered before anything can be played);
         * convert wait = the worker thread was busy; convert = read the file, trim silence, resample.
         * If the engine does not report its start, "engine wait" and "engine render" are given together as "engine".
         */
        String timing() {
            String eng;
            if (tEngStart != 0) {
                eng = "engine wait " + f(ms(tCall, tEngStart)) + " (ahead " + ahead + "), engine render " + f(ms(tEngStart, tEngDone));
            } else {
                eng = "engine " + f(ms(tCall, tEngDone)) + " (start not reported, ahead " + ahead + ")";
            }
            return "give " + f(ms(tSubmit, tCall)) + ", call " + f(ms(tCall, tAccepted)) + ", " + eng
                    + ", convert wait " + f(ms(tEngDone, tConvStart)) + ", convert " + f(ms(tConvStart, tConvEnd));
        }

        volatile boolean stalled;    // Force TTS Auto Resume gave up on this piece
        volatile boolean stalledSilent; // ... and the engine had not written any sound yet (slow, not clearly stuck)

        /**
         * Like await(owner), but gives up when the player has been silent since dryNs (ResumeStore clock) AND the engine's
         * file has not grown for too long: stuckMs when the call hangs or the sound began and then stopped, slowMs when
         * the engine took the text but has not written any sound yet. A piece that is finished, or not yet given to the engine, is never given up.
         */
        byte[] await(SwitcherService owner, long dryNs, long stuckMs, long slowMs) {
            long len = -1, other = 0, since = System.currentTimeMillis();
            long end = since + timeoutMs;
            int phase = -1;
            long poll = Math.max(1L, Math.min(20L, Math.min(stuckMs, slowMs)));
            try {
                while (!done.await(poll, TimeUnit.MILLISECONDS)) {
                    if (owner != null && owner.isStopRequested()) { cancel(); return null; }
                    long now = System.currentTimeMillis();
                    if (now > end) { timedOut = true; cancel(); return null; }
                    File f = file;
                    long l = f == null ? -1 : f.length();
                    long o = otherWork(this);
                    // taken by the engine / started by the engine: each step is progress
                    int ph = (tAccepted != 0 ? 1 : 0) + (tEngStart != 0 ? 2 : 0);
                    // While earlier sound is still playing, nothing is late: the time counts only from the moment the player
                    // is silent. (Else an engine whose turn had just come was restarted the instant the sound ended.)
                    if (l != len || o != other || ph != phase || o < 0 || tCall == 0 || tEngDone != 0 || ResumeStore.now() < dryNs) {
                        len = l; other = o; phase = ph; since = now;
                    } else {
                        // 44 bytes = only the WAV header, no sound yet
                        boolean silent = tAccepted != 0 && l <= 44;
                        // Each box works with its own time only. A hanging call belongs to the stuck box; when only the slow
                        // box is ticked, it gets the slow box's time, never the time of a box that is not ticked.
                        long limit = tAccepted == 0 ? (stuckMs != KeepPolicy.NEVER_MS ? stuckMs : slowMs)
                                : silent ? slowMs : stuckMs;
                        if (now - since < limit) continue;
                        stalledSilent = silent;
                        stalled = true;
                        cancel();
                        return null;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                cancel();
                return null;
            }
            return await(owner);
        }

        /** Waits for the engine; returns PCM at OUT_RATE, or null if the piece failed. */
        byte[] await(SwitcherService owner) {
            long end = System.currentTimeMillis() + timeoutMs;
            try {
                while (!done.await(20, TimeUnit.MILLISECONDS)) {
                    if (owner != null && owner.isStopRequested()) { cancel(); return null; }
                    if (System.currentTimeMillis() > end) {
                        DebugLog.add("TIMEOUT " + label);
                        timedOut = true;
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
    private final KeepPolicy recovery = new KeepPolicy();
    private volatile boolean closed;                   // shutdown() was called: nothing may be started again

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
            boolean warmAudio = false;
            for (Lang l : Lang.EVERY) {
                if (!Prefs.langActive(ctx, l)) continue;
                String pkg = Prefs.engine(ctx, l);
                if (pkg.isEmpty()) continue;
                try {
                    started.add(getOrCreate(pkg, l));
                    langs.add(l);
                    if (EngineProfile.forPackage(pkg).warmUp) warmAudio = true;
                } catch (Throwable t) { DebugLog.add("prewarm " + pkg + ": " + t); }
            }
            // The engines are starting by themselves now; meanwhile the audio conversion is made ready for the engines that need it.
            if (warmAudio) warmAudioPath();
            // Every engine is prepared in its own thread: a slow one (voice list, first call) does not hold up the others.
            java.util.List<Thread> ts = new java.util.ArrayList<>();
            for (int i = 0; i < started.size(); i++) {
                final Slot s = started.get(i);
                final Lang l = langs.get(i);
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            String vn = Prefs.voice(ctx, l);
                            if (!vn.isEmpty() && awaitReady(s)) {
                                synchronized (s) { findVoiceWaiting(s, vn); }
                            }
                        } catch (Throwable t) { DebugLog.add("prewarm " + s.pkg + ": " + t); }
                        try {
                            if (EngineProfile.forPackage(s.pkg).warmUp) warmEngine(s, l);
                        } catch (Throwable t) { DebugLog.add("warm-up " + s.pkg + ": " + t); }
                    }
                }, "sw-warm-" + s.pkg);
                t.setDaemon(true);
                t.start();
                ts.add(t);
            }
            for (Thread t : ts) {
                try { t.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        } finally {
            warming.set(false);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean AUDIO_WARMED = new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * The first conversions after the service started run slowly (the code is not compiled yet, the filter tables are not made). Eloquence writes
     * 11 kHz, so every one of its pieces goes through the up-conversion to 48 kHz. Run it once here with a made-up sound, so the first real text
     * does not pay for it. The sound that is made is thrown away.
     */
    private void warmAudioPath() {
        if (!AUDIO_WARMED.compareAndSet(false, true)) return;
        long t0 = System.nanoTime();
        try {
            Audio.warmUp(11025, 11000, 22050);
            DebugLog.add("warm-up: audio conversion ready in " + (System.nanoTime() - t0) / 1000000L + " ms");
        } catch (Throwable t) {
            DebugLog.add("warm-up: audio conversion failed: " + t);
        }
    }

    /**
     * One tiny render to a file (nothing is played) right after the engine started. The first call of a native engine loads its language data
     * and is slower than every later one; this makes it happen now, not in front of the first text. The time it took is logged, so the cost of a
     * cold first call can be seen next to the later calls.
     */
    private void warmEngine(Slot s, Lang lang) {
        if (s.warmed) return;
        if (!awaitReady(s)) return;
        Job job = new Job(8, lang.name + " (warm-up)");
        job.warm = true;
        job.engine = s.pkg;
        long t0 = System.nanoTime();
        try { dir.mkdirs(); } catch (Throwable ignored) { }
        File out = new File(dir, "warm-" + UUID.randomUUID() + ".wav");
        job.file = out;
        String id = "sw" + counter.incrementAndGet();
        synchronized (s) {
            if (s.warmed) return;
            if (!apply(s, lang)) { DebugLog.add("warm-up: " + s.pkg + " cannot be prepared for " + lang.name); return; }
            s.warmed = true;
            job.tSubmit = t0;
            s.jobs.put(id, job);
            int r = give(s, "Ready.", out, id);
            if (r != TextToSpeech.SUCCESS) {
                s.jobs.remove(id);
                job.cleanup();
                DebugLog.add("warm-up: " + s.pkg + " did not accept the text (code " + r + ")");
                markDead(s, "the engine did not accept text (closed or disconnected)");
                recover(s);
                return;
            }
        }
        try { job.done.await(6, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!job.isDone()) { s.jobs.remove(id); job.cleanup(); }
        // Quick renders are not logged, so the all-time check does not fill the log.
        if (job.tEngDone == 0 || System.nanoTime() - t0 > 1000000000L) DebugLog.add("warm-up: first call of " + s.pkg + " took " + (System.nanoTime() - t0) / 1000000L + " ms"
                + (job.tEngDone != 0 ? "" : " (not finished after 6 s)") + " [engine started "
                + (s.createdNs == 0 ? -1 : (t0 - s.createdNs) / 1000000L) + " ms ago]");
    }

    /**
     * Called with every text: if a language has an engine chosen but no running engine yet (the engine was chosen after the
     * service started, or it died), it is started now in the background, so the next text does not wait for it.
     */
    void warmMissing() {
        if (closed) return;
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

    /**
     * For the silence watch: an engine app renders one text at a time. While it is still working on ANOTHER of our
     * pieces, the piece that is waited for has not had its turn. Returns a number that changes while the engine
     * produces sound for others, or -1 while it is busy with a piece that it began before this one.
     */
    private synchronized long otherWork(Job me) {
        long sum = 0;
        for (Slot s : slots.values()) {
            if (s.dead || !s.pkg.equals(me.engine)) continue;
            sum += s.lastAliveMs + s.lastSignalMs;
            for (Job j : s.jobs.values()) {
                if (j == me || j.cancelled) continue;
                if (me.tEngStart == 0 && j.tEngStart != 0 && j.tEngDone == 0) return -1;
                File f = j.file;
                if (f != null) sum += f.length();
            }
        }
        return sum;
    }

    /** The engine of this language is thrown away and made again at its next use. */
    synchronized void restart(String pkg, Lang lang) {
        Slot s = slots.get(pkg + "|" + lang.code);
        if (s != null) markDead(s, "no answer, Swift TTS is restarting it");
    }

    private static final ExecutorService PINGS = Executors.newCachedThreadPool();

    /** Stops engines that are only busy with a wake-up render, so that real text does not wait behind it. */
    void stopPings() {
        Slot[] copy;
        synchronized (this) { copy = slots.values().toArray(new Slot[0]); }
        for (Slot s : copy) {
            boolean ping = false, real = false;
            for (Job j : s.jobs.values()) if (j.warm) ping = true; else real = true;
            // Eloquence renders "Ready." in a few ms: it is left to finish, cutting it gains nothing and disturbs the engine.
            if (ping && !real && s.tts != null && !EngineProfile.ELOQUENCE_PKG.equals(s.pkg)) s.tts.stop();
        }
    }

    /** Restarts dead engines and gives an idle one a tiny silent render if it was not used lately, so that it stays loaded. */
    void keepAwake() {
        warmMissing();
        Slot[] copy;
        synchronized (this) { copy = slots.values().toArray(new Slot[0]); }
        for (Slot s : copy) {
            if (KeepPolicy.pingDue(System.nanoTime() / 1000000L, s.lastAliveMs)) ping(s);
        }
    }

    /** One silent render on an idle, running engine instance that is still in use. Finds a disconnected one. */
    private void ping(final Slot s) {
        final Lang l = langOf(s);
        if (closed || l == null || s.dead || s.status != TextToSpeech.SUCCESS || !s.jobs.isEmpty() || !inUse(s, l)) return;
        if (!s.pinging.compareAndSet(false, true)) return;     // only one wake-up render per engine at a time
        s.lastAliveMs = System.nanoTime() / 1000000L;
        PINGS.execute(new Runnable() {
            @Override public void run() {
                try {
                    s.warmed = false;
                    warmEngine(s, l);
                } catch (Throwable e) { markDead(s, "wake-up check failed"); DebugLog.add("keep awake " + s.pkg + ": " + e); }
                finally { s.pinging.set(false); }
            }
        });
    }

    private static Lang langOf(Slot s) {
        return Lang.byCodeAny(s.key.substring(s.key.lastIndexOf('|') + 1));
    }

    private boolean inUse(Slot s, Lang l) {
        return Prefs.langActive(ctx, l) && s.pkg.equals(Prefs.engine(ctx, l));
    }

    /** Starts ONE disconnected engine instance again in the background, so the next text does not wait for it. */
    private void recover(final Slot s) {
        if (closed) return;
        PINGS.execute(new Runnable() {
            @Override public void run() {
                try {
                    Lang l = langOf(s);
                    if (l == null || !inUse(s, l)) return;
                    Slot ns;
                    synchronized (EngineHub.this) {
                        if (closed || slots.get(s.key) != s) return;      // already replaced
                        if (!recovery.mayRecover(s.key, System.nanoTime() / 1000000L)) {
                            DebugLog.add("engine " + s.pkg + " keeps closing, it is started again at its next use");
                            return;
                        }
                        ns = getOrCreate(s.pkg, l);
                    }
                    warmEngine(ns, l);
                } catch (Throwable t) { DebugLog.add("recover " + s.pkg + ": " + t); }
            }
        });
    }

    /** After one instance of an engine app was found disconnected, the other instances of the SAME app are checked. */
    private void checkSameEngine(Slot failed) {
        Slot[] copy;
        synchronized (this) { copy = slots.values().toArray(new Slot[0]); }
        for (Slot s : copy) if (s != failed && s.pkg.equals(failed.pkg) && !s.key.equals(failed.key)) ping(s);
    }

    /** Gives a text to the engine. A single refusal is tried once more on the same instance, so a healthy one is not restarted. */
    private int give(Slot s, String text, File out, String id) {
        int r = s.tts.synthesizeToFile(text, voiceParams(s), out, id);
        if (r == TextToSpeech.SUCCESS) return r;
        try { Thread.sleep(80); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return r; }
        return s.tts.synthesizeToFile(text, voiceParams(s), out, id);
    }

    /** The app name and package of an engine, for the log and the speed test. */
    static String engineName(Context c, String pkg) {
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)) + " (" + pkg + ")";
        } catch (Throwable t) { return pkg; }
    }

    private void markDead(Slot s, String why) {
        if (!s.dead) DebugLog.add("TTS CLOSED: " + engineName(ctx, s.pkg) + " | language "
                + s.key.substring(s.key.lastIndexOf('|') + 1) + " | reason: " + why);
        s.dead = true;
    }

    private synchronized Slot getOrCreate(String pkg, Lang lang) {
        final String key = pkg + "|" + lang.code;
        Slot s = slots.get(key);
        if (s != null && !s.dead && s.gen == genOf(pkg)) return s;
        if (s != null) {
            DebugLog.add((s.gen != genOf(pkg) ? "refresh: " : "") + "restarting engine " + pkg + " for " + lang.name);
            slots.remove(key);
            for (Job j : s.jobs.values()) j.fail("engine restarted");
            s.jobs.clear();
            final TextToSpeech dead = s.tts;     // in its own thread: a hung engine would hold the lock all engines need
            if (dead != null) new Thread(new Runnable() {
                @Override public void run() { try { dead.shutdown(); } catch (Throwable ignored) { } }
            }, "sw-shutdown").start();
        }
        final Slot ns = new Slot(pkg, key);
        slots.put(key, ns);
        DebugLog.add("starting engine " + pkg + " for " + lang.name);
        ns.createdNs = System.nanoTime();
        ns.tts = new TextToSpeech(ctx, status -> {
            ns.status = status;
            ns.initLatch.countDown();
            DebugLog.add("engine " + pkg + " ready after " + (System.nanoTime() - ns.createdNs) / 1000000L + " ms (status " + status + ")");
        }, pkg);
        return ns;
    }

    private boolean awaitReady(Slot s) {
        try {
            if (!s.initLatch.await(12, TimeUnit.SECONDS)) {
                DebugLog.add("engine " + s.pkg + " did not start in 12 s");
                if (System.nanoTime() - s.createdNs > 30000000000L) markDead(s, "it never finished starting");
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (s.status != TextToSpeech.SUCCESS) {
            DebugLog.add("TTS CLOSED: " + engineName(ctx, s.pkg) + " failed to start (status " + s.status + ")");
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
                s.lastSignalMs = System.nanoTime() / 1000000L;
                Job j = s.jobs.get(id);
                if (j != null) j.tEngStart = System.nanoTime();
            }
            @Override public void onDone(String id) { finish(s, id, true); }
            @Override @SuppressWarnings("deprecation") public void onError(String id) { finish(s, id, false); }
            @Override public void onError(String id, int code) {
                DebugLog.add("engine " + s.pkg + " synthesis error " + errorName(code) + " (code " + code + ")");
                Job ej = s.jobs.get(id);
                if (ej != null) ej.errCode = code;
                if (code == TextToSpeech.ERROR_SERVICE) markDead(s, "the engine service stopped (ERROR_SERVICE)");
                finish(s, id, false);
                if (code == TextToSpeech.ERROR_SERVICE) recover(s);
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
        s.lastSignalMs = System.nanoTime() / 1000000L;
        final Job j = s.jobs.remove(id);
        if (j == null) return;
        j.tEngDone = System.nanoTime();
        if (ok && !j.warm) s.lastAliveMs = j.tEngDone / 1000000L;
        if (j.warm) {                       // a silent warm-up render: nothing to convert, only the file to delete
            j.ok = ok;
            j.cleanup();
            j.done.countDown();
            return;
        }
        j.ok = ok && !j.cancelled;
        if (!j.ok) { j.done.countDown(); return; }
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
        Job job = prepare(lang, text, rate);
        if (!job.isDone()) execute(job, lang, text, rate, pitch);
        return job;
    }

    /**
     * One worker thread PER ENGINE app that gives it its pieces in order (see submitAsync). Separate threads, so an engine that is slow
     * (cold start, voice loading, network) delays only its own pieces and never the pieces of the other engines.
     */
    private final ConcurrentHashMap<String, ThreadPoolExecutor> submitters = new ConcurrentHashMap<>();
    /** Per engine app: the piece its worker thread is busy with. */
    private final ConcurrentHashMap<String, Job> working = new ConcurrentHashMap<>();

    /** Lets the next pieces of this engine app use a new worker thread. */
    void dropSubmitter(String pkg) {
        ThreadPoolExecutor e = submitters.remove(pkg);
        if (e == null) return;
        java.util.List<Runnable> waiting = new java.util.ArrayList<>();
        e.getQueue().drainTo(waiting);     // the old thread may be blocked for good: nothing may wait behind it
        e.shutdown();
        if (waiting.isEmpty()) return;
        ThreadPoolExecutor next = submitterFor(pkg);
        for (Runnable r : waiting) next.execute(r);
    }

    private ThreadPoolExecutor submitterFor(final String pkg) {
        ThreadPoolExecutor e = submitters.get(pkg);
        if (e == null) {
            ThreadPoolExecutor made = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<Runnable>(), new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "sw-submit-" + pkg);
                    t.setDaemon(true);
                    return t;
                }
            });
            e = submitters.putIfAbsent(pkg, made);
            if (e == null) e = made; else made.shutdown();
        }
        return e;
    }

    /**
     * Same as submit(), but the engine is given the text by a worker thread and this call returns at once. Used for the pieces that come
     * AFTER the first one, so that the first piece (already rendered) is not kept waiting while the service thread is busy starting an engine,
     * loading a voice (sleeps of up to 0.6 s + 0.36 s) or waiting for another engine to come up (up to 12 s). The pieces still reach each
     * engine in the same order, because there is one worker thread.
     */
    Job submitAsync(final Lang lang, final String text, final float rate, final float pitch) {
        return submitAsync(lang, text, rate, pitch, java.util.Collections.<Job>emptyList());
    }

    /**
     * Same, but the engine gets this piece only after the pieces in "after" are finished (Safe Urdu / Arabic switching: the other
     * language's pieces on the same engine app). The waiting is done by the engine's worker thread, so the piece goes to the engine
     * the moment the engine is free, even while the service thread is busy playing sound.
     */
    Job submitAsync(final Lang lang, final String text, final float rate, final float pitch, final java.util.List<Job> after) {
        final Job job = prepare(lang, text, rate);
        if (job.isDone()) return job;
        Job old = working.get(job.engine);
        if (old != null && old.cancelled && old.tCall != 0 && old.tAccepted == 0
                && System.nanoTime() - old.tCall > 3000000000L && working.remove(job.engine, old)) {
            DebugLog.add("engine " + job.engine + " still hangs on a stopped text, starting it again");
            restart(job.engine, old.lang);
            dropSubmitter(job.engine);
        }
        try {
            submitterFor(job.engine).execute(new Runnable() {
                @Override public void run() {
                    if (job.cancelled) { job.done.countDown(); return; }      // the text was stopped before this piece was given to the engine
                    try {
                        awaitFinished(after, job);
                        if (job.cancelled) { job.done.countDown(); return; }
                        working.put(job.engine, job);
                        execute(job, lang, text, rate, pitch);
                    } catch (Throwable t) {
                        if (!job.isDone()) job.fail("exception " + t);
                    }
                }
            });
        } catch (Throwable t) {
            awaitFinished(after, job);
            execute(job, lang, text, rate, pitch);      // the worker is not available: do it here
        }
        return job;
    }

    /** Waits until every job in "after" is finished or cancelled, or until "job" itself is cancelled. */
    void awaitFinished(java.util.List<Job> after, Job job) {
        for (Job p : after) {
            long end = System.currentTimeMillis() + p.timeoutMs;
            while (!p.cancelled && (job == null || !job.cancelled) && System.currentTimeMillis() < end) {
                try {
                    if (p.done.await(10, TimeUnit.MILLISECONDS)) break;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Makes the Job of one piece (nothing is sent to an engine yet). If the piece cannot be made, the Job is already failed. */
    private Job prepare(Lang lang, String text, float rate) {
        Job job = new Job(text.length(), lang.name + " (" + text.length() + " chars)");
        job.tSubmit = System.nanoTime();
        job.lang = lang;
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
        if (pkg.isEmpty()) { job.fail("no engine chosen for " + lang.name); }
        return job;
    }

    /** Gives the text of a prepared Job to its engine. */
    private void execute(Job job, Lang lang, String text, float rate, float pitch) {
        final String pkg = job.engine;
        // Two tries: if the engine had died (for example after the cache was cleared) it is started again and the piece is retried.
        for (int attempt = 0; attempt < 2; attempt++) {
            Slot s = null;
            boolean retry = false;
            try {
                s = getOrCreate(pkg, lang);
                if (!awaitReady(s)) { job.fail("engine " + pkg + " not ready"); return; }
                // Clearing the app cache deletes this folder while the service keeps running: make it again every time.
                try { dir.mkdirs(); } catch (Throwable ignored) { }
                File out = new File(dir, UUID.randomUUID().toString() + ".wav");
                job.file = out;
                String id = "sw" + counter.incrementAndGet();
                synchronized (s) {
                    if (!apply(s, lang)) { job.fail(KeepPolicy.NO_LANGUAGE); return; }
                    s.tts.setSpeechRate(rate);
                    s.tts.setPitch(pitch);
                    job.ahead = s.jobs.size();
                    s.jobs.put(id, job);
                    job.tCall = System.nanoTime();
                    int r = give(s, text, out, id);
                    job.tAccepted = System.nanoTime();
                    if (r != TextToSpeech.SUCCESS) {
                        s.jobs.remove(id);
                        markDead(s, "the engine did not accept text (closed or disconnected)");
                        if (attempt == 0) retry = true;
                        else job.fail("synthesizeToFile returned " + r);
                    }
                }
                if (!retry) return;
                DebugLog.add("engine " + pkg + " did not accept the text, starting it again");
                checkSameEngine(s);
            } catch (Throwable e) {
                if (s != null) markDead(s, "error while talking to the engine");
                if (attempt == 1) { job.fail("exception " + e); return; }
                DebugLog.add("engine " + pkg + " problem (" + e + "), starting it again");
            }
        }
    }

    /** Cancels whatever the engines are still rendering. Engines with nothing in progress are not disturbed (no wasted calls). */
    void stopAll() {
        Slot[] copy;
        synchronized (this) { copy = slots.values().toArray(new Slot[0]); }
        // The engines are stopped AT THE SAME TIME: one engine that is slow to stop must not make the others (and the next text) wait
        // for it one after the other. The call still returns only when every stop is done, so no old piece reaches an engine after
        // the new text was given to it.
        java.util.List<Thread> ts = new java.util.ArrayList<>();
        for (final Slot s : copy) {
            if (!(s.status == TextToSpeech.SUCCESS && s.tts != null && !s.jobs.isEmpty())) continue;
            Runnable r = new Runnable() {
                @Override public void run() {
                    try {
                        final int inHand = s.jobs.size();
                        final long t0 = System.nanoTime();
                        s.tts.stop();
                        final long took = (System.nanoTime() - t0) / 1000000L;
                        if (took >= 5) DebugLog.add("stop sent to " + s.pkg + " (" + inHand + " piece(s) in hand): " + took + " ms");
                    } catch (Throwable ignored) { }
                }
            };
            if (ts.isEmpty() && countStoppable(copy) == 1) { r.run(); continue; }     // only one engine: no thread needed
            Thread t = new Thread(r, "sw-stop");
            t.setDaemon(true);
            t.start();
            ts.add(t);
        }
        for (Thread t : ts) {
            try { t.join(3000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
    }

    private int countStoppable(Slot[] all) {
        int n = 0;
        for (Slot s : all) if (s.status == TextToSpeech.SUCCESS && s.tts != null && !s.jobs.isEmpty()) n++;
        return n;
    }

    synchronized void shutdown() {
        closed = true;
        for (Slot s : slots.values()) {
            DebugLog.add("TTS CLOSED: " + engineName(ctx, s.pkg) + " | reason: the Swift TTS service is closing");
            try { if (s.tts != null) s.tts.shutdown(); } catch (Throwable ignored) { }
        }
        slots.clear();
    }
}
