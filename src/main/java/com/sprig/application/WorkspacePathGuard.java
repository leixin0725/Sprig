package com.sprig.application;

import com.sprig.domain.Workspace;
import com.sprig.persistence.NioWorkspaceStorage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** 工作区文件路径与符号链接边界校验，文本与常用文件共用同一规则。 */
final class WorkspacePathGuard {

    private WorkspacePathGuard() {
    }

    static Path requireRoot(WorkspaceRepository repository, WorkspaceStorage storage, String workspaceId) {
        Workspace workspace = repository.findById(workspaceId)
                .orElseThrow(() -> new SprigException("工作区不存在: " + workspaceId));
        try {
            return storage.resolveWorkspaceRoot(workspace.rootRelativePath()).toRealPath();
        } catch (IOException ex) {
            throw new SprigException("工作区目录不可访问: " + workspace.id(), ex);
        }
    }

    static Path resolveInside(Path wsRoot, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new SprigException("文件路径不能为空");
        }
        Path candidate = wsRoot.resolve(relativePath.replace('\\', '/')).normalize();
        if (!candidate.startsWith(wsRoot)) {
            throw new SprigException("路径越界，禁止访问工作区外位置: " + relativePath);
        }
        try {
            Path current = candidate.getParent();
            while (current != null && !current.equals(wsRoot)) {
                if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && !current.toRealPath().startsWith(wsRoot)) {
                    throw new SprigException("检测到越界符号链接: " + relativePath);
                }
                current = current.getParent();
            }
            if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS) && !candidate.toRealPath().startsWith(wsRoot)) {
                throw new SprigException("检测到越界符号链接目标: " + relativePath);
            }
        } catch (IOException ex) {
            throw new SprigException("校验文件路径失败: " + relativePath, ex);
        }
        return candidate;
    }

    static Path resolveManaged(Path wsRoot, String relativePath) {
        Path resolved = resolveInside(wsRoot, relativePath);
        String rel = wsRoot.relativize(resolved).toString().replace('\\', '/');
        if (!rel.startsWith("files/") && !rel.startsWith("nodes/")) {
            throw new SprigException("仅允许访问工作区 files/ 或 nodes/ 下的文件: " + relativePath);
        }
        String fileName = resolved.getFileName().toString();
        if (!WorkspaceFileService.isManageableFile(fileName)) {
            throw new SprigException("不支持该文件格式: " + fileName);
        }
        return resolved;
    }

    static Path resolveText(Path wsRoot, String relativePath) {
        Path resolved = resolveInside(wsRoot, relativePath);
        String rel = wsRoot.relativize(resolved).toString().replace('\\', '/');
        if (!rel.startsWith("files/") && !rel.startsWith("nodes/")) {
            throw new SprigException("仅允许访问工作区 files/ 或 nodes/ 下的文本文件: " + relativePath);
        }
        String fileName = resolved.getFileName().toString();
        if (!WorkspaceFileService.isSupportedTextFile(fileName)) {
            throw new SprigException("不支持该文本格式: " + fileName);
        }
        return resolved;
    }

    static boolean isCognition(Path path) {
        return NioWorkspaceStorage.COGNITION_FILE_NAME.equals(path.getFileName().toString());
    }

    static boolean isInternalTemp(Path path) {
        return path.getFileName().toString().startsWith(".sprig-");
    }
}
