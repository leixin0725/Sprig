package com.sprig.persistence;

import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceRepository;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceStorageAndRepositoryTest {

    @TempDir
    Path tempDir;

    @Test
    void managesWorkspaceWithoutChangingOtherWorkspaces() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        var repo = new SqliteWorkspaceRepository(db);
        var nodes = new SqliteNodeRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        var service = new WorkspaceService(repo, nodes, storage);
        Workspace ws = service.createWorkspace("原名");
        TopicNode root = service.getOrEnsureRootNode(ws);
        assertThrows(SprigException.class, () -> service.renameWorkspace(ws.id(), "　 "));
        Workspace renamed = service.renameWorkspace(ws.id(), " 新名 ");
        assertEquals("新名", repo.findById(ws.id()).orElseThrow().name());
        assertEquals(ws.rootRelativePath(), renamed.rootRelativePath());
        assertEquals(root.id(), service.getOrEnsureRootNode(renamed).id());

        Workspace other = service.createWorkspace("新名");
        assertEquals(other, service.replacementFor(ws.id()));
        assertTrue(service.deleteWorkspace(ws.id()));
        assertTrue(nodes.findRootByWorkspaceId(ws.id()).isEmpty());
        assertFalse(Files.exists(tempDir.resolve(ws.rootRelativePath())));
        assertEquals(List.of(other), service.listWorkspaces());
        assertTrue(Files.isDirectory(tempDir.resolve(other.rootRelativePath())));

        Workspace fallback = service.replacementFor(other.id());
        service.deleteWorkspace(other.id());
        assertEquals("默认工作区", fallback.name());
        assertEquals(fallback, service.openOrCreateDefaultWorkspace());
        assertThrows(SprigException.class, () -> service.deleteWorkspace(other.id()));
    }

    @Test
    void createsOpensAndRecoversWorkspaceAndNodeResources() throws IOException {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService service = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws1 = service.createWorkspace("Java大作业");
        TopicNode root1 = service.getOrEnsureRootNode(ws1);

        Path wsRoot = storage.resolveWorkspaceRoot(ws1.rootRelativePath());
        Path cognition = wsRoot.resolve(root1.dirRelativePath()).resolve(NioWorkspaceStorage.COGNITION_FILE_NAME);
        assertTrue(Files.isDirectory(wsRoot.resolve("files")));
        assertTrue(Files.isRegularFile(cognition));

        // 模拟认知文件意外缺失后重新打开工作区时自动补齐
        Files.delete(cognition);
        assertFalse(Files.exists(cognition));
        service.ensureNodeResources(ws1, root1);
        assertTrue(Files.isRegularFile(cognition));

        // 新建第二个工作区并验证列表排序与切换
        Workspace ws2 = service.createWorkspace("架构评审");
        List<Workspace> all = service.listWorkspaces();
        assertEquals(2, all.size());
        assertEquals(ws2.id(), all.getFirst().id());
    }

    @Test
    void cleansUpDirectoryWhenDatabaseCommitFailsDuringCreation() throws IOException {
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);
        DatabaseManager db = new DatabaseManager(tempDir.resolve("fail.db"));
        db.initializeSchema();
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);

        WorkspaceRepository failingRepo = new WorkspaceRepository() {
            @Override
            public void createWithRootNode(Workspace workspace, TopicNode rootNode) {
                throw new SprigException("模拟数据库写入失败");
            }

            @Override
            public List<Workspace> findAllOrderByUpdatedDesc() {
                return List.of();
            }

            @Override
            public Optional<Workspace> findById(String workspaceId) {
                return Optional.empty();
            }

            @Override
            public void delete(String workspaceId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void rename(Workspace workspace) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void touchUpdatedAt(String workspaceId) {
            }
        };

        WorkspaceService service = new WorkspaceService(failingRepo, nodeRepo, storage);
        assertThrows(SprigException.class, () -> service.createWorkspace("失败测试"));

        Path workspacesDir = tempDir.resolve("workspaces");
        if (Files.exists(workspacesDir)) {
            try (var stream = Files.list(workspacesDir)) {
                assertEquals(0L, stream.count(), "失败后不应残留孤立工作区目录");
            }
        }
    }

    @Test
    void persistsConversationAndRecoversInterruptedRequestsOnRestart() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("chat.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.openOrCreateDefaultWorkspace();
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        Instant now = Instant.now();
        ChatMessage userMsg = new ChatMessage("m-u1", root.id(), "req-1", MessageRole.USER, "你好", RequestStatus.COMPLETED, null, now);
        ChatMessage assistantMsg = new ChatMessage("m-a1", root.id(), "req-1", MessageRole.ASSISTANT, "", RequestStatus.STREAMING, null, now);
        ChatRequestRecord req = new ChatRequestRecord("req-1", ws.id(), root.id(), "m-u1", "m-a1", RequestStatus.STREAMING, null, now, now);

        msgRepo.createPendingTurn(userMsg, assistantMsg, req);
        assertEquals(2, msgRepo.findByNodeId(root.id()).size());

        int recovered = msgRepo.recoverInterruptedRequests();
        assertEquals(1, recovered);

        ChatRequestRecord after = msgRepo.findRequestById("req-1").orElseThrow();
        assertEquals(RequestStatus.INTERRUPTED, after.status());
        ChatMessage assistantAfter = msgRepo.findMessageById("m-a1").orElseThrow();
        assertEquals(RequestStatus.INTERRUPTED, assistantAfter.status());
    }
}
