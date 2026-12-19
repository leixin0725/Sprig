package com.sprig.model;

import com.sprig.application.ModelClient;
import com.sprig.application.ToolExecutorPort;
import com.sprig.domain.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 工具调用跨轮执行期间，同一请求的模型和计量口径必须保持一致。 */
class ModelSnapshotTest {
    @Test
    void keepsSubmissionSettingsThroughToolRoundEvenWhenSupplierHasChanged() throws Exception {
        StreamingChatModel model = new StreamingChatModel() {
            private int calls;

            @Override public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                if (++calls == 1) {
                    var tool = ToolExecutionRequest.builder().id("call").name("echo").arguments("{}").build();
                    handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(List.of(tool)))
                            .finishReason(FinishReason.TOOL_EXECUTION).build());
                } else {
                    handler.onPartialResponse("完成");
                    handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("完成"))
                            .finishReason(FinishReason.STOP).build());
                }
            }
        };
        ToolExecutorPort tools = new ToolExecutorPort() {
            @Override public List<ToolSpecification> toolSpecifications() { return List.of(); }

            @Override public ToolExecutionOutcome execute(String workspaceId, String nodeId, String toolName,
                                                          String arguments, List<BranchSuggestion> suggestions) {
                return new ToolExecutionOutcome(true, "ok");
            }
        };
        AppSettings settings = new AppSettings(ModelProviderPreset.CUSTOM, "https://a.invalid", "model-a", "",
                AppTheme.LIGHT, 100, 12345);
        var client = new LangChain4jModelClient(AppSettings::defaults, Duration.ofSeconds(2), model);
        var message = new ChatMessage("id", "node", "request", MessageRole.USER, "问题",
                RequestStatus.COMPLETED, null, Instant.now());
        var request = new ModelClient.ChatTurnRequest("workspace", "node", "system", List.of(message), tools, 0, settings);
        List<String> calls = new ArrayList<>();
        var terminal = new CompletableFuture<ModelClient.ModelTerminal>();
        client.streamChat(request, ignored -> {}, new ModelClient.ToolListener() {
            @Override public void accept(ToolCallSummary tool) {}
            @Override public void usage(CallUsage call) { calls.add(call.model() + "/" + call.capacity()); }
        }, terminal::complete);
        assertEquals(RequestStatus.COMPLETED, terminal.get(3, TimeUnit.SECONDS).status());
        assertEquals(List.of("model-a/12345", "model-a/12345", "model-a/12345"), calls);
    }
}
