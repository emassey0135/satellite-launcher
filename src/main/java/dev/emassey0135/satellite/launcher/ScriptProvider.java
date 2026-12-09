package dev.emassey0135.satellite.launcher;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Serves the Orbit step aside scripts, which setup opens with Backtalk or SandFly so that it asks the user to install
 * one. It is open to every app, because setup opens it through root rather than as this app; it serves only those
 * public scripts, by the name they are installed as (which SandFly needs to end in .lua).
 */
public final class ScriptProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Reader reader = readerFor(uri);
        File f = new File(getContext().getCacheDir(), reader.script);
        try (InputStream in = getContext().getAssets().open(reader.script); OutputStream out = new FileOutputStream(f)) {
            Streams.copy(in, out);
        } catch (Exception e) {
            throw new FileNotFoundException(reader.script);
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String sel, String[] args, String order) {
        MatrixCursor c = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME});
        Reader reader = find(uri);
        if (reader != null) c.addRow(new Object[] {reader.script});
        return c;
    }

    @Override public String getType(Uri uri) {
        Reader reader = find(uri);
        return reader == null ? null : reader.scriptType;
    }

    /** The screen reader whose script {@code uri} names, or null. */
    private static Reader find(Uri uri) {
        for (Reader r : Reader.values()) if (r.script.equals(uri.getLastPathSegment())) return r;
        return null;
    }

    private static Reader readerFor(Uri uri) throws FileNotFoundException {
        Reader reader = find(uri);
        if (reader == null) throw new FileNotFoundException(uri.toString());
        return reader;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String sel, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String sel, String[] args) { return 0; }
}
