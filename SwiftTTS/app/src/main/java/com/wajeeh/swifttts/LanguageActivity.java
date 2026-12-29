package com.wajeeh.swifttts;

import android.app.Activity;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Own window for one language: TTS engine, voice, speed, pitch and the test button.
 * Opened from the Voices tab by tapping the language name. Back closes it.
 */
public class LanguageActivity extends Activity {

    private static final int RATE_MIN = 0;
    private static final int RATE_MAX = 100;
    private static final int RATE_STEP = 5;
    private static final int PITCH_MIN = 0;
    private static final int PITCH_MAX = 100;
    private static final int PITCH_STEP = 5;
    private static final int VOL_MIN = 0;
    private static final int VOL_MAX = 100;
    private static final int VOL_STEP = 5;

    interface EngineCb { void run(TextToSpeech t); }

    interface OnPick { void pick(int pos); }

    private static final class EngineItem {
        final String pkg;
        final String label;
        EngineItem(String pkg, String label) { this.pkg = pkg; this.label = label; }
    }

    private static final class Holder {
        TextToSpeech tts;
        int status = -99;
        final List<EngineCb> waiting = new ArrayList<>();
    }

    private final List<EngineItem> engines = new ArrayList<>();
    private final Map<String, Holder> holders = new HashMap<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private Lang lang;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Lang l = Lang.byCodeAny(getIntent() == null ? null : getIntent().getStringExtra("code"));
        if (l == null) { finish(); return; }
        lang = l;
        setTitle(l.name);
        loadEngines();

        ScrollView sv = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);
        setContentView(sv);

        if (engines.isEmpty()) {
            body("No other text-to-speech engine was found. Install one (for example Google "
                    + "Speech Services or Vocalizer) and open this screen again.");
        }
        buildLanguageDetails(l);
    }

    @Override
    protected void onDestroy() {
        for (Holder h : holders.values()) {
            try { if (h.tts != null) h.tts.shutdown(); } catch (Throwable ignored) { }
        }
        holders.clear();
        super.onDestroy();
    }

    // ---------------- engines ----------------

    private void loadEngines() {
        engines.clear();
        android.content.pm.PackageManager pm = getPackageManager();
        List<android.content.pm.ResolveInfo> list =
                pm.queryIntentServices(new android.content.Intent("android.intent.action.TTS_SERVICE"), 0);
        Map<String, Boolean> seen = new HashMap<>();
        for (android.content.pm.ResolveInfo ri : list) {
            if (ri.serviceInfo == null) continue;
            String pkg = ri.serviceInfo.packageName;
            if (pkg.equals(getPackageName()) || seen.containsKey(pkg)) continue;
            seen.put(pkg, true);
            CharSequence label = ri.loadLabel(pm);
            // Google's engine has a long system name; it is shown as "Google TTS"
            String shown = EngineProfile.GOOGLE_PKG.equals(pkg) ? "Google TTS" : label == null ? pkg : label.toString();
            engines.add(new EngineItem(pkg, shown));
        }
        Collections.sort(engines, new Comparator<EngineItem>() {
            @Override public int compare(EngineItem a, EngineItem b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
    }

    /** Is the engine of this holder still running? A dead engine gives no voice list at all (null). */
    private boolean alive(Holder h) {
        try {
            return h.tts != null && h.tts.getVoices() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Forgets the started engine of this package (and stops it), so the next use starts it again and shows its real state. */
    private void resetEngine(String pkg) {
        Holder h = holders.remove(pkg);
        if (h != null) {
            try { if (h.tts != null) h.tts.shutdown(); } catch (Throwable ignored) { }
        }
        try { EngineHub.refreshEngine(pkg); } catch (Throwable ignored) { }
    }

    private void withEngine(String pkg, EngineCb cb) {
        Holder h = holders.get(pkg);
        if (h != null && h.status == TextToSpeech.SUCCESS && !alive(h)) {
            // the engine was started before but has crashed or was stopped since: this holder is dead, make a new one
            resetEngine(pkg);
            h = null;
        }
        if (h == null) {
            final Holder nh = new Holder();
            final String p = pkg;
            holders.put(pkg, nh);
            nh.tts = new TextToSpeech(getApplicationContext(), new TextToSpeech.OnInitListener() {
                @Override public void onInit(int status) {
                    nh.status = status;
                    if (status != TextToSpeech.SUCCESS) holders.remove(p);
                    List<EngineCb> w = new ArrayList<>(nh.waiting);
                    nh.waiting.clear();
                    for (EngineCb c : w) c.run(status == TextToSpeech.SUCCESS ? nh.tts : null);
                }
            }, pkg);
            h = nh;
        }
        if (h.status == -99) h.waiting.add(cb);
        else cb.run(h.status == TextToSpeech.SUCCESS ? h.tts : null);
    }

    // ---------------- UI helpers ----------------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView body(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setPadding(0, dp(4), 0, dp(4));
        root.addView(tv);
        return tv;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        root.addView(b);
        return b;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private static final class PickListener implements AdapterView.OnItemSelectedListener {
        int last;
        final OnPick cb;
        PickListener(int last, OnPick cb) { this.last = last; this.cb = cb; }
        @Override public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
            if (pos == last) return;
            last = pos;
            if (cb != null) cb.pick(pos);
        }
        @Override public void onNothingSelected(AdapterView<?> parent) { }
    }

    private void fillSpinner(Spinner sp, String[] items, int sel, OnPick cb) {
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setOnItemSelectedListener(null);
        sp.setAdapter(ad);
        sp.setSelection(Math.max(0, Math.min(sel, items.length - 1)), false);
        sp.setOnItemSelectedListener(new PickListener(sel, cb));
    }

    private Spinner labeledSpinner(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setPadding(0, dp(8), 0, 0);
        root.addView(tv);
        Spinner sp = new Spinner(this);
        sp.setId(View.generateViewId());
        tv.setLabelFor(sp.getId());
        root.addView(sp);
        return sp;
    }

    // ---------------- language settings (moved here from the Voices tab, unchanged) ----------------

    private void buildLanguageDetails(final Lang l) {

        String[] engineLabels = new String[engines.size() + 1];
        engineLabels[0] = "Not set";
        int sel = 0;
        // An added language that never had an engine starts with Google TTS. A saved "Not set" is respected.
        if (Prefs.langShown(this, l) && !Prefs.engineSaved(this, l)) Prefs.useGoogleIfUnset(this, l);
        String saved = Prefs.engine(this, l);
        for (int i = 0; i < engines.size(); i++) {
            engineLabels[i + 1] = engines.get(i).label;
            if (engines.get(i).pkg.equals(saved)) sel = i + 1;
        }

        final Spinner engineSp = labeledSpinner(l.name + " engine");
        final Spinner voiceSp = labeledSpinner(l.name + " voice");
        final TextView voiceNote = body("");
        voiceNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);

        fillSpinner(engineSp, engineLabels, sel, new OnPick() {
            @Override public void pick(int pos) {
                String pkg = pos == 0 ? "" : engines.get(pos - 1).pkg;
                Prefs.setEngine(LanguageActivity.this, l, pkg);
                loadVoices(l, voiceSp, voiceNote, pkg, 0);
            }
        });
        loadVoices(l, voiceSp, voiceNote, saved.isEmpty() || sel == 0 ? "" : saved, 0);

        button("Refresh " + l.name + " voices", new View.OnClickListener() {
            @Override public void onClick(View v) {
                // Refresh really checks the engine again: the engine that was started before is thrown away and started again,
                // so an engine that crashed and was started again is shown as it is now.
                String pk = Prefs.engine(LanguageActivity.this, l);
                if (!pk.isEmpty()) resetEngine(pk);
                loadVoices(l, voiceSp, voiceNote, pk, 0);
            }
        });

        addRateSlider(l);

        addPitchSlider(l);

        addVolumeSlider(l);

        button("Test " + l.name, new View.OnClickListener() {
            @Override public void onClick(View v) { testLanguage(l); }
        });
    }

    /** Speed slider for one language: 0 to 100 percent in steps of 5. */
    private void addRateSlider(final Lang l) {
        final TextView label = new TextView(this);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        label.setPadding(0, dp(8), 0, 0);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(label);

        final SeekBar sb = new SeekBar(this);
        sb.setMax((RATE_MAX - RATE_MIN) / RATE_STEP);
        int cur = Math.max(RATE_MIN, Math.min(RATE_MAX, Prefs.rate(this, l)));
        sb.setProgress(Math.round((cur - RATE_MIN) / (float) RATE_STEP));
        applyRateText(l, sb, label, false);

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                Prefs.setRate(LanguageActivity.this, l, RATE_MIN + progress * RATE_STEP);
                applyRateText(l, s, label, !fromUser);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });

        // Screen reader swipe up/down moves exactly one step (5 percent).
        sb.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    sb.setProgress(sb.getProgress() + 1);
                    return true;
                }
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                    sb.setProgress(sb.getProgress() - 1);
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        sb.setPadding(sb.getPaddingLeft(), dp(8), sb.getPaddingRight(), dp(8));
        root.addView(sb);
    }

    /** Volume slider for one language: 0 to 100 in steps of 5. 50 = normal volume (100 percent), 100 = double (200 percent). */
    private void addVolumeSlider(final Lang l) {
        final TextView label = new TextView(this);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        label.setPadding(0, dp(8), 0, 0);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(label);

        final SeekBar sb = new SeekBar(this);
        sb.setMax((VOL_MAX - VOL_MIN) / VOL_STEP);
        int cur = Math.max(VOL_MIN, Math.min(VOL_MAX, Prefs.volume(this, l)));
        sb.setProgress(Math.round((cur - VOL_MIN) / (float) VOL_STEP));
        applyVolumeText(l, sb, label, false);

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                Prefs.setVolume(LanguageActivity.this, l, VOL_MIN + progress * VOL_STEP);
                applyVolumeText(l, s, label, !fromUser);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });

        // Screen reader swipe up/down moves exactly one step (5).
        sb.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    sb.setProgress(sb.getProgress() + 1);
                    return true;
                }
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                    sb.setProgress(sb.getProgress() - 1);
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        sb.setPadding(sb.getPaddingLeft(), dp(8), sb.getPaddingRight(), dp(8));
        root.addView(sb);
    }

    private void applyVolumeText(Lang l, SeekBar sb, TextView label, boolean announce) {
        int v = VOL_MIN + sb.getProgress() * VOL_STEP;
        label.setText(l.name + " volume: " + v + " (" + (v * 2) + " percent of normal)");
        if (Build.VERSION.SDK_INT >= 30) {
            sb.setContentDescription(l.name + " volume");
            sb.setStateDescription(v + ", " + (v * 2) + " percent of normal");
        } else {
            sb.setContentDescription(l.name + " volume, " + v + ", " + (v * 2) + " percent of normal");
            if (announce) sb.announceForAccessibility(v + "");
        }
    }

    /** Pitch slider for one language: 0 to 100 in steps of 5. 50 is the normal pitch of the engine. */
    private void addPitchSlider(final Lang l) {
        final TextView label = new TextView(this);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        label.setPadding(0, dp(8), 0, 0);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(label);

        final SeekBar sb = new SeekBar(this);
        sb.setMax((PITCH_MAX - PITCH_MIN) / PITCH_STEP);
        int cur = Math.max(PITCH_MIN, Math.min(PITCH_MAX, Prefs.pitch(this, l)));
        sb.setProgress(Math.round((cur - PITCH_MIN) / (float) PITCH_STEP));
        applyPitchText(l, sb, label, false);

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                Prefs.setPitch(LanguageActivity.this, l, PITCH_MIN + progress * PITCH_STEP);
                applyPitchText(l, s, label, !fromUser);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });

        // Screen reader swipe up/down moves exactly one step (5 percent).
        sb.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    sb.setProgress(sb.getProgress() + 1);
                    return true;
                }
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                    sb.setProgress(sb.getProgress() - 1);
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        sb.setPadding(sb.getPaddingLeft(), dp(8), sb.getPaddingRight(), dp(8));
        root.addView(sb);
    }

    private void applyPitchText(Lang l, SeekBar sb, TextView label, boolean announce) {
        int v = PITCH_MIN + sb.getProgress() * PITCH_STEP;
        label.setText(l.name + " pitch: " + v + (v == 50 ? " (normal)" : ""));
        if (Build.VERSION.SDK_INT >= 30) {
            sb.setContentDescription(l.name + " pitch");
            sb.setStateDescription(v + (v == 50 ? ", normal" : ""));
        } else {
            sb.setContentDescription(l.name + " pitch, " + v + (v == 50 ? ", normal" : ""));
            if (announce) sb.announceForAccessibility(v + (v == 50 ? ", normal" : ""));
        }
    }

    private void applyRateText(Lang l, SeekBar sb, TextView label, boolean announce) {
        int v = RATE_MIN + sb.getProgress() * RATE_STEP;
        label.setText(l.name + " speed: " + v + " percent");
        if (Build.VERSION.SDK_INT >= 30) {
            sb.setContentDescription(l.name + " speed");
            sb.setStateDescription(v + " percent");
        } else {
            sb.setContentDescription(l.name + " speed, " + v + " percent");
            if (announce) sb.announceForAccessibility(v + " percent");
        }
    }

    /** True if this voice belongs to the language (handles en, eng, zh-CN, hin-IND and so on). */
    private static boolean voiceMatches(Lang l, Voice v) {
        try {
            Locale loc = v.getLocale();
            String lang = loc == null ? "" : loc.getLanguage();
            if (lang != null && !lang.isEmpty()) return l.matches(lang);
            String n = v.getName();
            return n != null && l.matches(n);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Fills the voice list with the installed voices of this engine for this language only. */
    private void loadVoices(final Lang l, final Spinner sp, final TextView note, final String pkg, final int attempt) {
        if (pkg.isEmpty()) {
            fillSpinner(sp, new String[]{"Automatic"}, 0, null);
            sp.setEnabled(false);
            note.setText("Choose an engine first. Its " + l.name + " voices will then appear here.");
            return;
        }
        sp.setEnabled(true);
        if (attempt == 0) {
            fillSpinner(sp, new String[]{"Loading voices"}, 0, null);
            note.setText("Loading voices.");
        }
        withEngine(pkg, new EngineCb() {
            @Override public void run(TextToSpeech t) {
                if (isFinishing() || !pkg.equals(Prefs.engine(LanguageActivity.this, l))) return;
                final List<String> names = new ArrayList<>();
                final List<String> labels = new ArrayList<>();
                names.add("");
                labels.add("Automatic");
                int hidden = 0;
                if (t != null) {
                    try {
                        Set<Voice> all = t.getVoices();
                        if (all != null) {
                            List<Voice> list = new ArrayList<>();
                            for (Voice v : all) {
                                if (!voiceMatches(l, v)) continue;
                                Set<String> f = v.getFeatures();
                                boolean missing = f != null && f.contains("notInstalled");
                                if (missing) hidden++; else list.add(v);
                            }
                            Collections.sort(list, new Comparator<Voice>() {
                                @Override public int compare(Voice a, Voice b) {
                                    return a.getName().compareToIgnoreCase(b.getName());
                                }
                            });
                            for (Voice v : list) {
                                names.add(v.getName());
                                labels.add(v.getName() + ", " + v.getLocale().getDisplayName()
                                        + (v.isNetworkConnectionRequired() ? ", online" : ""));
                            }
                        }
                    } catch (Throwable ignored) {
                        names.clear();
                        names.add("");
                    }
                }
                if (t != null && names.size() == 1 && attempt < 2) {
                    // Some engines need a moment before they list their voices. If the engine does not answer at all, it is dead:
                    // the next try starts it again.
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (isFinishing()) return;
                            if (attempt >= 1) resetEngine(pkg);
                            loadVoices(l, sp, note, pkg, attempt + 1);
                        }
                    }, 1200);
                    return;
                }
                int sel = Math.max(0, names.indexOf(Prefs.voice(LanguageActivity.this, l)));
                fillSpinner(sp, labels.toArray(new String[0]), sel, new OnPick() {
                    @Override public void pick(int pos) {
                        Prefs.setVoice(LanguageActivity.this, l, names.get(pos));
                            }
                });
                int count = names.size() - 1;
                if (t == null) {
                    note.setText("The engine could not start.");
                    toast("The engine could not start.");
                } else if (count > 0) {
                    note.setText(count + " " + l.name + " voice" + (count == 1 ? "" : "s")
                            + " found in this engine.");
                } else if (hidden > 0) {
                    note.setText(hidden + " " + l.name + " voice" + (hidden == 1 ? " is" : "s are")
                            + " not downloaded yet. Download them in the engine's own settings; "
                            + "until then the engine's default voice is used.");
                } else {
                    note.setText("This engine does not list separate " + l.name
                            + " voices. It will use its default voice.");
                }
            }
        });
    }

    private void testLanguage(final Lang l) {
        final String pkg = Prefs.engine(this, l);
        if (pkg.isEmpty()) { toast("Choose an engine for " + l.name + " first."); return; }
        withEngine(pkg, new EngineCb() {
            @Override public void run(TextToSpeech t) {
                if (t == null) { toast("The engine could not start."); return; }
                try {
                    String vn = Prefs.voice(LanguageActivity.this, l);
                    boolean voiceSet = false;
                    if (!vn.isEmpty()) {
                        Set<Voice> all = t.getVoices();
                        if (all != null) {
                            for (Voice v : all) {
                                if (vn.equals(v.getName())) {
                                    voiceSet = t.setVoice(v) == TextToSpeech.SUCCESS;
                                    break;
                                }
                            }
                        }
                    }
                    if (!voiceSet) {
                        int r = t.setLanguage(l.locale);
                        if (r < TextToSpeech.LANG_AVAILABLE) {
                            toast(l.name + " is not available in this engine.");
                            return;
                        }
                    }
                    t.setSpeechRate(Math.max(0.25f, Prefs.rate(LanguageActivity.this, l) / 100f * Prefs.SPEED_BOOST));
                    t.setPitch(Prefs.pitchFactor(Prefs.pitch(LanguageActivity.this, l)));
                    int vol = Prefs.volume(LanguageActivity.this, l);
                    if (vol == 50) {
                        t.speak(l.sample, TextToSpeech.QUEUE_FLUSH, null, "test-" + l.code);
                    } else {
                        speakWithGain(t, l, vol / 50f);
                    }
                } catch (Throwable e) {
                    toast("Test failed: " + e);
                }
            }
        });
    }

    /**
     * Test at a volume other than normal: the engine writes the sentence to a file, the volume of this language is
     * applied (the same way as when Swift TTS reads), and it is played. At volume 50 the test is spoken
     * directly by the engine, exactly as before.
     */
    private void speakWithGain(final TextToSpeech t, final Lang l, final float gain) {
        final File out = new File(getCacheDir(), "test-" + l.code + ".wav");
        final String id = "testgain-" + System.nanoTime();
        try { out.delete(); } catch (Throwable ignored) { }
        t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) { }
            @Override public void onDone(String utteranceId) {
                if (id.equals(utteranceId)) playTest(out, gain);
            }
            @Override public void onError(String utteranceId) {
                if (id.equals(utteranceId)) runOnUiThread(new Runnable() {
                    @Override public void run() { toast("Test failed."); }
                });
            }
        });
        try {
            int r = t.synthesizeToFile(l.sample, null, out, id);
            if (r != TextToSpeech.SUCCESS) toast("Test failed.");
        } catch (Throwable e) {
            toast("Test failed: " + e);
        }
    }

    private void playTest(final File f, final float gain) {
        new Thread(new Runnable() {
            @Override public void run() {
                AudioTrack at = null;
                try {
                    byte[] pcm = Audio.wavToPcm(f, true);
                    if (pcm == null || pcm.length == 0) return;
                    Audio.applyGain(pcm, gain);
                    AudioAttributes attr = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
                    AudioFormat fmt = new AudioFormat.Builder()
                            .setSampleRate(Audio.OUT_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build();
                    int min = AudioTrack.getMinBufferSize(Audio.OUT_RATE, AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_16BIT);
                    at = new AudioTrack(attr, fmt, Math.max(min, pcm.length), AudioTrack.MODE_STATIC,
                            AudioManager.AUDIO_SESSION_ID_GENERATE);
                    at.write(pcm, 0, pcm.length);
                    at.play();
                    Thread.sleep(pcm.length / 2L * 1000L / Audio.OUT_RATE + 300L);
                } catch (Throwable ignored) {
                } finally {
                    try { if (at != null) at.release(); } catch (Throwable ignored) { }
                    try { f.delete(); } catch (Throwable ignored) { }
                }
            }
        }, "sw-test-play").start();
    }
}
