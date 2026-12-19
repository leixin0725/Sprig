package com.sprig.application;

import com.sprig.domain.SourceStatus;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInfo;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentMutationResult;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVersion;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import com.sprig.domain.document.SourceDetail;
import com.sprig.domain.document.DocumentFragment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 常用文件用例入口：统一格式分派、导入前校验、版本冲突、备份、写事务、缓存失效与读取报告。
 * 解析与修改由 {@link DocumentEngine} 适配器完成；本类不依赖界面或模型实现。
 */
public final class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);
    private static final DateTimeFormatter BACKUP_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final Set<String> AUTO_BACKUP_OPERATIONS = Set.of(
            "append_row", "fill_form", "reorder_pages", "transform", "crop", "resize", "rotate", "convert");
    private static final int MAX_MERGE_SOURCES = 20;

    private final DocumentEngine engine;
    private final WorkspaceFileService files;
    private final DocumentExtractionCache cache = new DocumentExtractionCache();

    public DocumentService(DocumentEngine engine, WorkspaceFileService files) {
        this.engine = Objects.requireNonNull(engine, "engine must not be null");
        this.files = Objects.requireNonNull(files, "files must not be null");
    }

    public DocumentFormat formatOf(String path) {
        return DocumentFormat.fromFileName(path)
                .orElseThrow(() -> new SprigException("不是受支持的常用文件格式: " + path));
    }

    public String contentVersion(String workspaceId, String relativePath) {
        return FileVersions.snapshot(files.resolveDocumentPath(workspaceId, normalizeRelative(relativePath))).sha256();
    }

    public DocumentInfo inspect(String workspaceId, String relativePath) {
        Path file = files.resolveDocumentPath(workspaceId, relativePath);
        return inspectResolved(file, formatOf(relativePath));
    }

    public DocumentReadResult read(String workspaceId, String relativePath, DocumentReadRequest request) {
        relativePath = normalizeRelative(relativePath);
        Path file = files.resolveDocumentPath(workspaceId, relativePath);
        DocumentFormat format = formatOf(relativePath);
        DocumentVersion before = FileVersions.snapshot(file);
        DocumentReadRequest bounded = new DocumentReadRequest(request.mode(), request.location(), request.cursor(),
                Math.min(6000, Math.max(500, request.maxChars())));
        DocumentReadResult raw = guardParse("读取", relativePath, () -> engine.read(file, format, bounded));
        ensureUnchangedDuringRead(file, before, relativePath);
        DocumentReadResult result = new DocumentReadResult(format, before.sha256(),
                raw.title().isBlank() ? file.getFileName().toString() : raw.title(),
                raw.coverage(), raw.complete(), raw.continuation(), raw.fragments(), raw.missing());
        cache.rememberRead(workspaceId, relativePath, file, before, format, result.fragments());
        return result;
    }

    public DocumentSearchResult search(String workspaceId, String relativePath, DocumentSearchRequest request) {
        if (request.keyword().isBlank()) {
            throw new IllegalArgumentException("检索关键词不能为空");
        }
        relativePath = normalizeRelative(relativePath);
        Path file = files.resolveDocumentPath(workspaceId, relativePath);
        DocumentFormat format = formatOf(relativePath);
        DocumentVersion before = FileVersions.snapshot(file);
        DocumentSearchRequest bounded = new DocumentSearchRequest(request.keyword(), request.location(),
                request.maxHits(), request.cursor(), Math.min(6000, Math.max(500, request.maxChars())));
        DocumentSearchResult raw = guardParse("检索", relativePath, () -> engine.search(file, format, bounded));
        ensureUnchangedDuringRead(file, before, relativePath);
        DocumentSearchResult result = new DocumentSearchResult(format, before.sha256(), raw.hits(),
                raw.searchedRange(), raw.complete(), raw.continuation(), raw.missing());
        for (DocumentSearchHit hit : result.hits()) {
            cache.rememberHit(workspaceId, relativePath, file, before, format, hit);
        }
        return result;
    }

    public List<DocumentSearchHit> searchCached(String workspaceId, String relativePath, String keyword, int maxHits) {
        return cache.search(workspaceId, normalizeRelative(relativePath), keyword, maxHits);
    }

    public boolean hasCachedExtraction(String workspaceId, String relativePath) {
        try {
            files.resolveDocumentPath(workspaceId, relativePath);
        } catch (RuntimeException ex) {
            return false;
        }
        return cache.hasFreshEntry(workspaceId, normalizeRelative(relativePath));
    }

    public DocumentVisualResult renderVisual(String workspaceId, String relativePath, DocumentVisualRequest request) {
        relativePath = normalizeRelative(relativePath);
        Path file = files.resolveDocumentPath(workspaceId, relativePath);
        DocumentFormat format = formatOf(relativePath);
        if (!format.visual()) {
            throw new SprigException("该格式不支持视觉识别: " + format.label());
        }
        DocumentVersion before = FileVersions.snapshot(file);
        DocumentVisualResult raw = guardParse("渲染", relativePath, () -> engine.renderVisual(file, format, request));
        ensureUnchangedDuringRead(file, before, relativePath);
        if (format == DocumentFormat.PDF && !before.sha256().equals(FileVersions.snapshot(file).sha256())) {
            throw new SprigException("PDF 渲染期间内容已变化，未发送图片");
        }
        return new DocumentVisualResult(format, before.sha256(), raw.images(), raw.missing(), raw.coverage(), raw.note());
    }

    public SourceDetail sourceDetail(String workspaceId, String relativePath) {
        relativePath = normalizeRelative(relativePath);
        Path file = files.resolveDocumentPath(workspaceId, relativePath);
        DocumentFormat format = formatOf(relativePath);
        DocumentVersion version = FileVersions.snapshot(file);
        DocumentInspection inspection = guardParse("检查", relativePath, () -> engine.inspect(file, format));
        String location = inspection.defaultLocation().isBlank() ? format.label() : inspection.defaultLocation();
        return new SourceDetail(location, inspection.excerpt(), version);
    }

    public SourceStatus sourceStatus(String workspaceId, String relativePath, String versionSha256,
                                     long modifiedMillis, long sizeBytes) {
        if (versionSha256 == null || versionSha256.isBlank()) {
            return SourceStatus.UNKNOWN;
        }
        try {
            Path file = files.resolveManagedPath(workspaceId, relativePath);
            if (!Files.isRegularFile(file)) {
                return SourceStatus.MISSING;
            }
            return FileVersions.statMatches(file, modifiedMillis, sizeBytes)
                    ? SourceStatus.FRESH : SourceStatus.STALE;
        } catch (RuntimeException ex) {
            return SourceStatus.MISSING;
        }
    }

    /** 导入前对外部源文件做格式、结构和活动内容校验；仅旧版二进制 Office 允许带宏只读导入。 */
    public DocumentInspection validateExternalImport(Path source, String fileName) {
        DocumentFormat format = formatForImport(fileName, source);
        DocumentVersion version;
        try {
            if (Files.size(source) > WorkspaceFileService.MAX_IMPORT_BYTES) {
                throw new SprigException("文件超过 " + (WorkspaceFileService.MAX_IMPORT_BYTES / 1024 / 1024)
                        + " MiB 导入上限: " + fileName);
            }
            version = FileVersions.snapshot(source);
        } catch (IOException ex) {
            throw new SprigException("读取导入源失败: " + fileName, ex);
        }
        DocumentInspection inspection = guardParse("检查", fileName, () -> engine.inspect(source, format));
        validateInspection(format, inspection, fileName);
        log.debug("导入预检通过 file={} format={} bytes={} activeContent={}", fileName, format, version.sizeBytes(),
                inspection.activeContent());
        return inspection;
    }

    /** 临时副本落盘后的再次校验，确保复制内容与原文件同样可解析。 */
    public void validateImported(Path temp, String fileName) {
        validateExternalImport(temp, fileName);
    }

    public DocumentMutationResult mutate(String workspaceId, DocumentMutationRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        if (request.operation().isBlank()) {
            throw new SprigException("缺少文档变更操作 operation");
        }
        boolean create = request.create();
        String sourceRel = normalizeRelative(request.path());
        String targetRel = normalizeRelative(request.effectiveTarget());
        if (targetRel.isBlank()) {
            throw new SprigException("目标文件路径不能为空");
        }
        Path target = files.resolveDocumentPath(workspaceId, targetRel);
        DocumentFormat targetFormat = formatOf(targetRel);
        Path source = null;
        DocumentFormat sourceFormat = targetFormat;
        if (!create) {
            if (sourceRel.isBlank()) {
                throw new SprigException("修改已有文件必须提供 path");
            }
            source = files.resolveDocumentPath(workspaceId, sourceRel);
            sourceFormat = formatOf(sourceRel);
            if (!sourceFormat.image() && sourceFormat != targetFormat) {
                throw new SprigException("不支持在修改时更改文档格式: " + sourceFormat.label() + " → " + targetFormat.label());
            }
        }
        List<Path> mergeSources = resolveMergeSources(workspaceId, request.sourcePaths());
        if (create) {
            return mutateCreated(workspaceId, target, targetRel, targetFormat, request, mergeSources);
        }
        return mutateExisting(workspaceId, source, sourceRel, sourceFormat, target, targetRel, targetFormat,
                request, mergeSources);
    }

    private DocumentMutationResult mutateCreated(String workspaceId, Path target, String targetRel,
                                                 DocumentFormat format, DocumentMutationRequest request,
                                                 List<Path> mergeSources) {
        if (Files.exists(target)) {
            throw new SprigException("新建文档的目标已存在，请更换路径: " + targetRel);
        }
        if (!format.generatable()) {
            throw new SprigException("该格式不支持新建: " + format.label());
        }
        ReentrantLock lock = files.lockFor(target);
        lock.lock();
        Path temp = null;
        try {
            ensureParent(target);
            temp = tempFor(target);
            Path workingFile = temp;
            DocumentMutationDraft draft = guardMutation("新建", targetRel,
                    () -> engine.mutate(null, workingFile, format, request, mergeSources));
            verifyTemp(temp, format, targetRel);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target);
            } catch (FileAlreadyExistsException ex) {
                throw new SprigException("新建文档的目标已存在，请更换路径: " + targetRel);
            }
            temp = null;
            invalidateCache(workspaceId, targetRel);
            DocumentVersion version = FileVersions.snapshot(target);
            return new DocumentMutationResult(format, targetRel, null, version, request.operation(),
                    draft.summary(), draft.warnings(), null, true, false, draft.invariants());
        } catch (IOException ex) {
            throw new SprigException("新建文档失败: " + ex.getMessage(), ex);
        } finally {
            deleteQuietly(temp);
            lock.unlock();
        }
    }

    private DocumentMutationResult mutateExisting(String workspaceId, Path source, String sourceRel,
                                                  DocumentFormat sourceFormat, Path target, String targetRel,
                                                  DocumentFormat targetFormat, DocumentMutationRequest request,
                                                  List<Path> mergeSources) {
        ReentrantLock first = files.lockFor(source.compareTo(target) <= 0 ? source : target);
        ReentrantLock second = files.lockFor(source.compareTo(target) <= 0 ? target : source);
        first.lock();
        second.lock();
        Path temp = null;
        try {
            if (!Files.isRegularFile(source)) {
                throw new SprigException("待修改文件不存在: " + sourceRel);
            }
            if (!sourceFormat.writable()) {
                throw new SprigException(sourceFormat.label() + " 首期只读，暂不支持写入: " + sourceFormat.writeBoundary());
            }
            DocumentInfo info = inspectResolved(source, sourceFormat);
            if (info.inspection().activeContent()) {
                throw new SprigException("文档包含宏或活动内容，已禁止写入: " + sourceRel);
            }
            if (request.expectedVersion().isBlank()) {
                throw new SprigException("修改已有文件必须提供 expectedVersion（读取结果中的 version）");
            }
            if (!info.version().sha256().equalsIgnoreCase(request.expectedVersion())) {
                throw new SprigException("文件版本已变化，请重新读取后再修改: " + sourceRel);
            }
            boolean sameTarget = source.equals(target);
            boolean structureOnly = Set.of("extract_pages", "merge_pages").contains(request.operation().toLowerCase(Locale.ROOT));
            if (!sameTarget && Files.exists(target) && !request.overwrite()) {
                throw new SprigException("目标文件已存在，不能覆盖: " + targetRel);
            }
            if (sameTarget && structureOnly) {
                throw new SprigException(request.operation() + " 需要提供新的 targetPath，不能覆盖原文件");
            }
            String backupRel = maybeBackup(workspaceId, source, sourceFormat, request, sameTarget);
            ensureParent(target);
            temp = tempFor(target);
            Path workingFile = temp;
            DocumentMutationDraft draft = guardMutation(request.operation(), sourceRel,
                    () -> engine.mutate(source, workingFile, sourceFormat, request, mergeSources));
            verifyTemp(temp, targetFormat, targetRel);
            // 解析与写入可能持续数秒；提交前重新核对源文件内容版本，避免覆盖外部并发保存。
            DocumentVersion latest = FileVersions.snapshot(source);
            if (!latest.sha256().equals(info.version().sha256())) {
                throw new SprigException("文件在修改期间被其他程序更改，已中止写入: " + sourceRel);
            }
            if (!sameTarget && Files.exists(target) && !request.overwrite()) {
                throw new SprigException("目标文件在修改期间出现，已中止写入: " + targetRel);
            }
            replaceAtomically(temp, target, sourceRel);
            temp = null;
            invalidateCache(workspaceId, sourceRel);
            invalidateCache(workspaceId, targetRel);
            DocumentVersion version = FileVersions.snapshot(target);
            return new DocumentMutationResult(targetFormat, targetRel, info.version(), version,
                    request.operation(), draft.summary(), draft.warnings(), backupRel, false,
                    !sameTarget, draft.invariants());
        } catch (IOException ex) {
            throw new SprigException("写入文档失败: " + ex.getMessage(), ex);
        } finally {
            deleteQuietly(temp);
            second.unlock();
            first.unlock();
        }
    }

    private String maybeBackup(String workspaceId, Path source, DocumentFormat format,
                               DocumentMutationRequest request, boolean sameTarget) {
        if (!sameTarget) {
            return null;
        }
        boolean needBackup = switch (request.backupMode()) {
            case REQUIRED -> true;
            case NONE -> false;
            case AUTO -> format == DocumentFormat.PDF || format.image()
                    || AUTO_BACKUP_OPERATIONS.contains(request.operation().toLowerCase(Locale.ROOT));
        };
        if (!needBackup) {
            return null;
        }
        Path root = files.workspaceRoot(workspaceId);
        Path parent = source.getParent();
        String name = source.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        String stamp = LocalDateTime.now().format(BACKUP_TIME);
        for (int n = 1; n <= 999; n++) {
            String suffix = n == 1 ? "" : "-" + n;
            Path backupFile = parent.resolve(base + " (备份 " + stamp + suffix + ")" + ext).normalize();
            if (!backupFile.getParent().equals(parent) || Files.exists(backupFile)) {
                continue;
            }
            try {
                Files.copy(source, backupFile, StandardCopyOption.COPY_ATTRIBUTES);
                return root.relativize(backupFile).toString().replace('\\', '/');
            } catch (IOException ex) {
                deleteQuietly(backupFile);
                throw new SprigException("创建备份失败，已中止写入: " + ex.getMessage(), ex);
            }
        }
        throw new SprigException("无法生成不冲突的备份文件名，已中止写入");
    }

    private void replaceAtomically(Path temp, Path target, String sourceRel) {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException failure) {
                throw new SprigException("替换目标文件失败（可能被其他程序占用），原文件未改动: " + sourceRel, failure);
            }
        } catch (IOException ex) {
            throw new SprigException("替换目标文件失败（可能被其他程序占用），原文件未改动: " + sourceRel, ex);
        }
    }

    private void verifyTemp(Path temp, DocumentFormat format, String targetRel) {
        try {
            if (Files.size(temp) == 0) {
                throw new SprigException("修改后的文件为空，已中止: " + targetRel);
            }
        } catch (IOException ex) {
            throw new SprigException("无法读取临时文件: " + targetRel, ex);
        }
        DocumentInfo check = inspectResolved(temp, format);
        if (check.inspection().activeContent()) {
            throw new SprigException("修改后的文件检测到活动内容，已中止: " + targetRel);
        }
    }

    private List<Path> resolveMergeSources(String workspaceId, List<String> relativePaths) {
        if (relativePaths == null || relativePaths.isEmpty()) {
            return List.of();
        }
        if (relativePaths.size() > MAX_MERGE_SOURCES) {
            throw new SprigException("合并源文件过多，最多 " + MAX_MERGE_SOURCES + " 个");
        }
        List<Path> resolved = new ArrayList<>();
        for (String rel : relativePaths) {
            Path path = files.resolveDocumentPath(workspaceId, normalizeRelative(rel));
            if (!Files.isRegularFile(path)) {
                throw new SprigException("合并源文件不存在: " + rel);
            }
            resolved.add(path);
        }
        return List.copyOf(resolved);
    }

    private DocumentInfo inspectResolved(Path file, DocumentFormat format) {
        if (!Files.isRegularFile(file)) {
            throw new SprigException("文件不存在或不可访问: " + file.getFileName());
        }
        DocumentVersion version = FileVersions.snapshot(file);
        DocumentInspection inspection = guardParse("检查", file.getFileName().toString(), () -> engine.inspect(file, format));
        return new DocumentInfo(version, inspection);
    }

    private void validateInspection(DocumentFormat format, DocumentInspection inspection, String fileName) {
        if (inspection.activeContent() && !format.legacyOffice()) {
            throw new SprigException("文件包含宏、脚本或其他活动内容，已拒绝导入: " + fileName);
        }
    }

    private DocumentFormat formatForImport(String fileName, Path source) {
        if (DocumentFormat.isMacroEnabledExtension(fileName)) {
            throw new SprigException("不支持宏启用扩展（docm/xlsm/pptm 等）: " + fileName);
        }
        DocumentFormat format = DocumentFormat.fromFileName(fileName)
                .orElseThrow(() -> new SprigException("不支持该文件格式: " + fileName));
        if (!Files.isRegularFile(source)) {
            throw new SprigException("导入源文件不存在: " + fileName);
        }
        return format;
    }

    private void ensureUnchangedDuringRead(Path file, DocumentVersion before, String relativePath) {
        DocumentVersion after = FileVersions.stat(file);
        if (after.sizeBytes() != before.sizeBytes() || after.modifiedMillis() != before.modifiedMillis()) {
            throw new SprigException("文件在读取期间发生变化，请重试: " + relativePath);
        }
    }

    private Path tempFor(Path target) throws IOException {
        String name = target.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot) : ".tmp";
        return Files.createTempFile(target.getParent(), ".sprig-edit-", ext);
    }

    private static void ensureParent(Path target) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    private static String normalizeRelative(String path) {
        return path == null ? "" : path.replace('\\', '/').trim();
    }

    private static void deleteQuietly(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件清理失败不覆盖主流程结果；下次启动前仍由隐藏前缀排除在工作区列表外。
        }
    }

    public void invalidateCache(String workspaceId, String relativePath) {
        cache.invalidate(workspaceId, normalizeRelative(relativePath));
    }

    public void invalidateWorkspace(String workspaceId) {
        cache.clearWorkspace(workspaceId);
    }

    private <T> T guardParse(String action, String label, java.util.function.Supplier<T> work) {
        try {
            return work.get();
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new SprigException(action + "文档失败 " + label + ": " + friendly(ex), ex);
        }
    }

    private DocumentMutationDraft guardMutation(String action, String label,
                                               java.util.function.Supplier<DocumentMutationDraft> work) {
        try {
            return work.get();
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new SprigException(action + "文档失败 " + label + ": " + friendly(ex), ex);
        }
    }

    private static String friendly(RuntimeException ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }
}
