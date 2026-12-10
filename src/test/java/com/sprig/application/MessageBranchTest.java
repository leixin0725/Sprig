package com.sprig.application;

import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.ContextReference;
import com.sprig.domain.MessageRole;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.model.FakeModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteReferenceRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageBranchTest {
    @TempDir
    Path directory;

    private DatabaseManager db;
    private WorkspaceService workspaces;
    private SqliteMessageRepository messages;
    private TopicTreeService tree;
    private ReferenceService references;
    private ContextAssemblyService assembly;
    private ChatService chat;
    private Workspace workspace;
    private TopicNode root;

    @BeforeEach
    void setup() {
        db = new DatabaseManager(directory.resolve("branches.db"));
        db.initializeSchema();
        var ws = new SqliteWorkspaceRepository(db);
        var nodes = new SqliteNodeRepository(db);
        var refs = new SqliteReferenceRepository(db);
        var storage = new NioWorkspaceStorage(directory);
        messages = new SqliteMessageRepository(db);
        workspaces = new WorkspaceService(ws, nodes, storage);
        workspace = workspaces.createWorkspace("测试");
        root = workspaces.getOrEnsureRootNode(workspace);
        chat = new ChatService(messages, ws, new FakeModelClient(0));
        tree = new TopicTreeService(ws, nodes, messages, storage, chat);
        references = new ReferenceService(refs, nodes, messages);
        assembly = new ContextAssemblyService(nodes, refs, new WorkspaceFileService(ws, nodes, storage), messages);
        turn(root, "1", "原提问", "原回答");
        turn(root, "2", "第二问", "第二答");
    }

    @AfterEach
    void close() {
        chat.close();
    }

    private void turn(TopicNode topic, String id, String prompt, String reply) {
        Instant now = Instant.now();
        var user = new ChatMessage("u" + id, topic.id(), id, MessageRole.USER, prompt, RequestStatus.COMPLETED, null, now);
        var agent = new ChatMessage("a" + id, topic.id(), id, MessageRole.ASSISTANT, "", RequestStatus.PENDING, null, now);
        messages.createPendingTurn(user, agent, new ChatRequestRecord(id, topic.workspaceId(), topic.id(),
                user.id(), agent.id(), RequestStatus.PENDING, null, now, now));
        messages.updateRequestAndAssistant(id, agent.id(), reply, RequestStatus.COMPLETED, null);
    }

    private ContextReference temporary(TopicNode topic, String id) {
        return new ContextReference("temp", topic.id(), ReferenceTargetType.MESSAGE,
                id, "消息", ReferenceScope.TEMPORARY, Instant.now());
    }

    @Test
    void ordinaryBranchPinsOnlyOneSourceUntilRemoved() {
        var child = tree.branchFromMessage(workspace.id(), root.id(), "a1", "独立讨论");
        assertTrue(messages.findByNodeId(child.id()).isEmpty());
        assertFalse(chat.isNodeBusy(child.id()));
        var pins = references.listPinnedReferences(child.id());
        assertEquals(1, pins.size());
        assertEquals(ReferenceTargetType.MESSAGE, pins.getFirst().targetType());
        assertEquals("a1", pins.getFirst().targetRef());
        var assembled = assembly.assemble(workspace.id(), child.id(), List.of(), List.of(temporary(child, "a1")));
        assertTrue(assembled.systemPrompt().contains("原回答"));
        assertFalse(assembled.systemPrompt().contains("原提问"));
        assertFalse(assembled.systemPrompt().contains("历史提问改写"));
        assertTrue(assembled.sources().stream().anyMatch(r -> r.loadMode().equals("DEDUPLICATED")));
        references.unpinReference(pins.getFirst().id());
        assertFalse(assembly.assemble(workspace.id(), child.id(), List.of(), List.of()).systemPrompt().contains("原回答"));
        assertTrue(tree.listAllNodes(workspace.id()).contains(child));
    }

    @Test
    void regenerateUsesOriginalQuestionAndSupportsCopiedHistoryWithoutRequestIds() {
        var regenerated = tree.regenerate(workspace.id(), root.id(), "a2", "重试新方向");
        assertEquals("第二问", regenerated.prompt());
        assertEquals(TopicNode.ForkKind.REGENERATE, regenerated.node().forkKind());
        assertEquals("u2", regenerated.node().forkSourceMessageId());
        var copied = messages.findByNodeId(regenerated.node().id());
        assertEquals(2, copied.size());
        assertEquals("原提问", tree.originalPrompt(regenerated.node().id(), copied.getLast().id()).orElseThrow().content());
        assertTrue(tree.originalPrompt(regenerated.node().id(), "a1").isEmpty());
        assertTrue(tree.originalPrompt(root.id(), "u1").isEmpty());
        assertEquals(4, messages.findByNodeId(root.id()).size());
        assertTrue(references.listPinnedReferences(regenerated.node().id()).isEmpty());
    }

    @Test
    void invalidAndArchivedReferencesCannotLeakContent() {
        var other = workspaces.createWorkspace("其他");
        var otherRoot = workspaces.getOrEnsureRootNode(other);
        assertThrows(SprigException.class, () -> references.pinReference(otherRoot.id(), ReferenceTargetType.MESSAGE, "a1", "跨区"));
        var foreign = assembly.assemble(other.id(), otherRoot.id(), List.of(), List.of(temporary(otherRoot, "a1")));
        assertFalse(foreign.systemPrompt().contains("原回答"));
        var sibling = tree.createChildNode(workspace.id(), root.id(), "其他分支");
        turn(sibling, "3", "第三问", "第三答");
        references.pinReference(root.id(), ReferenceTargetType.MESSAGE, "a3", "同区");
        tree.archiveSubtree(workspace.id(), sibling.id());
        var unavailable = assembly.assemble(workspace.id(), root.id(), List.of(), List.of());
        assertFalse(unavailable.systemPrompt().contains("第三答"));
        assertTrue(unavailable.sources().stream().anyMatch(r -> r.loadMode().equals("UNAVAILABLE")));
    }

    @Test
    void localReferencePreservesChatOrderWithoutRepeatingContent() {
        var history = messages.findByNodeId(root.id());
        var assembled = assembly.assemble(workspace.id(), root.id(), history, List.of(temporary(root, "u1")));
        assertEquals(history, assembled.recentHistory());
        assertFalse(assembled.systemPrompt().contains("原提问"));
        assertTrue(assembled.systemPrompt().contains("第 1 条消息"));
    }

    @Test
    void acceptingSuggestionIsAtomicAndIdempotent() {
        var proposal = new BranchSuggestion("sug-1", workspace.id(), root.id(), "待确认", "", "");
        messages.addSuggestion("a1", 0, proposal);
        tree.acceptSuggestion(proposal);
        assertThrows(SprigException.class, () -> tree.acceptSuggestion(proposal));
        assertEquals(2, tree.listAllNodes(workspace.id()).size());
        assertEquals("ACCEPTED", messages.events(root.id()).getFirst().decision());
    }

    @Test
    void referenceWriteFailureRollsBackChild() throws Exception {
        try (var connection = db.openConnection(); var stmt = connection.createStatement()) {
            stmt.execute("CREATE TRIGGER fail_pin BEFORE INSERT ON node_references BEGIN SELECT RAISE(ABORT, 'test'); END");
        }
        assertThrows(SprigException.class, () -> tree.branchFromMessage(workspace.id(), root.id(), "u1", "失败"));
        assertEquals(1, tree.listAllNodes(workspace.id()).size());
    }
}
