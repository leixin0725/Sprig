package com.sprig.domain.document;

import java.util.Objects;

/** 带内容版本的文档检查结果。 */
public record DocumentInfo(DocumentVersion version, DocumentInspection inspection) {
    public DocumentInfo {
        Objects.requireNonNull(version, "version must not be null");
        Objects.requireNonNull(inspection, "inspection must not be null");
    }
}
