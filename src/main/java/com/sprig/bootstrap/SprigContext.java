package com.sprig.bootstrap;

import com.sprig.application.ChatService;
import com.sprig.application.MessageRepository;
import com.sprig.application.ModelClient;
import com.sprig.application.NodeRepository;
import com.sprig.application.TopicTreeService;
import com.sprig.application.WorkspaceRepository;
import com.sprig.application.WorkspaceService;
import com.sprig.application.WorkspaceStorage;
import com.sprig.model.FakeModelClient;
import com.sprig.model.LangChain4jModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 显式构造器装配容器，分别支持正式运行与离线预览。
 */
public final class SprigContext implements AutoCloseable {

    private final WorkspaceService workspaceService;
    private final TopicTreeService topicTreeService;
    private final ChatService chatService;
    private final String modeLabel;

    private SprigContext(
            WorkspaceService workspaceService,
            TopicTreeService topicTreeService,
            ChatService chatService,
            String modeLabel) {
        this.workspaceService = Objects.requireNonNull(workspaceService);
        this.topicTreeService = Objects.requireNonNull(topicTreeService);
        this.chatService = Objects.requireNonNull(chatService);
        this.modeLabel = modeLabel;
    }

    public static SprigContext createProduction(Path dataDir) {
        return create(dataDir, new LangChain4jModelClient(), "正式模式 (DeepSeek)");
    }

    public static SprigContext createPreview(Path tempDataDir) {
        return create(tempDataDir, new FakeModelClient(), "离线预览 (假模型)");
    }

    private static SprigContext create(Path dataDir, ModelClient modelClient, String modeLabel) {
        DatabaseManager db = new DatabaseManager(dataDir.resolve("sprig.db"));
        db.initializeSchema();

        WorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        NodeRepository nodeRepo = new SqliteNodeRepository(db);
        MessageRepository msgRepo = new SqliteMessageRepository(db);
        msgRepo.recoverInterruptedRequests();

        WorkspaceStorage storage = new NioWorkspaceStorage(dataDir);
        WorkspaceService workspaceService = new WorkspaceService(wsRepo, nodeRepo, storage);
        ChatService chatService = new ChatService(msgRepo, wsRepo, modelClient);
        TopicTreeService topicTreeService = new TopicTreeService(wsRepo, nodeRepo, msgRepo, storage, chatService);
        return new SprigContext(workspaceService, topicTreeService, chatService, modeLabel);
    }

    public WorkspaceService workspaceService() {
        return workspaceService;
    }

    public TopicTreeService topicTreeService() {
        return topicTreeService;
    }

    public ChatService chatService() {
        return chatService;
    }

    public String modeLabel() {
        return modeLabel;
    }

    @Override
    public void close() {
        chatService.close();
    }
}
