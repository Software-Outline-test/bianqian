package net.micode.notes.gtask.remote;

import android.content.ContentResolver;
import android.database.Cursor;
import android.text.TextUtils;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.gtask.data.Node;
import net.micode.notes.gtask.data.Task;
import net.micode.notes.gtask.data.TaskList;
import net.micode.notes.model.RecycleBin;

import java.util.Map;

/** Freeze recycled records on both sides until restore or permanent deletion is confirmed. */
public final class RecycleBinSync {
    private RecycleBinSync() { }

    public static void exclude(ContentResolver resolver, Map<String, Node> remote,
            Map<String, TaskList> folders) {
        try (Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI,
                new String[] {NoteColumns.GTASK_ID, NoteColumns.TYPE}, RecycleBin.RECYCLED,
                null, null)) {
            if (cursor == null) {
                throw new IllegalStateException("Cannot protect recycled sync records");
            }
            while (cursor.moveToNext()) {
                String gid = cursor.getString(0);
                if (TextUtils.isEmpty(gid)) {
                    continue;
                }
                remote.remove(gid);
                TaskList folder = folders.get(gid);
                if (cursor.getInt(1) == Notes.TYPE_FOLDER && folder != null) {
                    for (Task task : folder.getChildTaskList()) {
                        remote.remove(task.getGid());
                    }
                }
            }
        }
    }
}
