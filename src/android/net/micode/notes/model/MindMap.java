package net.micode.notes.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Versioned, bounded tree stored in TextNote.DATA2; the ordinary body is its readable outline. */
public final class MindMap {
    public static final int MAX_NODES = 60, MAX_DEPTH = 6;

    public static final class Node {
        public final String id;
        public String parent, text;

        Node(String id, String parent, String text) {
            this.id = id;
            this.parent = parent;
            this.text = text;
        }
    }

    private final LinkedHashMap<String, Node> nodes = new LinkedHashMap<>();

    public static MindMap parse(String json) {
        try {
            if (json == null || json.length() > 24000) {
                throw new IllegalArgumentException("Map too large");
            }
            JSONObject root = new JSONObject(json);
            if (root.length() != 2 || root.getInt("version") != 1) {
                throw new IllegalArgumentException("Map version");
            }
            JSONArray data = root.getJSONArray("nodes");
            if (data.length() < 1 || data.length() > MAX_NODES) {
                throw new IllegalArgumentException("Node count");
            }
            MindMap map = new MindMap();
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.getJSONObject(i);
                String id = item.getString("id"),
                        parent = item.isNull("parent") ? null : item.getString("parent"),
                        text = item.getString("text");
                if (!item.has("parent")
                        || item.length() != 3
                        || !id.matches("[a-zA-Z0-9_-]{1,32}")
                        || map.nodes.containsKey(id)
                        || text.trim().isEmpty()
                        || text.length() > 80) {
                    throw new IllegalArgumentException("Invalid node");
                }
                map.nodes.put(id, new Node(id, parent, text.trim()));
            }
            map.validate();
            return map;
        } catch (JSONException failure) {
            throw new IllegalArgumentException("Invalid map", failure);
        }
    }

    private void validate() {
        int roots = 0;
        for (Node node : nodes.values()) {
            if (node.parent == null) {
                roots++;
            }
            Set<String> visited = new HashSet<>();
            Node current = node;
            int depth = 0;
            while (current != null) {
                if (!visited.add(current.id) || ++depth > MAX_DEPTH) {
                    throw new IllegalArgumentException("Cycle/depth");
                }
                if (current.parent != null && !nodes.containsKey(current.parent)) {
                    throw new IllegalArgumentException("Missing parent");
                }
                current = current.parent == null ? null : nodes.get(current.parent);
            }
        }
        if (roots != 1) {
            throw new IllegalArgumentException("One root required");
        }
    }

    public static MindMap single(String title) {
        try {
            return parse(
                    new JSONObject()
                            .put("version", 1)
                            .put(
                                    "nodes",
                                    new JSONArray()
                                            .put(
                                                    new JSONObject()
                                                            .put("id", "root")
                                                            .put("parent", JSONObject.NULL)
                                                            .put("text", title)))
                            .toString());
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public MindMap copy() {
        return parse(json());
    }

    public List<Node> nodes() {
        return new ArrayList<>(nodes.values());
    }

    public Node node(String id) {
        Node value = nodes.get(id);
        if (value == null) {
            throw new IllegalArgumentException("Unknown node");
        }
        return value;
    }

    public Node root() {
        for (Node node : nodes.values()) {
            if (node.parent == null) {
                return node;
            }
        }
        throw new IllegalStateException();
    }

    public List<Node> children(String id) {
        ArrayList<Node> out = new ArrayList<>();
        for (Node node : nodes.values()) {
            if (id.equals(node.parent)) {
                out.add(node);
            }
        }
        return out;
    }

    public void rename(String id, String text) {
        if (text == null || text.trim().isEmpty() || text.length() > 80) {
            throw new IllegalArgumentException("Node text");
        }
        node(id).text = text.trim();
    }

    public String add(String parent, String text) {
        node(parent);
        if (nodes.size() >= MAX_NODES) {
            throw new IllegalArgumentException("Node limit");
        }
        String id = "n" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        nodes.put(id, new Node(id, parent, "新节点"));
        try {
            rename(id, text);
            validate();
        } catch (RuntimeException failure) {
            nodes.remove(id);
            throw failure;
        }
        return id;
    }

    public void move(String id, String parent) {
        Node node = node(id);
        node(parent);
        if (node.parent == null) {
            throw new IllegalArgumentException("Root cannot move");
        }
        String old = node.parent;
        node.parent = parent;
        try {
            validate();
        } catch (RuntimeException failure) {
            node.parent = old;
            throw failure;
        }
    }

    public void delete(String id) {
        if (node(id).parent == null) {
            throw new IllegalArgumentException("Root cannot delete");
        }
        for (Node child : children(id)) {
            delete(child.id);
        }
        nodes.remove(id);
    }

    public String json() {
        try {
            JSONArray data = new JSONArray();
            for (Node node : nodes.values()) {
                data.put(
                        new JSONObject()
                                .put("id", node.id)
                                .put("parent", node.parent == null ? JSONObject.NULL : node.parent)
                                .put("text", node.text));
            }
            return new JSONObject().put("version", 1).put("nodes", data).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public String outline() {
        StringBuilder out = new StringBuilder();
        outline(root(), 0, out);
        return out.toString().trim();
    }

    private void outline(Node node, int depth, StringBuilder out) {
        for (int i = 0; i < depth; i++) {
            out.append("  ");
        }
        if (depth > 0) {
            out.append("• ");
        }
        out.append(node.text).append('\n');
        for (Node child : children(node.id)) {
            outline(child, depth + 1, out);
        }
    }
}
