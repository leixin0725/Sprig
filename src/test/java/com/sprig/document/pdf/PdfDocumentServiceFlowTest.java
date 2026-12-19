package com.sprig.document.pdf;

import com.sprig.application.DocumentEngine;
import com.sprig.application.DocumentService;
import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInfo;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentMutationResult;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import com.sprig.domain.document.SourceDetail;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仅委托 PdfAdapter 的单适配器引擎，用于通过真实 DocumentService 验证版本、锁、备份、临时文件与往返核对。
 */
class PdfDocumentServiceFlowTest {

    @TempDir
    Path tempDir;

    @Test
    void fullDocumentServiceFlowForPdf() throws Exception {
        Path fixtures = Files.createDirectories(tempDir.resolve("fixtures"));
        DatabaseManager database = new DatabaseManager(tempDir.resolve("pdf-flow.db"));
        database.initializeSchema();
        SqliteWorkspaceRepository workspaces = new SqliteWorkspaceRepository(database);
        SqliteNodeRepository nodes = new SqliteNodeRepository(database);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);
        var workspace = new WorkspaceService(workspaces, nodes, storage).createWorkspace("PDF 工作区");
        WorkspaceFileService files = new WorkspaceFileService(workspaces, nodes, storage);
        DocumentService documents = new DocumentService(new PdfOnlyEngine(), files);
        files.attachDocumentService(documents);
        String workspaceId = workspace.id();

        // 导入时走 validateExternalImport → PdfAdapter.inspect
        Path bookSource = PdfTestFixtures.bookmarkedPdf(fixtures.resolve("book.pdf"));
        String bookPath = "files/" + files.importFile(workspaceId, "files", bookSource).name();
        assertEquals("files/book.pdf", bookPath);

        DocumentInfo bookInfo = documents.inspect(workspaceId, bookPath);
        assertEquals(20, bookInfo.inspection().pageCount());
        assertTrue(bookInfo.inspection().hasTextLayer());
        assertFalse(bookInfo.version().sha256().isBlank());
        SourceDetail detail = documents.sourceDetail(workspaceId, bookPath);
        assertEquals("page:1", detail.location());
        assertTrue(detail.excerpt().contains("第 1 页"));
        assertEquals(bookInfo.version().sha256(), detail.versionSha256());

        DocumentReadResult overview = documents.read(workspaceId, bookPath, DocumentReadRequest.overview(6000));
        assertEquals(DocumentFormat.PDF, overview.format());
        assertEquals(bookInfo.version().sha256(), overview.version());
        assertEquals("测试文档：第六章样本", overview.title());
        assertTrue(overview.complete());
        assertTrue(overview.coverage().startsWith("物理页 1-3 / 共 20 页"), overview.coverage());
        assertEquals(1, overview.fragments().stream().filter(f -> "OUTLINE".equals(f.extraction())
                && "page:12".equals(f.location())).count());

        DocumentReadResult range = documents.read(workspaceId, bookPath,
                DocumentReadRequest.range("pages:12-13", 6000));
        assertEquals("物理页 12-13 / 共 20 页；印刷页标签 P12-P13", range.coverage());
        assertTrue(range.complete());
        assertTrue(range.fragments().get(0).body().contains("第六章 结论"));
        assertTrue(range.fragments().get(1).body().contains("后续正文"));
        assertEquals(bookInfo.version().sha256(), range.version());

        // 续读：经服务包装后 cursor/version/预算仍成立
        Path longSource = PdfTestFixtures.longPagePdf(fixtures.resolve("long.pdf"));
        String longPath = "files/" + files.importFile(workspaceId, "files", longSource).name();
        String longReference = PdfTestFixtures.pageTexts(longSource).get(0);
        DocumentReadResult chunk = documents.read(workspaceId, longPath, DocumentReadRequest.range("page:1", 6000));
        assertFalse(chunk.complete());
        assertNotNull(chunk.continuation());
        StringBuilder collected = new StringBuilder(chunk.fragments().get(0).body());
        int calls = 1;
        while (chunk.continuation() != null) {
            chunk = documents.read(workspaceId, longPath,
                    DocumentReadRequest.continuation(chunk.continuation(), 6000));
            calls++;
            assertTrue(calls <= 10);
            assertTrue(chunk.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 6000);
            chunk.fragments().forEach(fragment -> collected.append(fragment.body()));
        }
        assertTrue(chunk.complete());
        assertEquals(longReference, collected.toString());
        assertEquals(longReference.length(), collected.length());

        // 检索与缓存
        DocumentSearchResult search = documents.search(workspaceId, bookPath,
                new DocumentSearchRequest("第六章", "", 8, "", 6000));
        assertTrue(search.complete());
        assertEquals("物理页 1-20 / 共 20 页", search.searchedRange());
        assertEquals("目录书签", search.hits().get(0).kind());
        assertEquals("page:12", search.hits().get(0).location());
        assertTrue(search.hits().stream().anyMatch(hit -> "正文".equals(hit.kind())));
        List<DocumentSearchHit> cached = documents.searchCached(workspaceId, bookPath, "第六章", 5);
        assertFalse(cached.isEmpty(), "读取与检索片段应进入服务层检索缓存");
        assertTrue(documents.hasCachedExtraction(workspaceId, bookPath));

        // 新建
        DocumentMutationResult created = documents.mutate(workspaceId, PdfTestFixtures.createRequest(
                "files/实验报告.pdf", "实验数据报告", "实验数据\n\n第一段：第十二页的公式与实验数据。"));
        assertTrue(created.created());
        assertFalse(created.savedAs());
        assertEquals("files/实验报告.pdf", created.path());
        assertNull(created.backupPath());
        assertTrue(created.summary().contains("共 1 页"), created.summary());
        assertFalse(created.warnings().isEmpty());
        assertFalse(created.invariants().isEmpty());
        DocumentReadResult createdRead = documents.read(workspaceId, "files/实验报告.pdf",
                DocumentReadRequest.overview(6000));
        assertEquals("实验数据报告", createdRead.title());
        assertTrue(createdRead.complete());
        assertEquals(1, documents.read(workspaceId, "files/实验报告.pdf",
                DocumentReadRequest.range("page:1", 6000)).fragments().size());
        assertEquals(1, documents.inspect(workspaceId, "files/实验报告.pdf").inspection().pageCount());

        // 提取：另存为新文件，source 不变
        String bookVersion = documents.inspect(workspaceId, bookPath).version().sha256();
        DocumentMutationResult extracted = documents.mutate(workspaceId,
                new DocumentMutationRequest(bookPath, "extract_pages", bookVersion, "", null, null, Map.of(),
                        List.of("12", "13"), List.of(), List.of(), "files/提取.pdf", BackupMode.NONE, false));
        assertEquals("第 12、13 页提取到 files/提取.pdf，共 2 页", extracted.summary());
        assertTrue(extracted.savedAs());
        assertFalse(extracted.created());
        assertNull(extracted.backupPath());
        assertEquals(bookVersion, extracted.previousVersion().sha256());
        assertNotEquals(bookVersion, extracted.version().sha256());
        assertEquals(bookVersion, documents.inspect(workspaceId, bookPath).version().sha256(), "提取不应改动源文件");
        DocumentReadResult extractedRead = documents.read(workspaceId, "files/提取.pdf",
                DocumentReadRequest.range("pages:1-2", 6000));
        assertEquals("物理页 1-2 / 共 2 页", extractedRead.coverage());
        assertTrue(extractedRead.fragments().get(0).body().contains("第六章 结论"));
        assertTrue(extractedRead.fragments().get(1).body().contains("后续正文"));

        // 合并：当前文件在前，来源按 sourcePaths 顺序在后
        Path extraSource = PdfTestFixtures.textPdf(fixtures.resolve("extra.pdf"), "附页",
                List.of("附页一 补充内容", "附页二 补充内容"));
        String extraPath = "files/" + files.importFile(workspaceId, "files", extraSource).name();
        String extractVersion = documents.inspect(workspaceId, "files/提取.pdf").version().sha256();
        DocumentMutationResult merged = documents.mutate(workspaceId,
                new DocumentMutationRequest("files/提取.pdf", "merge_pages", extractVersion, "", null, null,
                        Map.of(), List.of(), List.of(extraPath), List.of(), "files/合并.pdf", BackupMode.NONE, false));
        assertTrue(merged.savedAs());
        assertEquals("files/合并.pdf", merged.path());
        assertTrue(merged.summary().contains("合并 2 个 PDF"), merged.summary());
        assertTrue(merged.summary().contains("共 4 页"), merged.summary());
        assertFalse(merged.invariants().isEmpty());
        assertEquals(4, documents.inspect(workspaceId, "files/合并.pdf").inspection().pageCount());
        DocumentReadResult mergedRead = documents.read(workspaceId, "files/合并.pdf",
                DocumentReadRequest.range("pages:1-4", 6000));
        assertTrue(mergedRead.complete());
        assertEquals(List.of("page:1", "page:2", "page:3", "page:4"),
                mergedRead.fragments().stream().map(f -> f.location()).toList());
        assertTrue(mergedRead.fragments().get(0).body().contains("第六章 结论"));
        assertTrue(mergedRead.fragments().get(1).body().contains("后续正文"));
        assertTrue(mergedRead.fragments().get(2).body().contains("附页一"));
        assertTrue(mergedRead.fragments().get(3).body().contains("附页二"));

        // 原位重排：DocumentService 自动备份；适配器重开核对页序
        String mergedVersion = documents.inspect(workspaceId, "files/合并.pdf").version().sha256();
        DocumentMutationResult reordered = documents.mutate(workspaceId,
                new DocumentMutationRequest("files/合并.pdf", "reorder_pages", mergedVersion, "", null, null,
                        Map.of(), List.of("4", "2-3", "1"), List.of(), List.of(), "", BackupMode.AUTO, false));
        assertEquals("files/合并.pdf", reordered.path());
        assertFalse(reordered.savedAs());
        assertFalse(reordered.created());
        assertEquals(mergedVersion, reordered.previousVersion().sha256());
        assertNotEquals(mergedVersion, reordered.version().sha256());
        assertNotNull(reordered.backupPath(), "PDF 原位重排应触发自动备份");
        assertTrue(reordered.backupPath().contains("备份"), reordered.backupPath());
        assertTrue(Files.isRegularFile(workspaceFile(reordered.backupPath())), "备份文件应真实存在: " + reordered.backupPath());
        assertTrue(reordered.summary().contains("重排为 4、2-3、1"), reordered.summary());
        assertTrue(reordered.summary().contains("共 4 页"), reordered.summary());
        DocumentReadResult reorderedRead = documents.read(workspaceId, "files/合并.pdf",
                DocumentReadRequest.range("pages:1-4", 6000));
        String reorderedDump = reorderedRead.fragments().stream()
                .map(fragment -> fragment.location() + "=[" + fragment.body() + "]").toList().toString();
        assertTrue(reorderedRead.fragments().get(0).body().contains("附页二"), reorderedDump);
        assertTrue(reorderedRead.fragments().get(1).body().contains("后续正文"), reorderedDump);
        assertTrue(reorderedRead.fragments().get(2).body().contains("附页一"), reorderedDump);
        assertTrue(reorderedRead.fragments().get(3).body().contains("第六章 结论"), reorderedDump);

        // 表单填写：中文注入字体、原位自动备份、未涉及字段不变
        Path formSource = PdfTestFixtures.formPdf(fixtures.resolve("form.pdf"));
        String formPath = "files/" + files.importFile(workspaceId, "files", formSource).name();
        String formVersion = documents.inspect(workspaceId, formPath).version().sha256();
        DocumentMutationResult filled = documents.mutate(workspaceId,
                new DocumentMutationRequest(formPath, "fill_form", formVersion, "姓名", "", "张三", Map.of(),
                        List.of(), List.of(), List.of(), "", BackupMode.AUTO, false));
        assertEquals("PDF 表单字段『姓名』从『』改为『张三』，其余字段不变", filled.summary());
        assertEquals(formVersion, filled.previousVersion().sha256());
        assertNotEquals(formVersion, filled.version().sha256());
        assertNotNull(filled.backupPath(), "PDF 原位填写应触发自动备份");
        assertTrue(Files.isRegularFile(workspaceFile(filled.backupPath())));
        try (PDDocument check = Loader.loadPDF(workspaceFile(formPath).toFile())) {
            assertEquals(1, check.getNumberOfPages());
            PDAcroForm form = check.getDocumentCatalog().getAcroForm();
            assertNotNull(form, "表单不应被压平");
            assertEquals("张三", ((PDTextField) form.getField("姓名")).getValue());
            assertEquals("keep me", ((PDTextField) form.getField("备注")).getValue());
            assertFalse(((PDCheckBox) form.getField("同意")).isChecked());
            assertEquals("fixed", ((PDTextField) form.getField("只读备注")).getValue());
        }

        // 视觉渲染：version 由服务填入，只渲染不落盘
        String renderVersion = documents.inspect(workspaceId, formPath).version().sha256();
        DocumentVisualResult visual = documents.renderVisual(workspaceId, formPath,
                DocumentVisualRequest.parse("page:1"));
        assertEquals(DocumentFormat.PDF, visual.format());
        assertEquals(renderVersion, visual.version());
        assertEquals(1, visual.images().size());
        assertTrue(visual.coverage().contains("PDFBox"));
        assertTrue(visual.note().contains("仅用于本次模型输入"));

        // 签名 PDF 可导入/读取，但服务层写入被适配器拒绝
        Path signedSource = PdfTestFixtures.signedPdf(fixtures.resolve("signed.pdf"));
        String signedPath = "files/" + files.importFile(workspaceId, "files", signedSource).name();
        String signedVersion = documents.inspect(workspaceId, signedPath).version().sha256();
        SprigException signedError = assertThrows(SprigException.class, () -> documents.mutate(workspaceId,
                new DocumentMutationRequest(signedPath, "reorder_pages", signedVersion, "", null, null, Map.of(),
                        List.of("1"), List.of(), List.of(), "", BackupMode.NONE, false)));
        assertTrue(signedError.getMessage().contains("签名"), signedError.getMessage());
        assertEquals(signedVersion, documents.inspect(workspaceId, signedPath).version().sha256());

        // 导入前校验拒绝加密与损坏文件
        Path encryptedSource = PdfTestFixtures.encryptedPdf(fixtures.resolve("encrypted.pdf"), true);
        SprigException encryptedImport = assertThrows(SprigException.class,
                () -> files.importFile(workspaceId, "files", encryptedSource));
        assertTrue(encryptedImport.getMessage().contains("加密"), encryptedImport.getMessage());
        Path corruptSource = PdfTestFixtures.corruptPdf(fixtures.resolve("corrupt.pdf"));
        SprigException corruptImport = assertThrows(SprigException.class,
                () -> files.importFile(workspaceId, "files", corruptSource));
        assertTrue(corruptImport.getMessage().contains("损坏") || corruptImport.getMessage().contains("解析"),
                corruptImport.getMessage());
    }

    private Path workspaceFile(String relativePath) throws Exception {
        String suffix = "/" + relativePath.replace('\\', '/');
        try (Stream<Path> walk = Files.walk(tempDir)) {
            List<Path> found = new ArrayList<>();
            walk.filter(Files::isRegularFile)
                    .filter(path -> path.toString().replace('\\', '/').endsWith(suffix))
                    .forEach(found::add);
            assertFalse(found.isEmpty(), "未找到工作区文件: " + relativePath);
            return found.get(0);
        }
    }

    /** 只委托 PdfAdapter 的单适配器 DocumentEngine，模拟装配入口。 */
    private static final class PdfOnlyEngine implements DocumentEngine {

        private final PdfAdapter adapter = new PdfAdapter();

        @Override
        public DocumentInspection inspect(Path file, DocumentFormat format) {
            return adapter.inspect(file, format);
        }

        @Override
        public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
            return adapter.read(file, format, request);
        }

        @Override
        public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
            return adapter.search(file, format, request);
        }

        @Override
        public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                            DocumentMutationRequest request, List<Path> resolvedSources) {
            return adapter.mutate(source, tempOutput, format, request, resolvedSources);
        }

        @Override
        public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
            return adapter.renderVisual(file, format, request);
        }
    }
}
