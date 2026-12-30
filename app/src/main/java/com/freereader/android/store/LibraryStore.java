package com.freereader.android.store;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** 书架 + 阅读进度（SQLite）。 */
public final class LibraryStore {

    public static final class BookRecord {
        public String id = "";
        public String title = "";
        public String author = "";
        public String format = "";
        public String path = "";
        public long size;
        public long addedAt;
        public long lastReadAt;
        public int sectionCount;
        public float percent;
        public long groupId;
    }

    /** 书架分组（轻小说连载各卷可合并到一组）。 */
    public static final class GroupRecord {
        public long id;
        public String name = "";
        public long createdAt;
    }

    public static final class Progress {
        public int sectionIndex;
        public int charOffset;
        public float percent;
    }

    private final Db helper;

    public LibraryStore(Context c) {
        helper = new Db(c.getApplicationContext());
    }

    private static final class Db extends SQLiteOpenHelper {
        Db(Context c) {
            super(c, "library.db", null, 2);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE books("
                    + "id TEXT PRIMARY KEY, title TEXT, author TEXT, format TEXT, path TEXT,"
                    + "size INTEGER, addedAt INTEGER, lastReadAt INTEGER, sectionCount INTEGER,"
                    + "groupId INTEGER DEFAULT 0)");
            db.execSQL("CREATE TABLE progress("
                    + "bookId TEXT PRIMARY KEY, sectionIndex INTEGER, charOffset INTEGER,"
                    + "percent REAL, updatedAt INTEGER)");
            db.execSQL("CREATE TABLE groups("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, createdAt INTEGER)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
            if (oldV < 2) {
                db.execSQL("ALTER TABLE books ADD COLUMN groupId INTEGER DEFAULT 0");
                db.execSQL("CREATE TABLE IF NOT EXISTS groups("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, createdAt INTEGER)");
            }
        }
    }

    public List<BookRecord> listBooks() {
        List<BookRecord> out = new ArrayList<>();
        String sql = "SELECT b.id, b.title, b.author, b.format, b.path, b.size, b.addedAt, b.lastReadAt,"
                + " b.sectionCount, IFNULL(p.percent, 0), b.groupId FROM books b"
                + " LEFT JOIN progress p ON p.bookId = b.id"
                + " ORDER BY COALESCE(b.lastReadAt, b.addedAt) DESC";
        try (Cursor c = helper.getReadableDatabase().rawQuery(sql, null)) {
            while (c.moveToNext()) {
                BookRecord r = new BookRecord();
                r.id = c.getString(0);
                r.title = c.getString(1);
                r.author = c.getString(2);
                r.format = c.getString(3);
                r.path = c.getString(4);
                r.size = c.getLong(5);
                r.addedAt = c.getLong(6);
                r.lastReadAt = c.getLong(7);
                r.sectionCount = c.getInt(8);
                r.percent = (float) c.getDouble(9);
                r.groupId = c.getLong(10);
                out.add(r);
            }
        }
        return out;
    }

    public BookRecord getBook(String id) {
        String sql = "SELECT b.id, b.title, b.author, b.format, b.path, b.size, b.addedAt, b.lastReadAt,"
                + " b.sectionCount, IFNULL(p.percent, 0), b.groupId FROM books b"
                + " LEFT JOIN progress p ON p.bookId = b.id WHERE b.id = ?";
        try (Cursor c = helper.getReadableDatabase().rawQuery(sql, new String[]{id})) {
            if (c.moveToFirst()) {
                BookRecord r = new BookRecord();
                r.id = c.getString(0);
                r.title = c.getString(1);
                r.author = c.getString(2);
                r.format = c.getString(3);
                r.path = c.getString(4);
                r.size = c.getLong(5);
                r.addedAt = c.getLong(6);
                r.lastReadAt = c.getLong(7);
                r.sectionCount = c.getInt(8);
                r.percent = (float) c.getDouble(9);
                r.groupId = c.getLong(10);
                return r;
            }
        }
        return null;
    }

    // ---- 分组 ----

    public List<GroupRecord> listGroups() {
        List<GroupRecord> out = new ArrayList<>();
        try (Cursor c = helper.getReadableDatabase().rawQuery(
                "SELECT id, name, createdAt FROM groups ORDER BY createdAt ASC, id ASC", null)) {
            while (c.moveToNext()) {
                GroupRecord g = new GroupRecord();
                g.id = c.getLong(0);
                g.name = c.getString(1) == null ? "" : c.getString(1);
                g.createdAt = c.getLong(2);
                out.add(g);
            }
        }
        return out;
    }

    public long createGroup(String name) {
        String n = name == null ? "" : name.trim();
        if (n.length() > 60) n = n.substring(0, 60);
        ContentValues v = new ContentValues();
        v.put("name", n);
        v.put("createdAt", System.currentTimeMillis());
        return helper.getWritableDatabase().insert("groups", null, v);
    }

    public void renameGroup(long id, String name) {
        String n = name == null ? "" : name.trim();
        if (n.length() > 60) n = n.substring(0, 60);
        ContentValues v = new ContentValues();
        v.put("name", n);
        helper.getWritableDatabase().update("groups", v, "id=?", new String[]{String.valueOf(id)});
    }

    /** 删除分组：组里的书回到未分组（不删书）。 */
    public void deleteGroup(long id) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues v = new ContentValues();
            v.put("groupId", 0);
            db.update("books", v, "groupId=?", new String[]{String.valueOf(id)});
            db.delete("groups", "id=?", new String[]{String.valueOf(id)});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** 把一本书放进分组（groupId=0 移出分组）。 */
    public void setBookGroup(String bookId, long groupId) {
        ContentValues v = new ContentValues();
        v.put("groupId", groupId);
        helper.getWritableDatabase().update("books", v, "id=?", new String[]{bookId});
    }

    /** 批量设置分组成员：列表里的书放进该组，其它已在组里的书移出。 */
    public void applyGroupMembership(long groupId, List<String> bookIds) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues out = new ContentValues();
            out.put("groupId", 0);
            db.update("books", out, "groupId=?", new String[]{String.valueOf(groupId)});
            ContentValues in = new ContentValues();
            in.put("groupId", groupId);
            if (bookIds != null) {
                for (String id : bookIds) {
                    db.update("books", in, "id=?", new String[]{id});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void insertBook(BookRecord r) {
        ContentValues v = new ContentValues();
        v.put("id", r.id);
        v.put("title", r.title);
        v.put("author", r.author);
        v.put("format", r.format);
        v.put("path", r.path);
        v.put("size", r.size);
        v.put("addedAt", r.addedAt);
        v.put("lastReadAt", r.lastReadAt);
        v.put("sectionCount", r.sectionCount);
        helper.getWritableDatabase().insertWithOnConflict("books", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** 重命名书籍（只改书架/阅读页显示书名，不动文件内容）。 */
    public void renameBook(String id, String title) {
        ContentValues v = new ContentValues();
        v.put("title", title);
        helper.getWritableDatabase().update("books", v, "id=?", new String[]{id});
    }

    public void deleteBook(String id) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.delete("books", "id=?", new String[]{id});
        db.delete("progress", "bookId=?", new String[]{id});
    }

    public Progress getProgress(String bookId) {
        try (Cursor c = helper.getReadableDatabase().rawQuery(
                "SELECT sectionIndex, charOffset, percent FROM progress WHERE bookId=?",
                new String[]{bookId})) {
            if (c.moveToFirst()) {
                Progress p = new Progress();
                p.sectionIndex = c.getInt(0);
                p.charOffset = c.getInt(1);
                p.percent = (float) c.getDouble(2);
                return p;
            }
        }
        return null;
    }

    public void saveProgress(String bookId, int sectionIndex, int charOffset, float percent) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("bookId", bookId);
        v.put("sectionIndex", sectionIndex);
        v.put("charOffset", charOffset);
        v.put("percent", percent);
        v.put("updatedAt", System.currentTimeMillis());
        db.insertWithOnConflict("progress", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        ContentValues b = new ContentValues();
        b.put("lastReadAt", System.currentTimeMillis());
        db.update("books", b, "id=?", new String[]{bookId});
    }

    public void close() {
        helper.close();
    }
}
