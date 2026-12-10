package com.sprig.ui;

import com.sprig.application.WorkspaceService;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkbenchRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WorkbenchStateTest {
    @TempDir
    Path directory;
    private DatabaseManager db;
    private SqliteWorkbenchRepository repository;
    private WorkspaceService workspaces;
    private WorkbenchState state;
    private String ws;
    private String node;

    @BeforeEach
    void prepare() {
        db = new DatabaseManager(directory.resolve("test.db"));
        db.initializeSchema();
        repository = new SqliteWorkbenchRepository(db);
        state = new WorkbenchState(repository);
        workspaces = new WorkspaceService(new SqliteWorkspaceRepository(db),
                new SqliteNodeRepository(db), new NioWorkspaceStorage(directory));
        var first = workspaces.createWorkspace("一");
        ws = first.id();
        node = workspaces.getOrEnsureRootNode(first).id();
    }

    @Test
    void queuedSaveRestoresFrozenLayoutAndDraftOnFreshConnection() {
        assertNull(state.load(ws));
        assertNull(state.lastWorkspace());
        state.window(1300, 840, ws);
        WorkbenchLayout layout = new WorkbenchLayout();
        var chat = new ContentKey(ws, false, node);
        var file = new ContentKey(ws, true, "files/hello.md");
        layout.open(chat, true);
        layout.open(file, false);
        layout.move(file, layout.active, 0, WorkbenchLayout.Edge.BOTTOM);
        layout.root.ratio = .63;
        var draft = new WorkbenchState.Draft();
        draft.text = "  未发送\n";
        var ref = new ContextReference("tmp", node, ReferenceTargetType.FILE, file.id(),
                "文件", ReferenceScope.TEMPORARY, Instant.now());
        draft.refs.add(ref);
        var snapshot = new WorkbenchState.Snapshot(layout.root, file, false, 270);
        Runnable write = state.capture(ws, snapshot, Map.of(node, draft));
        draft.text = "新输入";
        draft.refs.clear();
        layout.close(file);
        write.run();

        DatabaseManager reopened = new DatabaseManager(directory.resolve("test.db"));
        reopened.initializeSchema();
        WorkbenchState next = new WorkbenchState(new SqliteWorkbenchRepository(reopened));
        assertEquals(ws, next.lastWorkspace());
        assertEquals(1300, next.width());
        assertEquals(840, next.height());
        var loaded = next.load(ws);
        assertFalse(loaded.shown());
        assertEquals(270, loaded.sidebarWidth());
        WorkbenchLayout restored = new WorkbenchLayout();
        restored.restore(loaded.root(), loaded.focus(), key -> true);
        assertTrue(restored.root.vertical);
        assertEquals(.63, restored.root.ratio);
        assertEquals(chat, restored.root.first.selected);
        assertEquals(file, restored.active.selected);
        assertEquals(file, restored.active.preview);
        var input = next.drafts(ws).get(node);
        assertEquals("  未发送\n", input.text);
        assertEquals(List.of(ref), input.refs);
    }

    @Test
    void brokenLayoutAndForeignDraftCannotOverwriteAnotherWorkspace() {
        var second = workspaces.createWorkspace("二");
        String other = workspaces.getOrEnsureRootNode(second).id();
        var one = new WorkbenchState.Draft();
        one.text = "第一份";
        var two = new WorkbenchState.Draft();
        two.text = "第二份";
        state.saveDrafts(ws, Map.of(node, one));
        state.saveDrafts(second.id(), Map.of(other, two, node, two));
        repository.saveLayout(ws, "{");
        assertNull(state.load(ws));
        assertEquals("第一份", state.drafts(ws).get(node).text);
        assertEquals(1, state.drafts(second.id()).size());
        state.saveDrafts(ws, Map.of());
        assertTrue(state.drafts(ws).isEmpty());
        assertEquals("第二份", state.drafts(second.id()).get(other).text);
        repository.saveWindow("invalid");
        assertEquals(1240, new WorkbenchState(repository).width());
    }

    @Test
    void oldDatabaseGetsMissingForkKindWithoutRebuildingNodes() throws Exception {
        DatabaseManager legacy = new DatabaseManager(directory.resolve("legacy.db"));
        try (var connection = legacy.openConnection(); var stmt = connection.createStatement()) {
            stmt.execute("""
                    CREATE TABLE nodes(id TEXT PRIMARY KEY NOT NULL, workspace_id TEXT NOT NULL,
                                       fork_source_message_id TEXT)
                    """);
            stmt.execute("INSERT INTO nodes VALUES ('preserved', 'ws', 'source')");
        }
        legacy.initializeSchema();
        legacy.initializeSchema();
        assertNull(new WorkbenchState(new SqliteWorkbenchRepository(legacy)).load("ws"));
        try (var connection = legacy.openConnection(); var stmt = connection.createStatement();
             var rs = stmt.executeQuery("SELECT fork_kind, fork_source_message_id FROM nodes WHERE id='preserved'")) {
            assertTrue(rs.next());
            assertNull(rs.getString("fork_kind"));
            assertEquals("source", rs.getString("fork_source_message_id"));
        }
    }

    @Test
    void cascadeDeletionAndDelayedSnapshotCannotResurrectDraft() throws Exception {
        var draft = new WorkbenchState.Draft();
        draft.text = "草稿";
        Map<String, WorkbenchState.Draft> drafts = Map.of(node, draft);
        state.saveDrafts(ws, drafts);
        try (var connection = db.openConnection();
             var stmt = connection.prepareStatement("DELETE FROM nodes WHERE id = ?")) {
            stmt.setString(1, node);
            assertEquals(1, stmt.executeUpdate());
        }
        assertTrue(state.drafts(ws).isEmpty());
        state.saveDrafts(ws, drafts);
        assertTrue(state.drafts(ws).isEmpty());
    }
}
