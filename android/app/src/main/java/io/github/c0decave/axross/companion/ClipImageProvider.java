package io.github.c0decave.axross.companion;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import io.github.c0decave.axross.companion.protocol.ClipImage;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.SecureRandom;

/**
 * Serves the one picture the computer put on the phone's clipboard
 * (clipboard.set_image), from the app's private cache. Not exported: an app
 * gets a read of the address only through the grant Android makes when it
 * pastes. A clip is a secret: there is at most one such file, under a
 * random name, gone with the next clip the computer sets.
 */
public final class ClipImageProvider extends ContentProvider {
    private static File dir(Context c) {
        return new File(c.getCacheDir(), "clip");
    }

    /** Keeps the picture (instead of the one before) and names its address. */
    static synchronized Uri put(Context c, byte[] picture, String mime) throws IOException {
        forget(c);
        File dir = dir(c);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("no cache folder");
        }
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        StringBuilder hex = new StringBuilder(32);
        for (byte b : random) {
            hex.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        }
        String name = ClipImage.name(hex.toString(), mime);
        try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
            out.write(picture);
        }
        return new Uri.Builder().scheme("content").authority(c.getPackageName() + ".clipimage")
                .appendPath(name).build();
    }

    static synchronized void forget(Context c) {
        File[] old = dir(c).listFiles();
        if (old != null) {
            for (File f : old) {
                if (!f.delete()) {
                    L.w("an old clipboard picture could not be deleted");
                }
            }
        }
    }

    private File file(Uri uri) throws FileNotFoundException {
        String name = uri.getPathSegments().size() == 1 ? uri.getLastPathSegment() : null;
        Context c = getContext();
        if (c == null || ClipImage.mimeOf(name) == null) {
            throw new FileNotFoundException("no such picture");
        }
        File f = new File(dir(c), name);
        if (!f.isFile()) {
            throw new FileNotFoundException("no such picture");
        }
        return f;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new FileNotFoundException("read only");
        }
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return ClipImage.mimeOf(uri.getLastPathSegment());
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        File f;
        try {
            f = file(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String[] columns = projection != null ? projection
                : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                row[i] = "clipboard." + f.getName().substring(f.getName().indexOf('.') + 1);
            } else if (OpenableColumns.SIZE.equals(columns[i])) {
                row[i] = f.length();
            }
        }
        MatrixCursor c = new MatrixCursor(columns, 1);
        c.addRow(row);
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
