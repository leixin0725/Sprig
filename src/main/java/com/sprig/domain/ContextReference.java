package com.sprig.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 节点上下文引用记录（临时引用仅作用于单次请求，固定引用持久化至节点直至解除）。
 * 文件引用附带定位、短摘录与版本快照，用于显示来源及内容变化后标记“版本已变化”。
 */
public record ContextReference(
        String id,
        String nodeId,
        ReferenceTargetType targetType,
        String targetRef,
        String displayLabel,
        ReferenceScope scope,
        Instant createdAt,
        String sourceLocation,
        String excerpt,
        String versionSha256,
        long versionModifiedMillis,
        long versionSizeBytes
) {
    public ContextReference {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(targetType, "targetType must not be null");
        Objects.requireNonNull(targetRef, "targetRef must not be null");
        Objects.requireNonNull(displayLabel, "displayLabel must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        sourceLocation = sourceLocation == null ? "" : sourceLocation;
        excerpt = excerpt == null ? "" : excerpt;
        versionSha256 = versionSha256 == null ? "" : versionSha256;
        if (versionModifiedMillis < 0 || versionSizeBytes < 0) {
            throw new IllegalArgumentException("来源版本大小与修改时间不能为负数");
        }
    }

    /** 兼容纯文本、话题或消息引用：不携带文件来源快照。 */
    public ContextReference(String id, String nodeId, ReferenceTargetType targetType, String targetRef,
                            String displayLabel, ReferenceScope scope, Instant createdAt) {
        this(id, nodeId, targetType, targetRef, displayLabel, scope, createdAt, "", "", "", 0L, 0L);
    }

    public boolean hasSourceSnapshot() {
        return !versionSha256.isBlank();
    }

    public String displayWithLocation() {
        if (sourceLocation.isBlank() || displayLabel.contains(sourceLocation)) {
            return displayLabel;
        }
        return displayLabel + " · " + sourceLocation;
    }
}
