package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentMutationResult;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVersion;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentServiceTest {

    @TempDir
    Path tempDir;

    private WorkspaceRepository workspaceRepository;
    private SqliteWorkspaceRepository wsRepo;
    private SqliteNodeRepository nodeRepo;
    private NioWorkspaceStorage storage;
    private WorkspaceFileService files;
    private FakeDocumentEngine engine;
    private DocumentService documents;
    private Workspace workspace;
    private TopicNode root;

    @BeforeEach
    void setUp() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("docs.db"));
        db.initializeSchema();
        wsRepo = new SqliteWorkspaceRepository(db);
        nodeRepo = new SqliteNodeRepository(db);
        storage = new NioWorkspaceStorage(tempDir);
        workspaceRepository = wsRepo;
        WorkspaceService workspaces = new WorkspaceService(wsRepo, nodeRepo, storage);
        workspace = workspaces.createWorkspace("文档测试");
        root = workspaces.getOrEnsureRootNode(workspace);
        files = new WorkspaceFileService(workspaceRepository, nodeRepo, storage);
        engine = new FakeDocumentEngine();
        documents = new DocumentService(engine, files);
        files.attachDocumentService(documents);
    }

    private Path rootPath() {
        return storage.resolveWorkspaceRoot(workspace.rootRelativePath());
    }

    private Path putRaw(String relativePath, String content) throws IOException {
        Path target = rootPath().resolve(relativePath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content, StandardCharsets.UTF_8);
        return target;
    }

    private DocumentMutationRequest request(String path, String operation, String version, String location,
                                            String oldValue, String newValue) {
        return new DocumentMutationRequest(path, operation, version, location, oldValue, newValue,
                Map.of(), List.of(), List.of(), List.of(), "", BackupMode.AUTO, false);
    }

    @Test
    void importsDocumentsByStreamingWithExactBytesAndProtectsGenericTextTools() throws IOException {
        Path incoming = Files.createDirectories(tempDir.resolve("incoming"));
        byte[] bytes = "行一\n行二\n".getBytes(StandardCharsets.UTF_8);
        Path source = Files.write(incoming.resolve("实验 数据.xlsx"), bytes);
        var entry = files.importFile(workspace.id(), "files", source);
        assertEquals("files/实验 数据.xlsx", entry.relativePath());
        assertEquals(DocumentFormat.XLSX, entry.documentFormat().orElseThrow());
        assertFalse(entry.editableText());
        Path stored = rootPath().resolve(entry.relativePath());
        assertArrayEquals(bytes, Files.readAllBytes(stored));
        assertEquals(FileVersions.sha256(source), FileVersions.sha256(stored));

        var second = files.importFile(workspace.id(), "files", source);
        assertEquals("files/实验 数据 (2).xlsx", second.relativePath());
        assertTrue(files.listFiles(workspace.id(), null, false).stream()
                .anyMatch(item -> item.relativePath().equals("files/实验 数据.xlsx")));

        assertThrows(SprigException.class, () -> files.readTextFile(workspace.id(), entry.relativePath()));
        assertThrows(SprigException.class, () -> files.writeTextFile(workspace.id(), entry.relativePath(), "覆盖", null));
        assertThrows(SprigException.class, () -> files.deleteTextFile(workspace.id(), entry.relativePath()));
        assertEquals(new String(bytes, StandardCharsets.UTF_8), Files.readString(stored));

        files.moveFile(workspace.id(), entry.relativePath(), "files/移后.xlsx", () -> {});
        assertTrue(Files.exists(rootPath().resolve("files/移后.xlsx")));
        assertEquals(FileVersions.sha256(source), FileVersions.sha256(rootPath().resolve("files/移后.xlsx")));
        files.deleteManagedFile(workspace.id(), "files/移后.xlsx");
        assertTrue(Files.notExists(rootPath().resolve("files/移后.xlsx")));
    }

    @Test
    void rejectsMacroExtensionsExecutablesAndActiveContentButAllowsLegacyReadOnlyImport() throws IOException {
        Path incoming = Files.createDirectories(tempDir.resolve("incoming"));
        Path xlsm = Files.writeString(incoming.resolve("实验.xlsm"), "macro");
        assertThrows(SprigException.class, () -> files.importFile(workspace.id(), "files", xlsm));
        Path docm = Files.writeString(incoming.resolve("讲义.docm"), "macro");
        assertThrows(SprigException.class, () -> files.importFile(workspace.id(), "files", docm));

        Path disguised = incoming.resolve("伪装.pdf");
        Files.write(disguised, new byte[]{'M', 'Z', (byte) 0x90, 0x00, 0x03, 0x00});
        SprigException executable = assertThrows(SprigException.class,
                () -> files.importFile(workspace.id(), "files", disguised));
        assertTrue(executable.getMessage().contains("可执行文件"));

        engine.activeContent.put(DocumentFormat.XLSX, true);
        Path source = Files.writeString(incoming.resolve("含宏.xlsx"), "active");
        SprigException active = assertThrows(SprigException.class,
                () -> files.importFile(workspace.id(), "files", source));
        assertTrue(active.getMessage().contains("活动内容"));

        engine.activeContent.put(DocumentFormat.DOC, true);
        Path legacy = Files.writeString(incoming.resolve("旧讲义.doc"), "旧版正文");
        var imported = files.importFile(workspace.id(), "files", legacy);
        assertEquals("files/旧讲义.doc", imported.relativePath());
        assertTrue(documents.inspect(workspace.id(), imported.relativePath()).inspection().activeContent());
        SprigException readOnly = assertThrows(SprigException.class, () -> documents.mutate(workspace.id(),
                new DocumentMutationRequest(imported.relativePath(), "replace_text", "", "paragraph:1", "旧", "新",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false)));
        assertTrue(readOnly.getMessage().contains("只读"));
    }

    @Test
    void editsWithVersionCheckOldValueBackupSaveAsAndNoBackup() throws IOException {
        putRaw("files/数据.xlsx", "表头\n12\n尾行");
        String version = documents.inspect(workspace.id(), "files/数据.xlsx").version().sha256();

        DocumentMutationResult noBackup = documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/数据.xlsx", "set_cell", version, "数据!C8", "12", "21",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false));
        assertEquals("数据!C8 从 12 改到 21", noBackup.summary());
        assertNull(noBackup.backupPath());
        assertFalse(noBackup.savedAs());
        assertEquals("表头\n21\n尾行", Files.readString(rootPath().resolve("files/数据.xlsx")));
        assertEquals(version, noBackup.previousVersion().sha256());
        assertTrue(noBackup.version().sha256().length() == 64);
        assertTrue(Files.list(rootPath().resolve("files")).noneMatch(p -> p.getFileName().toString().startsWith(".sprig-")));

        String latest = noBackup.version().sha256();
        DocumentMutationResult withBackup = documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/数据.xlsx", "set_cell", latest, "数据!C8", "21", "30",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.REQUIRED, false));
        assertNotNull(withBackup.backupPath());
        assertTrue(withBackup.backupPath().contains("备份"));
        assertEquals("表头\n21\n尾行", Files.readString(rootPath().resolve(withBackup.backupPath())));
        assertEquals("表头\n30\n尾行", Files.readString(rootPath().resolve("files/数据.xlsx")));

        String saveVersion = withBackup.version().sha256();
        DocumentMutationResult saved = documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/数据.xlsx", "set_cell", saveVersion, "数据!C8", "30", "40",
                        Map.of(), List.of(), List.of(), List.of(), "files/另存.xlsx", BackupMode.NONE, false));
        assertTrue(saved.savedAs());
        assertEquals("files/另存.xlsx", saved.path());
        assertEquals("表头\n30\n尾行", Files.readString(rootPath().resolve("files/数据.xlsx")));
        assertEquals("表头\n40\n尾行", Files.readString(rootPath().resolve("files/另存.xlsx")));

        assertThrows(SprigException.class, () -> documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/数据.xlsx", "set_cell", saveVersion, "数据!C8", "30", "99",
                        Map.of(), List.of(), List.of(), List.of(), "files/另存.xlsx", BackupMode.NONE, false)));
        DocumentMutationResult advanced = documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/数据.xlsx", "set_cell", saveVersion, "数据!C8", "30", "35",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false));
        SprigException stale = assertThrows(SprigException.class, () -> documents.mutate(workspace.id(),
                request("files/数据.xlsx", "set_cell", saveVersion, "数据!C8", "30", "99")));
        assertTrue(stale.getMessage().contains("版本已变化"));
        SprigException wrongOld = assertThrows(SprigException.class, () -> documents.mutate(workspace.id(),
                request("files/数据.xlsx", "set_cell", advanced.version().sha256(), "数据!C8", "不是旧值", "99")));
        assertTrue(wrongOld.getMessage().contains("期望旧值"));
        assertEquals("表头\n35\n尾行", Files.readString(rootPath().resolve("files/数据.xlsx")));
    }

    @Test
    void autoBackupAppliesToRiskyOperationAndCreateRejectsExistingTarget() throws IOException {
        putRaw("files/表.xlsx", "甲");
        String version = documents.inspect(workspace.id(), "files/表.xlsx").version().sha256();
        DocumentMutationResult appended = documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/表.xlsx", "append_row", version, "sheet:表", null, null,
                        Map.of(), List.of(), List.of(), List.of("乙", "丙"), "", BackupMode.AUTO, false));
        assertNotNull(appended.backupPath());
        assertEquals("甲", Files.readString(rootPath().resolve(appended.backupPath())));
        assertEquals("甲\n乙,丙", Files.readString(rootPath().resolve("files/表.xlsx")));

        SprigException exists = assertThrows(SprigException.class, () -> documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/表.xlsx", "create", "", "", null, "新内容",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false)));
        assertTrue(exists.getMessage().contains("已存在"));

        DocumentMutationResult created = documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/新建.xlsx", "create", "", "", null, "新内容",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false));
        assertTrue(created.created());
        assertNull(created.previousVersion());
        assertEquals("新内容", Files.readString(rootPath().resolve("files/新建.xlsx")));
    }

    @Test
    void abortsWithoutPartialTargetWhenConcurrentChangeOrWriteFailureOccurs() throws IOException {
        putRaw("files/并发.xlsx", "原内容");
        String version = documents.inspect(workspace.id(), "files/并发.xlsx").version().sha256();
        engine.duringMutation = () -> {
            try {
                Files.writeString(rootPath().resolve("files/并发.xlsx"), "外部并发保存", StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
        };
        SprigException conflict = assertThrows(SprigException.class, () -> documents.mutate(workspace.id(),
                request("files/并发.xlsx", "set_cell", version, "A1", "原内容", "新内容")));
        assertTrue(conflict.getMessage().contains("其他程序更改"));
        assertEquals("外部并发保存", Files.readString(rootPath().resolve("files/并发.xlsx")));
        engine.duringMutation = null;

        putRaw("files/失败.xlsx", "保持");
        String failVersion = documents.inspect(workspace.id(), "files/失败.xlsx").version().sha256();
        engine.failMutation = true;
        SprigException failed = assertThrows(SprigException.class, () -> documents.mutate(workspace.id(),
                new DocumentMutationRequest("files/失败.xlsx", "set_cell", failVersion, "A1", "保持", "覆盖",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false)));
        assertTrue(failed.getMessage().contains("模拟磁盘写入失败"));
        assertEquals("保持", Files.readString(rootPath().resolve("files/失败.xlsx")));
        assertTrue(Files.list(rootPath().resolve("files")).noneMatch(p -> p.getFileName().toString().startsWith(".sprig-edit-")));
    }

    @Test
    void chunkedReadContinuationAndCacheLifecycle() throws IOException {
        String longText = "甲".repeat(600) + "目标关键词" + "乙".repeat(600);
        putRaw("files/长文档.docx", longText);
        DocumentReadResult first = documents.read(workspace.id(), "files/长文档.docx", DocumentReadRequest.overview(500));
        assertEquals("概览", first.coverage());
        assertFalse(first.complete());
        assertTrue(first.fragments().getFirst().body().contains("目标关键词"));
        assertFalse(documents.searchCached(workspace.id(), "files/长文档.docx", "目标关键词", 4).isEmpty());

        DocumentReadResult piece = documents.read(workspace.id(), "files/长文档.docx",
                DocumentReadRequest.range("", 500));
        assertNotNull(piece.continuation());
        assertFalse(piece.complete());
        StringBuilder assembled = new StringBuilder(piece.fragments().getFirst().body());
        String cursor = piece.continuation();
        int guard = 0;
        while (cursor != null && guard++ < 20) {
            DocumentReadResult next = documents.read(workspace.id(), "files/长文档.docx",
                    DocumentReadRequest.continuation(cursor, 500));
            assembled.append(next.fragments().getFirst().body());
            cursor = next.continuation();
        }
        assertEquals(longText, assembled.toString());

        String version = piece.version();
        DocumentMutationResult changed = documents.mutate(workspace.id(), new DocumentMutationRequest(
                "files/长文档.docx", "set_cell", version, "x", "目标关键词", "新关键词",
                Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false));
        assertTrue(documents.searchCached(workspace.id(), "files/长文档.docx", "目标关键词", 4).isEmpty());
        assertTrue(documents.searchCached(workspace.id(), "files/长文档.docx", "新关键词", 4).isEmpty());
        DocumentReadResult fresh = documents.read(workspace.id(), "files/长文档.docx", DocumentReadRequest.overview(500));
        assertTrue(fresh.fragments().getFirst().body().contains("新关键词"));
        assertTrue(documents.searchCached(workspace.id(), "files/长文档.docx", "新关键词", 4).size() == 1);

        DocumentSearchResult targeted = documents.search(workspace.id(), "files/长文档.docx",
                new DocumentSearchRequest("新关键词", "", 4, "", 500));
        assertFalse(targeted.hits().isEmpty());
        DocumentVisualResult visual = documents.renderVisual(workspace.id(), "files/长文档.docx",
                DocumentVisualRequest.parse("page:1"));
        assertEquals(1, visual.images().size());
        assertArrayEquals(FakeDocumentEngine.TINY_PNG, visual.images().getFirst().data());
        assertEquals(changed.version().sha256(), visual.version());
    }
}
