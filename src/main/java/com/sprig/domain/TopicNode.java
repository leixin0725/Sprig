package com.sprig.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 话题节点领域对象，既是独立 Chat 会话也是拥有独立目录与认知文件的信息容器。
 */
public record TopicNode(
        String id,
        String workspaceId,
        String parentId,
        String title,
        String dirRelativePath,
        String forkSourceMessageId,
        String forkIntent,
        boolean archived,
        Instant createdAt,
        Instant updatedAt,
        ForkKind forkKind
) {
    public enum ForkKind { NONE, MESSAGE, EDIT, REGENERATE }

    public TopicNode(String id, String workspaceId, String parentId, String title, String dirRelativePath,
                     String forkSourceMessageId, String forkIntent, boolean archived, Instant createdAt, Instant updatedAt) {
        this(id, workspaceId, parentId, title, dirRelativePath, forkSourceMessageId, forkIntent, archived,
                createdAt, updatedAt, null);
    }

    public TopicNode {
        // 旧版只有历史改写会写入来源消息，迁移时无需改动原有记录。
        if (forkKind == null) {
            forkKind = forkSourceMessageId == null ? ForkKind.NONE : ForkKind.EDIT;
        }
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(title, "title must not be null");
        Objects.requireNonNull(dirRelativePath, "dirRelativePath must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }
}
