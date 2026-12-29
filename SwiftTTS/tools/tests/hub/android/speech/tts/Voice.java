package android.speech.tts;
public class Voice {
    public static final int QUALITY_VERY_HIGH = 500, LATENCY_NORMAL = 300;
    private final String n; private final java.util.Locale l;
    public Voice(String n, java.util.Locale l, int q, int a, boolean net, java.util.Set<String> f) { this.n = n; this.l = l; }
    public String getName() { return n; }
    public java.util.Locale getLocale() { return l; }
}
