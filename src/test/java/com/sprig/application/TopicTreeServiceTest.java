package com.sprig.application;

import com.sprig.domain.ChatMessage;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicTreeServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void forksFromUserMessageWithoutMutatingOriginalHistoryOrParentCognition() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("tree.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("树测试");
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        Path rootCognition = storage.resolveWorkspaceRoot(ws.rootRelativePath())
                .resolve(root.dirRelativePath())
                .resolve(NioWorkspaceStorage.COGNITION_FILE_NAME);
        Files.writeString(rootCognition, "# 根认知\n- 已确认决策 A\n");

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, new FakeModelClient(0))) {
            CountDownLatch turn1 = new CountDownLatch(1);
            CountDownLatch turn2 = new CountDownLatch(1);
            ChatStreamListener listener1 = noopListener(turn1);
            ChatStreamListener listener2 = noopListener(turn2);

            chatService.sendMessage(ws.id(), root.id(), "第一问", listener1);
            assertTrue(turn1.await(2, TimeUnit.SECONDS));
            chatService.sendMessage(ws.id(), root.id(), "第二问（待改写）", listener2);
            assertTrue(turn2.await(2, TimeUnit.SECONDS));

            List<ChatMessage> rootMsgs = msgRepo.findByNodeId(root.id());
            assertEquals(4, rootMsgs.size());
            ChatMessage secondUserMsg = rootMsgs.get(2);
            assertEquals(MessageRole.USER, secondUserMsg.role());

            TopicTreeService treeService = new TopicTreeService(wsRepo, nodeRepo, msgRepo, storage, chatService);
            TopicNode forked = treeService.forkFromUserMessage(
                    ws.id(), root.id(), secondUserMsg.id(), "新方向", "换用更轻量方案");

            // 原节点历史完整保留
            assertEquals(4, msgRepo.findByNodeId(root.id()).size());
            // 新分支只保留第一问与第一答，不包含被改写的“第二问（待改写）”及其回答
            List<ChatMessage> forkedMsgs = msgRepo.findByNodeId(forked.id());
            assertEquals(2, forkedMsgs.size());
            assertEquals("第一问", forkedMsgs.get(0).content());
            assertEquals(secondUserMsg.id(), forked.forkSourceMessageId());
            assertEquals("换用更轻量方案", forked.forkIntent());

            // 父节点认知未被修改或复制
            assertTrue(Files.readString(rootCognition).contains("已确认决策 A"));
            Path forkedCognition = storage.resolveWorkspaceRoot(ws.rootRelativePath())
                    .resolve(forked.dirRelativePath())
                    .resolve(NioWorkspaceStorage.COGNITION_FILE_NAME);
            assertTrue(Files.isRegularFile(forkedCognition));
            assertFalse(Files.readString(forkedCognition).contains("已确认决策 A"));
        }
    }

    @Test
    void archivesAndDeletesSubtreesAndFiltersActiveScope() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("lifecycle.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("生命周期");
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, new FakeModelClient(0))) {
            TopicTreeService treeService = new TopicTreeService(wsRepo, nodeRepo, msgRepo, storage, chatService);
            TopicNode child = treeService.createChildNode(ws.id(), root.id(), "子话题");
            TopicNode grandChild = treeService.createChildNode(ws.id(), child.id(), "孙话题");

            assertEquals(3, treeService.listActiveNodes(ws.id()).size());

            // 根节点不可归档或删除
            assertThrows(SprigException.class, () -> treeService.archiveSubtree(ws.id(), root.id()));
            assertThrows(SprigException.class, () -> treeService.deleteSubtree(ws.id(), root.id()));

            // 归档 child 连同 grandChild 退出有效范围，但目录保留
            treeService.archiveSubtree(ws.id(), child.id());
            assertEquals(1, treeService.listActiveNodes(ws.id()).size());
            assertEquals(3, treeService.listAllNodes(ws.id()).size());
            Path childDir = storage.resolveWorkspaceRoot(ws.rootRelativePath()).resolve(child.dirRelativePath());
            assertTrue(Files.isDirectory(childDir));

            // 删除 child 连同 grandChild 清理数据库和物理目录
            treeService.deleteSubtree(ws.id(), child.id());
            assertEquals(1, treeService.listAllNodes(ws.id()).size());
            assertFalse(Files.exists(childDir));
        }
    }

    private static ChatStreamListener noopListener(CountDownLatch done) {
        return new ChatStreamListener() {
            @Override
            public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
            }

            @Override
            public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                done.countDown();
            }

            @Override
            public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                done.countDown();
            }
        };
    }
}
