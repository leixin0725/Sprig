package com.sprig.application;

import java.nio.file.Path;

/**
 * 工作区真实文件系统存储端口。
 */
public interface WorkspaceStorage {

    void ensureWorkspaceDirectories(String workspaceRelativePath);

    void ensureNodeResources(String workspaceRelativePath, String nodeRelativePath, String nodeTitle);

    void deleteWorkspaceDirectoryQuietly(String workspaceRelativePath);

    void deleteNodeDirectoryQuietly(String workspaceRelativePath, String nodeRelativePath);

    Path resolveWorkspaceRoot(String workspaceRelativePath);
}
