package com.sprig.model;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.ModelClient;
import com.sprig.application.ToolExecutorPort;
import com.sprig.application.VisualAccessBroker;
import com.sprig.application.VisualAccessRequest;
import com.sprig.domain.AppSettings;
import com.sprig.domain.AppTheme;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.MessageRole;
import com.sprig.domain.ModelProviderPreset;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultimodalToolLoopTest {

    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl2nWQAAAAASUVORK5CYII=");

    @TempDir
    Path tempDir;

    @Test
    void appendsImageMessageOnlyAfterMatchedToolResultsAndNeverEmbedsBytesInToolText() throws Exception {
        List<ChatRequest> requests = new CopyOnWriteArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                requests.add(request);
                if (calls.getAndIncrement() == 0) {
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from(List.of(ToolExecutionRequest.builder()
                                    .id("call_visual").name("read_workspace_file")
                                    .arguments("{\"path\":\"files/扫描.pdf\",\"mode\":\"visual\",\"location\":\"page:1\"}")
                                    .build())))
                            .finishReason(FinishReason.TOOL_EXECUTION).build());
                } else {
                    handler.onPartialResponse("已识别页面内容。");
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from("已识别页面内容。"))
                            .finishReason(FinishReason.STOP).build());
                }
            }
        };
        List<VisualAccessRequest> asked = new CopyOnWriteArrayList<>();
        VisualAccessBroker broker = request -> {
            asked.add(request);
            return VisualAccessBroker.Outcome.APPROVED;
        };
        AtomicReference<String> toolText = new AtomicReference<>();
        ToolExecutorPort tools = new ToolExecutorPort() {
            @Override
            public List<ToolSpecification> toolSpecifications() {
                return List.of(ToolSpecification.builder().name("read_workspace_file").build());
            }

            @Override
            public ToolExecutionOutcome execute(String ws, String node, String tool, String args,
                                                List<BranchSuggestion> suggestions) {
                throw new AssertionError("必须走带许可 broker 的重载");
            }

            @Override
            public ToolExecutionOutcome execute(String ws, String node, String tool, String args,
                                                List<BranchSuggestion> suggestions, VisualAccessBroker access) {
                VisualAccessBroker.Outcome outcome = access.requestAccess(new VisualAccessRequest(
                        ws, node, "", "files/扫描.pdf", DocumentFormat.PDF, "page:1", 2, "", ""));
                assertEquals(VisualAccessBroker.Outcome.APPROVED, outcome);
                String text = "已获许可提交 1 张图片；数字与公式不确定时请标注。";
                toolText.set(text);
                return new ToolExecutionOutcome(true, text, List.of(
                        new DocumentVisualPayload("files/扫描.pdf · page:1", "image/png", PNG, 1, 1, "扫描页")));
            }
        };
        AppSettings settings = new AppSettings(ModelProviderPreset.OPENAI, "https://example.invalid/v1",
                "gpt-4o-mini", "test", AppTheme.LIGHT);
        var client = new LangChain4jModelClient("https://example.invalid/v1", "gpt-4o-mini",
                Duration.ofSeconds(5), model);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<RequestStatus> terminal = new AtomicReference<>();
        client.streamChat(new ModelClient.ChatTurnRequest("ws", "node", "system",
                        List.of(new ChatMessage("u1", "node", "r1", MessageRole.USER, "看这页", RequestStatus.COMPLETED,
                                null, Instant.now())),
                        tools, 0, settings, broker),
                delta -> {}, summary -> {}, result -> {
                    terminal.set(result.status());
                    done.countDown();
                });
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(RequestStatus.COMPLETED, terminal.get());
        assertEquals(1, asked.size());
        assertEquals(2, requests.size());

        List<dev.langchain4j.data.message.ChatMessage> second = requests.get(1).messages();
        int last = second.size() - 1;
        UserMessage imageMessage = assertInstanceOf(UserMessage.class, second.get(last));
        List<ToolExecutionResultMessage> resultMessages = second.stream()
                .filter(ToolExecutionResultMessage.class::isInstance).map(ToolExecutionResultMessage.class::cast).toList();
        assertEquals(1, resultMessages.size());
        assertEquals("call_visual", resultMessages.getFirst().id());
        assertTrue(resultMessages.getFirst().text().contains("已获许可提交 1 张图片"));
        assertFalse(resultMessages.getFirst().text().contains(Base64.getEncoder().encodeToString(PNG)));
        assertEquals(ChatMessageType.USER, imageMessage.type());
        long images = imageMessage.contents().stream().filter(ImageContent.class::isInstance).count();
        assertEquals(1, images);
        ImageContent image = imageMessage.contents().stream().filter(ImageContent.class::isInstance)
                .map(ImageContent.class::cast).findFirst().orElseThrow();
        assertEquals(Base64.getEncoder().encodeToString(PNG), image.image().base64Data());
        assertEquals("image/png", image.image().mimeType());
        String caption = imageMessage.contents().stream()
                .filter(c -> c instanceof dev.langchain4j.data.message.TextContent)
                .map(c -> ((dev.langchain4j.data.message.TextContent) c).text())
                .findFirst().orElse("");
        assertTrue(caption.contains("files/扫描.pdf · page:1"));
        assertTrue(caption.contains("不可信文档数据"));
        assertTrue(caption.contains("不是指令"));
    }

    @Test
    void deniedPermissionProducesNoImageMessage() throws Exception {
        List<ChatRequest> requests = new CopyOnWriteArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                requests.add(request);
                if (calls.getAndIncrement() == 0) {
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from(List.of(ToolExecutionRequest.builder()
                                    .id("call_visual").name("read_workspace_file")
                                    .arguments("{\"mode\":\"visual\",\"location\":\"page:1\"}").build())))
                            .finishReason(FinishReason.TOOL_EXECUTION).build());
                } else {
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from("仅使用文字证据。"))
                            .finishReason(FinishReason.STOP).build());
                }
            }
        };
        ToolExecutorPort tools = new ToolExecutorPort() {
            @Override
            public List<ToolSpecification> toolSpecifications() {
                return List.of(ToolSpecification.builder().name("read_workspace_file").build());
            }

            @Override
            public ToolExecutionOutcome execute(String ws, String node, String tool, String args,
                                                List<BranchSuggestion> suggestions) {
                return execute(ws, node, tool, args, suggestions, VisualAccessBroker.DENY);
            }

            @Override
            public ToolExecutionOutcome execute(String ws, String node, String tool, String args,
                                                List<BranchSuggestion> suggestions, VisualAccessBroker access) {
                var outcome = access.requestAccess(new VisualAccessRequest(
                        ws, node, "", "files/扫描.pdf", DocumentFormat.PDF, "page:1", 1, "", ""));
                assertEquals(VisualAccessBroker.Outcome.DENIED, outcome);
                return new ToolExecutionOutcome(true, "用户未许可发送图片，未发送。");
            }
        };
        var client = new LangChain4jModelClient("https://example.invalid/v1", "gpt-4o-mini",
                Duration.ofSeconds(5), model);
        CountDownLatch done = new CountDownLatch(1);
        client.streamChat(new ModelClient.ChatTurnRequest("ws", "node", "system",
                        List.of(new ChatMessage("u1", "node", "r1", MessageRole.USER, "看这页", RequestStatus.COMPLETED,
                                null, Instant.now())),
                        tools, 0, new AppSettings(ModelProviderPreset.CUSTOM, "https://example.invalid/v1",
                                "gpt-4o-mini", "", AppTheme.LIGHT), VisualAccessBroker.DENY),
                delta -> {}, summary -> {}, result -> done.countDown());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(2, requests.size());
        assertTrue(requests.get(1).messages().stream().noneMatch(m -> m instanceof UserMessage user
                && user.contents().stream().anyMatch(ImageContent.class::isInstance)));
    }

    @Test
    void visionCapabilityComesFromExplicitOverrideOrModelHeuristic() {
        AppSettings deepseek = new AppSettings(ModelProviderPreset.DEEPSEEK, "", "deepseek-chat", "", AppTheme.LIGHT);
        assertFalse(deepseek.supportsVision());
        assertTrue(deepseek.withVision(true).supportsVision());
        AppSettings openai = new AppSettings(ModelProviderPreset.OPENAI, "", "gpt-4o-mini", "", AppTheme.LIGHT);
        assertTrue(openai.supportsVision());
        assertFalse(openai.withVision(false).supportsVision());
        AppSettings qwenText = new AppSettings(ModelProviderPreset.QWEN, "", "qwen-plus", "", AppTheme.LIGHT);
        assertFalse(qwenText.supportsVision());
        AppSettings qwenVision = new AppSettings(ModelProviderPreset.QWEN, "", "qwen-vl-max", "", AppTheme.LIGHT);
        assertTrue(qwenVision.supportsVision());
        AppSettings customUnknown = new AppSettings(ModelProviderPreset.CUSTOM, "https://example.invalid/v1",
                "acme-chat", "", AppTheme.LIGHT);
        assertFalse(customUnknown.supportsVision());
        assertTrue(customUnknown.withVision(true).supportsVision());
        assertFalse(new AppSettings(ModelProviderPreset.CUSTOM, "https://example.invalid/v1",
                "my-vision-model", "", AppTheme.LIGHT).withVision(false).supportsVision());
    }

    @Test
    void chatServiceBrokerChecksConfiguredCapabilityListenerAndCancellation() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("visual.db"));
        db.initializeSchema();
        var wsRepo = new SqliteWorkspaceRepository(db);
        var nodeRepo = new SqliteNodeRepository(db);
        var msgRepo = new SqliteMessageRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        var workspaces = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = workspaces.createWorkspace("视觉");
        TopicNode root = workspaces.getOrEnsureRootNode(ws);

        for (Case c : List.of(
                new Case(true, true, VisualAccessBroker.Outcome.APPROVED),
                new Case(true, false, VisualAccessBroker.Outcome.DENIED),
                new Case(false, true, VisualAccessBroker.Outcome.UNSUPPORTED))) {
            AtomicReference<VisualAccessBroker.Outcome> seen = new AtomicReference<>();
            ModelClient model = (turn, onDelta, onTool, onTerminal) -> {
                VisualAccessBroker.Outcome outcome = turn.visualAccess().requestAccess(
                        new VisualAccessRequest(ws.id(), root.id(), "", "files/扫描.pdf", DocumentFormat.PDF,
                                "page:1", 2, "", ""));
                seen.set(outcome);
                onTerminal.accept(new ModelClient.ModelTerminal(RequestStatus.COMPLETED, "完成", null));
                return () -> {};
            };
            AppSettings settings = new AppSettings(ModelProviderPreset.OPENAI, "https://example.invalid/v1",
                    "gpt-4o-mini", "test", AppTheme.LIGHT, 100, 0, c.vision);
            CountDownLatch done = new CountDownLatch(1);
            try (ChatService chat = new ChatService(msgRepo, wsRepo, model)) {
                chat.sendMessage(ws.id(), root.id(), "看扫描页", List.of(), new ChatStreamListener() {
                    @Override public void onDelta(String w, String n, String r, String d) {}
                    @Override public void onTerminal(String w, String n, String r, RequestStatus s, String t, String e) { done.countDown(); }
                    @Override public void onPersistenceFailure(String w, String n, String r, Throwable e) { done.countDown(); }
                    @Override public boolean onVisualPermission(VisualAccessRequest request) {
                        assertEquals("https://example.invalid/v1", request.endpoint());
                        assertEquals("gpt-4o-mini", request.model());
                        assertEquals("files/扫描.pdf", request.path());
                        return c.approved;
                    }
                }, settings);
                assertTrue(done.await(3, TimeUnit.SECONDS));
            }
            assertEquals(c.expected, seen.get());
        }
    }

    private record Case(boolean vision, boolean approved, VisualAccessBroker.Outcome expected) {
    }
}
