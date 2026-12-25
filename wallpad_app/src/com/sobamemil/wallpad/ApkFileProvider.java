package com.sobamemil.wallpad;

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
import java.io.IOException;
import java.util.List;

/**
 * Minimal read-only ContentProvider serving downloaded update APKs safely on API 25+
 * without FileUriExposedException or external AndroidX dependencies.
 */
public class ApkFileProvider extends ContentProvider {
    public static final String AUTHORITY = "com.sobamemil.wallpad.fileprovider";
    public static final String UPDATES_DIR_NAME = "updates";
    private static final String APK_MIME = "application/vnd.android.package-archive";

    public static File getUpdatesDir(Context context) {
        return new File(context.getFilesDir(), UPDATES_DIR_NAME);
    }

    public static Uri buildApkUri(String fileName) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(UPDATES_DIR_NAME)
                .appendPath(fileName)
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode == null || (!"r".equals(mode))) {
            throw new SecurityException("Read-only provider");
        }
        File file = resolveSafeApkFile(uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        try {
            resolveSafeApkFile(uri);
            return APK_MIME;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File file = resolveSafeApkFile(uri);
            String[] cols = projection != null ? projection : new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE };
            MatrixCursor cursor = new MatrixCursor(cols, 1);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = file.getName();
                else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = Long.valueOf(file.length());
            }
            cursor.addRow(row);
            return cursor;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    private File resolveSafeApkFile(Uri uri) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null || uri == null) throw new FileNotFoundException("Invalid URI");
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() != 2 || !UPDATES_DIR_NAME.equals(segs.get(0))) {
            throw new FileNotFoundException("Disallowed path");
        }
        String fileName = segs.get(1);
        if (fileName == null || !fileName.matches("^[A-Za-z0-9._-]+\\.apk$")) {
            throw new FileNotFoundException("Invalid APK filename");
        }
        File dir = getUpdatesDir(ctx);
        File target = new File(dir, fileName);
        try {
            String dirCanon = dir.getCanonicalPath() + File.separator;
            String fileCanon = target.getCanonicalPath();
            if (!fileCanon.startsWith(dirCanon) || !target.isFile()) {
                throw new FileNotFoundException("APK not found");
            }
            return target;
        } catch (IOException e) {
            throw new FileNotFoundException("Path verification failed");
        }
    }
}
