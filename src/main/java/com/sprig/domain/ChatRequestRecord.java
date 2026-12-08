package com.sprig.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 模型请求持久化记录，用于绑定工作区、节点与请求标识并支持重启恢复。
 */
public record ChatRequestRecord(
        String id,
        String workspaceId,
        String nodeId,
        String userMessageId,
        String assistantMessageId,
        RequestStatus status,
        String errorMessage,
        Instant createdAt,
        Instant updatedAt
) {
    public ChatRequestRecord {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(userMessageId, "userMessageId must not be null");
        Objects.requireNonNull(assistantMessageId, "assistantMessageId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }
}
