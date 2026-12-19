package com.sprig.domain.document;

import java.util.List;

/** 适配器在临时文件上完成修改、重新打开并核对后的结果草稿，尚未提交到目标路径。 */
public record DocumentMutationDraft(
        String summary,
        List<String> warnings,
        List<String> invariants
) {
    public DocumentMutationDraft {
        summary = summary == null ? "" : summary;
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        invariants = invariants == null ? List.of() : List.copyOf(invariants);
    }
}
