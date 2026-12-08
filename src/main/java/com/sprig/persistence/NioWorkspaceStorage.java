package com.sprig.persistence;

import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 基于 Java NIO 的真实工作区目录与节点认知文件初始化实现。
 */
public final class NioWorkspaceStorage implements WorkspaceStorage {

    private static final Logger log = LoggerFactory.getLogger(NioWorkspaceStorage.class);
    public static final String COGNITION_FILE_NAME = "cognition.md";

    private final Path realBaseDir;

    public NioWorkspaceStorage(Path baseDataDir) {
        Objects.requireNonNull(baseDataDir, "baseDataDir must not be null");
        try {
            Files.createDirectories(baseDataDir);
            this.realBaseDir = baseDataDir.toRealPath();
        } catch (IOException ex) {
            throw new SprigException("无法初始化应用数据目录: " + baseDataDir, ex);
        }
    }

    @Override
    public void ensureWorkspaceDirectories(String workspaceRelativePath) {
        Path wsRoot = resolveInsideBase(workspaceRelativePath);
        try {
            Files.createDirectories(wsRoot.resolve("files"));
            Files.createDirectories(wsRoot.resolve("nodes"));
        } catch (IOException ex) {
            throw new SprigException("创建工作区目录失败: " + workspaceRelativePath, ex);
        }
    }

    @Override
    public void ensureNodeResources(String workspaceRelativePath, String nodeRelativePath, String nodeTitle) {
        Path wsRoot = resolveInsideBase(workspaceRelativePath);
        Path nodeDir = resolveInside(wsRoot, nodeRelativePath);
        try {
            Files.createDirectories(nodeDir);
            Path cognitionFile = nodeDir.resolve(COGNITION_FILE_NAME);
            if (!Files.exists(cognitionFile)) {
                String initial = """
                        # 节点认知：%s

                        ## 当前认识
                        - （待补充）

                        ## 已确认决策
                        - （暂无）

                        ## 暂定假设与未决问题
                        - （暂无）
                        """.formatted(nodeTitle == null || nodeTitle.isBlank() ? "未命名话题" : nodeTitle);
                Files.writeString(cognitionFile, initial, StandardCharsets.UTF_8);
            }
        } catch (IOException ex) {
            throw new SprigException("初始化节点目录与认知文件失败: " + nodeRelativePath, ex);
        }
    }

    @Override
    public void deleteWorkspaceDirectoryQuietly(String workspaceRelativePath) {
        try {
            deleteRecursively(resolveInsideBase(workspaceRelativePath));
        } catch (RuntimeException | IOException ex) {
            log.warn("清理工作区目录失败: {}", workspaceRelativePath, ex);
        }
    }

    @Override
    public void deleteNodeDirectoryQuietly(String workspaceRelativePath, String nodeRelativePath) {
        try {
            Path wsRoot = resolveInsideBase(workspaceRelativePath);
            deleteRecursively(resolveInside(wsRoot, nodeRelativePath));
        } catch (RuntimeException | IOException ex) {
            log.warn("清理节点目录失败: {}/{}", workspaceRelativePath, nodeRelativePath, ex);
        }
    }

    private void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ex) {
                    log.warn("清理失败目录项时忽略错误: {}", path, ex);
                }
            });
        }
    }

    @Override
    public Path resolveWorkspaceRoot(String workspaceRelativePath) {
        return resolveInsideBase(workspaceRelativePath);
    }

    private Path resolveInsideBase(String relativePath) {
        return resolveInside(realBaseDir, relativePath);
    }

    private static Path resolveInside(Path root, String relativePath) {
        Objects.requireNonNull(relativePath, "relativePath must not be null");
        Path candidate = root.resolve(relativePath).normalize();
        if (!candidate.startsWith(root)) {
            throw new SprigException("非法相对路径越界: " + relativePath);
        }
        return candidate;
    }
}
