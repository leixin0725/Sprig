package com.sprig.integration;

import com.sprig.application.DocumentService;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.document.LibraryDocumentEngine;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import com.sprig.tools.AgentToolRegistry;
import com.sprig.application.ToolExecutorPort;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDPageTree;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 600 页中文 PDF 验收：通过书签/TOC 定位第六章，再用有界范围读取正文，不扫描整本正文来发现章节。
 */
class PdfChapterNavigationTest {

    private static final int PAGES = 600;
    private static final int CHAPTER_SIX_PAGE = 560;

    @TempDir
    Path tempDir;

    @Test
    void locatesChapterSixViaOutlineAndReadsNearbyPagesWithinBudget() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("pdf600.db"));
        db.initializeSchema();
        var wsRepo = new SqliteWorkspaceRepository(db);
        var nodeRepo = new SqliteNodeRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        WorkspaceService workspaces = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = workspaces.createWorkspace("六百页讲义");
        TopicNode root = workspaces.getOrEnsureRootNode(ws);

        Path source = tempDir.resolve("课程讲义-600页.pdf");
        createSixHundredPagePdf(source);
        WorkspaceFileService files = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        DocumentService documents = new DocumentService(new LibraryDocumentEngine(), files);
        files.attachDocumentService(documents);
        var entry = files.importFile(ws.id(), "files", source);
        assertEquals("files/课程讲义-600页.pdf", entry.relativePath());
        assertEquals(com.sprig.application.FileVersions.sha256(source),
                com.sprig.application.FileVersions.sha256(storage.resolveWorkspaceRoot(ws.rootRelativePath())
                        .resolve(entry.relativePath())));

        long start = System.nanoTime();
        DocumentSearchResult result = documents.search(ws.id(), entry.relativePath(),
                new DocumentSearchRequest("第六章", "", 8, "", 4000));
        long searchMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(searchMs < 15_000, "600 页书签+检索耗时异常: " + searchMs + "ms");
        DocumentSearchHit bookmark = result.hits().stream()
                .filter(hit -> hit.kind().contains("书签") && hit.location().equals("page:" + CHAPTER_SIX_PAGE))
                .findFirst().orElse(null);
        assertNotNull(bookmark, "应通过书签定位到第六章所在物理页: " + result.hits());
        assertTrue(bookmark.title().contains("第六章"));
        assertTrue(result.complete(), "仅 8 条上限下也应报告已查范围；若命中超限则不应 complete");
        assertTrue(result.searchedRange().contains("共 600 页") || result.searchedRange().contains("600"),
                result.searchedRange());
        assertFalse(result.hits().stream().anyMatch(hit -> hit.location().equals("page:1")),
                "书名页未出现关键词，不应误命中");

        DocumentReadResult read = documents.read(ws.id(), entry.relativePath(),
                DocumentReadRequest.range("pages:" + CHAPTER_SIX_PAGE + "-" + (CHAPTER_SIX_PAGE + 2), 3000));
        String body = String.join("\n", read.fragments().stream().map(f -> f.body()).toList());
        assertTrue(body.contains("第六章 定积分"), body);
        assertTrue(body.contains("定积分把面积写成极限"), body);
        assertTrue(body.contains("实验数据核对"), body);
        assertTrue(read.coverage().contains(String.valueOf(CHAPTER_SIX_PAGE)), read.coverage());
        assertTrue(read.complete(), "三页范围在预算内应完整读完");
        assertTrue(read.continuation() == null || read.continuation().isBlank());
        int totalBody = read.fragments().stream().mapToInt(f -> f.body().length()).sum();
        assertTrue(totalBody <= 3000, "片段正文超出 maxChars: " + totalBody);
        assertFalse(body.contains("第一章"), "范围读取不应夹带其它章节正文");

        // 走真实 Agent 工具协议：定向检索 → 用返回的 location 回读 → 预算内完成。
        WorkspaceSearchService search = new WorkspaceSearchService(db, nodeRepo, files, documents);
        AgentToolRegistry registry = new AgentToolRegistry(files, search, nodeRepo, new SqliteMessageRepository(db),
                documents);
        ToolExecutorPort.ToolExecutionOutcome searched = registry.execute(ws.id(), root.id(), "search_workspace",
                "{\"keyword\":\"第六章\",\"path\":\"files/课程讲义-600页.pdf\"}", List.of());
        assertTrue(searched.success(), searched.resultText());
        assertTrue(searched.resultText().contains("page:" + CHAPTER_SIX_PAGE) || searched.resultText().contains("page:560"),
                searched.resultText());
        assertTrue(searched.resultText().contains("目录书签"), searched.resultText());
        assertTrue(searched.resultText().length() <= 6000);
        ToolExecutorPort.ToolExecutionOutcome readTool = registry.execute(ws.id(), root.id(), "read_workspace_file",
                "{\"path\":\"files/课程讲义-600页.pdf\",\"mode\":\"range\",\"location\":\"pages:"
                        + CHAPTER_SIX_PAGE + "-" + (CHAPTER_SIX_PAGE + 1) + "\"}", List.of());
        assertTrue(readTool.success(), readTool.resultText());
        assertTrue(readTool.resultText().contains("第六章 定积分"), readTool.resultText());
        assertTrue(readTool.resultText().contains("version="));
        assertTrue(readTool.resultText().length() <= 6000, "工具结果必须 <=6000: " + readTool.resultText().length());
    }

    private static void createSixHundredPagePdf(Path path) throws Exception {
        String[] chapters = {"第一章 函数与极限", "第二章 导数与微分", "第三章 微分中值定理",
                "第四章 不定积分", "第五章 定积分的应用", "第六章 定积分"};
        int[] starts = {1, 80, 160, 240, 320, CHAPTER_SIX_PAGE};
        try (PDDocument doc = new PDDocument();
             InputStream fontStream = PdfChapterNavigationTest.class.getResourceAsStream("/reading/fonts/SprigSC400.ttf")) {
            assertNotNull(fontStream, "缺少随包中文字体");
            PDType0Font font = PDType0Font.load(doc, fontStream, true);
            for (int i = 0; i < PAGES; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                String line1;
                String line2;
                if (i == 0) {
                    line1 = "课程讲义";
                    line2 = "实验数据核对 · 六百页";
                } else if (i == 1) {
                    line1 = "目录";
                    line2 = "第一章 函数与极限 …… 1";
                } else if (i == 6) {
                    line1 = "目录（续）";
                    line2 = "第六章 定积分 …… " + CHAPTER_SIX_PAGE;
                } else if (i == CHAPTER_SIX_PAGE - 1) {
                    line1 = "第六章 定积分";
                    line2 = "定积分把面积写成极限；实验数据核对：计算值 = 21";
                } else if (i == CHAPTER_SIX_PAGE) {
                    line1 = "第六章 定积分 续";
                    line2 = "定积分把面积写成极限；例题与公式推导";
                } else if (i == CHAPTER_SIX_PAGE + 1) {
                    line1 = "第六章 定积分 小结";
                    line2 = "实验数据核对：其余章节内容保持不变";
                } else {
                    line1 = "课程讲义 第 " + (i + 1) + " 页";
                    line2 = "本章节正文内容（示例页）";
                }
                try (PDPageContentStream stream = new PDPageContentStream(doc, page)) {
                    stream.beginText();
                    stream.setFont(font, 16);
                    stream.newLineAtOffset(56, 760);
                    stream.showText(line1);
                    stream.newLineAtOffset(0, -28);
                    stream.setFont(font, 11);
                    stream.showText(line2);
                    stream.endText();
                }
            }
            PDDocumentOutline outline = new PDDocumentOutline();
            doc.getDocumentCatalog().setDocumentOutline(outline);
            PDPageTree pages = doc.getPages();
            for (int c = 0; c < chapters.length; c++) {
                PDOutlineItem item = new PDOutlineItem();
                item.setTitle(chapters[c]);
                PDPageXYZDestination dest = new PDPageXYZDestination();
                dest.setPage(pages.get(starts[c] - 1));
                dest.setTop(800);
                item.setDestination(dest);
                outline.addLast(item);
            }
            doc.save(path.toFile());
            assertEquals(PAGES, doc.getNumberOfPages());
        }
    }
}
