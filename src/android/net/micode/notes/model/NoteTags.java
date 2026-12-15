package net.micode.notes.model;

import android.content.Context;
import android.text.TextUtils;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;

import java.util.ArrayList;

/** Stable bit assignments: labels may be translated without changing saved categories. */
public final class NoteTags {
    public static final int STUDY = 1;
    public static final int WORK = 1 << 1;
    public static final int LIFE = 1 << 2;
    public static final int MEETING = 1 << 3;
    public static final int TODO = 1 << 4;
    public static final int IDEA = 1 << 5;
    public static final int REFERENCE = 1 << 6;
    public static final int IMPORTANT = 1 << 7;
    public static final int ALL = (1 << 8) - 1;

    // Index i labels bit i in saved notes. Append new labels and update ALL together.
    private static final int[] LABELS = {
        R.string.tag_study, R.string.tag_work, R.string.tag_life, R.string.tag_meeting,
        R.string.tag_todo, R.string.tag_idea, R.string.tag_reference, R.string.tag_important
    };

    private NoteTags() { }

    public static void validate(int mask) {
        if (mask < 0 || (mask & ~ALL) != 0) {
            throw new IllegalArgumentException("Unknown note tags: " + mask);
        }
    }

    public static String[] names(Context context) {
        String[] names = new String[LABELS.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = context.getString(LABELS[i]);
        }
        return names;
    }

    public static boolean[] checked(int mask) {
        boolean[] checked = new boolean[LABELS.length];
        for (int i = 0; i < checked.length; i++) {
            checked[i] = (mask & (1 << i)) != 0;
        }
        return checked;
    }

    public static int fromChecked(boolean[] checked) {
        if (checked.length != LABELS.length) {
            throw new IllegalArgumentException("Expected eight tag choices");
        }
        int mask = 0;
        for (int i = 0; i < checked.length; i++) {
            if (checked[i]) {
                mask |= 1 << i;
            }
        }
        return mask;
    }

    public static String display(Context context, int mask) {
        ArrayList<String> selected = new ArrayList<String>();
        String[] names = names(context);
        for (int i = 0; i < names.length; i++) {
            if ((mask & (1 << i)) != 0) {
                selected.add(names[i]);
            }
        }
        return TextUtils.join(" · ", selected);
    }

    /** Categories span folders, but neither folders nor trashed notes appear as results. */
    public static String filterSelection() {
        return NoteColumns.TYPE + "=? AND " + NoteColumns.PARENT_ID + "<>? AND ("
                + NoteColumns.TAGS + " & ?)<>0 AND " + NoteColumns.PARENT_ID
                + " NOT IN (SELECT " + NoteColumns.ID + " FROM note WHERE "
                + NoteColumns.PARENT_ID + "=" + Notes.ID_TRASH_FOLER + ") AND " + RecycleBin.ACTIVE;
    }

    public static String[] filterArguments(int mask) {
        validate(mask);
        return new String[] { String.valueOf(Notes.TYPE_NOTE),
                String.valueOf(Notes.ID_TRASH_FOLER), String.valueOf(mask) };
    }
}
