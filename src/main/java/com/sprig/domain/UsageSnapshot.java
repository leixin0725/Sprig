package com.sprig.domain;

/** 节点、工作区、最近一轮汇总和最近有输入用量的调用。 */
public record UsageSnapshot(
        UsageTotals node, UsageTotals workspace, UsageTotals turn, CallUsage last) {
}
