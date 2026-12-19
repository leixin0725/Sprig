package com.sprig.ui;

import com.sprig.application.*;
import com.sprig.application.SourceReferenceService.SourceView;
import com.sprig.domain.*;
import com.sprig.domain.document.*;
import com.sprig.persistence.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 来源快照、版本状态与移动/重命名后的 relink 在界面服务层的契约。 */
class SourceReferenceUiTest {
    @TempDir
    Path base;
    private DatabaseManager db;
    private WorkspaceService workspaces;
    private Workspace ws;
    private TopicNode root;
    private WorkspaceFileService files;
    private DocumentService docs;
    private SqliteMessageRepository messages;
    private SourceReferenceService sources;
    private WorkbenchState state;
    private Path wsRoot;

    @BeforeEach
    void setUp() {
        db = new DatabaseManager(base.resolve("data.db"));
        db.initializeSchema();
        var wsRepo = new SqliteWorkspaceRepository(db);
        var nodeRepo = new SqliteNodeRepository(db);
        var storage = new NioWorkspaceStorage(base);
        workspaces = new WorkspaceService(wsRepo, nodeRepo, storage);
        ws = workspaces.createWorkspace("来源测试");
        root = workspaces.getOrEnsureRootNode(ws);
        wsRoot = storage.resolveWorkspaceRoot(ws.rootRelativePath());
        files = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        docs = new DocumentService(new StubEngine(), files);
        messages = new SqliteMessageRepository(db);
        sources = new SourceReferenceService(messages, docs, files);
        state = new WorkbenchState(new SqliteWorkbenchRepository(db));
    }

    @Test
    void viewComputesFreshStaleMissingAndUnknownForDocumentSnapshots() {
        Path file = write("files/实验.xlsx", "sheet-one");
        SourceDetail detail = docs.sourceDetail(ws.id(), "files/实验.xlsx");
        assertEquals("数据!A1:D11", detail.location());
        assertEquals("销售额与增长率", detail.excerpt());
        SourceView fresh = viewOf(detail);
        assertEquals(SourceStatus.FRESH, fresh.status());
        assertTrue(fresh.openable());
        assertFalse(fresh.stale());
        assertFalse(fresh.missing());
        assertFalse(fresh.editableText());
        assertEquals("实验.xlsx · 数据!A1:D11", fresh.formattedLabel());
        assertEquals("Excel 工作簿 (XLSX)", fresh.formatLabel());

        SourceView unknown = sources.view(ws.id(), "", "files/实验.xlsx", detail.location(), detail.excerpt(),
                "", 0, 0);
        assertEquals(SourceStatus.UNKNOWN, unknown.status());
        assertTrue(unknown.openable());
        assertFalse(unknown.stale());

        write("files/实验.xlsx", "sheet-one-changed-longer");
        SourceView stale = viewOf(detail);
        assertEquals(SourceStatus.STALE, stale.status());
        assertTrue(stale.stale());
        assertTrue(stale.openable());

        delete(file);
        SourceView missing = viewOf(detail);
        assertEquals(SourceStatus.MISSING, missing.status());
        assertTrue(missing.missing());
        assertFalse(missing.openable());
        assertEquals("实验.xlsx · 数据!A1:D11", missing.formattedLabel());
    }

    @Test
    void temporaryReferenceCopiesSnapshotAndMessageSourcesFollowRelink() {
        Path file = write("files/报告.xlsx", "sheet-one");
        SourceDetail detail = docs.sourceDetail(ws.id(), "files/报告.xlsx");
        ContextReference ref = Composer.temporaryReference("tmp-1", root.id(), ReferenceTargetType.FILE,
                "files/报告.xlsx", "报告.xlsx", Instant.now(), detail);
        assertTrue(ref.hasSourceSnapshot());
        assertEquals(detail.version().sha256(), ref.versionSha256());
        assertEquals("数据!A1:D11", ref.sourceLocation());
        assertEquals("销售额与增长率", ref.excerpt());
        assertFalse(Composer.temporaryReference("tmp-2", root.id(), ReferenceTargetType.FILE,
                "files/报告.xlsx", "报告.xlsx", Instant.now(), null).hasSourceSnapshot());

        Instant now = Instant.now();
        ChatMessage user = new ChatMessage("u", root.id(), "q", MessageRole.USER, "请看附件",
                RequestStatus.COMPLETED, null, now);
        ChatMessage assistant = new ChatMessage("a", root.id(), "q", MessageRole.ASSISTANT, "",
                RequestStatus.PENDING, null, now);
        messages.createPendingTurnWithSources(user, assistant,
                new ChatRequestRecord("q", ws.id(), root.id(), "u", "a", RequestStatus.PENDING, null, now, now),
                List.of(ref));

        SourceView before = sources.messageSources(ws.id(), root.id()).getFirst();
        assertEquals("u", before.messageId());
        assertEquals("files/报告.xlsx", before.path());
        assertEquals("报告.xlsx · 数据!A1:D11", before.formattedLabel());
        assertEquals(SourceStatus.FRESH, before.status());
        assertEquals("销售额与增长率", before.excerpt());

        String moved = root.dirRelativePath() + "/报告.xlsx";
        move("files/报告.xlsx", moved);
        SourceView relinked = sources.messageSources(ws.id(), root.id()).getFirst();
        assertEquals(moved, relinked.path());
        assertEquals("u", relinked.messageId());
        assertEquals("报告.xlsx · 数据!A1:D11", relinked.formattedLabel());
        assertEquals(SourceStatus.FRESH, relinked.status());
        assertEquals(moved, sources.nodeSources(ws.id(), root.id()).getFirst().path());

        write(moved, "sheet-content-changed-after-move");
        SourceView stale = sources.messageSources(ws.id(), root.id()).getFirst();
        assertEquals(SourceStatus.STALE, stale.status());
        assertTrue(stale.openable());

        delete(wsRoot.resolve(moved));
        SourceView missing = sources.messageSources(ws.id(), root.id()).getFirst();
        assertEquals(SourceStatus.MISSING, missing.status());
        assertFalse(missing.openable());
        assertFalse(sources.nodeSources(ws.id(), root.id()).isEmpty());
    }

    @Test
    void pinnedSnapshotSurvivesRelinkAndIsRecomputedFromCurrentFile() {
        write("files/计划.docx", "doc-one");
        SourceDetail detail = docs.sourceDetail(ws.id(), "files/计划.docx");
        ReferenceService references = new ReferenceService(new SqliteReferenceRepository(db),
                new SqliteNodeRepository(db), messages);
        ContextReference pinned = references.pinReference(root.id(), ReferenceTargetType.FILE,
                "files/计划.docx", "计划.docx", detail);
        assertTrue(pinned.hasSourceSnapshot());
        SourceView fresh = sources.pinned(ws.id(), pinned);
        assertEquals(SourceStatus.FRESH, fresh.status());
        assertEquals("计划.docx · 数据!A1:D11", fresh.formattedLabel());

        String moved = root.dirRelativePath() + "/计划.docx";
        move("files/计划.docx", moved);
        ContextReference relocated = references.listPinnedReferences(root.id()).getFirst();
        assertEquals(moved, relocated.targetRef());
        SourceView afterMove = sources.pinned(ws.id(), relocated);
        assertEquals(moved, afterMove.path());
        assertEquals("计划.docx · 数据!A1:D11", afterMove.formattedLabel());
        assertEquals(SourceStatus.FRESH, afterMove.status());

        write(moved, "doc-content-changed");
        assertEquals(SourceStatus.STALE, sources.pinned(ws.id(), relocated).status());
        assertNull(sources.pinned(ws.id(), null));
    }

    private SourceView viewOf(SourceDetail detail) {
        return sources.view(ws.id(), "", "files/实验.xlsx", detail.location(), detail.excerpt(),
                detail.version().sha256(), detail.version().modifiedMillis(), detail.version().sizeBytes());
    }

    private Path write(String relative, String content) {
        Path path = wsRoot.resolve(relative);
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, content);
            return path;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void move(String from, String to) {
        files.moveFile(ws.id(), from, to, () -> state.syncFiles(ws.id(),
                files.identities(ws.id(), files.listFiles(ws.id(), null, false)), Map.of(from, to)));
    }

    /** 只实现来源快照所需的轻量检查；解析与写入由真实适配器测试覆盖。 */
    private static final class StubEngine implements DocumentEngine {
        @Override
        public DocumentInspection inspect(Path file, DocumentFormat format) {
            try {
                return new DocumentInspection(format, file.getFileName().toString(), Files.size(file), -1,
                        false, true, "数据!A1:D11", "销售额与增长率", List.of(), List.of());
            } catch (IOException ex) {
                throw new SprigException("无法检查文件", ex);
            }
        }

        @Override
        public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                            DocumentMutationRequest request, List<Path> resolvedSources) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
            throw new UnsupportedOperationException();
        }
    }
}
