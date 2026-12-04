package net.micode.notes.ocr;

import android.content.Context;
import android.content.Intent;

import net.micode.notes.data.Notes;
import net.micode.notes.model.NoteTags;
import net.micode.notes.ui.NoteEditActivity;

/** A reviewed import remains an unsaved note until the existing editor saves it. */
public final class OcrDraft {
    public static final int MAX_TEXT_LENGTH = 60000;
    public static final int MAX_TITLE_LENGTH = 120;
    private OcrDraft() { }

    public static Intent editorIntent(Context context, long folder, int tags, String title, String text) {
        if (text == null || text.trim().length() == 0 || text.length() > MAX_TEXT_LENGTH
                || (title != null && title.length() > MAX_TITLE_LENGTH)) {
            throw new IllegalArgumentException("Invalid reviewed OCR text");
        }
        return new Intent(context, NoteEditActivity.class).setAction(Intent.ACTION_INSERT_OR_EDIT)
                .putExtra(Notes.INTENT_EXTRA_FOLDER_ID, folder)
                .putExtra(Notes.INTENT_EXTRA_TAGS, tags & NoteTags.ALL)
                .putExtra(Notes.INTENT_EXTRA_OCR_TEXT, text)
                .putExtra(Notes.INTENT_EXTRA_OCR_TITLE, title == null ? "" : title.trim());
    }
}
