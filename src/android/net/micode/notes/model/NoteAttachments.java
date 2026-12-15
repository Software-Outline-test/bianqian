package net.micode.notes.model;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Persisted document references. Removing a reference never deletes the user's original file. */
public final class NoteAttachments {
    public static final int MAX_COUNT = 10;
    private NoteAttachments() { }

    public static final class Entry {
        public final Uri uri;
        public final String name;
        public final String mime;
        public Entry(Uri uri, String name, String mime) {
            if (uri == null || !"content".equals(uri.getScheme())) {
                throw new IllegalArgumentException("Only content documents are supported");
            }
            this.uri = uri;
            this.name = name == null || name.trim().isEmpty() ? "Attachment" : name;
            this.mime = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
        }
    }

    public static ArrayList<Entry> decode(String json) {
        ArrayList<Entry> result = new ArrayList<>();
        try {
            JSONArray items = new JSONArray(json == null ? "[]" : json);
            if (items.length() > MAX_COUNT) { throw new IllegalArgumentException("Too many attachments"); }
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                result.add(new Entry(Uri.parse(item.getString("uri")), item.getString("name"), item.getString("mime")));
            }
            return result;
        } catch (JSONException error) { throw new IllegalArgumentException("Invalid attachments", error); }
    }

    public static String encode(java.util.List<Entry> entries) {
        if (entries.size() > MAX_COUNT) { throw new IllegalArgumentException("Too many attachments"); }
        JSONArray result = new JSONArray();
        try {
            for (Entry entry : entries) {
                JSONObject item = new JSONObject();
                item.put("uri", entry.uri.toString()); item.put("name", entry.name); item.put("mime", entry.mime);
                result.put(item);
            }
        } catch (JSONException error) { throw new IllegalArgumentException(error); }
        return result.toString();
    }

    /** Called on a worker thread; some document providers perform disk or network I/O. */
    public static Entry inspect(Context context, Uri uri) throws java.io.IOException {
        String name = null;
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) { name = cursor.getString(0); }
        }
        // A provider can return metadata even when the document itself is no longer readable.
        try (android.os.ParcelFileDescriptor file = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (file == null) { throw new java.io.IOException("Document is unavailable"); }
        }
        return new Entry(uri, name, context.getContentResolver().getType(uri));
    }
}
