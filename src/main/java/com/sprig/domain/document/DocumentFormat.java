package com.sprig.domain.document;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 常用文件格式及能力边界。旧版 Word/Excel/PPT 仅开放读取；图片不承诺同格式写回动画或 WebP。
 */
public enum DocumentFormat {
    PDF("PDF 文档", Kind.PDF, List.of(".pdf"), true, true, true, false),
    DOCX("Word 文档 (DOCX)", Kind.WORD, List.of(".docx"), true, true, true, false),
    DOC("旧版 Word 文档 (DOC)", Kind.WORD, List.of(".doc"), false, false, true, true),
    XLSX("Excel 工作簿 (XLSX)", Kind.SHEET, List.of(".xlsx"), true, true, false, false),
    XLS("旧版 Excel 工作簿 (XLS)", Kind.SHEET, List.of(".xls"), false, false, false, true),
    PPTX("PowerPoint 演示文稿 (PPTX)", Kind.SLIDE, List.of(".pptx"), true, true, true, false),
    PPT("旧版 PowerPoint 演示文稿 (PPT)", Kind.SLIDE, List.of(".ppt"), false, false, true, true),
    ODT("OpenDocument 文本 (ODT)", Kind.ODF_WORD, List.of(".odt"), true, true, true, false),
    ODS("OpenDocument 电子表格 (ODS)", Kind.ODF_SHEET, List.of(".ods"), true, true, false, false),
    ODP("OpenDocument 演示文稿 (ODP)", Kind.ODF_SLIDE, List.of(".odp"), true, true, true, false),
    PNG("PNG 图片", Kind.IMAGE, List.of(".png"), true, false, true, false),
    JPEG("JPEG 图片", Kind.IMAGE, List.of(".jpg", ".jpeg"), true, false, true, false),
    GIF("GIF 图片", Kind.IMAGE, List.of(".gif"), true, false, true, false),
    BMP("BMP 图片", Kind.IMAGE, List.of(".bmp"), true, false, true, false),
    WEBP("WebP 图片", Kind.IMAGE, List.of(".webp"), true, false, true, false);

    public enum Kind {
        PDF, WORD, SHEET, SLIDE, ODF_WORD, ODF_SHEET, ODF_SLIDE, IMAGE
    }

    private final String label;
    private final Kind kind;
    private final List<String> extensions;
    private final boolean writable;
    private final boolean generatable;
    private final boolean visual;
    private final boolean legacy;

    DocumentFormat(String label, Kind kind, List<String> extensions, boolean writable,
                   boolean generatable, boolean visual, boolean legacy) {
        this.label = label;
        this.kind = kind;
        this.extensions = extensions;
        this.writable = writable;
        this.generatable = generatable;
        this.visual = visual;
        this.legacy = legacy;
    }

    public String label() { return label; }

    public Kind kind() { return kind; }

    public List<String> extensions() { return extensions; }

    public boolean writable() { return writable; }

    public boolean generatable() { return generatable; }

    public boolean visual() { return visual; }

    public boolean legacyOffice() { return legacy; }

    public boolean image() { return kind == Kind.IMAGE; }

    public boolean office() {
        return kind == Kind.WORD || kind == Kind.SHEET || kind == Kind.SLIDE
                || kind == Kind.ODF_WORD || kind == Kind.ODF_SHEET || kind == Kind.ODF_SLIDE;
    }

    public boolean word() { return kind == Kind.WORD || kind == Kind.ODF_WORD; }

    public boolean sheet() { return kind == Kind.SHEET || kind == Kind.ODF_SHEET; }

    public boolean slide() { return kind == Kind.SLIDE || kind == Kind.ODF_SLIDE; }

    public String writeBoundary() {
        return switch (this) {
            case DOC, XLS, PPT -> "首期只读，写入需后续实测";
            case WEBP -> "可读取与识别；可转换为 PNG/JPEG，不承诺同格式写回";
            case GIF, BMP -> "可读取与识别；可转换为 PNG/JPEG，不承诺同格式写回";
            case DOCX, XLSX, PPTX, ODT, ODS, ODP, PDF -> "支持受校验的局部修改与生成";
            case PNG, JPEG -> "支持静态图裁剪、缩放、旋转并输出 PNG/JPEG";
        };
    }

    public static Optional<DocumentFormat> fromFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return Optional.empty();
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        for (DocumentFormat format : values()) {
            for (String ext : format.extensions) {
                if (lower.endsWith(ext)) {
                    return Optional.of(format);
                }
            }
        }
        return Optional.empty();
    }

    /** 宏启用扩展不属于可管理范围；旧版二进制格式内部是否含宏需另行检测。 */
    public static boolean isMacroEnabledExtension(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        return List.of(".docm", ".dotm", ".xlsm", ".xltm", ".xlsb", ".xlam", ".xla",
                ".pptm", ".potm", ".ppsm", ".ppam", ".ppa", ".odm").stream().anyMatch(lower::endsWith);
    }
}
