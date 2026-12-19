package com.sprig.persistence;

import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceRepository;
import com.sprig.application.WorkspaceService;
import com.sprig.application.WorkspaceStorage;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.WorkspacePreview;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceStorageAndRepositoryTest {

    @TempDir
    Path tempDir;

    @Test
    void preparesFirstMessageOnlyAfterPreflightAndUsesImportedPaths() throws IOException {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        var repo = new SqliteWorkspaceRepository(db);
        var nodes = new SqliteNodeRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        var service = new WorkspaceService(repo, nodes, storage);
        var files = new WorkspaceFileService(repo, nodes, storage);
        Path first = Files.writeString(tempDir.resolve("a.txt"), "甲");
        Path second = Files.createDirectory(tempDir.resolve("nested")).resolve("a.txt");
        assertThrows(SprigException.class, () -> service.prepareFirstMessage(List.of(first, second), files));
        assertTrue(service.recentWorkspaces(false).isEmpty());
        Files.writeString(second, "乙");
        service.createWorkspace("新工作区");
        service.createWorkspace("新工作区 (3)");
        var draft = service.prepareFirstMessage(List.of(first, first, second), files);
        assertEquals("新工作区 (2)", draft.workspace().name());
        assertTrue(draft.failures().isEmpty());
        assertEquals(2, draft.references().size());
        assertEquals("files/a.txt", draft.references().getFirst().targetRef());
        assertEquals("files/a (2).txt", draft.references().getLast().targetRef());
        assertEquals(service.getOrEnsureRootNode(draft.workspace()).id(), draft.references().getLast().nodeId());
        assertEquals("暂无消息", service.recentWorkspaces(false).getFirst().summary());
        for (int index = 0; index < 4; index++) service.createWorkspace("其他");
        assertEquals(6, service.recentWorkspaces(false).size());
        assertEquals(7, service.recentWorkspaces(true).size());
    }

    @Test
    void preservesSuccessfulReferencesIfAFileMovesAfterPreflight() throws IOException {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        var repo = new SqliteWorkspaceRepository(db);
        var nodes = new SqliteNodeRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        var service = new WorkspaceService(repo, nodes, storage);
        Path first = Files.writeString(tempDir.resolve("first.txt"), "甲");
        Path second = Files.writeString(tempDir.resolve("second.txt"), "乙");
        WorkspaceStorage movingStorage = new WorkspaceStorage() {
            @Override
            public Path resolveWorkspaceRoot(String workspaceRelativePath) {
                // 第一次导入时两个文件均已通过预检。
                assertTrue(second.toFile().renameTo(tempDir.resolve("moved.txt").toFile()));
                return storage.resolveWorkspaceRoot(workspaceRelativePath);
            }

            @Override
            public void ensureWorkspaceDirectories(String path) { throw new UnsupportedOperationException(); }

            @Override
            public void ensureNodeResources(String path, String node, String title) { throw new UnsupportedOperationException(); }

            @Override
            public void deleteWorkspaceDirectoryQuietly(String path) { throw new UnsupportedOperationException(); }

            @Override
            public void deleteNodeDirectoryQuietly(String path, String node) { throw new UnsupportedOperationException(); }
        };
        var files = new WorkspaceFileService(repo, nodes, movingStorage);
        var draft = service.prepareFirstMessage(List.of(first, second), files);
        assertEquals(List.of(draft.workspace()), service.listWorkspaces());
        assertEquals(1, draft.references().size());
        assertEquals("files/first.txt", draft.references().getFirst().targetRef());
        assertTrue(draft.failures().getFirst().contains("second.txt"));
    }

    @Test
    void previewsNewestVisibleChildMessageAndIgnoresArchivedNodes() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        var repo = new SqliteWorkspaceRepository(db);
        var nodes = new SqliteNodeRepository(db);
        var service = new WorkspaceService(repo, nodes, new NioWorkspaceStorage(tempDir));
        Workspace ws = service.createWorkspace("甲");
        TopicNode root = service.getOrEnsureRootNode(ws);
        Workspace other = service.createWorkspace("乙");
        Instant time = other.createdAt().plusSeconds(1);
        nodes.insert(new TopicNode("child", ws.id(), root.id(), "子话题", "nodes/child",
                null, null, false, time, time), null, null);
        var messages = new SqliteMessageRepository(db);
        messages.createPendingTurn(
                new ChatMessage("u", "child", "r", MessageRole.USER, "问题", RequestStatus.COMPLETED, null, time),
                new ChatMessage("a", "child", "r", MessageRole.ASSISTANT, "  **答**\n\t 案 ", RequestStatus.COMPLETED, null, time),
                new ChatRequestRecord("r", ws.id(), "child", "u", "a", RequestStatus.COMPLETED, null, time, time));
        assertEquals(new WorkspacePreview(ws.id(), ws.name(), time, "**答** 案"),
                service.recentWorkspaces(false).getFirst());
        nodes.setArchived(List.of("child"), true);
        assertTrue(service.recentWorkspaces(true).stream().allMatch(row -> row.summary().equals("暂无消息")));
    }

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
        assertNull(fallback);
        assertTrue(service.listWorkspaces().isEmpty());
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
            public List<WorkspacePreview> recentWorkspaces(int limit) {
                throw new UnsupportedOperationException();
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
        assertEquals(new WorkspacePreview(ws.id(), ws.name(), now, "你好"), wsService.recentWorkspaces(false).getFirst());

        int recovered = msgRepo.recoverInterruptedRequests();
        assertEquals(1, recovered);

        ChatRequestRecord after = msgRepo.findRequestById("req-1").orElseThrow();
        assertEquals(RequestStatus.INTERRUPTED, after.status());
        ChatMessage assistantAfter = msgRepo.findMessageById("m-a1").orElseThrow();
        assertEquals(RequestStatus.INTERRUPTED, assistantAfter.status());
    }
}
