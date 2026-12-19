package com.sprig.domain.document;

import java.util.List;
import java.util.Objects;

/**
 * 有界读取结果：coverage 说明已查范围，continuation 是下一段的不透明游标；complete 表示本次请求范围已读完。
 */
public record DocumentReadResult(
        DocumentFormat format,
        String version,
        String title,
        String coverage,
        boolean complete,
        String continuation,
        List<DocumentFragment> fragments,
        List<String> missing
) {
    public DocumentReadResult {
        Objects.requireNonNull(format, "format must not be null");
        version = version == null ? "" : version;
        title = title == null ? "" : title;
        coverage = coverage == null ? "" : coverage;
        continuation = continuation == null || continuation.isBlank() ? null : continuation;
        fragments = fragments == null ? List.of() : List.copyOf(fragments);
        missing = missing == null ? List.of() : List.copyOf(missing);
    }
}
