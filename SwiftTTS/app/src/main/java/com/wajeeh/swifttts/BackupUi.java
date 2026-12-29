package com.wajeeh.swifttts;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.view.View;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The dialogs and spoken messages of the Backup and Restore buttons. */
final class BackupUi {
    static final int REQ_PERMISSION_BACKUP = 21;
    static final int REQ_PERMISSION_RESTORE = 22;
    static final int REQ_PICK_FILE = 23;

    private final Activity activity;
    private final View root;
    private boolean busy;
    private boolean otherOptions;   // the permission was asked for "Other restore options"

    BackupUi(Activity activity, View root) {
        this.activity = activity;
        this.root = root;
    }

    // ---------------- backup ----------------

    void backup() {
        if (BackupStore.needsPermission(activity)) {
            activity.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERMISSION_BACKUP);
            return;
        }
        if (busy) return;
        BackupStore.Place old = BackupStore.remembered(activity);
        if (old != null && !BackupStore.exists(activity, old)) old = null;
        // older backup files are deleted too, so warn also when none is remembered
        if (old == null && BackupStore.list(activity).isEmpty()) {
            create(null);
            return;
        }
        final BackupStore.Place over = old;
        new AlertDialog.Builder(activity)
                .setTitle("Warning: the old backup will be replaced")
                .setMessage("A backup already exists" + (over != null ? ": " + over.path : "") + ". If you continue, "
                        + "the current settings are saved and the old backup is removed. Only one backup file is kept.")
                .setPositiveButton("Overwrite", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { create(over); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void create(final BackupStore.Place over) {
        if (busy) return;
        busy = true;
        say("Creating the backup. Please wait.");
        run(new Runnable() {
            @Override public void run() {
                try {
                    BackupStore.Place saved = BackupStore.save(activity.getApplicationContext(), over);
                    done("Backup successful", "All settings were saved in: " + saved.path
                            + (over != null && saved != over
                            ? ". The old file could not be written, so a new file was made." : "")
                            + (BackupStore.oldFileLeft
                            ? ". An old backup file could not be deleted. Please delete it yourself." : ""), null);
                } catch (Throwable t) {
                    DebugLog.add("backup failed: " + t);
                    done("Backup failed", "The backup could not be saved. Check that the phone has free space, "
                            + "then try again.", null);
                }
            }
        });
    }

    // ---------------- restore: choose ----------------

    /** Restores the remembered backup at once. Without one, the list is shown. */
    void restore() {
        otherOptions = false;
        if (BackupStore.needsPermission(activity)) {
            activity.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERMISSION_RESTORE);
            return;
        }
        restoreRemembered();
    }

    /** An older backup, another file, or the settings from before the last restore. */
    void otherRestoreOptions() {
        otherOptions = true;
        if (BackupStore.needsPermission(activity)) {
            activity.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERMISSION_RESTORE);
            return;
        }
        showList();
    }

    private void restoreRemembered() {
        if (busy) return;
        final BackupStore.Place place = BackupStore.remembered(activity);
        if (place == null) {
            showList();
            return;
        }
        busy = true;
        run(new Runnable() {
            @Override public void run() {
                if (!BackupStore.exists(activity, place)) {
                    ui(new Runnable() {
                        @Override public void run() {
                            busy = false;
                            say("The backup was not found at " + place.path + ". Choose a backup.");
                            showList();
                        }
                    });
                    return;
                }
                try {
                    final BackupCodec.Snapshot s = BackupStore.read(activity, place);
                    ui(new Runnable() {
                        @Override public void run() { busy = false; apply(s, null); }
                    });
                } catch (Throwable t) {
                    DebugLog.add("restore: could not read: " + t);
                    done("Restore failed", "The file " + place.path + " is not a valid Swift TTS backup. Nothing was "
                            + "changed. Use Other restore options to choose another one.", null);
                }
            }
        });
    }

    /** The answer to the storage permission (Android 9 and older only). */
    void onPermission(int requestCode, int[] results) {
        boolean granted = results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (requestCode == REQ_PERMISSION_BACKUP) {
            if (granted) backup();
            else done("Backup failed", "Storage permission was not allowed, so the backup file cannot be saved.", null);
        } else if (requestCode == REQ_PERMISSION_RESTORE) {
            // without the permission a file can still be chosen with the file picker
            if (granted && !otherOptions) restoreRemembered();
            else showList();
        }
    }

    private void showList() {
        if (busy) return;
        busy = true;
        run(new Runnable() {
            @Override public void run() {
                final List<BackupStore.Item> items = BackupStore.list(activity.getApplicationContext());
                ui(new Runnable() {
                    @Override public void run() { busy = false; listDialog(items); }
                });
            }
        });
    }

    private void listDialog(final List<BackupStore.Item> items) {
        final boolean undo = BackupStore.hasSafety(activity);
        final List<String> labels = new ArrayList<>();
        for (BackupStore.Item i : items) labels.add(BackupStore.label(i.name));
        labels.add("Choose a backup file from the phone");
        if (undo) labels.add("Bring back the settings from before the last restore");
        new AlertDialog.Builder(activity)
                .setTitle(items.isEmpty() ? "No backup listed. Choose a file." : "Choose a backup")
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which < items.size()) load(labels.get(which), items.get(which), null);
                        else if (which == items.size()) pickFile();
                        else load("the settings from before the last restore", null, null);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pickFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            activity.startActivityForResult(i, REQ_PICK_FILE);
            say("Choose the backup file. Look in Download, TTS Backup.");
        } catch (Throwable t) {
            done("Restore failed", "The phone's file picker could not be opened.", null);
        }
    }

    void onFilePicked(int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            say("No file was chosen. Nothing was changed.");
            return;
        }
        // keep the right to open (and write over) this file later, also after the phone restarts
        Uri uri = data.getData();
        try {
            activity.getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException readOnly) {
            try {
                activity.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) { }
        }
        load("the chosen file", null, uri);
    }

    // ---------------- restore: check, confirm, apply ----------------

    /** Reads and checks the chosen backup (item, uri, or with both null the safety copy), then asks before restoring. */
    private void load(final String what, final BackupStore.Item item, final Uri uri) {
        if (busy) return;
        busy = true;
        run(new Runnable() {
            @Override public void run() {
                try {
                    final BackupCodec.Snapshot s = item != null ? BackupStore.read(activity, item)
                            : uri != null ? BackupStore.read(activity, uri) : BackupStore.readSafety(activity);
                    final BackupStore.Place from = item != null ? BackupStore.placeOf(activity, item)
                            : uri != null ? BackupStore.placeOf(activity, uri) : null;
                    ui(new Runnable() {
                        @Override public void run() { busy = false; confirm(what, s, from); }
                    });
                } catch (Throwable t) {
                    DebugLog.add("restore: could not read: " + t);
                    done("Restore failed", "This file could not be read or is not a valid Swift TTS backup. "
                            + "Nothing was changed.", null);
                }
            }
        });
    }

    private void confirm(String what, final BackupCodec.Snapshot s, final BackupStore.Place from) {
        new AlertDialog.Builder(activity)
                .setTitle("Restore settings?")
                .setMessage("Restore " + what + ", saved on " + s.created + "? All current settings and Word Voice Rules "
                        + "will be replaced. A copy of the current ones is kept first.")
                .setPositiveButton("Restore", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { apply(s, from); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** from: the file to remember after a successful restore, or null. */
    private void apply(final BackupCodec.Snapshot s, final BackupStore.Place from) {
        if (busy) return;
        busy = true;
        say("Restoring the settings. Please wait.");
        run(new Runnable() {
            @Override public void run() {
                try {
                    BackupStore.restore(activity.getApplicationContext(), s);
                    if (from != null) BackupStore.remember(activity.getApplicationContext(), from);
                    // the services must follow even if this screen was closed or turned in the meantime
                    activity.runOnUiThread(new Runnable() {
                        @Override public void run() { applyToRunningApp(activity.getApplicationContext()); }
                    });
                    ui(new Runnable() {
                        @Override public void run() {
                            String missing = missingEngines();
                            done("Restore successful", "All settings were restored." + (missing.isEmpty() ? ""
                                    : " These languages use a voice engine that is not installed on this phone: " + missing
                                    + ". Install the engine, or choose another one in the Voices tab."),
                                    new Runnable() { @Override public void run() { activity.recreate(); } });
                        }
                    });
                } catch (Throwable t) {
                    DebugLog.add("restore failed: " + t);
                    done("Restore failed", "The settings could not be restored. Check that the phone has free space, "
                            + "then try again. If a setting looks changed, press Restore Settings and choose "
                            + "Bring back the settings from before the last restore.",
                            new Runnable() { @Override public void run() { activity.recreate(); } });
                }
            }
        });
    }

    /** Makes the running services follow the restored settings at once. */
    private static void applyToRunningApp(Context c) {
        try {
            DebugLog.setEnabled(Prefs.logsEnabled(c));
            if (Prefs.keepAlive(c)) KeepAliveService.start(c);
            else KeepAliveService.stop(c);
            if (Prefs.callVolume(c)) CallVolumeWatcher.start(c);
            else CallVolumeWatcher.stop(c);
            KeepAccessibilityService.applyVolumeFlag();
            if (!Prefs.btKeepOn(c)) BtKeeper.stop();
            ResumeStore.clearAll();
        } catch (Throwable t) {
            DebugLog.add("restore: applying: " + t);
        }
    }

    private String missingEngines() {
        Set<String> installed = new HashSet<>();
        for (ResolveInfo ri : activity.getPackageManager()
                .queryIntentServices(new Intent("android.intent.action.TTS_SERVICE"), 0)) {
            if (ri.serviceInfo != null) installed.add(ri.serviceInfo.packageName);
        }
        StringBuilder sb = new StringBuilder();
        Map<String, ?> all = Prefs.store(activity).getAll();
        for (Lang l : Lang.EVERY) {
            Object pkg = all.get(l.code + ".engine");
            if (pkg instanceof String && !((String) pkg).isEmpty() && !installed.contains(pkg)) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(l.name);
            }
        }
        return sb.toString();
    }

    // ---------------- messages ----------------

    private void say(String s) {
        Toast.makeText(activity, s, Toast.LENGTH_LONG).show();
        try { root.announceForAccessibility(s); } catch (Throwable ignored) { }
    }

    /** The result in a dialog: a screen reader reads it and it stays until OK is pressed. */
    private void done(final String title, final String message, final Runnable after) {
        ui(new Runnable() {
            @Override public void run() {
                busy = false;
                new AlertDialog.Builder(activity)
                        .setTitle(title)
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .setOnDismissListener(new DialogInterface.OnDismissListener() {
                            @Override public void onDismiss(DialogInterface d) { if (after != null) after.run(); }
                        })
                        .show();
            }
        });
    }

    private void ui(final Runnable r) {
        activity.runOnUiThread(new Runnable() {
            @Override public void run() {
                if (!activity.isFinishing() && !activity.isDestroyed()) r.run();
            }
        });
    }

    private static void run(Runnable r) {
        new Thread(r, "sw-backup").start();
    }
}
