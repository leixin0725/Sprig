package com.sprig.application;

import com.sprig.domain.ContextReference;
import com.sprig.domain.MessageFileSource;
import com.sprig.domain.SourceStatus;
import com.sprig.domain.document.DocumentFormat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 来源引用视图：合并消息来源快照与当前文件状态，标出“版本已变化/文件不可用”，不重新解析文档。
 */
public final class SourceReferenceService {

    public record SourceView(
            String messageId,
            String path,
            String name,
            String location,
            String excerpt,
            String formatLabel,
            boolean editableText,
            SourceStatus status,
            boolean openable
    ) {
        public String formattedLabel() {
            String base = name == null || name.isBlank() ? path : name;
            String shown = humanLocation(location);
            return shown.isBlank() || base.contains(shown) ? base : base + " · " + shown;
        }

        /** 将工具定位语法转成来源条可读位置（如 sheet:数据!A1:D10 → 数据!A1:D10、slide:12 → 第 12 张）。 */
        private static String humanLocation(String location) {
            if (location == null || location.isBlank()) {
                return "";
            }
            String value = location.trim();
            if (value.startsWith("sheet:")) {
                return value.substring("sheet:".length());
            }
            if (value.startsWith("pages:")) {
                return "第 " + value.substring("pages:".length()) + " 页";
            }
            if (value.startsWith("page:")) {
                return "第 " + value.substring("page:".length()) + " 页";
            }
            if (value.startsWith("paragraph:")) {
                return "段落 " + value.substring("paragraph:".length());
            }
            if (value.startsWith("image:")) {
                return "图片 " + value.substring("image:".length());
            }
            if (value.startsWith("table:")) {
                return "表格 " + value.substring("table:".length());
            }
            if (value.startsWith("slide:")) {
                String rest = value.substring("slide:".length());
                String slide = rest;
                String suffix = "";
                int bang = rest.indexOf('!');
                if (bang >= 0) {
                    slide = rest.substring(0, bang);
                    suffix = rest.substring(bang + 1);
                }
                String tail = switch (suffix) {
                    case "" -> "";
                    case "notes" -> " · 备注";
                    case "title" -> " · 标题";
                    case "body" -> " · 正文";
                    default -> suffix.startsWith("shape:") ? " · 形状 " + suffix.substring("shape:".length())
                            : suffix.startsWith("frame:") ? " · 文本框 " + suffix.substring("frame:".length())
                            : " · " + suffix;
                };
                return "第 " + slide + " 张" + tail;
            }
            return value;
        }

        public boolean stale() {
            return status == SourceStatus.STALE;
        }

        public boolean missing() {
            return status == SourceStatus.MISSING;
        }
    }

    private final MessageRepository messageRepository;
    private final DocumentService documents;
    private final WorkspaceFileService files;

    public SourceReferenceService(MessageRepository messageRepository, DocumentService documents,
                                  WorkspaceFileService files) {
        this.messageRepository = Objects.requireNonNull(messageRepository);
        this.documents = Objects.requireNonNull(documents);
        this.files = Objects.requireNonNull(files);
    }

    public List<SourceView> nodeSources(String workspaceId, String nodeId) {
        List<MessageFileSource> sources = messageRepository.fileSourceDetails(nodeId);
        Map<String, SourceView> deduplicated = new LinkedHashMap<>();
        for (MessageFileSource source : sources) {
            deduplicated.putIfAbsent(source.path(), view(workspaceId, source.messageId(), source.path(),
                    source.location(), source.excerpt(), source.versionSha256(),
                    source.modifiedMillis(), source.sizeBytes()));
        }
        return List.copyOf(deduplicated.values());
    }

    /** 按原始消息分组返回来源，供消息下方来源条渲染；同一消息内相同路径只保留一次。 */
    public List<SourceView> messageSources(String workspaceId, String nodeId) {
        List<MessageFileSource> sources = messageRepository.fileSourceDetails(nodeId);
        Map<String, SourceView> unique = new LinkedHashMap<>();
        for (MessageFileSource source : sources) {
            unique.putIfAbsent(source.messageId() + "|" + source.path(), view(workspaceId, source.messageId(),
                    source.path(), source.location(), source.excerpt(), source.versionSha256(),
                    source.modifiedMillis(), source.sizeBytes()));
        }
        return List.copyOf(unique.values());
    }

    public SourceView pinned(String workspaceId, ContextReference ref) {
        if (ref == null || ref.targetType() != com.sprig.domain.ReferenceTargetType.FILE) {
            return null;
        }
        return view(workspaceId, "", ref.targetRef(), ref.sourceLocation(), ref.excerpt(),
                ref.versionSha256(), ref.versionModifiedMillis(), ref.versionSizeBytes());
    }

    public SourceView view(String workspaceId, String messageId, String path, String location, String excerpt,
                           String versionSha256, long modifiedMillis, long sizeBytes) {
        boolean editable = WorkspaceFileService.isSupportedTextFile(path);
        boolean manageable = WorkspaceFileService.isManageableFile(path);
        DocumentFormat format = DocumentFormat.fromFileName(path).orElse(null);
        String name = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
        String label = format != null ? format.label() : editable ? "文本文件" : "文件";
        boolean exists;
        try {
            Path file = files.resolveManagedPath(workspaceId, path);
            exists = java.nio.file.Files.isRegularFile(file);
        } catch (RuntimeException ex) {
            exists = false;
        }
        SourceStatus status;
        if (!exists) {
            status = SourceStatus.MISSING;
        } else if (versionSha256 == null || versionSha256.isBlank()) {
            status = SourceStatus.UNKNOWN;
        } else {
            status = documents.sourceStatus(workspaceId, path, versionSha256, modifiedMillis, sizeBytes);
        }
        return new SourceView(messageId == null ? "" : messageId, path, name,
                location == null ? "" : location, excerpt == null ? "" : excerpt,
                label, editable, status, manageable && exists);
    }
}
