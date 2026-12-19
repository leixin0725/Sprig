package com.sprig.domain.document;

import java.util.List;
import java.util.Objects;

/**
 * 文档轻量检查结果。打开文档或首次引用时生成，不写入长期数据库。
 */
public record DocumentInspection(
        DocumentFormat format,
        String fileName,
        long sizeBytes,
        int pageCount,
        boolean activeContent,
        boolean hasTextLayer,
        String defaultLocation,
        String excerpt,
        List<String> warnings,
        List<String> missing
) {
    public DocumentInspection {
        Objects.requireNonNull(format, "format must not be null");
        Objects.requireNonNull(fileName, "fileName must not be null");
        defaultLocation = defaultLocation == null ? "" : defaultLocation;
        excerpt = excerpt == null ? "" : excerpt;
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        missing = missing == null ? List.of() : List.copyOf(missing);
    }

    public boolean writable() {
        return format.writable() && !activeContent;
    }
}
