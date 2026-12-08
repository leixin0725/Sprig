package com.sprig.model;

import com.sprig.application.ModelClient;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 基于 LangChain4j OpenAI 兼容协议的模型流式客户端（默认对接 DeepSeek 并关闭思考模式）。
 */
public final class LangChain4jModelClient implements ModelClient {

    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    public static final String DEFAULT_MODEL_ID = "deepseek-chat";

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
            List<ChatMessage> history,
            Consumer<String> onDelta,
            Consumer<ModelTerminal> onTerminal) {
        StreamingChatModel model;
        try {
            model = explicitModel != null ? explicitModel : createModelFromEnv();
        } catch (RuntimeException ex) {
            onTerminal.accept(new ModelTerminal(RequestStatus.FAILED, "", ex.getMessage()));
            return () -> {
            };
        }

        List<dev.langchain4j.data.message.ChatMessage> sdkMessages = new ArrayList<>();
        sdkMessages.add(SystemMessage.from("你是 Sprig 工作台中的中文思考与协作助手。请直接、准确地回答用户问题。"));
        for (ChatMessage msg : history) {
            if (msg.role() == MessageRole.USER) {
                sdkMessages.add(UserMessage.from(msg.content()));
            } else if (msg.role() == MessageRole.ASSISTANT && !msg.content().isBlank()) {
                sdkMessages.add(AiMessage.from(msg.content()));
            }
        }

        ChatRequest request = ChatRequest.builder().messages(sdkMessages).build();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<StreamingHandle> handleRef = new AtomicReference<>();
        StringBuilder buffer = new StringBuilder();

        model.chat(request, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
                if (context != null) {
                    bindHandle(context.streamingHandle(), handleRef, cancelled);
                }
                if (cancelled.get()) {
                    return;
                }
                String text = partialResponse.text();
                if (text != null && !text.isEmpty()) {
                    buffer.append(text);
                    onDelta.accept(text);
                }
            }

            @Override
            public void onPartialResponse(String partialResponse) {
                if (cancelled.get() || partialResponse == null || partialResponse.isEmpty()) {
                    return;
                }
                buffer.append(partialResponse);
                onDelta.accept(partialResponse);
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                if (cancelled.get()) {
                    return;
                }
                FinishReason reason = completeResponse.finishReason();
                String finalText = completeResponse.aiMessage() != null && completeResponse.aiMessage().text() != null
                        ? completeResponse.aiMessage().text()
                        : buffer.toString();
                if (reason == FinishReason.STOP) {
                    onTerminal.accept(new ModelTerminal(RequestStatus.COMPLETED, finalText, null));
                } else if (reason == FinishReason.LENGTH) {
                    onTerminal.accept(new ModelTerminal(RequestStatus.TRUNCATED, finalText, "输出达到模型长度上限（TRUNCATED）"));
                } else {
                    onTerminal.accept(new ModelTerminal(RequestStatus.FAILED, finalText, "模型返回未确认终态: " + reason));
                }
            }

            @Override
            public void onError(Throwable error) {
                if (cancelled.get()) {
                    return;
                }
                onTerminal.accept(new ModelTerminal(
                        RequestStatus.FAILED,
                        buffer.toString(),
                        error != null ? error.getMessage() : "模型流式调用失败"));
            }
        });

        return () -> {
            cancelled.set(true);
            StreamingHandle handle = handleRef.get();
            if (handle != null) {
                handle.cancel();
            }
        };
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
}
