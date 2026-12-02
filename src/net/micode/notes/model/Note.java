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

package net.micode.notes.model;
import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.OperationApplicationException;
import android.net.Uri;
import android.os.RemoteException;
import android.util.Log;
import net.micode.notes.tool.SafeLog;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.CallNote;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;

import java.util.ArrayList;


public class Note {
    private ContentValues mNoteDiffValues;
    private NoteData mNoteData;
    private static final String TAG = "Note";
    /**
     * Create a new note id for adding a new note to databases
     */
    public static synchronized long getNewNoteId(Context context, long folderId) {
        ContentValues values = newNoteValues(folderId);
        try {
            Uri uri = context.getContentResolver().insert(Notes.CONTENT_NOTE_URI, values);
            if (uri != null) {
                long noteId = ContentUris.parseId(uri);
                if (noteId > 0) {
                    return noteId;
                }
            }
        } catch (RuntimeException e) {
            SafeLog.error(TAG, "Create note failed", e);
        }
        Log.e(TAG, "Could not create note");
        return 0;
    }

    public Note() {
        mNoteDiffValues = new ContentValues();
        mNoteData = new NoteData();
    }

    public void setNoteValue(String key, String value) {
        mNoteDiffValues.put(key, value);
        mNoteDiffValues.put(NoteColumns.LOCAL_MODIFIED, 1);
        mNoteDiffValues.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
    }

    public void setTextData(String key, String value) {
        mNoteData.setTextData(key, value);
    }

    public void setTextDataId(long id) {
        mNoteData.setTextDataId(id);
    }

    public long getTextDataId() {
        return mNoteData.mTextDataId;
    }

    public void setCallDataId(long id) {
        mNoteData.setCallDataId(id);
    }

    public void setCallData(String key, String value) {
        mNoteData.setCallData(key, value);
    }

    public boolean isLocalModified() {
        return mNoteDiffValues.size() > 0 || mNoteData.isLocalModified();
    }

    private static ContentValues newNoteValues(long folderId) {
        ContentValues values = new ContentValues();
        long now = System.currentTimeMillis();
        values.put(NoteColumns.CREATED_DATE, now);
        values.put(NoteColumns.MODIFIED_DATE, now);
        values.put(NoteColumns.TYPE, Notes.TYPE_NOTE);
        values.put(NoteColumns.LOCAL_MODIFIED, 1);
        values.put(NoteColumns.PARENT_ID, folderId);
        return values;
    }

    public long createNote(Context context, long folderId) {
        return persist(context, 0, folderId);
    }

    public boolean syncNote(Context context, long noteId) {
        if (noteId <= 0) {
            throw new IllegalArgumentException("Wrong note id:" + noteId);
        }
        return !isLocalModified() || persist(context, noteId, 0) > 0;
    }

    /** Commit the note row and its data together; keep pending values on failure. */
    private long persist(Context context, long noteId, long folderId) {
        ArrayList<ContentProviderOperation> operations =
                new ArrayList<ContentProviderOperation>();
        boolean creating = noteId == 0;
        ContentValues values = creating ? newNoteValues(folderId) : new ContentValues();
        values.putAll(mNoteDiffValues);
        ContentProviderOperation.Builder noteOperation = creating
                ? ContentProviderOperation.newInsert(Notes.CONTENT_NOTE_URI)
                : ContentProviderOperation.newUpdate(
                        ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId))
                        .withSelection(RecycleBin.ACTIVE, null).withExpectedCount(1);
        operations.add(noteOperation.withValues(values).build());
        int textIndex = mNoteData.addOperation(operations, mNoteData.mTextDataValues,
                mNoteData.mTextDataId, TextNote.CONTENT_ITEM_TYPE, noteId);
        int callIndex = mNoteData.addOperation(operations, mNoteData.mCallDataValues,
                mNoteData.mCallDataId, CallNote.CONTENT_ITEM_TYPE, noteId);
        try {
            ContentProviderResult[] results = context.getContentResolver().applyBatch(
                    Notes.AUTHORITY, operations);
            if (results == null || results.length != operations.size()) {
                return 0;
            }
            long savedId = creating ? insertedId(results[0]) : noteId;
            if (savedId <= 0 || (!creating && !updatedOneRow(results[0]))) {
                return 0;
            }
            // Validate every result before changing any in-memory IDs or pending values.
            long textId = mNoteData.savedDataId(results, textIndex, mNoteData.mTextDataId);
            long callId = mNoteData.savedDataId(results, callIndex, mNoteData.mCallDataId);
            if (textId < 0 || callId < 0) {
                return 0;
            }
            mNoteData.mTextDataId = textId;
            mNoteData.mCallDataId = callId;
            mNoteData.mTextDataValues.clear();
            mNoteData.mCallDataValues.clear();
            mNoteDiffValues.clear();
            return savedId;
        } catch (RemoteException | OperationApplicationException | RuntimeException e) {
            SafeLog.error(TAG, "Save note transaction failed", e);
            return 0;
        }
    }

    private static long insertedId(ContentProviderResult result) {
        return result == null || result.uri == null ? 0 : ContentUris.parseId(result.uri);
    }

    private static boolean updatedOneRow(ContentProviderResult result) {
        return result != null && result.count != null && result.count == 1;
    }

    private class NoteData {
        private long mTextDataId;

        private ContentValues mTextDataValues;

        private long mCallDataId;

        private ContentValues mCallDataValues;

        private static final String TAG = "NoteData";

        public NoteData() {
            mTextDataValues = new ContentValues();
            mCallDataValues = new ContentValues();
            mTextDataId = 0;
            mCallDataId = 0;
        }

        boolean isLocalModified() {
            return mTextDataValues.size() > 0 || mCallDataValues.size() > 0;
        }

        void setTextDataId(long id) {
            if(id <= 0) {
                throw new IllegalArgumentException("Text data id should larger than 0");
            }
            mTextDataId = id;
        }

        void setCallDataId(long id) {
            if (id <= 0) {
                throw new IllegalArgumentException("Call data id should larger than 0");
            }
            mCallDataId = id;
        }

        void setCallData(String key, String value) {
            mCallDataValues.put(key, value);
            mNoteDiffValues.put(NoteColumns.LOCAL_MODIFIED, 1);
            mNoteDiffValues.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
        }

        void setTextData(String key, String value) {
            mTextDataValues.put(key, value);
            mNoteDiffValues.put(NoteColumns.LOCAL_MODIFIED, 1);
            mNoteDiffValues.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
        }

        private int addOperation(ArrayList<ContentProviderOperation> operations,
                ContentValues pending, long dataId, String mimeType, long noteId) {
            if (pending.size() == 0) {
                return -1;
            }
            ContentValues values = new ContentValues(pending);
            ContentProviderOperation.Builder operation;
            if (dataId == 0) {
                values.put(DataColumns.MIME_TYPE, mimeType);
                operation = ContentProviderOperation.newInsert(Notes.CONTENT_DATA_URI);
            } else {
                operation = ContentProviderOperation.newUpdate(
                        ContentUris.withAppendedId(Notes.CONTENT_DATA_URI, dataId))
                        .withExpectedCount(1);
            }
            operation.withValues(values);
            if (noteId == 0) {
                operation.withValueBackReference(DataColumns.NOTE_ID, 0);
            } else {
                operation.withValue(DataColumns.NOTE_ID, noteId);
            }
            int index = operations.size();
            operations.add(operation.build());
            return index;
        }

        private long savedDataId(ContentProviderResult[] results, int index, long oldId) {
            if (index < 0) {
                return oldId;
            }
            if (oldId == 0) {
                long id = insertedId(results[index]);
                return id > 0 ? id : -1;
            }
            return updatedOneRow(results[index]) ? oldId : -1;
        }
    }
}
