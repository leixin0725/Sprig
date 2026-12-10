package com.sprig.domain;

/**
 * 正文仍由助手消息保存。事件仅保存插入位置（UTF-16 偏移）、实际调用摘要或提议及处理结果。
 */
public record ChatEvent(
        String messageId,
        int sequence,
        int textOffset,
        String toolName,
        ToolCallSummary summary,
        BranchSuggestion suggestion,
        String decision
) {
}
