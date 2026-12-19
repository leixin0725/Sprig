package com.sprig.application;

import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * 单一格式族适配器契约。适配器只处理本地文件；全部异常转为带可执行说明的 SprigException。
 */
public interface DocumentAdapter {

    Set<DocumentFormat> formats();

    DocumentInspection inspect(Path file, DocumentFormat format);

    DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request);

    DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request);

    /**
     * 从 source 读取并修改后写入 tempOutput（tempOutput 已存在为空文件，可直接覆盖），随后重新打开 tempOutput 校验目标与关键不变量。
     * source 为 null 表示新建，此时按目标扩展名与 request.operation=create 生成。
     */
    DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                 DocumentMutationRequest request, List<Path> resolvedSources);

    DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request);
}
