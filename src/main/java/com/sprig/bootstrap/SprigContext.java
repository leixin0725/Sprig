package com.sprig.bootstrap;

import com.sprig.application.ChatService;
import com.sprig.application.WorkbenchRepository;
import com.sprig.persistence.SqliteWorkbenchRepository;
import com.sprig.application.ContextAssemblyService;
import com.sprig.application.MessageRepository;
import com.sprig.application.ModelClient;
import com.sprig.application.NodeRepository;
import com.sprig.application.ReferenceRepository;
import com.sprig.application.ReferenceService;
import com.sprig.application.SettingsRepository;
import com.sprig.application.SettingsService;
import com.sprig.application.TopicTreeService;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceRepository;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceService;
import com.sprig.application.WorkspaceStorage;
import com.sprig.model.FakeModelClient;
import com.sprig.model.LangChain4jModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteReferenceRepository;
import com.sprig.persistence.SqliteSettingsRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import com.sprig.tools.AgentToolRegistry;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Function;

/**
 * 显式构造器装配容器，分别支持正式运行与离线预览。
 */
public final class SprigContext implements AutoCloseable {

    private final WorkspaceService workspaceService;
    private final TopicTreeService topicTreeService;
    private final WorkspaceFileService fileService;
    private final WorkspaceSearchService searchService;
    private final ReferenceService referenceService;
    private final ChatService chatService;
    private final SettingsService settingsService;
    private final WorkbenchRepository workbench;
    private final String modeLabel;

    public WorkbenchRepository workbench() { return workbench; }

    private SprigContext(
            WorkspaceService workspaceService,
            TopicTreeService topicTreeService,
            WorkspaceFileService fileService,
            WorkspaceSearchService searchService,
            ReferenceService referenceService,
            ChatService chatService,
            SettingsService settingsService,
            WorkbenchRepository workbench, String modeLabel) {
        this.workbench = workbench;
        this.workspaceService = Objects.requireNonNull(workspaceService);
        this.topicTreeService = Objects.requireNonNull(topicTreeService);
        this.fileService = Objects.requireNonNull(fileService);
        this.searchService = Objects.requireNonNull(searchService);
        this.referenceService = Objects.requireNonNull(referenceService);
        this.chatService = Objects.requireNonNull(chatService);
        this.settingsService = Objects.requireNonNull(settingsService);
        this.modeLabel = modeLabel;
    }

    public static SprigContext createProduction(Path dataDir) {
        return create(
                dataDir,
                settingsService -> new LangChain4jModelClient(settingsService::getSettings),
                "正式模式");
    }

    public static SprigContext createPreview(Path tempDataDir) {
        return create(tempDataDir, ignored -> new FakeModelClient(), "离线预览 (假模型)");
    }

    private static SprigContext create(
            Path dataDir,
            Function<SettingsService, ModelClient> modelClientFactory,
            String modeLabel) {
        DatabaseManager db = new DatabaseManager(dataDir.resolve("sprig.db"));
        db.initializeSchema();

        SettingsRepository settingsRepo = new SqliteSettingsRepository(db);
        SettingsService settingsService = new SettingsService(settingsRepo);
        ModelClient modelClient = modelClientFactory.apply(settingsService);

        WorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        NodeRepository nodeRepo = new SqliteNodeRepository(db);
        MessageRepository msgRepo = new SqliteMessageRepository(db);
        ReferenceRepository refRepo = new SqliteReferenceRepository(db);
        msgRepo.recoverInterruptedRequests();

        WorkspaceStorage storage = new NioWorkspaceStorage(dataDir);
        WorkspaceService workspaceService = new WorkspaceService(wsRepo, nodeRepo, storage);
        WorkspaceFileService fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        WorkspaceSearchService searchService = new WorkspaceSearchService(db, nodeRepo, fileService);
        ReferenceService referenceService = new ReferenceService(refRepo, nodeRepo, msgRepo);
        ContextAssemblyService contextAssemblyService = new ContextAssemblyService(nodeRepo, refRepo, fileService, msgRepo);
        AgentToolRegistry toolRegistry = new AgentToolRegistry(fileService, searchService, nodeRepo, msgRepo);

        ChatService chatService = new ChatService(msgRepo, wsRepo, modelClient, toolRegistry, contextAssemblyService,
                new com.sprig.persistence.SqliteUsageRepository(db));
        TopicTreeService topicTreeService = new TopicTreeService(wsRepo, nodeRepo, msgRepo, storage, chatService);
        return new SprigContext(
                workspaceService,
                topicTreeService,
                fileService,
                searchService,
                referenceService,
                chatService,
                settingsService,
                new SqliteWorkbenchRepository(db), modeLabel);
    }

    public WorkspaceService workspaceService() {
        return workspaceService;
    }

    public TopicTreeService topicTreeService() {
        return topicTreeService;
    }

    public WorkspaceFileService fileService() {
        return fileService;
    }

    public WorkspaceSearchService searchService() {
        return searchService;
    }

    public ReferenceService referenceService() {
        return referenceService;
    }

    public ChatService chatService() {
        return chatService;
    }

    public SettingsService settingsService() {
        return settingsService;
    }

    public String modeLabel() {
        return modeLabel;
    }

    @Override
    public void close() {
        chatService.close();
    }
}
