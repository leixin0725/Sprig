package com.sprig.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 持久化对话消息。
 */
public record ChatMessage(
        String id,
        String nodeId,
        String requestId,
        MessageRole role,
        String content,
        RequestStatus status,
        String errorMessage,
        Instant createdAt
) {
    public ChatMessage {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(role, "role must not be null");
        Objects.requireNonNull(content, "content must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
