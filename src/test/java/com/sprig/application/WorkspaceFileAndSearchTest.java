package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.model.FakeModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceFileAndSearchTest {

    @TempDir
    Path tempDir;

    @Test
    void enforcesFileBoundariesAndProtectsCognitionFromDeletion() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("files.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);
        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("文件测试");
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        WorkspaceFileService fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);

        // 公共文件与节点文件读写
        var created = fileService.writeTextFile(ws.id(), "files/requirements.md", "# 课程要求\n必须使用 Java 21。", null);
        assertTrue(fileService.readTextFile(ws.id(), "files/requirements.md").contains("Java 21"));

        // 并发修改冲突检测
        assertThrows(SprigException.class, () -> fileService.writeTextFile(
                ws.id(), "files/requirements.md", "覆盖", created.lastModified().minusSeconds(10)));

        // 认知文件可写不可删
        String cognitionRel = root.dirRelativePath() + "/cognition.md";
        assertThrows(SprigException.class, () -> fileService.deleteTextFile(ws.id(), cognitionRel));

        // 越界与内部数据库保护
        assertThrows(SprigException.class, () -> fileService.readTextFile(ws.id(), "../sprig.db"));
        assertThrows(SprigException.class, () -> fileService.writeTextFile(ws.id(), "files/bad.exe", "x", null));

        // 普通文件可删除
        fileService.deleteTextFile(ws.id(), "files/requirements.md");
        assertThrows(SprigException.class, () -> fileService.readTextFile(ws.id(), "files/requirements.md"));
    }

    @Test
    void searchesChineseSubstringsAcrossActiveNodesAndExcludesArchived() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("search.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("检索测试");
        TopicNode root = wsService.getOrEnsureRootNode(ws);
        WorkspaceFileService fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        WorkspaceSearchService searchService = new WorkspaceSearchService(db, nodeRepo, fileService);

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, new FakeModelClient(0))) {
            TopicTreeService treeService = new TopicTreeService(wsRepo, nodeRepo, msgRepo, storage, chatService);
            TopicNode branch = treeService.createChildNode(ws.id(), root.id(), "课程约束分析");

            CountDownLatch done = new CountDownLatch(1);
            chatService.sendMessage(ws.id(), branch.id(), "评分标尺要求工程可脱离 IDE 运行。", new ChatStreamListener() {
                @Override
                public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                }

                @Override
                public void onTerminal(String workspaceId, String nodeId, String requestId, com.sprig.domain.RequestStatus status, String finalText, String errorMessage) {
                    done.countDown();
                }

                @Override
                public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                    done.countDown();
                }
            });
            assertTrue(done.await(2, TimeUnit.SECONDS));

            fileService.writeTextFile(ws.id(), branch.dirRelativePath() + "/notes.md", "评分标尺补充：需提供说明文档。", null);

            List<WorkspaceSearchService.SearchHit> hits = searchService.search(ws.id(), "评分标尺", 10);
            assertEquals(2, hits.size());

            // 归档后，该节点的对话与文件均退出常规检索
            treeService.archiveSubtree(ws.id(), branch.id());
            List<WorkspaceSearchService.SearchHit> afterArchive = searchService.search(ws.id(), "评分标尺", 10);
            assertTrue(afterArchive.isEmpty());
            assertFalse(fileService.listFiles(ws.id(), null, false).stream()
                    .anyMatch(f -> f.relativePath().contains(branch.id())));
        }
    }
}
