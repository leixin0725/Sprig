package com.sprig.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 节点上下文引用记录（临时引用仅作用于单次请求，固定引用持久化至节点直至解除）。
 */
public record ContextReference(
        String id,
        String nodeId,
        ReferenceTargetType targetType,
        String targetRef,
        String displayLabel,
        ReferenceScope scope,
        Instant createdAt
) {
    public ContextReference {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(targetType, "targetType must not be null");
        Objects.requireNonNull(targetRef, "targetRef must not be null");
        Objects.requireNonNull(displayLabel, "displayLabel must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
