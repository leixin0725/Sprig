package com.sprig.model;

import com.sprig.domain.AppSettings;
import com.sprig.domain.CallUsage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.TokenUsage;

import java.util.concurrent.TimeUnit;

/** 供应商只上报输入总量，按本次请求各部分的文本长度分摊展示权重。 */
final class CallMeter {
    private final String model;
    private final int capacity, round, system, definitions, messages, references;
    private final long started;
    private int tools;
    private Integer input, output, cached;

    CallMeter(AppSettings settings, ChatRequest request, int referenceChars, int round) {
        model = settings.effectiveModelId();
        capacity = settings.contextWindowTokens();
        this.round = round;
        int prompt = ((SystemMessage) request.messages().getFirst()).text().length();
        references = Math.min(referenceChars, prompt);
        system = prompt - references;
        var specs = request.toolSpecifications();
        definitions = specs == null ? 0 : specs.stream().mapToInt(spec -> spec.toString().length()).sum();
        messages = request.messages().stream().skip(1).mapToInt(message -> message.toString().length()).sum();
        started = System.nanoTime();
    }

    void complete(TokenUsage usage) {
        if (usage == null) return;
        input = usage.inputTokenCount();
        output = usage.outputTokenCount();
        if (usage instanceof OpenAiTokenUsage details && details.inputTokensDetails() != null) {
            Integer hits = details.inputTokensDetails().cachedTokens();
            if (hits != null && input != null && hits >= 0 && hits <= input) cached = hits;
        }
    }

    void toolExecuted() {
        tools++;
    }

    CallUsage snapshot() {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        return new CallUsage(round, model, capacity, input, output, cached, elapsed, tools,
                system, definitions, messages, references);
    }
}
