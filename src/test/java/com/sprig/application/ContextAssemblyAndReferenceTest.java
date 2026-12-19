package com.sprig.application;

import com.sprig.domain.ContextReference;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.model.FakeModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteReferenceRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContextAssemblyAndReferenceTest {

    @TempDir
    Path tempDir;

    @Test
    void handlesShortAndLongFilesNodeRefsDeduplicationAndArchivedWarnings() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("ctx.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        SqliteReferenceRepository refRepo = new SqliteReferenceRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("上下文测试");
        TopicNode root = wsService.getOrEnsureRootNode(ws);
        WorkspaceFileService fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        ReferenceService refService = new ReferenceService(refRepo, nodeRepo);
        ContextAssemblyService assemblyService = new ContextAssemblyService(nodeRepo, refRepo, fileService);

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, new FakeModelClient(0))) {
            TopicTreeService treeService = new TopicTreeService(wsRepo, nodeRepo, msgRepo, storage, chatService);
            TopicNode child = treeService.createChildNode(ws.id(), root.id(), "子话题");
            TopicNode archivedPeer = treeService.createChildNode(ws.id(), root.id(), "已归档话题");

            // 写入短文件与长文件
            fileService.writeTextFile(ws.id(), "files/short.md", "短资料：必须使用 Java 21。", null);
            fileService.writeTextFile(ws.id(), "files/long.md", "长文本内容。".repeat(600), null);
            fileService.writeTextFile(ws.id(), root.dirRelativePath() + "/cognition.md", "# 根认知\n- 已确认决策 X", null);

            // 固定引用短文件 + 长文件 + 重复引用父节点认知 + 归档节点
            refService.pinReference(child.id(), ReferenceTargetType.FILE, "files/short.md", "短资料");
            refService.pinReference(child.id(), ReferenceTargetType.FILE, "files/long.md", "长资料");
            refService.pinReference(child.id(), ReferenceTargetType.NODE, root.id(), "主话题");
            refService.pinReference(child.id(), ReferenceTargetType.NODE, archivedPeer.id(), "归档参考");

            // 归档 peer 节点
            treeService.archiveSubtree(ws.id(), archivedPeer.id());

            // 临时引用重复指回 files/short.md，验证去重
            ContextReference tempDup = new ContextReference(
                    "tmp-1", child.id(), ReferenceTargetType.FILE, "files/short.md", "临时短资料", ReferenceScope.TEMPORARY, Instant.now());

            var assembled = assemblyService.assemble(ws.id(), child.id(), List.of(), List.of(tempDup));

            assertTrue(assembled.systemPrompt().contains("LaTeX"));
            assertTrue(assembled.systemPrompt().contains("$...$"));
            assertTrue(assembled.systemPrompt().contains("短资料：必须使用 Java 21"));
            assertTrue(assembled.systemPrompt().contains("长文件未全文载入"));
            assertTrue(assembled.systemPrompt().contains("已确认决策 X"));
            assertTrue(assembled.systemPrompt().contains("引用不可用"));

            // 验证去重：files/short.md 与父节点认知均只全文注入一次
            long fullShortCount = assembled.sources().stream()
                    .filter(s -> s.sourceKey().equals("file:files/short.md") && "FULL_INLINE".equals(s.loadMode()))
                    .count();
            assertEquals(1, fullShortCount);
            assertTrue(assembled.sources().stream().anyMatch(s -> "DEDUPLICATED".equals(s.loadMode())));

            // 验证分支隔离：新建兄弟节点不继承 child 的固定引用
            TopicNode sibling = treeService.createChildNode(ws.id(), root.id(), "兄弟话题");
            assertTrue(refService.listPinnedReferences(sibling.id()).isEmpty());
            var siblingAssembled = assemblyService.assemble(ws.id(), sibling.id(), List.of(), List.of());
            assertFalse(siblingAssembled.systemPrompt().contains("短资料：必须使用 Java 21"));
        }
    }
}
