package com.sprig.application;

import com.sprig.domain.ContextReference;
import com.sprig.domain.ContextSourceReport;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.SourceDetail;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteReferenceRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BinaryContextAssemblyTest {

    @TempDir
    Path tempDir;

    private SqliteWorkspaceRepository wsRepo;
    private SqliteNodeRepository nodeRepo;
    private SqliteReferenceRepository refRepo;
    private NioWorkspaceStorage storage;
    private WorkspaceFileService files;
    private FakeDocumentEngine engine;
    private DocumentService documents;
    private ContextAssemblyService assembly;
    private Workspace workspace;
    private TopicNode root;

    @BeforeEach
    void setUp() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("context.db"));
        db.initializeSchema();
        wsRepo = new SqliteWorkspaceRepository(db);
        nodeRepo = new SqliteNodeRepository(db);
        refRepo = new SqliteReferenceRepository(db);
        storage = new NioWorkspaceStorage(tempDir);
        WorkspaceService workspaces = new WorkspaceService(wsRepo, nodeRepo, storage);
        workspace = workspaces.createWorkspace("上下文");
        root = workspaces.getOrEnsureRootNode(workspace);
        files = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        engine = new FakeDocumentEngine();
        documents = new DocumentService(engine, files);
        files.attachDocumentService(documents);
        assembly = new ContextAssemblyService(nodeRepo, refRepo, files, new SqliteMessageRepository(db));
    }

    private Path rootPath() {
        return storage.resolveWorkspaceRoot(workspace.rootRelativePath());
    }

    private ContextReference reference(String path, SourceDetail detail) {
        if (detail == null) {
            return new ContextReference("tmp-1", root.id(), ReferenceTargetType.FILE, path, "实验.xlsx",
                    ReferenceScope.TEMPORARY, Instant.now());
        }
        return new ContextReference("tmp-1", root.id(), ReferenceTargetType.FILE, path, "实验.xlsx",
                ReferenceScope.TEMPORARY, Instant.now(), detail.location(), detail.excerpt(),
                detail.version().sha256(), detail.version().modifiedMillis(), detail.version().sizeBytes());
    }

    @Test
    void assemblesBinaryReferenceAsPathTypeRangeAndActionsWithoutOpeningTheDocument() throws IOException {
        Path file = rootPath().resolve("files/实验.xlsx");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "姓名,成绩\n张三,80", StandardCharsets.UTF_8);
        SourceDetail detail = documents.sourceDetail(workspace.id(), "files/实验.xlsx");
        engine.inspectCalls.set(0);
        engine.readCalls.set(0);
        engine.visualCalls.set(0);

        var assembled = assembly.assemble(workspace.id(), root.id(), List.of(), List.of(reference("files/实验.xlsx", detail)));

        assertEquals(0, engine.readCalls.get(), "组装上下文不得打开/解析文档");
        assertEquals(0, engine.inspectCalls.get(), "组装上下文不得触发格式检查");
        String prompt = assembled.systemPrompt();
        assertTrue(prompt.contains("files/实验.xlsx"));
        assertTrue(prompt.contains("Excel 工作簿 (XLSX)"));
        assertTrue(prompt.contains("sheet:数据!A1:D10"));
        assertTrue(prompt.contains("姓名,成绩"));
        assertTrue(prompt.contains("版本一致"));
        assertTrue(prompt.contains("可用动作"));
        assertTrue(prompt.contains("read_workspace_file"));
        assertTrue(prompt.contains("mutate_workspace_document"));
        assertFalse(prompt.contains("未在组装时打开") == false);
        ContextSourceReport report = assembled.sources().stream()
                .filter(s -> s.sourceKey().equals("file:files/实验.xlsx")).findFirst().orElseThrow();
        assertEquals("DOCUMENT_REFERENCE", report.loadMode());
        assertTrue(report.note().contains("未打开文档"));
        assertTrue(assembled.totalChars() <= assembled.budgetChars());
        assertEquals(assembled.totalChars(), prompt.length());
    }

    @Test
    void marksStaleAndMissingReferencesUsingStatOnly() throws IOException {
        Path file = rootPath().resolve("files/实验.xlsx");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "旧内容", StandardCharsets.UTF_8);
        SourceDetail detail = documents.sourceDetail(workspace.id(), "files/实验.xlsx");
        engine.inspectCalls.set(0);
        engine.readCalls.set(0);

        Files.writeString(file, "已保存的新内容", StandardCharsets.UTF_8);
        var stale = assembly.assemble(workspace.id(), root.id(), List.of(), List.of(reference("files/实验.xlsx", detail)));
        assertEquals(0, engine.readCalls.get());
        assertEquals(0, engine.inspectCalls.get());
        assertTrue(stale.systemPrompt().contains("版本已变化"));
        assertTrue(stale.sources().stream().anyMatch(s -> s.loadMode().equals("STALE_REFERENCE")));

        Files.delete(file);
        var missing = assembly.assemble(workspace.id(), root.id(), List.of(), List.of(reference("files/实验.xlsx", detail)));
        assertTrue(missing.systemPrompt().contains("文件不可用"));
        assertEquals(0, engine.readCalls.get());
    }

    @Test
    void keepsLegacyBinaryReferencesUsableAndRespectsBudget() throws IOException {
        Path file = rootPath().resolve("files/旧.pptx");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "旧引用无快照", StandardCharsets.UTF_8);

        var legacy = assembly.assemble(workspace.id(), root.id(), List.of(), List.of(reference("files/旧.pptx", null)));
        assertTrue(legacy.systemPrompt().contains("未记录快照"));
        assertTrue(legacy.systemPrompt().contains("PowerPoint 演示文稿 (PPTX)"));
        assertEquals(0, engine.readCalls.get());

        List<ContextReference> many = java.util.stream.IntStream.rangeClosed(1, 80)
                .mapToObj(i -> {
                    try {
                        String path = "files/资料" + i + ".pdf";
                        Path p = rootPath().resolve(path);
                        Files.createDirectories(p.getParent());
                        Files.writeString(p, "内容" + i, StandardCharsets.UTF_8);
                        return reference(path, null);
                    } catch (IOException ex) {
                        throw new RuntimeException(ex);
                    }
                }).toList();
        var bounded = assembly.assemble(workspace.id(), root.id(), List.of(), many);
        assertTrue(bounded.totalChars() <= bounded.budgetChars(),
                "totalChars=" + bounded.totalChars() + " budget=" + bounded.budgetChars());
        assertTrue(bounded.budgetChars() == ContextAssemblyService.TOTAL_CONTEXT_CHAR_BUDGET);
    }
}
