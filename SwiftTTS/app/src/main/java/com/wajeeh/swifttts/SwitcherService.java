package com.wajeeh.swifttts;

import android.media.AudioFormat;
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
    private static final int LOOKAHEAD_MAX = 12;       // ...never more pieces than this in flight
    private static final int LOOKAHEAD_CHARS = 700;    // ...but while fewer characters than this are in flight, more pieces are started
                                                       // (a text mixing Urdu and English words makes many tiny pieces; 5 of them are only
                                                       // a second or two of sound, and every piece has a fixed cost in the engine)
    private static final long GAP_LOG_MS = 150;        // a silence longer than this between two sounds is written to the log
    private static final int FIRST_CHUNK = 100;  // the first piece of a text is short, so the first words are heard sooner
    private static final int SECOND_CHUNK = 200; // the second piece is medium; the rest are MAX_CHUNK
    private static final int MAX_CHUNK = 320;    // characters per piece
    private static final int TINY_TAIL = 60;     // a leftover shorter than this is joined to the piece before it
    private static final double MAX_AHEAD_SEC = 25.0;
    private static final long TAIL_HOLD_NS = 700000000L;       // the service call stays open until 0.7 s before the audio ends (so a stop is seen)
    private static final double LEAD_IN_SEC = 0.05;            // silence before a very short first sound (it is not lost when the player wakes up)
    private static final double SHORT_FIRST_SEC = 1.2;

    private EngineHub hub;
    // A stop is counted, not remembered as a flag: a request is "stopped" when the counter changed since the request began.
    // A flag that every new request reset could be wiped by a stop that belonged to the request before (rapid requests).
    private final java.util.concurrent.atomic.AtomicInteger stopCount = new java.util.concurrent.atomic.AtomicInteger();
    private volatile int stopBase;
    private volatile long stopNanos;
    private volatile String curLang = "eng";
    private volatile String curCountry = "USA";
    // When the sound already given to the player will have finished playing (System.nanoTime, 0 = nothing is playing).
    // If the next sound is handed over AFTER this moment, the listener heard a silence: that is logged with its cause.
    private volatile long audioEndNs;
    private volatile PowerManager.WakeLock wake;

    boolean isStopRequested() { return stopped(); }

    private boolean stopped() { return stopCount.get() != stopBase; }

    @Override
    public void onCreate() {
        super.onCreate();
        try { DebugLog.setEnabled(Prefs.logsEnabled(this)); } catch (Throwable ignored) { }
        hub = new EngineHub(getApplicationContext());
        hub.prewarm();
        final java.io.File rulesDir = getFilesDir();
        new Thread(new Runnable() {
            @Override public void run() { try { WordRules.load(rulesDir); } catch (Throwable ignored) { } }
        }, "sw-rules").start();
        DebugLog.add("Swift TTS service created");
        CallVolumeWatcher.start(this);
        if (Prefs.keepAlive(this)) KeepAliveService.start(this);
    }

    @Override
    public void onDestroy() {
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
        stopNanos = ResumeStore.now();
        audioEndNs = 0;
        stopCount.incrementAndGet();
    }

    /** Re-arms the wake lock (it was released after 5 minutes, in the middle of a long text, and the CPU could sleep). */
    private void renewWake() {
        try {
            PowerManager.WakeLock w = wake;
            if (w != null) w.acquire(2 * 60 * 1000L);
        } catch (Throwable ignored) { }
    }

    /**
     * Called just before a sound of durSec seconds is given to the player. Returns how many ms the player had nothing to play
     * (0 = the sound came in time). The player holds only a fraction of a second, so this is the silence the listener hears.
     */
    private long noteHandOver(double durSec) {
        long now = System.nanoTime();
        long end = audioEndNs;
        long gapMs = 0;
        if (end != 0 && now > end) {
            gapMs = (now - end) / 1000000L;
            if (gapMs > 60000L) gapMs = 0;      // a long pause between two readings is not a stall
        }
        audioEndNs = Math.max(now, end) + (long) (durSec * 1e9);
        return gapMs;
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
        Piece(Lang lang, String text) { this.lang = lang; this.text = text; }
    }

    @Override
    protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        PowerManager.WakeLock wl = null;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SwiftTTS:speak");
                wl.setReferenceCounted(false);
                wl.acquire(2 * 60 * 1000L);     // renewed after every piece (renewWake), so a long text never loses it
            }
        } catch (Throwable t) {
            wl = null;
        }
        wake = wl;
        try {
            synthesize(request, callback);
        } catch (RuntimeException e) {
            // Whatever goes wrong inside one request must not take the reading down with it.
            DebugLog.add("request failed: " + e);
            try { callback.done(); } catch (Throwable ignored) { }
        } finally {
            wake = null;
            if (wl != null) {
                try { if (wl.isHeld()) wl.release(); } catch (Throwable ignored) { }
            }
        }
    }

    private void synthesize(SynthesisRequest request, SynthesisCallback callback) {
        final long tReq = System.nanoTime();   // this request began (for the log of silences between two texts)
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
        // The symbols are dealt with FIRST, before the text is cut into pieces: decoration, invisible characters and long rows of marks
        // are removed (at every level), so a text with symbols stays in a few pieces and no engine stalls on them.
        final int symLevel = Prefs.symbolLevel(this);   // "Punctuation and Symbols" (0 = the engine decides)
        final boolean tinyText = text.trim().length() <= 6;
        text = normalizeBreaks(Symbols.sanitize(text, symLevel));
        if (text.isEmpty()) { callback.done(); return; }

        float reqRate = request.getSpeechRate() / 100f;
        // Pitch is taken only from the pitch slider of each language. The screen reader's own pitch request is ignored,
        // so the voice never goes slightly up or down by itself.

        try { hub.warmMissing(); } catch (Throwable ignored) { }

        boolean urOn = !Prefs.engine(this, Lang.UR).isEmpty();
        boolean arOn = !Prefs.engine(this, Lang.AR).isEmpty();

        String force = Prefs.urArFix(this) ? Prefs.urArMode(this) : null;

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

        List<ScriptRouter.Run> runs = new ArrayList<>();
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

        List<Piece> pieces = new ArrayList<>();
        boolean firstRun = true;
        for (ScriptRouter.Run run : runs) {
            // Only the beginning of the text is cut short (100, then 200 characters): the engine finishes the first piece
            // sooner, so speech starts sooner. The rest of the text keeps the normal piece length.
            List<String> chunks = firstRun ? chunkFirst(run.text) : chunk(run.text);
            for (String chunk : chunks) {
                // the symbols are changed after the text was cut into pieces (the cut uses the punctuation) and in the
                // language of the voice that reads the piece (so the voice does not change for a symbol)
                String ct = symLevel > 0 ? Symbols.apply(chunk, symLevel, run.lang) : chunk;
                // a single symbol (word by word navigation onto "," or "@") is still spoken, unless the level is None
                if (tinyText && symLevel != Symbols.NONE && !hasContent(ct) && chunk.trim().length() > 0) ct = chunk;
                if (hasContent(ct) || (emojiLang != null && hasEmoji(ct)) || (tinyText && symLevel != Symbols.NONE && ct.trim().length() > 0)) {
                    pieces.add(new Piece(run.lang, ct));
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
                noteHandOver(bp.length / 2.0 / Audio.OUT_RATE);
                if (!feed(callback, bp)) { audioEndNs = 0; return; }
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
                        pieces.set(startIdx, new Piece(p0.lang, p0.text.substring(c.ch)));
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
        double fedSec = bellSec;
        boolean aborted = false;
        try {
            while (!stopped() && (next < pieces.size() || !queue.isEmpty())) {
                renewWake();
                while (next < pieces.size() && queue.size() < LOOKAHEAD_MAX
                        && (queue.size() < LOOKAHEAD || queuedChars(queue) < LOOKAHEAD_CHARS)) {
                    // One engine used for two languages (for example Urdu and Arabic voices of the same TTS app) may keep only one
                    // "current voice" for all its users. A piece of another language waits until the engine has finished the
                    // pieces already given to it, so no piece is ever spoken with the voice of the other language.
                    if (!queue.isEmpty() && sharedEngineBusy(queue, idxQueue, pieces, pieces.get(next).lang)) break;
                    int pi = next++;
                    queue.add(submitPiece(pieces.get(pi), reqRate));
                    idxQueue.add(pi);
                }
                EngineHub.Job job = queue.poll();
                Integer curIdx = idxQueue.poll();
                if (job == null) break;
                long awaitStartNs = System.nanoTime();
                byte[] pcm = job.await(this);
                if (stopped()) { aborted = true; break; }
                logPiece(curIdx, pieces, job, pcm);
                if (pcm == null && curIdx != null && job.retryable) {
                    // The piece failed (the engine died, hung, or refused it). It is NOT dropped silently and the reading does not
                    // stop: the engine instance has been replaced in the background, and the same piece is given once more.
                    DebugLog.add("RETRY piece " + (curIdx + 1) + "/" + pieces.size() + " after: "
                            + (job.problem.isEmpty() ? "no sound" : job.problem));
                    EngineHub.Job again = submitPiece(pieces.get(curIdx), reqRate);
                    byte[] pcm2 = again.await(this);
                    if (stopped()) { aborted = true; break; }
                    logPiece(curIdx, pieces, again, pcm2);
                    if (pcm2 != null) { pcm = pcm2; job = again; }
                    else DebugLog.add("piece " + (curIdx + 1) + "/" + pieces.size() + " given up after a second failure (the reading goes on)");
                }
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
                long gapMs = 0;
                if (firstFedNs == 0 && bellSec == 0 && pcm.length / 2.0 / Audio.OUT_RATE < SHORT_FIRST_SEC) {
                    byte[] lead = new byte[(int) (LEAD_IN_SEC * Audio.OUT_RATE) * 2];
                    gapMs = noteHandOver(LEAD_IN_SEC);
                    if (feed(callback, lead)) fedSec += LEAD_IN_SEC;
                }
                double pcmSec = pcm.length / 2.0 / Audio.OUT_RATE;
                gapMs = Math.max(gapMs, noteHandOver(pcmSec));
                if (gapMs >= GAP_LOG_MS) logGap(gapMs, curIdx, pieces, job, awaitStartNs, firstFedNs == 0, tReq);
                if (!feed(callback, pcm)) {
                    audioEndNs = 0;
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
                fedSec += pcm.length / 2.0 / Audio.OUT_RATE;
                if (curIdx != null) {
                    long fedAt = ResumeStore.now();
                    pieceStart[curIdx] = Math.max(fedAt, playheadEnd);
                    playheadEnd = pieceStart[curIdx] + (long) (pcm.length / 2.0 / Audio.OUT_RATE * 1e9);
                    pieceEnd[curIdx] = playheadEnd;
                }
            }
        } finally {
            boolean pending = !queue.isEmpty();
            for (EngineHub.Job j : queue) j.cancel();
            if (aborted || stopped() || pending) { audioEndNs = 0; hub.stopAll(); }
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

    private EngineHub.Job submitPiece(Piece p, float reqRate) {
        float rate = clamp(Prefs.rate(this, p.lang) / 100f * reqRate * Prefs.SPEED_BOOST, 0.25f, 6f);
        float pitch = clamp(Prefs.pitchFactor(Prefs.pitch(this, p.lang)), 0.25f, 3f);
        return hub.submit(p.lang, p.text, rate, pitch);
    }

    private static int queuedChars(ArrayDeque<EngineHub.Job> queue) {
        int n = 0;
        for (EngineHub.Job j : queue) n += j.chars;
        return n;
    }

    private static long ms(long fromNs, long toNs) {
        return (fromNs == 0 || toNs == 0 || toNs < fromNs) ? -1 : (toNs - fromNs) / 1000000L;
    }

    /**
     * The listener heard a silence of gapMs before this piece. The line says WHY: how long the piece waited for the engine to
     * start it, how long the engine took, how long the conversion took, whether the engine ever sent onStart / onDone, and (for the
     * first piece of a text) how long the preparation of the text took. Search the log for "GAP".
     */
    private void logGap(long gapMs, Integer idx, List<Piece> pieces, EngineHub.Job job, long awaitStartNs, boolean firstOfText, long tReq) {
        try {
            if (!DebugLog.isEnabled()) return;
            long now = System.nanoTime();
            int n = idx != null ? idx + 1 : 0;
            StringBuilder sb = new StringBuilder();
            sb.append("GAP ").append(gapMs).append(" ms of silence before piece ").append(n).append('/').append(pieces.size());
            if (idx != null) sb.append(' ').append(pieces.get(idx).lang.name);
            sb.append(firstOfText ? " (FIRST piece of a text: the gap is between two texts)" : " (inside one text)");
            sb.append(" | engine=").append(job.engine.isEmpty() ? "(none)" : job.engine);
            sb.append(" | waited in queue ").append(ms(job.submitNs, job.startNs)).append(" ms for onStart");
            if (job.startNs == 0) sb.append(" (onStart NEVER came)");
            sb.append(", engine ").append(ms(job.startNs != 0 ? job.startNs : job.submitNs, job.doneNs)).append(" ms until onDone");
            sb.append(", conversion ").append(ms(job.doneNs, job.readyNs)).append(" ms");
            sb.append(", the reader waited ").append(ms(awaitStartNs, now)).append(" ms for it");
            if (firstOfText) sb.append(" | text preparation + first piece took ").append(ms(tReq, now)).append(" ms since the request began");
            DebugLog.add(sb.toString());
        } catch (Throwable ignored) { }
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
                DebugLog.add(head + " silent (nothing to play), engine rate " + job.srcRate + " Hz");
            } else {
                DebugLog.add(String.format(Locale.US, "%s engine rate %d Hz (%d-bit) -> %d Hz, %.2f s",
                        head, job.srcRate, job.srcBits, Audio.OUT_RATE, pcm.length / 2.0 / Audio.OUT_RATE));
            }
        } catch (Throwable ignored) { }
    }

    /**
     * True if the engine app of this Urdu / Arabic piece is still working on a piece of the OTHER one of the two
     * (only when both use the same engine app and "Safe Urdu / Arabic switching" is on). Nothing else ever waits.
     */
    private boolean sharedEngineBusy(ArrayDeque<EngineHub.Job> queue, ArrayDeque<Integer> idxQueue, List<Piece> pieces, Lang lang) {
        try {
            if (!hub.sharedUrAr(lang)) return false;
            Lang other = lang == Lang.UR ? Lang.AR : Lang.UR;
            String pkg = Prefs.engine(this, lang);
            java.util.Iterator<EngineHub.Job> ji = queue.iterator();
            java.util.Iterator<Integer> ii = idxQueue.iterator();
            while (ji.hasNext() && ii.hasNext()) {
                EngineHub.Job j = ji.next();
                Integer idx = ii.next();
                if (j.isDone() || idx == null) continue;
                if (pkg.equals(j.engine) && pieces.get(idx).lang == other) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** Waits up to maxMs for the stop request of the screen reader; true if it came. */
    private boolean waitForStop(long maxMs) {
        long end = System.currentTimeMillis() + maxMs;
        while (!stopped() && System.currentTimeMillis() < end) {
            try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return stopped();
    }

    private static boolean feed(SynthesisCallback cb, byte[] pcm) {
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
