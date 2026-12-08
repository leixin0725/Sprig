package com.sprig.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 工作区领域对象，对应真实文件系统中的共享信息环境。
 */
public record Workspace(
        String id,
        String name,
        String rootRelativePath,
        Instant createdAt,
        Instant updatedAt
) {
    public Workspace {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(rootRelativePath, "rootRelativePath must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }
}
