package com.sprig.ui;

import com.sprig.application.SourceReferenceService.SourceView;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import com.sprig.domain.ContextReference;
import com.sprig.domain.SourceStatus;
import com.sprig.domain.document.DocumentFormat;

import java.util.Locale;

/** 文件列表、来源 chip 与摘要共用的纯展示规则：图标、类型、大小、状态文案与定位文本。 */
final class FilePresentation {
    static javafx.scene.control.Label pdfNotice() {
        var label = new javafx.scene.control.Label("发送后，当前模型可按需读取 PDF 文字和页面图片");
        label.getStyleClass().add("muted-label");
        label.setWrapText(true);
        return label;
    }

    static final String STALE_LABEL = "版本已变化";
    static final String MISSING_LABEL = "不可用";
    private static final int EXCERPT_LIMIT = 96;

    private FilePresentation() {}

    static boolean text(String path) {
        return WorkspaceFileService.isSupportedTextFile(path);
    }

    static String icon(String path) {
        if (text(path)) {
            return "file-text";
        }
        return DocumentFormat.fromFileName(path)
                .map(format -> switch (format.kind()) {
                    case SHEET, ODF_SHEET -> "file-spreadsheet";
                    case SLIDE, ODF_SLIDE -> "file-chart-column";
                    case PDF -> "file-type";
                    case IMAGE -> "file-image";
                    case WORD, ODF_WORD -> "file-text";
                })
                .orElse("file");
    }

    static String kindLabel(WorkspaceFileEntry entry) {
        return entry.documentFormat().map(DocumentFormat::label)
                .orElse(entry.editableText() ? "文本文件" : "文件");
    }

    static String tooltip(WorkspaceFileEntry entry) {
        String boundary = entry.documentFormat().map(DocumentFormat::writeBoundary)
                .orElse("可在应用内阅读与编辑");
        return entry.relativePath() + "\n" + kindLabel(entry) + " · " + formatSize(entry.sizeBytes())
                + "\n读写：" + boundary;
    }

    static String formatSize(long bytes) {
        long value = Math.max(0L, bytes);
        if (value < 1024) {
            return value + " B";
        }
        if (value < 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f KB", value / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", value / (1024.0 * 1024.0));
    }

    /** 复制定位：工作区相对路径 + 来源位置（如 `files/实验.xlsx · 数据!A1:D11`）。 */
    static String sourceLocation(String path, String location) {
        if (location == null || location.isBlank() || path.contains(location)) {
            return path;
        }
        return path + " · " + location;
    }

    static String referenceLocation(ContextReference ref, SourceView view) {
        String location = view != null && view.location() != null && !view.location().isBlank()
                ? view.location() : ref.sourceLocation();
        return sourceLocation(ref.targetRef(), location);
    }

    /** 状态徽标文案；FRESH/UNKNOWN 不额外占位，以免 chip 在加载前后跳宽。 */
    static String statusBadge(SourceStatus status) {
        if (status == null) {
            return "";
        }
        return switch (status) {
            case STALE -> STALE_LABEL;
            case MISSING -> MISSING_LABEL;
            default -> "";
        };
    }

    static String statusDescription(SourceStatus status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case FRESH -> "版本一致";
            case STALE -> STALE_LABEL;
            case MISSING -> "不可用（已移动或删除）";
            case UNKNOWN -> "旧引用（无版本快照，按当前文件打开）";
        };
    }

    static String sourceTooltip(SourceView view) {
        StringBuilder text = new StringBuilder(view.path());
        appendLocation(text, view.location());
        if (view.formatLabel() != null && !view.formatLabel().isBlank()) {
            text.append("\n格式：").append(view.formatLabel());
        }
        appendExcerpt(text, view.excerpt());
        text.append("\n状态：").append(statusDescription(view.status()));
        return text.toString();
    }

    static String referenceTooltip(ContextReference ref, SourceView view) {
        StringBuilder text = new StringBuilder(ref.targetRef());
        String location = view != null && view.location() != null && !view.location().isBlank()
                ? view.location() : ref.sourceLocation();
        appendLocation(text, location);
        if (view != null && view.formatLabel() != null && !view.formatLabel().isBlank()) {
            text.append("\n格式：").append(view.formatLabel());
        }
        appendExcerpt(text, view != null && !view.excerpt().isBlank() ? view.excerpt() : ref.excerpt());
        if (view != null) {
            text.append("\n状态：").append(statusDescription(view.status()));
        } else if (!ref.hasSourceSnapshot()) {
            text.append("\n状态：未保存版本快照");
        }
        return text.toString();
    }

    private static void appendLocation(StringBuilder text, String location) {
        if (location != null && !location.isBlank()) {
            text.append("\n位置：").append(location);
        }
    }

    private static void appendExcerpt(StringBuilder text, String excerpt) {
        if (excerpt == null || excerpt.isBlank()) {
            return;
        }
        String flat = excerpt.replaceAll("\\s+", " ").strip();
        if (flat.length() > EXCERPT_LIMIT) {
            flat = flat.substring(0, EXCERPT_LIMIT - 1) + "…";
        }
        text.append("\n摘录：").append(flat);
    }

    /** 旧构造器未注入 SourceReferenceService 时，以路径构造无快照来源，行为与原路径列表一致。 */
    static SourceView legacySource(String path) {
        String name = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
        boolean editable = text(path);
        String label = DocumentFormat.fromFileName(path).map(DocumentFormat::label)
                .orElse(editable ? "文本文件" : "文件");
        return new SourceView("", path, name, "", "", label, editable, SourceStatus.UNKNOWN, true);
    }
}
