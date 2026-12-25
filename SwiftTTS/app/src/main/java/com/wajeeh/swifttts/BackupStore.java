package com.wajeeh.swifttts;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Takes, saves, lists and restores settings backups.
 *
 * Backups are files in Internal storage, Download/TTS Backup: they stay when the app is removed. Android 10+ writes them
 * with MediaStore (no permission needed), Android 9 and older with the storage permission. Every backup has its own
 * date and time in its name, and an existing file is never written over.
 */
final class BackupStore {
    private BackupStore() { }

    static final String FOLDER = "TTS Backup";
    static final String SHOWN_PATH = "Internal storage, Download, " + FOLDER;
    private static final String PREFIX = "TTS Backup ";
    private static final String SAFETY_FILE = "settings_before_restore.json";
    private static final long MAX_BYTES = 16L * 1024 * 1024;

    static final class Item {
        final String name;
        final Uri uri;    // Android 10+
        final File file;  // Android 9 and older
        Item(String name, Uri uri, File file) { this.name = name; this.uri = uri; this.file = file; }
    }

    // ---------------- the current settings ----------------

    static BackupCodec.Snapshot capture(Context c) {
        Map<String, Object> settings = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : Prefs.store(c).getAll().entrySet()) {
            if (!BackupCodec.isDeviceState(e.getKey()) && e.getValue() != null) settings.put(e.getKey(), e.getValue());
        }
        WordRules.load(c.getFilesDir());
        String version = "";
        try { version = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Throwable ignored) { }
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        return new BackupCodec.Snapshot(settings, WordRules.all(), now, version == null ? "" : version);
    }

    // ---------------- restore ----------------

    /**
     * Replaces all settings and rules with those of the backup. The current ones are saved first (inside the app); if that
     * fails nothing is changed, and if the restore itself fails they are put back.
     */
    static void restore(Context c, BackupCodec.Snapshot target) throws IOException {
        BackupCodec.Snapshot before = capture(c);
        // restoring what is already active must not replace the older safety copy with the same settings
        if (!before.sameContent(target)) writeSafety(c, BackupCodec.encode(before));
        boolean ok = false;
        try {
            ok = apply(c, target);
        } finally {
            if (!ok) apply(c, before);
        }
        if (!ok) throw new IOException("the settings could not be written");
    }

    private static boolean apply(Context c, BackupCodec.Snapshot s) {
        SharedPreferences sp = Prefs.store(c);
        SharedPreferences.Editor e = sp.edit();
        int savedVolume = Prefs.savedCallVolume(c);
        e.clear();
        for (Map.Entry<String, Object> x : s.settings.entrySet()) put(e, x.getKey(), x.getValue());
        // the one-time update steps of Prefs must never change restored values later
        e.putBoolean("defaults36.init", true);
        e.putBoolean("sound.v2.init", true);
        e.putBoolean("shown.init", true);
        if (savedVolume >= 0) e.putInt("callvolume.saved", savedVolume);
        if (!e.commit()) return false;
        WordRules.load(c.getFilesDir());
        return WordRules.replaceAll(s.rules);
    }

    @SuppressWarnings("unchecked")
    private static void put(SharedPreferences.Editor e, String key, Object v) {
        if (v instanceof Boolean) e.putBoolean(key, (Boolean) v);
        else if (v instanceof Integer) e.putInt(key, (Integer) v);
        else if (v instanceof Long) e.putLong(key, (Long) v);
        else if (v instanceof Float) e.putFloat(key, (Float) v);
        else if (v instanceof String) e.putString(key, (String) v);
        else if (v instanceof java.util.Set) e.putStringSet(key, (java.util.Set<String>) v);
    }

    static boolean hasSafety(Context c) {
        return new File(c.getFilesDir(), SAFETY_FILE).isFile();
    }

    static BackupCodec.Snapshot readSafety(Context c) throws IOException {
        return read(new FileInputStream(new File(c.getFilesDir(), SAFETY_FILE)));
    }

    private static void writeSafety(Context c, String text) throws IOException {
        File f = new File(c.getFilesDir(), SAFETY_FILE);
        File tmp = new File(c.getFilesDir(), SAFETY_FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) throw new IOException("could not keep the current settings");
    }

    // ---------------- backup files ----------------

    static boolean needsPermission(Context c) {
        return Build.VERSION.SDK_INT < 29 && c.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @SuppressWarnings("deprecation")
    private static File legacyDir() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER);
    }

    /** Writes a new backup file and returns its name. */
    static String save(Context c) throws IOException {
        byte[] data = BackupCodec.encode(capture(c)).getBytes(StandardCharsets.UTF_8);
        String base = PREFIX + new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(new Date());
        if (Build.VERSION.SDK_INT >= 29) return saveMediaStore(c, base + ".json", data);

        File dir = legacyDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("could not make the folder");
        File f = new File(dir, base + ".json");
        for (int i = 2; f.exists(); i++) f = new File(dir, base + " (" + i + ").json");
        boolean done = false;
        try {
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(data);
                out.getFD().sync();
            }
            done = true;
        } finally {
            if (!done) f.delete();
        }
        try {
            android.media.MediaScannerConnection.scanFile(c, new String[]{f.getAbsolutePath()},
                    new String[]{"application/json"}, null);
        } catch (Throwable ignored) { }
        return f.getName();
    }

    private static String saveMediaStore(Context c, String name, byte[] data) throws IOException {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("the phone refused the file");
        boolean done = false;
        try {
            try (OutputStream out = cr.openOutputStream(u, "w")) {
                if (out == null) throw new IOException("could not open the file");
                out.write(data);
            }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (cr.update(u, ready, null, null) < 1) throw new IOException("could not finish the file");
            done = true;
        } finally {
            if (!done) cr.delete(u, null, null);
        }
        // the phone may have changed the name (a second backup in the same second)
        try (Cursor q = cr.query(u, new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst()) return q.getString(0);
        } catch (Throwable ignored) { }
        return name;
    }

    /**
     * The backups this installation can see, newest first. On Android 10+ an app that was installed again (or a new phone)
     * cannot see older files by itself; they are chosen with the phone's file picker.
     */
    static List<Item> list(Context c) {
        List<Item> out = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 29) {
            Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            try (Cursor q = c.getContentResolver().query(coll,
                    new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME},
                    MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                    new String[]{Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "%"}, null)) {
                while (q != null && q.moveToNext()) {
                    String name = q.getString(1);
                    if (name != null && name.endsWith(".json")) {
                        out.add(new Item(name, ContentUris.withAppendedId(coll, q.getLong(0)), null));
                    }
                }
            } catch (Throwable t) {
                DebugLog.add("backup list failed: " + t);
            }
        } else if (!needsPermission(c)) {
            File[] files = legacyDir().listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile() && f.getName().endsWith(".json")) out.add(new Item(f.getName(), null, f));
                }
            }
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) { return b.name.compareTo(a.name); }
        });
        return out;
    }

    /** "22 December 2026, 2:30:05 PM" for the list, read well by a screen reader; other file names are shown as they are. */
    static String label(String name) {
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US);
            in.setLenient(false);
            Date d = in.parse(name.substring(PREFIX.length(), PREFIX.length() + 19));
            String rest = name.substring(PREFIX.length() + 19).replace(".json", "").trim();
            return "Backup of " + new SimpleDateFormat("d MMMM yyyy, h:mm:ss a", Locale.US).format(d)
                    + (rest.isEmpty() ? "" : " " + rest);
        } catch (Exception e) {
            return name;
        }
    }

    static BackupCodec.Snapshot read(Context c, Item item) throws IOException {
        return item.uri != null ? read(c, item.uri) : read(new FileInputStream(item.file));
    }

    static BackupCodec.Snapshot read(Context c, Uri uri) throws IOException {
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("could not open the file");
        return read(in);
    }

    private static BackupCodec.Snapshot read(InputStream in) throws IOException {
        byte[] data = WordRules.readAll(in, MAX_BYTES);
        if (data == null) throw new IllegalArgumentException("file too big");
        return BackupCodec.decode(new String(data, StandardCharsets.UTF_8));
    }
}
