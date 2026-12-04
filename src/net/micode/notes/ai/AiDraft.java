package net.micode.notes.ai;

import android.content.Context;
import android.content.Intent;
import net.micode.notes.data.Notes;
import net.micode.notes.tool.DataUtils;
import net.micode.notes.ui.NoteEditActivity;

public final class AiDraft {
    private AiDraft() { }
    public static Intent editorIntent(Context context, AiSessionStore.Session source) {
        AiSessionStore.Selection selected = source.selection;
        if (selected == null) { throw new IllegalArgumentException("No reviewed draft"); }
        String title = selected.useTitle ? selected.title : source.title;
        String body = selected.useBody ? selected.body : "";
        if (title.trim().isEmpty() && body.trim().isEmpty()) { throw new IllegalArgumentException("Empty draft"); }
        long folder = source.folder;
        if (folder != Notes.ID_ROOT_FOLDER && (folder <= 0 || !DataUtils.visibleInNoteDatabase(
                context.getContentResolver(), folder, Notes.TYPE_FOLDER))) { folder = Notes.ID_ROOT_FOLDER; }
        // Give the new editor its own handoff so the caller can discard the original preview safely.
        AiSessionStore.Session draft = new AiSessionStore.Session(title, body, selected.useBody && selected.checklist,
                0, -1, folder, source.tags | selected.tags);
        return new Intent(context, NoteEditActivity.class).setAction(Intent.ACTION_INSERT_OR_EDIT)
                .putExtra(Notes.INTENT_EXTRA_FOLDER_ID, folder).putExtra(Notes.INTENT_EXTRA_TAGS, draft.tags)
                .putExtra(AiSessionStore.EXTRA_DRAFT, AiSessionStore.put(draft));
    }
}
