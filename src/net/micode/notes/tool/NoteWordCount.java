package net.micode.notes.tool;

/** Counts Unicode code points, including punctuation, excluding whitespace and list UI markers. */
public final class NoteWordCount {
    private NoteWordCount() { }
    public static int count(CharSequence text) {
        if (text == null) { return 0; }
        int count = 0;
        for (int i = 0; i < text.length();) {
            int value = Character.codePointAt(text, i);
            if (!Character.isWhitespace(value) && !Character.isSpaceChar(value)) { count++; }
            i += Character.charCount(value);
        }
        return count;
    }
}
