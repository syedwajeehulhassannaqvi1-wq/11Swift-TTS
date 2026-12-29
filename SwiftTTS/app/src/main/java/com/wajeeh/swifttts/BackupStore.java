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
 * with MediaStore (no permission needed), Android 9 and older with the storage permission. The place of the backup is
 * remembered: the next backup writes over that file (after a warning) and Restore reads it at once.
 */
final class BackupStore {
    private BackupStore() { }

    static final String FOLDER = "TTS Backup";
    static final String SHOWN_PATH = "Internal storage, Download, " + FOLDER;
    private static final String PREFIX = "TTS Backup ";
    private static final String NEW_NAME = "TTS Backup.json";
    private static final String SAFETY_FILE = "settings_before_restore.json";
    private static final long MAX_BYTES = 16L * 1024 * 1024;
    /** Where files are on THIS phone. Kept apart from the settings, so a backup or a restore never changes it. */
    static final String PLACES = "file_places";

    /** The remembered backup file. uri is empty on Android 9 and older (the path is used there). */
    static final class Place {
        final String uri;
        final String path;
        Place(String uri, String path) { this.uri = uri; this.path = path; }
    }

    static Place remembered(Context c) {
        SharedPreferences p = c.getSharedPreferences(PLACES, Context.MODE_PRIVATE);
        Place place = new Place(p.getString("backup.uri", ""), p.getString("backup.path", ""));
        return place.uri.isEmpty() && place.path.isEmpty() ? null : place;
    }

    static void remember(Context c, Place place) {
        c.getSharedPreferences(PLACES, Context.MODE_PRIVATE).edit()
                .putString("backup.uri", place.uri).putString("backup.path", place.path).apply();
    }

    private static InputStream open(Context c, Place p) throws IOException {
        if (p.uri.isEmpty()) return new FileInputStream(p.path);
        InputStream in = c.getContentResolver().openInputStream(Uri.parse(p.uri));
        if (in == null) throw new IOException("could not open the file");
        return in;
    }

    /** False if the file was deleted or may not be opened any more. */
    static boolean exists(Context c, Place p) {
        try (InputStream in = open(c, p)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static BackupCodec.Snapshot read(Context c, Place p) throws IOException {
        return read(open(c, p));
    }

    /** The full path of a file the phone knows by a uri, as far as the phone tells it; else its name. */
    static Place placeOf(Context c, Uri uri) {
        String path = null;
        try {
            String authority = uri.getAuthority();
            if ("com.android.externalstorage.documents".equals(authority)
                    || "com.android.providers.downloads.documents".equals(authority)) {
                String id = android.provider.DocumentsContract.getDocumentId(uri);
                if (id.startsWith("primary:")) path = "/storage/emulated/0/" + id.substring(8);
                else if (id.startsWith("raw:")) path = id.substring(4);
                else if (authority.startsWith("com.android.externalstorage") && id.indexOf(':') > 0) {
                    path = "/storage/" + id.replaceFirst(":", "/");
                }
            }
        } catch (Throwable ignored) { }
        if (path == null) path = column(c, uri, "media".equals(uri.getAuthority())
                ? MediaStore.MediaColumns.DATA : MediaStore.MediaColumns.DISPLAY_NAME);
        return new Place(uri.toString(), path == null ? uri.toString() : path);
    }

    private static String column(Context c, Uri uri, String name) {
        try (Cursor q = c.getContentResolver().query(uri, new String[]{name}, null, null, null)) {
            if (q != null && q.moveToFirst()) return q.getString(0);
        } catch (Throwable ignored) { }
        return null;
    }

    static Place placeOf(Context c, Item item) {
        return item.uri != null ? placeOf(c, item.uri) : new Place("", item.file.getAbsolutePath());
    }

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
        if (!WordRules.replaceAll(s.rules)) return false;
        WordsTextFile.write(c);
        return true;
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

    /**
     * Saves the backup and remembers where. There is only one backup file: with a place the old file there is written
     * over, and every other backup file is deleted, but only after the new one has been saved completely.
     */
    static Place save(Context c, Place over) throws IOException {
        byte[] data = BackupCodec.encode(capture(c)).getBytes(StandardCharsets.UTF_8);
        if (over != null) {
            try {
                overwrite(c, over, data);
                remember(c, over);
                oldFileLeft = !removeOthers(c, over, null);
                return over;
            } catch (SecurityException e) {
                DebugLog.add("backup: the old file may not be written, making a new one: " + e);
            }
        }
        Place made = Build.VERSION.SDK_INT >= 29 ? saveMediaStore(c, NEW_NAME, data) : saveFile(c, data);
        remember(c, made);
        oldFileLeft = !removeOthers(c, made, over);
        return made;
    }

    /** True if the last backup could not delete an old backup file. */
    static volatile boolean oldFileLeft;

    private static boolean isBackupName(String name) {
        return name != null && name.startsWith("TTS Backup") && name.endsWith(".json");
    }

    /** True if the listed file may be the kept one. In doubt it is true, so that the new backup is never deleted. */
    private static boolean isSame(Context c, Item item, Place keep) {
        if (item.uri != null && item.uri.toString().equals(keep.uri)) return true;
        String path = item.uri == null ? item.file.getAbsolutePath()
                : column(c, item.uri, MediaStore.MediaColumns.DATA);
        if (keep.path.startsWith("/") && path != null) return path.equalsIgnoreCase(keep.path);
        // only the name of the kept file is known (or not even that)
        return keep.path.contains("://") || item.name.equalsIgnoreCase(new File(keep.path).getName());
    }

    /** Deletes all backup files except the kept one. False if one of them could not be deleted. */
    private static boolean removeOthers(Context c, Place keep, Place old) {
        boolean all = true;
        for (Item item : list(c)) {
            if (!isBackupName(item.name) || isSame(c, item, keep)) continue;
            try {
                boolean gone = item.uri != null ? c.getContentResolver().delete(item.uri, null, null) > 0
                        : item.file.delete();
                if (!gone) all = false;
            } catch (Exception e) {
                all = false;
                DebugLog.add("backup: an old file was not deleted: " + e);
            }
        }
        // the remembered file may be somewhere else (chosen with the file picker)
        if (old != null && !old.uri.equals(keep.uri) && !old.path.equalsIgnoreCase(keep.path) && exists(c, old)) {
            try {
                boolean gone = old.uri.isEmpty() ? new File(old.path).delete()
                        : android.provider.DocumentsContract.deleteDocument(c.getContentResolver(), Uri.parse(old.uri));
                if (!gone) all = false;
            } catch (Exception e) {
                all = false;
                DebugLog.add("backup: the old file was not deleted: " + e);
            }
        }
        return all;
    }

    /** Writes over the old backup. If that goes wrong, the old content is put back. */
    private static void overwrite(Context c, Place p, byte[] data) throws IOException {
        byte[] old = WordRules.readAll(open(c, p), MAX_BYTES);
        if (old == null) throw new IOException("the old file is too big");
        boolean done = false;
        try {
            write(c, p, data);
            if (!java.util.Arrays.equals(data, WordRules.readAll(open(c, p), MAX_BYTES))) {
                throw new IOException("the file was not written completely");
            }
            done = true;
        } finally {
            if (!done) {
                try { write(c, p, old); } catch (Exception e) { DebugLog.add("backup: old file not put back: " + e); }
            }
        }
    }

    private static void write(Context c, Place p, byte[] data) throws IOException {
        if (p.uri.isEmpty()) {
            try (FileOutputStream out = new FileOutputStream(p.path)) {
                out.write(data);
                out.getFD().sync();
            }
        } else {
            try (OutputStream out = c.getContentResolver().openOutputStream(Uri.parse(p.uri), "wt")) {
                if (out == null) throw new IOException("could not open the file");
                out.write(data);
            }
        }
    }

    private static Place saveFile(Context c, byte[] data) throws IOException {
        File dir = legacyDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("could not make the folder");
        File f = new File(dir, NEW_NAME);
        // a file this installation does not remember is never written over
        for (int i = 2; f.exists(); i++) f = new File(dir, "TTS Backup (" + i + ").json");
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
        return new Place("", f.getAbsolutePath());
    }

    private static Place saveMediaStore(Context c, String name, byte[] data) throws IOException {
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
        // the phone may have changed the name (a file of that name from an earlier installation)
        String path = column(c, u, MediaStore.MediaColumns.DATA);
        if (path == null) path = "/storage/emulated/0/" + Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/" + name;
        return new Place(u.toString(), path);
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
