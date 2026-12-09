package net.micode.notes.model;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Selection follows stable IDs, never cursor positions that can change after a refresh. */
public final class NoteSelection {
    public static final class Item {
        public final long id;
        public final boolean folder, pinned, movable;

        public Item(long id, boolean folder, boolean pinned, boolean movable) {
            this.id = id;
            this.folder = folder;
            this.pinned = pinned;
            this.movable = !folder && movable;
        }
    }

    private final Map<Long, Item> items = new LinkedHashMap<Long, Item>();
    private final Set<Long> selected = new LinkedHashSet<Long>();

    public void replaceItems(Collection<Item> refreshed) {
        items.clear();
        for (Item item : refreshed) {
            if (item.id > 0) { items.put(item.id, item); }
        }
        selected.retainAll(items.keySet());
    }

    public void setChecked(long id, boolean checked) {
        if (checked && items.containsKey(id)) { selected.add(id); }
        else { selected.remove(id); }
    }

    public void selectAll(boolean checked) {
        selected.clear();
        if (checked) { selected.addAll(items.keySet()); }
    }

    public void clear() { selected.clear(); }
    public int size() { return selected.size(); }
    public boolean contains(long id) { return selected.contains(id); }
    public boolean isAllSelected() { return !selected.isEmpty() && selected.size() == items.size(); }
    public Set<Long> selectedIds() { return new LinkedHashSet<Long>(selected); }

    public long singleFolderId() {
        if (selected.size() != 1) { return 0; }
        Item item = items.get(selected.iterator().next());
        return item.folder ? item.id : 0;
    }

    public boolean hasFolders() {
        for (long id : selected) { if (items.get(id).folder) { return true; } }
        return false;
    }

    public boolean canMove() {
        if (selected.isEmpty()) { return false; }
        for (long id : selected) { if (!items.get(id).movable) { return false; } }
        return true;
    }

    public boolean allPinned() {
        if (selected.isEmpty()) { return false; }
        for (long id : selected) { if (!items.get(id).pinned) { return false; } }
        return true;
    }

    /** Snapshot the expected pin states so a stale batch cannot silently overwrite newer changes. */
    public Map<Long, Boolean> pinnedStates() {
        Map<Long, Boolean> states = new LinkedHashMap<Long, Boolean>();
        for (long id : selected) { states.put(id, items.get(id).pinned); }
        return states;
    }
}
