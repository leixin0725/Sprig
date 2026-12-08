package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.persistence.NioWorkspaceStorage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 工作区共享文件服务：用户界面与 Agent 工具共用同一实现，负责路径边界、认知删除保护与并发写锁。
 */
public final class WorkspaceFileService {

    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of(".txt", ".md");

    public record WorkspaceFileEntry(
            String relativePath,
            String name,
            long sizeBytes,
            boolean cognitionFile,
            Instant lastModified
    ) {
    }

    private final WorkspaceRepository workspaceRepository;
    private final NodeRepository nodeRepository;
    private final WorkspaceStorage workspaceStorage;
    private final ConcurrentHashMap<Path, ReentrantLock> fileLocks = new ConcurrentHashMap<>();

    public WorkspaceFileService(
            WorkspaceRepository workspaceRepository,
            NodeRepository nodeRepository,
            WorkspaceStorage workspaceStorage) {
        this.workspaceRepository = Objects.requireNonNull(workspaceRepository);
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
        this.workspaceStorage = Objects.requireNonNull(workspaceStorage);
    }

    public List<WorkspaceFileEntry> listFiles(String workspaceId, String relativeDir, boolean includeArchived) {
        Path wsRoot = requireWorkspaceRoot(workspaceId);
        Path targetDir = (relativeDir == null || relativeDir.isBlank())
                ? wsRoot
                : resolveInside(wsRoot, relativeDir);
        if (!Files.exists(targetDir)) {
            return List.of();
        }
        Set<String> activeNodeDirs = includeArchived
                ? null
                : nodeRepository.findActiveByWorkspaceId(workspaceId).stream()
                        .map(TopicNode::dirRelativePath)
                        .collect(java.util.stream.Collectors.toSet());

        List<WorkspaceFileEntry> entries = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(targetDir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> isSupportedTextFile(p.getFileName().toString()))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(file -> {
                        String rel = wsRoot.relativize(file).toString().replace('\\', '/');
                        if (!includeArchived && rel.startsWith("nodes/")) {
                            String[] parts = rel.split("/", 3);
                            if (parts.length >= 2) {
                                String nodeRel = "nodes/" + parts[1];
                                if (!activeNodeDirs.contains(nodeRel)) {
                                    return;
                                }
                            }
                        }
                        try {
                            entries.add(new WorkspaceFileEntry(
                                    rel,
                                    file.getFileName().toString(),
                                    Files.size(file),
                                    NioWorkspaceStorage.COGNITION_FILE_NAME.equals(file.getFileName().toString()),
                                    Files.getLastModifiedTime(file).toInstant()));
                        } catch (IOException ignored) {
                        }
                    });
            return entries;
        } catch (IOException ex) {
            throw new SprigException("列举工作区文件失败: " + ex.getMessage(), ex);
        }
    }

    public String readTextFile(String workspaceId, String relativePath) {
        Path wsRoot = requireWorkspaceRoot(workspaceId);
        Path target = resolveAllowedTextPath(wsRoot, relativePath);
        if (!Files.isRegularFile(target)) {
            throw new SprigException("文件不存在: " + relativePath);
        }
        try {
            return Files.readString(target, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new SprigException("读取文件失败: " + relativePath, ex);
        }
    }

    public WorkspaceFileEntry writeTextFile(
            String workspaceId,
            String relativePath,
            String content,
            Instant expectedLastModified) {
        Objects.requireNonNull(content, "content must not be null");
        Path wsRoot = requireWorkspaceRoot(workspaceId);
        Path target = resolveAllowedTextPath(wsRoot, relativePath);

        ReentrantLock lock = fileLocks.computeIfAbsent(target, k -> new ReentrantLock());
        lock.lock();
        try {
            if (expectedLastModified != null && Files.exists(target)) {
                Instant actual = Files.getLastModifiedTime(target).toInstant();
                if (!actual.equals(expectedLastModified)) {
                    throw new SprigException("文件已被其他操作修改，请重新读取后再保存: " + relativePath);
                }
            }
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(target, content, StandardCharsets.UTF_8);
            return new WorkspaceFileEntry(
                    wsRoot.relativize(target).toString().replace('\\', '/'),
                    target.getFileName().toString(),
                    Files.size(target),
                    NioWorkspaceStorage.COGNITION_FILE_NAME.equals(target.getFileName().toString()),
                    Files.getLastModifiedTime(target).toInstant());
        } catch (IOException ex) {
            throw new SprigException("写入文件失败: " + relativePath, ex);
        } finally {
            lock.unlock();
        }
    }

    public void deleteTextFile(String workspaceId, String relativePath) {
        Path wsRoot = requireWorkspaceRoot(workspaceId);
        Path target = resolveAllowedTextPath(wsRoot, relativePath);
        if (NioWorkspaceStorage.COGNITION_FILE_NAME.equals(target.getFileName().toString())) {
            throw new SprigException("节点认知文件 cognition.md 不可单独删除，仅可编辑或清空内容");
        }
        if (!Files.exists(target)) {
            throw new SprigException("待删除文件不存在: " + relativePath);
        }
        ReentrantLock lock = fileLocks.computeIfAbsent(target, k -> new ReentrantLock());
        lock.lock();
        try {
            Files.deleteIfExists(target);
        } catch (IOException ex) {
            throw new SprigException("删除文件失败: " + relativePath, ex);
        } finally {
            lock.unlock();
        }
    }

    public WorkspaceFileEntry importFile(String workspaceId, String targetRelativeDir, Path externalSource) {
        Objects.requireNonNull(externalSource, "externalSource must not be null");
        if (!Files.isRegularFile(externalSource)) {
            throw new SprigException("导入源文件不存在: " + externalSource);
        }
        String fileName = externalSource.getFileName().toString();
        if (!isSupportedTextFile(fileName)) {
            throw new SprigException("首版仅支持导入 UTF-8 的 .txt 或 .md 文件");
        }
        String dir = (targetRelativeDir == null || targetRelativeDir.isBlank()) ? "files" : targetRelativeDir.trim();
        String relTarget = dir.endsWith("/") ? dir + fileName : dir + "/" + fileName;
        try {
            String content = Files.readString(externalSource, StandardCharsets.UTF_8);
            return writeTextFile(workspaceId, relTarget, content, null);
        } catch (IOException ex) {
            throw new SprigException("导入文件失败: " + ex.getMessage(), ex);
        }
    }

    private Path requireWorkspaceRoot(String workspaceId) {
        Workspace ws = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new SprigException("工作区不存在: " + workspaceId));
        try {
            return workspaceStorage.resolveWorkspaceRoot(ws.rootRelativePath()).toRealPath();
        } catch (IOException ex) {
            throw new SprigException("工作区目录不可访问: " + ws.id(), ex);
        }
    }

    private static Path resolveAllowedTextPath(Path wsRoot, String relativePath) {
        Path resolved = resolveInside(wsRoot, relativePath);
        String rel = wsRoot.relativize(resolved).toString().replace('\\', '/');
        if (!rel.startsWith("files/") && !rel.startsWith("nodes/")) {
            throw new SprigException("仅允许访问工作区 files/ 或 nodes/ 下的文本文件: " + relativePath);
        }
        String fileName = resolved.getFileName().toString();
        if (!isSupportedTextFile(fileName)) {
            throw new SprigException("首版仅支持 .txt 与 .md 文本文件: " + fileName);
        }
        return resolved;
    }

    private static Path resolveInside(Path wsRoot, String relativePath) {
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

    public static boolean isSupportedTextFile(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        return SUPPORTED_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }
}
