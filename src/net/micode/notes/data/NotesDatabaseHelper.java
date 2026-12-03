/*
 * Copyright (c) 2010-2011, The MiCode Open Source Community (www.micode.net)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.micode.notes.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.DataConstants;
import net.micode.notes.data.Notes.NoteColumns;


public class NotesDatabaseHelper extends SQLiteOpenHelper {
    private static final String DB_NAME = "note.db";

    private static final int DB_VERSION = 9;

    public interface TABLE {
        public static final String NOTE = "note";

        public static final String DATA = "data";
    }

    private static final String TAG = "NotesDatabaseHelper";

    private static NotesDatabaseHelper mInstance;

    private static final String CREATE_NOTE_TABLE_SQL =
        "CREATE TABLE " + TABLE.NOTE + "(" +
            NoteColumns.ID + " INTEGER PRIMARY KEY," +
            NoteColumns.PARENT_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.ALERTED_DATE + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.BG_COLOR_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.CREATED_DATE + " INTEGER NOT NULL DEFAULT (strftime('%s','now') * 1000)," +
            NoteColumns.HAS_ATTACHMENT + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.MODIFIED_DATE + " INTEGER NOT NULL DEFAULT (strftime('%s','now') * 1000)," +
            NoteColumns.NOTES_COUNT + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.SNIPPET + " TEXT NOT NULL DEFAULT ''," +
            NoteColumns.TYPE + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.WIDGET_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.WIDGET_TYPE + " INTEGER NOT NULL DEFAULT -1," +
            NoteColumns.SYNC_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.LOCAL_MODIFIED + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.ORIGIN_PARENT_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.GTASK_ID + " TEXT NOT NULL DEFAULT ''," +
            NoteColumns.VERSION + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.TAGS + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.RECYCLED_DATE + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.RECYCLE_PARENT_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.RECYCLE_GROUP + " TEXT NOT NULL DEFAULT ''," +
            NoteColumns.TITLE + " TEXT NOT NULL DEFAULT ''," +
            NoteColumns.PINNED + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.ATTACHMENTS + " TEXT NOT NULL DEFAULT '[]'" +
        ")";

    private static final String CREATE_DATA_TABLE_SQL =
        "CREATE TABLE " + TABLE.DATA + "(" +
            DataColumns.ID + " INTEGER PRIMARY KEY," +
            DataColumns.MIME_TYPE + " TEXT NOT NULL," +
            DataColumns.NOTE_ID + " INTEGER NOT NULL DEFAULT 0," +
            NoteColumns.CREATED_DATE + " INTEGER NOT NULL DEFAULT (strftime('%s','now') * 1000)," +
            NoteColumns.MODIFIED_DATE + " INTEGER NOT NULL DEFAULT (strftime('%s','now') * 1000)," +
            DataColumns.CONTENT + " TEXT NOT NULL DEFAULT ''," +
            DataColumns.DATA1 + " INTEGER," +
            DataColumns.DATA2 + " INTEGER," +
            DataColumns.DATA3 + " TEXT NOT NULL DEFAULT ''," +
            DataColumns.DATA4 + " TEXT NOT NULL DEFAULT ''," +
            DataColumns.DATA5 + " TEXT NOT NULL DEFAULT ''" +
        ")";

    private static final String CREATE_DATA_NOTE_ID_INDEX_SQL =
        "CREATE INDEX IF NOT EXISTS note_id_index ON " +
        TABLE.DATA + "(" + DataColumns.NOTE_ID + ");";

    /**
     * Increase folder's note count when move note to the folder
     */
    private static final String NOTE_INCREASE_FOLDER_COUNT_ON_UPDATE_TRIGGER =
        "CREATE TRIGGER increase_folder_count_on_update "+
        " AFTER UPDATE OF " + NoteColumns.PARENT_ID + " ON " + TABLE.NOTE +
        " BEGIN " +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.NOTES_COUNT + "=" + NoteColumns.NOTES_COUNT + " + 1" +
        "  WHERE " + NoteColumns.ID + "=new." + NoteColumns.PARENT_ID + ";" +
        " END";

    /**
     * Decrease folder's note count when move note from folder
     */
    private static final String NOTE_DECREASE_FOLDER_COUNT_ON_UPDATE_TRIGGER =
        "CREATE TRIGGER decrease_folder_count_on_update " +
        " AFTER UPDATE OF " + NoteColumns.PARENT_ID + " ON " + TABLE.NOTE +
        " BEGIN " +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.NOTES_COUNT + "=" + NoteColumns.NOTES_COUNT + "-1" +
        "  WHERE " + NoteColumns.ID + "=old." + NoteColumns.PARENT_ID +
        "  AND " + NoteColumns.NOTES_COUNT + ">0" + ";" +
        " END";

    /**
     * Increase folder's note count when insert new note to the folder
     */
    private static final String NOTE_INCREASE_FOLDER_COUNT_ON_INSERT_TRIGGER =
        "CREATE TRIGGER increase_folder_count_on_insert " +
        " AFTER INSERT ON " + TABLE.NOTE +
        " BEGIN " +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.NOTES_COUNT + "=" + NoteColumns.NOTES_COUNT + " + 1" +
        "  WHERE " + NoteColumns.ID + "=new." + NoteColumns.PARENT_ID + ";" +
        " END";

    /**
     * Decrease folder's note count when delete note from the folder
     */
    private static final String NOTE_DECREASE_FOLDER_COUNT_ON_DELETE_TRIGGER =
        "CREATE TRIGGER decrease_folder_count_on_delete " +
        " AFTER DELETE ON " + TABLE.NOTE +
        " BEGIN " +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.NOTES_COUNT + "=" + NoteColumns.NOTES_COUNT + "-1" +
        "  WHERE " + NoteColumns.ID + "=old." + NoteColumns.PARENT_ID +
        "  AND " + NoteColumns.NOTES_COUNT + ">0;" +
        " END";

    /**
     * Update note's content when insert data with type {@link DataConstants#NOTE}
     */
    private static final String DATA_UPDATE_NOTE_CONTENT_ON_INSERT_TRIGGER =
        "CREATE TRIGGER update_note_content_on_insert " +
        " AFTER INSERT ON " + TABLE.DATA +
        " WHEN new." + DataColumns.MIME_TYPE + "='" + DataConstants.NOTE + "'" +
        " BEGIN" +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.SNIPPET + "=new." + DataColumns.CONTENT +
        "  WHERE " + NoteColumns.ID + "=new." + DataColumns.NOTE_ID + ";" +
        " END";

    /**
     * Update note's content when data with {@link DataConstants#NOTE} type has changed
     */
    private static final String DATA_UPDATE_NOTE_CONTENT_ON_UPDATE_TRIGGER =
        "CREATE TRIGGER update_note_content_on_update " +
        " AFTER UPDATE ON " + TABLE.DATA +
        " WHEN old." + DataColumns.MIME_TYPE + "='" + DataConstants.NOTE + "'" +
        " BEGIN" +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.SNIPPET + "=new." + DataColumns.CONTENT +
        "  WHERE " + NoteColumns.ID + "=new." + DataColumns.NOTE_ID + ";" +
        " END";

    /**
     * Update note's content when data with {@link DataConstants#NOTE} type has deleted
     */
    private static final String DATA_UPDATE_NOTE_CONTENT_ON_DELETE_TRIGGER =
        "CREATE TRIGGER update_note_content_on_delete " +
        " AFTER delete ON " + TABLE.DATA +
        " WHEN old." + DataColumns.MIME_TYPE + "='" + DataConstants.NOTE + "'" +
        " BEGIN" +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.SNIPPET + "=''" +
        "  WHERE " + NoteColumns.ID + "=old." + DataColumns.NOTE_ID + ";" +
        " END";

    /**
     * Delete datas belong to note which has been deleted
     */
    private static final String NOTE_DELETE_DATA_ON_DELETE_TRIGGER =
        "CREATE TRIGGER delete_data_on_delete " +
        " AFTER DELETE ON " + TABLE.NOTE +
        " BEGIN" +
        "  DELETE FROM " + TABLE.DATA +
        "   WHERE " + DataColumns.NOTE_ID + "=old." + NoteColumns.ID + ";" +
        " END";

    /**
     * Delete notes belong to folder which has been deleted
     */
    private static final String FOLDER_DELETE_NOTES_ON_DELETE_TRIGGER =
        "CREATE TRIGGER folder_delete_notes_on_delete " +
        " AFTER DELETE ON " + TABLE.NOTE +
        " BEGIN" +
        "  DELETE FROM " + TABLE.NOTE +
        "   WHERE " + NoteColumns.PARENT_ID + "=old." + NoteColumns.ID + ";" +
        " END";

    /**
     * Move notes belong to folder which has been moved to trash folder
     */
    private static final String FOLDER_MOVE_NOTES_ON_TRASH_TRIGGER =
        "CREATE TRIGGER folder_move_notes_on_trash " +
        " AFTER UPDATE ON " + TABLE.NOTE +
        " WHEN new." + NoteColumns.PARENT_ID + "=" + Notes.ID_TRASH_FOLER +
        " BEGIN" +
        "  UPDATE " + TABLE.NOTE +
        "   SET " + NoteColumns.PARENT_ID + "=" + Notes.ID_TRASH_FOLER +
        "  WHERE " + NoteColumns.PARENT_ID + "=old." + NoteColumns.ID + ";" +
        " END";

    public NotesDatabaseHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    public void createNoteTable(SQLiteDatabase db) {
        db.execSQL(CREATE_NOTE_TABLE_SQL);
        reCreateNoteTableTriggers(db);
        createSystemFolder(db);
        Log.d(TAG, "note table has been created");
    }

    private void reCreateNoteTableTriggers(SQLiteDatabase db) {
        db.execSQL("DROP TRIGGER IF EXISTS increase_folder_count_on_update");
        db.execSQL("DROP TRIGGER IF EXISTS decrease_folder_count_on_update");
        db.execSQL("DROP TRIGGER IF EXISTS decrease_folder_count_on_delete");
        db.execSQL("DROP TRIGGER IF EXISTS delete_data_on_delete");
        db.execSQL("DROP TRIGGER IF EXISTS increase_folder_count_on_insert");
        db.execSQL("DROP TRIGGER IF EXISTS folder_delete_notes_on_delete");
        db.execSQL("DROP TRIGGER IF EXISTS folder_move_notes_on_trash");

        db.execSQL(NOTE_INCREASE_FOLDER_COUNT_ON_UPDATE_TRIGGER);
        db.execSQL(NOTE_DECREASE_FOLDER_COUNT_ON_UPDATE_TRIGGER);
        db.execSQL(NOTE_DECREASE_FOLDER_COUNT_ON_DELETE_TRIGGER);
        db.execSQL(NOTE_DELETE_DATA_ON_DELETE_TRIGGER);
        db.execSQL(NOTE_INCREASE_FOLDER_COUNT_ON_INSERT_TRIGGER);
        db.execSQL(FOLDER_DELETE_NOTES_ON_DELETE_TRIGGER);
        db.execSQL(FOLDER_MOVE_NOTES_ON_TRASH_TRIGGER);
    }

    private void createSystemFolder(SQLiteDatabase db) {
        ContentValues values = new ContentValues();

        /**
         * call record foler for call notes
         */
        values.put(NoteColumns.ID, Notes.ID_CALL_RECORD_FOLDER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insertWithOnConflict(TABLE.NOTE, null, values, SQLiteDatabase.CONFLICT_IGNORE);

        /**
         * root folder which is default folder
         */
        values.clear();
        values.put(NoteColumns.ID, Notes.ID_ROOT_FOLDER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insertWithOnConflict(TABLE.NOTE, null, values, SQLiteDatabase.CONFLICT_IGNORE);

        /**
         * temporary folder which is used for moving note
         */
        values.clear();
        values.put(NoteColumns.ID, Notes.ID_TEMPARAY_FOLDER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insertWithOnConflict(TABLE.NOTE, null, values, SQLiteDatabase.CONFLICT_IGNORE);

        /**
         * create trash folder
         */
        values.clear();
        values.put(NoteColumns.ID, Notes.ID_TRASH_FOLER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insertWithOnConflict(TABLE.NOTE, null, values, SQLiteDatabase.CONFLICT_IGNORE);
        values.clear();
        values.put(NoteColumns.ID, Notes.ID_RECYCLE_FOLDER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insertWithOnConflict(TABLE.NOTE, null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }

    public void createDataTable(SQLiteDatabase db) {
        db.execSQL(CREATE_DATA_TABLE_SQL);
        reCreateDataTableTriggers(db);
        db.execSQL(CREATE_DATA_NOTE_ID_INDEX_SQL);
        Log.d(TAG, "data table has been created");
    }

    private void reCreateDataTableTriggers(SQLiteDatabase db) {
        db.execSQL("DROP TRIGGER IF EXISTS update_note_content_on_insert");
        db.execSQL("DROP TRIGGER IF EXISTS update_note_content_on_update");
        db.execSQL("DROP TRIGGER IF EXISTS update_note_content_on_delete");

        db.execSQL(DATA_UPDATE_NOTE_CONTENT_ON_INSERT_TRIGGER);
        db.execSQL(DATA_UPDATE_NOTE_CONTENT_ON_UPDATE_TRIGGER);
        db.execSQL(DATA_UPDATE_NOTE_CONTENT_ON_DELETE_TRIGGER);
    }

    static synchronized NotesDatabaseHelper getInstance(Context context) {
        if (mInstance == null) {
            mInstance = new NotesDatabaseHelper(context);
        }
        return mInstance;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        createNoteTable(db);
        createDataTable(db);
        createIdAllocator(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        for (int version = oldVersion; version < newVersion; version++) {
            switch (version) {
                case 1:
                    upgradeToV2(db);
                    break;
                case 2:
                    upgradeToV3(db);
                    break;
                case 3:
                    upgradeToV4(db);
                    break;
                case 4:
                    // Additive migration: existing notes, IDs and content are preserved.
                    ensureColumn(db, TABLE.NOTE, NoteColumns.TAGS,
                            "INTEGER NOT NULL DEFAULT 0");
                    break;
                case 5:
                    ensureColumn(db, TABLE.NOTE, NoteColumns.RECYCLED_DATE,
                            "INTEGER NOT NULL DEFAULT 0");
                    ensureColumn(db, TABLE.NOTE, NoteColumns.RECYCLE_PARENT_ID,
                            "INTEGER NOT NULL DEFAULT 0");
                    ensureColumn(db, TABLE.NOTE, NoteColumns.RECYCLE_GROUP,
                            "TEXT NOT NULL DEFAULT ''");
                    ContentValues recycle = new ContentValues();
                    recycle.put(NoteColumns.ID, Notes.ID_RECYCLE_FOLDER);
                    recycle.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
                    db.insertWithOnConflict(TABLE.NOTE, null, recycle,
                            SQLiteDatabase.CONFLICT_IGNORE);
                    break;
                case 6:
                    ensureColumn(db, TABLE.NOTE, NoteColumns.TITLE, "TEXT NOT NULL DEFAULT ''");
                    break;
                case 7:
                    ensureColumn(db, TABLE.NOTE, NoteColumns.PINNED, "INTEGER NOT NULL DEFAULT 0");
                    break;
                case 8:
                    ensureColumn(db, TABLE.NOTE, NoteColumns.ATTACHMENTS, "TEXT NOT NULL DEFAULT '[]'");
                    break;
                default:
                    throw new IllegalStateException("Unsupported notes database version " + version);
            }
        }
        reCreateNoteTableTriggers(db);
        reCreateDataTableTriggers(db);
        db.execSQL(CREATE_DATA_NOTE_ID_INDEX_SQL);
        createIdAllocator(db);
    }

    private void createIdAllocator(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS note_id_allocator (singleton INTEGER PRIMARY KEY,"
                + " last_id INTEGER NOT NULL)");
        db.execSQL("INSERT OR IGNORE INTO note_id_allocator(singleton,last_id)"
                + " SELECT 1,MAX(0,COALESCE(MAX(_id),0)) FROM note");
    }

    /** Permanent deletion must not make an old folder ID or shortcut refer to a new note. */
    public long insertNote(SQLiteDatabase db, ContentValues original) {
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues(original);
            if (!values.containsKey(NoteColumns.ID)) {
                try (Cursor cursor = db.rawQuery("SELECT MAX(last_id,"
                        + "(SELECT COALESCE(MAX(_id),0) FROM note))"
                        + " FROM note_id_allocator WHERE singleton=1", null)) {
                    if (!cursor.moveToFirst() || cursor.getLong(0) == Long.MAX_VALUE) {
                        throw new IllegalStateException("No note identifiers available");
                    }
                    values.put(NoteColumns.ID, cursor.getLong(0) + 1);
                }
            }
            long id = db.insert(TABLE.NOTE, null, values);
            if (id > 0) {
                db.execSQL("UPDATE note_id_allocator SET last_id=MAX(last_id,?) WHERE singleton=1",
                        new Object[] {id});
            }
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    private void upgradeToV2(SQLiteDatabase db) {
        if (!hasTable(db, TABLE.NOTE)) {
            createNoteTable(db);
        } else {
            ensureColumn(db, TABLE.NOTE, NoteColumns.PARENT_ID, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.ALERTED_DATE, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.BG_COLOR_ID, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.CREATED_DATE, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.HAS_ATTACHMENT, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.MODIFIED_DATE, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.NOTES_COUNT, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.SNIPPET, "TEXT NOT NULL DEFAULT ''");
            ensureColumn(db, TABLE.NOTE, NoteColumns.TYPE, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.WIDGET_ID, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.WIDGET_TYPE, "INTEGER NOT NULL DEFAULT -1");
            ensureColumn(db, TABLE.NOTE, NoteColumns.SYNC_ID, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.LOCAL_MODIFIED, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.NOTE, NoteColumns.ORIGIN_PARENT_ID, "INTEGER NOT NULL DEFAULT 0");
            createSystemFolder(db);
        }
        if (!hasTable(db, TABLE.DATA)) {
            createDataTable(db);
        } else {
            ensureColumn(db, TABLE.DATA, DataColumns.MIME_TYPE, "TEXT NOT NULL DEFAULT ''");
            ensureColumn(db, TABLE.DATA, DataColumns.NOTE_ID, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.DATA, NoteColumns.CREATED_DATE, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.DATA, NoteColumns.MODIFIED_DATE, "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(db, TABLE.DATA, DataColumns.CONTENT, "TEXT NOT NULL DEFAULT ''");
            ensureColumn(db, TABLE.DATA, DataColumns.DATA1, "INTEGER");
            ensureColumn(db, TABLE.DATA, DataColumns.DATA2, "INTEGER");
            ensureColumn(db, TABLE.DATA, DataColumns.DATA3, "TEXT NOT NULL DEFAULT ''");
            ensureColumn(db, TABLE.DATA, DataColumns.DATA4, "TEXT NOT NULL DEFAULT ''");
            ensureColumn(db, TABLE.DATA, DataColumns.DATA5, "TEXT NOT NULL DEFAULT ''");
        }
    }

    private void upgradeToV3(SQLiteDatabase db) {
        // drop unused triggers
        db.execSQL("DROP TRIGGER IF EXISTS update_note_modified_date_on_insert");
        db.execSQL("DROP TRIGGER IF EXISTS update_note_modified_date_on_delete");
        db.execSQL("DROP TRIGGER IF EXISTS update_note_modified_date_on_update");
        // add a column for gtask id
        ensureColumn(db, TABLE.NOTE, NoteColumns.GTASK_ID, "TEXT NOT NULL DEFAULT ''");
        // add a trash system folder
        ContentValues values = new ContentValues();
        values.put(NoteColumns.ID, Notes.ID_TRASH_FOLER);
        values.put(NoteColumns.TYPE, Notes.TYPE_SYSTEM);
        db.insertWithOnConflict(TABLE.NOTE, null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }

    private void upgradeToV4(SQLiteDatabase db) {
        ensureColumn(db, TABLE.NOTE, NoteColumns.VERSION, "INTEGER NOT NULL DEFAULT 0");
    }

    private boolean hasTable(SQLiteDatabase db, String table) {
        Cursor cursor = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name=?",
                new String[] { table });
        try {
            return cursor.moveToFirst();
        } finally {
            cursor.close();
        }
    }

    private void ensureColumn(SQLiteDatabase db, String table, String column, String definition) {
        Cursor cursor = db.rawQuery("PRAGMA table_info(" + table + ")", null);
        try {
            while (cursor.moveToNext()) {
                if (column.equalsIgnoreCase(cursor.getString(1))) {
                    return;
                }
            }
        } finally {
            cursor.close();
        }
        db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }
}
