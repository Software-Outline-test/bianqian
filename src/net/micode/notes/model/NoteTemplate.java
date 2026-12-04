package net.micode.notes.model;

import android.content.Context;

import net.micode.notes.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Built-in blank outlines. No sample answers or personal data are inserted. */
public final class NoteTemplate {
    private static final List<NoteTemplate> TEMPLATES;

    static {
        ArrayList<NoteTemplate> templates = new ArrayList<NoteTemplate>();
        templates.add(new NoteTemplate(NoteTags.STUDY, R.string.template_course,
                R.string.template_course_body, false));
        templates.add(new NoteTemplate(NoteTags.STUDY, R.string.template_plan,
                R.string.template_plan_body, true));
        templates.add(new NoteTemplate(NoteTags.LIFE, R.string.template_shopping,
                R.string.template_shopping_body, true));
        templates.add(new NoteTemplate(NoteTags.REFERENCE, R.string.template_steps,
                R.string.template_steps_body, false));
        templates.add(new NoteTemplate(NoteTags.IDEA, R.string.template_idea,
                R.string.template_idea_body, false));
        TEMPLATES = Collections.unmodifiableList(templates);
    }

    private final int mTag;
    private final int mTitle;
    private final int mBody;
    private final boolean mChecklist;

    private NoteTemplate(int tag, int title, int body, boolean checklist) {
        mTag = tag;
        mTitle = title;
        mBody = body;
        mChecklist = checklist;
    }

    public static List<NoteTemplate> forTags(int tags) {
        NoteTags.validate(tags);
        ArrayList<NoteTemplate> result = new ArrayList<NoteTemplate>();
        for (NoteTemplate template : TEMPLATES) {
            if ((template.mTag & tags) != 0) {
                result.add(template);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public int getTag() {
        return mTag;
    }

    public String getTitle(Context context) {
        return context.getString(mTitle);
    }

    public String getBody(Context context) {
        return context.getString(mBody);
    }

    public boolean isChecklist() {
        return mChecklist;
    }
}
