package com.sprig.domain;

/** 一次模型调用的用量与上下文权重，未上报的计数保留为空。 */
public record CallUsage(
        int round, String model, int capacity, Integer input, Integer output, Integer cached,
        long latencyMs, int tools, int systemChars, int toolChars, int messageChars, int referenceChars) {
}
