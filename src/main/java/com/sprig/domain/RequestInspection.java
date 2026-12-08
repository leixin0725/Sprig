package com.sprig.domain;

import java.util.List;

/**
 * 单次请求的轻量上下文与用量检查报告。
 */
public record RequestInspection(
        String requestId,
        String nodeId,
        int totalChars,
        int budgetChars,
        List<ContextSourceReport> sources,
        List<ToolCallSummary> toolCalls,
        int modelCalls,
        int inputTokens,
        int outputTokens,
        long latencyMs
) {
}
