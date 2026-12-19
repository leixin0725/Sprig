package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.persistence.NioWorkspaceStorage;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 工作区共享文件服务：区分可管理文件（文本与常用文档）、可编辑文本和可供 Agent 操作的文件。
 * readTextFile/writeTextFile/deleteTextFile 保持严格 UTF-8 文本语义；二进制导入走流式校验与原子提交。
 */
public final class WorkspaceFileService {

    public static final List<String> SUPPORTED_EXTENSIONS = List.of(
            ".txt", ".md", ".markdown", ".json", ".csv", ".xml", ".yaml", ".yml", ".toml", ".properties",
            ".ini", ".java", ".py", ".js", ".ts", ".c", ".cpp", ".h", ".cs", ".go", ".rs", ".html",
            ".css", ".jsx", ".tsx", ".vue", ".sql", ".sh", ".ps1", ".bat", ".log");

    public static final List<String> DOCUMENT_EXTENSIONS = java.util.Arrays.stream(DocumentFormat.values())
            .flatMap(format -> format.extensions().stream())
            .toList();

    public static final List<String> MANAGEABLE_EXTENSIONS = java.util.stream.Stream.concat(
            SUPPORTED_EXTENSIONS.stream(), DOCUMENT_EXTENSIONS.stream()).distinct().toList();

    public static final long MAX_IMPORT_BYTES = 64L * 1024 * 1024;

    public record WorkspaceFileEntry(
            String relativePath,
            String name,
            long sizeBytes,
            boolean cognitionFile,
            Instant lastModified
    ) {
        public boolean editableText() {
            return isSupportedTextFile(name);
        }

        public Optional<DocumentFormat> documentFormat() {
            return editableText() ? Optional.empty() : DocumentFormat.fromFileName(name);
        }
    }

    private final WorkspaceRepository workspaceRepository;
    private final NodeRepository nodeRepository;
    private final WorkspaceStorage workspaceStorage;
    private final ConcurrentHashMap<Path, ReentrantLock> fileLocks = new ConcurrentHashMap<>();
    private final WorkspaceFileImporter importer = new WorkspaceFileImporter(this);
    private volatile DocumentService documentService;

    public WorkspaceFileService(
            WorkspaceRepository workspaceRepository,
            NodeRepository nodeRepository,
            WorkspaceStorage workspaceStorage) {
        this.workspaceRepository = Objects.requireNonNull(workspaceRepository);
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
        this.workspaceStorage = Objects.requireNonNull(workspaceStorage);
    }

    /** 文档服务与文件服务存在导入校验协作；由装配入口在两者构造完成后连接。 */
    public void attachDocumentService(DocumentService service) {
        this.documentService = Objects.requireNonNull(service);
    }

    DocumentService documentService() {
        return documentService;
    }

    public List<WorkspaceFileEntry> listFiles(String workspaceId, String relativeDir, boolean includeArchived) {
        Path wsRoot = workspaceRoot(workspaceId);
        Path targetDir = (relativeDir == null || relativeDir.isBlank())
                ? wsRoot
                : WorkspacePathGuard.resolveInside(wsRoot, relativeDir);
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
                    .filter(p -> isManageableFile(p.getFileName().toString()))
                    .filter(p -> !WorkspacePathGuard.isInternalTemp(p))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(file -> {
                        String rel = wsRoot.relativize(file).toString().replace('\\', '/');
                        if (!rel.startsWith("files/") && !rel.startsWith("nodes/")) return;
                        if (!includeArchived && rel.startsWith("nodes/") && archivedNode(activeNodeDirs, rel)) {
                            return;
                        }
                        try {
                            entries.add(new WorkspaceFileEntry(
                                    rel,
                                    file.getFileName().toString(),
                                    Files.size(file),
                                    NioWorkspaceStorage.COGNITION_FILE_NAME.equals(file.getFileName().toString()),
                                    Files.getLastModifiedTime(file).toInstant()));
                        } catch (IOException ignored) {
                            // 列表生成期间文件可能被移除，忽略该条目。
                        }
                    });
            return entries;
        } catch (IOException ex) {
            throw new SprigException("列举工作区文件失败: " + ex.getMessage(), ex);
        }
    }

    private static boolean archivedNode(Set<String> activeNodeDirs, String rel) {
        String[] parts = rel.split("/", 3);
        if (parts.length < 2) {
            return true;
        }
        return !activeNodeDirs.contains("nodes/" + parts[1]);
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
            Path root = workspaceRoot(workspaceId);
            Path relative = document == null ? Path.of(path) : Path.of(document).resolveSibling(path);
            Path file = WorkspacePathGuard.resolveInside(root, relative.toString()).toRealPath();
            if (!file.startsWith(root) || !Files.isRegularFile(file)
                    || !isImageDirectory(workspaceId, root.relativize(file))) {
                return Optional.empty();
            }
            return MarkdownImageCodec.encodeBitmap(file);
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

    public String readTextFile(String workspaceId, String relativePath) {
        Path wsRoot = workspaceRoot(workspaceId);
        Path target = WorkspacePathGuard.resolveText(wsRoot, relativePath);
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

    WorkspaceFileEntry write(String workspaceId, String relativePath, String content,
                             Instant expectedLastModified, boolean createOnly) {
        return writeResolved(workspaceRoot(workspaceId), workspaceId, relativePath, content,
                expectedLastModified, createOnly);
    }

    /** 已有工作区根时直接写入，避免重复解析根目录与触发存储层副作用。 */
    WorkspaceFileEntry writeResolved(Path wsRoot, String workspaceId, String relativePath, String content,
                                     Instant expectedLastModified, boolean createOnly) {
        Objects.requireNonNull(content, "content must not be null");
        Path target = WorkspacePathGuard.resolveText(wsRoot, relativePath);
        ReentrantLock lock = lockFor(target);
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
            invalidate(workspaceId, relativePath);
            return entryFor(wsRoot, target);
        } catch (IOException ex) {
            throw new SprigException("写入文件失败: " + relativePath, ex);
        } finally {
            lock.unlock();
        }
    }

    public void deleteTextFile(String workspaceId, String relativePath) {
        Path wsRoot = workspaceRoot(workspaceId);
        Path target = WorkspacePathGuard.resolveText(wsRoot, relativePath);
        deleteResolved(workspaceId, target, relativePath, "待删除文件不存在: " + relativePath);
    }

    /** 界面删除普通文件（文本或常用文件）； cognition.md 与 Agent 文本工具仍受各自保护。 */
    public void deleteManagedFile(String workspaceId, String relativePath) {
        Path wsRoot = workspaceRoot(workspaceId);
        Path target = WorkspacePathGuard.resolveManaged(wsRoot, relativePath);
        deleteResolved(workspaceId, target, relativePath, "待删除文件不存在: " + relativePath);
    }

    private void deleteResolved(String workspaceId, Path target, String relativePath, String missingMessage) {
        if (WorkspacePathGuard.isCognition(target)) {
            throw new SprigException("节点认知文件 cognition.md 不可单独删除，仅可编辑或清空内容");
        }
        if (!Files.exists(target)) {
            throw new SprigException(missingMessage);
        }
        ReentrantLock lock = lockFor(target);
        lock.lock();
        try {
            Files.deleteIfExists(target);
            invalidate(workspaceId, relativePath);
        } catch (IOException ex) {
            throw new SprigException("删除文件失败: " + relativePath, ex);
        } finally {
            lock.unlock();
        }
    }

    public java.util.Map<String, String> identities(String workspace, List<WorkspaceFileEntry> entries) {
        Path root = workspaceRoot(workspace);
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
        Path root = workspaceRoot(workspace);
        Path source = movable(root, from);
        Path target = movable(root, to);
        if (source.equals(target)) throw new SprigException("请选择不同的名称或位置");
        ReentrantLock first = lockFor(source.compareTo(target) < 0 ? source : target);
        ReentrantLock second = lockFor(source.compareTo(target) < 0 ? target : source);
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
            invalidate(workspace, from);
            invalidate(workspace, to);
        } catch (java.nio.file.FileAlreadyExistsException ex) {
            throw new SprigException("目标已存在，请更换名称", ex);
        } catch (IOException ex) {
            throw new SprigException("移动失败：" + ex.getMessage(), ex);
        } finally {
            second.unlock();
            first.unlock();
        }
    }

    /** 同一工作区内的安全复制；目标已存在时失败，不覆盖。 */
    public WorkspaceFileEntry copyManagedFile(String workspaceId, String from, String to) {
        Path root = workspaceRoot(workspaceId);
        Path source = movable(root, from);
        Path target = movable(root, to);
        if (source.equals(target)) throw new SprigException("请选择不同的复制目标");
        ReentrantLock first = lockFor(source.compareTo(target) < 0 ? source : target);
        ReentrantLock second = lockFor(source.compareTo(target) < 0 ? target : source);
        first.lock();
        second.lock();
        try {
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new SprigException("源文件已不可用");
            Files.createDirectories(target.getParent());
            Files.copy(source, target);
            invalidate(workspaceId, to);
            return entryFor(root, target);
        } catch (java.nio.file.FileAlreadyExistsException ex) {
            throw new SprigException("目标已存在，不能覆盖: " + to, ex);
        } catch (IOException ex) {
            throw new SprigException("复制文件失败：" + ex.getMessage(), ex);
        } finally {
            second.unlock();
            first.unlock();
        }
    }

    private static Path movable(Path root, String path) {
        Path resolved = WorkspacePathGuard.resolveManaged(root, path);
        String canonical = root.relativize(resolved).toString().replace('\\', '/');
        if (!canonical.equals(path.replace('\\', '/')) || WorkspacePathGuard.isCognition(resolved)) {
            throw new SprigException("不能移动认知文件或使用非规范路径");
        }
        return resolved;
    }

    public WorkspaceFileEntry importFile(String workspaceId, String targetRelativeDir, Path externalSource) {
        return importer.importFile(workspaceId, targetRelativeDir, externalSource);
    }

    public void validateImportSource(Path externalSource) {
        importer.validate(externalSource);
    }

    static String readImportSource(Path externalSource) {
        Objects.requireNonNull(externalSource, "externalSource must not be null");
        if (!Files.isRegularFile(externalSource)) {
            throw new SprigException("导入源文件不存在: " + externalSource);
        }
        String fileName = externalSource.getFileName().toString();
        if (!isSupportedTextFile(fileName)) {
            if (DocumentFormat.fromFileName(fileName).isPresent()) {
                throw new SprigException("文档文件需要由文档服务导入: " + fileName);
            }
            throw new SprigException("不支持该文本格式: " + fileName);
        }
        return readUtf8Text(externalSource, fileName);
    }

    private static String readUtf8Text(Path externalSource, String fileName) {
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

    Path workspaceRoot(String workspaceId) {
        return WorkspacePathGuard.requireRoot(workspaceRepository, workspaceStorage, workspaceId);
    }

    Path resolveManagedPath(String workspaceId, String relativePath) {
        return WorkspacePathGuard.resolveManaged(workspaceRoot(workspaceId), relativePath);
    }

    Path resolveDocumentPath(String workspaceId, String relativePath) {
        Path target = resolveManagedPath(workspaceId, relativePath);
        if (DocumentFormat.fromFileName(target.getFileName().toString()).isEmpty()) {
            throw new SprigException("不是受支持的常用文件格式: " + relativePath);
        }
        String rel = workspaceRoot(workspaceId).relativize(target).toString().replace('\\', '/');
        if (rel.startsWith("nodes/")) {
            String[] parts = rel.split("/", 3);
            if (parts.length < 2) {
                throw new SprigException("节点文件路径不完整: " + relativePath);
            }
            TopicNode node = nodeRepository.findById(parts[1])
                    .filter(item -> item.workspaceId().equals(workspaceId) && !item.archived())
                    .orElseThrow(() -> new SprigException("节点已归档、删除或不可访问: " + relativePath));
            if (node == null) {
                throw new SprigException("节点不可访问: " + relativePath);
            }
        }
        return target;
    }

    ReentrantLock lockFor(Path target) {
        return fileLocks.computeIfAbsent(target, k -> new ReentrantLock());
    }

    WorkspaceFileEntry entryFor(Path wsRoot, Path target) throws IOException {
        return new WorkspaceFileEntry(
                wsRoot.relativize(target).toString().replace('\\', '/'),
                target.getFileName().toString(),
                Files.size(target),
                WorkspacePathGuard.isCognition(target),
                Files.getLastModifiedTime(target).toInstant());
    }

    void invalidate(String workspaceId, String relativePath) {
        DocumentService docs = documentService;
        if (docs != null) {
            docs.invalidateCache(workspaceId, relativePath);
        }
    }

    public static boolean isSupportedTextFile(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        return SUPPORTED_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }

    public static boolean isDocumentFile(String fileName) {
        return DocumentFormat.fromFileName(fileName).isPresent();
    }

    public static boolean isManageableFile(String fileName) {
        return isSupportedTextFile(fileName) || isDocumentFile(fileName);
    }
}
