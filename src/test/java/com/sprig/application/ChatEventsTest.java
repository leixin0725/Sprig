package com.sprig.application;

import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatEvent;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ChatEventsTest {
    @TempDir
    Path directory;
    private DatabaseManager db;
    private SqliteMessageRepository messages;
    private SqliteWorkspaceRepository workspaces;
    private SqliteNodeRepository nodes;
    private NioWorkspaceStorage storage;
    private String workspaceId;
    private String nodeId;

    @BeforeEach
    void setup() {
        db = new DatabaseManager(directory.resolve("events.db"));
        db.initializeSchema();
        messages = new SqliteMessageRepository(db);
        workspaces = new SqliteWorkspaceRepository(db);
        nodes = new SqliteNodeRepository(db);
        storage = new NioWorkspaceStorage(directory);
        WorkspaceService service = new WorkspaceService(workspaces, nodes, storage);
        var workspace = service.createWorkspace("测试");
        workspaceId = workspace.id();
        nodeId = service.getOrEnsureRootNode(workspace).id();
    }

    @Test
    void reopeningViewObservesTheSameRequestAndCompletedEvents() throws Exception {
        DrivenModel model = new DrivenModel();
        try (ChatService service = new ChatService(messages, workspaces, model)) {
            AtomicInteger oldChanges = new AtomicInteger();
            Runnable detach = service.subscribe(nodeId, oldChanges::incrementAndGet);
            service.sendMessage(workspaceId, nodeId, "问", List.of());
            assertTrue(model.started.await(3, TimeUnit.SECONDS));
            model.delta.accept("开头");
            model.tools.started("read", "开头");
            assertNull(service.events(nodeId).getFirst().summary());
            detach.run();
            int previous = oldChanges.get();
            model.tools.accept(new ToolCallSummary("read", "{}", "结果", true));
            model.delta.accept("中间");
            assertEquals(previous, oldChanges.get());
            assertEquals("开头中间", service.liveText(nodeId));
            assertTrue(service.isNodeBusy(nodeId));
            AtomicInteger newChanges = new AtomicInteger();
            service.subscribe(nodeId, newChanges::incrementAndGet);
            model.tools.started("write", "开头中间");
            model.tools.accept(new ToolCallSummary("write", "{}", "失败", false));
            model.terminal.accept(new ModelClient.ModelTerminal(RequestStatus.COMPLETED, "开头中间", null));
            assertFalse(service.isNodeBusy(nodeId));
            assertTrue(newChanges.get() > 0);
            List<ChatEvent> events = new SqliteMessageRepository(db).events(nodeId);
            assertEquals(List.of(2, 4), events.stream().map(ChatEvent::textOffset).toList());
            assertEquals("结果", events.getFirst().summary().resultPreview());
            assertFalse(events.getLast().summary().success());
            assertEquals(service.loadMessages(nodeId).getLast().id(), events.getFirst().messageId());
        }
    }

    @Test
    void persistsDecisionsAndRejectsDuplicateActionsAcrossRetryAndRestart() throws Exception {
        DrivenModel model = new DrivenModel();
        try (ChatService service = new ChatService(messages, workspaces, model)) {
            TopicTreeService tree = new TopicTreeService(workspaces, nodes, messages, storage, service);
            String request = service.sendMessage(workspaceId, nodeId, "问", List.of());
            assertTrue(model.started.await(3, TimeUnit.SECONDS));
            var first = new BranchSuggestion("s-1", workspaceId, nodeId, "一", "", "说明");
            var second = new BranchSuggestion("s-2", workspaceId, nodeId, "二", "", "说明");
            model.tools.suggested(first);
            model.tools.suggested(second);
            assertEquals("PENDING", service.events(nodeId).getFirst().decision());
            service.rejectSuggestion(first.id());
            tree.acceptSuggestion(second);
            assertThrows(SprigException.class, () -> tree.acceptSuggestion(first));
            assertThrows(SprigException.class, () -> tree.acceptSuggestion(second));
            assertThrows(SprigException.class, () -> service.rejectSuggestion(second.id()));
            assertEquals(2, tree.listAllNodes(workspaceId).size());
            model.tools.started("write", "已有正文");
            service.cancelRequest(nodeId);
            assertEquals("INTERRUPTED", service.events(nodeId).getLast().decision());
            service.retryRequest(workspaceId, nodeId, request);
            service.cancelRequest(nodeId);
        }
        db.initializeSchema();
        List<ChatEvent> restored = new SqliteMessageRepository(db).events(nodeId);
        assertEquals(List.of("REJECTED", "ACCEPTED", "INTERRUPTED"),
                restored.stream().map(ChatEvent::decision).toList());
        assertEquals("说明", restored.getFirst().suggestion().reason());
        assertEquals(2, messages.findByNodeId(nodeId).size());
    }

    private static final class DrivenModel implements ModelClient {
        private final CountDownLatch started = new CountDownLatch(1);
        private Consumer<String> delta;
        private ToolListener tools;
        private Consumer<ModelTerminal> terminal;

        @Override
        public ModelExecution streamChat(ChatTurnRequest request, Consumer<String> onDelta,
                                         ToolListener onToolCall, Consumer<ModelTerminal> onTerminal) {
            delta = onDelta;
            tools = onToolCall;
            terminal = onTerminal;
            started.countDown();
            return () -> { };
        }
    }
}
