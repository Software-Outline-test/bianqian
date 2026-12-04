package net.micode.notes.ai;

public final class AiFormat {
    public static final String[] OPERATIONS = {"organize", "summarize", "format_note", "extract_tasks"};
    public static final String[] FORMATS = {"general", "course", "meeting", "steps"};
    private AiFormat() { }
    public static String locale(java.util.Locale locale) {
        if (!"zh".equals(locale.getLanguage())) { return "en"; }
        return "TW".equals(locale.getCountry()) || "HK".equals(locale.getCountry()) ? "zh-TW" : "zh-CN";
    }
}
