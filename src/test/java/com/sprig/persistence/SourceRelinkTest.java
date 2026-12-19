package com.sprig.persistence;

import com.sprig.application.ReferenceService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.ContextReference;
import com.sprig.domain.MessageFileSource;
import com.sprig.domain.MessageRole;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceRelinkTest {

    @TempDir
    Path tempDir;

    @Test
    void movingSourceFileKeepsPinnedAndMessageSnapshotsUnderNewPath() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("relink.db"));
        db.initializeSchema();
        var wsRepo = new SqliteWorkspaceRepository(db);
        var nodeRepo = new SqliteNodeRepository(db);
        var msgRepo = new SqliteMessageRepository(db);
        var refRepo = new SqliteReferenceRepository(db);
        var state = new SqliteWorkbenchRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        var workspaces = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = workspaces.createWorkspace("移动来源");
        TopicNode root = workspaces.getOrEnsureRootNode(ws);
        String oldPath = "files/实验.xlsx";
        String newPath = root.dirRelativePath() + "/实验.xlsx";
        Instant now = Instant.now();
        Instant sourceTime = Instant.ofEpochMilli(1_700_000_000_000L);
        ContextReference temp = new ContextReference("tmp-1", root.id(), ReferenceTargetType.FILE, oldPath,
                "实验.xlsx", ReferenceScope.TEMPORARY, now, "sheet:数据!A1:D10", "姓名,成绩", "abc123", 1234L, 5678L);
        var refs = new ReferenceService(refRepo, nodeRepo, msgRepo);
        ContextReference pinned = refs.pinReference(root.id(), ReferenceTargetType.FILE, oldPath, "实验.xlsx",
                new com.sprig.domain.document.SourceDetail("sheet:数据!A1:D10", "姓名,成绩",
                        new com.sprig.domain.document.DocumentVersion("abc123", 5678L, 1234L)));
        assertEquals("abc123", pinned.versionSha256());
        assertEquals("sheet:数据!A1:D10", pinned.sourceLocation());

        ChatMessage user = new ChatMessage("u1", root.id(), "req", MessageRole.USER, "看文件",
                RequestStatus.COMPLETED, null, now);
        ChatMessage assistant = new ChatMessage("a1", root.id(), "req", MessageRole.ASSISTANT, "",
                RequestStatus.PENDING, null, now);
        msgRepo.createPendingTurnWithSources(user, assistant,
                new ChatRequestRecord("req", ws.id(), root.id(), "u1", "a1", RequestStatus.PENDING, null, now, now),
                List.of(temp));

        state.syncFiles(ws.id(), Map.of(newPath, "file-id"), Map.of(oldPath, newPath), null, Map.of());

        ContextReference movedPinned = refRepo.findByNodeId(root.id()).getFirst();
        assertEquals(newPath, movedPinned.targetRef());
        assertEquals("abc123", movedPinned.versionSha256());
        assertEquals("sheet:数据!A1:D10", movedPinned.sourceLocation());
        assertEquals("姓名,成绩", movedPinned.excerpt());
        assertEquals(1234L, movedPinned.versionModifiedMillis());
        assertEquals(5678L, movedPinned.versionSizeBytes());

        List<MessageFileSource> sources = msgRepo.fileSourceDetails(root.id());
        assertEquals(1, sources.size());
        MessageFileSource movedSource = sources.getFirst();
        assertEquals(newPath, movedSource.path());
        assertEquals("sheet:数据!A1:D10", movedSource.location());
        assertEquals("abc123", movedSource.versionSha256());
        assertEquals(1234L, movedSource.modifiedMillis());
        assertEquals(5678L, movedSource.sizeBytes());
        assertTrue(msgRepo.fileSources(root.id()).contains(newPath));
        assertEquals("看文件", msgRepo.findMessageById("u1").orElseThrow().content());
    }
}
