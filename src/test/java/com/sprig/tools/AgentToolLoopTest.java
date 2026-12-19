package com.sprig.tools;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.ModelClient;
import com.sprig.application.TopicTreeService;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.AppSettings;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.model.LangChain4jModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import com.sprig.persistence.SqliteUsageRepository;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentToolLoopTest {

    @TempDir
    Path tempDir;

    @Test
    void executesToolBatchPairsByIdAndEmitsStructuredBranchSuggestion() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("tools.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("工具循环");
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        WorkspaceFileService fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        WorkspaceSearchService searchService = new WorkspaceSearchService(db, nodeRepo, fileService);
        AgentToolRegistry registry = new AgentToolRegistry(fileService, searchService, nodeRepo, msgRepo);

        AtomicInteger callIndex = new AtomicInteger(0);
        StreamingChatModel fakeToolLoopModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                int idx = callIndex.getAndIncrement();
                if (idx == 0) {
                    ToolExecutionRequest writeReq = ToolExecutionRequest.builder()
                            .id("call_write")
                            .name("write_workspace_file")
                            .arguments("{\"path\":\"files/plan.md\",\"content\":\"# 课程计划\\n按阶段交付。\"}")
                            .build();
                    ToolExecutionRequest suggestReq = ToolExecutionRequest.builder()
                            .id("call_suggest")
                            .name("propose_branch")
                            .arguments("{\"title\":\"工程打包方案\",\"intent\":\"验证 jpackage\",\"reason\":\"涉及独立构建细节\"}")
                            .build();
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from(List.of(writeReq, suggestReq)))
                            .tokenUsage(OpenAiTokenUsage.builder().inputTokenCount(100).outputTokenCount(20)
                                    .inputTokensDetails(OpenAiTokenUsage.InputTokensDetails.builder()
                                            .cachedTokens(80).build()).build())
                            .finishReason(FinishReason.TOOL_EXECUTION)
                            .build());
                } else {
                    // 验证上一轮两个工具结果均已按 ID 回传
                    List<ToolExecutionResultMessage> toolResults = request.messages().stream()
                            .filter(ToolExecutionResultMessage.class::isInstance)
                            .map(ToolExecutionResultMessage.class::cast)
                            .toList();
                    assertEquals(2, toolResults.size());
                    assertEquals("call_write", toolResults.get(0).id());
                    assertEquals("call_suggest", toolResults.get(1).id());

                    handler.onPartialResponse("已完成文件写入并提出分支建议。");
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from("已完成文件写入并提出分支建议。"))
                            .tokenUsage(new dev.langchain4j.model.output.TokenUsage(300, 50))
                            .finishReason(FinishReason.STOP)
                            .build());
                }
            }
        };

        ModelClient client = new LangChain4jModelClient("http://localhost", "fake", Duration.ofSeconds(5), fakeToolLoopModel);
        CountDownLatch done = new CountDownLatch(1);
        List<ToolCallSummary> observedTools = new CopyOnWriteArrayList<>();
        AtomicReference<List<BranchSuggestion>> observedSuggestions = new AtomicReference<>(List.of());
        AtomicReference<RequestStatus> finalStatus = new AtomicReference<>();

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, client, registry, null,
                new SqliteUsageRepository(db))) {
            TopicTreeService treeService = new TopicTreeService(wsRepo, nodeRepo, msgRepo, storage, chatService);

            chatService.sendMessage(ws.id(), root.id(), "帮我写计划并建议分支", new ChatStreamListener() {
                @Override
                public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                }

                @Override
                public void onToolCall(String workspaceId, String nodeId, String requestId, ToolCallSummary summary) {
                    observedTools.add(summary);
                }

                @Override
                public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                }

                @Override
                public void onTerminalDetails(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage, List<ToolCallSummary> toolCalls, List<BranchSuggestion> branchSuggestions, ModelClient.ModelCallMetrics metrics) {
                    observedSuggestions.set(branchSuggestions);
                    finalStatus.set(status);
                    done.countDown();
                }

                @Override
                public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                    done.countDown();
                }
            });

            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(RequestStatus.COMPLETED, finalStatus.get());
            assertEquals(2, observedTools.size());
            var usage = chatService.usage(ws.id(), root.id());
            assertEquals(2, usage.node().calls());
            assertEquals(2, usage.node().tools());
            assertEquals(400L, usage.node().input());
            assertEquals(70L, usage.workspace().output());
            assertEquals(80L, usage.node().cached());
            assertEquals(100L, usage.node().cacheEligibleInput());
            assertEquals(300, usage.last().input());
            assertTrue(usage.last().toolChars() > 0);
            assertTrue(fileService.readTextFile(ws.id(), "files/plan.md").contains("课程计划"));

            // 分支建议未确认前，树保持只有根节点
            assertEquals(1, treeService.listAllNodes(ws.id()).size());
            assertEquals(1, observedSuggestions.get().size());
            BranchSuggestion suggestion = observedSuggestions.get().getFirst();
            assertEquals("工程打包方案", suggestion.title());
            var events = chatService.events(root.id());
            assertEquals(3, events.size());
            assertEquals("write_workspace_file", events.getFirst().toolName());
            assertEquals("propose_branch", events.get(1).toolName());
            assertEquals(suggestion, events.getLast().suggestion());
            assertEquals(0, events.getLast().textOffset());

            // 用户确认后只建一个子节点
            treeService.createChildNode(ws.id(), root.id(), suggestion.title());
            assertEquals(2, treeService.listAllNodes(ws.id()).size());
        }
    }

    @Test
    void stopsWhenToolRoundLimitExceeded() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("limit.db"));
        db.initializeSchema();
        SqliteWorkspaceRepository wsRepo = new SqliteWorkspaceRepository(db);
        SqliteNodeRepository nodeRepo = new SqliteNodeRepository(db);
        SqliteMessageRepository msgRepo = new SqliteMessageRepository(db);
        NioWorkspaceStorage storage = new NioWorkspaceStorage(tempDir);

        WorkspaceService wsService = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = wsService.createWorkspace("上限测试");
        TopicNode root = wsService.getOrEnsureRootNode(ws);

        WorkspaceFileService fileService = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        WorkspaceSearchService searchService = new WorkspaceSearchService(db, nodeRepo, fileService);
        AgentToolRegistry registry = new AgentToolRegistry(fileService, searchService, nodeRepo, msgRepo);

        AtomicInteger rounds = new AtomicInteger();
        AtomicReference<String> reason = new AtomicReference<>();
        StreamingChatModel infiniteToolModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                rounds.incrementAndGet();
                ToolExecutionRequest req = ToolExecutionRequest.builder()
                        .id("call_loop")
                        .name("list_workspace_files")
                        .arguments("{}")
                        .build();
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from(List.of(req)))
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .build());
            }
        };

        AppSettings defaults = AppSettings.defaults();
        ModelClient client = new LangChain4jModelClient(() -> new AppSettings(defaults.provider(), "", "", "",
                defaults.theme(), 100, 0, null, 8), Duration.ofSeconds(5), infiniteToolModel);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<RequestStatus> finalStatus = new AtomicReference<>();

        try (ChatService chatService = new ChatService(msgRepo, wsRepo, client, registry)) {
            chatService.sendMessage(ws.id(), root.id(), "一直查文件", new ChatStreamListener() {
                @Override
                public void onDelta(String workspaceId, String nodeId, String requestId, String delta) {
                }

                @Override
                public void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage) {
                    reason.set(errorMessage);
                    finalStatus.set(status);
                    done.countDown();
                }

                @Override
                public void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error) {
                    done.countDown();
                }
            });

            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(RequestStatus.TRUNCATED, finalStatus.get());
            assertEquals(8, rounds.get());
            assertTrue(reason.get().contains("8 轮"));
        }
    }
}
