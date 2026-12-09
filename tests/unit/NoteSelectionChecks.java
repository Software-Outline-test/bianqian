package net.micode.notes;

import net.micode.notes.model.NoteSelection;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

/** Standalone selection regression tests; no device interaction or Android runtime. */
public final class NoteSelectionChecks {
    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) { throw new AssertionError(message); }
    }

    public static void main(String[] args) {
        NoteSelection selection = new NoteSelection();
        NoteSelection.Item note = new NoteSelection.Item(11, false, false, true);
        NoteSelection.Item folder = new NoteSelection.Item(22, true, true, true);
        NoteSelection.Item call = new NoteSelection.Item(33, false, false, false);
        selection.replaceItems(Arrays.asList(note, folder, call,
                new NoteSelection.Item(-2, true, false, false)));
        check(selection.size() == 0 && !selection.allPinned(), "Empty selection cannot unpin");
        check(!selection.isAllSelected() && !selection.canMove(), "Empty state has no actions");
        selection.setChecked(-2, true);
        selection.setChecked(9876, true);
        check(selection.size() == 0, "System and missing IDs cannot be selected");
        selection.setChecked(22, true);
        check(selection.singleFolderId() == 22 && selection.hasFolders(), "Single folder permits rename");
        check(selection.allPinned() && !selection.canMove(), "Pinned folder unpins but cannot move");
        selection.setChecked(11, true);
        check(selection.size() == 2 && selection.singleFolderId() == 0, "Multiple items cannot rename");
        check(!selection.allPinned() && !selection.canMove(), "Mixed pin states use pin; folders prevent move");
        Map<Long, Boolean> snapshot = selection.pinnedStates();
        check(Boolean.TRUE.equals(snapshot.get(22L)) && Boolean.FALSE.equals(snapshot.get(11L)),
                "Batch pin snapshots preserve each expected state");
        snapshot.clear();
        Set<Long> ids = selection.selectedIds();
        ids.clear();
        check(selection.size() == 2 && selection.pinnedStates().size() == 2, "Snapshots are independent copies");
        selection.replaceItems(Arrays.asList(folder, call, note));
        check(selection.contains(11) && selection.contains(22) && !selection.contains(33),
                "Reordering preserves IDs without selecting the new row at an old position");
        selection.replaceItems(Arrays.asList(new NoteSelection.Item(11, false, true, true), call));
        check(selection.size() == 1 && selection.contains(11) && !selection.hasFolders(),
                "Removed items are dropped from selection");
        check(selection.allPinned() && selection.canMove(), "Refreshed metadata changes actions");
        selection.setChecked(11, false);
        check(selection.size() == 0 && selection.singleFolderId() == 0, "Unchecking last item leaves safe empty state");
        selection.selectAll(true);
        check(selection.size() == 2 && selection.isAllSelected(), "Select all covers every available item");
        check(!selection.canMove(), "Call-record notes cannot be moved");
        selection.selectAll(false);
        check(selection.size() == 0 && !selection.isAllSelected(), "Deselect all clears selection");
        selection.setChecked(11, true);
        selection.clear();
        check(selection.size() == 0, "Cancel clears selected IDs");
        selection.selectAll(true);
        selection.replaceItems(Collections.<NoteSelection.Item>emptyList());
        check(selection.size() == 0 && !selection.allPinned(), "An emptied list cannot retain stale actions");
        System.out.println(checks + " selection regression checks passed");
    }
}
