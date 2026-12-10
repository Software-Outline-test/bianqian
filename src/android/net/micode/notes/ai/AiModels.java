package net.micode.notes.ai;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** Provider-discovered identities, never a hardcoded list of model names. */
public final class AiModels {
    public static final class Model {
        public final String id, name;
        public final boolean selectable;
        Model(String id, String name, boolean selectable) { this.id = id; this.name = name; this.selectable = selectable; }
        @Override public String toString() { return name.equals(id) ? id : name + " (" + id + ")"; }
    }
    public final List<Model> models;
    public final String defaultModel;
    private AiModels(List<Model> models, String defaultModel) {
        this.models = Collections.unmodifiableList(new ArrayList<>(models)); this.defaultModel = defaultModel;
    }
    public static AiModels parse(String text) throws JSONException {
        JSONObject root = new JSONObject(text);
        if (!"list".equals(root.getString("object"))) { throw new JSONException("Invalid model list"); }
        JSONArray data = root.getJSONArray("data");
        if (data.length() > 256) { throw new JSONException("Too many models"); }
        ArrayList<Model> models = new ArrayList<>(); HashSet<String> ids = new HashSet<>();
        for (int i = 0; i < data.length(); i++) {
            JSONObject entry = data.getJSONObject(i); Object id = entry.get("id"), name = entry.get("name"), selectable = entry.get("selectable");
            if (!(id instanceof String) || !((String) id).matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}")
                    || !ids.add((String) id) || !(name instanceof String) || ((String) name).trim().isEmpty()
                    || ((String) name).length() > 400 || !(selectable instanceof Boolean)) {
                throw new JSONException("Invalid model metadata");
            }
            models.add(new Model((String) id, (String) name, (Boolean) selectable));
        }
        Object rawDefault = root.get("default_model");
        if (rawDefault != JSONObject.NULL && !(rawDefault instanceof String)) { throw new JSONException("Invalid default model"); }
        String defaultModel = rawDefault == JSONObject.NULL ? null : (String) rawDefault;
        if (defaultModel != null) {
            boolean valid = false;
            for (Model model : models) { if (model.id.equals(defaultModel) && model.selectable) { valid = true; } }
            if (!valid) { throw new JSONException("Unavailable default model"); }
        }
        return new AiModels(models, defaultModel);
    }
    public int indexOf(String preferred) {
        for (int i = 0; i < models.size(); i++) { if (models.get(i).id.equals(preferred) && models.get(i).selectable) { return i; } }
        for (int i = 0; i < models.size(); i++) { if (models.get(i).id.equals(defaultModel) && models.get(i).selectable) { return i; } }
        for (int i = 0; i < models.size(); i++) { if (models.get(i).selectable) { return i; } }
        return -1;
    }
}
