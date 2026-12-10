package net.micode.notes;

import android.app.Activity;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.widget.EditText;
import android.widget.PopupMenu;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.NoteEditSession;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.NoteEditActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;

/** Attachment persistence, editing checkpoints, menus and live character counts. */
public class NoteAttachmentsTest extends NoteFeatureTestCase {
    private String attachmentJson(String suffix) {
        return net.micode.notes.model.NoteAttachments.encode(Arrays.asList(
                new net.micode.notes.model.NoteAttachments.Entry(android.net.Uri.parse(
                        "content://documents.test/" + suffix), "sample.pdf", "application/pdf")));
    }

    public void testAttachmentOnlyNoteIsSavedAndEmptyCheckpointDiscardsIt() {
        WorkingNote note = WorkingNote.createEmptyNote(context, 0, -1, Notes.TYPE_WIDGET_INVALIDE, 0);
        NoteEditSession checkpoint = note.beginEditSession();
        note.setAttachments(attachmentJson("new"));
        assertFalse(note.isBlankNewNote()); assertTrue(checkpoint.hasChanges(note));
        assertTrue(note.saveNote());
        assertEquals(note.getAttachments(), WorkingNote.load(context, note.getNoteId()).getAttachments());
        assertTrue(note.discardChanges(checkpoint));
        assertEquals(0, resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, note.getNoteId()),
                null, null, null, null).getCount());
    }

    public void testAttachmentCheckpointRestoresAfterAutosaveAndRemoval() {
        WorkingNote note = saved("body", 0); note.setAttachments(attachmentJson("old")); assertTrue(note.saveNote());
        NoteEditSession checkpoint = NoteEditSession.fromBundle(note.beginEditSession().toBundle());
        note.setAttachments("[]"); assertTrue(note.saveNote()); assertTrue(checkpoint.hasChanges(note));
        assertTrue(note.discardChanges(checkpoint));
        assertEquals(attachmentJson("old"), WorkingNote.load(context, note.getNoteId()).getAttachments());
    }

    public void testAttachmentsSurviveRecycleAndAreClearedBySyncedPurge() {
        WorkingNote note = saved("body", 0); note.setAttachments(attachmentJson("kept")); assertTrue(note.saveNote());
        ContentValues value = new ContentValues(); value.put(NoteColumns.GTASK_ID, "remote-attachment-note");
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, note.getNoteId()), value, null, null);
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        assertEquals(attachmentJson("kept"), WorkingNote.load(context, note.getNoteId()).getAttachments());
        assertTrue(RecycleBin.restore(resolver, ids(note.getNoteId())).success);
        assertEquals(attachmentJson("kept"), WorkingNote.load(context, note.getNoteId()).getAttachments());
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        assertTrue(RecycleBin.purge(resolver, ids(note.getNoteId())).success);
        assertEquals("[]", text(note.getNoteId(), NoteColumns.ATTACHMENTS));
    }

    public void testAttachmentMetadataRejectsUnsafeUrisAndLimitsCount() {
        assertEquals(1, net.micode.notes.model.NoteAttachments.decode(attachmentJson("valid")).size());
        try {
            new net.micode.notes.model.NoteAttachments.Entry(android.net.Uri.parse("file:///private/file"), "x", "x");
            fail("File URI must be rejected");
        } catch (IllegalArgumentException expected) { }
        try { net.micode.notes.model.NoteAttachments.decode("invalid"); fail("Invalid JSON accepted"); }
        catch (IllegalArgumentException expected) { }
        ArrayList<net.micode.notes.model.NoteAttachments.Entry> entries = new ArrayList<>();
        for (int i = 0; i < 11; i++) { entries.add(net.micode.notes.model.NoteAttachments.decode(attachmentJson("x" + i)).get(0)); }
        try { net.micode.notes.model.NoteAttachments.encode(entries); fail("Attachment limit missing"); }
        catch (IllegalArgumentException expected) { }
    }

    public void testWordCountUnicodeWhitespaceAndPunctuation() {
        assertEquals(0, net.micode.notes.tool.NoteWordCount.count(null));
        assertEquals(0, net.micode.notes.tool.NoteWordCount.count(" \n\t\u3000"));
        assertEquals(6, net.micode.notes.tool.NoteWordCount.count("\u4e2d\u6587 abc!"));
        assertEquals(1, net.micode.notes.tool.NoteWordCount.count("\ud83d\ude00"));
    }

    public void testEditorCountUpdatesForTitleBodyAndChecklistWithoutUiMarkers() throws Exception {
        WorkingNote note = saved("abc", 0);
        editor = (NoteEditActivity) getInstrumentation().startActivitySync(new Intent(target, NoteEditActivity.class)
                .setAction(Intent.ACTION_INSERT_OR_EDIT).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        onMain(() -> {
            set(editor, NoteEditActivity.class, "mWorkingNote", note);
            note.setOnSettingStatusChangedListener(editor);
            invoke(editor, "initNoteScreen", new Class<?>[0]);
            ((EditText) editor.findViewById(R.id.note_title_input)).setText("T");
            ((EditText) editor.findViewById(R.id.note_edit_view)).setText("abc def");
        });
        onMain(() -> assertEquals(editor.getString(R.string.note_word_count, 7),
                ((android.widget.TextView) editor.findViewById(R.id.note_word_count)).getText().toString()));
        onMain(() -> note.setCheckListMode(Notes.TextNote.MODE_CHECK_LIST));
        onMain(() -> assertEquals(editor.getString(R.string.note_word_count, 7),
                ((android.widget.TextView) editor.findViewById(R.id.note_word_count)).getText().toString()));
        capture("attachments-word-count.png");
    }

    public void testEditorAttachmentMenuAndPickerCancellationPreserveNote() throws Exception {
        WorkingNote note = saved("body", 0); note.setAttachments(attachmentJson("existing")); assertTrue(note.saveNote());
        editor = (NoteEditActivity) getInstrumentation().startActivitySync(new Intent(target, NoteEditActivity.class)
                .setAction(Intent.ACTION_INSERT_OR_EDIT).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        onMain(() -> {
            set(editor, NoteEditActivity.class, "mWorkingNote", note);
            android.widget.PopupMenu popup = new android.widget.PopupMenu(editor, editor.findViewById(R.id.more_options));
            editor.onPrepareOptionsMenu(popup.getMenu());
            assertNotNull(popup.getMenu().findItem(R.id.menu_attachments));
            assertNull(popup.getMenu().findItem(R.id.menu_new_note));
            for (int i = 0; i < popup.getMenu().size(); i++) {
                assertFalse(getInstrumentation().getTargetContext().getString(R.string.menu_delete)
                        .contentEquals(popup.getMenu().getItem(i).getTitle()));
            }
            invoke(editor, "onActivityResult", new Class<?>[] {int.class, int.class, Intent.class}, 740, Activity.RESULT_CANCELED, null);
        });
        assertEquals(attachmentJson("existing"), note.getAttachments());
    }

}
