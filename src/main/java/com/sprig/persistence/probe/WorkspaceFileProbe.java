package com.sprig.persistence.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 阶段 00 工作区文件边界探针：验证 UTF-8 读写、路径穿越拦截、符号链接越界拦截与写失败处理。
 */
public final class WorkspaceFileProbe {

    private final Path realRoot;

    public WorkspaceFileProbe(Path workspaceRoot) throws IOException {
        Objects.requireNonNull(workspaceRoot, "workspaceRoot must not be null");
        Files.createDirectories(workspaceRoot);
        this.realRoot = workspaceRoot.toRealPath();
    }

    public Path resolveInsideWorkspace(String relativePath) throws IOException {
        Objects.requireNonNull(relativePath, "relativePath must not be null");
        if (relativePath.isBlank()) {
            throw new IllegalArgumentException("relativePath must not be blank");
        }
        Path candidate = realRoot.resolve(relativePath).normalize();
        if (!candidate.startsWith(realRoot)) {
            throw new SecurityException("Path escapes workspace root: " + relativePath);
        }
        // 检查路径链上的每一级已存在节点，防止符号链接或目录联接指向工作区外
        verifyAncestorsWithinRoot(candidate);
        if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            Path resolved = candidate.toRealPath();
            if (!resolved.startsWith(realRoot)) {
                throw new SecurityException("Symlink target escapes workspace root: " + relativePath);
            }
        }
        return candidate;
    }

    private void verifyAncestorsWithinRoot(Path candidate) throws IOException {
        Path current = candidate.getParent();
        while (current != null && !current.equals(realRoot)) {
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                Path realCurrent = current.toRealPath();
                if (!realCurrent.startsWith(realRoot)) {
                    throw new SecurityException("Ancestor symlink escapes workspace root: " + current);
                }
            }
            current = current.getParent();
        }
    }

    public void writeUtf8(String relativePath, String content) throws IOException {
        Objects.requireNonNull(content, "content must not be null");
        Path target = resolveInsideWorkspace(relativePath);
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(target, content, StandardCharsets.UTF_8);
    }

    public String readUtf8(String relativePath) throws IOException {
        Path target = resolveInsideWorkspace(relativePath);
        return Files.readString(target, StandardCharsets.UTF_8);
    }
}
