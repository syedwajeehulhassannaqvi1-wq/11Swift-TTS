package android.speech.tts;
import java.util.*;
/** Stand-in engine: an instance can be disconnected or can refuse a number of calls. */
public class TextToSpeech {
    public static final int SUCCESS = 0, ERROR = -1, LANG_AVAILABLE = 0, ERROR_SYNTHESIS = -3, ERROR_SERVICE = -4,
            ERROR_OUTPUT = -5, ERROR_NETWORK = -6, ERROR_NETWORK_TIMEOUT = -7, ERROR_INVALID_REQUEST = -8, ERROR_NOT_INSTALLED_YET = -9;
    public interface OnInitListener { void onInit(int status); }
    public static final List<TextToSpeech> ALL = Collections.synchronizedList(new ArrayList<TextToSpeech>());
    public final String pkg;
    public volatile boolean disconnected, shut, mute, startOnly, partial, hang;
    public volatile int refuse, stops, renders;
    private volatile UtteranceProgressListener listener;
    public TextToSpeech(Object c, OnInitListener l, String pkg) { this.pkg = pkg; ALL.add(this); l.onInit(SUCCESS); }
    public int setOnUtteranceProgressListener(UtteranceProgressListener l) { listener = l; return SUCCESS; }
    public int synthesizeToFile(CharSequence t, android.os.Bundle b, java.io.File f, final String id) {
        if (disconnected || shut) return ERROR;
        if (refuse > 0) { refuse--; return ERROR; }
        renders++;
        while (hang) {      // the call itself does not return
            try { Thread.sleep(5); } catch (InterruptedException e) { return ERROR; }
        }
        if (partial) {      // writes some sound and then stops
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(new byte[2000]); } catch (java.io.IOException e) { return ERROR; }
            return SUCCESS;
        }
        if (startOnly) { new Thread(() -> { listener.onStart(id); }).start(); return SUCCESS; }
        if (mute) return SUCCESS;      // accepts the text and never answers
        new Thread(() -> { try { Thread.sleep(5); } catch (InterruptedException e) { } listener.onStart(id); listener.onDone(id); }).start();
        return SUCCESS;
    }
    public int stop() { stops++; return SUCCESS; }
    public void shutdown() { shut = true; }
    public int setSpeechRate(float r) { return SUCCESS; }
    public int setPitch(float p) { return SUCCESS; }
    public int setLanguage(Locale l) { return SUCCESS; }
    public int setVoice(Voice v) { return SUCCESS; }
    public Set<Voice> getVoices() { return null; }
}
