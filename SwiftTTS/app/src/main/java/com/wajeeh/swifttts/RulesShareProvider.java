package com.wajeeh.swifttts;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Gives other apps (WhatsApp, Telegram ...) read-only access to the one rules file that "Share Rules File" prepared.
 * It does the same job as a FileProvider, without needing an extra library.
 */
public class RulesShareProvider extends ContentProvider {
    static final String NAME = "swift_tts_voice_rules.json";

    static File shareFile(Context c) {
        File d = new File(c.getCacheDir(), "rules");
        d.mkdirs();
        return new File(d, NAME);
    }

    static Uri uri(Context c) {
        return Uri.parse("content://" + c.getPackageName() + ".rules/" + NAME);
    }

    private File requested(Uri uri) throws FileNotFoundException {
        String last = uri == null ? null : uri.getLastPathSegment();
        Context c = getContext();
        if (c == null || !NAME.equals(last)) throw new FileNotFoundException("unknown file");
        File f = shareFile(c);
        if (!f.exists()) throw new FileNotFoundException("no file");
        return f;
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = requested(uri);
            String[] cols = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor mc = new MatrixCursor(cols);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = NAME;
                else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
            }
            mc.addRow(row);
            return mc;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override public String getType(Uri uri) { return "application/json"; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && !mode.startsWith("r")) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(requested(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
