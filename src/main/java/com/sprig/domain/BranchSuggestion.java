package com.sprig.domain;

/**
 * Agent 提出的结构化分支建议，仅在用户确认后才创建真实话题节点。
 */
public record BranchSuggestion(
        String id,
        String workspaceId,
        String parentNodeId,
        String title,
        String intent,
        String reason
) {
}
