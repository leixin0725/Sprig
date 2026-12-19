package com.sprig.application;

import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.ContextReference;
import com.sprig.domain.MessageRole;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.SourceStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.SourceDetail;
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
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceReferenceServiceTest {

    @TempDir
    Path tempDir;

    private SqliteWorkspaceRepository wsRepo;
    private SqliteNodeRepository nodeRepo;
    private SqliteMessageRepository msgRepo;
    private NioWorkspaceStorage storage;
    private WorkspaceFileService files;
    private DocumentService documents;
    private SourceReferenceService sources;
    private Workspace workspace;
    private TopicNode root;

    @BeforeEach
    void setUp() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sources.db"));
        db.initializeSchema();
        wsRepo = new SqliteWorkspaceRepository(db);
        nodeRepo = new SqliteNodeRepository(db);
        msgRepo = new SqliteMessageRepository(db);
        storage = new NioWorkspaceStorage(tempDir);
        WorkspaceService workspaces = new WorkspaceService(wsRepo, nodeRepo, storage);
        workspace = workspaces.createWorkspace("来源");
        root = workspaces.getOrEnsureRootNode(workspace);
        files = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        documents = new DocumentService(new FakeDocumentEngine(), files);
        files.attachDocumentService(documents);
        sources = new SourceReferenceService(msgRepo, documents, files);
    }

    private Path rootPath() {
        return storage.resolveWorkspaceRoot(workspace.rootRelativePath());
    }

    @Test
    void recordsSourceSnapshotsAndMarksFreshStaleMissingWithoutParsingAgain() throws IOException {
        Path file = rootPath().resolve("files/实验.xlsx");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "姓名,成绩\n张三,80", StandardCharsets.UTF_8);
        SourceDetail detail = documents.sourceDetail(workspace.id(), "files/实验.xlsx");
        ContextReference ref = new ContextReference("tmp-1", root.id(), ReferenceTargetType.FILE,
                "files/实验.xlsx", "实验.xlsx", ReferenceScope.TEMPORARY, Instant.now(),
                detail.location(), detail.excerpt(), detail.version().sha256(),
                detail.version().modifiedMillis(), detail.version().sizeBytes());
        ChatMessage user = new ChatMessage("u1", root.id(), "req1", MessageRole.USER, "看实验表",
                RequestStatus.COMPLETED, null, Instant.now());
        ChatMessage assistant = new ChatMessage("a1", root.id(), "req1", MessageRole.ASSISTANT, "",
                RequestStatus.PENDING, null, Instant.now());
        msgRepo.createPendingTurnWithSources(user, assistant,
                new ChatRequestRecord("req1", workspace.id(), root.id(), "u1", "a1", RequestStatus.PENDING,
                        null, Instant.now(), Instant.now()), List.of(ref));

        var fresh = sources.nodeSources(workspace.id(), root.id());
        assertEquals(1, fresh.size());
        var view = fresh.getFirst();
        assertEquals("u1", view.messageId());
        assertEquals("files/实验.xlsx", view.path());
        assertEquals(SourceStatus.FRESH, view.status());
        assertEquals("实验.xlsx · 数据!A1:D10", view.formattedLabel());
        assertTrue(view.excerpt().contains("姓名"));
        assertTrue(view.openable());
        assertFalse(view.editableText());
        assertEquals("Excel 工作簿 (XLSX)", view.formatLabel());
        assertEquals(1, sources.messageSources(workspace.id(), root.id()).size());

        Files.writeString(file, "外部修改后的内容", StandardCharsets.UTF_8);
        var stale = sources.nodeSources(workspace.id(), root.id()).getFirst();
        assertEquals(SourceStatus.STALE, stale.status());
        assertTrue(stale.stale());
        assertFalse(stale.missing());

        Files.delete(file);
        var missing = sources.nodeSources(workspace.id(), root.id()).getFirst();
        assertEquals(SourceStatus.MISSING, missing.status());
        assertFalse(missing.openable());
    }

    @Test
    void pinnedReferenceStatusUsesStoredVersionAndLegacyTextSourcesStayUnknown() throws IOException {
        Path file = rootPath().resolve("files/旧表.xlsx");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "旧内容", StandardCharsets.UTF_8);
        SourceDetail detail = documents.sourceDetail(workspace.id(), "files/旧表.xlsx");
        ReferenceService refs = new ReferenceService(
                new com.sprig.persistence.SqliteReferenceRepository(
                        new DatabaseManager(tempDir.resolve("sources.db"))), nodeRepo, msgRepo);
        ContextReference pinned = refs.pinReference(root.id(), ReferenceTargetType.FILE,
                "files/旧表.xlsx", "旧表.xlsx", detail);
        assertTrue(pinned.hasSourceSnapshot());
        assertEquals(SourceStatus.FRESH, sources.pinned(workspace.id(), pinned).status());
        Files.writeString(file, "变长了的新内容", StandardCharsets.UTF_8);
        assertEquals(SourceStatus.STALE, sources.pinned(workspace.id(), pinned).status());

        Path text = rootPath().resolve("files/笔记.md");
        Files.writeString(text, "文字资料", StandardCharsets.UTF_8);
        ContextReference legacy = new ContextReference("tmp-legacy", root.id(), ReferenceTargetType.FILE,
                "files/笔记.md", "笔记.md", ReferenceScope.TEMPORARY, Instant.now());
        var textView = sources.view(workspace.id(), "", legacy.targetRef(), "", "", "", 0, 0);
        assertEquals(SourceStatus.UNKNOWN, textView.status());
        assertTrue(textView.editableText());
        assertTrue(textView.openable());
        assertEquals("文本文件", textView.formatLabel());
        assertNotNull(sources.pinned(workspace.id(), legacy));
    }
}
