package com.sprig.domain;

/**
 * 单个上下文来源的加载报告，用于去重核查与未充分读取提示。
 */
public record ContextSourceReport(
        String label,
        String sourceKey,
        String loadMode,
        int charsUsed,
        String note
) {
}
