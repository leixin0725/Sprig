package com.sprig.integration;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.ContextAssemblyService;
import com.sprig.application.ModelClient;
import com.sprig.application.ReferenceService;
import com.sprig.application.SprigException;
import com.sprig.application.TopicTreeService;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.RequestInspection;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.model.LangChain4jModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteReferenceRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import com.sprig.tools.AgentToolRegistry;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 覆盖 Sprig v0.1 第 6 节八步端到端场景的集成验收测试。
 */
class EndToEndScenarioTest {

    @TempDir
    Path tempDir;

    @Test
    void executesEightStepEndToEndScenario() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("e2e.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        SqliteReferenceRepository refRepo = new SqliteReferenceRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        WorkspaceFileService fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        WorkspaceSearchService searchService = new WorkspaceSearchService(db, nodeRepo, fileService);
        ReferenceService refService = new ReferenceService(refRepo, nodeRepo);
        ContextAssemblyService assemblyService = new ContextAssemblyService(nodeRepo, refRepo, fileService);
        AgentToolRegistry registry = new AgentToolRegistry(fileService, searchService, nodeRepo, msgRepo);

        StreamingChatModel scriptModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                String userText = request.messages().getLast().toString();
                if (userText.contains("构想")) {
                    ToolExecutionRequest sug = ToolExecutionRequest.builder()
                            .id("call_sug")
                            .name("propose_branch")
                            .arguments("{\"title\":\"课程约束\",\"intent\":\"核对课程边界\",\"reason\":\"独立梳理约束\"}")
                            .build();
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from(List.of(sug)))
                            .finishReason(FinishReason.TOOL_EXECUTION)
                            .build());
                } else {
                    handler.onPartialResponse("已结合当前上下文完成分析。");
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from("已结合当前上下文完成分析。"))
                            .finishReason(FinishReason.STOP)
                            .build());
                }
            }
        };

        ModelClient client = new LangChain4jModelClient("http://localhost", "fake", Duration.ofSeconds(5), scriptModel);
        try (ChatService chatService = new ChatService(msgRepo, wsRepo, client, registry, assemblyService)) {
            TopicTreeService treeService = new TopicTreeService(wsRepo, nodeRepo, msgRepo, storage, chatService);

            // 1. 创建工作区并讨论
            Workspace ws = wsService.createWorkspace("Java大作业评审");
            TopicNode root = wsService.getOrEnsureRootNode(ws);
            var sugRef = new AtomicReference<List<BranchSuggestion>>(List.of());
            CountDownLatch d1 = new CountDownLatch(1);
            chatService.sendMessage(ws.id(), root.id(), "构想：做树状工作台", detailListener(d1, sugRef));
            assertTrue(d1.await(2, TimeUnit.SECONDS));

            // 2. 采纳分支建议，双栏并行探讨
            TopicNode constraintsNode = treeService.createChildNode(ws.id(), root.id(), sugRef.get().getFirst().title());
            TopicNode scopeNode = treeService.createChildNode(ws.id(), root.id(), "首版范围");

            // 3. 维护认知文件并用户修订
            fileService.writeTextFile(ws.id(), constraintsNode.dirRelativePath() + "/cognition.md",
                    "# 课程约束\n- 必须使用 Java 21 与 Maven。", null);

            // 4. 在首版范围节点通过跨节点检索找到课程约束
            var hits = searchService.search(ws.id(), "Java 21", 5);
            assertFalse(hits.isEmpty());

            // 5. 引用短文件、长文件与节点
            fileService.writeTextFile(ws.id(), "files/short.md", "短参考：单工程类路径构建。", null);
            fileService.writeTextFile(ws.id(), "files/long.md", "长规范文档。".repeat(700), null);
            refService.pinReference(scopeNode.id(), ReferenceTargetType.FILE, "files/short.md", "短参考");
            refService.pinReference(scopeNode.id(), ReferenceTargetType.NODE, constraintsNode.id(), "课程约束");
            ContextReference tempLong = new ContextReference(
                    "tmp-long", scopeNode.id(), ReferenceTargetType.FILE, "files/long.md", "长规范", ReferenceScope.TEMPORARY, Instant.now());

            CountDownLatch d2 = new CountDownLatch(1);
            chatService.sendMessage(ws.id(), scopeNode.id(), "总结首版边界", List.of(tempLong), detailListener(d2, sugRef));
            assertTrue(d2.await(2, TimeUnit.SECONDS));

            // 6. 历史改写建枝 + 归档过滤
            var rootUserMsg = msgRepo.findByNodeId(root.id()).getFirst();
            TopicNode altBranch = treeService.forkFromUserMessage(ws.id(), root.id(), rootUserMsg.id(), "备选方案", "探索轻量方案");
            treeService.archiveSubtree(ws.id(), altBranch.id());
            assertFalse(treeService.listActiveNodes(ws.id()).stream().anyMatch(n -> n.id().equals(altBranch.id())));

            // 7. 跨节点产出与认知保护
            fileService.writeTextFile(ws.id(), "files/architecture.md", "# 架构说明\n已完成。", null);
            assertThrows(SprigException.class,
                    () -> fileService.deleteTextFile(ws.id(), root.dirRelativePath() + "/cognition.md"));

            // 8. 检查请求与来源报告
            RequestInspection ins = chatService.getLastInspection(scopeNode.id());
            assertNotNull(ins);
            assertTrue(ins.sources().stream().anyMatch(s -> s.sourceKey().equals("file:files/short.md") && "FULL_INLINE".equals(s.loadMode())));
            assertTrue(ins.sources().stream().anyMatch(s -> s.sourceKey().equals("file:files/long.md") && "ENTRY_ONLY".equals(s.loadMode())));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DEEPSEEK_API_KEY", matches = ".+")
    void verifiesRealDeepSeekEndToEndToolAndCognitionUpdate() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("real-e2e.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        SqliteReferenceRepository refRepo = new SqliteReferenceRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("真实联调");
        TopicNode root = wsService.getOrEnsureRootNode(ws);
        WorkspaceFileService fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        WorkspaceSearchService searchService = new WorkspaceSearchService(db, nodeRepo, fileService);
        ContextAssemblyService assemblyService = new ContextAssemblyService(nodeRepo, refRepo, fileService);
        AgentToolRegistry registry = new AgentToolRegistry(fileService, searchService, nodeRepo, msgRepo);

        ModelClient realClient = new LangChain4jModelClient();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<RequestStatus> statusRef = new AtomicReference<>();

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, realClient, registry, assemblyService)) {
            chatService.sendMessage(ws.id(), root.id(),
                    "请调用 write_workspace_file 工具在 files/e2e_check.md 写入一行 \"OK\"，然后简短回复已完成。",
                    new ChatStreamListener() {
                        @Override
                        public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                        }

                        @Override
                        public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                            statusRef.set(status);
                            done.countDown();
                        }

                        @Override
                        public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                            done.countDown();
                        }
                    });

            assertTrue(done.await(45, TimeUnit.SECONDS));
            assertEquals(RequestStatus.COMPLETED, statusRef.get());
            assertTrue(fileService.readTextFile(ws.id(), "files/e2e_check.md").contains("OK"));
            assertNotNull(chatService.getLastInspection(root.id()));
            assertTrue(chatService.getLastInspection(root.id()).modelCalls() >= 2);
        }
    }

    private static ChatStreamListener detailListener(CountDownLatch done, AtomicReference<List<BranchSuggestion>> sugRef) {
        return new ChatStreamListener() {
            @Override
            public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
            }

            @Override
            public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                done.countDown();
            }

            @Override
            public void onTerminalDetails(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage, List<com.sprig.domain.ToolCallSummary> toolCalls, List<BranchSuggestion> branchSuggestions, ModelClient.ModelCallMetrics metrics) {
                sugRef.set(branchSuggestions);
                done.countDown();
            }

            @Override
            public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                done.countDown();
            }
        };
    }
}
