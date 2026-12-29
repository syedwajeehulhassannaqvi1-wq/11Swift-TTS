package com.wajeeh.swifttts;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * A readable copy of the Word Voice Rules in Documents/SwiftTTS/swift_tts_words.txt, one "word - language" per line.
 * It is written again after every change. The app never reads it; the rules themselves stay where they were.
 */
final class WordsTextFile {
    private WordsTextFile() { }

    static final String NAME = "swift_tts_words.txt";
    static final String FOLDER = "SwiftTTS";
    private static final String KEY = "words.uri";

    /** Call from a background thread. Never throws; false if the file could not be written. */
    static synchronized boolean write(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences(BackupStore.PLACES, Context.MODE_PRIVATE);
            String old = sp.getString(KEY, "");
            java.util.List<WordRules.Rule> rules = WordRules.all();
            if (rules.isEmpty() && old.isEmpty()) return true;   // nothing was ever added: no file is made
            StringBuilder sb = new StringBuilder("\uFEFF");
            for (WordRules.Rule r : rules) {
                Lang l = Lang.byCodeAny(r.lang);
                sb.append(r.word).append(" - ").append(l == null ? r.lang : l.name).append('\n');
            }
            byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
            if (Build.VERSION.SDK_INT >= 29) writeMediaStore(c, sp, old, data);
            else writeFile(c, sp, data);
            return true;
        } catch (Throwable t) {
            DebugLog.add("words text file: " + t);
            return false;
        }
    }

    private static void writeMediaStore(Context c, SharedPreferences sp, String old, byte[] data) throws IOException {
        ContentResolver cr = c.getContentResolver();
        if (!old.isEmpty()) {
            try (OutputStream out = cr.openOutputStream(Uri.parse(old), "wt")) {
                if (out != null) {
                    out.write(data);
                    return;
                }
            } catch (Exception gone) {
                // the file was deleted by the user: a new one is made below
            }
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, NAME);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/" + FOLDER);
        Uri u = cr.insert(MediaStore.Files.getContentUri("external"), v);
        if (u == null) throw new IOException("the phone refused the file");
        try (OutputStream out = cr.openOutputStream(u, "wt")) {
            if (out == null) throw new IOException("could not open the file");
            out.write(data);
        }
        sp.edit().putString(KEY, u.toString()).apply();
    }

    @SuppressWarnings("deprecation")
    private static void writeFile(Context c, SharedPreferences sp, byte[] data) throws IOException {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), FOLDER);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("could not make the folder");
        File f = new File(dir, NAME);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
        sp.edit().putString(KEY, f.getAbsolutePath()).apply();
        try {
            android.media.MediaScannerConnection.scanFile(c, new String[]{f.getAbsolutePath()},
                    new String[]{"text/plain"}, null);
        } catch (Throwable ignored) { }
    }
}
