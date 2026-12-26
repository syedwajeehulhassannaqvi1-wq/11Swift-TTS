package com.wajeeh.swifttts;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Word Voice Rules": the user chooses which voice language must read a word (Tier 1 of the Urdu/Arabic routing).
 * Rules are saved in word_voice_rules.json (UTF-8) in the app's private storage, can be exported to
 * Downloads/SwiftTTS/swift_tts_voice_rules.json, shared, and imported from any folder.
 */
public class WordRulesActivity extends Activity {

    private static final int REQ_IMPORT = 41;
    private static final int REQ_STORAGE = 42;
    private static final int LIST_LIMIT = 1000;
    private static final String EXPORT_FOLDER = "SwiftTTS";
    private static final String EXPORT_SHOWN_PATH = "Downloads/SwiftTTS/" + RulesShareProvider.NAME;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<Lang> choices = new ArrayList<>();
    private LinearLayout root;
    private EditText wordBox;
    private Spinner langSp;
    private TextView listHeading;
    private LinearLayout listBox;
    private String editingWord;
    private boolean pendingExport;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Toast and a spoken announcement (no dialog that a screen reader user has to close). */
    private void say(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
        try { root.announceForAccessibility(s); } catch (Throwable ignored) { }
    }

    private void sayLater(final String s) {
        runOnUiThread(new Runnable() { @Override public void run() { say(s); } });
    }

    private TextView heading(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setPadding(0, dp(16), 0, dp(4));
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
        b.setMinHeight(dp(48));
        b.setOnClickListener(l);
        root.addView(b);
        return b;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Word Voice Rules");
        ScrollView sv = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);

        button("Back", new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        heading("Word Voice Rules");
        body("If a word is read by the wrong voice, type or paste it here and choose the voice language that must read it. "
                + "A rule is always used first, before any automatic Urdu or Arabic detection. "
                + "A rule is used only for a language that has an engine chosen in the Voices tab. "
                + "Your words are also written to the file Documents/SwiftTTS/swift_tts_words.txt.");

        TextView wordLabel = body("Enter or paste word");
        wordBox = new EditText(this);
        wordBox.setHint("Enter or paste word");
        wordBox.setSingleLine(true);
        wordBox.setInputType(InputType.TYPE_CLASS_TEXT);
        wordBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        wordBox.setMinHeight(dp(48));
        wordBox.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        wordBox.setId(View.generateViewId());
        wordLabel.setLabelFor(wordBox.getId());
        root.addView(wordBox);

        TextView langLabel = body("Select Voice Language");
        langSp = new Spinner(this);
        langSp.setId(View.generateViewId());
        langSp.setMinimumHeight(dp(48));
        langLabel.setLabelFor(langSp.getId());
        root.addView(langSp);
        fillLanguages();

        button("Save Rule", new View.OnClickListener() {
            @Override public void onClick(View v) { saveRule(); }
        });
        button("Export Rules", new View.OnClickListener() {
            @Override public void onClick(View v) { exportRules(); }
        });
        button("Import Rules", new View.OnClickListener() {
            @Override public void onClick(View v) { importRules(); }
        });
        button("Share Rules File", new View.OnClickListener() {
            @Override public void onClick(View v) { shareRules(); }
        });

        listHeading = heading("Saved rules");
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox);

        setContentView(sv);

        if (savedInstanceState == null) handleIncoming(getIntent());

        io.execute(new Runnable() {
            @Override public void run() {
                WordRules.load(getFilesDir());
                WordsTextFile.write(getApplicationContext());
            }
        });

        if (WordRules.isLoaded()) {
            refreshList();
        } else {
            listHeading.setText("Saved rules (loading)");
            io.execute(new Runnable() {
                @Override public void run() {
                    WordRules.load(getFilesDir());
                    runOnUiThread(new Runnable() { @Override public void run() { refreshList(); } });
                }
            });
        }
    }

    @Override
    protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }

    // ---------------- language selector ----------------

    /** Urdu and Arabic first, then every other language that has an engine chosen. */
    private void fillLanguages() {
        choices.clear();
        choices.add(Lang.UR);
        choices.add(Lang.AR);
        for (Lang l : Lang.EVERY) {
            if (l == Lang.UR || l == Lang.AR) continue;
            if (Prefs.langActive(this, l) && !Prefs.engine(this, l).isEmpty()) choices.add(l);
        }
        List<String> names = new ArrayList<>();
        for (Lang l : choices) names.add(l.name);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        langSp.setAdapter(ad);
        langSp.setSelection(1);   // Arabic: the usual case is an Arabic word read by the Urdu voice
        langSp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
    }

    private static String langName(String code) {
        Lang l = Lang.byCodeAny(code);
        return l == null ? code : l.name;
    }

    // ---------------- save / edit / delete ----------------

    private void saveRule() {
        if (!WordRules.isLoaded()) { say("Rules are still loading. Please try again in a moment."); return; }
        String raw = wordBox.getText().toString().trim();
        if (raw.isEmpty()) { say("Enter or paste a word first."); wordBox.requestFocus(); return; }
        int pos = langSp.getSelectedItemPosition();
        if (pos < 0 || pos >= choices.size()) { say("Select a voice language first."); return; }
        Lang lang = choices.get(pos);

        String[] parts = raw.split("\\s+");
        int added = 0, updated = 0, refused = 0;
        String first = null;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            int r = WordRules.put(part, lang.code);
            if (r == 1) added++;
            else if (r == 2) updated++;
            else refused++;
            if (r != 0 && first == null) first = WordRules.clean(part);
        }
        if (added + updated == 0) { say("Nothing was saved. The text needs at least one letter."); return; }
        if (editingWord != null && first != null && !editingWord.equals(first) && parts.length == 1) {
            WordRules.remove(editingWord);
        }
        editingWord = null;
        saveRules();
        wordBox.setText("");
        refreshList();
        String msg;
        if (added + updated == 1) msg = "Rule saved: " + first + " - " + lang.name + ".";
        else msg = "Saved " + (added + updated) + " rules for " + lang.name + ".";
        if (refused > 0) msg += " " + refused + " could not be saved.";
        say(msg);
    }

    /** Saves the rules, then the readable copy in Documents/SwiftTTS. */
    private void saveRules() {
        if (Build.VERSION.SDK_INT < 29 && !legacyWriteAllowed()) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        }
        io.execute(new Runnable() {
            @Override public void run() {
                WordRules.save();
                if (!WordsTextFile.write(getApplicationContext())) {
                    DebugLog.add("words text file was not written");
                }
            }
        });
    }

    private void refreshList() {
        listBox.removeAllViews();
        final List<WordRules.Rule> rules = WordRules.all();
        listHeading.setText("Saved rules (" + rules.size() + ")");
        if (rules.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("No rules saved yet.");
            none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            listBox.addView(none);
            return;
        }
        int shown = Math.min(rules.size(), LIST_LIMIT);
        for (int i = 0; i < shown; i++) {
            final WordRules.Rule r = rules.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));

            TextView tv = new TextView(this);
            tv.setText(r.word + " - " + langName(r.lang));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            tv.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            row.addView(tv);

            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            Button edit = new Button(this);
            edit.setText("Edit");
            edit.setAllCaps(false);
            edit.setMinHeight(dp(48));
            edit.setContentDescription("Edit rule for " + r.word);
            edit.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { startEdit(r); }
            });
            Button del = new Button(this);
            del.setText("Delete");
            del.setAllCaps(false);
            del.setMinHeight(dp(48));
            del.setContentDescription("Delete rule for " + r.word);
            del.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { deleteRule(r); }
            });
            btns.addView(edit, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            btns.addView(del, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(btns);
            listBox.addView(row);
        }
        if (rules.size() > shown) {
            TextView more = new TextView(this);
            more.setText("Showing the first " + shown + " of " + rules.size() + " rules. All of them are in use.");
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            listBox.addView(more);
        }
    }

    private void startEdit(WordRules.Rule r) {
        editingWord = r.word;
        wordBox.setText(r.word);
        wordBox.setSelection(wordBox.getText().length());
        for (int i = 0; i < choices.size(); i++) {
            if (choices.get(i).code.equals(r.lang)) { langSp.setSelection(i); break; }
        }
        wordBox.requestFocus();
        say("Editing " + r.word + ". Change the word or the voice language, then press Save Rule.");
    }

    private void deleteRule(WordRules.Rule r) {
        if (WordRules.remove(r.word)) {
            saveRules();
            if (r.word.equals(editingWord)) { editingWord = null; wordBox.setText(""); }
            refreshList();
            say("Rule deleted: " + r.word + ".");
        }
    }

    // ---------------- export ----------------

    private boolean legacyWriteAllowed() {
        if (Build.VERSION.SDK_INT >= 29) return true;
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void exportRules() {
        if (!WordRules.isLoaded()) { say("Rules are still loading. Please try again in a moment."); return; }
        if (Build.VERSION.SDK_INT >= 23 && !legacyWriteAllowed()) {
            pendingExport = true;
            say("Allow storage access so the file can be saved in the Downloads folder.");
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        final String json = WordRules.toJson();
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    writeToDownloads(json.getBytes(StandardCharsets.UTF_8));
                    sayLater("Rules exported to " + EXPORT_SHOWN_PATH + ". Open the Downloads folder, then the SwiftTTS folder.");
                } catch (Throwable t) {
                    DebugLog.add("export rules failed: " + t);
                    sayLater("The rules file could not be saved in Downloads. You can use Share Rules File instead.");
                }
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_STORAGE) return;
        boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (ok) io.execute(new Runnable() { @Override public void run() { WordsTextFile.write(getApplicationContext()); } });
        if (pendingExport) {
            pendingExport = false;
            if (ok) exportRules();
            else say("Storage access was not allowed, so the file was not exported. You can use Share Rules File instead.");
        }
    }

    /** Android 10 and newer: MediaStore.Downloads (no permission needed). Older Android: the public Downloads folder. */
    private void writeToDownloads(byte[] data) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = getContentResolver();
            Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            String rel = Environment.DIRECTORY_DOWNLOADS + "/" + EXPORT_FOLDER;
            Uri target = null;
            Cursor c = null;
            try {
                c = cr.query(coll, new String[]{MediaStore.MediaColumns._ID},
                        MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                        new String[]{RulesShareProvider.NAME, rel + "%"}, null);
                if (c != null && c.moveToFirst()) target = ContentUris.withAppendedId(coll, c.getLong(0));
            } catch (Throwable ignored) {
                target = null;
            } finally {
                if (c != null) c.close();
            }
            boolean done = false;
            if (target != null) {
                // the file from an earlier export is written again (same name, no copies)
                try {
                    OutputStream os = cr.openOutputStream(target, "wt");
                    if (os != null) { try { os.write(data); } finally { os.close(); } done = true; }
                } catch (Throwable ignored) {
                    done = false;
                }
            }
            if (!done) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, RulesShareProvider.NAME);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
                Uri u = cr.insert(coll, v);
                if (u == null) throw new java.io.IOException("MediaStore refused the file");
                OutputStream os = cr.openOutputStream(u, "wt");
                if (os == null) throw new java.io.IOException("could not open the file");
                try { os.write(data); } finally { os.close(); }
            }
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), EXPORT_FOLDER);
            if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("could not make the folder");
            File f = new File(dir, RulesShareProvider.NAME);
            FileOutputStream os = new FileOutputStream(f);
            try { os.write(data); } finally { os.close(); }
            try {
                android.media.MediaScannerConnection.scanFile(this, new String[]{f.getAbsolutePath()},
                        new String[]{"application/json"}, null);
            } catch (Throwable ignored) { }
        }
    }

    // ---------------- share ----------------

    private void shareRules() {
        if (!WordRules.isLoaded()) { say("Rules are still loading. Please try again in a moment."); return; }
        if (WordRules.size() == 0) { say("There are no rules to share yet. Save a rule first."); return; }
        final String json = WordRules.toJson();
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    File f = RulesShareProvider.shareFile(WordRulesActivity.this);
                    FileOutputStream os = new FileOutputStream(f);
                    try { os.write(json.getBytes(StandardCharsets.UTF_8)); } finally { os.close(); }
                    runOnUiThread(new Runnable() { @Override public void run() { openShareSheet(); } });
                } catch (Throwable t) {
                    DebugLog.add("share rules failed: " + t);
                    sayLater("The rules file could not be prepared for sharing.");
                }
            }
        });
    }

    private void openShareSheet() {
        try {
            Uri uri = RulesShareProvider.uri(this);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/json");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, "Swift TTS voice rules");
            send.setClipData(ClipData.newRawUri("", uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share Rules File"));
            say("Choose an app to send the rules file.");
        } catch (Throwable t) {
            say("No app was found that can receive the file.");
        }
    }

    // ---------------- import ----------------

    private void importRules() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "*/*"});
            startActivityForResult(i, REQ_IMPORT);
            say("Choose the rules file. You can open Downloads, WhatsApp, Telegram or any folder.");
        } catch (Throwable t) {
            say("The phone's file picker could not be opened.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) { say("No file was chosen."); return; }
        importFromUri(data.getData(), false);
    }

    /**
     * "Open with" / "Share" from WhatsApp, Telegram or a file manager: a rules file that someone sent is imported here.
     * Your own rules are kept; the rules of the file are added, and a word that is in both gets the voice of the file.
     */
    private void handleIncoming(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(action)) {
            uri = streamOf(intent);
        }
        if (uri == null) return;
        setIntent(new Intent());   // a turned screen must not import the same file again
        importFromUri(uri, true);
    }

    @SuppressWarnings("deprecation")
    private Uri streamOf(Intent intent) {
        Uri u = null;
        try { u = intent.getParcelableExtra(Intent.EXTRA_STREAM); } catch (Throwable ignored) { }
        if (u == null) {
            try {
                ClipData cd = intent.getClipData();
                if (cd != null && cd.getItemCount() > 0) u = cd.getItemAt(0).getUri();
            } catch (Throwable ignored) { }
        }
        return u;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncoming(intent);
    }

    private void importFromUri(final Uri uri, final boolean fromOtherApp) {
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    WordRules.load(getFilesDir());
                    InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) { sayLater("That file could not be opened."); return; }
                    byte[] bytes = WordRules.readAll(in, WordRules.MAX_IMPORT_BYTES);
                    if (bytes == null) { sayLater("That file is too big to be a rules file. Nothing was changed."); return; }
                    String text = new String(bytes, StandardCharsets.UTF_8);
                    if (BackupCodec.looksLikeBackup(text)) {
                        sayLater("This is a settings backup, not a rules file. Use Restore Settings in the Settings tab, under Backup and Restore. Nothing was changed.");
                        return;
                    }
                    WordRules.ImportResult res = WordRules.importJson(text);
                    if (!res.valid) {
                        sayLater("This is not a valid Swift TTS rules file. Nothing was changed.");
                        return;
                    }
                    WordRules.save();
                    WordsTextFile.write(getApplicationContext());
                    final String msg = "Imported " + (res.added + res.updated) + " rules: " + res.added + " new, "
                            + res.updated + " updated" + (res.skipped > 0 ? ", " + res.skipped + " skipped" : "") + ". "
                            + "Your own rules were kept"
                            + (fromOtherApp ? ", and the rules you received were added. A word that was in both now follows the received file." : ".");
                    runOnUiThread(new Runnable() {
                        @Override public void run() { refreshList(); say(msg); }
                    });
                } catch (Throwable t) {
                    DebugLog.add("import rules failed: " + t);
                    sayLater("The file could not be read. Nothing was changed.");
                }
            }
        });
    }
}
