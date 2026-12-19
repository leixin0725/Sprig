package com.sprig.domain.document;

import java.util.List;
import java.util.Map;

/**
 * 受限文档变更请求。所有定位、旧值与新值由工具显式给出，由适配器按格式校验，不执行文档内脚本或指令。
 *
 * <p>常用字段：path 为工作区相对路径；targetPath 非空时表示另存；pages 用于页面重排/提取；sourcePaths 用于 PDF 合并；
 * rowValues 用于表格追加行；values 存放表单字段或图片变换参数。</p>
 */
public record DocumentMutationRequest(
        String path,
        String operation,
        String expectedVersion,
        String location,
        String expectedOldValue,
        String newValue,
        Map<String, String> values,
        List<String> pages,
        List<String> sourcePaths,
        List<String> rowValues,
        String targetPath,
        BackupMode backupMode,
        boolean overwrite
) {
    public DocumentMutationRequest {
        path = path == null ? "" : path.trim();
        operation = operation == null ? "" : operation.trim();
        expectedVersion = expectedVersion == null ? "" : expectedVersion.trim();
        location = location == null ? "" : location.trim();
        expectedOldValue = expectedOldValue == null ? null : expectedOldValue;
        newValue = newValue == null ? null : newValue;
        values = values == null ? Map.of() : Map.copyOf(values);
        pages = pages == null ? List.of() : List.copyOf(pages);
        sourcePaths = sourcePaths == null ? List.of() : List.copyOf(sourcePaths);
        rowValues = rowValues == null ? List.of() : List.copyOf(rowValues);
        targetPath = targetPath == null ? "" : targetPath.trim();
        backupMode = backupMode == null ? BackupMode.AUTO : backupMode;
    }

    public boolean saveAs() {
        return !targetPath.isBlank() && !targetPath.equals(path);
    }

    public boolean create() {
        return "create".equalsIgnoreCase(operation);
    }

    public String effectiveTarget() {
        return targetPath.isBlank() ? path : targetPath;
    }
}
