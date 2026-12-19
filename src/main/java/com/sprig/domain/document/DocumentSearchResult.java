package com.sprig.domain.document;

import java.util.List;
import java.util.Objects;

/**
 * 单文件检索结果。complete 仅表示本次已搜索范围完整，不代表整份文档已穷尽；有 continuation 时必须继续。
 */
public record DocumentSearchResult(
        DocumentFormat format,
        String version,
        List<DocumentSearchHit> hits,
        String searchedRange,
        boolean complete,
        String continuation,
        List<String> missing
) {
    public DocumentSearchResult {
        Objects.requireNonNull(format, "format must not be null");
        version = version == null ? "" : version;
        hits = hits == null ? List.of() : List.copyOf(hits);
        searchedRange = searchedRange == null ? "" : searchedRange;
        continuation = continuation == null || continuation.isBlank() ? null : continuation;
        missing = missing == null ? List.of() : List.copyOf(missing);
    }
}
