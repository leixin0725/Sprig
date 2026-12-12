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

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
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
    void importsUtf8WithoutOverwriting() throws Exception {
        var db = new DatabaseManager(tempDir.resolve("imports.db"));
        db.initializeSchema();
        var wsRepo = new SqliteWorkspaceRepository(db);
        var nodes = new SqliteNodeRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        var ws = new WorkspaceService(wsRepo, nodes, storage).createWorkspace("上传");
        var files = new WorkspaceFileService(wsRepo, nodes, storage);
        Path source = Files.writeString(tempDir.resolve("A.JAVA"), "中文");
        files.importFile(ws.id(), "files", source);
        Files.writeString(source, "第二份");
        assertEquals("A (2).JAVA", files.importFile(ws.id(), "files", source).name());
        assertEquals("中文", files.readTextFile(ws.id(), "files/A.JAVA"));
        Files.write(source, new byte[]{(byte) 0xff});
        assertThrows(SprigException.class, () -> files.importFile(ws.id(), "files", source));
        assertThrows(SprigException.class, () -> files.importFile(ws.id(), "files", tempDir));
        assertTrue(WorkspaceFileService.isSupportedTextFile("a.JSON"));
        assertTrue(WorkspaceFileService.isSupportedTextFile("a.csv"));
    }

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

    @Test
    void loadsOnlyLocalWorkspaceBitmapsWithoutExtendingTextFileAccess() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("images.db"));
        db.initializeSchema();
        var workspaces = new SqliteWorkspaceRepository(db);
        var nodes = new SqliteNodeRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        var service = new WorkspaceService(workspaces, nodes, storage);
        Workspace ws = service.createWorkspace("图片");
        var files = new WorkspaceFileService(workspaces, nodes, storage);
        Path base = storage.resolveWorkspaceRoot(ws.rootRelativePath());
        String doc = "files/notes.md";
        BufferedImage bitmap = new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB);
        for (String type : List.of("png", "jpeg", "gif")) {
            Path image = base.resolve("files/a b+." + type);
            assertTrue(ImageIO.write(bitmap, type, image.toFile()));
            assertTrue(files.readMarkdownImage(ws.id(), doc, "a%20b+." + type)
                    .orElseThrow().startsWith("data:image/" + type + ";base64,"));
            assertTrue(files.readMarkdownImage(ws.id(), null, "files/a%20b+." + type).isPresent());
            assertThrows(SprigException.class, () -> files.readTextFile(ws.id(), "files/a b+." + type));
        }
        String nodeFile = service.getOrEnsureRootNode(ws).dirRelativePath() + "/image.png";
        Files.copy(base.resolve("files/a b+.png"), base.resolve(nodeFile));
        assertTrue(files.readMarkdownImage(ws.id(), doc, "../" + nodeFile).isPresent());
        Files.copy(base.resolve("files/a b+.png"), base.resolve("secret.png"));
        Files.writeString(base.resolve("files/bad.png"), "<svg onload='alert(1)'/>");
        for (String bad : List.of("../secret.png", "%2e%2e/secret.png", "../../outside.png", "bad.png",
                "http://example.com/test.png", "//server/test.png", "file:///test.png",
                "data:image/png;base64,AAAA", "%00.png", "C:/test.png", "missing.png")) {
            assertTrue(files.readMarkdownImage(ws.id(), doc, bad).isEmpty(), bad);
        }
    }
}
