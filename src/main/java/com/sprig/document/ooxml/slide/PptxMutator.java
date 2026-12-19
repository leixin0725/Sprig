package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * PPTX 变更入口：{@code create}（source 为 null）与 {@code set_shape_text}（source 非 null）。
 * 仅写 tempOutput，不触碰 source；全部校验与重开核对通过后才返回草稿，由 DocumentService 负责原子提交。
 */
final class PptxMutator {

    private PptxMutator() {
    }

    static DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        if (format != DocumentFormat.PPTX) {
            throw new SprigException("OoxmlSlideAdapter 仅支持 PPTX，不能处理: " + (format == null ? "null" : format.label()));
        }
        if (tempOutput == null) {
            throw new SprigException("缺少写入目标临时文件 tempOutput");
        }
        String operation = request.operation() == null ? "" : request.operation().trim().toLowerCase(Locale.ROOT);
        if (source == null) {
            if (!"create".equals(operation)) {
                throw new SprigException("source 为 null 时仅支持 create 新建操作，当前 operation="
                        + (request.operation().isBlank() ? "（空）" : request.operation()));
            }
            if (resolvedSources != null && !resolvedSources.isEmpty()) {
                throw new SprigException("新建幻灯片不支持 sourcePaths/合并源");
            }
            return PptxCreateSupport.create(tempOutput, format, request);
        }
        if ("create".equals(operation)) {
            throw new SprigException("create 为新建操作，不应提供 source；请通过 DocumentService 传入 source=null");
        }
        if (!"set_shape_text".equals(operation)) {
            throw new SprigException("不支持的幻灯片变更操作: " + (request.operation().isBlank() ? "（空）" : request.operation())
                    + "（PPTX 支持 create、set_shape_text）");
        }
        return PptxTextEditSupport.edit(source, tempOutput, format, request);
    }
}
