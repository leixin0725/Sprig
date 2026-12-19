package com.sprig.domain.document;

import java.util.List;
import java.util.Objects;

/** 视觉渲染结果；missing 列出无法渲染或超出数量/像素限制的范围。 */
public record DocumentVisualResult(
        DocumentFormat format,
        String version,
        List<DocumentVisualPayload> images,
        List<String> missing,
        String coverage,
        String note
) {
    public DocumentVisualResult {
        Objects.requireNonNull(format, "format must not be null");
        version = version == null ? "" : version;
        images = images == null ? List.of() : List.copyOf(images);
        missing = missing == null ? List.of() : List.copyOf(missing);
        coverage = coverage == null ? "" : coverage;
        note = note == null ? "" : note;
    }
}
