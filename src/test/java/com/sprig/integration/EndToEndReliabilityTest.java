package com.sprig.integration;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.MessageRepository;
import com.sprig.application.ModelClient;
import com.sprig.application.SprigException;
import com.sprig.application.TopicTreeService;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import com.sprig.tools.AgentToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EndToEndReliabilityTest {

    @TempDir
    Path tempDir;

    @Test
    void ignoresLateModelCallbacksAfterCancellation() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("late.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("迟到回调");
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        CountDownLatch allowLate = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger terminalEvents = new AtomicInteger(0);

        ModelClient lateClient = (turnRequest, onDelta, onToolCall, onTerminal) -> {
            started.countDown();
            try {
                allowLate.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            onDelta.accept("迟到增量");
            onTerminal.accept(new ModelClient.ModelTerminal(RequestStatus.COMPLETED, "迟到完成", null));
            return () -> {
            };
        };

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, lateClient)) {
            chatService.sendMessage(ws.id(), root.id(), "测试取消", new ChatStreamListener() {
                @Override
                public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                }

                @Override
                public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                    terminalEvents.incrementAndGet();
                }

                @Override
                public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                }
            });

            assertTrue(started.await(1, TimeUnit.SECONDS));
            chatService.cancelRequest(root.id());
            allowLate.countDown();
            Thread.sleep(100);

            assertEquals(1, terminalEvents.get(), "取消后的迟到回调不得再次触发终态");
            assertEquals(RequestStatus.CANCELLED, msgRepo.findByNodeId(root.id()).getLast().status());
        }
    }

    @Test
    void notifiesPersistenceFailureAndNeverPretendsSuccess() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("dbfail.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository realMsgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("落库失败");
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        MessageRepository failingUpdateRepo = new MessageRepository() {
            @Override
            public List<ChatMessage> findByNodeId(String nodeId) {
                return realMsgRepo.findByNodeId(nodeId);
            }

            @Override
            public Optional<ChatMessage> findMessageById(String messageId) {
                return realMsgRepo.findMessageById(messageId);
            }

            @Override
            public Optional<ChatRequestRecord> findRequestById(String requestId) {
                return realMsgRepo.findRequestById(requestId);
            }

            @Override
            public void createPendingTurn(ChatMessage userMessage, ChatMessage assistantPlaceholder, ChatRequestRecord requestRecord) {
                realMsgRepo.createPendingTurn(userMessage, assistantPlaceholder, requestRecord);
            }

            @Override
            public void prepareRetryTurn(String requestId, String assistantMessageId, RequestStatus status) {
                realMsgRepo.prepareRetryTurn(requestId, assistantMessageId, status);
            }

            @Override
            public void updateRequestAndAssistant(String requestId, String assistantMessageId, String content, RequestStatus status, String errorMessage) {
                throw new SprigException("模拟磁盘已满落库失败");
            }

            @Override
            public int recoverInterruptedRequests() {
                return 0;
            }

            @Override
            public void copyMessagesBefore(String sourceNodeId, String targetNodeId, String stopBeforeMessageId) {
            }
        };

        ModelClient okClient = (turnRequest, onDelta, onToolCall, onTerminal) -> {
            onTerminal.accept(new ModelClient.ModelTerminal(RequestStatus.COMPLETED, "模型回答", null));
            return () -> {
            };
        };

        CountDownLatch failedCallback = new CountDownLatch(1);
        AtomicReference<Throwable> captured = new AtomicReference<>();

        try (ChatService chatService = new ChatService(failingUpdateRepo, wsRepo, okClient)) {
            chatService.sendMessage(ws.id(), root.id(), "提问", new ChatStreamListener() {
                @Override
                public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                }

                @Override
                public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                }

                @Override
                public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                    captured.set(error);
                    failedCallback.countDown();
                }
            });

            assertTrue(failedCallback.await(2, TimeUnit.SECONDS));
            assertTrue(captured.get().getMessage().contains("落库失败"));
            // 数据库中仍保持 PENDING，未伪装为 COMPLETED
            assertEquals(RequestStatus.PENDING, realMsgRepo.findByNodeId(root.id()).getLast().status());
        }
    }
}
