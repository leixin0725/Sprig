package com.sprig.domain.document;

import java.util.List;
import java.util.Objects;

/** 变更事务结果：包含最终位置、前后版本、备份位置、操作摘要与不变量核对记录。 */
public record DocumentMutationResult(
        DocumentFormat format,
        String path,
        DocumentVersion previousVersion,
        DocumentVersion version,
        String operation,
        String summary,
        List<String> warnings,
        String backupPath,
        boolean created,
        boolean savedAs,
        List<String> invariants
) {
    public DocumentMutationResult {
        Objects.requireNonNull(format, "format must not be null");
        Objects.requireNonNull(version, "version must not be null");
        path = path == null ? "" : path;
        previousVersion = previousVersion;
        operation = operation == null ? "" : operation;
        summary = summary == null ? "" : summary;
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        backupPath = backupPath == null || backupPath.isBlank() ? null : backupPath;
        invariants = invariants == null ? List.of() : List.copyOf(invariants);
    }
}
