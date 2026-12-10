package com.sprig.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.sprig.ui.WorkbenchLayout.Edge.*;

class WorkbenchLayoutTest {
    final WorkbenchLayout layout = new WorkbenchLayout();
    final ContentKey a = new ContentKey("ws", false, "a");
    final ContentKey b = new ContentKey("ws", false, "b");
    final ContentKey c = new ContentKey("ws", true, "files/c.md");

    @Test void replacesOnlyPreviewAndReusesExistingTab() {
        layout.open(a, false);
        layout.open(b, false);
        assertNull(layout.owner(a));
        layout.open(b, true);
        layout.open(c, false);
        layout.open(a, false);
        assertEquals(List.of(b, a), layout.active.tabs);
        layout.move(a, layout.active, 0, RIGHT);
        layout.open(b, false);
        assertSame(layout.active, layout.owner(b));
        assertNull(layout.active.preview);
        assertEquals(2, layout.groups().size());
        assertEquals(a, layout.previous());
    }

    @Test void reordersAndCollapsesRecursiveSplits() {
        layout.open(a, true);
        layout.open(b, true);
        layout.move(b, layout.active, 0, null);
        assertEquals(List.of(b, a), layout.active.tabs);
        layout.move(b, layout.active, 0, RIGHT);
        layout.open(c, true);
        layout.move(c, layout.active, 0, BOTTOM);
        assertTrue(layout.root.second.vertical);
        layout.move(c, layout.owner(a), 1, null);
        assertEquals(2, layout.groups().size());
        layout.close(b);
        assertEquals(List.of(a, c), layout.root.tabs);
        layout.close(c);
        layout.move(a, layout.active, 0, LEFT);
        assertSame(layout.root, layout.active);
        layout.close(a);
        assertTrue(layout.root.tabs.isEmpty());
    }

    @Test void restoresValidUniqueObjectsAndRejectsStaleFocus() throws Exception {
        layout.open(a, false);
        layout.open(b, true);
        layout.move(b, layout.active, 0, RIGHT);
        layout.active.tabs.add(a);
        var json = new ObjectMapper();
        var copy = json.readValue(json.writeValueAsBytes(layout.root), WorkbenchLayout.Pane.class);
        layout.restore(copy, b, k -> !k.equals(b));
        assertEquals(List.of(a), layout.root.tabs);
        assertEquals(a, layout.active.selected);
        layout.restore(null, null, k -> false);
        assertNull(layout.active.selected);
    }
}
