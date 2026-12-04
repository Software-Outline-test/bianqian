package net.micode.notes.ai;

import android.os.SystemClock;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.UUID;

/** Bounded, process-only handoffs: Intents contain opaque tokens, never large private text. */
public final class AiSessionStore {
    public static final String EXTRA_SESSION = "net.micode.notes.ai.session";
    public static final String EXTRA_DRAFT = "net.micode.notes.ai.draft";
    public static final String EXTRA_ACTION = "net.micode.notes.ai.action";
    private static final LinkedHashMap<String, Session> SESSIONS = new LinkedHashMap<>();
    private static final long TTL = 15 * 60 * 1000;

    public static final class Selection {
        public final String title, body;
        public final boolean useTitle, useBody, checklist;
        public final int tags;
        public Selection(String title, String body, boolean useTitle, boolean useBody, boolean checklist, int tags) {
            if (title == null || title.length() > 120 || body == null || body.length() > 60000
                    || (useBody && body.trim().isEmpty()) || (!useTitle && !useBody && tags == 0)) {
                throw new IllegalArgumentException("Invalid AI selection");
            }
            net.micode.notes.model.NoteTags.validate(tags);
            this.title = title; this.body = body; this.useTitle = useTitle; this.useBody = useBody;
            this.checklist = checklist; this.tags = tags;
        }
    }
    public static final class Session {
        public final String token = UUID.randomUUID().toString();
        public final String title, body;
        public final boolean checklist;
        public final long noteId, version, folder;
        public final int tags;
        private final long created = SystemClock.elapsedRealtime();
        public Selection selection;
        public Session(String title, String body, boolean checklist, long noteId, long version, long folder, int tags) {
            this.title = title; this.body = body; this.checklist = checklist;
            this.noteId = noteId; this.version = version; this.folder = folder; this.tags = tags;
        }
    }
    private AiSessionStore() { }
    public static synchronized String put(Session session) {
        prune();
        if (SESSIONS.size() >= 16) { SESSIONS.remove(SESSIONS.keySet().iterator().next()); }
        SESSIONS.put(session.token, session); return session.token;
    }
    public static synchronized Session get(String token) { prune(); return SESSIONS.get(token); }
    public static synchronized void remove(String token) { SESSIONS.remove(token); }
    private static void prune() {
        Iterator<Session> entries = SESSIONS.values().iterator();
        while (entries.hasNext()) { if (SystemClock.elapsedRealtime() - entries.next().created > TTL) { entries.remove(); } }
    }
}
