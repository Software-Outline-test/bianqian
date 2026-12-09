package net.micode.notes.tool;

/** Display-only title fallback; never changes the saved title or body. */
public final class NotePreview {
    private NotePreview() { }

    /** A bounded, single-line body excerpt that never cuts a Unicode surrogate pair. */
    public static String excerpt(String body, int limit) {
        if (body == null || limit <= 0) { return ""; }
        String text = body.replaceAll("[\\s\\p{Z}]+", " ").trim();
        if (text.codePointCount(0, text.length()) <= limit) { return text; }
        return text.substring(0, text.offsetByCodePoints(0, limit)).trim() + "\u2026";
    }

    public static String title(String title, String body) {
        if (title != null && title.trim().length() > 0) {
            return title.trim();
        }
        if (body == null) {
            return "";
        }
        for (String line : body.split("[\\r\\n]")) {
            String value = line.trim();
            if (value.startsWith("□") || value.startsWith("√")) {
                value = value.substring(1).trim();
            }
            if (value.length() == 0) {
                continue;
            }
            for (int i = 0; i < value.length(); i++) {
                char ch = value.charAt(i);
                if ("。！？!?".indexOf(ch) >= 0 || (ch == '.'
                        && (i == value.length() - 1 || Character.isWhitespace(value.charAt(i + 1))))) {
                    return value.substring(0, i + 1);
                }
            }
            return value;
        }
        return "";
    }
}
