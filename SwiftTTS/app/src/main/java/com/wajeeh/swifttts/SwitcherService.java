package com.wajeeh.swifttts;

import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.PowerManager;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.speech.tts.Voice;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A text-to-speech engine that reads each language with its own installed TTS engine.
 * TalkBack / Jieshuo talk to this service; it splits the text by script and renders each
 * piece with the engine the user chose for that language.
 */
public class SwitcherService extends TextToSpeechService {

    private static final int LOOKAHEAD = 5;      // pieces rendered ahead of the one being delivered (different engines work at the same time)
    private static final int FIRST_CHUNK = 100;  // the first piece of a text is short, so the first words are heard sooner
    private static final int SECOND_CHUNK = 200; // the second piece is medium; the rest are MAX_CHUNK
    private static final int MAX_CHUNK = 320;    // characters per piece
    private static final int TINY_TAIL = 60;     // a leftover shorter than this is joined to the piece before it
    private static final double MAX_AHEAD_SEC = 25.0;
    private static final long TAIL_HOLD_NS = 700000000L;       // the service call stays open until 0.7 s before the audio ends (so a stop is seen)
    private static final double LEAD_IN_SEC = 0.05;            // silence before a very short first sound (it is not lost when the player wakes up)
    private static final double SHORT_FIRST_SEC = 1.2;

    // "Force TTS Auto Resume" (only texts longer than FORCE_MIN_CHARS)
    private static final int FORCE_MIN_CHARS = 800;
    private static final int FORCE_CHUNK = 220;     // smaller pieces are ready sooner, so the player runs dry less often
    private static final int FORCE_LOOKAHEAD = 8;
    private static final long FORCE_STUCK_MS = 1000;  // no new sound data for this long: the engine is treated as stuck
    private static final long FORCE_SLOW_MS = 2500;   // "Also restart a slow TTS"; when ticked, this longer time is used
    private static final long FORCE_SLOW_MAX_MS = 6000; // the most patience a slow engine gets
    private static final int FORCE_MAX_SLOW = 2;    // both boxes ticked: one rescue is always left for a really stuck engine
    /** Per engine app: how long it needed lately to render one piece, in milliseconds. */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> RENDER_MS = new java.util.concurrent.ConcurrentHashMap<>();

    private static long slowLimit(String engine) {
        Long v = RENDER_MS.get(engine);
        return v == null ? FORCE_SLOW_MS : Math.max(FORCE_SLOW_MS, Math.min(FORCE_SLOW_MAX_MS, 2 * v));
    }

    private static void noteRender(EngineHub.Job j) {
        if (j.warm || j.tEngDone == 0 || j.engine.isEmpty()) return;
        long from = j.tEngStart != 0 ? j.tEngStart : (j.ahead == 0 ? j.tCall : 0);
        if (from == 0) return;
        long ms = Math.max(0L, (j.tEngDone - from) / 1000000L);
        Long old = RENDER_MS.get(j.engine);
        RENDER_MS.put(j.engine, old == null ? ms : Math.max(ms, old * 7 / 8));
    }

    /** Per engine and language: average time, the grade last written to the log, and when. */
    private final java.util.HashMap<String, long[]> speed = new java.util.HashMap<>();

    /** Engine speed, measured silently from normal reading. Written the first time, on a change, and every 10 minutes. */
    private void logSpeed(EngineHub.Job j, int chars) {
        if (j.warm || j.tEngDone == 0 || j.engine.isEmpty() || j.lang == null) return;
        long from = j.tEngStart != 0 ? j.tEngStart : (j.ahead == 0 ? j.tCall : 0);
        if (from == 0) return;
        long ms = Math.max(0L, (j.tEngDone - from) / 1000000L);
        long fair = ms * 60 / Math.max(60, chars);     // a long piece may take longer: judged per 60 characters
        String key = j.engine + "|" + j.lang.name;
        long[] v = speed.get(key);
        if (v == null) speed.put(key, v = new long[] {fair, -1, 0});
        else v[0] = (v[0] * 3 + fair) / 4;
        int grade = v[0] > 1500 ? 2 : v[0] > 700 ? 1 : 0;
        long now = System.currentTimeMillis();
        if (grade == v[1] && now - v[2] < 600000L) return;
        v[1] = grade;
        v[2] = now;
        DebugLog.add("ENGINE SPEED: " + EngineHub.engineName(this, j.engine) + " | " + j.lang.name + " | "
                + (grade == 2 ? "SLOW" : grade == 1 ? "MEDIUM" : "FAST") + " | average " + v[0]
                + " ms | last piece " + ms + " ms for " + chars + " characters");
    }

    private static final int FORCE_MAX_RESCUES = 3; // per text, so a slow engine can never be restarted again and again

    private EngineHub hub;
    // A stop is counted, not remembered as a flag: a request is "stopped" when the counter changed since the request began.
    // A flag that every new request reset could be wiped by a stop that belonged to the request before (rapid requests).
    private final java.util.concurrent.atomic.AtomicInteger stopCount = new java.util.concurrent.atomic.AtomicInteger();
    private volatile int stopBase;
    private volatile long stopNanos;
    private volatile String curLang = "eng";
    private volatile String curCountry = "USA";
    // For the latency lines of the log (what the screen reader could not see: how long before the first sound reached the player).
    private final java.util.concurrent.atomic.AtomicInteger reqCounter = new java.util.concurrent.atomic.AtomicInteger();
    private volatile long lastReturnNs;     // when the last request left onSynthesizeText
    private volatile long lastStopNs;       // when the screen reader last cut the speech
    private static volatile int playerBufMs = -1;

    boolean isStopRequested() { return stopped(); }

    private boolean stopped() { return stopCount.get() != stopBase; }

    private java.util.concurrent.ScheduledExecutorService awake;
    private volatile boolean speaking;

    @Override
    public void onCreate() {
        super.onCreate();
        try { DebugLog.setEnabled(Prefs.logsEnabled(this)); } catch (Throwable ignored) { }
        hub = new EngineHub(getApplicationContext());
        hub.prewarm();
        // While nothing is being read, all engines are kept ready: every 60 s with the screen on, or, when "Keep all TTS
        // engines awake all the time" is ticked, as often as chosen in Settings (screen on or off).
        awake = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        awake.schedule(new Runnable() {
            private long waited;
            @Override public void run() {
                long next = 10000;
                try {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    if (Prefs.alwaysAwake(SwitcherService.this)) {
                        next = Prefs.awakeMs(SwitcherService.this);
                        if (!speaking) hub.keepAwake();
                    } else if ((waited += 10000) >= 60000) {
                        waited = 0;
                        if (!speaking && pm != null && pm.isInteractive()) hub.keepAwake();
                    }
                } catch (Throwable t) { DebugLog.add("keep awake: " + t); }
                try { awake.schedule(this, next, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Throwable ignored) { }
            }
        }, 10, java.util.concurrent.TimeUnit.SECONDS);
        final java.io.File rulesDir = getFilesDir();
        new Thread(new Runnable() {
            @Override public void run() {
                try { WordRules.load(rulesDir); } catch (Throwable ignored) { }
                try { UrduWords.warmUp(); } catch (Throwable ignored) { }   // built-in Urdu word library
            }
        }, "sw-rules").start();
        DebugLog.add("Swift TTS service created");
        CallVolumeWatcher.start(this);
        if (Prefs.keepAlive(this)) KeepAliveService.start(this);
    }

    @Override
    public void onDestroy() {
        if (awake != null) awake.shutdownNow();
        try { hub.shutdown(); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    // ---------------- language / voice reporting ----------------

    /** The language for a code sent by Android: a main language, or an extra one that is switched on. */
    private Lang resolve(String lang) {
        Lang l = Lang.fromAndroid(lang);
        if (l != null) return l;
        Lang x = Lang.extraFromAndroid(lang);
        return (x != null && Prefs.langActive(this, x)) ? x : null;
    }

    @Override
    protected int onIsLanguageAvailable(String lang, String country, String variant) {
        return resolve(lang) != null ? TextToSpeech.LANG_AVAILABLE : TextToSpeech.LANG_NOT_SUPPORTED;
    }

    @Override
    protected String[] onGetLanguage() {
        return new String[]{curLang, curCountry, ""};
    }

    @Override
    protected int onLoadLanguage(String lang, String country, String variant) {
        Lang l = resolve(lang);
        if (l == null) return TextToSpeech.LANG_NOT_SUPPORTED;
        curLang = lang;
        curCountry = country == null ? "" : country;
        return TextToSpeech.LANG_AVAILABLE;
    }

    @Override
    public List<Voice> onGetVoices() {
        List<Voice> voices = new ArrayList<>();
        for (Lang l : Lang.EVERY) {
            if (!Prefs.langActive(this, l)) continue;
            voices.add(new Voice("smart-" + l.code, l.locale, Voice.QUALITY_VERY_HIGH,
                    Voice.LATENCY_NORMAL, false, Collections.<String>emptySet()));
        }
        return voices;
    }

    @Override
    public String onGetDefaultVoiceNameFor(String lang, String country, String variant) {
        Lang l = resolve(lang);
        return l == null ? null : "smart-" + l.code;
    }

    @Override
    public int onLoadVoice(String voiceName) {
        return onIsValidVoiceName(voiceName);
    }

    @Override
    public int onIsValidVoiceName(String voiceName) {
        if (voiceName != null && voiceName.startsWith("smart-")) {
            Lang vl = Lang.byCodeAny(voiceName.substring(6));
            if (vl != null && Prefs.langActive(this, vl)) return TextToSpeech.SUCCESS;
        }
        return TextToSpeech.ERROR;
    }

    @Override
    protected void onStop() {
        lastStopNs = System.nanoTime();
        stopNanos = ResumeStore.now();
        stopCount.incrementAndGet();
    }

    // ---------------- synthesis ----------------

    /**
     * Makes the breaks of a text clean before it is read: spaces and tabs in a row become one space, and any number of line
     * breaks in a row (empty lines, spaces between them) become ONE line break. So an empty line does not add one more pause
     * on top of the pause of the line break before it. A text keeps its words and punctuation exactly.
     */
    static String normalizeBreaks(String t) {
        StringBuilder sb = new StringBuilder(t.length());
        int i = 0, n = t.length();
        while (i < n) {
            char c = t.charAt(i);
            if (Character.isWhitespace(c) || c == '\u00A0' || c == '\u200B') {
                boolean nl = false;
                while (i < n) {
                    char d = t.charAt(i);
                    if (d == '\n' || d == '\r' || d == '\u2028' || d == '\u2029' || d == '\u0085') nl = true;
                    else if (!(Character.isWhitespace(d) || d == '\u00A0' || d == '\u200B')) break;
                    i++;
                }
                if (sb.length() > 0 && i < n) sb.append(nl ? '\n' : ' ');
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    private static final class Piece {
        final Lang lang;
        final String text;
        final char key;      // dial pad tone played before this piece (0 = none)
        Piece(Lang lang, String text) { this(lang, text, (char) 0); }
        Piece(Lang lang, String text, char key) { this.lang = lang; this.text = text; this.key = key; }
    }

    @Override
    protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        final long tReq = System.nanoTime();
        final long idleMs = lastReturnNs == 0 ? -1 : (tReq - lastReturnNs) / 1000000L;
        final long stopMs = lastStopNs == 0 ? -1 : (tReq - lastStopNs) / 1000000L;
        final int reqNo = reqCounter.incrementAndGet();
        PowerManager.WakeLock wl = null;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SwiftTTS:speak");
                wl.setReferenceCounted(false);
                wl.acquire(5 * 60 * 1000L);
            }
        } catch (Throwable t) {
            wl = null;
        }
        try {
            speaking = true;
            try { hub.stopPings(); } catch (Throwable ignored) { }   // real text goes before a wake-up render
            synthesize(request, callback, tReq, idleMs, stopMs, reqNo);
        } finally {
            speaking = false;
            lastReturnNs = System.nanoTime();
            if (wl != null) {
                try { if (wl.isHeld()) wl.release(); } catch (Throwable ignored) { }
            }
        }
    }

    private void synthesize(SynthesisRequest request, SynthesisCallback callback,
                            long tReq, long idleMs, long stopMs, int reqNo) {
        stopBase = stopCount.get();      // a stop after this point belongs to THIS request
        stopNanos = 0;
        CharSequence cs = request.getCharSequenceText();
        String text = cs != null ? cs.toString() : request.getText();

        // start() is refused when the system has already stopped this request (new text came first). That is a normal
        // stop, not an error: nothing is spoken, the audio pipeline is not touched, and the next request begins clean.
        int started = callback.start(Audio.OUT_RATE, AudioFormat.ENCODING_PCM_16BIT, 1);
        if (started != TextToSpeech.SUCCESS) {
            DebugLog.add("request " + (text == null ? 0 : text.length()) + " chars was stopped before it began (new text came first)");
            return;
        }
        if (text == null || text.trim().isEmpty()) { callback.done(); return; }
        try {
            if (Prefs.btLeadOn(this) && bluetoothAsleep() && !feed(callback, wakeSound())) return;
        } catch (Throwable ignored) { }
        // Dial Pad sounds: the screen reader focus is on a key of a dial pad, so its tone is played before the name (like the
        // bells of the Sound screen). Never on the lock screen, where the tones would give away a PIN.
        try {
            if (Prefs.dialPadOn(this)) {
                char key = DialPadKeys.keyOfLabel(text);
                if (key != 0 && !lockedScreen()) {
                    byte[] tone = DialPadSounds.pcm(this, key);
                    if (tone != null && !feed(callback, tone)) return;
                }
            }
        } catch (Throwable ignored) { }
        // The symbols are dealt with FIRST, before the text is cut into pieces: decoration, invisible characters and long rows of marks
        // are removed (at every level), so a text with symbols stays in a few pieces and no engine stalls on them.
        final int symLevel = Prefs.symbolLevel(this);   // "Punctuation and Symbols" (0 = the engine decides)
        final boolean tinyText = text.trim().length() <= 6;
        // "Skip spaces and symbols at the start": only what stands before the first real content is removed.
        try {
            if (Prefs.skipStartOn(this)) text = LeadingSkip.strip(text);
        } catch (Throwable ignored) { }
        text = normalizeBreaks(Symbols.sanitize(text, symLevel));
        if (text.isEmpty()) { callback.done(); return; }

        float reqRate = request.getSpeechRate() / 100f;
        final boolean slowToo = Prefs.restartSlowOn(this);
        final boolean stuckOn = Prefs.forceResumeOn(this);
        final boolean forceResume = (stuckOn || slowToo) && text.length() > FORCE_MIN_CHARS;
        final long stuckMs = stuckOn ? FORCE_STUCK_MS : FORCE_SLOW_MS;
        final int lookahead = forceResume ? FORCE_LOOKAHEAD : LOOKAHEAD;
        int rescues = 0;
        int slowRescues = 0;
        // Pitch is taken only from the pitch slider of each language. The screen reader's own pitch request is ignored,
        // so the voice never goes slightly up or down by itself.

        try { hub.warmMissing(); } catch (Throwable ignored) { }

        boolean urOn = !Prefs.engine(this, Lang.UR).isEmpty();
        boolean arOn = !Prefs.engine(this, Lang.AR).isEmpty();

        String force = Prefs.urArFix(this) ? Prefs.urArMode(this) : null;
        try { ScriptRouter.setSmartUrdu(Prefs.smartUrdu(this)); } catch (Throwable ignored) { }

        // Tier 1 of the Urdu/Arabic routing: Word Voice Rules. They are already in memory (loaded once); a rule for a language
        // that has no engine is ignored, so no word is ever lost.
        try {
            if (!WordRules.isLoaded()) WordRules.load(getFilesDir());
            java.util.HashSet<String> usableCodes = new java.util.HashSet<>();
            for (Lang l : Lang.EVERY) {
                if (Prefs.langActive(this, l) && !Prefs.engine(this, l).isEmpty()) usableCodes.add(l.code);
            }
            WordRules.setUsable(usableCodes);
        } catch (Throwable t) {
            DebugLog.add("word voice rules: " + t);
        }
        ScriptRouter.Extra extra = buildExtra(request.getLanguage());

        // "Read numbers" check box: every number is read by the chosen language. If that language has no engine
        // (or is not switched on), the numbers are read as before so they are never lost.
        Lang numLang = null;
        try {
            if (Prefs.numbersOn(this)) {
                Lang nl = Lang.byCodeAny(Prefs.numbersLang(this));
                if (nl != null && Prefs.langActive(this, nl) && !Prefs.engine(this, nl).isEmpty()) numLang = nl;
                else DebugLog.add("numbers: the chosen language has no engine, numbers are read as before");
            }
        } catch (Throwable ignored) { numLang = null; }

        // "Read emoji" check box: every emoji is read by the chosen language (same safety rule as the numbers).
        Lang emojiLang = null;
        try {
            if (Prefs.emojiOn(this)) {
                Lang el = Lang.byCodeAny(Prefs.emojiLang(this));
                if (el != null && Prefs.langActive(this, el) && !Prefs.engine(this, el).isEmpty()) emojiLang = el;
                else DebugLog.add("emoji: the chosen language has no engine, emoji are read as before");
            }
        } catch (Throwable ignored) { emojiLang = null; }

        // "Phone numbers in groups" check box: a number with more than 7 digits is read 1, 2, 3 or 4 digits at a time,
        // by the language chosen for phone numbers (if that language has no engine, by the language of the text).
        // "Play sounds for 10 or more digits": each digit of such a number is its own run with its own tone.
        List<ScriptRouter.Run> runs = new ArrayList<>();
        java.util.IdentityHashMap<ScriptRouter.Run, Character> tones = new java.util.IdentityHashMap<>();
        List<int[]> longs = new ArrayList<>();
        try {
            if (Prefs.dialPadLongOn(this) && !lockedScreen()) longs = PhoneNumbers.focusedNumber(text);
        } catch (Throwable ignored) { }
        int done = 0;
        for (int[] range : longs) {
            if (range[0] > done) addRuns(runs, text.substring(done, range[0]), urOn, arOn, force, extra, numLang, emojiLang);
            Lang pl = null;
            if (Prefs.phoneOn(this)) {
                Lang c = Lang.byCodeAny(Prefs.phoneLang(this));
                if (c != null && Prefs.langActive(this, c) && !Prefs.engine(this, c).isEmpty()) pl = c;
            }
            for (int i = range[0]; i < range[1]; ) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                if (!Character.isDigit(cp)) continue;
                String d = new String(Character.toChars(cp));
                List<ScriptRouter.Run> one = pl != null
                        ? Collections.singletonList(new ScriptRouter.Run(d, pl))
                        : ScriptRouter.segment(d, urOn, arOn, force, extra, numLang, emojiLang);
                for (ScriptRouter.Run r : one) tones.put(r, (char) ('0' + Character.digit(cp, 10)));
                runs.addAll(one);
            }
            done = range[1];
        }
        if (done < text.length()) addRuns(runs, text.substring(done), urOn, arOn, force, extra, numLang, emojiLang);

        List<Piece> pieces = new ArrayList<>();
        boolean firstRun = true;
        for (ScriptRouter.Run run : runs) {
            // Only the beginning of the text is cut short (100, then 200 characters): the engine finishes the first piece
            // sooner, so speech starts sooner. The rest of the text keeps the normal piece length.
            // Eloquence has its own piece sizes (EngineProfile); every other engine is cut exactly as before.
            EngineProfile prof = run.lang == null ? EngineProfile.DEFAULT : EngineProfile.forPackage(Prefs.engine(this, run.lang));
            List<String> chunks = prof == EngineProfile.DEFAULT
                    ? (firstRun ? chunkFirst(run.text) : chunk(run.text))
                    : (firstRun ? prof.chunkFirst(run.text) : prof.chunk(run.text));
            Character tone = tones.get(run);
            if (forceResume && prof == EngineProfile.DEFAULT) {
                List<String> small = new ArrayList<>();
                for (String c : chunks) small.addAll(split(c, FORCE_CHUNK));
                chunks = small;
            }
            for (String chunk : chunks) {
                // the symbols are changed after the text was cut into pieces (the cut uses the punctuation) and in the
                // language of the voice that reads the piece (so the voice does not change for a symbol)
                String ct = symLevel > 0 ? Symbols.apply(chunk, symLevel, run.lang) : chunk;
                // a single symbol (word by word navigation onto "," or "@") is still spoken, unless the level is None
                if (tinyText && symLevel != Symbols.NONE && !hasContent(ct) && chunk.trim().length() > 0) ct = chunk;
                if (hasContent(ct) || (emojiLang != null && hasEmoji(ct)) || (tinyText && symLevel != Symbols.NONE && ct.trim().length() > 0)) {
                    pieces.add(new Piece(run.lang, ct, tone == null ? (char) 0 : tone));
                    firstRun = false;
                }
            }
        }
        if (numLang != null) DebugLog.add("numbers are read in " + numLang.name);
        if (emojiLang != null) DebugLog.add("emoji are read in " + emojiLang.name);
        int urPieces = 0, arPieces = 0;
        for (Piece pc : pieces) { if (pc.lang == Lang.UR) urPieces++; else if (pc.lang == Lang.AR) arPieces++; }
        DebugLog.add("speak " + text.length() + " chars -> " + pieces.size() + " pieces, output " + Audio.OUT_RATE + " Hz"
                + (force != null ? " (Urdu/Arabic fix: undecided=" + force + ", Urdu pieces=" + urPieces
                + ", Arabic pieces=" + arPieces + ")" : ""));

        // Sound: a very short bell (made by code) before Read more / link / phone number / edit box / attach / emoji.
        double bellSec = 0;
        try {
            int bell = SoundDetector.bellFor(this, text);
            if (bell >= 0 && !stopped()) {
                byte[] bp = SoundBank.pcm(bell);
                if (!feed(callback, bp)) return;
                bellSec = bp.length / 2.0 / Audio.OUT_RATE;
                DebugLog.add("bell " + (bell + 1));
            }
        } catch (Throwable ignored) { }

        // "Continue reading": a long text that was cut off goes on from where it stopped (memory only).
        String resumeKey = null;
        int startIdx = 0;
        long resumeWindowMs = 0;
        int resumeTouches = 0;
        float baseFrac = 0f;
        try {
            if (Prefs.resumeOn(this) && text.length() > Prefs.resumeMinChars(this) && !pieces.isEmpty()) {
                resumeKey = ResumeStore.key(text);
                resumeWindowMs = Prefs.resumeMinutes(this) * 60000L;
                int autoAfter = Prefs.autoStartOn(this) ? Prefs.autoStartCount(this) : 0;
                ResumeStore.Place place = ResumeStore.take(resumeKey, pieces.size(), autoAfter);
                resumeTouches = Math.max(1, place.touches);
                startIdx = Math.max(0, Math.min(place.idx, pieces.size() - 1));
                if (startIdx > 0 || place.frac > 0.03f) {
                    // Go on from the place that was chosen in Settings: 1 word back, 3 words back, the start of the sentence
                    // that was being read, or the sentence before it.
                    List<String> texts = new ArrayList<>();
                    for (Piece pc : pieces) texts.add(pc.text);
                    ResumeStore.Cut c = ResumeStore.cut(texts, startIdx, place.frac, Prefs.resumeBackMode(this),
                            Prefs.resumeBackChars(this), Prefs.resumeBackWords(this), place.floorPiece, place.floorFrac);
                    startIdx = c.piece;
                    if (c.ch > 0) {
                        Piece p0 = pieces.get(startIdx);
                        baseFrac = ResumeStore.letterRatio(p0.text, c.ch);
                        pieces.set(startIdx, new Piece(p0.lang, p0.text.substring(c.ch), p0.key));
                    }
                }
                DebugLog.add("resume: touch " + resumeTouches + ", reading from piece " + (startIdx + 1) + " of " + pieces.size()
                        + (baseFrac > 0f ? String.format(Locale.US, ", %.0f%% into it", baseFrac * 100f) : ""));
            } else if (Prefs.resumeOn(this)) {
                DebugLog.add("resume: this text has " + text.length() + " characters; only texts of more than "
                        + Prefs.resumeMinChars(this) + " are remembered (change the limit in Settings)");
            }
        } catch (Throwable t) {
            resumeKey = null;
            startIdx = 0;
            resumeTouches = 1;
            baseFrac = 0f;
        }
        long firstFedNs = 0;      // when the first sound of this request was given to the player (0 = nothing yet)
        long[] pieceEnd = new long[pieces.size()];
        long[] pieceStart = new long[pieces.size()];
        for (int i = 0; i < pieceEnd.length; i++) { pieceEnd[i] = i < startIdx ? 0 : -1; pieceStart[i] = -1; }
        long playheadEnd = 0;
        ArrayDeque<Integer> idxQueue = new ArrayDeque<>();

        ArrayDeque<EngineHub.Job> queue = new ArrayDeque<>();
        int next = startIdx;
        long t0 = System.nanoTime();
        final long tPrepEnd = t0;            // everything before this (symbols, routing, pieces, bell, resume place) is "prepare"
        boolean latencyLogged = false;
        double fedSec = bellSec;
        boolean aborted = false;
        try {
            while (!stopped() && (next < pieces.size() || !queue.isEmpty())) {
                while (queue.size() < lookahead && next < pieces.size()) {
                    // An engine with its own profile (Eloquence) is given only a few pieces at a time: a piece that it is already rendering
                    // cannot be taken back when the screen reader cuts the speech, and the next text waits behind it.
                    if (!queue.isEmpty() && engineSaturated(queue, pieces.get(next).lang)) break;
                    int pi = next++;
                    Piece p = pieces.get(pi);
                    float rate = clamp(Prefs.rate(this, p.lang) / 100f * reqRate * Prefs.SPEED_BOOST, 0.25f, 6f);
                    float pitch = clamp(Prefs.pitchFactor(Prefs.pitch(this, p.lang)), 0.25f, 3f);
                    // While the piece at the head of the queue is Eloquence's, the pieces behind it are given to their engines by a worker
                    // thread, so a slow engine start / voice load for a later piece cannot hold back the piece that is already rendered.
                    // Every piece behind the first is given to its engine by that engine's own worker thread: a slow or cold engine
                    // delays only its own pieces, never a piece of another engine that is already rendered and waiting.
                    // One engine used for two languages (Urdu and Arabic voices of the same TTS app) may keep only one "current
                    // voice". Such a piece is given to the engine only after the other language's pieces are finished, so no piece
                    // is spoken with the wrong voice. The engine's worker thread waits for that, not this thread.
                    queue.add(hub.submitAsync(p.lang, p.text, rate, pitch, otherLanguageJobs(queue, idxQueue, pieces, p.lang)));
                    idxQueue.add(pi);
                }
                EngineHub.Job job = queue.poll();
                Integer curIdx = idxQueue.poll();
                if (job == null) break;
                final long tAwaitStart = System.nanoTime();
                byte[] pcm;
                if (forceResume && rescues < FORCE_MAX_RESCUES && playheadEnd > 0 && curIdx != null && !job.engine.isEmpty()) {
                    Piece hp = pieces.get(curIdx);
                    // Slow box off: a silent engine is judged by the stuck time. Both boxes: slow rescues are limited.
                    long slowMs = !slowToo ? stuckMs
                            : (stuckOn && slowRescues >= FORCE_MAX_SLOW) ? Long.MAX_VALUE : slowLimit(job.engine);
                    pcm = job.await(this, playheadEnd, stuckMs, slowMs);
                    if (job.stalled && !stopped()) {
                        rescues++;
                        final boolean slow = job.stalledSilent;
                        if (slow) slowRescues++;
                        DebugLog.add((slow ? "SLOW (no sound yet)" : "STUCK") + ": TTS engine " + job.engine + " | piece " + (curIdx + 1) + " of " + pieces.size()
                                + " (" + describe(hp.text) + ") | no new sound data for " + (slow ? slowMs : stuckMs) + " ms | "
                                + (job.tAccepted == 0 ? "the engine never accepted the text (call is hanging)"
                                : job.tEngStart == 0 ? "the engine accepted the text but never reported a start"
                                : "the engine started the piece and then stopped writing")
                                + " | force resume: starting the engine again (" + rescues + " of " + FORCE_MAX_RESCUES + ")");
                        // Only the stuck engine (this app, this language) is restarted. Its unfinished pieces are given to it again.
                        // A piece of the other language that the same app already has is working: it is left alone.
                        String stuck = job.engine;
                        java.util.Set<EngineHub.Job> again = new java.util.HashSet<>();
                        java.util.Iterator<Integer> wi = idxQueue.iterator();
                        for (EngineHub.Job q : queue) {
                            boolean sameLang = pieces.get(wi.next()).lang == hp.lang;
                            // (tCall == 0: still waiting for the worker thread, the engine does not have it yet)
                            if (stuck.equals(q.engine) && (sameLang ? (!q.isDone() || !q.ok) : (!q.isDone() && q.tCall == 0))) {
                                q.cancel();
                                again.add(q);
                            }
                        }
                        hub.restart(stuck, hp.lang);
                        hub.dropSubmitter(stuck);       // its worker thread may be blocked inside the stuck engine
                        float rr = clamp(Prefs.rate(this, hp.lang) / 100f * reqRate * Prefs.SPEED_BOOST, 0.25f, 6f);
                        float rpch = clamp(Prefs.pitchFactor(Prefs.pitch(this, hp.lang)), 0.25f, 3f);
                        job = hub.submitAsync(hp.lang, hp.text, rr, rpch);
                        ArrayDeque<EngineHub.Job> rebuilt = new ArrayDeque<>();
                        ArrayDeque<Integer> given = new ArrayDeque<>();
                        rebuilt.add(job);
                        given.add(curIdx);
                        java.util.Iterator<Integer> ii = idxQueue.iterator();
                        for (EngineHub.Job q : queue) {
                            Integer qi = ii.next();
                            if (again.contains(q)) {
                                Piece qp = pieces.get(qi);
                                q = hub.submitAsync(qp.lang, qp.text,
                                        clamp(Prefs.rate(this, qp.lang) / 100f * reqRate * Prefs.SPEED_BOOST, 0.25f, 6f),
                                        clamp(Prefs.pitchFactor(Prefs.pitch(this, qp.lang)), 0.25f, 3f),
                                        otherLanguageJobs(rebuilt, given, pieces, qp.lang));
                            }
                            rebuilt.add(q);
                            given.add(qi);
                        }
                        rebuilt.poll();                 // the head is awaited here, not from the queue
                        queue = rebuilt;
                        pcm = job.await(this);
                    }
                } else {
                    pcm = job.await(this);
                }
                if (stopped()) { aborted = true; break; }
                // No text is dropped: a piece that failed or timed out on ANY engine is asked for again (at most twice).
                // The pieces behind it keep their place and wait for their turn.
                for (int retry = 1; retry <= 2 && curIdx != null && !job.engine.isEmpty() && (pcm == null
                        || (pcm.length == 0 && EngineProfile.retriesTransientErrors(job.engine)
                        && EngineProfile.isTransientError(job.errCode))); retry++) {
                    Piece rp = pieces.get(curIdx);
                    DebugLog.add("piece " + (curIdx + 1) + " of " + pieces.size() + " failed on " + job.engine
                            + ", asking again (" + retry + ")");
                    // A silent (hung) engine, or one that failed twice, is started fresh.
                    if (job.timedOut || retry == 2) hub.restart(job.engine, rp.lang);
                    if (job.timedOut) hub.dropSubmitter(job.engine);
                    if (waitForStop(150L * retry)) break;
                    float rr = clamp(Prefs.rate(this, rp.lang) / 100f * reqRate * Prefs.SPEED_BOOST, 0.25f, 6f);
                    float rpch = clamp(Prefs.pitchFactor(Prefs.pitch(this, rp.lang)), 0.25f, 3f);
                    job = hub.submitAsync(rp.lang, rp.text, rr, rpch, otherLanguageJobs(queue, idxQueue, pieces, rp.lang));
                    pcm = job.await(this);
                }
                if (stopped()) { aborted = true; break; }
                noteRender(job);
                if (pcm != null && pcm.length > 0 && curIdx != null) logSpeed(job, pieces.get(curIdx).text.length());
                logPiece(curIdx, pieces, job, pcm);
                if (pcm == null || pcm.length == 0) {
                    if (curIdx != null) pieceEnd[curIdx] = playheadEnd;
                    continue;
                }

                // Volume of this piece's language: 50 = normal, 100 = double. Nothing is changed at 50.
                try {
                    if (curIdx != null) Audio.applyGain(pcm, Prefs.volume(this, pieces.get(curIdx).lang) / 50f);
                } catch (Throwable ignored) { }

                // Do not run far ahead of playback (very long texts must not fill memory).
                double ahead = fedSec - (System.nanoTime() - t0) / 1e9;
                while (ahead > MAX_AHEAD_SEC && !stopped()) {
                    try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                    ahead = fedSec - (System.nanoTime() - t0) / 1e9;
                }
                if (stopped()) { aborted = true; break; }

                // A very short first sound (a letter name, one word) can be lost while the player wakes up: a little silence first.
                if (firstFedNs == 0 && bellSec == 0 && pcm.length / 2.0 / Audio.OUT_RATE < SHORT_FIRST_SEC) {
                    byte[] lead = new byte[(int) (LEAD_IN_SEC * Audio.OUT_RATE) * 2];
                    if (feed(callback, lead)) fedSec += LEAD_IN_SEC;
                }
                // The player ran dry: the sound already given to it ended before this piece was ready. This is the silence in the
                // middle of a long text; the time line of the piece says which part of the pipeline was late.
                if (firstFedNs != 0 && playheadEnd > 0) {
                    long dry = (ResumeStore.now() - playheadEnd) / 1000000L;
                    if (dry >= 150) {
                        DebugLog.add("GAP: about " + dry + " ms of silence before piece " + (curIdx != null ? curIdx + 1 : 0) + " of " + pieces.size()
                                + " (engine=" + job.engine + ") | " + job.timing());
                        if (curIdx != null) {
                            long n = System.nanoTime();
                            DebugLog.add("GAP CAUSE: " + gapCause(dry, ago(n, job.tConvEnd), ago(n, job.tSubmit),
                                    span(job.tSubmit, job.tCall), span(job.tCall, job.tEngDone), span(job.tEngDone, job.tConvEnd))
                                    + " | " + describe(pieces.get(curIdx).text));
                        }
                    }
                }
                // Play time is counted from the moment the sound is HANDED to the player, never from the moment feed() returns:
                // the system keeps feed() blocked until only about 0.5 s of sound is left to play, so counting from the return
                // added about the length of one piece, and the text was reported as finished seconds after the sound ended.
                // The dial pad tone of this digit, then the digit itself.
                char key = curIdx != null ? pieces.get(curIdx).key : 0;
                if (key != 0) {
                    byte[] tn = DialPadSounds.pcm(this, key);
                    if (tn != null) {
                        long toneAt = ResumeStore.now();
                        if (!feed(callback, tn)) { waitForStop(400); aborted = true; break; }
                        double sec = tn.length / 2.0 / Audio.OUT_RATE;
                        fedSec += sec;
                        playheadEnd = Math.max(toneAt, playheadEnd) + (long) (sec * 1e9);
                    }
                }
                long fedAt = ResumeStore.now();
                if (!feed(callback, pcm)) {
                    // When the screen reader cuts the speech (a touch), the player refuses the sound a moment BEFORE
                    // onStop() arrives. Wait a little: if a stop comes it is a normal stop, not a buffer error.
                    int pn = curIdx != null ? (curIdx + 1) : 0;
                    if (waitForStop(400)) {
                        DebugLog.add("stopped by the screen reader while piece " + pn + " of " + pieces.size()
                                + " was being given (normal stop, not an error)");
                    } else {
                        DebugLog.add("buffer error: the player refused the sound of piece " + pn + " of " + pieces.size());
                    }
                    aborted = true;
                    break;
                }
                if (firstFedNs == 0) firstFedNs = ResumeStore.now();
                if (!latencyLogged) {
                    latencyLogged = true;
                    logLatency(reqNo, tReq, idleMs, stopMs, tPrepEnd, tAwaitStart, bellSec > 0, curIdx, pieces, job);
                }
                fedSec += pcm.length / 2.0 / Audio.OUT_RATE;
                if (curIdx != null) {
                    pieceStart[curIdx] = Math.max(fedAt, playheadEnd);
                    playheadEnd = pieceStart[curIdx] + (long) (pcm.length / 2.0 / Audio.OUT_RATE * 1e9);
                    pieceEnd[curIdx] = playheadEnd;
                }
            }
        } finally {
            boolean pending = !queue.isEmpty();
            for (EngineHub.Job j : queue) j.cancel();
            if (aborted || stopped() || pending) hub.stopAll();
        }
        // "Continue reading": the call is kept open until the audio is nearly finished. While it is open, the system tells
        // this service the moment the screen reader cuts the speech (onStop), so the place is known exactly. If it returned
        // at once, a later cut could not be seen. The last 0.7 s are not held, so the next text can be prepared in time.
        if (resumeKey != null && !aborted && !stopped() && playheadEnd > 0) {
            long holdUntil = playheadEnd - TAIL_HOLD_NS;
            while (!stopped() && ResumeStore.now() < holdUntil) {
                try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        if (resumeKey != null) {
            try {
                boolean interrupted = aborted || stopped();
                long stopN = interrupted ? (stopNanos != 0 ? stopNanos : ResumeStore.now()) : 0;
                if (interrupted || playheadEnd > ResumeStore.now()) {
                    // every touch is counted (also a quick one, before anything was heard), so Auto start works with fast swipes
                    ResumeStore.save(resumeKey, pieces.size(), pieceEnd, pieceStart, stopN, resumeWindowMs, resumeTouches, startIdx, baseFrac);
                }
            } catch (Throwable ignored) { }
        }
        if (!aborted && !stopped()) callback.done();
    }

    /** Phone number grouping and language routing of one stretch of text; the runs are added to "runs". */
    private void addRuns(List<ScriptRouter.Run> runs, String text, boolean urOn, boolean arOn, String force,
                         ScriptRouter.Extra extra, Lang numLang, Lang emojiLang) {
        String segText = text;
        Lang phoneLang = null;
        boolean marked = false;
        try {
            if (Prefs.phoneOn(this)) {
                Lang pl = Lang.byCodeAny(Prefs.phoneLang(this));
                if (pl != null && Prefs.langActive(this, pl) && !Prefs.engine(this, pl).isEmpty()) phoneLang = pl;
                else DebugLog.add("phone numbers: the chosen language has no engine, they are read by the language of the text");
                String grouped = PhoneNumbers.group(text, Prefs.phoneGroup(this), phoneLang != null, phoneLang != null);
                if (grouped != null && !grouped.equals(text)) {
                    segText = grouped;
                    marked = phoneLang != null;
                    DebugLog.add("phone numbers are read " + Prefs.phoneGroup(this) + " digit(s) at a time"
                            + (phoneLang != null ? " in " + phoneLang.name : ""));
                }
            }
        } catch (Throwable ignored) { segText = text; phoneLang = null; marked = false; }

        if (marked) {
            int pos = 0;
            while (pos < segText.length()) {
                int st = segText.indexOf(PhoneNumbers.MARK_START, pos);
                if (st < 0) st = segText.length();
                if (st > pos) runs.addAll(ScriptRouter.segment(segText.substring(pos, st), urOn, arOn, force, extra, numLang, emojiLang));
                if (st >= segText.length()) break;
                int en = segText.indexOf(PhoneNumbers.MARK_END, st);
                if (en < 0) en = segText.length();
                String ph = segText.substring(st + 1, en);
                if (!ph.isEmpty()) runs.add(new ScriptRouter.Run(ph, phoneLang));
                pos = en + 1;
            }
        } else {
            runs.addAll(ScriptRouter.segment(segText, urOn, arOn, force, extra, numLang, emojiLang));
        }
    }

    /**
     * The extra languages that are ticked and have an engine. Scripts with their own letters (Bengali, Tamil, Russian ...)
     * are used automatically. German, French, Spanish, Portuguese, Italian, Turkish (Latin letters) and Persian (Arabic
     * letters) share their letters with English / Urdu / Arabic, so they are used only when the screen reader asks for that language.
     */
    private ScriptRouter.Extra buildExtra(String requestLang) {
        ScriptRouter.Extra x = new ScriptRouter.Extra();
        try {
            for (Lang l : Lang.EXTRA) {
                if (!Prefs.langActive(this, l)) continue;
                switch (l.code) {
                    case "ru": x.ru = l; break;
                    case "uk": x.uk = l; break;
                    case "ko": x.ko = l; break;
                    case "bn": x.bn = l; break;
                    case "pa": x.pa = l; break;
                    case "gu": x.gu = l; break;
                    case "ta": x.ta = l; break;
                    case "te": x.te = l; break;
                    case "kn": x.kn = l; break;
                    case "ml": x.ml = l; break;
                    default: break;
                }
            }
            Lang asked = Lang.extraFromAndroid(requestLang);
            if (asked != null && Prefs.langActive(this, asked)) {
                switch (asked.code) {
                    case "fa": x.persian = asked; break;
                    case "de": case "fr": case "es": case "pt": case "it": case "tr": x.latin = asked; break;
                    case "uk": x.uaRequested = true; break;
                    default: break;
                }
            }
        } catch (Throwable ignored) { }
        return x;
    }

    /** One log line per spoken piece: which engine, the sample rate it wrote, how long the sound is, and any error. */
    private void logPiece(Integer idx, List<Piece> pieces, EngineHub.Job job, byte[] pcm) {
        try {
            if (!DebugLog.isEnabled()) return;
            int n = idx != null ? idx + 1 : 0;
            String head = "piece " + n + "/" + pieces.size() + " " + (idx != null ? pieces.get(idx).lang.name : "?")
                    + " engine=" + (job.engine.isEmpty() ? "(none)" : job.engine)
                    + " voice=" + (job.voice.isEmpty() ? "(engine default)" : job.voice);
            if (pcm == null) {
                DebugLog.add(head + " ERROR: " + (job.problem.isEmpty() ? "no sound" : job.problem));
            } else if (pcm.length == 0) {
                DebugLog.add(head + " silent (nothing to play), engine rate " + job.srcRate + " Hz | " + job.timing());
            } else {
                DebugLog.add(String.format(Locale.US, "%s engine rate %d Hz (%d-bit) -> %d Hz, %.2f s | %s",
                        head, job.srcRate, job.srcBits, Audio.OUT_RATE, pcm.length / 2.0 / Audio.OUT_RATE, job.timing()));
            }
        } catch (Throwable ignored) { }
    }

    /** True if the engine of a piece with its own profile already has as many unfinished pieces as its profile allows. */
    private boolean engineSaturated(ArrayDeque<EngineHub.Job> queue, Lang lang) {
        try {
            String pkg = Prefs.engine(this, lang);
            EngineProfile prof = EngineProfile.forPackage(pkg);
            if (prof == EngineProfile.DEFAULT) return false;
            int open = 0;
            for (EngineHub.Job j : queue) if (!j.isDone() && pkg.equals(j.engine)) open++;
            return open >= prof.lookahead;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** The time the player needs to fill its first buffer: it starts to play only after the first buffer was written. */
    private static int playerBufferMs() {
        int b = playerBufMs;
        if (b >= 0) return b;
        try {
            int min = AudioTrack.getMinBufferSize(Audio.OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            b = (int) (Math.max(min, 8192) * 1000L / (Audio.OUT_RATE * 2L));
        } catch (Throwable t) {
            b = 85;
        }
        playerBufMs = b;
        return b;
    }

    /**
     * ONE line per text: where the time went between "the screen reader gave this text" and "the first sound was handed to the player".
     * prepare = symbols, language routing, cutting into pieces (service thread); then the time line of the first piece (EngineHub.Job.timing());
     * held = the piece was ready, but the service thread was still busy with something else; finish = gain, lead-in and writing to the player.
     * "Hand-over" is the last moment this app can see; the player adds about its buffer before the sound is heard.
     */
    private void logLatency(int reqNo, long tReq, long idleMs, long stopMs, long tPrepEnd, long tAwaitStart, boolean bell,
                            Integer idx, List<Piece> pieces, EngineHub.Job job) {
        try {
            if (!DebugLog.isEnabled()) return;
            long now = System.nanoTime();
            long held = job.tConvEnd != 0 && tAwaitStart > job.tConvEnd ? (tAwaitStart - job.tConvEnd) / 1000000L : 0;
            long awaited = (now - Math.max(tAwaitStart, job.tConvEnd)) / 1000000L;
            String lang = idx != null && idx < pieces.size() ? pieces.get(idx).lang.name : "?";
            DebugLog.add(String.format(Locale.US,
                    "latency #%d %s engine=%s: first sound handed to the player %d ms after the text arrived "
                            + "[prepare %d ms | piece %d: %s | held by the service %d ms | finish %d ms]%s, the player adds about %d ms before it is heard; "
                            + "idle before this text %d ms, since the last stop %d ms",
                    reqNo, lang, job.engine.isEmpty() ? "(none)" : job.engine, (now - tReq) / 1000000L,
                    (tPrepEnd - tReq) / 1000000L, idx != null ? idx + 1 : 0, job.timing(), held, awaited,
                    bell ? " (a bell was played first)" : "", playerBufferMs(), idleMs, stopMs).replace("-1 ms", "n/a"));
        } catch (Throwable ignored) { }
    }

    /**
     * The unfinished pieces of the OTHER one of Urdu / Arabic on the same engine app (only when "Safe Urdu / Arabic switching"
     * is on and both use one engine app; otherwise empty, and nothing ever waits).
     */
    private List<EngineHub.Job> otherLanguageJobs(ArrayDeque<EngineHub.Job> queue, ArrayDeque<Integer> idxQueue,
                                                  List<Piece> pieces, Lang lang) {
        List<EngineHub.Job> out = new ArrayList<>();
        try {
            if (!hub.sharedUrAr(lang)) return out;
            Lang other = lang == Lang.UR ? Lang.AR : Lang.UR;
            String pkg = Prefs.engine(this, lang);
            java.util.Iterator<EngineHub.Job> ji = queue.iterator();
            java.util.Iterator<Integer> ii = idxQueue.iterator();
            while (ji.hasNext() && ii.hasNext()) {
                EngineHub.Job j = ji.next();
                Integer idx = ii.next();
                if (j.isDone() || idx == null) continue;
                if (pkg.equals(j.engine) && pieces.get(idx).lang == other) out.add(j);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** Waits up to maxMs for the stop request of the screen reader; true if it came. */
    private boolean waitForStop(long maxMs) {
        long end = System.currentTimeMillis() + maxMs;
        while (!stopped() && System.currentTimeMillis() < end) {
            try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return stopped();
    }

    private boolean lockedScreen() {
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        return km != null && km.isKeyguardLocked();
    }

    /** When the sound given to the player so far will have ended (System.nanoTime). */
    private static volatile long soundEndNs = System.nanoTime() - 60000000000L;

    /** True if Bluetooth is connected and has been quiet long enough to have gone to sleep. */
    private boolean bluetoothAsleep() {
        if (System.nanoTime() - soundEndNs < 1500000000L) return false;
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = d.getType();   // 7 SCO, 8 A2DP, 23 hearing aid, 26 BLE headset, 27 BLE speaker
            if (type == 7 || type == 8 || type == 23 || type == 26 || type == 27) return true;
        }
        return false;
    }

    /** 0.3 s of sound too faint to hear: pure silence does not wake every headset. */
    private static byte[] wakeSound() {
        byte[] b = new byte[Audio.OUT_RATE * 3 / 10 * 2];
        for (int i = 0; i < b.length; i += 4) b[i] = 2;
        return b;
    }

    private static boolean feed(SynthesisCallback cb, byte[] pcm) {
        soundEndNs = Math.max(System.nanoTime(), soundEndNs) + pcm.length / 2 * 1000000000L / Audio.OUT_RATE;
        int max = Math.max(1024, cb.getMaxBufferSize());
        int off = 0;
        while (off < pcm.length) {
            int n = Math.min(max, pcm.length - off);
            if (cb.audioAvailable(pcm, off, n) != TextToSpeech.SUCCESS) return false;
            off += n;
        }
        return true;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static boolean hasEmoji(String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int len = Character.charCount(cp);
            if (ScriptRouter.isRealEmoji(cp)) return true;
            if (ScriptRouter.isTextSymbol(cp) && i + len < s.length() && s.codePointAt(i + len) == 0xFE0F) return true;
            i += len;
        }
        return false;
    }

    private static boolean hasContent(String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    /** Where to cut `rest` so that the first part is at most `max` characters: sentence end, else clause end, else a space. */
    private static int cutPoint(String rest, int max) {
        int cut = -1;
        for (int i = max - 1; i >= max / 3; i--) {
            char c = rest.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '\n' || c == '\u06D4' || c == '\u061F'
                    || c == '\u0964' || c == '\u0965' || c == '\u3002' || c == '\uFF01' || c == '\uFF1F') {
                cut = i + 1;
                break;
            }
        }
        if (cut < 0) {
            for (int i = max - 1; i >= max / 3; i--) {
                char c = rest.charAt(i);
                if (c == ',' || c == ';' || c == ':' || c == '\u060C' || c == '\u061B'
                        || c == '\uFF0C' || c == '\u3001' || c == '\uFF1B') {
                    cut = i + 1;
                    break;
                }
            }
        }
        if (cut < 0) {
            for (int i = max - 1; i >= max / 3; i--) {
                if (Character.isWhitespace(rest.charAt(i))) { cut = i + 1; break; }
            }
        }
        if (cut < 0) cut = max;
        // never split a surrogate pair
        if (cut < rest.length() && Character.isLowSurrogate(rest.charAt(cut))) cut++;
        return cut;
    }

    /** Like chunk(), but the first piece is at most FIRST_CHUNK and the second at most SECOND_CHUNK characters. */
    static List<String> chunkFirst(String s) {
        List<String> out = new ArrayList<>();
        String rest = s;
        int[] limits = {FIRST_CHUNK, SECOND_CHUNK};
        for (int k = 0; k < limits.length && rest.length() > limits[k] + TINY_TAIL; k++) {
            int cut = cutPoint(rest, limits[k]);
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut);
        }
        out.addAll(chunk(rest));
        return out;
    }

    private static long span(long from, long to) { return from == 0 || to == 0 ? 0 : Math.max(0, (to - from) / 1000000L); }

    private static long ago(long now, long then) { return then == 0 ? 0 : Math.max(0, (now - then) / 1000000L); }

    /** For the log: how long the piece is and how many marks / symbols it has (the text itself is not written here). */
    static String describe(String s) {
        int marks = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            int t = Character.getType(cp);
            if (!Character.isLetterOrDigit(cp) && !Character.isWhitespace(cp) && t != Character.NON_SPACING_MARK
                    && t != Character.COMBINING_SPACING_MARK) marks++;
        }
        return s.length() + " characters, " + marks + " marks/symbols";
    }

    /** Who made the player wait: the TTS engine or the Switcher. All values are in ms. */
    static String gapCause(long dry, long readyAgo, long submitAgo, long handOver, long engine, long convert) {
        if (readyAgo >= dry + 50) return "SWITCHER (the sound was ready but was given to the player late)";
        long late = Math.max(0, dry - submitAgo);      // the piece was given out only after the silence began
        long max = Math.max(late, Math.max(handOver, Math.max(engine, convert)));
        if (max == engine) return "TTS ENGINE (slow to make the sound: " + engine + " ms)";
        if (max == handOver) return "TTS ENGINE START / HAND-OVER (engine or voice loading, or waiting for its turn: " + handOver + " ms)";
        if (max == convert) return "SWITCHER (preparing the engine's sound took " + convert + " ms)";
        return "SWITCHER (the piece was sent to the engine " + late + " ms after the silence began; see any FAIL or STUCK line above)";
    }

    /** Cuts a piece into parts of at most max characters; nothing is removed, the order stays. */
    static List<String> split(String s, int max) {
        List<String> out = new ArrayList<>();
        while (s.length() > max + TINY_TAIL) {
            int cut = cutPoint(s, max);
            out.add(s.substring(0, cut));
            s = s.substring(cut);
        }
        if (!s.isEmpty()) out.add(s);
        // A part with no letter or digit (only emoji / symbols) would not be spoken alone: it stays with its neighbour.
        for (int i = out.size() - 1; i >= 0 && out.size() > 1; i--) {
            if (hasContent(out.get(i))) continue;
            int to = i > 0 ? i - 1 : 0;
            out.set(to, out.get(to) + out.remove(to + 1));
        }
        return out;
    }

    /** Splits long text at sentence/clause ends so the first words are spoken sooner. */
    static List<String> chunk(String s) {
        List<String> out = new ArrayList<>();
        String rest = s;
        while (rest.length() > MAX_CHUNK) {
            int cut = cutPoint(rest, MAX_CHUNK);
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut);
        }
        if (!rest.isEmpty()) {
            // A very short leftover is joined to the piece before it (same language), so no tiny piece is sent to an
            // engine on its own: tiny pieces are the ones whose first and last letters get clipped.
            int n = out.size();
            if (n > 0 && rest.length() < TINY_TAIL && out.get(n - 1).length() + rest.length() <= MAX_CHUNK + TINY_TAIL) {
                out.set(n - 1, out.get(n - 1) + rest);
            } else {
                out.add(rest);
            }
        }
        return out;
    }
}
