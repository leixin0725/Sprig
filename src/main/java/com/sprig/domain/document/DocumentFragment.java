package com.sprig.domain.document;

import java.util.List;
import java.util.Objects;

/**
 * 有来源位置的一段文档正文。extraction 标明文字层、目录、公式缓存等取证方式。
 */
public record DocumentFragment(
        String location,
        String body,
        String extraction,
        List<String> missing,
        boolean complete
) {
    public DocumentFragment {
        Objects.requireNonNull(location, "location must not be null");
        body = body == null ? "" : body;
        extraction = extraction == null ? "TEXT_LAYER" : extraction;
        missing = missing == null ? List.of() : List.copyOf(missing);
    }
}
