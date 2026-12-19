package com.sprig.tools;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.DocumentService;
import com.sprig.application.VisualAccessBroker;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.model.FakeModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 测试夹具：临时 SQLite + 工作区 + 假文档引擎，装配真实 WorkspaceFileService/DocumentService/
 * WorkspaceSearchService/AgentToolRegistry，用于验证工具协议、预算与检索语义。
 */
public final class ToolTestFixture {

    public final DatabaseManager db;
    public final SqliteWorkspaceRepository wsRepo;
    public final SqliteNodeRepository nodeRepo;
    public final SqliteMessageRepository msgRepo;
    public final NioWorkspaceStorage storage;
    public final WorkspaceService workspaceService;
    public final Workspace ws;
    public final TopicNode root;
    public final WorkspaceFileService fileService;
    public final FakeDocumentEngine engine;
    public final DocumentService documents;
    public final WorkspaceSearchService searchService;
    public final AgentToolRegistry registry;

    private ToolTestFixture(Path tempDir, String name) {
        try {
            Files.createDirectories(tempDir);
            this.db = new DatabaseManager(tempDir.resolve("tools-" + name + ".db"));
            this.db.initializeSchema();
            this.wsRepo = new SqliteWorkspaceRepository(db);
            this.nodeRepo = new SqliteNodeRepository(db);
            this.msgRepo = new SqliteMessageRepository(db);
            this.storage = new NioWorkspaceStorage(tempDir);
            this.workspaceService = new WorkspaceService(wsRepo, nodeRepo, storage);
            this.ws = workspaceService.createWorkspace("工具协议 " + name);
            this.root = workspaceService.getOrEnsureRootNode(ws);
            this.fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);
            this.engine = new FakeDocumentEngine();
            this.documents = new DocumentService(engine, fileService);
            this.fileService.attachDocumentService(documents);
            this.searchService = new WorkspaceSearchService(db, nodeRepo, fileService, documents);
            this.registry = new AgentToolRegistry(fileService, searchService, nodeRepo, msgRepo, documents);
        } catch (IOException ex) {
            throw new IllegalStateException("初始化测试夹具失败", ex);
        }
    }

    public static ToolTestFixture create(Path tempDir, String name) {
        return new ToolTestFixture(tempDir, name);
    }

    public String workspaceId() {
        return ws.id();
    }

    public Path rootDir() {
        return storage.resolveWorkspaceRoot(ws.rootRelativePath());
    }

    /** 直接写入任意工作区相对路径（文件或文档均按 UTF-8 文本处理，由假引擎解析）。 */
    public Path writeFile(String relativePath, String content) {
        Path target = rootDir().resolve(relativePath).normalize();
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, content, StandardCharsets.UTF_8);
            return target;
        } catch (IOException ex) {
            throw new IllegalStateException("写入测试文件失败: " + relativePath, ex);
        }
    }

    public String readFile(String relativePath) {
        try {
            return Files.readString(rootDir().resolve(relativePath), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("读取测试文件失败: " + relativePath, ex);
        }
    }

    public boolean exists(String relativePath) {
        return Files.exists(rootDir().resolve(relativePath));
    }

    public TopicNode createChild(String title) {
        String nodeId = "node-" + UUID.randomUUID();
        String dir = "nodes/" + nodeId;
        Instant now = Instant.now();
        TopicNode node = new TopicNode(nodeId, ws.id(), root.id(), title, dir, null, null, false, now, now,
                TopicNode.ForkKind.NONE);
        nodeRepo.insert(node);
        // 与真实建枝一致：创建节点目录与初始 cognition.md（含节点标题）
        workspaceService.ensureNodeResources(ws, node);
        return node;
    }

    public void archive(TopicNode node) {
        nodeRepo.setArchived(List.of(node.id()), true);
    }

    public ToolExecutorPortResult execute(String toolName, String argumentsJson) {
        List<BranchSuggestion> suggestions = new ArrayList<>();
        var outcome = registry.execute(ws.id(), root.id(), toolName, argumentsJson, suggestions);
        return new ToolExecutorPortResult(outcome.success(), outcome.resultText(), outcome.visualPayloads(), suggestions);
    }

    public ToolExecutorPortResult execute(String toolName, String argumentsJson, VisualAccessBroker broker) {
        List<BranchSuggestion> suggestions = new ArrayList<>();
        var outcome = registry.execute(ws.id(), root.id(), toolName, argumentsJson, suggestions, broker);
        return new ToolExecutorPortResult(outcome.success(), outcome.resultText(), outcome.visualPayloads(), suggestions);
    }

    public record ToolExecutorPortResult(
            boolean success,
            String text,
            List<com.sprig.domain.document.DocumentVisualPayload> payloads,
            List<BranchSuggestion> suggestions) {
    }

    /** 通过真实 ChatService + FakeModelClient(0) 写入一轮用户消息与助手回复，用于验证对话检索。 */
    public void sendUserMessage(String nodeId, String text) {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (ChatService chatService = new ChatService(msgRepo, wsRepo, new FakeModelClient(0))) {
            chatService.sendMessage(ws.id(), nodeId, text, new ChatStreamListener() {
                @Override
                public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                }

                @Override
                public void onTerminal(String workspaceId, String nodeId, String requestId,
                                       RequestStatus status, String finalText, String errorMessage) {
                    done.countDown();
                }

                @Override
                public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                    failure.set(error);
                    done.countDown();
                }
            });
            if (!done.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("测试消息未在限定时间内完成");
            }
            if (failure.get() != null) {
                throw new IllegalStateException("发送测试消息失败", failure.get());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待测试消息被中断", ex);
        }
        if (msgRepo.findByNodeId(nodeId).isEmpty()) {
            throw new IllegalStateException("测试消息未落库");
        }
    }
}
