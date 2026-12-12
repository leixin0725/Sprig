package com.sprig.ui;

import com.sprig.application.*;
import com.sprig.domain.*;
import com.sprig.persistence.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FileRelinkTest {
    @Test
    void movesReferencesAndLayoutWithoutEditingMessageOrDraftText(@TempDir Path base) throws Exception {
        var db = new DatabaseManager(base.resolve("data.db"));
        db.initializeSchema();
        var storage = new NioWorkspaceStorage(base);
        var workspaces = new SqliteWorkspaceRepository(db);
        var nodes = new SqliteNodeRepository(db);
        var service = new WorkspaceService(workspaces, nodes, storage);
        var ws = service.createWorkspace("测试");
        var node = service.getOrEnsureRootNode(ws);
        var files = new WorkspaceFileService(workspaces, nodes, storage);
        var state = new WorkbenchState(new SqliteWorkbenchRepository(db));
        String id = ws.id(), old = "files/a.csv", next = node.dirRelativePath() + "/b.csv";
        files.writeTextFile(id, old, "hello", null);
        var layout = new WorkbenchLayout();
        var key = new ContentKey(id, true, old);
        layout.open(key, true);
        var draft = new WorkbenchState.Draft();
        draft.text = old;
        var now = Instant.now();
        draft.refs.add(new ContextReference("r", node.id(), ReferenceTargetType.FILE, old, old, ReferenceScope.TEMPORARY, now));
        state.capture(id, new WorkbenchState.Snapshot(layout.root, key, true, 220), Map.of(node.id(), draft)).run();
        var pins = new SqliteReferenceRepository(db);
        new ReferenceService(pins, nodes, new SqliteMessageRepository(db))
                .pinReference(node.id(), ReferenceTargetType.FILE, old, old);
        var messages = new SqliteMessageRepository(db);
        messages.createPendingTurn(
                new ChatMessage("u", node.id(), "q", MessageRole.USER, old, RequestStatus.COMPLETED, null, now),
                new ChatMessage("a", node.id(), "q", MessageRole.ASSISTANT, "", RequestStatus.PENDING, null, now),
                new ChatRequestRecord("q", id, node.id(), "u", "a", RequestStatus.PENDING, null, now, now),
                List.of(old, old, "files/other.md"));
        Runnable scan = () -> state.syncFiles(id, files.identities(id, files.listFiles(id, null, false)), Map.of());
        scan.run();
        assertThrows(IllegalStateException.class, () -> files.moveFile(id, old, next, () -> { throw new IllegalStateException(); }));
        assertEquals("hello", files.readTextFile(id, old));
        files.moveFile(id, old, next, () -> state.syncFiles(id, files.identities(id, files.listFiles(id, null, false)), Map.of(old, next)));
        assertEquals(next, state.load(id).focus().id());
        assertEquals(next, state.drafts(id).get(node.id()).refs.getFirst().targetRef());
        assertEquals(next, pins.findByNodeId(node.id()).getFirst().targetRef());
        assertEquals(old, state.drafts(id).get(node.id()).text);
        assertEquals(old, messages.findMessageById("u").orElseThrow().content());
        assertEquals(2, messages.fileSources(node.id()).size());
        assertTrue(messages.fileSources(node.id()).contains(next));
        assertThrows(SprigException.class, () -> files.moveFile(id, next, node.dirRelativePath() + "/cognition.md", () -> {}));
        files.writeTextFile(id, "files/conflict.md", "existing", null);
        assertThrows(SprigException.class, () -> files.moveFile(id, next, "files/conflict.md", () -> {}));
        assertEquals("existing", files.readTextFile(id, "files/conflict.md"));
        assertEquals("hello", files.readTextFile(id, next));
        Path root = storage.resolveWorkspaceRoot(ws.rootRelativePath());
        Files.move(root.resolve(next), root.resolve(old));
        scan.run();
        assertEquals(old, state.load(id).focus().id());
        assertTrue(messages.fileSources(node.id()).contains(old));
    }
}
