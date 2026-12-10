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

package net.micode.notes.ui;

import android.content.Context;
import android.database.Cursor;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CursorAdapter;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.NoteSelection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;


public class NotesListAdapter extends CursorAdapter {
    private final NoteSelection mSelection = new NoteSelection();
    private boolean mChoiceMode;

    public NotesListAdapter(Context context) {
        super(context, null, 0);
    }

    @Override
    public View newView(Context context, Cursor cursor, ViewGroup parent) {
        return new NotesListItem(context);
    }

    @Override
    public void bindView(View view, Context context, Cursor cursor) {
        if (view instanceof NotesListItem) {
            NoteItemData itemData = new NoteItemData(context, cursor);
            ((NotesListItem) view).bind(context, itemData, mChoiceMode,
                    isSelectedItem(cursor.getPosition()));
        }
    }

    public void setCheckedItem(final int position, final boolean checked) {
        if (position < 0 || position >= getCount()) { return; }
        mSelection.setChecked(getItemId(position), checked);
        notifyDataSetChanged();
    }

    public boolean isInChoiceMode() {
        return mChoiceMode;
    }

    public void setChoiceMode(boolean mode) {
        mSelection.clear();
        mChoiceMode = mode;
        notifyDataSetChanged();
    }

    public void selectAll(boolean checked) {
        mSelection.selectAll(checked);
        notifyDataSetChanged();
    }

    public HashSet<Long> getSelectedItemIds() {
        return new HashSet<Long>(mSelection.selectedIds());
    }

    public int getSelectedCount() {
        return mSelection.size();
    }

    public boolean isAllSelected() {
        return mSelection.isAllSelected();
    }

    public boolean isSelectedItem(final int position) {
        return position >= 0 && position < getCount() && mSelection.contains(getItemId(position));
    }

    public boolean allSelectedPinned() { return mSelection.allPinned(); }
    public boolean hasSelectedFolders() { return mSelection.hasFolders(); }
    public boolean canMoveSelected() { return mSelection.canMove(); }
    public Map<Long, Boolean> getSelectedPinStates() { return mSelection.pinnedStates(); }

    public NoteItemData getSingleSelectedFolder(Context context) {
        long id = mSelection.singleFolderId();
        Cursor cursor = getCursor();
        if (id == 0 || cursor == null) { return null; }
        int position = cursor.getPosition();
        try {
            int idColumn = cursor.getColumnIndexOrThrow(NoteColumns.ID);
            for (int i = 0; i < cursor.getCount(); i++) {
                cursor.moveToPosition(i);
                if (cursor.getLong(idColumn) == id) { return new NoteItemData(context, cursor); }
            }
            return null;
        } finally { cursor.moveToPosition(position); }
    }

    @Override
    public void changeCursor(Cursor cursor) {
        updateSelection(cursor);
        super.changeCursor(cursor);
    }

    private void updateSelection(Cursor cursor) {
        ArrayList<NoteSelection.Item> items = new ArrayList<NoteSelection.Item>();
        if (cursor != null) {
            int position = cursor.getPosition();
            try {
                int id = cursor.getColumnIndexOrThrow(NoteColumns.ID);
                int type = cursor.getColumnIndexOrThrow(NoteColumns.TYPE);
                int pinned = cursor.getColumnIndexOrThrow(NoteColumns.PINNED);
                int parent = cursor.getColumnIndexOrThrow(NoteColumns.PARENT_ID);
                for (int i = 0; i < cursor.getCount(); i++) {
                    cursor.moveToPosition(i);
                    int itemType = cursor.getInt(type);
                    if (itemType == Notes.TYPE_NOTE || itemType == Notes.TYPE_FOLDER) {
                        items.add(new NoteSelection.Item(cursor.getLong(id), itemType == Notes.TYPE_FOLDER,
                                cursor.getInt(pinned) != 0, cursor.getLong(parent) != Notes.ID_CALL_RECORD_FOLDER));
                    }
                }
            } finally { cursor.moveToPosition(position); }
        }
        mSelection.replaceItems(items);
    }
}
