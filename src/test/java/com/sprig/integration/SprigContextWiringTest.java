package com.sprig.integration;

import com.sprig.bootstrap.SprigContext;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 离线预览入口必须装配与正式入口相同的文档/外开/来源服务，假模型不改变文档能力。 */
class SprigContextWiringTest {

    @TempDir
    Path tempDir;

    @Test
    void previewContextExposesSharedDocumentServicesAndCanCreateAndReadDocuments() throws Exception {
        try (SprigContext ctx = SprigContext.createPreview(tempDir.resolve("data"))) {
            assertNotNull(ctx.documentService());
            assertNotNull(ctx.externalOpenService());
            assertNotNull(ctx.sourceReferenceService());
            assertTrue(ctx.modeLabel().contains("离线预览"));
            var ws = ctx.workspaceService().createWorkspace("预览文档");
            var root = ctx.workspaceService().getOrEnsureRootNode(ws);
            Path rootPath = tempDir.resolve("data").resolve("workspaces").resolve(ws.id());
            // 通过服务创建真实文件，确认预览与正式入口执行同一套适配器与事务。
            var created = ctx.documentService().mutate(ws.id(), new DocumentMutationRequest(
                    "files/预览文档.txt.pdf", "create", "", "", null, "预览模式的中文文本\n第二行",
                    Map.of("title", "预览"), List.of(), List.of(), List.of(), "", BackupMode.NONE, false));
            assertTrue(created.created());
            assertTrue(Files.exists(rootPath.resolve("files/预览文档.txt.pdf")));
            var read = ctx.documentService().read(ws.id(), "files/预览文档.txt.pdf",
                    DocumentReadRequest.overview(1200));
            assertTrue(read.fragments().stream().anyMatch(f -> f.body().contains("预览模式的中文文本")));
            assertTrue(ctx.sourceReferenceService().view(ws.id(), "", "files/预览文档.txt.pdf",
                    "", "", "", 0L, 0L).openable());
            assertNotNull(root);
        }
    }
}
