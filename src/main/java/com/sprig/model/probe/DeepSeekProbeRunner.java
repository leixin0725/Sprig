package com.sprig.model.probe;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 阶段 00 DeepSeek 真实协议探针：仅在环境变量 DEEPSEEK_API_KEY 就绪时运行。
 */
public final class DeepSeekProbeRunner {

    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    public static final String DEFAULT_MODEL_ID = "deepseek-chat";

    private DeepSeekProbeRunner() {
    }

    public static StreamingChatModel createModelFromEnv() {
        String apiKey = System.getenv("DEEPSEEK_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("DEEPSEEK_API_KEY environment variable is not set");
        }
        return OpenAiStreamingChatModel.builder()
                .baseUrl(DEFAULT_BASE_URL)
                .apiKey(apiKey.trim())
                .modelName(DEFAULT_MODEL_ID)
                .timeout(Duration.ofSeconds(30))
                .customParameters(Map.of("thinking", Map.of("type", "disabled")))
                .build();
    }

    public static ChatRequest buildToolProbeRequest(String prompt) {
        ToolSpecification echoTool = ToolSpecification.builder()
                .name("echo_note")
                .description("Echo a short note back to verify tool call id and arguments assembly.")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("note", "Short UTF-8 note text")
                        .required("note")
                        .build())
                .build();
        return ChatRequest.builder()
                .messages(List.of(UserMessage.from(prompt)))
                .toolSpecifications(List.of(echoTool))
                .build();
    }
}
