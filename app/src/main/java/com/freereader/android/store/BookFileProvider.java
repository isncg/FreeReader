package com.freereader.android.store;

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
 * 分享书籍文件用的只读 ContentProvider：
 * content://com.freereader.android.fileprovider/book/<bookId>（无 AndroidX，不用 FileProvider）。
 * 其它 App（微信等）通过 ACTION_SEND + FLAG_GRANT_READ_URI_PERMISSION 读取私有目录里的书籍文件，
 * 只需 OpenableColumns（显示名/大小）与 openFile。
 */
public final class BookFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.freereader.android.fileprovider";
    private static final String[] COLUMNS = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};

    /** 某本书的分享 URI：content://…/book/<bookId>/<书名>.<ext>（末段带文件名，接收方不查 DISPLAY_NAME 也能拿到书名）。 */
    public static Uri uriFor(String bookId, String fileName) {
        Uri.Builder b = new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("book").appendPath(bookId);
        if (fileName != null && !fileName.isEmpty()) b.appendPath(fileName);
        return b.build();
    }

    private static String bookIdOf(Uri uri) {
        if (uri == null) return null;
        java.util.List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() < 2) return null;
        if (!"book".equals(segs.get(0))) return null;
        return segs.get(1);
    }

    private LibraryStore.BookRecord record(Uri uri) {
        String id = bookIdOf(uri);
        if (id == null || id.isEmpty()) return null;
        Context ctx = getContext();
        if (ctx == null) return null;
        LibraryStore st = new LibraryStore(ctx);
        try {
            return st.getBook(id);
        } catch (Throwable t) {
            return null;
        } finally {
            st.close();
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        LibraryStore.BookRecord r = record(uri);
        if (r == null) return null;
        File f = new File(r.path == null ? "" : r.path);
        if (!f.isFile()) return null;
        String[] proj = projection == null || projection.length == 0 ? COLUMNS : projection;
        MatrixCursor c = new MatrixCursor(proj, 1);
        Object[] row = new Object[proj.length];
        for (int i = 0; i < proj.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(proj[i])) row[i] = BookExporter.displayName(r);
            else if (OpenableColumns.SIZE.equals(proj[i])) row[i] = f.length();
        }
        c.addRow(row);
        return c;
    }

    @Override
    public String getType(Uri uri) {
        LibraryStore.BookRecord r = record(uri);
        return r == null ? null : BookExporter.mimeOf(BookExporter.extOf(r));
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        LibraryStore.BookRecord r = record(uri);
        File f = r == null || r.path == null ? null : new File(r.path);
        if (f == null || !f.isFile()) throw new FileNotFoundException("book not found: " + uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }
}
