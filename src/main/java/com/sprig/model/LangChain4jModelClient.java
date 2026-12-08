package com.sprig.model;

import com.sprig.application.ModelClient;
import com.sprig.application.ToolExecutorPort;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 基于 LangChain4j OpenAI 兼容协议的模型流式客户端，支持受限多轮工具调用。
 */
public final class LangChain4jModelClient implements ModelClient {

    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    public static final String DEFAULT_MODEL_ID = "deepseek-chat";
    public static final int MAX_TOOL_ROUNDS = 6;
    public static final Duration MAX_TURN_DURATION = Duration.ofSeconds(90);

    private final String baseUrl;
    private final String modelId;
    private final Duration timeout;
    private final StreamingChatModel explicitModel;

    public LangChain4jModelClient() {
        this(DEFAULT_BASE_URL, DEFAULT_MODEL_ID, Duration.ofSeconds(60), null);
    }

    public LangChain4jModelClient(String baseUrl, String modelId, Duration timeout, StreamingChatModel explicitModel) {
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl must not be null");
        this.modelId = Objects.requireNonNull(modelId, "modelId must not be null");
        this.timeout = Objects.requireNonNull(timeout, "timeout must not be null");
        this.explicitModel = explicitModel;
    }

    @Override
    public ModelExecution streamChat(
            ChatTurnRequest turnRequest,
            Consumer<String> onDelta,
            Consumer<ToolCallSummary> onToolCall,
            Consumer<ModelTerminal> onTerminal) {
        StreamingChatModel model;
        try {
            model = explicitModel != null ? explicitModel : createModelFromEnv();
        } catch (RuntimeException ex) {
            onTerminal.accept(new ModelTerminal(RequestStatus.FAILED, "", ex.getMessage()));
            return () -> {
            };
        }

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<StreamingHandle> activeHandle = new AtomicReference<>();

        Thread loopThread = new Thread(() -> runToolLoop(
                model, turnRequest, cancelled, activeHandle, onDelta, onToolCall, onTerminal),
                "sprig-model-loop");
        loopThread.setDaemon(true);
        loopThread.start();

        return () -> {
            cancelled.set(true);
            StreamingHandle handle = activeHandle.get();
            if (handle != null) {
                handle.cancel();
            }
            loopThread.interrupt();
        };
    }

    private void runToolLoop(
            StreamingChatModel model,
            ChatTurnRequest turnRequest,
            AtomicBoolean cancelled,
            AtomicReference<StreamingHandle> activeHandle,
            Consumer<String> onDelta,
            Consumer<ToolCallSummary> onToolCall,
            Consumer<ModelTerminal> onTerminal) {
        long startNanos = System.nanoTime();
        long deadlineMillis = System.currentTimeMillis() + MAX_TURN_DURATION.toMillis();

        List<dev.langchain4j.data.message.ChatMessage> sdkMessages = buildInitialMessages(turnRequest);
        List<ToolCallSummary> executedTools = new ArrayList<>();
        List<BranchSuggestion> branchSuggestions = new ArrayList<>();
        StringBuilder fullAnswer = new StringBuilder();
        int modelCalls = 0;
        int inputTokens = 0;
        int outputTokens = 0;

        for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
            if (cancelled.get()) {
                return;
            }
            long remainingMs = deadlineMillis - System.currentTimeMillis();
            if (remainingMs <= 0) {
                onTerminal.accept(new ModelTerminal(
                        RequestStatus.FAILED,
                        fullAnswer.toString(),
                        "工具调用总耗时超过上限（90 秒）",
                        List.copyOf(executedTools),
                        List.copyOf(branchSuggestions),
                        metrics(modelCalls, inputTokens, outputTokens, startNanos)));
                return;
            }

            ChatRequest.Builder reqBuilder = ChatRequest.builder().messages(sdkMessages);
            if (turnRequest.toolExecutor() != null && !turnRequest.toolExecutor().toolSpecifications().isEmpty()) {
                reqBuilder.toolSpecifications(turnRequest.toolExecutor().toolSpecifications());
            }

            modelCalls++;
            RoundOutcome outcome = executeSingleModelCall(
                    model, reqBuilder.build(), remainingMs, cancelled, activeHandle, onDelta);

            if (cancelled.get()) {
                return;
            }
            if (outcome.tokenUsage != null) {
                if (outcome.tokenUsage.inputTokenCount() != null) {
                    inputTokens += outcome.tokenUsage.inputTokenCount();
                }
                if (outcome.tokenUsage.outputTokenCount() != null) {
                    outputTokens += outcome.tokenUsage.outputTokenCount();
                }
            }
            if (!outcome.text.isEmpty()) {
                if (!fullAnswer.isEmpty()) {
                    fullAnswer.append("\n\n");
                }
                fullAnswer.append(outcome.text);
            }
            if (outcome.error != null) {
                onTerminal.accept(new ModelTerminal(
                        RequestStatus.FAILED,
                        fullAnswer.toString(),
                        outcome.error,
                        List.copyOf(executedTools),
                        List.copyOf(branchSuggestions),
                        metrics(modelCalls, inputTokens, outputTokens, startNanos)));
                return;
            }

            FinishReason reason = outcome.finishReason;
            if (reason == FinishReason.TOOL_EXECUTION && outcome.aiMessage != null && outcome.aiMessage.hasToolExecutionRequests()) {
                if (turnRequest.toolExecutor() == null) {
                    onTerminal.accept(new ModelTerminal(
                            RequestStatus.FAILED,
                            fullAnswer.toString(),
                            "模型请求调用工具，但当前会话未配置工具执行器",
                            List.copyOf(executedTools),
                            List.copyOf(branchSuggestions),
                            metrics(modelCalls, inputTokens, outputTokens, startNanos)));
                    return;
                }
                sdkMessages.add(outcome.aiMessage);
                for (ToolExecutionRequest req : outcome.aiMessage.toolExecutionRequests()) {
                    if (cancelled.get()) {
                        return;
                    }
                    var toolResult = turnRequest.toolExecutor().execute(
                            turnRequest.workspaceId(),
                            turnRequest.nodeId(),
                            req.name(),
                            req.arguments(),
                            branchSuggestions);
                    ToolCallSummary summary = new ToolCallSummary(
                            req.name(),
                            preview(req.arguments(), 120),
                            preview(toolResult.resultText(), 160),
                            toolResult.success());
                    executedTools.add(summary);
                    if (onToolCall != null) {
                        onToolCall.accept(summary);
                    }
                    sdkMessages.add(ToolExecutionResultMessage.from(req, toolResult.resultText()));
                }
                continue;
            }

            if (reason == FinishReason.STOP) {
                onTerminal.accept(new ModelTerminal(
                        RequestStatus.COMPLETED,
                        fullAnswer.toString(),
                        null,
                        List.copyOf(executedTools),
                        List.copyOf(branchSuggestions),
                        metrics(modelCalls, inputTokens, outputTokens, startNanos)));
                return;
            }
            if (reason == FinishReason.LENGTH) {
                onTerminal.accept(new ModelTerminal(
                        RequestStatus.TRUNCATED,
                        fullAnswer.toString(),
                        "输出达到模型长度上限（TRUNCATED）",
                        List.copyOf(executedTools),
                        List.copyOf(branchSuggestions),
                        metrics(modelCalls, inputTokens, outputTokens, startNanos)));
                return;
            }
            onTerminal.accept(new ModelTerminal(
                    RequestStatus.FAILED,
                    fullAnswer.toString(),
                    "模型返回未确认终态: " + reason,
                    List.copyOf(executedTools),
                    List.copyOf(branchSuggestions),
                    metrics(modelCalls, inputTokens, outputTokens, startNanos)));
            return;
        }

        onTerminal.accept(new ModelTerminal(
                RequestStatus.TRUNCATED,
                fullAnswer.toString(),
                "达到单轮工具调用上限（" + MAX_TOOL_ROUNDS + " 轮），请继续提问或精简任务",
                List.copyOf(executedTools),
                List.copyOf(branchSuggestions),
                metrics(modelCalls, inputTokens, outputTokens, startNanos)));
    }

    private RoundOutcome executeSingleModelCall(
            StreamingChatModel model,
            ChatRequest request,
            long timeoutMs,
            AtomicBoolean cancelled,
            AtomicReference<StreamingHandle> activeHandle,
            Consumer<String> onDelta) {
        CompletableFuture<RoundOutcome> future = new CompletableFuture<>();
        StringBuilder roundBuffer = new StringBuilder();
        activeHandle.set(null);

        model.chat(request, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
                if (context != null) {
                    bindHandle(context.streamingHandle(), activeHandle, cancelled);
                }
                if (cancelled.get() || future.isDone()) {
                    return;
                }
                String text = partialResponse.text();
                if (text != null && !text.isEmpty()) {
                    roundBuffer.append(text);
                    onDelta.accept(text);
                }
            }

            @Override
            public void onPartialResponse(String partialResponse) {
                if (cancelled.get() || future.isDone() || partialResponse == null || partialResponse.isEmpty()) {
                    return;
                }
                roundBuffer.append(partialResponse);
                onDelta.accept(partialResponse);
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                if (cancelled.get() || future.isDone()) {
                    return;
                }
                AiMessage ai = completeResponse.aiMessage();
                String text = ai != null && ai.text() != null ? ai.text() : roundBuffer.toString();
                future.complete(new RoundOutcome(
                        ai,
                        text,
                        completeResponse.finishReason(),
                        completeResponse.tokenUsage(),
                        null));
            }

            @Override
            public void onError(Throwable error) {
                if (cancelled.get() || future.isDone()) {
                    return;
                }
                future.complete(new RoundOutcome(
                        null,
                        roundBuffer.toString(),
                        null,
                        null,
                        error != null ? error.getMessage() : "模型流式调用失败"));
            }
        });

        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            StreamingHandle handle = activeHandle.get();
            if (handle != null) {
                handle.cancel();
            }
            return new RoundOutcome(null, roundBuffer.toString(), null, null, "模型请求超时");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new RoundOutcome(null, roundBuffer.toString(), null, null, "请求被中断");
        } catch (Exception ex) {
            return new RoundOutcome(null, roundBuffer.toString(), null, null, ex.getMessage());
        }
    }

    private static List<dev.langchain4j.data.message.ChatMessage> buildInitialMessages(ChatTurnRequest turnRequest) {
        List<dev.langchain4j.data.message.ChatMessage> sdkMessages = new ArrayList<>();
        String systemPrompt = (turnRequest.systemPrompt() == null || turnRequest.systemPrompt().isBlank())
                ? "你是 Sprig 工作台中的中文思考与协作助手。必要时可使用工具检索工作区资料、读写文件或维护当前节点认知。"
                : turnRequest.systemPrompt();
        sdkMessages.add(SystemMessage.from(systemPrompt));
        for (ChatMessage msg : turnRequest.history()) {
            if (msg.role() == MessageRole.USER) {
                sdkMessages.add(UserMessage.from(msg.content()));
            } else if (msg.role() == MessageRole.ASSISTANT && !msg.content().isBlank()) {
                sdkMessages.add(AiMessage.from(msg.content()));
            }
        }
        return sdkMessages;
    }

    private StreamingChatModel createModelFromEnv() {
        String apiKey = System.getenv("DEEPSEEK_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("未检测到环境变量 DEEPSEEK_API_KEY，请配置后重试（或使用预览入口进行离线体验）");
        }
        return OpenAiStreamingChatModel.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey.trim())
                .modelName(modelId)
                .timeout(timeout)
                .customParameters(Map.of("thinking", Map.of("type", "disabled")))
                .build();
    }

    private static void bindHandle(
            StreamingHandle handle,
            AtomicReference<StreamingHandle> handleRef,
            AtomicBoolean cancelled) {
        if (handle != null && handleRef.compareAndSet(null, handle) && cancelled.get()) {
            handle.cancel();
        }
    }

    private static ModelCallMetrics metrics(int calls, int inTok, int outTok, long startNanos) {
        long latencyMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        return new ModelCallMetrics(calls, inTok, outTok, latencyMs);
    }

    private static String preview(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\n', ' ').trim();
        return flat.length() <= maxLen ? flat : flat.substring(0, maxLen) + "...";
    }

    private record RoundOutcome(
            AiMessage aiMessage,
            String text,
            FinishReason finishReason,
            TokenUsage tokenUsage,
            String error
    ) {
    }
}
