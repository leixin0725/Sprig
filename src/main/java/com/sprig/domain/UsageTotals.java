package com.sprig.domain;

/** 命中率的分母只包含提供缓存明细的输入。 */
public record UsageTotals(
        long calls, long tools, Long input, Long output, Long cached, long cacheEligibleInput, long latencyMs) {
}
