package com.sprig.domain;

/**
 * 单次工具调用执行摘要，用于界面展示与请求检查。
 */
public record ToolCallSummary(
        String toolName,
        String argumentsPreview,
        String resultPreview,
        boolean success
) {
}
