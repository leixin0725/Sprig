package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.persistence.NioWorkspaceStorage;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 工作区共享文件服务：用户界面与 Agent 工具共用同一实现，负责路径边界、认知删除保护与并发写锁。
 */
public final class WorkspaceFileService {

    public static final List<String> SUPPORTED_EXTENSIONS = List.of(
            ".txt", ".md", ".markdown", ".json", ".csv", ".xml", ".yaml", ".yml", ".toml", ".properties",
            ".ini", ".java", ".py", ".js", ".ts", ".c", ".cpp", ".h", ".cs", ".go", ".rs", ".html",
            ".css", ".jsx", ".tsx", ".vue", ".sql", ".sh", ".ps1", ".bat", ".log");

    // 内嵌位图会同时占用 Java 与 WebKit 内存，限制压缩体积和解码后的像素数量。
    private static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;
    private static final long MAX_IMAGE_PIXELS = 32_000_000L;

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
                        if (!rel.startsWith("files/") && !rel.startsWith("nodes/")) return;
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

    /** 阅读区只接收经校验的位图数据，绝不获得工作区文件 URL。 */
    public Optional<String> readMarkdownImage(String workspaceId, String document, String destination) {
        if (destination == null || destination.isBlank()) {
            return Optional.empty();
        }
        try {
            String path = URLDecoder.decode(destination.replace("+", "%2B"), StandardCharsets.UTF_8)
                    .replace('\\', '/');
            if (path.startsWith("/") || path.contains(":")) {
                return Optional.empty();
            }
            Path root = requireWorkspaceRoot(workspaceId);
            Path relative = document == null ? Path.of(path) : Path.of(document).resolveSibling(path);
            Path file = resolveInside(root, relative.toString()).toRealPath();
            if (!file.startsWith(root) || !Files.isRegularFile(file)
                    || !isImageDirectory(workspaceId, root.relativize(file))) {
                return Optional.empty();
            }
            return encodeBitmap(file);
        } catch (IOException | IllegalArgumentException | SprigException ex) {
            // Markdown 中失效或越界的目标按缺图显示，不影响其余正文阅读。
            return Optional.empty();
        }
    }

    private boolean isImageDirectory(String workspaceId, Path relative) {
        if (relative.startsWith("files")) {
            return true;
        }
        if (!relative.startsWith("nodes") || relative.getNameCount() < 3) {
            return false;
        }
        return nodeRepository.findActiveByWorkspaceId(workspaceId).stream()
                .anyMatch(node -> relative.startsWith(Path.of(node.dirRelativePath())));
    }

    private static Optional<String> encodeBitmap(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        String format = switch (name.substring(name.lastIndexOf('.') + 1)) {
            case "jpg", "jpeg" -> "jpeg";
            case "gif" -> "gif";
            case "png" -> "png";
            default -> "";
        };
        if (!name.contains(".") || format.isEmpty() || Files.size(file) > MAX_IMAGE_BYTES) {
            return Optional.empty();
        }
        byte[] bytes;
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(MAX_IMAGE_BYTES + 1);
        }
        if (bytes.length > MAX_IMAGE_BYTES) {
            return Optional.empty();
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return Optional.empty();
            }
            var reader = readers.next();
            try {
                reader.setInput(input);
                if (!format.equalsIgnoreCase(reader.getFormatName())
                        || (long) reader.getWidth(0) * reader.getHeight(0) > MAX_IMAGE_PIXELS) {
                    return Optional.empty();
                }
                return Optional.of("data:image/" + format + ";base64," + Base64.getEncoder().encodeToString(bytes));
            } finally {
                reader.dispose();
            }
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
        return write(workspaceId, relativePath, content, expectedLastModified, false);
    }

    private WorkspaceFileEntry write(String workspaceId, String relativePath, String content,
                                     Instant expectedLastModified, boolean createOnly) {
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
            if (createOnly) {
                Files.writeString(target, content, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW);
            } else {
                Files.writeString(target, content, StandardCharsets.UTF_8);
            }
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

    public java.util.Map<String, String> identities(String workspace, List<WorkspaceFileEntry> entries) {
        Path root = requireWorkspaceRoot(workspace);
        var keys = new java.util.HashMap<String, String>();
        for (var file : entries) {
            if (file.cognitionFile()) continue;
            try {
                var attrs = Files.readAttributes(root.resolve(file.relativePath()),
                        java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isRegularFile()) {
                    String key = com.sprig.persistence.FileIdentity.read(root.resolve(file.relativePath()), attrs);
                    if (key != null) keys.put(file.relativePath(), key);
                }
            } catch (IOException ignored) {
                // 列表生成后文件可能已移走，不能据此猜测目标。
            }
        }
        return keys;
    }

    public void moveFile(String workspace, String from, String to, Runnable relink) {
        Path root = requireWorkspaceRoot(workspace);
        Path source = movable(root, from);
        Path target = movable(root, to);
        if (source.equals(target)) throw new SprigException("请选择不同的名称或位置");
        ReentrantLock first = fileLocks.computeIfAbsent(source.compareTo(target) < 0 ? source : target, k -> new ReentrantLock());
        ReentrantLock second = fileLocks.computeIfAbsent(source.compareTo(target) < 0 ? target : source, k -> new ReentrantLock());
        first.lock();
        second.lock();
        try {
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new SprigException("源文件已不可用");
            Files.createDirectories(target.getParent());
            Files.move(source, target);
            try {
                relink.run();
            } catch (RuntimeException failure) {
                try {
                    Files.move(target, source);
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                    throw new SprigException("恢复失败，文件现位于 " + to, failure);
                }
                throw failure;
            }
        } catch (java.nio.file.FileAlreadyExistsException ex) {
            throw new SprigException("目标已存在，请更换名称", ex);
        } catch (IOException ex) {
            throw new SprigException("移动失败：" + ex.getMessage(), ex);
        } finally {
            second.unlock();
            first.unlock();
        }
    }

    private static Path movable(Path root, String path) {
        Path resolved = resolveAllowedTextPath(root, path);
        if (!root.relativize(resolved).toString().replace('\\', '/').equals(path)
                || NioWorkspaceStorage.COGNITION_FILE_NAME.equalsIgnoreCase(resolved.getFileName().toString())) {
            throw new SprigException("不能移动认知文件或使用非规范路径");
        }
        return resolved;
    }

    public WorkspaceFileEntry importFile(String workspaceId, String targetRelativeDir, Path externalSource) {
        String content = readImportSource(externalSource);
        String fileName = externalSource.getFileName().toString();
        String dir = (targetRelativeDir == null || targetRelativeDir.isBlank()) ? "files" : targetRelativeDir.trim();
        String relTarget = dir.endsWith("/") ? dir + fileName : dir + "/" + fileName;
        int dot = relTarget.lastIndexOf('.');
        for (int n = 1; ; n++) {
            String path = n == 1 ? relTarget : relTarget.substring(0, dot) + " (" + n + ")" + relTarget.substring(dot);
            try {
                return write(workspaceId, path, content, null, true);
            } catch (SprigException ex) {
                if (!(ex.getCause() instanceof java.nio.file.FileAlreadyExistsException)) throw ex;
            }
        }
    }

    static String readImportSource(Path externalSource) {
        Objects.requireNonNull(externalSource, "externalSource must not be null");
        if (!Files.isRegularFile(externalSource)) {
            throw new SprigException("导入源文件不存在: " + externalSource);
        }
        String fileName = externalSource.getFileName().toString();
        if (!isSupportedTextFile(fileName)) {
            throw new SprigException("不支持该文本格式: " + fileName);
        }
        try {
            String content = Files.readString(externalSource, StandardCharsets.UTF_8);
            if (content.indexOf(0) >= 0) throw new SprigException("不能导入二进制文件: " + fileName);
            return content;
        } catch (java.nio.charset.MalformedInputException ex) {
            throw new SprigException("请使用 UTF-8 编码: " + fileName, ex);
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
            throw new SprigException("不支持该文本格式: " + fileName);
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
