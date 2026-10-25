package com.xlib.txtreader;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The only Android SQLite boundary. Business code uses typed methods, never SQL. */
final class LocalDatabase extends SQLiteOpenHelper {
    private static final String DATABASE_NAME = "xlib.db";
    private static final int DATABASE_VERSION = 5;
    private static final String LEGACY_MIGRATION = "android-shared-preferences-v1";
    private static final String[] LEGACY_PREFERENCE_KEYS = {
            "books", "bookmarks", "auto_toc", "app_theme", "keep_screen_on",
            "auto_page_interval", "sensitivity", "font_family", "font_size", "line_spacing",
            "sync_configured_email", "sync_email", "sync_device_id", "sync_device_name",
            "sync_server_url", "sync_started", "sync_active_server_url", "sync_active_email",
            "sync_active_device_name", "sync_remote_email", "sync_remote_items"
    };
    private static final String LEGACY_HASH_PREFIX = "sync_book_hash_";

    private final Context context;
    private final File booksDirectory;

    private LocalDatabase(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
        this.context = context.getApplicationContext();
        this.booksDirectory = new File(context.getFilesDir(), "books");
    }

    static LocalDatabase open(Context context, SharedPreferences preferences) throws Exception {
        LocalDatabase database = new LocalDatabase(context);
        try {
            database.setWriteAheadLoggingEnabled(true);
            SQLiteDatabase sql = database.getWritableDatabase();
            sql.setForeignKeyConstraintsEnabled(true);
            database.cleanupLegacyIfEligible(sql, preferences);
            return database;
        } catch (Exception error) {
            database.close();
            throw error;
        }
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(db.getVersion()==0||db.getVersion()>=DATABASE_VERSION);
    }

    @Override public void onOpen(SQLiteDatabase db){super.onOpen(db);db.setForeignKeyConstraintsEnabled(true);}

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("create table books (local_id text primary key, title text not null, "
                + "source_name text not null, author text not null, relative_path text not null unique, "
                + "file_size integer not null check(file_size >= 0), source_modified_at_ms integer, "
                + "encoding text not null)");
        db.execSQL("create table reading_progress (book_id text primary key references books(local_id) "
                + "on delete cascade, offset_bytes integer not null check(offset_bytes >= 0), read_at_ms integer)");
        db.execSQL("create table book_preferences (book_id text primary key references books(local_id) "
                + "on delete cascade, page_mode integer not null check(page_mode in (0,1)))");
        db.execSQL("create table bookmarks (local_id text primary key, book_id text not null references "
                + "books(local_id) on delete cascade, offset_bytes integer not null check(offset_bytes >= 0), "
                + "excerpt text, created_at_ms integer not null, unique(book_id, offset_bytes))");
        db.execSQL("create table toc_documents (book_id text primary key references books(local_id) "
                + "on delete cascade, source_file_size integer not null, source_modified_at_ms integer not null, "
                + "encoding text, generator_schema_version integer not null)");
        db.execSQL("create table toc_entries (book_id text not null references toc_documents(book_id) "
                + "on delete cascade, ordinal integer not null, entry_id text, title text not null, "
                + "offset_bytes integer not null, level integer not null, primary key(book_id, ordinal))");
        db.execSQL("create table settings (key text primary key, value text not null)");
        db.execSQL("create table sync_configuration (singleton_id integer primary key check(singleton_id=1), "
                + "configured_email text, authenticated_email text, device_id text, device_name text, "
                + "server_url text, has_started integer not null default 0 check(has_started in (0,1)), "
                + "credential_server_url text, active_email text, active_device_name text)");
        db.execSQL("insert into sync_configuration(singleton_id) values(1)");
        db.execSQL("create table book_hash_cache (book_id text primary key references books(local_id) "
                + "on delete cascade, source_file_size integer not null, source_modified_at_ms integer not null, "
                + "book_hash text not null)");
        db.execSQL("create table remote_progress_cache (account_scope text not null, book_hash text not null, "
                + "file_size integer not null, offset_bytes integer not null, read_at_ms integer not null, "
                + "version text not null, source_device_id text not null, source_device_name text not null, "
                + "source_platform text not null, fetched_at_ms integer, primary key(account_scope, book_hash, file_size))");
        db.execSQL("create table pending_file_deletions (relative_path text primary key, requested_at_ms integer not null)");
        db.execSQL("create table legacy_migrations (migration_id text primary key, source_fingerprint text not null, "
                + "completed_at_ms integer not null, imported_rows integer not null)");
        createLegacyCleanupTable(db);
        createDocumentTables(db);
        upgradeComicTables(db);
        upgradeKindleTables(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion >= 1 && oldVersion < newVersion && newVersion == DATABASE_VERSION) {
            if (oldVersion < 2) createLegacyCleanupTable(db);
            if (oldVersion < 3) createDocumentTables(db);
            if (oldVersion < 4) upgradeComicTables(db);
            if (oldVersion < 5) upgradeKindleTables(db);
            return;
        }
        throw new IllegalStateException("Unsupported local database upgrade " + oldVersion + " -> " + newVersion);
    }

    private static void createDocumentTables(SQLiteDatabase db) {
        db.execSQL("alter table books add column format text not null default 'txt' check(format in ('txt','pdf','epub'))");
        String position = "format text not null check(format in ('pdf','epub')), locator_version integer not null check(locator_version=1), "
                + "page_index integer, page_count integer, anchor_y real, resource text, spine_index integer, "
                + "spine_count integer, text_offset integer, text_length integer";
        db.execSQL("create table document_positions (book_id text primary key references books(local_id) on delete cascade, "
                + position + ", source_hash text not null, read_at_ms integer not null default 0)");
        db.execSQL("create table document_bookmarks (local_id integer primary key autoincrement, "
                + "book_id text not null references books(local_id) on delete cascade, " + position
                + ", position_key text not null, created_at_ms integer not null, unique(book_id,position_key))");
    }

    private static void upgradeComicTables(SQLiteDatabase db) {
        // OpenHelper runs this inside its migration transaction. Foreign keys were disabled
        // in onConfigure before that transaction; all references keep their original names.
        db.execSQL("create table books_v4 (local_id text primary key,title text not null,source_name text not null,author text not null,relative_path text not null unique,file_size integer not null check(file_size>=0),source_modified_at_ms integer,encoding text not null,format text not null default 'txt' check(format in ('txt','pdf','epub','cbz','cbr')))");
        copyChecked(db,"books","books_v4","local_id,title,source_name,author,relative_path,file_size,source_modified_at_ms,encoding,format");
        db.execSQL("drop table books");db.execSQL("alter table books_v4 rename to books");
        for(String table:new String[]{"document_positions","document_bookmarks"}){
            String identity=table.equals("document_positions")?"book_id text primary key references books(local_id) on delete cascade,":"local_id integer primary key autoincrement,book_id text not null references books(local_id) on delete cascade,";
            String tail=table.equals("document_positions")?",source_hash text not null,read_at_ms integer not null default 0":",position_key text not null,created_at_ms integer not null,unique(book_id,position_key)";
            db.execSQL("create table "+table+"_v4 ("+identity+"format text not null check(format in ('pdf','epub','cbz','cbr')),locator_version integer not null check(locator_version=1),page_index integer,page_count integer,anchor_y real,resource text,spine_index integer,spine_count integer,text_offset integer,text_length integer,profile text,manifest_hash text,page_key text"+tail+")");
            String oldColumns=table.equals("document_positions")?"book_id,"+OLD_LOCATOR_COLUMNS+",source_hash,read_at_ms":"local_id,book_id,"+OLD_LOCATOR_COLUMNS+",position_key,created_at_ms";
            copyChecked(db,table,table+"_v4",oldColumns);
            db.execSQL("drop table "+table);db.execSQL("alter table "+table+"_v4 rename to "+table);
        }
        try(Cursor c=db.rawQuery("pragma foreign_key_check",null)){if(c.moveToFirst())throw new IllegalStateException("迁移外键检查失败，原库保留");}
    }
    private static void copyChecked(SQLiteDatabase db,String oldTable,String newTable,String columns){
        db.execSQL("insert into "+newTable+" ("+columns+") select "+columns+" from "+oldTable);
        for(String query:new String[]{"select "+columns+" from "+oldTable+" except select "+columns+" from "+newTable,"select "+columns+" from "+newTable+" except select "+columns+" from "+oldTable})try(Cursor c=db.rawQuery(query,null)){if(c.moveToFirst())throw new IllegalStateException("迁移数据不一致，原库保留");}
    }

    private static void upgradeKindleTables(SQLiteDatabase db) {
        db.execSQL("create table books_v5 (local_id text primary key,title text not null,source_name text not null,author text not null,relative_path text not null unique,file_size integer not null check(file_size>=0),source_modified_at_ms integer,encoding text not null,format text not null default 'txt' check(format in ('txt','pdf','epub','cbz','cbr','kindle')))");
        copyChecked(db,"books","books_v5","local_id,title,source_name,author,relative_path,file_size,source_modified_at_ms,encoding,format");
        db.execSQL("drop table books");db.execSQL("alter table books_v5 rename to books");
        for(String table:new String[]{"document_positions","document_bookmarks"}) {
            boolean position=table.equals("document_positions");
            String identity=position?"book_id text primary key references books(local_id) on delete cascade,":"local_id integer primary key autoincrement,book_id text not null references books(local_id) on delete cascade,";
            String tail=position?",source_hash text not null,read_at_ms integer not null default 0":",position_key text not null,created_at_ms integer not null,unique(book_id,position_key)";
            db.execSQL("create table "+table+"_v5 ("+identity+"format text not null check(format in ('pdf','epub','cbz','cbr','kindle')),locator_version integer not null check(locator_version=1),page_index integer,page_count integer,anchor_y real,resource text,spine_index integer,spine_count integer,text_offset integer,text_length integer,profile text,manifest_hash text,page_key text,text_hash text"+tail+")");
            String columns=position?"book_id,"+OLD_LOCATOR_COLUMNS+",profile,manifest_hash,page_key,source_hash,read_at_ms":"local_id,book_id,"+OLD_LOCATOR_COLUMNS+",profile,manifest_hash,page_key,position_key,created_at_ms";
            copyChecked(db,table,table+"_v5",columns);db.execSQL("drop table "+table);db.execSQL("alter table "+table+"_v5 rename to "+table);
        }
        try(Cursor c=db.rawQuery("pragma foreign_key_check",null)){if(c.moveToFirst())throw new IllegalStateException("Kindle 迁移外键检查失败，原库保留");}
    }

    static final class DocumentBookmark {
        final long id;
        final DocumentLocator locator;
        DocumentBookmark(long id, DocumentLocator locator) { this.id = id; this.locator = locator; }
    }

    private static ContentValues locatorValues(DocumentLocator locator) {
        ContentValues row = new ContentValues();
        row.put("format", locator.format); row.put("locator_version", locator.version);
        row.put("page_index", locator.page); row.put("page_count", locator.pageCount); row.put("anchor_y", locator.y);
        row.put("resource", locator.resource); row.put("spine_index", locator.spineIndex);
        row.put("spine_count", locator.spineCount); row.put("text_offset", locator.textOffset);
        row.put("text_length", locator.textLength);
        if(locator.isComic()){row.put("profile",locator.profile);row.put("manifest_hash",locator.manifestHash);row.put("page_key",locator.pageKey);}
        if("kindle".equals(locator.format)){row.put("profile",locator.profile);row.put("text_hash",locator.textHash);}
        return row;
    }

    private static final String OLD_LOCATOR_COLUMNS = "format,locator_version,page_index,page_count,anchor_y,resource,spine_index,spine_count,text_offset,text_length";

    private static final String LOCATOR_COLUMNS=OLD_LOCATOR_COLUMNS+",profile,manifest_hash,page_key,text_hash";

    private static DocumentLocator readLocator(Cursor c) {
        if (c.getInt(1) != 1) throw new IllegalStateException("暂不支持此定位版本");
        if("kindle".equals(c.getString(0))){if(!KindleDocument.PROFILE.equals(c.getString(10)))throw new IllegalStateException("Kindle 定位版本不支持");return DocumentLocator.kindle(c.getString(13),c.getInt(8),c.getInt(9));}
        if("cbz".equals(c.getString(0))||"cbr".equals(c.getString(0))){if(!ComicManifest.PROFILE.equals(c.getString(10)))throw new IllegalStateException("暂不支持此漫画定位");return DocumentLocator.comic(c.getString(0),c.getString(11),c.getString(12),c.getInt(2),c.getInt(3),c.getDouble(4));}
        if ("pdf".equals(c.getString(0))) return DocumentLocator.pdf(c.getInt(2), c.getInt(3), c.getDouble(4));
        if ("epub".equals(c.getString(0))) return DocumentLocator.epub(c.getString(5), c.getInt(6), c.getInt(7), c.getInt(8), c.getInt(9));
        throw new IllegalStateException("暂不支持此定位格式");
    }

    synchronized String documentHash(long bookId) {
        try (Cursor c = getReadableDatabase().rawQuery("select source_hash from document_positions where book_id=?", new String[]{"" + bookId})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    synchronized void saveDocumentPosition(Book book, DocumentLocator locator, String hash, long readAt) {
        if (!book.format.equals(locator.format) || hash == null || !hash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("文档定位身份不匹配");
        ContentValues row = locatorValues(locator);
        row.put("book_id", "" + book.id); row.put("source_hash", hash); row.put("read_at_ms", readAt);
        if(getWritableDatabase().insertWithOnConflict("document_positions", null, row, SQLiteDatabase.CONFLICT_REPLACE)==-1)throw new IllegalStateException("阅读位置保存失败");
        book.locator = locator; book.progress = (float) locator.progress(); book.updatedAt = readAt;
    }

    synchronized boolean addDocumentBookmark(long bookId, DocumentLocator locator) {
        ContentValues row = locatorValues(locator);
        row.put("book_id", "" + bookId); row.put("position_key", locator.key()); row.put("created_at_ms", System.currentTimeMillis());
        return getWritableDatabase().insertWithOnConflict("document_bookmarks", null, row, SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    synchronized List<DocumentBookmark> documentBookmarks(long bookId) {
        List<DocumentBookmark> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("select " + LOCATOR_COLUMNS + ",local_id from document_bookmarks where book_id=? order by page_index,spine_index,text_offset,anchor_y", new String[]{"" + bookId})) {
            while (c.moveToNext()) result.add(new DocumentBookmark(c.getLong(14), readLocator(c)));
        }
        return result;
    }

    synchronized void deleteDocumentBookmark(long bookId, long id) {
        getWritableDatabase().delete("document_bookmarks", "book_id=? and local_id=?", new String[]{"" + bookId, "" + id});
    }

    private void loadDocumentPosition(Book book) {
        try (Cursor c = getReadableDatabase().rawQuery("select " + LOCATOR_COLUMNS + ",read_at_ms from document_positions where book_id=?", new String[]{"" + book.id})) {
            if (c.moveToFirst()) {
                book.locator = readLocator(c); book.progress = (float) book.locator.progress(); book.updatedAt = c.getLong(14);
            }
        }
    }

    private static void createLegacyCleanupTable(SQLiteDatabase db) {
        db.execSQL("create table if not exists legacy_cleanup (migration_id text primary key "
                + "references legacy_migrations(migration_id), source_fingerprint text not null, "
                + "state text not null check(state in ('in_progress','completed')), "
                + "started_at_ms integer not null, completed_at_ms integer, "
                + "removed_items integer not null default 0 check(removed_items >= 0))");
    }

    synchronized List<Book> loadBooks() {
        retryPendingFileDeletions();
        SQLiteDatabase db = getReadableDatabase();
        ArrayList<Book> result = new ArrayList<>();
        try (Cursor cursor = db.rawQuery(
                "select b.local_id,b.title,b.source_name,b.author,b.relative_path,b.file_size,b.encoding,"
                        + "p.offset_bytes,p.read_at_ms,coalesce(bp.page_mode,1),b.format "
                        + "from books b left join reading_progress p on p.book_id=b.local_id "
                        + "left join book_preferences bp on bp.book_id=b.local_id left join document_positions dp on dp.book_id=b.local_id order by coalesce(dp.read_at_ms,p.read_at_ms,0) desc", null)) {
            while (cursor.moveToNext()) {
                File file = new File(context.getFilesDir(), cursor.getString(4));
                // Missing originals remain in the library so a later save cannot delete their state.
                Book book = new Book();
                book.id = Long.parseLong(cursor.getString(0));
                book.title = cursor.getString(1);
                book.sourceName = cursor.getString(2);
                book.author = cursor.getString(3);
                book.path = file.getAbsolutePath();
                book.fileSize = file.isFile()?file.length():cursor.getLong(5);
                book.encoding = cursor.getString(6);
                book.offset = cursor.isNull(7) ? 0L : Math.min(book.fileSize, cursor.getLong(7));
                book.progress = book.fileSize <= 0 ? 0f : (float) book.offset / book.fileSize;
                book.updatedAt = cursor.isNull(8) ? 0L : cursor.getLong(8);
                book.pageMode = cursor.getInt(9) != 0;
                book.format = cursor.getString(10);
                if (!"txt".equals(book.format))try{loadDocumentPosition(book);}catch(IllegalStateException|IllegalArgumentException unknown){book.locatorUnavailable=true;}
                result.add(book);
            }
        }
        return result;
    }

    /** Called once at shelf startup before accepting imports. Only app-managed import names qualify. */
    synchronized void cleanupInterruptedImports() {
        Set<String> retained=new HashSet<>();
        try(Cursor c=getReadableDatabase().rawQuery("select relative_path from books",null)){
            while(c.moveToNext())retained.add(new File(context.getFilesDir(),c.getString(0)).getAbsolutePath());
        }
        File[] files=booksDirectory.listFiles();if(files==null)return;
        for(File file:files)if(file.isFile()&&file.getName().matches("[0-9]+-.*")&&!retained.contains(file.getAbsolutePath())) { boolean ignored=file.delete(); }
    }

    synchronized boolean saveBooks(List<Book> books, Book preservedBook, long preservedOffset,
                                   float preservedProgress) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        boolean successful = false;
        try {
            Set<String> retained = new HashSet<>();
            for (Book book : books) {
                String id = String.valueOf(book.id);
                retained.add(id);
                String relative = managedRelativePath(new File(book.path));
                ContentValues values = new ContentValues();
                values.put("local_id", id); values.put("title", safe(book.title));
                values.put("source_name", safe(book.sourceName)); values.put("author", safe(book.author));
                values.put("relative_path", relative); values.put("file_size", book.fileSize);
                if(new File(book.path).isFile())values.put("source_modified_at_ms", new File(book.path).lastModified());
                values.put("encoding", safeEncoding(book.encoding));
                values.put("format", book.format);
                if (db.update("books", values, "local_id=?", new String[]{id}) == 0) {
                    db.insertOrThrow("books", null, values);
                }

                long offset = book == preservedBook ? preservedOffset : book.offset;
                ContentValues progress = new ContentValues();
                progress.put("book_id", id); progress.put("offset_bytes", Math.max(0L, Math.min(offset, book.fileSize)));
                long readAt = book == preservedBook ? preservedBook.updatedAt : book.updatedAt;
                if (readAt > 0L) progress.put("read_at_ms", readAt); else progress.putNull("read_at_ms");
                db.insertWithOnConflict("reading_progress", null, progress, SQLiteDatabase.CONFLICT_REPLACE);

                ContentValues preference = new ContentValues();
                preference.put("book_id", id); preference.put("page_mode", book.pageMode ? 1 : 0);
                db.insertWithOnConflict("book_preferences", null, preference, SQLiteDatabase.CONFLICT_REPLACE);
            }
            try (Cursor cursor = db.rawQuery("select local_id from books", null)) {
                while (cursor.moveToNext()) {
                    String existing = cursor.getString(0);
                    if (!retained.contains(existing)) db.delete("books", "local_id=?", new String[]{existing});
                }
            }
            db.setTransactionSuccessful();
            successful = true;
        } catch (Exception ignored) {
        } finally {
            if (db.inTransaction()) {
                try {
                    db.endTransaction();
                } catch (Exception ignored) {
                    successful = false;
                }
            }
        }
        return successful;
    }

    synchronized void deleteBook(Book book) {
        SQLiteDatabase db = getWritableDatabase();
        String relative;
        try { relative = managedRelativePath(new File(book.path)); }
        catch (Exception error) { throw new IllegalArgumentException("book path is outside managed storage", error); }
        db.beginTransaction();
        try {
            ContentValues pending = new ContentValues(); pending.put("relative_path", relative);
            pending.put("requested_at_ms", System.currentTimeMillis());
            db.insertWithOnConflict("pending_file_deletions", null, pending, SQLiteDatabase.CONFLICT_REPLACE);
            db.delete("books", "local_id=?", new String[]{String.valueOf(book.id)});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        retryPendingFileDeletions();
    }

    synchronized List<Bookmark> loadBookmarks(long bookId) {
        ArrayList<Bookmark> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "select local_id,offset_bytes,created_at_ms from bookmarks where book_id=? order by offset_bytes",
                new String[]{String.valueOf(bookId)})) {
            while (cursor.moveToNext()) result.add(new Bookmark(Long.parseLong(cursor.getString(0)),
                    bookId, cursor.getLong(1), cursor.getLong(2)));
        }
        return result;
    }

    synchronized boolean addBookmark(long bookId, long offset) {
        long now = System.currentTimeMillis();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "select coalesce(max(cast(local_id as integer)),0) from bookmarks", null)) {
            if (cursor.moveToFirst()) now = Math.max(now, cursor.getLong(0) + 1L);
        }
        ContentValues values = new ContentValues();
        values.put("local_id", String.valueOf(now)); values.put("book_id", String.valueOf(bookId));
        values.put("offset_bytes", offset); values.putNull("excerpt"); values.put("created_at_ms", now);
        return getWritableDatabase().insertWithOnConflict("bookmarks", null, values,
                SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    synchronized void deleteBookmarks(long bookId) {
        getWritableDatabase().delete("bookmarks", "book_id=?", new String[]{String.valueOf(bookId)});
    }

    synchronized void deleteBookmark(Bookmark bookmark) {
        getWritableDatabase().delete("bookmarks", "local_id=? and book_id=? and offset_bytes=?",
                new String[]{String.valueOf(bookmark.id), String.valueOf(bookmark.bookId), String.valueOf(bookmark.offset)});
    }

    synchronized TocDocument readToc(Book book) {
        SQLiteDatabase db = getReadableDatabase();
        long size, modified;
        String encoding;
        try (Cursor cursor = db.rawQuery("select source_file_size,source_modified_at_ms,encoding "
                + "from toc_documents where book_id=?", new String[]{String.valueOf(book.id)})) {
            if (!cursor.moveToFirst()) return null;
            size = cursor.getLong(0); modified = cursor.getLong(1); encoding = cursor.getString(2);
        }
        File source = new File(book.path);
        if (!source.exists() || size != source.length() || modified != source.lastModified()) return null;
        ArrayList<TocEntry> entries = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("select level,title,offset_bytes from toc_entries "
                + "where book_id=? order by ordinal", new String[]{String.valueOf(book.id)})) {
            while (cursor.moveToNext()) entries.add(new TocEntry(cursor.getInt(0), cursor.getString(1), cursor.getLong(2)));
        }
        return new TocDocument(size, modified, encoding == null ? book.encoding : encoding, entries);
    }

    synchronized void writeToc(Book book, TocDocument document) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues doc = new ContentValues();
            doc.put("book_id", String.valueOf(book.id)); doc.put("source_file_size", document.fileSize);
            doc.put("source_modified_at_ms", document.modifiedAt); doc.put("encoding", document.encoding);
            doc.put("generator_schema_version", 1);
            db.insertWithOnConflict("toc_documents", null, doc, SQLiteDatabase.CONFLICT_REPLACE);
            db.delete("toc_entries", "book_id=?", new String[]{String.valueOf(book.id)});
            for (int i = 0; i < document.entries.size(); i++) {
                TocEntry entry = document.entries.get(i);
                ContentValues row = new ContentValues();
                row.put("book_id", String.valueOf(book.id)); row.put("ordinal", i);
                row.putNull("entry_id"); row.put("title", entry.title);
                row.put("offset_bytes", entry.offset); row.put("level", entry.level);
                db.insertOrThrow("toc_entries", null, row);
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    synchronized void deleteToc(long bookId) {
        getWritableDatabase().delete("toc_documents", "book_id=?", new String[]{String.valueOf(bookId)});
    }

    synchronized String setting(String key, String fallback) {
        try (Cursor cursor = getReadableDatabase().rawQuery("select value from settings where key=?", new String[]{key})) {
            return cursor.moveToFirst() ? cursor.getString(0) : fallback;
        }
    }

    synchronized boolean hasSetting(String key) {
        try (Cursor cursor = getReadableDatabase().rawQuery("select 1 from settings where key=?", new String[]{key})) {
            return cursor.moveToFirst();
        }
    }

    synchronized void putSetting(String key, String value) {
        ContentValues row = new ContentValues(); row.put("key", key); row.put("value", value);
        getWritableDatabase().insertWithOnConflict("settings", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized String syncValue(String key, String fallback) {
        String column = syncColumn(key);
        try (Cursor cursor = getReadableDatabase().rawQuery("select " + column
                + " from sync_configuration where singleton_id=1", null)) {
            return cursor.moveToFirst() && !cursor.isNull(0) ? cursor.getString(0) : fallback;
        }
    }

    synchronized boolean syncBoolean(String key, boolean fallback) {
        String value = syncValue(key, null);
        return value == null ? fallback : "1".equals(value);
    }

    synchronized boolean hasSyncValue(String key) {
        return syncValue(key, null) != null;
    }

    synchronized void putSyncValue(String key, String value) {
        ContentValues row = new ContentValues();
        if (value == null) row.putNull(syncColumn(key)); else if ("sync_started".equals(key))
            row.put(syncColumn(key), Boolean.parseBoolean(value) || "1".equals(value) ? 1 : 0);
        else row.put(syncColumn(key), value);
        getWritableDatabase().update("sync_configuration", row, "singleton_id=1", null);
    }

    synchronized void removeSyncValue(String key) {
        if ("sync_started".equals(key)) putSyncValue(key, "0");
        else putSyncValue(key, null);
    }

    synchronized BookHashCache.HashResult readHash(long bookId) {
        try (Cursor cursor = getReadableDatabase().rawQuery("select book_hash,source_file_size,source_modified_at_ms "
                + "from book_hash_cache where book_id=?", new String[]{String.valueOf(bookId)})) {
            return cursor.moveToFirst() ? new BookHashCache.HashResult(cursor.getString(0), cursor.getLong(1), cursor.getLong(2)) : null;
        }
    }

    synchronized void writeHash(long bookId, BookHashCache.HashResult value) {
        ContentValues row = new ContentValues(); row.put("book_id", String.valueOf(bookId));
        row.put("book_hash", value.bookHash); row.put("source_file_size", value.fileSize);
        row.put("source_modified_at_ms", value.modifiedAt);
        getWritableDatabase().insertWithOnConflict("book_hash_cache", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized void removeHash(long bookId) {
        getWritableDatabase().delete("book_hash_cache", "book_id=?", new String[]{String.valueOf(bookId)});
    }

    synchronized List<RemoteProgressSnapshot> loadRemote(String account, String launchId) {
        ArrayList<RemoteProgressSnapshot> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery("select book_hash,file_size,offset_bytes,read_at_ms,"
                + "version,source_device_id,source_device_name,source_platform,fetched_at_ms from remote_progress_cache "
                + "where account_scope=?", new String[]{account})) {
            while (cursor.moveToNext()) {
                long size = cursor.getLong(1), offset = cursor.getLong(2);
                result.add(new RemoteProgressSnapshot(cursor.getString(0), size, offset,
                        SyncRules.progress(offset, size), cursor.getLong(3), cursor.getString(4),
                        cursor.getString(5), cursor.getString(6), cursor.getString(7), cursor.getLong(8), launchId));
            }
        }
        return result;
    }

    synchronized void replaceRemote(String account, List<RemoteProgressSnapshot> items, String launchId) {
        SQLiteDatabase db = getWritableDatabase(); db.beginTransaction();
        try {
            db.delete("remote_progress_cache", "account_scope=?", new String[]{account});
            for (RemoteProgressSnapshot item : items) putRemote(db, account, item, System.currentTimeMillis());
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    synchronized void putRemote(String account, RemoteProgressSnapshot item, String launchId) {
        putRemote(getWritableDatabase(), account, item, System.currentTimeMillis());
    }

    synchronized void clearRemote() { getWritableDatabase().delete("remote_progress_cache", null, null); }

    synchronized void removeRemote(String account, BookKey key) {
        getWritableDatabase().delete("remote_progress_cache", "account_scope=? and book_hash=? and file_size=?",
                new String[]{account, key.bookHash, String.valueOf(key.fileSize)});
    }

    private void putRemote(SQLiteDatabase db, String account, RemoteProgressSnapshot item, long fetchedAt) {
        ContentValues row = new ContentValues(); row.put("account_scope", account); row.put("book_hash", item.bookHash);
        row.put("file_size", item.fileSize); row.put("offset_bytes", item.offset); row.put("read_at_ms", item.readAtMs);
        row.put("version", item.version); row.put("source_device_id", item.sourceDeviceId);
        row.put("source_device_name", item.sourceDeviceName); row.put("source_platform", item.sourcePlatform);
        row.put("fetched_at_ms", fetchedAt);
        db.insertWithOnConflict("remote_progress_cache", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private void cleanupLegacyIfEligible(SQLiteDatabase db, SharedPreferences preferences) throws Exception {
        String ledgerFingerprint;
        try (Cursor cursor = db.rawQuery(
                "select source_fingerprint from legacy_migrations where migration_id=?",
                new String[]{LEGACY_MIGRATION})) {
            if (!cursor.moveToFirst()) return;
            ledgerFingerprint = cursor.getString(0);
        }

        String state = null;
        try (Cursor cursor = db.rawQuery(
                "select state from legacy_cleanup where migration_id=?",
                new String[]{LEGACY_MIGRATION})) {
            if (cursor.moveToFirst()) state = cursor.getString(0);
        }
        if ("completed".equals(state)) return;

        if (state == null) {
            String currentFingerprint = legacyFingerprint(preferences);
            if (!ledgerFingerprint.equals(currentFingerprint)) {
                throw new IllegalStateException("legacy storage changed before cleanup");
            }
            verifyDatabaseForCleanup(db);
            ContentValues row = new ContentValues();
            row.put("migration_id", LEGACY_MIGRATION);
            row.put("source_fingerprint", ledgerFingerprint);
            row.put("state", "in_progress");
            row.put("started_at_ms", System.currentTimeMillis());
            row.put("removed_items", 0);
            db.insertOrThrow("legacy_cleanup", null, row);
        }

        int removed = removeLegacyPreferences(preferences) + removeLegacyTocFiles();
        verifyLegacyRemoved(preferences);
        verifyDatabaseForCleanup(db);
        ContentValues completed = new ContentValues();
        completed.put("state", "completed");
        completed.put("completed_at_ms", System.currentTimeMillis());
        completed.put("removed_items", removed);
        db.update("legacy_cleanup", completed, "migration_id=?", new String[]{LEGACY_MIGRATION});
    }

    private int removeLegacyPreferences(SharedPreferences preferences) {
        int removed = 0;
        SharedPreferences.Editor editor = preferences.edit();
        for (String key : LEGACY_PREFERENCE_KEYS) {
            if (preferences.contains(key)) { editor.remove(key); removed++; }
        }
        for (String key : preferences.getAll().keySet()) {
            if (key.startsWith(LEGACY_HASH_PREFIX)) { editor.remove(key); removed++; }
        }
        if (!editor.commit()) throw new IllegalStateException("legacy preference cleanup failed");
        return removed;
    }

    private int removeLegacyTocFiles() {
        File directory = new File(context.getFilesDir(), "toc");
        File[] files = directory.listFiles((unused, name) -> name.endsWith(".json"));
        if (files == null) return 0;
        int removed = 0;
        for (File file : files) {
            if (file.delete() || !file.exists()) removed++;
            else throw new IllegalStateException("legacy TOC cleanup failed");
        }
        return removed;
    }

    private void verifyLegacyRemoved(SharedPreferences preferences) {
        for (String key : LEGACY_PREFERENCE_KEYS) {
            if (preferences.contains(key)) throw new IllegalStateException("legacy preference remains: " + key);
        }
        for (String key : preferences.getAll().keySet()) {
            if (key.startsWith(LEGACY_HASH_PREFIX)) {
                throw new IllegalStateException("legacy hash preference remains");
            }
        }
        File directory = new File(context.getFilesDir(), "toc");
        File[] files = directory.listFiles((unused, name) -> name.endsWith(".json"));
        if (files != null && files.length > 0) throw new IllegalStateException("legacy TOC files remain");
    }

    private void verifyDatabaseForCleanup(SQLiteDatabase db) throws Exception {
        try (Cursor cursor = db.rawQuery("pragma integrity_check", null)) {
            if (!cursor.moveToFirst() || !"ok".equalsIgnoreCase(cursor.getString(0))) {
                throw new IllegalStateException("local database integrity check failed");
            }
        }
        try (Cursor cursor = db.rawQuery("pragma foreign_key_check", null)) {
            if (cursor.moveToFirst()) throw new IllegalStateException("local database foreign keys are invalid");
        }
        String managedRoot = booksDirectory.getCanonicalPath() + File.separator;
        try (Cursor cursor = db.rawQuery("select relative_path from books", null)) {
            while (cursor.moveToNext()) {
                File file = new File(context.getFilesDir(), cursor.getString(0));
                if (!file.getCanonicalPath().startsWith(managedRoot) || !file.isFile()) {
                    throw new IllegalStateException("managed book file is missing or outside storage");
                }
            }
        }
    }

    private void retryPendingFileDeletions() {
        SQLiteDatabase db = getWritableDatabase();
        ArrayList<String> completed = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("select relative_path from pending_file_deletions", null)) {
            while (cursor.moveToNext()) {
                String relative = cursor.getString(0);
                File file = new File(context.getFilesDir(), relative);
                if (!file.exists() || file.delete()) completed.add(relative);
            }
        }
        for (String relative : completed) {
            db.delete("pending_file_deletions", "relative_path=?", new String[]{relative});
        }
    }

    private String managedRelativePath(File file) throws Exception {
        String root = booksDirectory.getCanonicalPath() + File.separator;
        String path = file.getCanonicalPath();
        if (!path.startsWith(root)) throw new IllegalArgumentException("book path is outside managed storage");
        return "books/" + path.substring(root.length());
    }

    private static String safe(String value) { return value == null ? "" : value; }
    private static String safeEncoding(String value) { return value == null || value.isEmpty() ? "UTF-8" : value; }

    private static String syncColumn(String key) {
        switch (key) {
            case "sync_configured_email": return "configured_email";
            case "sync_email": return "authenticated_email";
            case "sync_device_id": return "device_id";
            case "sync_device_name": return "device_name";
            case "sync_server_url": return "server_url";
            case "sync_started": return "has_started";
            case "sync_active_server_url": return "credential_server_url";
            case "sync_active_email": return "active_email";
            case "sync_active_device_name": return "active_device_name";
            default: throw new IllegalArgumentException("unknown sync configuration key");
        }
    }

    private static String legacyFingerprint(SharedPreferences preferences) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        ArrayList<String> keys = new ArrayList<>(preferences.getAll().keySet());
        Collections.sort(keys);
        for (String key : keys) {
            if (key.equals("sync_token_ciphertext") || key.equals("sync_token_iv")) continue;
            digest.update(key.getBytes(StandardCharsets.UTF_8));
            Object value = preferences.getAll().get(key);
            digest.update(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder result = new StringBuilder();
        for (byte value : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return result.toString();
    }
}
