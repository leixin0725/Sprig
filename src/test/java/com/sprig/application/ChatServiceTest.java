package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.MessageRole;
import com.sprig.domain.ModelCatalog;
import com.sprig.persistence.SqliteSettingsRepository;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void preventsDuplicateInFlightOnSameNodeAndAllowsParallelNodes() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("并发测试");
        TopicNode nodeA = wsService.getOrEnsureRootNode(ws);
        TopicNode nodeB = new TopicNode(
                "node-b", ws.id(), nodeA.id(), "子节点B", "nodes/node-b", null, null, false, Instant.now(), Instant.now());
        nodeRepo.insert(nodeB);

        CountDownLatch startedA = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        CountDownLatch doneA = new CountDownLatch(1);
        CountDownLatch doneB = new CountDownLatch(1);
        List<String> terminalLog = new CopyOnWriteArrayList<>();

        AppSettings first = AppSettings.defaults();
        AppSettings second = new AppSettings(first.provider(), "https://second.invalid", "model-b", "", first.theme());
        List<AppSettings> calls = new CopyOnWriteArrayList<>();
        ModelClient gatedClient = (turnRequest, onDelta, onToolCall, onTerminal) -> {
            String last = turnRequest.history().getLast().content();
            if ("A".equals(last)) {
                startedA.countDown();
                try {
                    releaseA.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                calls.add(turnRequest.settings());
                onDelta.accept("回复A");
                onTerminal.accept(new ModelClient.ModelTerminal(RequestStatus.COMPLETED, "回复A", null));
            } else {
                calls.add(turnRequest.settings());
                onDelta.accept("回复B");
                onTerminal.accept(new ModelClient.ModelTerminal(RequestStatus.COMPLETED, "回复B", null));
            }
            return () -> {
            };
        };

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, gatedClient)) {
            ChatStreamListener listener = new ChatStreamListener() {
                @Override
                public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                }

                @Override
                public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                    terminalLog.add(nodeId + ":" + finalText);
                    if (nodeId.equals(nodeA.id())) doneA.countDown();
                    if (nodeId.equals(nodeB.id())) doneB.countDown();
                }

                @Override
                public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                }
            };

            chatService.sendMessage(ws.id(), nodeA.id(), "A", List.of(), listener, first);
            assertTrue(startedA.await(1, TimeUnit.SECONDS));

            // 同节点禁止重复发送
            assertThrows(SprigException.class, () -> chatService.sendMessage(ws.id(), nodeA.id(), "A2", listener));

            // 另一节点可并发完成，且不串线
            chatService.sendMessage(ws.id(), nodeB.id(), "B", List.of(), listener, second);
            assertTrue(doneB.await(2, TimeUnit.SECONDS));

            releaseA.countDown();
            assertTrue(doneA.await(2, TimeUnit.SECONDS));

            assertEquals(List.of(second, first), calls);
            assertEquals("回复A", msgRepo.findByNodeId(nodeA.id()).getLast().content());
            assertEquals("回复B", msgRepo.findByNodeId(nodeB.id()).getLast().content());
            assertTrue(terminalLog.contains(nodeA.id() + ":回复A"));
            assertTrue(terminalLog.contains(nodeB.id() + ":回复B"));
        }
    }

    @Test
    void timeoutRetryUsesCurrentWorkspaceEndpointAndKeepsOneUserMessage() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("timeout.db"));
        db.initializeSchema();
        var repo = new SqliteWorkspaceRepository(db);
        var workspaces = new WorkspaceService(repo, new SqliteNodeRepository(db), new NioWorkspaceStorage(tempDir));
        Workspace workspace = workspaces.createWorkspace("超时重试");
        String root = workspaces.getOrEnsureRootNode(workspace).id();
        SettingsService settings = new SettingsService(new SqliteSettingsRepository(db));
        var first = settings.catalog().effective(null);
        var defaults = first.settings();
        var second = new ModelCatalog.Profile("second", "备用", new AppSettings(defaults.provider(),
                "https://second.invalid", defaults.modelId(), "", defaults.theme()));
        settings.updateSettings(new ModelCatalog(List.of(first, second), first.id(), java.util.Map.of()));
        settings.select(workspace.id(), second.id());
        var calls = new CopyOnWriteArrayList<String>();
        var done = new java.util.concurrent.LinkedBlockingQueue<RequestStatus>();
        ModelClient client = (request, delta, tools, finish) -> {
            calls.add(request.settings().effectiveBaseUrl());
            RequestStatus status = calls.size() == 1 ? RequestStatus.FAILED : RequestStatus.COMPLETED;
            finish.accept(status == RequestStatus.FAILED ? new ModelClient.ModelTerminal(status, "", "模型请求超时")
                    : new ModelClient.ModelTerminal(status, "完成", null));
            done.add(status);
            return () -> {};
        };
        try (var chat = new ChatService(new SqliteMessageRepository(db), repo, client, null, null, null, settings)) {
            String request = chat.sendMessage(workspace.id(), root, "问题", List.of());
            settings.select(workspace.id(), null);
            assertEquals(RequestStatus.FAILED, done.poll(3, TimeUnit.SECONDS));
            chat.retryRequest(workspace.id(), root, request);
            assertEquals(RequestStatus.COMPLETED, done.poll(3, TimeUnit.SECONDS));
            assertEquals(List.of("https://second.invalid", defaults.effectiveBaseUrl()), calls);
            assertEquals(2, chat.loadMessages(root).size());
            assertEquals("完成", chat.loadMessages(root).getLast().content());
        }
    }

    @Test
    void supportsCancellationAndManualRetryWithoutDuplicatingUserMessage() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("retry.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("重试测试");
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        AtomicBoolean firstAttempt = new AtomicBoolean(true);
        CountDownLatch chunkSent = new CountDownLatch(1);
        CountDownLatch retryDone = new CountDownLatch(1);
        AtomicReference<RequestStatus> lastStatus = new AtomicReference<>();

        ModelClient flakyClient = (turnRequest, onDelta, onToolCall, onTerminal) -> {
            if (firstAttempt.compareAndSet(true, false)) {
                onDelta.accept("部分内容");
                chunkSent.countDown();
                return () -> {
                };
            }
            onDelta.accept("完整重试回复");
            onTerminal.accept(new ModelClient.ModelTerminal(RequestStatus.COMPLETED, "完整重试回复", null));
            return () -> {
            };
        };

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, flakyClient)) {
            ChatStreamListener listener = new ChatStreamListener() {
                @Override
                public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                }

                @Override
                public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                    lastStatus.set(status);
                    if (status == RequestStatus.COMPLETED) {
                        retryDone.countDown();
                    }
                }

                @Override
                public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                }
            };

            String reqId = chatService.sendMessage(ws.id(), root.id(), "原始问题", listener);
            assertTrue(chunkSent.await(1, TimeUnit.SECONDS));
            chatService.cancelRequest(root.id());
            assertEquals(RequestStatus.CANCELLED, lastStatus.get());

            chatService.retryRequest(ws.id(), root.id(), reqId, listener);
            assertTrue(retryDone.await(2, TimeUnit.SECONDS));

            List<ChatMessage> messages = msgRepo.findByNodeId(root.id());
            assertEquals(2, messages.size(), "手动重试不得重复插入用户消息");
            assertEquals(MessageRole.USER, messages.get(0).role());
            assertEquals("原始问题", messages.get(0).content());
            assertEquals("完整重试回复", messages.get(1).content());
            assertEquals(RequestStatus.COMPLETED, messages.get(1).status());
        }
    }
}
