package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * DOCX 变更分派：source 为空只允许 create；已有文件只允许 replace_text 与 set_table_cell。
 * 加密、活动内容、修订与结构复杂度由各操作在写前校验；所有写操作都先写临时文件并重开核对。
 */
final class WordMutator {

    private WordMutator() {
    }

    static DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentMutationRequest request,
                                        List<Path> resolvedSources) {
        if (request == null) {
            throw new SprigException("缺少文档变更请求");
        }
        String operation = request.operation() == null ? "" : request.operation().trim().toLowerCase(Locale.ROOT);
        if (source == null) {
            if (!"create".equals(operation)) {
                throw new SprigException("新建 DOCX（source 为空）仅支持 operation=create，收到: "
                        + (operation.isEmpty() ? "（空）" : operation));
            }
            if (resolvedSources != null && !resolvedSources.isEmpty()) {
                throw new SprigException("新建 DOCX 不支持 sourcePaths/合并源；请移除该参数");
            }
            return WordCreator.create(tempOutput, request);
        }
        if ("create".equals(operation)) {
            throw new SprigException("create 仅用于新建（source 必须为空）；修改已有 DOCX 请使用 replace_text 或 set_table_cell");
        }
        if (!Files.isRegularFile(source)) {
            throw new SprigException("待修改的 DOCX 不存在: " + source.getFileName());
        }
        if (tempOutput == null) {
            throw new SprigException("修改 DOCX 需要临时输出路径");
        }
        if (tempOutput.toAbsolutePath().normalize().equals(source.toAbsolutePath().normalize())) {
            throw new SprigException("临时输出路径不能与源文件相同；写入必须经临时文件后再替换");
        }
        return switch (operation) {
            case "replace_text" -> WordReplacer.replace(source, tempOutput, request);
            case "set_table_cell" -> WordCellEditor.edit(source, tempOutput, request);
            default -> throw new SprigException("DOCX 不支持的变更操作: "
                    + (operation.isEmpty() ? "（空）" : operation)
                    + "（支持 create、replace_text、set_table_cell）；未做任何修改");
        };
    }
}
