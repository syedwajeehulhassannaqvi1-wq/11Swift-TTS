package com.wajeeh.swifttts;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class SettingsActivity extends Activity {

    private static final class EngineItem {
        final String pkg;
        final String label;
        EngineItem(String pkg, String label) { this.pkg = pkg; this.label = label; }
    }

    interface EngineCb { void run(TextToSpeech t); }

    interface OnPick { void pick(int pos); }

    private static final class Holder {
        TextToSpeech tts;
        int status = -99;
        final List<EngineCb> waiting = new ArrayList<>();
    }

    private final List<EngineItem> engines = new ArrayList<>();
    private final Map<String, Holder> holders = new HashMap<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private LinearLayout voicesRoot;
    private LinearLayout settingsRoot;
    private ScrollView voicesScroll;
    private ScrollView settingsScroll;
    private ScrollView aboutScroll;
    private LinearLayout aboutRoot;
    private Button tabVoices;
    private Button tabSettings;
    private Button tabAbout;
    private int currentTab = 0;
    private int category = -1;      // the open Settings category, -1 = the menu
    private LinearLayout menuPage;
    private LinearLayout tabBar;
    private CharSequence appTitle;
    private final java.util.List<LinearLayout> pages = new java.util.ArrayList<>();
    private final java.util.List<Button> openButtons = new java.util.ArrayList<>();
    private final java.util.List<String> titles = new java.util.ArrayList<>();
    private Button chooseBtn;
    private final Map<String, LinearLayout> langSections = new HashMap<>();
    private Button moreBtn;
    private TextView statusView;
    private Button keepBtn;
    private CheckBox awakeCheck;
    private Button callBtn;
    private BackupUi backupUi;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Swift TTS");
        appTitle = getTitle();
        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt("tab", 0);
            category = savedInstanceState.getInt("category", -1);
        }
        loadEngines();
        buildUi();
        requestEssentials();
    }

    @Override
    protected void onResume() {
        super.onResume();
        CallVolumeWatcher.start(this);
        if (Prefs.keepAlive(this)) KeepAliveService.start(this);
        updateStatus();
        refreshLangCombos();
        for (Lang l : Lang.EVERY) {
            LinearLayout sec = langSections.get(l.code);
            if (sec != null) sec.setVisibility(Prefs.langShown(this, l) ? View.VISIBLE : View.GONE);
        }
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
        PackageManager pm = getPackageManager();
        List<ResolveInfo> list = pm.queryIntentServices(new Intent("android.intent.action.TTS_SERVICE"), 0);
        Map<String, Boolean> seen = new HashMap<>();
        for (ResolveInfo ri : list) {
            if (ri.serviceInfo == null) continue;
            String pkg = ri.serviceInfo.packageName;
            if (pkg.equals(getPackageName()) || seen.containsKey(pkg)) continue;
            seen.put(pkg, true);
            CharSequence label = ri.loadLabel(pm);
            engines.add(new EngineItem(pkg, label == null ? pkg : label.toString()));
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

    // ---------------- UI ----------------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView heading(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(18), 0, dp(4));
        if (Build.VERSION.SDK_INT >= 28) tv.setAccessibilityHeading(true);
        root.addView(tv);
        return tv;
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

    private static int nearest(int[] arr, int v) {
        int best = 0;
        for (int i = 0; i < arr.length; i++) {
            if (Math.abs(arr[i] - v) < Math.abs(arr[best] - v)) best = i;
        }
        return best;
    }

    private LinearLayout newPage(ScrollView sv) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        page.setPadding(pad, pad, pad, pad);
        sv.addView(page);
        return page;
    }

    private Button tabButton(final int index) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selectTab(index, true); }
        });
        return b;
    }

    private void styleTab(Button b, String name, boolean on) {
        b.setText(name);
        b.setSelected(on);
        b.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
        b.setAlpha(on ? 1f : 0.65f);
        if (Build.VERSION.SDK_INT >= 30) {
            b.setContentDescription(name + " tab");
            b.setStateDescription(on ? "selected" : "not selected");
        } else {
            b.setContentDescription(name + " tab, " + (on ? "selected" : "not selected"));
        }
    }

    /** Shows the Voices tab (0), the Settings tab (1) or the About tab (2, bottom right). */
    private void selectTab(int t, boolean announce) {
        currentTab = (t < 0 || t > 2) ? 0 : t;
        voicesScroll.setVisibility(currentTab == 0 ? View.VISIBLE : View.GONE);
        settingsScroll.setVisibility(currentTab == 1 ? View.VISIBLE : View.GONE);
        aboutScroll.setVisibility(currentTab == 2 ? View.VISIBLE : View.GONE);
        styleTab(tabVoices, "Voices", currentTab == 0);
        styleTab(tabSettings, "Settings", currentTab == 1);
        styleTab(tabAbout, "About", currentTab == 2);
        if (announce) {
            Button b = currentTab == 0 ? tabVoices : (currentTab == 1 ? tabSettings : tabAbout);
            String name = currentTab == 0 ? "Voices" : (currentTab == 1 ? "Settings" : "About");
            b.announceForAccessibility(name + " tab");
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", currentTab);
        outState.putInt("category", category);
    }

    private void buildUi() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);

        FrameLayout frame = new FrameLayout(this);
        outer.addView(frame, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        voicesScroll = new ScrollView(this);
        settingsScroll = new ScrollView(this);
        aboutScroll = new ScrollView(this);
        voicesRoot = newPage(voicesScroll);
        settingsRoot = newPage(settingsScroll);
        aboutRoot = newPage(aboutScroll);
        frame.addView(voicesScroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        frame.addView(settingsScroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        frame.addView(aboutScroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(this);
        tabBar = bar;
        bar.setOrientation(LinearLayout.HORIZONTAL);
        tabVoices = tabButton(0);
        tabSettings = tabButton(1);
        tabAbout = tabButton(2);
        bar.addView(tabVoices, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(tabSettings, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(tabAbout, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        outer.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        setContentView(outer);
        backupUi = new BackupUi(this, settingsRoot);

        final int open = category;
        category = -1;
        pages.clear();
        openButtons.clear();
        titles.clear();
        root = settingsRoot;
        buildSettingsTab();
        root = voicesRoot;
        buildVoicesTab();
        AboutContent.fill(this, aboutRoot);
        selectTab(currentTab, false);
        if (currentTab == 1) showCategory(open, false);
    }

    /** Settings tab: More options (logs) at the very top, then everything that is not a language. */
    private void buildSettingsTab() {
        menuPage = new LinearLayout(this);
        menuPage.setOrientation(LinearLayout.VERTICAL);
        settingsRoot.addView(menuPage);
        root = menuPage;
        moreBtn = new Button(this);
        moreBtn.setAllCaps(false);
        moreBtn.setText("More options");
        root.addView(moreBtn);
        moreBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, MoreOptionsActivity.class));
            }
        });

        category("Reading", new Runnable() {
            @Override public void run() {
                addSkipStartSection();
                addResumeSection();
                addAutoStartSection();
                addForceResumeSection();
            }
        });
        category("Urdu and Arabic", new Runnable() {
            @Override public void run() {
                addUrArSection();
                addSafeSwitchSection();
                addWordRulesSection();
            }
        });
        category("Numbers", new Runnable() {
            @Override public void run() {
                addNumbersSection();
                addPhoneSection();
            }
        });
        category("Emoji", new Runnable() {
            @Override public void run() { addEmojiSection(); }
        });
        category("Symbols and Punctuation", new Runnable() {
            @Override public void run() { addSymbolsSection(); }
        });
        category("Calls and Bluetooth", new Runnable() {
            @Override public void run() {
                heading("Calls");
        callBtn = button("", new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean on = !Prefs.callVolume(SettingsActivity.this);
                Prefs.setCallVolume(SettingsActivity.this, on);
                if (on) {
                    CallVolumeWatcher.start(SettingsActivity.this);
                    if (!phoneGranted()) requestEssentials();
                    else if (!KeepAccessibilityService.isRunning()) {
                        toast("Turn on Swift TTS in Accessibility settings.");
                        openAccessibilitySettings();
                    }
                } else {
                    CallVolumeWatcher.stop(SettingsActivity.this);
                }
                updateStatus();
            }
        });
                addBluetoothSection();
            }
        });
        category("Keep Awake", new Runnable() {
            @Override public void run() {
                heading("Keep Awake");
                button("Turn on Swift TTS in Accessibility settings", new View.OnClickListener() {
                    @Override public void onClick(View v) { openAccessibilitySettings(); }
                });
                button("Open app settings (autostart and background)", new View.OnClickListener() {
                    @Override public void onClick(View v) { openAppSettings(); }
                });
        statusView = body("");
        button("Permissions and keep-alive setup", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (notifGranted() && phoneGranted() && batteryOk()) toast("All permissions are already allowed.");
                requestEssentials();
            }
        });
        keepBtn = button("", new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean on = !Prefs.keepAlive(SettingsActivity.this);
                Prefs.setKeepAlive(SettingsActivity.this, on);
                if (on) KeepAliveService.start(SettingsActivity.this);
                else {
                    KeepAliveService.stop(SettingsActivity.this);
                    // the box needs this service: it is unticked, so it never shows "on" while it cannot work
                    Prefs.setAlwaysAwake(SettingsActivity.this, false);
                    if (awakeCheck != null) awakeCheck.setChecked(false);
                }
                updateStatus();
            }
        });
        final CheckBox awakeBox = new CheckBox(SettingsActivity.this);
        awakeBox.setText("Keep all TTS engines awake all the time (uses more battery)");
        awakeBox.setChecked(Prefs.alwaysAwake(SettingsActivity.this));
        root.addView(awakeBox);
        awakeCheck = awakeBox;
        body("This box can be ticked only when Keep TTS active is on.");
        awakeBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setAlwaysAwake(SettingsActivity.this, on);
                if (on) {
                    Prefs.setKeepAlive(SettingsActivity.this, true);
                    requestEssentials();
                }
                if (Prefs.keepAlive(SettingsActivity.this)) KeepAliveService.start(SettingsActivity.this);
                updateStatus();
                toast(on ? "Engines are kept awake all the time." : "All-time awake is off.");
            }
        });
        body("Wake the engines every (used when the box above is ticked). 30 seconds is recommended.");
        final String[] names = {"30 seconds", "60 seconds"};
        final int[] times = {30000, 60000};
        final android.widget.Spinner every = new android.widget.Spinner(SettingsActivity.this);
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(SettingsActivity.this,
                android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        every.setAdapter(ad);
        every.setContentDescription("Wake the engines every");
        for (int i = 0; i < times.length; i++) if (times[i] == Prefs.awakeMs(SettingsActivity.this)) every.setSelection(i);
        root.addView(every);
        every.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                Prefs.setAwakeMs(SettingsActivity.this, times[pos]);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
            }
        });
        root = menuPage;
        button("Sound", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, SoundActivity.class));
            }
        });
        category("Backup and Restore", new Runnable() {
            @Override public void run() { addBackupSection(); }
        });
        root = settingsRoot;
        updateStatus();
    }

    /** A button in the Settings menu and its own page; the page is left with Back. */
    private void category(final String title, Runnable fill) {
        final int index = pages.size();
        root = menuPage;
        openButtons.add(button(title, new View.OnClickListener() {
            @Override public void onClick(View v) { showCategory(index, true); }
        }));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setVisibility(View.GONE);
        settingsRoot.addView(page);
        pages.add(page);
        titles.add(title);
        root = page;
        addBackButton();
        fill.run();
        addBackButton();
    }

    private Button addBackButton() {
        return button("Back", new View.OnClickListener() {
            @Override public void onClick(View v) { showCategory(-1, true); }
        });
    }

    /** Shows one category (its number), or the Settings menu (-1). The tab bar is hidden inside a category. */
    private void showCategory(int index, boolean announce) {
        int left = category;
        category = index >= 0 && index < pages.size() ? index : -1;
        menuPage.setVisibility(category < 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < pages.size(); i++) pages.get(i).setVisibility(i == category ? View.VISIBLE : View.GONE);
        tabBar.setVisibility(category < 0 ? View.VISIBLE : View.GONE);
        setTitle(category < 0 ? appTitle : titles.get(category));
        if (!announce) return;
        settingsScroll.scrollTo(0, 0);
        final View focus = category >= 0 ? pages.get(category).getChildAt(0)
                : (left >= 0 ? openButtons.get(left) : null);
        settingsRoot.announceForAccessibility(category >= 0 ? titles.get(category) : "Settings");
        if (focus != null) focus.post(new Runnable() {
            @Override public void run() {
                if (category < 0) focus.requestRectangleOnScreen(new android.graphics.Rect(0, 0, focus.getWidth(), focus.getHeight()));
                focus.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
            }
        });
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (category >= 0 && currentTab == 1) showCategory(-1, true);
        else super.onBackPressed();
    }

    /** Backup and Restore of all settings and Word Voice Rules (see BackupStore). */
    private void addBackupSection() {
        heading("Backup and Restore");
        body("Backup saves all Swift TTS settings and Word Voice Rules in " + BackupStore.SHOWN_PATH
                + ". Only one backup file is kept: the next backup replaces it, after a warning. Restore Settings restores it at once. Voice engines and voices are not "
                + "copied: on another phone, install the same engines. After installing the app again or on a new phone, "
                + "press Other restore options, then Choose a backup file from the phone. That file is then remembered.");
        button("Backup Settings", new View.OnClickListener() {
            @Override public void onClick(View v) { backupUi.backup(); }
        });
        button("Restore Settings", new View.OnClickListener() {
            @Override public void onClick(View v) { backupUi.restore(); }
        });
        button("Other restore options", new View.OnClickListener() {
            @Override public void onClick(View v) { backupUi.otherRestoreOptions(); }
        });
    }

    /** Check box: spaces, line breaks and pause symbols before the first word are not read. */
    private void addSkipStartSection() {
        heading("Start reading immediately");
        body("Spaces, tabs, new lines, invisible characters and pause symbols (such as . , - * quotes and brackets) "
                + "at the very start of a text are skipped, so reading begins with the real text. "
                + "Nothing in the middle or at the end of the text is changed. A text that has only symbols is still read.");
        final CheckBox box = new CheckBox(this);
        box.setText("Skip spaces and symbols at the start");
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.skipStartOn(this));
        root.addView(box);
        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setSkipStartOn(SettingsActivity.this, on);
                toast(on ? "Spaces and symbols at the start are skipped." : "Skipping at the start is off.");
            }
        });
    }

    /** Check box: wait for the engine between Urdu and Arabic pieces when one engine app serves both languages. */
    private void addSafeSwitchSection() {
        heading("Safe Urdu and Arabic switching");
        body("Use this if your Urdu voice and your Arabic voice come from the SAME engine app (for example Microsoft TTS) and "
                + "sometimes the wrong voice reads a word. When it is on, the app waits until the engine has finished a piece before it "
                + "gives it a piece of the other language, and loads the right voice again. It only matters when Urdu and Arabic are "
                + "mixed in one text and use the same engine app. Every other language switches without any waiting. "
                + "If your two voices come from different engine apps, this changes nothing. Turn it off for the fastest Urdu and Arabic switching.");
        final CheckBox box = new CheckBox(this);
        box.setText("Safe Urdu and Arabic switching");
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.safeSwitch(this));
        root.addView(box);
        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setSafeSwitch(SettingsActivity.this, on);
                toast(on ? "Safe Urdu and Arabic switching is on." : "Safe Urdu and Arabic switching is off.");
            }
        });
    }

    /**
     * "Punctuation and Symbols": a combo box with five choices. It decides how much of the punctuation and the symbols
     * (@ # $ % & + = / * brackets, quotes, dashes, arrows, . , ! ?) is read aloud, in the language of the voice that reads the text.
     */
    private void addSymbolsSection() {
        heading("Punctuation and Symbols");
        body("Choose how much punctuation and how many symbols are read aloud, and where the voice pauses. "
                + "Engine decides: the text is not changed and the voice engine does what it likes. "
                + "None: no symbol is read and the voice makes no pause for punctuation or line breaks; the text runs on without stops. "
                + "Some: symbols that change the meaning are read, such as @ # $ % & + = < >. Pauses are kept but short: only one mark at a time, "
                + "so a row like !!! or ... is one pause. "
                + "Most: also / * _ brackets, quotes, dashes and arrows. "
                + "All: everything, also the dot, comma, colon and question mark, and no pause mark is left. "
                + "The names are said in the language of the voice that reads the text (English, Urdu, Arabic, Hindi). "
                + "At every level, also Engine decides, decoration such as frames, shapes, stars, check marks, most arrows and invisible characters is removed, "
                + "and a row of marks like ----- or ===== or !!!!! becomes one mark, before the text is cut into pieces. "
                + "So a text with many symbols is not cut into many small pieces and does not make you wait.");
        final Spinner sp = labeledSpinner("Punctuation and Symbols");
        fillSpinner(sp, Symbols.LEVEL_NAMES, Prefs.symbolLevel(this), new OnPick() {
            @Override public void pick(int pos) {
                Prefs.setSymbolLevel(SettingsActivity.this, pos);
                String msg = "Punctuation and Symbols: " + Symbols.LEVEL_NAMES[Math.max(0, Math.min(4, pos))] + ".";
                toast(msg);
                try { root.announceForAccessibility(msg); } catch (Throwable ignored) { }
            }
        });
    }

    /** Word Voice Rules: its own window (heading, short text and one button). */
    private void addWordRulesSection() {
        heading("Word Voice Rules");
        body("If a word is read by the wrong voice, save it here with the voice language that must read it. "
                + "You can also export, share and import your rules.");
        button("Word Voice Rules", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, WordRulesActivity.class));
            }
        });
    }

    /** Voices tab: one button per language (name only); it opens that language's own window. */
    private void buildVoicesTab() {
        if (engines.isEmpty()) {
            body("No other text-to-speech engine was found. Install one (for example Google "
                    + "Speech Services or Vocalizer) and open this screen again.");
        }
        // order of the Voices tab: Add Language at the top, then the languages, then Test configured languages at the end
        addLanguageChooser();

        langSections.clear();
        for (final Lang l : Lang.EVERY) {
            LinearLayout sec = new LinearLayout(this);
            sec.setOrientation(LinearLayout.VERTICAL);
            voicesRoot.addView(sec, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            // Only the language name is shown. Tapping it opens that language's own window.
            Button nameBtn = new Button(this);
            nameBtn.setAllCaps(false);
            nameBtn.setText(l.name);
            nameBtn.setContentDescription(l.name);
            nameBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Intent it = new Intent(SettingsActivity.this, LanguageActivity.class);
                    it.putExtra("code", l.code);
                    startActivity(it);
                }
            });
            sec.addView(nameBtn);
            sec.setVisibility(Prefs.langShown(this, l) ? View.VISIBLE : View.GONE);
            langSections.put(l.code, sec);
        }
        button("Test configured languages", new View.OnClickListener() {
            @Override public void onClick(View v) { testConfiguredLanguages(); }
        });
    }

    /** "Add Language" button at the top of Voices: opens its own window with a checkbox per language. */
    private void addLanguageChooser() {
        chooseBtn = new Button(this);
        chooseBtn.setAllCaps(false);
        chooseBtn.setText("Add Language");
        root.addView(chooseBtn);
        chooseBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, LanguagesActivity.class));
            }
        });
    }


    /** Checkbox + combo box: read all Arabic-script text as Urdu or as Arabic, with the letters cleaned for it. */
    private void addUrArSection() {
        heading("Urdu and Arabic reading");
        body("Arabic text is read by the Arabic voice and Urdu text by the Urdu voice. Turn this on and every word goes through these steps: "
                + "1. Word Voice Rules (your own list, always first). "
                + "2. Urdu-only letters: a word with \u067E \u0679 \u0686 \u0688 \u0691 \u0698 \u06AF \u06BA \u06D2 is Urdu, even with zabar, zer or pesh on it. "
                + "3. The built-in Urdu word library (about 6800 common Urdu words, such as dil, tum, dukhi, farman, jaan). A word is looked up WITHOUT its marks, "
                + "so dil with a zer, or farman with the izafat zer, is Urdu. "
                + "4. Diacritics: a word with two or more marks (for example zabar and sukun), or a word that starts with the Arabic article al- and has a mark, is Arabic. "
                + "ONE single zer, zabar or pesh on a word is no longer enough to make it Arabic. "
                + "5. Words with Arabic-only letters (\u0629 \u0643 \u064A \u0649) are Arabic. "
                + "6. Common Arabic words without marks (for example hadha, kayfa, shukran) and words that start with the Arabic article al- are Arabic. "
                + "Words that both languages use (salam, kitab ...) follow the words around them; a word with no sign at all is read as the language "
                + "chosen below. The decision is made sentence by sentence, and neighbouring words of one language are spoken together. "
                + "The letters are cleaned for the voice that reads them. "
                + "When it is off, Swift TTS decides Urdu or Arabic by itself, as before.");

        final CheckBox fixBox = new CheckBox(this);
        fixBox.setText("Use Urdu and Arabic reading fix");
        fixBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        fixBox.setChecked(Prefs.urArFix(this));
        root.addView(fixBox);

        final Spinner modeSp = labeledSpinner("Words that cannot be told apart are read as");
        String[] modes = {"Urdu", "Arabic"};
        fillSpinner(modeSp, modes, "ar".equals(Prefs.urArMode(this)) ? 1 : 0, new OnPick() {
            @Override public void pick(int pos) {
                Prefs.setUrArMode(SettingsActivity.this, pos == 1 ? "ar" : "ur");
                toast(pos == 1 ? "Undecided words will be read as Arabic."
                        : "Undecided words will be read as Urdu.");
            }
        });
        modeSp.setEnabled(fixBox.isChecked());

        final CheckBox smartBox = new CheckBox(this);
        smartBox.setText("Smart Urdu handling (built-in Urdu word library, single marks)");
        smartBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        smartBox.setChecked(Prefs.smartUrdu(this));
        smartBox.setEnabled(fixBox.isChecked());
        root.addView(smartBox);
        body("Turn this off only if Urdu words with a zer or pesh must go back to the old rule (any mark = Arabic). "
                + "It does not change Arabic text with full marks, and Word Voice Rules always win.");
        smartBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setSmartUrdu(SettingsActivity.this, on);
                toast(on ? "Smart Urdu handling is on." : "Smart Urdu handling is off (any mark = Arabic).");
            }
        });

        fixBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setUrArFix(SettingsActivity.this, on);
                modeSp.setEnabled(on);
                smartBox.setEnabled(on);
                toast(on ? "Urdu and Arabic reading fix is on." : "Urdu and Arabic reading fix is off.");
            }
        });
    }

    private EditText customLimitBox;
    private Button customLimitSave;
    private TextView customLimitLabel;

    private static final int[] LIMIT_PRESETS = {500, 800, 1000, 2000};

    private EditText backCountBox;
    private Button backCountSave;
    private TextView backCountLabel;

    /** Shows the number box only for "Characters back" and "Words back". */
    private void showBackCount(int mode, boolean enabled) {
        boolean show = mode == ResumeStore.BACK_CHARS || mode == ResumeStore.BACK_WORDS_N;
        int v = show ? View.VISIBLE : View.GONE;
        backCountLabel.setVisibility(v);
        backCountBox.setVisibility(v);
        backCountSave.setVisibility(v);
        backCountBox.setEnabled(enabled);
        backCountSave.setEnabled(enabled);
        if (show) {
            boolean chars = mode == ResumeStore.BACK_CHARS;
            backCountLabel.setText(chars ? "How many characters back (5 to 2000)" : "How many words back (1 to 200)");
            backCountBox.setHint(chars ? "Characters back" : "Words back");
            backCountBox.setText(String.valueOf(chars ? Prefs.resumeBackChars(this) : Prefs.resumeBackWords(this)));
        }
    }

    private void showCustomLimit(boolean show, boolean enabled) {
        int v = show ? View.VISIBLE : View.GONE;
        customLimitLabel.setVisibility(v);
        customLimitBox.setVisibility(v);
        customLimitSave.setVisibility(v);
        customLimitBox.setEnabled(enabled);
        customLimitSave.setEnabled(enabled);
    }

    /** Checkbox + combo boxes: "Resume reading from where I stopped" for long texts. */
    private void addForceResumeSection() {
        heading("Force TTS Auto Resume");
        body("For articles longer than 800 characters, in every language. Only the engine whose turn it is to read "
                + "is watched, and the time counts only while there is silence. An engine that is waiting for its turn "
                + "(for example the second language of an article) is never restarted. Swiping on is not a failure.");
        final CheckBox stuck = new CheckBox(this);
        stuck.setText("Restart a stuck TTS (after 1 second)");
        stuck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        stuck.setChecked(Prefs.forceStuckOn(this));
        root.addView(stuck);
        stuck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setForceStuckOn(SettingsActivity.this, on);
            }
        });
        final CheckBox slow = new CheckBox(this);
        slow.setText("Slow TTS: wait longer, then restart (after 2.5 seconds)");
        slow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        slow.setChecked(Prefs.forceSlowOn(this));
        root.addView(slow);
        slow.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setForceSlowOn(SettingsActivity.this, on);
            }
        });
    }

    private void addBluetoothSection() {
        heading("Bluetooth");
        final CheckBox bt = new CheckBox(this);
        bt.setText("Bluetooth: do not cut the first letter");
        bt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        bt.setChecked(Prefs.btLeadOn(this));
        root.addView(bt);
        bt.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setBtLeadOn(SettingsActivity.this, on);
            }
        });
        final CheckBox keep = new CheckBox(this);
        keep.setText("Bluetooth: keep the headset awake (less delay, uses more battery)");
        keep.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        keep.setChecked(Prefs.btKeepOn(this));
        root.addView(keep);
        keep.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setBtKeepOn(SettingsActivity.this, on);
                if (!on) BtKeeper.stop();
            }
        });
        final CheckBox sep = new CheckBox(this);
        sep.setText("Bluetooth: separate accessibility and media volume");
        // the screen reader reads the job of this box together with its name
        sep.setContentDescription("Bluetooth: separate accessibility and media volume. When ticked, your screen "
                + "reader's accessibility volume and media volume controls work separately.");
        sep.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        sep.setChecked(Prefs.separateVolume(this));
        root.addView(sep);
        sep.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setSeparateVolume(SettingsActivity.this, on);
                KeepAccessibilityService.applyVolumeFlag();
                if (!on) b.announceForAccessibility("Separate volume is off.");
                else if (KeepAccessibilityService.isRunning())
                    b.announceForAccessibility("Separate volume is on. Use your screen reader's accessibility volume "
                            + "and media volume controls.");
                if (on && !KeepAccessibilityService.isRunning()) {
                    toast("Turn on Swift TTS in Accessibility settings.");
                    openAccessibilitySettings();
                }
            }
        });
        body("Tick this box to change the screen reader volume and the media volume separately, also on Bluetooth. "
                + "Swift TTS must be on in Accessibility settings. With Bluetooth connected, the volume buttons change the "
                + "screen reader volume, and while music is playing they change the media volume. Only one volume changes "
                + "at a time: when nothing is playing, a one step media volume change is also moved to the screen reader volume.");
    }

    private void addResumeSection() {
        heading("Resume reading from where I stopped");
        body("When a long text is being read and the speech is cut off (for example you touch something else), "
                + "touching the same text again goes on from where it stopped. "
                + "It works only for texts that are longer than the limit chosen below. A shorter text is not remembered "
                + "and is always read from the start. You also choose how far back the reading starts again: "
                + "1 word, 3 words, the start of the sentence that was being read, or one sentence before it. "
                + "The place is kept only in the phone's memory, never saved in a file, and it is forgotten when the time chosen below is over.");

        final CheckBox box = new CheckBox(this);
        box.setText("Resume reading from where I stopped");
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.resumeOn(this));
        root.addView(box);

        // the length limit: presets and a custom value
        final Spinner limitSp = labeledSpinner("Remember texts longer than");
        final int cur = Prefs.resumeMinChars(this);
        int sel = LIMIT_PRESETS.length;
        for (int i = 0; i < LIMIT_PRESETS.length; i++) if (LIMIT_PRESETS[i] == cur) sel = i;
        String[] limits = {"500 characters", "800 characters", "1000 characters", "2000 characters", "Custom"};

        customLimitLabel = body("Custom limit in characters (50 to 100000)");
        customLimitBox = new EditText(this);
        customLimitBox.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        customLimitBox.setSingleLine(true);
        customLimitBox.setHint("Custom limit in characters");
        customLimitBox.setText(String.valueOf(cur));
        customLimitBox.setMinHeight(dp(48));
        customLimitBox.setId(View.generateViewId());
        customLimitLabel.setLabelFor(customLimitBox.getId());
        root.addView(customLimitBox);
        customLimitSave = new Button(this);
        customLimitSave.setText("Save custom limit");
        customLimitSave.setAllCaps(false);
        customLimitSave.setMinHeight(dp(48));
        root.addView(customLimitSave);
        customLimitSave.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int val;
                try { val = Integer.parseInt(customLimitBox.getText().toString().trim()); } catch (Throwable t) { val = -1; }
                if (val < 50 || val > 100000) {
                    toast("Enter a number from 50 to 100000.");
                    return;
                }
                Prefs.setResumeMinChars(SettingsActivity.this, val);
                String msg = "Texts longer than " + val + " characters will be remembered.";
                toast(msg);
                try { v.announceForAccessibility(msg); } catch (Throwable ignored) { }
            }
        });
        fillSpinner(limitSp, limits, sel, new OnPick() {
            @Override public void pick(int pos) {
                if (pos < LIMIT_PRESETS.length) {
                    Prefs.setResumeMinChars(SettingsActivity.this, LIMIT_PRESETS[pos]);
                    customLimitBox.setText(String.valueOf(LIMIT_PRESETS[pos]));
                    showCustomLimit(false, true);
                    toast("Texts longer than " + LIMIT_PRESETS[pos] + " characters will be remembered.");
                } else {
                    showCustomLimit(true, true);
                    toast("Type your own limit, then press Save custom limit.");
                }
            }
        });
        showCustomLimit(sel == LIMIT_PRESETS.length, box.isChecked());
        limitSp.setEnabled(box.isChecked());

        // how far back the reading starts again
        final Spinner backSp = labeledSpinner("When reading goes on, start from");
        backCountLabel = body("How many");
        backCountBox = new EditText(this);
        backCountBox.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        backCountBox.setSingleLine(true);
        backCountBox.setMinHeight(dp(48));
        backCountBox.setId(View.generateViewId());
        backCountLabel.setLabelFor(backCountBox.getId());
        backCountSave = new Button(this);
        backCountSave.setAllCaps(false);
        backCountSave.setMinHeight(dp(48));
        backCountSave.setText("Save this number");
        final int[] mode = {Prefs.resumeBackMode(this)};
        backCountSave.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int val;
                try { val = Integer.parseInt(backCountBox.getText().toString().trim()); } catch (Throwable t) { val = -1; }
                boolean chars = mode[0] == ResumeStore.BACK_CHARS;
                int lo = chars ? 5 : 1, hi = chars ? 2000 : 200;
                if (val < lo || val > hi) { toast("Enter a number from " + lo + " to " + hi + "."); return; }
                if (chars) Prefs.setResumeBackChars(SettingsActivity.this, val);
                else Prefs.setResumeBackWords(SettingsActivity.this, val);
                String msg = "Reading will go on " + val + (chars ? " characters" : " words") + " back (from the start of a word).";
                toast(msg);
                try { v.announceForAccessibility(msg); } catch (Throwable ignored) { }
            }
        });
        root.addView(backCountBox);
        root.addView(backCountSave);
        showBackCount(mode[0], box.isChecked());
        fillSpinner(backSp, ResumeStore.BACK_NAMES, mode[0], new OnPick() {
            @Override public void pick(int pos) {
                mode[0] = pos;
                Prefs.setResumeBackMode(SettingsActivity.this, pos);
                showBackCount(pos, true);
                toast("Reading will go on from: " + ResumeStore.BACK_NAMES[Math.max(0, Math.min(5, pos))] + ".");
            }
        });
        backSp.setEnabled(box.isChecked());

        final Spinner timeSp = labeledSpinner("Remember the place for");
        String[] times = {"5 minutes", "10 minutes"};
        fillSpinner(timeSp, times, Prefs.resumeMinutes(this) == 10 ? 1 : 0, new OnPick() {
            @Override public void pick(int pos) {
                Prefs.setResumeMinutes(SettingsActivity.this, pos == 1 ? 10 : 5);
                toast(pos == 1 ? "The place will be remembered for 10 minutes."
                        : "The place will be remembered for 5 minutes.");
            }
        });
        timeSp.setEnabled(box.isChecked());

        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setResumeOn(SettingsActivity.this, on);
                if (!on) ResumeStore.clearAll();
                limitSp.setEnabled(on);
                backSp.setEnabled(on);
                timeSp.setEnabled(on);
                showBackCount(Prefs.resumeBackMode(SettingsActivity.this), on);
                showCustomLimit(Prefs.resumeMinChars(SettingsActivity.this) != 500 && Prefs.resumeMinChars(SettingsActivity.this) != 800
                        && Prefs.resumeMinChars(SettingsActivity.this) != 1000 && Prefs.resumeMinChars(SettingsActivity.this) != 2000, on);
                toast(on ? "Resume reading is on." : "Resume reading is off. Remembered places were forgotten.");
            }
        });
    }

    /** Checkbox + combo box (1 to 100): "Auto start" from the beginning after that many touches on the same text. */
    private void addAutoStartSection() {
        heading("Auto start");
        body("Works together with Resume reading from where I stopped (only for texts longer than its limit). Every touch or "
                + "focus on the same text is counted, also a quick one before the text was finished, and also a swipe back to it. "
                + "Each touch reads the text again from where it stopped. When the touch number chosen below is reached, the text is "
                + "read from the beginning instead, and counting starts again. The first reading is touch 1. For example, with 3: "
                + "touch 1 reads the text, touch 2 goes on from where it stopped, touch 3 starts from the beginning, "
                + "and then touch 4 goes on again.");

        final CheckBox box = new CheckBox(this);
        box.setText("Auto start");
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.autoStartOn(this));
        root.addView(box);

        final Spinner countSp = labeledSpinner("Start from the beginning at this touch number");
        String[] counts = new String[100];
        for (int i = 0; i < 100; i++) counts[i] = String.valueOf(i + 1);
        fillSpinner(countSp, counts, Prefs.autoStartCount(this) - 1, new OnPick() {
            @Override public void pick(int pos) {
                Prefs.setAutoStartCount(SettingsActivity.this, pos + 1);
                toast("The text will start from the beginning at touch " + (pos + 1) + ". The first reading is touch 1.");
            }
        });
        countSp.setEnabled(box.isChecked());

        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setAutoStartOn(SettingsActivity.this, on);
                countSp.setEnabled(on);
                toast(on ? "Auto start is on. It works when Resume reading from where I stopped is on."
                        : "Auto start is off.");
            }
        });
    }

    // ---------------- numbers / emoji / phone numbers ----------------

    private Spinner numSp, emoSp, phoneLangSp;
    private TextView numNote, emoNote, phoneNote;
    private final List<Lang> numList = new ArrayList<>();
    private final List<Lang> emoList = new ArrayList<>();
    private final List<Lang> phoneList = new ArrayList<>();

    /** Only the languages that are really set: an engine is chosen for them in Voices. */
    private List<Lang> setLanguages() {
        List<Lang> out = new ArrayList<>();
        for (Lang l : Lang.EVERY) {
            try {
                if (Prefs.langActive(this, l) && !Prefs.engine(this, l).isEmpty()) out.add(l);
            } catch (Throwable ignored) { }
        }
        return out;
    }

    /**
     * Fills a language combo box with the languages that are set. If the saved language is not one of them, a first
     * line "Choose a language" is shown (nothing is changed until the user picks one).
     */
    private void refreshLangCombo(Spinner sp, TextView note, final List<Lang> list, String cur, final int kind) {
        if (sp == null) return;
        list.clear();
        list.addAll(setLanguages());
        int idx = -1;
        for (int i = 0; i < list.size(); i++) if (list.get(i).code.equals(cur)) idx = i;
        List<String> items = new ArrayList<>();
        final int off;
        if (list.isEmpty()) {
            items.add("No language is set yet");
            off = 1;
        } else if (idx < 0) {
            items.add("Choose a language");
            off = 1;
        } else {
            off = 0;
        }
        for (Lang l : list) items.add(l.name);
        fillSpinner(sp, items.toArray(new String[0]), idx < 0 ? 0 : idx, new OnPick() {
            @Override public void pick(int pos) {
                int li = pos - off;
                if (li < 0 || li >= list.size()) return;
                Lang l = list.get(li);
                if (kind == 0) {
                    Prefs.setNumbersLang(SettingsActivity.this, l.code);
                    toast("Numbers will be read in " + l.name + ".");
                } else if (kind == 1) {
                    Prefs.setEmojiLang(SettingsActivity.this, l.code);
                    toast("Emoji will be read in " + l.name + ".");
                } else {
                    Prefs.setPhoneLang(SettingsActivity.this, l.code);
                    toast("Phone numbers will be read in " + l.name + ".");
                }
            }
        });
        if (note != null) {
            boolean on = kind == 0 ? Prefs.numbersOn(this) : kind == 1 ? Prefs.emojiOn(this) : Prefs.phoneOn(this);
            note.setVisibility(on && list.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    private void refreshLangCombos() {
        refreshLangCombo(numSp, numNote, numList, Prefs.numbersLang(this), 0);
        refreshLangCombo(emoSp, emoNote, emoList, Prefs.emojiLang(this), 1);
        refreshLangCombo(phoneLangSp, phoneNote, phoneList, Prefs.phoneLang(this), 2);
    }

    /** Checkbox + combo box of languages: every number is read in the chosen language. The combo box shows only when ticked. */
    private void addNumbersSection() {
        heading("Numbers");
        body("When this is ticked, choose a language below. Every number Swift TTS reads, wherever it comes "
                + "(in English, Urdu, Arabic, Hindi or any text), is read by the voice of that language. "
                + "Numbers written with Urdu, Arabic or Hindi digits are read the same way. "
                + "Only the languages that are set in Voices (an engine is chosen) are shown in the list.");

        final CheckBox box = new CheckBox(this);
        box.setText("Read numbers in a chosen language");
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.numbersOn(this));
        root.addView(box);

        numSp = labeledSpinner("Language for numbers");
        final View langLabel = root.getChildAt(root.getChildCount() - 2);
        numNote = body("No language is set yet. Choose an engine for a language in Voices first.");
        refreshLangCombo(numSp, numNote, numList, Prefs.numbersLang(this), 0);
        final int vis = box.isChecked() ? View.VISIBLE : View.GONE;
        numSp.setVisibility(vis);
        langLabel.setVisibility(vis);

        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setNumbersOn(SettingsActivity.this, on);
                numSp.setVisibility(on ? View.VISIBLE : View.GONE);
                langLabel.setVisibility(on ? View.VISIBLE : View.GONE);
                refreshLangCombo(numSp, numNote, numList, Prefs.numbersLang(SettingsActivity.this), 0);
                toast(on ? "Numbers will be read in the chosen language." : "Numbers are read as before.");
            }
        });
    }

    /** Checkbox + combo box of languages: every emoji is read in the chosen language. The combo box shows only when ticked. */
    private void addEmojiSection() {
        heading("Emoji");
        body("When this is ticked, choose a language below. Every emoji is read by the voice of that language, "
                + "wherever it comes. Only the languages that are set in Voices (an engine is chosen) are shown in the list. "
                + "When it is off, an emoji is read as before.");

        final CheckBox box = new CheckBox(this);
        box.setText("Read emoji in a chosen language");
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.emojiOn(this));
        root.addView(box);

        emoSp = labeledSpinner("Language for emoji");
        final View langLabel = root.getChildAt(root.getChildCount() - 2);
        emoNote = body("No language is set yet. Choose an engine for a language in Voices first.");
        refreshLangCombo(emoSp, emoNote, emoList, Prefs.emojiLang(this), 1);
        final int vis = box.isChecked() ? View.VISIBLE : View.GONE;
        emoSp.setVisibility(vis);
        langLabel.setVisibility(vis);

        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setEmojiOn(SettingsActivity.this, on);
                emoSp.setVisibility(on ? View.VISIBLE : View.GONE);
                langLabel.setVisibility(on ? View.VISIBLE : View.GONE);
                refreshLangCombo(emoSp, emoNote, emoList, Prefs.emojiLang(SettingsActivity.this), 1);
                toast(on ? "Emoji will be read in the chosen language." : "Emoji are read as before.");
            }
        });
    }

    /** Checkbox + combo box (1, 2, 3, 4): a phone number is read that many digits at a time. The combo box shows only when ticked. */
    private void addPhoneSection() {
        heading("Phone numbers");
        body("A number with 10 digits or more is a phone number. When this is ticked, a phone number is read with pauses: "
                + "choose how many digits are read between two pauses (1 reads the digits one by one, then 2, 3 or 4 together). "
                + "A number with fewer than 10 digits is not a phone number: it is read quickly, without any pause. "
                + "Also choose the language that reads phone numbers; only the languages that are set in Voices are shown. "
                + "The digits are never changed. When it is off, phone numbers are read as before.");

        final CheckBox box = new CheckBox(this);
        box.setText("Read phone numbers with pauses (10 digits or more)");
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.phoneOn(this));
        root.addView(box);

        final Spinner sp = labeledSpinner("Digits read between two pauses");
        final View label = root.getChildAt(root.getChildCount() - 2);
        String[] items = {"1 digit at a time (digit by digit)", "2 digits at a time", "3 digits at a time", "4 digits at a time"};
        fillSpinner(sp, items, Prefs.phoneGroup(this) - 1, new OnPick() {
            @Override public void pick(int pos) {
                Prefs.setPhoneGroup(SettingsActivity.this, pos + 1);
                toast("Phone numbers will be read " + (pos + 1) + (pos == 0 ? " digit" : " digits") + " at a time.");
            }
        });
        phoneLangSp = labeledSpinner("Language for phone numbers");
        final View langLabel = root.getChildAt(root.getChildCount() - 2);
        phoneNote = body("No language is set yet. Choose an engine for a language in Voices first.");
        refreshLangCombo(phoneLangSp, phoneNote, phoneList, Prefs.phoneLang(this), 2);
        final int vis = box.isChecked() ? View.VISIBLE : View.GONE;
        sp.setVisibility(vis);
        label.setVisibility(vis);
        phoneLangSp.setVisibility(vis);
        langLabel.setVisibility(vis);

        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setPhoneOn(SettingsActivity.this, on);
                sp.setVisibility(on ? View.VISIBLE : View.GONE);
                label.setVisibility(on ? View.VISIBLE : View.GONE);
                phoneLangSp.setVisibility(on ? View.VISIBLE : View.GONE);
                langLabel.setVisibility(on ? View.VISIBLE : View.GONE);
                refreshLangCombo(phoneLangSp, phoneNote, phoneList, Prefs.phoneLang(SettingsActivity.this), 2);
                toast(on ? "Phone numbers with 10 digits or more will be read with pauses." : "Phone numbers are read as before.");
            }
        });
    }

    // ---------------- test configured languages ----------------

    /** The languages that have an engine chosen (the only ones that can speak). */
    private List<Lang> configuredLanguages() {
        List<Lang> out = new ArrayList<>();
        for (Lang l : Lang.EVERY) {
            if (Prefs.langActive(this, l) && !Prefs.engine(this, l).isEmpty()) out.add(l);
        }
        return out;
    }

    /**
     * Tests the configured languages quickly, like the first versions did: the languages that have their own letters
     * (English, Urdu, Arabic, Hindi, Chinese) are spoken in ONE text, so the engines prepare the next language while the
     * first one is speaking and the switching has no waiting. Only the extra languages that share letters with these
     * (German, French ...) must be asked for one by one; they follow afterwards. Languages with no engine are skipped.
     */
    private void testConfiguredLanguages() {
        final List<Lang> configured = configuredLanguages();
        if (configured.isEmpty()) {
            toast("No language has an engine chosen yet. Open a language in the Voices tab and choose an engine first.");
            return;
        }
        final StringBuilder core = new StringBuilder();
        final List<Lang> extras = new ArrayList<>();
        StringBuilder names = new StringBuilder();
        for (Lang l : configured) {
            if (names.length() > 0) names.append(", ");
            names.append(l.name);
            if (l.isExtra()) {
                extras.add(l);
            } else {
                if (core.length() > 0) core.append("\n");
                core.append(l.sample);
            }
        }
        toast("Testing " + configured.size() + " configured language(s): " + names + ".");
        withEngine(getPackageName(), new EngineCb() {
            @Override public void run(final TextToSpeech t) {
                if (t == null) { toast("Swift TTS could not start."); return; }
                final int[] idx = {0};
                final boolean[] coreDone = {core.length() == 0};
                final Runnable[] next = new Runnable[1];
                next[0] = new Runnable() {
                    @Override public void run() {
                        if (!coreDone[0]) {
                            coreDone[0] = true;
                            t.speak(core.toString(), TextToSpeech.QUEUE_FLUSH, null, "test-core");
                            return;
                        }
                        if (idx[0] >= extras.size()) return;
                        Lang l = extras.get(idx[0]++);
                        try { t.setLanguage(l.locale); } catch (Throwable ignored) { }
                        t.speak(l.sample, TextToSpeech.QUEUE_FLUSH, null, "test-" + l.code + "-" + idx[0]);
                    }
                };
                t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { }
                    @Override public void onDone(String id) { handler.post(next[0]); }
                    @Override @SuppressWarnings("deprecation") public void onError(String id) { handler.post(next[0]); }
                    @Override public void onError(String id, int code) { handler.post(next[0]); }
                });
                handler.post(next[0]);
            }
        });
    }

    // ---------------- permissions and keep-alive ----------------

    private boolean notifGranted() {
        if (Build.VERSION.SDK_INT < 33) return true;
        try {
            return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean batteryOk() {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean phoneGranted() {
        return CallVolumeWatcher.hasPermission(this);
    }

    private boolean accessibilityOn() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null || enabled.isEmpty()) return false;
            ComponentName me = new ComponentName(this, KeepAccessibilityService.class);
            for (String part : enabled.split(":")) {
                ComponentName cn = ComponentName.unflattenFromString(part);
                if (cn != null && cn.equals(me)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private void openAccessibilitySettings() {
        toast("Find Swift TTS in the list and turn it on. If the phone says the setting is restricted, "
                + "open app settings, tap the three dots and choose Allow restricted settings.");
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable e) {
            toast("Open Settings, Accessibility, and turn on Swift TTS.");
        }
    }

    /** Asks for notification and phone-state permission, then for the battery exemption. */
    private void requestEssentials() {
        List<String> need = new ArrayList<>();
        if (!notifGranted()) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!phoneGranted()) need.add(Manifest.permission.READ_PHONE_STATE);
        if (!need.isEmpty()) {
            try {
                requestPermissions(need.toArray(new String[0]), 11);
                return;
            } catch (Throwable ignored) { }
        }
        requestBattery();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 11) {
            CallVolumeWatcher.start(this);
            requestBattery();
        } else if (requestCode == BackupUi.REQ_PERMISSION_BACKUP || requestCode == BackupUi.REQ_PERMISSION_RESTORE) {
            backupUi.onPermission(requestCode, grantResults);
        }
        updateStatus();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == BackupUi.REQ_PICK_FILE) backupUi.onFilePicked(resultCode, data);
    }

    private void requestBattery() {
        if (batteryOk()) return;
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable e1) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable e2) {
                toast("Open Settings, Battery, and let Swift TTS run in the background.");
            }
        }
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable e) {
            toast("Open Settings, Apps, Swift TTS.");
        }
    }

    private void updateStatus() {
        boolean keep = Prefs.keepAlive(this);
        // "Keep all TTS engines awake" can be ticked only while "Keep TTS active" is on
        if (awakeCheck != null) awakeCheck.setEnabled(keep);
        if (statusView != null) {
            statusView.setText("Notifications: " + (notifGranted() ? "allowed" : "not allowed")
                    + ". Battery: " + (batteryOk() ? "unrestricted" : "restricted, use the setup button")
                    + ". Phone state: " + (phoneGranted() ? "allowed" : "not allowed")
                    + ". Keep TTS active: " + (keep ? "on" : "off")
                    + ". Raise accessibility volume in calls: " + (Prefs.callVolume(this) ? "on" : "off")
                    + ". Accessibility service: " + (accessibilityOn() ? "on" : "off") + ".");
        }
        if (callBtn != null) {
            callBtn.setText("Accessibility volume to maximum during calls: "
                    + (Prefs.callVolume(this) ? "on" : "off") + ". Tap to switch."
                    + (Prefs.callVolume(this) && !KeepAccessibilityService.isRunning()
                    ? " It will not work: Swift TTS is off in Accessibility settings." : ""));
        }
        if (keepBtn != null) {
            keepBtn.setText("Keep TTS active, persistent notification: " + (keep ? "on" : "off") + ". Tap to switch.");
        }
    }

    // ---------------- misc ----------------

    private String versionText() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (build " + code + ")";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private void openSystemTtsSettings() {
        try {
            startActivity(new Intent("com.android.settings.TTS_SETTINGS"));
        } catch (ActivityNotFoundException e1) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (ActivityNotFoundException e2) {
                toast("Open Settings and search for text-to-speech.");
            }
        }
    }
}
