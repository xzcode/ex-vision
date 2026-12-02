package io.exvision.mobile;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;
import java.util.Objects;

/** Grants read-only access to a single generated MP4 only through the system share sheet. */
public final class ExportProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    private File file(Uri uri) throws FileNotFoundException {
        if (uri.getPathSegments().size() != 1 || !Objects.requireNonNull(uri.getLastPathSegment()).matches("[0-9a-f-]{36}\\.mp4")) throw new FileNotFoundException();
        File directory = new File(Objects.requireNonNull(getContext()).getCacheDir(), "exports");
        File target = new File(directory, uri.getLastPathSegment());
        try { if (!target.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile()) || !target.isFile()) throw new FileNotFoundException(); }
        catch (java.io.IOException error) { throw new FileNotFoundException(); }
        return target;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!mode.equals("r")) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File file = file(uri); MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            cursor.addRow(new Object[]{"EX-Vision-export.mp4", file.length()}); return cursor;
        } catch (FileNotFoundException error) { return null; }
    }
    @Override public String getType(Uri uri) { return "video/mp4"; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
