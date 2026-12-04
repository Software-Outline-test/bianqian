package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import net.micode.notes.R;
import net.micode.notes.model.MindMap;

import java.util.ArrayList;

/** Direct node editing; structural actions appear only in the node context menu. */
public final class MindMapEditor {
    public interface Apply {
        void apply(MindMap map);
    }

    private final Activity activity;
    private final MindMapView canvas;
    private final TextView hint;
    private final Apply apply;
    private MindMap map;
    private String selected;
    private final ArrayList<String> undo = new ArrayList<>(), redo = new ArrayList<>();
    private PopupMenu menu;
    private AlertDialog child;

    private MindMapEditor(
            Activity activity, MindMap value, LinearLayout root, MindMapView canvas, Apply apply) {
        this.activity = activity;
        this.map = value.copy();
        this.canvas = canvas;
        this.apply = apply;
        selected = map.root().id;
        hint = new TextView(activity);
        hint.setId(R.id.mind_map_selected);
        hint.setTextSize(12);
        root.addView(hint, 0);
        canvas.setNodeEditor(
                (id, text) -> {
                    selected = id;
                    if (map.node(id).text.equals(text)) return true;
                    return change(() -> map.rename(id, text));
                });
        canvas.setContextListener(
                (id, anchor) -> {
                    if (id != null) {
                        selected = id;
                        canvas.select(id);
                    }
                    showMenu(id != null, anchor);
                });
        render(true);
    }

    public static MindMapEditor attach(
            Activity activity, MindMap map, LinearLayout root, MindMapView canvas, Apply apply) {
        return new MindMapEditor(activity, map, root, canvas, apply);
    }

    public boolean matches(String json) {
        return map.json().equals(json);
    }

    public void flush() {
        canvas.flushEditor();
    }

    public void close() {
        if (menu != null) menu.dismiss();
        if (child != null) child.dismiss();
        canvas.closeEditor();
    }

    private void render(boolean fit) {
        hint.setText(activity.getString(R.string.mind_map_edit_title, map.nodes().size()));
        canvas.setMap(map, fit);
        canvas.select(selected);
        canvas.setContentDescription(
                activity.getString(
                        R.string.mind_map_selection,
                        map.node(selected).text,
                        map.nodes().size(),
                        MindMap.MAX_NODES));
    }

    private boolean change(Runnable action) {
        String before = map.json();
        try {
            action.run();
            if (map.json().equals(before)) return true;
            undo.add(before);
            if (undo.size() > 30) undo.remove(0);
            redo.clear();
            render(false);
            apply.apply(map.copy());
            return true;
        } catch (RuntimeException failure) {
            map = MindMap.parse(before);
            selected = map.root().id;
            render(false);
            Toast.makeText(activity, "操作不可用：最多60个节点、6层，每节点不超过80字。", Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private void history(boolean forward) {
        ArrayList<String> from = forward ? redo : undo, to = forward ? undo : redo;
        if (from.isEmpty()) return;
        canvas.finishEditing();
        to.add(map.json());
        map = MindMap.parse(from.remove(from.size() - 1));
        selected = map.root().id;
        render(false);
        apply.apply(map.copy());
    }

    private void showMenu(boolean node, android.view.View anchor) {
        if (!canvas.flushEditor()) return;
        menu = new PopupMenu(activity, anchor);
        if (node) {
            menu.getMenu().add(0, 1, 0, "添加子分支");
            if (map.node(selected).parent != null) {
                menu.getMenu().add(0, 2, 1, "添加同级节点");
                menu.getMenu().add(0, 3, 2, "移动分支");
                menu.getMenu().add(0, 4, 3, "删除分支");
            }
        }
        menu.getMenu().add(0, 5, 4, "撤销节点修改").setEnabled(!undo.isEmpty());
        menu.getMenu().add(0, 6, 5, "重做节点修改").setEnabled(!redo.isEmpty());
        menu.getMenu().add(0, 7, 6, "适应画面");
        menu.setOnMenuItemClickListener(
                item -> {
                    switch (item.getItemId()) {
                        case 1:
                            add(selected);
                            break;
                        case 2:
                            add(map.node(selected).parent);
                            break;
                        case 3:
                            move();
                            break;
                        case 4:
                            child =
                                    new AlertDialog.Builder(activity)
                                            .setMessage("删除这个节点及其子分支？")
                                            .setNegativeButton(android.R.string.cancel, null)
                                            .setPositiveButton(
                                                    android.R.string.ok,
                                                    (d, w) -> {
                                                        canvas.finishEditing();
                                                        change(
                                                                () -> {
                                                                    String parent =
                                                                            map.node(selected)
                                                                                    .parent;
                                                                    map.delete(selected);
                                                                    selected = parent;
                                                                });
                                                    })
                                            .show();
                            break;
                        case 5:
                            history(false);
                            break;
                        case 6:
                            history(true);
                            break;
                        case 7:
                            canvas.finishEditing();
                            canvas.fit();
                            break;
                        default:
                            return false;
                    }
                    return true;
                });
        menu.show();
    }

    private void add(String parent) {
        canvas.finishEditing();
        if (change(() -> selected = map.add(parent, "新分支"))) canvas.editNode(selected);
    }

    private void move() {
        ArrayList<String> ids = new ArrayList<>(), labels = new ArrayList<>();
        for (MindMap.Node node : map.nodes()) {
            try {
                MindMap copy = map.copy();
                copy.move(selected, node.id);
            } catch (RuntimeException invalid) {
                continue;
            }
            if (node.id.equals(map.node(selected).parent)) continue;
            ids.add(node.id);
            labels.add(node.text);
        }
        if (ids.isEmpty()) {
            Toast.makeText(activity, "没有可移动到的位置", Toast.LENGTH_SHORT).show();
            return;
        }
        child =
                new AlertDialog.Builder(activity)
                        .setTitle("移到哪个节点下面？")
                        .setItems(
                                labels.toArray(new String[0]),
                                (d, index) -> {
                                    canvas.finishEditing();
                                    change(() -> map.move(selected, ids.get(index)));
                                })
                        .show();
    }
}
