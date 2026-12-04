package net.micode.notes.model;

import android.appwidget.AppWidgetManager;
import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.OperationApplicationException;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.os.Bundle;
import android.os.RemoteException;
import android.text.TextUtils;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.tool.SafeLog;

import java.util.ArrayList;

/** A user-confirmed checkpoint, independent of background autosaves. */
public final class NoteEditSession {
    private static final String NOTE_ID = "checkpoint_note_id";
    private static final String NOTE_ROW = "checkpoint_note";
    private static final String DATA_ROWS = "checkpoint_data";
    private static final String[] EDITABLE_COLUMNS = {
        NoteColumns.PARENT_ID, NoteColumns.ALERTED_DATE, NoteColumns.BG_COLOR_ID,
        NoteColumns.WIDGET_ID, NoteColumns.WIDGET_TYPE, NoteColumns.TAGS,
        NoteColumns.MODIFIED_DATE, NoteColumns.SNIPPET, NoteColumns.TITLE, NoteColumns.ATTACHMENTS
    };

    private final long mNoteId;
    private final ContentValues mNoteRow;
    private final ArrayList<ContentValues> mDataRows;

    private NoteEditSession(long noteId, ContentValues noteRow, ArrayList<ContentValues> dataRows) {
        mNoteId = noteId;
        mNoteRow = new ContentValues(noteRow);
        mDataRows = new ArrayList<ContentValues>();
        for (ContentValues row : dataRows) {
            mDataRows.add(new ContentValues(row));
        }
    }

    static NoteEditSession capture(Context context, WorkingNote note) {
        long id = note.getNoteId();
        ContentValues values = new ContentValues();
        ArrayList<ContentValues> data = new ArrayList<ContentValues>();
        if (id > 0) {
            ContentResolver resolver = context.getContentResolver();
            try (Cursor cursor = resolver.query(ContentUris.withAppendedId(
                    Notes.CONTENT_NOTE_URI, id), EDITABLE_COLUMNS, null, null, null)) {
                if (cursor == null || !cursor.moveToFirst()) {
                    throw new IllegalStateException("Cannot read saved note checkpoint");
                }
                DatabaseUtils.cursorRowToContentValues(cursor, values);
            }
            try (Cursor cursor = resolver.query(Notes.CONTENT_DATA_URI, null,
                    DataColumns.NOTE_ID + "=?", new String[] { String.valueOf(id) }, null)) {
                if (cursor == null) {
                    throw new IllegalStateException("Cannot read saved note data checkpoint");
                }
                while (cursor.moveToNext()) {
                    ContentValues row = new ContentValues();
                    DatabaseUtils.cursorRowToContentValues(cursor, row);
                    data.add(row);
                }
            }
        }
        return new NoteEditSession(id, values, data);
    }

    public Bundle toBundle() {
        Bundle state = new Bundle();
        state.putLong(NOTE_ID, mNoteId);
        state.putParcelable(NOTE_ROW, new ContentValues(mNoteRow));
        ArrayList<ContentValues> data = new ArrayList<ContentValues>();
        for (ContentValues row : mDataRows) {
            data.add(new ContentValues(row));
        }
        state.putParcelableArrayList(DATA_ROWS, data);
        return state;
    }

    public static NoteEditSession fromBundle(Bundle state) {
        ContentValues note = state.getParcelable(NOTE_ROW);
        ArrayList<ContentValues> data = state.getParcelableArrayList(DATA_ROWS);
        if (!state.containsKey(NOTE_ID) || note == null || data == null) {
            throw new IllegalArgumentException("Invalid note edit checkpoint");
        }
        return new NoteEditSession(state.getLong(NOTE_ID), note, data);
    }

    public boolean hasChanges(WorkingNote note) {
        if (mNoteId == 0) {
            return note.existInDatabase() || !note.isBlankNewNote();
        }
        return !TextUtils.equals(mNoteRow.getAsString(NoteColumns.ATTACHMENTS), note.getAttachments())
                || note.getNoteId() != mNoteId
                || !TextUtils.equals(mNoteRow.getAsString(NoteColumns.TITLE), note.getTitle())
                || !TextUtils.equals(savedText(), note.getContent())
                || !TextUtils.equals(savedMap(), note.getMindMap())
                || savedMode() != note.getCheckListMode()
                || number(NoteColumns.PARENT_ID, 0) != note.getFolderId()
                || getAlertDate() != note.getAlertDate()
                || number(NoteColumns.BG_COLOR_ID, 0) != note.getBgColorId()
                || number(NoteColumns.TAGS, 0) != note.getTags()
                || getWidgetId() != note.getWidgetId()
                || getWidgetType() != note.getWidgetType();
    }

    /** The provider commits the entire rollback in a transaction, including cascaded deletion. */
    boolean discard(Context context, long currentId) {
        if (mNoteId == 0 && currentId == 0) {
            return true;
        }
        if (currentId <= 0 || (mNoteId > 0 && currentId != mNoteId)) {
            return false;
        }
        ArrayList<ContentProviderOperation> operations = new ArrayList<ContentProviderOperation>();
        if (mNoteId == 0) {
            operations.add(ContentProviderOperation.newDelete(
                    ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, currentId))
                    .withSelection(RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + "=?",
                            new String[] { String.valueOf(Notes.TYPE_NOTE) })
                    .withExpectedCount(1).build());
        } else {
            operations.add(ContentProviderOperation.newDelete(Notes.CONTENT_DATA_URI)
                    .withSelection(DataColumns.NOTE_ID + "=?",
                            new String[] { String.valueOf(mNoteId) }).build());
            for (ContentValues row : mDataRows) {
                operations.add(ContentProviderOperation.newInsert(Notes.CONTENT_DATA_URI)
                        .withValues(new ContentValues(row)).build());
            }
            ContentValues restored = new ContentValues(mNoteRow);
            // Preserve sync IDs and advance the provider version so a rollback can be synced.
            restored.put(NoteColumns.LOCAL_MODIFIED, 1);
            operations.add(ContentProviderOperation.newUpdate(
                    ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, mNoteId))
                    .withValues(restored).withSelection(RecycleBin.ACTIVE, null)
                    .withExpectedCount(1).build());
        }
        try {
            ContentProviderResult[] results = context.getContentResolver()
                    .applyBatch(Notes.AUTHORITY, operations);
            return results != null && results.length == operations.size();
        } catch (RemoteException | OperationApplicationException | RuntimeException error) {
            SafeLog.error("NoteEditSession", "Discard note changes failed", error);
            return false;
        }
    }

    public long getAlertDate() {
        return number(NoteColumns.ALERTED_DATE, 0);
    }

    public int getWidgetId() {
        return (int) number(NoteColumns.WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
    }

    public int getWidgetType() {
        return (int) number(NoteColumns.WIDGET_TYPE, Notes.TYPE_WIDGET_INVALIDE);
    }

    private long number(String column, long fallback) {
        Long value = mNoteRow.getAsLong(column);
        return value == null ? fallback : value;
    }

    private ContentValues textRow() {
        for (ContentValues row : mDataRows) {
            if (TextNote.CONTENT_ITEM_TYPE.equals(row.getAsString(DataColumns.MIME_TYPE))) {
                return row;
            }
        }
        return null;
    }

    private String savedText() {
        ContentValues row = textRow();
        return row == null ? "" : row.getAsString(DataColumns.CONTENT);
    }

    private int savedMode() {
        ContentValues row = textRow();
        Integer mode = row == null ? null : row.getAsInteger(TextNote.MODE);
        return mode == null ? 0 : mode;
    }
    private String savedMap() { ContentValues row=textRow();String value=row==null?null:row.getAsString(TextNote.MIND_MAP);return value==null?"":value; }
}
